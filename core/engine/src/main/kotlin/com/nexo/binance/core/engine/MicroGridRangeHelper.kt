package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.GridMode
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import kotlin.math.max

internal data class MicroGridSignal(
    val side: PositionSide,
    val owner: TradingStrategy,
    val plan: ExitPlan,
    val detail: String
)

/**
 * Connects [GridBotPlanner] directly to QUIET_RANGE automation:
 * when price rests near the upper/lower micro-grid edge of a flat range box with positive
 * net Maker grid spread and no directional strategy fired, emits a range-bounded micro-grid entry.
 */
internal object MicroGridRangeHelper {

    fun trySignal(
        symbol: String,
        signalFrame: List<AnalyzedCandle>,
        adaptiveRegime: AdaptiveRegime?,
        strategies: List<TradingStrategy>,
        cfg: BotConfig
    ): MicroGridSignal? {
        val isHyperScalp = cfg.activeScenarioPreset == com.nexo.binance.core.model.BotScenarioPreset.HYPER_SCALP
        val allowedRegime = adaptiveRegime == AdaptiveRegime.QUIET_RANGE ||
            (isHyperScalp && (adaptiveRegime == AdaptiveRegime.SQUEEZE_COIL || adaptiveRegime == AdaptiveRegime.CHOPPY_WHIPSAW))
        if (!cfg.regimeRoutingEnabled || !allowedRegime) return null
        if (signalFrame.size < 20) return null

        val owner = strategies.firstOrNull { it.id == StrategyId.MEAN_REVERSION }
            ?: strategies.firstOrNull { it.id == StrategyId.VWAP_REVERSION }
            ?: strategies.firstOrNull { it.id == StrategyId.LIQUIDITY_SWEEP }
            ?: return null

        val cur = signalFrame.last()
        val close = cur.candle.close
        val atrPct = cur.atrPct ?: return null
        if (close <= 0.0 || atrPct <= 0.0) return null

        // Guard against sudden BB expansion (upcoming squeeze breakout rather than flat range)
        val widths = signalFrame.takeLast(5).mapNotNull { ac ->
            val mid = ac.bbMid ?: return@mapNotNull null
            val up = ac.bbUpper ?: return@mapNotNull null
            val lo = ac.bbLower ?: return@mapNotNull null
            if (mid > 0.0) (up - lo) / mid else null
        }
        if (widths.size >= 4) {
            val prev3Avg = widths.dropLast(1).takeLast(3).average()
            if (prev3Avg > 0.0 && widths.last() > prev3Avg * 1.15) return null
        }

        val boxBars = signalFrame.takeLast(24)
        val swingLo = boxBars.minOf { it.candle.low }
        val swingHi = boxBars.maxOf { it.candle.high }
        val boxMid = (swingLo + swingHi) * 0.5
        val (lo, hi) = if (swingHi > swingLo * 1.012) {
            swingLo to swingHi
        } else {
            GridBotPlanner.suggestedRange(boxMid, atrPct)
        }
        val totalMargin = max(20.0, cfg.paperBalance.toDouble() * cfg.maxMarginFraction.toDouble())
        val gridPlan = GridBotPlanner.buildPlan(
            symbol = symbol,
            currentPrice = close,
            lowerPrice = lo,
            upperPrice = hi,
            gridCount = 6,
            totalMarginUsdt = totalMargin,
            leverage = cfg.leverage.coerceIn(1, 20),
            mode = GridMode.NEUTRAL,
            makerFeeRate = cfg.makerFeeRate.toDouble()
        ).getOrNull() ?: return null

        if (gridPlan.profitPerGridPct <= 0.02) return null

        val step = (hi - lo) / gridPlan.gridCount.toDouble()
        val rsi = cur.rsi ?: 50.0
        val edgeMult = if (isHyperScalp) 2.0 else 1.6
        val rsiLongMax = if (isHyperScalp) 49.0 else 46.0
        val rsiShortMin = if (isHyperScalp) 51.0 else 54.0
        val side = when {
            close <= lo + step * edgeMult && rsi <= rsiLongMax -> PositionSide.LONG
            close >= hi - step * edgeMult && rsi >= rsiShortMin -> PositionSide.SHORT
            else -> return null
        }

        val stepPct = (gridPlan.stepPct / 100.0).coerceAtLeast(atrPct)
        val slPct = max(stepPct * 1.25, cfg.minSlPct).coerceIn(cfg.minSlPct, SizingUtils.effectiveMaxSlPct(cfg))
        val tpPct = max(stepPct * 1.50, slPct * 1.15)
        val exitPlan = ProfitGuards.applyRunnerPlan(ExitPlan(slPct = slPct, tpPct = tpPct), cur.adx, cfg)

        val detail = "MicroGrid ${side.id} [${owner.id.shortCode}] box=${"%.2f".format(lo)}..${"%.2f".format(hi)} step=${"%.2f".format(gridPlan.stepPct)}% net=${"%.2f".format(gridPlan.profitPerGridPct)}%"
        return MicroGridSignal(side = side, owner = owner, plan = exitPlan, detail = detail)
    }
}

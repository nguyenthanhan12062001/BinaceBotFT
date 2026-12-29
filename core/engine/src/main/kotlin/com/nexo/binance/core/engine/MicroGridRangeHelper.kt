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
        if (!cfg.regimeRoutingEnabled || adaptiveRegime != AdaptiveRegime.QUIET_RANGE) return null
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

        val atrHistory = signalFrame.takeLast(120).mapNotNull { it.atrPct }
        val atrPctRank = AdaptiveRegimeDetector.percentileRank(atrHistory, atrPct)
        val expectedMakerCost = SizingUtils.expectedWorthCost(cfg, owner.id).toDouble().coerceAtLeast(0.0004)
        val rsi = cur.rsi ?: 50.0

        // Direct Bollinger Band rejection mode for calm night/range mean reversion
        val bbLo = cur.bbLower
        val bbMid = cur.bbMid
        val bbHi = cur.bbUpper
        if (bbLo != null && bbMid != null && bbHi != null && bbHi > bbLo && bbMid > 0.0) {
            val bbWidth = bbHi - bbLo
            val bbSpanPct = bbWidth / bbMid
            if (bbSpanPct >= 4.0 * expectedMakerCost) {
                val candleRange = cur.candle.high - cur.candle.low
                val closeLocation = if (candleRange > 1e-12) ((close - cur.candle.low) / candleRange).coerceIn(0.0, 1.0) else 0.5
                val bbSide = when {
                    close <= bbLo + bbWidth * 0.20 && closeLocation >= 0.55 && rsi <= 48.0 -> PositionSide.LONG
                    close >= bbHi - bbWidth * 0.20 && closeLocation <= 0.45 && rsi >= 52.0 -> PositionSide.SHORT
                    else -> null
                }
                if (bbSide != null) {
                    val targetPx = if (bbSide == PositionSide.LONG) {
                        maxOf(bbMid, bbLo + bbWidth * 0.75)
                    } else {
                        minOf(bbMid, bbHi - bbWidth * 0.75)
                    }
                    val slPct = max(atrPct * 1.6, cfg.minSlPct).coerceIn(cfg.minSlPct, SizingUtils.effectiveMaxSlPct(cfg))
                    val rawTp = kotlin.math.abs(targetPx - close) / close
                    val tpPct = maxOf(rawTp, atrPct * 1.5, slPct * 1.15)
                    val exitPlan = ProfitGuards.applyRunnerPlan(ExitPlan(slPct = slPct, tpPct = tpPct), cur.adx, cfg)
                    val detail = "MicroGrid-BB ${bbSide.id} [${owner.id.shortCode}] bb=${"%.2f".format(bbLo)}..${"%.2f".format(bbHi)} span=${"%.2f".format(bbSpanPct * 100.0)}%"
                    return MicroGridSignal(side = bbSide, owner = owner, plan = exitPlan, detail = detail)
                }
            }
        }

        val boxBars = signalFrame.takeLast(24)
        val swingLo = boxBars.minOf { it.candle.low }
        val swingHi = boxBars.maxOf { it.candle.high }
        val boxMid = (swingLo + swingHi) * 0.5
        val boxSpanPct = if (boxMid > 0.0) (swingHi - swingLo) / boxMid else 0.0
        val allowNarrowNightBox = atrPctRank < 0.30 && boxSpanPct >= 4.0 * expectedMakerCost && swingHi > swingLo * 1.002
        val (lo, hi) = if (swingHi > swingLo * 1.012 || allowNarrowNightBox) {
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
        val side = when {
            close <= lo + step * 1.6 && rsi <= 46.0 -> PositionSide.LONG
            close >= hi - step * 1.6 && rsi >= 54.0 -> PositionSide.SHORT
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

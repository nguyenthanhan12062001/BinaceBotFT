package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotScenarioPreset
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.OrderflowSnapshot
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TrendCandle
import java.util.Locale

data class ConvictionOutcome(
    val score: Int,
    val allowEntry: Boolean,
    val riskScale: Double,
    val adjustedTpPct: Double?,
    val needsAiTiebreak: Boolean,
    val notes: List<String>
)

/**
 * Probabilistic 0..100 setup scorer replacing brittle binary secondary vetoes.
 * Hard risk/drawdown/preset safety gates remain enforced separately; this scorer
 * tunes position size (0.45x..1.30x) and pulls TP inside nearby 30-bar obstacles
 * while verifying both minimum RR and expected round-trip fee coverage.
 */
object ConvictionScorer {

    fun evaluate(
        side: PositionSide,
        strategy: StrategyId,
        regimeWeight: Double,
        isQuietRegime: Boolean,
        consensusCount: Int,
        signalFrame: List<AnalyzedCandle>,
        plan: ExitPlan,
        btcTrend: List<TrendCandle>?,
        flow: OrderflowSnapshot?,
        cfg: BotConfig,
        leaderRank: LeaderRankInfo? = null
    ): ConvictionOutcome {
        val isSmartScalp = cfg.activeScenarioPreset == BotScenarioPreset.HYPER_SCALP
        var score = 55
        val notes = mutableListOf<String>()
        var adjustedTpPct: Double? = null

        if (regimeWeight >= 1.0) {
            score += 12
        } else if (regimeWeight > 0.0) {
            score += 4
            notes += "regime thận trọng (w=${String.format(Locale.US, "%.2f", regimeWeight)})"
        } else {
            score -= 10
            notes += "chiến lược lệch pha regime"
        }

        if (consensusCount >= 2) {
            score += ((consensusCount - 1) * 10).coerceAtMost(20)
            notes += "đồng thuận $consensusCount chiến lược"
        }

        // Cross-sectional Relative Strength Leader Rotation boost / counter-rank penalty.
        val (rsDelta, rsNote) = LeaderRotationHelper.convictionAdjustment(side, leaderRank, cfg.leaderRotationEnabled)
        if (rsDelta != 0) score += rsDelta
        if (!rsNote.isNullOrBlank()) notes += rsNote

        // Soft 30-bar swing obstacle: pull TP inside wall if both RR and expected cost floor hold.
        if (signalFrame.size >= 31 && plan.slPct > 0.0) {
            val curClose = signalFrame.last().candle.close
            if (curClose > 0.0) {
                val window = signalFrame.subList(signalFrame.size - 31, signalFrame.size - 1)
                val swingHigh = window.maxOf { it.candle.high }
                val swingLow = window.minOf { it.candle.low }
                val roomPct = if (side == PositionSide.LONG) {
                    (swingHigh - curClose) / curClose
                } else {
                    (curClose - swingLow) / curClose
                }
                if (roomPct > 0.0 && roomPct < plan.tpPct) {
                    val safeTp = roomPct * 0.90
                    val minRr = if (isQuietRegime) 1.05 else 1.25
                    val costMult = 2.5
                    val minCostTarget = SizingUtils.expectedWorthCost(cfg, strategy).toDouble() * costMult
                    if (safeTp / plan.slPct >= minRr && safeTp >= minCostTarget) {
                        adjustedTpPct = safeTp
                        score -= 5
                        notes += "thu TP trước cản (${String.format(Locale.US, "%.2f%%", safeTp * 100)})"
                    } else {
                        score -= 20
                        notes += "cản quá sát (< ${minRr}R hoặc mỏng hơn phí)"
                    }
                }
            }
        }

        // Soft BTC macro alignment bonus/penalty (hard veto remains separate when btcMacroFilterEnabled / btcBetaMode).
        val btcLast = btcTrend?.lastOrNull()
        val btcEma = btcLast?.trendEma
        if (btcLast != null && btcEma != null) {
            val btcBull = btcLast.candle.close > btcEma
            val aligned = (side == PositionSide.LONG && btcBull) || (side == PositionSide.SHORT && !btcBull)
            if (aligned) {
                score += 8
            } else {
                score -= 10
                notes += "ngược xu hướng BTC"
            }
        }

        // Supportive orderflow & L1 OBI confirmation.
        if (flow != null) {
            val taker = flow.takerBuySellRatio ?: 1.0
            if ((side == PositionSide.LONG && taker > 1.08) || (side == PositionSide.SHORT && taker < 0.92)) {
                score += 8
            }
            flow.oiChangePct?.let { oi ->
                if (oi >= 0.8) score += 5
            }
            if (cfg.obiFilterEnabled && flow.orderBookImbalance != null) {
                val obi = flow.orderBookImbalance!!
                when {
                    (side == PositionSide.LONG && obi >= 0.30) || (side == PositionSide.SHORT && obi <= -0.30) -> {
                        score += 5
                        notes += "OBI thuận (${String.format(Locale.US, "%+.0f%%", obi * 100)})"
                    }
                    (side == PositionSide.LONG && obi <= -0.30) || (side == PositionSide.SHORT && obi >= 0.30) -> {
                        score -= 5
                        notes += "OBI ngược (${String.format(Locale.US, "%+.0f%%", obi * 100)})"
                    }
                }
            }
        }

        val clamped = score.coerceIn(0, 100)
        val allowThreshold = if (isSmartScalp) 55 else 50
        val allow = clamped >= allowThreshold
        val scale = when {
            clamped >= 85 -> 1.30
            clamped >= 70 -> 1.00
            clamped >= 58 -> 0.70
            clamped >= allowThreshold -> 0.45
            else -> 0.0
        }
        return ConvictionOutcome(
            score = clamped,
            allowEntry = allow,
            riskScale = scale,
            adjustedTpPct = adjustedTpPct,
            needsAiTiebreak = clamped in 50..64,
            notes = notes
        )
    }

    fun applyAdjustedTp(plan: ExitPlan, outcome: ConvictionOutcome): ExitPlan =
        outcome.adjustedTpPct?.let { plan.copy(tpPct = it) } ?: plan
}

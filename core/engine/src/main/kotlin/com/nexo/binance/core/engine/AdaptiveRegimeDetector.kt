package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AdaptiveRegime
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TrendCandle
import kotlin.math.abs

typealias AdaptiveRegime = com.nexo.binance.core.model.AdaptiveRegime



/**
 * 5-state adaptive market regime detector using rolling volatility/BBW percentiles
 * and Kaufman Efficiency Ratio (ER), replacing brittle static ADX thresholds.
 */
object AdaptiveRegimeDetector {

    /** Kaufman Efficiency Ratio: |Net Move| / Sum(|Bar Moves|) in [0.0, 1.0]. */
    fun efficiencyRatio(series: List<AnalyzedCandle>, period: Int = 20): Double {
        if (series.size <= period) return 0.5
        val slice = series.takeLast(period + 1)
        val netChange = abs(slice.last().candle.close - slice.first().candle.close)
        var pathSum = 0.0
        for (i in 1 until slice.size) {
            pathSum += abs(slice[i].candle.close - slice[i - 1].candle.close)
        }
        return if (pathSum > 0.0) (netChange / pathSum).coerceIn(0.0, 1.0) else 0.0
    }

    /**
     * Mid-rank percentile in [0.0, 1.0]. Returns 0.5 when series variance is negligible
     * so constant synthetic windows never falsely trigger 90th-percentile shock.
     */
    fun percentileRank(history: List<Double>, current: Double): Double {
        if (history.size < 2) return 0.5
        val minV = history.min()
        val maxV = history.max()
        if (maxV - minV < 1e-9) return 0.5
        var below = 0
        var equal = 0
        for (v in history) {
            when {
                v < current -> below++
                abs(v - current) <= 1e-12 -> equal++
            }
        }
        return ((below + 0.5 * equal) / history.size.toDouble()).coerceIn(0.0, 1.0)
    }

    fun detect(
        series: List<AnalyzedCandle>,
        trend: TrendCandle?,
        cfg: BotConfig? = null,
        lookback: Int = 120
    ): AdaptiveRegime {
        if (series.isEmpty()) return AdaptiveRegime.QUIET_RANGE
        val last = series.last()
        val scale = cfg?.activeProfile?.atrScale ?: 1.0
        val highVolCeiling = (cfg?.maxAtrPctBase ?: 0.007) * scale *
            if (cfg?.dangerMarketMode == true) 1.35 else 1.0
        val curAtr = last.atrPct ?: 0.0
        if (curAtr >= highVolCeiling) return AdaptiveRegime.VOLATILITY_SHOCK

        val adx = last.adx ?: 15.0
        if (series.size < 30) {
            return if (adx >= 22.0) AdaptiveRegime.CLEAN_TREND else AdaptiveRegime.QUIET_RANGE
        }

        val window = series.takeLast(lookback)
        val atrHistory = window.mapNotNull { it.atrPct }
        val bbwHistory = window.mapNotNull { ac ->
            val mid = ac.bbMid ?: return@mapNotNull null
            val up = ac.bbUpper ?: return@mapNotNull null
            val lo = ac.bbLower ?: return@mapNotNull null
            if (mid > 0.0) (up - lo) / mid else null
        }

        val atrPctRank = percentileRank(atrHistory, curAtr)
        val bbwPctRank = percentileRank(bbwHistory, bbwHistory.lastOrNull() ?: 0.0)
        val er = efficiencyRatio(series, period = 20)
        val er6 = efficiencyRatio(series, period = 6)
        val trendAligned = trend?.slope?.let { s ->
            trend.candle.close > 0.0 && abs(s) / trend.candle.close >= 0.000015
        } ?: false

        val flatVariance = atrHistory.size >= 2 && (atrHistory.max() - atrHistory.min() < 1e-9)
        val shockFloor = highVolCeiling * 0.92
        return when {
            atrPctRank >= 0.94 && curAtr >= shockFloor -> AdaptiveRegime.VOLATILITY_SHOCK
            bbwPctRank <= 0.15 && atrPctRank <= 0.40 -> AdaptiveRegime.SQUEEZE_COIL
            flatVariance && adx < 21.0 && curAtr < highVolCeiling * 0.6 -> AdaptiveRegime.QUIET_RANGE
            atrPctRank <= 0.28 && bbwPctRank <= 0.30 && adx < 21.0 -> AdaptiveRegime.QUIET_RANGE
            (adx >= 22.0 && er >= 0.40) || (adx >= 20.0 && er >= 0.45 && trendAligned) -> AdaptiveRegime.CLEAN_TREND
            adx >= 22.0 && er6 >= 0.48 -> AdaptiveRegime.CLEAN_TREND
            !flatVariance && er < 0.25 && atrPctRank > 0.35 && adx < 24.0 && er6 < 0.42 -> AdaptiveRegime.CHOPPY_WHIPSAW
            adx >= 20.0 && er >= 0.32 -> AdaptiveRegime.CLEAN_TREND
            else -> AdaptiveRegime.QUIET_RANGE
        }
    }

    fun strategyWeight(strategy: StrategyId, regime: AdaptiveRegime, cfg: BotConfig): Double {
        return when (regime) {
            AdaptiveRegime.QUIET_RANGE -> when (strategy) {
                StrategyId.MEAN_REVERSION -> if (cfg.antiCrowdMode) 1.15 else 1.25
                StrategyId.VWAP_REVERSION -> 1.25
                StrategyId.PAIR_SPREAD -> 1.15
                StrategyId.LIQUIDITY_SWEEP -> if (cfg.antiCrowdMode) 1.30 else 1.05
                StrategyId.SQUEEZE -> 0.85
                StrategyId.SESSION_ORB -> 0.75
                StrategyId.MOMENTUM -> 0.70
                else -> 0.0
            }
            AdaptiveRegime.SQUEEZE_COIL -> when (strategy) {
                StrategyId.SQUEEZE -> 1.30
                StrategyId.SESSION_ORB -> 1.10
                StrategyId.LIQUIDITY_SWEEP -> 1.00
                StrategyId.MOMENTUM -> 0.90
                StrategyId.MEAN_REVERSION -> 0.80
                StrategyId.PAIR_SPREAD -> 0.75
                else -> 0.0
            }
            AdaptiveRegime.CLEAN_TREND -> when (strategy) {
                StrategyId.TREND -> 1.35
                StrategyId.SESSION_ORB -> 1.25
                StrategyId.MOMENTUM -> 1.20
                StrategyId.SQUEEZE -> 1.05
                StrategyId.LIQUIDITY_SWEEP -> if (cfg.antiCrowdMode) 1.15 else 0.0
                else -> 0.0
            }
            AdaptiveRegime.CHOPPY_WHIPSAW -> if (cfg.antiCrowdMode) {
                when (strategy) {
                    StrategyId.LIQUIDITY_SWEEP -> 0.65
                    StrategyId.VWAP_REVERSION -> 0.55
                    else -> 0.0
                }
            } else {
                0.0
            }
            AdaptiveRegime.VOLATILITY_SHOCK -> if (cfg.dangerMarketMode) {
                when (strategy) {
                    StrategyId.VOLATILITY_SPIKE -> 0.90
                    StrategyId.LIQUIDITY_SWEEP -> 0.70
                    else -> 0.0
                }
            } else 0.0
        }
    }

    fun sizeScaleFor(regime: AdaptiveRegime, cfg: BotConfig): Double = when (regime) {
        AdaptiveRegime.CHOPPY_WHIPSAW -> if (cfg.antiCrowdMode) 0.50 else 0.0
        AdaptiveRegime.VOLATILITY_SHOCK -> if (cfg.dangerMarketMode) 0.35 else 0.0
        else -> 1.0
    }

    fun toMarketRegime(regime: AdaptiveRegime): MarketRegime = when (regime) {
        AdaptiveRegime.CLEAN_TREND -> MarketRegime.TRENDING
        AdaptiveRegime.VOLATILITY_SHOCK -> MarketRegime.HIGH_VOL
        AdaptiveRegime.QUIET_RANGE,
        AdaptiveRegime.SQUEEZE_COIL,
        AdaptiveRegime.CHOPPY_WHIPSAW -> MarketRegime.SIDEWAY
    }
}

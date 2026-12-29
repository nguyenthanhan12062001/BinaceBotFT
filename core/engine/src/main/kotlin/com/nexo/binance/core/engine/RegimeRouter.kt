package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TrendCandle
import java.util.Locale
import kotlin.math.abs

enum class MarketRegime(val labelVi: String) {
    TRENDING("TRENDING"),
    SIDEWAY("SIDEWAY"),
    HIGH_VOL("HIGH_VOL"),
    WAIT("WAIT")
}

internal data class WeightedVoteOutcome(
    val vote: StrategyVoteResult?,
    val regime: MarketRegime,
    val longScore: Double,
    val shortScore: Double,
    val detail: String,
    val skipReason: String?
)

/**
 * Routes strategy influence according to detected market regime and optional
 * historical (Symbol x Strategy) performance multiplier from AiMemoryManager.
 */
object RegimeRouter {

    fun detectRegime(
        last: AnalyzedCandle?,
        trend: TrendCandle?,
        cfg: BotConfig
    ): MarketRegime {
        val atr = last?.atrPct ?: return MarketRegime.WAIT
        val profile = cfg.activeProfile
        val scale = profile.atrScale
        val highVolFloor = cfg.maxAtrPctBase * scale * if (cfg.dangerMarketMode) 1.35 else 1.0
        if (atr >= highVolFloor) return MarketRegime.HIGH_VOL

        val adx = last.adx ?: 0.0
        val clearTrendSlope = trend?.slope?.let { s ->
            val close = trend.candle.close
            close > 0.0 && abs(s) / close >= 0.00002
        } ?: false

        return when {
            adx >= maxOf(22.0, profile.minAdx) || (adx >= 19.0 && clearTrendSlope) -> MarketRegime.TRENDING
            adx < 20.0 -> MarketRegime.SIDEWAY
            else -> MarketRegime.TRENDING
        }
    }

    fun strategyWeightForRegime(strategy: StrategyId, regime: MarketRegime): Double = when (regime) {
        MarketRegime.TRENDING -> when (strategy) {
            StrategyId.TREND -> 1.40
            StrategyId.MOMENTUM -> 1.30
            StrategyId.SQUEEZE -> 1.20
            StrategyId.LIQUIDITY_SWEEP -> 0.85
            StrategyId.VOLATILITY_SPIKE -> 0.70
            StrategyId.VWAP_REVERSION -> 0.65
            StrategyId.MEAN_REVERSION -> 0.58
        }
        MarketRegime.SIDEWAY -> when (strategy) {
            StrategyId.MEAN_REVERSION -> 1.40
            StrategyId.VWAP_REVERSION -> 1.35
            StrategyId.LIQUIDITY_SWEEP -> 1.25
            StrategyId.SQUEEZE -> 0.90
            StrategyId.VOLATILITY_SPIKE -> 0.65
            StrategyId.TREND -> 0.55
            StrategyId.MOMENTUM -> 0.55
        }
        MarketRegime.HIGH_VOL -> when (strategy) {
            StrategyId.VOLATILITY_SPIKE -> 1.45
            StrategyId.LIQUIDITY_SWEEP -> 1.20
            StrategyId.SQUEEZE -> 1.10
            StrategyId.MOMENTUM -> 0.90
            StrategyId.TREND -> 0.70
            StrategyId.VWAP_REVERSION -> 0.70
            StrategyId.MEAN_REVERSION -> 0.50
        }
        MarketRegime.WAIT -> 0.0
    }

    internal fun resolveWeightedVote(
        found: Map<TradingStrategy, PositionSide?>,
        last: AnalyzedCandle?,
        trend: TrendCandle?,
        cfg: BotConfig,
        memoryWeightProvider: (StrategyId) -> Double = { 1.0 }
    ): WeightedVoteOutcome {
        val regime = detectRegime(last, trend, cfg)
        val longEntries = mutableListOf<Pair<TradingStrategy, Double>>()
        val shortEntries = mutableListOf<Pair<TradingStrategy, Double>>()

        for ((strat, side) in found) {
            if (side == null) continue
            val regimeW = strategyWeightForRegime(strat.id, regime)
            val memW = memoryWeightProvider(strat.id).coerceIn(0.45, 1.45)
            val w = regimeW * memW
            if (side == PositionSide.LONG) longEntries += strat to w
            else shortEntries += strat to w
        }

        val longScore = longEntries.sumOf { it.second }
        val shortScore = shortEntries.sumOf { it.second }
        val scoreStr = "Regime=${regime.name} | L=${fmt(longScore)} (${longEntries.joinToString("+") { it.first.id.shortCode }.ifBlank { "-" }}) vs S=${fmt(shortScore)} (${shortEntries.joinToString("+") { it.first.id.shortCode }.ifBlank { "-" }})"

        if (longEntries.isEmpty() && shortEntries.isEmpty()) {
            return WeightedVoteOutcome(null, regime, 0.0, 0.0, scoreStr, null)
        }

        val diff = abs(longScore - shortScore)
        val winSide = if (longScore >= shortScore) PositionSide.LONG else PositionSide.SHORT
        val winners = (if (winSide == PositionSide.LONG) longEntries else shortEntries)
            .sortedByDescending { it.second }
            .map { it.first }
        val winScore = maxOf(longScore, shortScore)
        val minScoreThreshold = when {
            cfg.requireConsensus && found.size >= 2 -> 1.50
            cfg.activeProfile.intervalMinutes <= 1 -> 0.42
            else -> 0.55
        }
        val minMarginDiff = if (longEntries.isNotEmpty() && shortEntries.isNotEmpty()) {
            if (cfg.requireConsensus) 0.90 else 0.30
        } else {
            0.0
        }

        if (cfg.requireConsensus && found.size >= 2 && winners.size < 2) {
            return WeightedVoteOutcome(
                vote = null,
                regime = regime,
                longScore = longScore,
                shortScore = shortScore,
                detail = scoreStr,
                skipReason = "cần đồng thuận >=2 chiến lược (${winners.size}/${found.size}) | $scoreStr"
            )
        }
        if (winScore < minScoreThreshold) {
            return WeightedVoteOutcome(
                vote = null,
                regime = regime,
                longScore = longScore,
                shortScore = shortScore,
                detail = scoreStr,
                skipReason = "điểm tín hiệu yếu (${fmt(winScore)} < ${fmt(minScoreThreshold)}) | $scoreStr"
            )
        }
        if (longEntries.isNotEmpty() && shortEntries.isNotEmpty() && diff < minMarginDiff) {
            return WeightedVoteOutcome(
                vote = null,
                regime = regime,
                longScore = longScore,
                shortScore = shortScore,
                detail = scoreStr,
                skipReason = "xung đột tín hiệu sát điểm (chênh ${fmt(diff)} < ${fmt(minMarginDiff)}) | $scoreStr"
            )
        }

        val vote = StrategyVoteResult(
            side = winSide,
            agreeing = winners,
            consensusCount = winners.size,
            hadConflict = longEntries.isNotEmpty() && shortEntries.isNotEmpty()
        )
        return WeightedVoteOutcome(vote, regime, longScore, shortScore, scoreStr, null)
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)
}

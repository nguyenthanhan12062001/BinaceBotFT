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
    val skipReason: String?,
    val adaptiveRegime: AdaptiveRegime? = null
)

/**
 * Routes strategy influence according to detected market regime and optional
 * historical (Symbol x Strategy) performance multiplier from AiMemoryManager.
 */
object RegimeRouter {

    /** Isolated hysteresis tracker keyed by symbol and signal interval. */
    class State {
        private val byKey = java.util.concurrent.ConcurrentHashMap<String, MarketRegime>()
        fun get(key: String): MarketRegime = byKey[key] ?: MarketRegime.WAIT
        fun set(key: String, regime: MarketRegime) { byKey[key] = regime }
        fun clear() = byKey.clear()
    }

    private val defaultState = State()

    fun resetGlobal() = defaultState.clear()

    /**
     * Explicit regime detection with per-(symbol, interval) hysteresis to avoid flipping between
     * TRENDING/SIDEWAY on borderline ADX ticks without cross-symbol contamination (3.3).
     */
    fun detectRegime(
        last: AnalyzedCandle?,
        trend: TrendCandle?,
        cfg: BotConfig,
        symbol: String = "GLOBAL",
        state: State = defaultState
    ): MarketRegime {
        val atr = last?.atrPct ?: return MarketRegime.WAIT
        val profile = cfg.activeProfile
        val key = "${symbol.uppercase()}:${profile.signalInterval}"
        val prevRegime = state.get(key)
        val scale = profile.atrScale
        val highVolFloor = cfg.maxAtrPctBase * scale * if (cfg.dangerMarketMode) 1.35 else 1.0
        if (atr >= highVolFloor) {
            state.set(key, MarketRegime.HIGH_VOL)
            return MarketRegime.HIGH_VOL
        }

        val adx = last.adx ?: 0.0
        val clearTrendSlope = trend?.slope?.let { s ->
            val close = trend.candle.close
            close > 0.0 && abs(s) / close >= 0.00002
        } ?: false

        val next = when {
            prevRegime == MarketRegime.TRENDING && adx >= maxOf(18.0, profile.minAdx - 2.0) -> MarketRegime.TRENDING
            prevRegime == MarketRegime.SIDEWAY && adx <= if (cfg.antiCrowdMode) 19.5 else 23.0 -> MarketRegime.SIDEWAY
            adx >= maxOf(22.0, profile.minAdx) || (adx >= 20.0 && clearTrendSlope) -> MarketRegime.TRENDING
            else -> MarketRegime.SIDEWAY
        }
        state.set(key, next)
        return next
    }

    /** Explicit allow-matrix: strategies outside allowed list get weight 0.0 in that regime (3.3). */
    fun strategyWeightForRegime(
        strategy: StrategyId,
        regime: MarketRegime,
        dangerMode: Boolean = false,
        antiCrowdMode: Boolean = false
    ): Double = when (regime) {
        MarketRegime.TRENDING -> when (strategy) {
            StrategyId.TREND -> 1.35
            StrategyId.SESSION_ORB -> 1.25
            StrategyId.MOMENTUM -> 1.25
            StrategyId.SQUEEZE -> 1.05
            StrategyId.LIQUIDITY_SWEEP -> if (antiCrowdMode) 1.15 else 0.0
            else -> 0.0
        }
        MarketRegime.SIDEWAY -> when (strategy) {
            StrategyId.MEAN_REVERSION -> if (antiCrowdMode) 1.15 else 1.35
            StrategyId.VWAP_REVERSION -> 1.25
            StrategyId.PAIR_SPREAD -> 1.15
            StrategyId.LIQUIDITY_SWEEP -> if (antiCrowdMode) 1.30 else 1.15
            StrategyId.SQUEEZE -> 0.85
            StrategyId.SESSION_ORB -> 0.75
            StrategyId.MOMENTUM -> 0.70
            else -> 0.0
        }
        MarketRegime.HIGH_VOL -> if (dangerMode) {
            when (strategy) {
                StrategyId.VOLATILITY_SPIKE -> 1.20
                StrategyId.LIQUIDITY_SWEEP -> 1.0
                else -> 0.0
            }
        } else {
            0.0 // Stand aside by default during extreme volatility
        }
        MarketRegime.WAIT -> 0.0
    }

    fun resolveVoteWeight(
        strategy: StrategyId,
        regime: MarketRegime,
        adaptive: AdaptiveRegime?,
        cfg: BotConfig
    ): Double = if (adaptive != null) {
        AdaptiveRegimeDetector.strategyWeight(strategy, adaptive, cfg)
    } else {
        strategyWeightForRegime(strategy, regime, cfg.dangerMarketMode, cfg.antiCrowdMode)
    }

    internal fun resolveWeightedVote(
        found: Map<TradingStrategy, PositionSide?>,
        last: AnalyzedCandle?,
        trend: TrendCandle?,
        cfg: BotConfig,
        symbol: String = "GLOBAL",
        state: State = defaultState,
        signalFrame: List<AnalyzedCandle>? = null,
        memoryWeightProvider: (StrategyId) -> Double = { 1.0 },
        nowMs: Long = 0L,
        fundingRate: Double? = null,
        banditTracker: BanditStrategyTracker = QuantAlphaEngine.globalBandit
    ): WeightedVoteOutcome {
        val adaptive = if (signalFrame != null && signalFrame.size >= 30) {
            AdaptiveRegimeDetector.detect(signalFrame, trend, cfg)
        } else null
        val regime = adaptive?.let { AdaptiveRegimeDetector.toMarketRegime(it) }
            ?: detectRegime(last, trend, cfg, symbol = symbol, state = state)
        val regimeLabel = adaptive?.name ?: regime.name
        if (regime == MarketRegime.HIGH_VOL && !cfg.dangerMarketMode) {
            return WeightedVoteOutcome(
                vote = null,
                regime = regime,
                longScore = 0.0,
                shortScore = 0.0,
                detail = "Regime=$regimeLabel",
                skipReason = "chế độ biến động mạnh ($regimeLabel) -> đứng ngoài bảo vệ vốn",
                adaptiveRegime = adaptive
            )
        }
        val session = if (cfg.sessionPlaybookEnabled && nowMs > 0L) QuantAlphaEngine.detectSession(nowMs) else null
        val longEntries = mutableListOf<Pair<TradingStrategy, Double>>()
        val shortEntries = mutableListOf<Pair<TradingStrategy, Double>>()

        for ((strat, side) in found) {
            if (side == null) continue
            val regimeW = resolveVoteWeight(strat.id, regime, adaptive, cfg)
            if (regimeW <= 0.0) continue
            val memW = memoryWeightProvider(strat.id).coerceIn(0.45, 1.45)
            val sessW = if (session != null) QuantAlphaEngine.sessionWeightMultiplier(session, strat.id, side, fundingRate, cfg) else 1.0
            val banditW = banditTracker.weightFor(regimeLabel, strat.id, cfg.banditWeightingEnabled)
            val w = regimeW * memW * sessW * banditW
            if (side == PositionSide.LONG) longEntries += strat to w
            else shortEntries += strat to w
        }

        val longScore = longEntries.sumOf { it.second }
        val shortScore = shortEntries.sumOf { it.second }
        val sessTag = session?.let { " | Sess=${it.name}" }.orEmpty()
        val scoreStr = "Regime=$regimeLabel$sessTag | L=${fmt(longScore)} (${longEntries.joinToString("+") { it.first.id.shortCode }.ifBlank { "-" }}) vs S=${fmt(shortScore)} (${shortEntries.joinToString("+") { it.first.id.shortCode }.ifBlank { "-" }})"

        if (longEntries.isEmpty() && shortEntries.isEmpty()) {
            return WeightedVoteOutcome(null, regime, 0.0, 0.0, scoreStr, null, adaptive)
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
                skipReason = "cần đồng thuận >=2 chiến lược (${winners.size}/${found.size}) | $scoreStr",
                adaptiveRegime = adaptive
            )
        }
        if (winScore < minScoreThreshold) {
            return WeightedVoteOutcome(
                vote = null,
                regime = regime,
                longScore = longScore,
                shortScore = shortScore,
                detail = scoreStr,
                skipReason = "điểm tín hiệu yếu (${fmt(winScore)} < ${fmt(minScoreThreshold)}) | $scoreStr",
                adaptiveRegime = adaptive
            )
        }
        if (longEntries.isNotEmpty() && shortEntries.isNotEmpty() && diff < minMarginDiff) {
            return WeightedVoteOutcome(
                vote = null,
                regime = regime,
                longScore = longScore,
                shortScore = shortScore,
                detail = scoreStr,
                skipReason = "xung đột tín hiệu sát điểm (chênh ${fmt(diff)} < ${fmt(minMarginDiff)}) | $scoreStr",
                adaptiveRegime = adaptive
            )
        }

        val vote = StrategyVoteResult(
            side = winSide,
            agreeing = winners,
            consensusCount = winners.size,
            hadConflict = longEntries.isNotEmpty() && shortEntries.isNotEmpty()
        )
        return WeightedVoteOutcome(vote, regime, longScore, shortScore, scoreStr, null, adaptive)
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)
}

package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.OrderflowSnapshot
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TrendCandle
import java.util.concurrent.ConcurrentHashMap

data class IntrabarCandidate(
    val symbol: String,
    val side: PositionSide,
    val strategy: StrategyId,
    val formingOpenTimeMs: Long,
    val progress: Double,
    val strongImpulse: Boolean,
    val evalSignalFrame: List<AnalyzedCandle>,
    val detail: String
)

/**
 * Evaluates live mid-candle (intrabar) setups across all timeframes without waiting solely
 * for bar close or skipping the initial candle after boot. Normalizes partial forming bar volume
 * and rate-limits duplicate attempts per (symbol, barOpenTime, side).
 */
object IntrabarEntryHelper {
    const val MIN_PROGRESS = 0.35
    const val IMPULSE_ATR_MULT = 1.40

    fun evaluateCandidate(
        symbol: String,
        closedSeries: List<AnalyzedCandle>,
        displaySeries: List<AnalyzedCandle>,
        trendFrame: List<TrendCandle>?,
        cfg: BotConfig,
        nowMs: Long,
        attemptCache: ConcurrentHashMap<String, Long>,
        strategies: List<TradingStrategy> = StrategyRegistry.build(cfg.activeStrategies),
        flow: OrderflowSnapshot? = null,
        fundingRate: Double? = null,
        btcSignalFrame: List<AnalyzedCandle>? = null,
        betaVsBtc: Double = 1.0,
        memoryWeightProvider: (StrategyId) -> Double = { 1.0 }
    ): IntrabarCandidate? {
        if (!cfg.intrabarEntryEnabled || strategies.isEmpty()) return null
        if (closedSeries.isEmpty() || displaySeries.size <= closedSeries.size) return null

        val formingAc = displaySeries.last()
        val prevClosedAc = closedSeries.last()
        val openTime = formingAc.candle.openTimeMs
        if (openTime <= prevClosedAc.candle.openTimeMs) return null

        val intervalMs = (cfg.activeProfile.intervalMinutes * 60_000L).coerceAtLeast(60_000L)
        val elapsedMs = (nowMs - openTime).coerceAtLeast(0L)
        val minElapsedMs = minOf(45_000L, (intervalMs * 0.25).toLong()).coerceAtLeast(15_000L)
        if (elapsedMs < minElapsedMs) return null

        val progress = (elapsedMs.toDouble() / intervalMs.toDouble()).coerceIn(0.0, 1.0)
        val atrVal = prevClosedAc.atr ?: formingAc.atr ?: 0.0
        val formingRange = (formingAc.candle.high - formingAc.candle.low).coerceAtLeast(0.0)
        val strongImpulse = atrVal > 0.0 && formingRange >= atrVal * IMPULSE_ATR_MULT
        if (progress < MIN_PROGRESS && !strongImpulse) return null

        val normVol = minOf(
            formingAc.candle.volume / progress.coerceIn(0.30, 1.0),
            formingAc.candle.volume * 2.5
        )
        val normalizedLast = formingAc.copy(candle = formingAc.candle.copy(volume = normVol))
        val evalSeries = displaySeries.dropLast(1) + normalizedLast

        val profile = cfg.activeProfile
        val found = strategies.associateWith { it.generateSignal(evalSeries, trendFrame, profile, cfg) }
        val preAdaptive = if (evalSeries.size >= 30) {
            AdaptiveRegimeDetector.detect(evalSeries, trendFrame?.lastOrNull(), cfg).name
        } else {
            RegimeRouter.detectRegime(evalSeries.last(), trendFrame?.lastOrNull(), cfg, symbol = symbol).name
        }
        val resolved = TradingEnginePipelineHelper.resolveVoteWithGrid(
            symbol = symbol,
            strategies = strategies,
            found = found,
            signalFrame = evalSeries,
            trendFrame = trendFrame,
            cfg = cfg,
            preAdaptiveLabel = preAdaptive,
            nowMs = nowMs,
            flow = flow,
            fundingRate = fundingRate,
            btcSignalFrame = btcSignalFrame,
            betaVsBtc = betaVsBtc,
            memoryWeightProvider = memoryWeightProvider
        )
        val vote = resolved.vote ?: return null
        val owner = vote.agreeing.firstOrNull() ?: return null

        val cacheKey = "${symbol.uppercase()}:$openTime:${vote.side.id}"
        val minReattemptMs = maxOf(90_000L, intervalMs / 4L)
        val prevAttempt = attemptCache[cacheKey]
        if (prevAttempt != null && (nowMs - prevAttempt) < minReattemptMs) return null

        attemptCache[cacheKey] = nowMs
        if (attemptCache.size > 128) {
            val cutoff = nowMs - intervalMs * 2L
            attemptCache.keys.toList().forEach { k ->
                if ((attemptCache[k] ?: 0L) < cutoff) attemptCache.remove(k)
            }
        }

        return IntrabarCandidate(
            symbol = symbol,
            side = vote.side,
            strategy = owner.id,
            formingOpenTimeMs = openTime,
            progress = progress,
            strongImpulse = strongImpulse,
            evalSignalFrame = evalSeries,
            detail = resolved.detail ?: "${vote.side.id} [${owner.id.shortCode}]"
        )
    }
}

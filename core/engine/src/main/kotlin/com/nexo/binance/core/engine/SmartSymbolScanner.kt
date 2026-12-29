package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.SmartScanPick
import java.util.Locale
import kotlin.math.max

/**
 * Ranks top Binance USDT-M pairs using deterministic cost-adjusted ATR headroom,
 * trend clarity (ADX), liquidity surge, spread, and funding pressure.
 */
object SmartSymbolScanner {
    val DEFAULT_WATCHLIST: List<String> = listOf(
        "BTCUSDT", "ETHUSDT", "SOLUSDT", "BNBUSDT", "XRPUSDT", "DOGEUSDT",
        "AVAXUSDT", "LINKUSDT", "ADAUSDT", "SUIUSDT", "ARBUSDT", "NEARUSDT"
    )
    val PINNED_ANCHORS: Set<String> = setOf("BTCUSDT", "ETHUSDT")

    fun rankWatchlist(
        seriesBySymbol: Map<String, List<AnalyzedCandle>>,
        telemetryBySymbol: Map<String, Pair<Double?, Double?>>,
        config: BotConfig,
        maxPicks: Int = 3,
        betaBySymbol: Map<String, Double> = emptyMap()
    ): List<SmartScanPick> {
        val cost = max(0.0002, SizingUtils.effectiveRoundTripCost(config).toDouble())
        val profile = config.activeProfile
        val minAtr = maxOf(config.minAtrPctBase * profile.atrScale, SizingUtils.minAtrForFee(config))
        val maxAtr = config.maxAtrPctBase * profile.atrScale

        return seriesBySymbol.entries.mapNotNull { (symbol, series) ->
            val last = series.lastOrNull() ?: return@mapNotNull null
            val atrPct = last.atrPct ?: return@mapNotNull null
            val adx = last.adx ?: 15.0
            val volRatio = last.volumeAvg?.takeIf { it > 0.0 }?.let { last.candle.volume / it } ?: 0.0
            val (funding, spread) = telemetryBySymbol[symbol] ?: (null to null)

            // Hard filter dead/zero-volume pairs (fixes Testnet Vol 0.0x picks) & excessive spread.
            if (last.candle.volume <= 0.0 || volRatio <= 0.10) return@mapNotNull null
            if (spread != null && spread > config.maxSpreadPct) return@mapNotNull null

            val headroom = atrPct / cost
            var score = headroom * 1.4

            // Reward sweet-spot volatility above the fee floor; penalize sub-fee dead pairs heavily.
            score += when {
                atrPct < minAtr -> -8.0
                !config.dangerMarketMode && atrPct > maxAtr * 1.35 -> -3.0
                else -> 4.0
            }

            // ADX bonus for clean directional regimes without overextension.
            score += when {
                adx in 20.0..38.0 -> 3.5
                adx > 38.0 -> 1.5
                else -> -0.5
            }

            // Liquidity expansion bonus.
            score += (volRatio.coerceIn(0.4, 2.5) - 1.0) * 2.0

            // Funding & spread drag penalty.
            if (funding != null) {
                score -= (kotlin.math.abs(funding) / config.maxFundingRateAbs.coerceAtLeast(0.0001)) * 1.5
            }
            if (spread != null) {
                score -= (spread / config.maxSpreadPct.coerceAtLeast(0.0001)) * 1.5
            }

            if (config.btcBetaMode && !symbol.equals("BTCUSDT", ignoreCase = true)) {
                val beta = betaBySymbol[symbol]
                if (beta != null) {
                    score += when {
                        beta >= 1.15 -> minOf(4.0, (beta - 1.0) * 4.5)
                        beta < 0.95 -> -4.0
                        else -> 0.0
                    }
                }
            }

            val betaSuffix = if (config.btcBetaMode) {
                betaBySymbol[symbol]?.let { String.format(Locale.US, " • β=%.2f", it) }.orEmpty()
            } else ""
            val reason = String.format(
                Locale.US,
                "ATR %.2f%% • ADX %.0f • Vol %.1fx • Score %.1f%s",
                atrPct * 100.0,
                adx,
                volRatio,
                score,
                betaSuffix
            )
            SmartScanPick(
                symbol = symbol,
                score = score,
                atrPct = atrPct,
                adx = adx,
                reason = reason
            )
        }.sortedByDescending { it.score }.take(maxPicks.coerceAtLeast(1))
    }

    /**
     * Hysteresis watchlist update: keeps liquid anchor symbols pinned and replaces
     * dynamic slots only when a challenger beats the incumbent by >= minScoreAdvantage.
     * Returns null when currentSymbols should stay unchanged (avoiding needless WS reconnects).
     */
    fun selectWithHysteresis(
        currentSymbols: List<String>,
        picks: List<SmartScanPick>,
        targetSize: Int = 3,
        minScoreAdvantage: Double = 2.0,
        pinnedSymbols: Set<String> = PINNED_ANCHORS,
        lockedSymbols: Set<String> = emptySet()
    ): List<String>? {
        if (picks.isEmpty()) return null
        val pickMap = picks.associateBy { it.symbol }
        val anchors = currentSymbols.filter { it in pinnedSymbols }.ifEmpty {
            picks.map { it.symbol }.filter { it in pinnedSymbols }
        }.take(2)
        val openLocks = currentSymbols.filter { it in lockedSymbols && it !in anchors }
        val result = (anchors + openLocks).toMutableList()
        val desiredCount = targetSize.coerceAtLeast(result.size.coerceAtLeast(1))

        val incumbents = currentSymbols.filter { it !in result }
        val challengers = picks.map { it.symbol }.filter { it !in result }

        for (inc in incumbents) {
            if (result.size >= desiredCount) break
            val incScore = pickMap[inc]?.score ?: Double.NEGATIVE_INFINITY
            val bestChallenger = challengers.firstOrNull { it !in result }
            val chalScore = bestChallenger?.let { pickMap[it]?.score } ?: Double.NEGATIVE_INFINITY
            if (bestChallenger != null && chalScore >= incScore + minScoreAdvantage) {
                result += bestChallenger
            } else {
                result += inc
            }
        }
        for (ch in challengers) {
            if (result.size >= desiredCount) break
            if (ch !in result) result += ch
        }
        return if (result == currentSymbols) null else result
    }

    /**
     * Counts consecutive cycles where all pinned anchors (BTC/ETH) have ATR below the fee floor;
     * after thresholdCycles (default 3), allows SmartSymbolScanner to rotate past anchors to Top-3 ATR/Cost alts.
     */
    fun evaluateAnchorSubFeeRotation(
        seriesBySymbol: Map<String, List<AnalyzedCandle>>,
        config: BotConfig,
        previousStreak: Int,
        thresholdCycles: Int = 3
    ): Pair<Int, Boolean> {
        val profile = config.activeProfile
        val feeFloor = maxOf(config.minAtrPctBase * profile.atrScale, SizingUtils.minAtrForFee(config))
        val anchorAtrs = PINNED_ANCHORS.mapNotNull { sym -> seriesBySymbol[sym]?.lastOrNull()?.atrPct }
        val allBelowFee = anchorAtrs.isNotEmpty() && anchorAtrs.all { it < feeFloor }
        val nextStreak = if (allBelowFee) previousStreak + 1 else 0
        return nextStreak to (nextStreak >= thresholdCycles)
    }
}

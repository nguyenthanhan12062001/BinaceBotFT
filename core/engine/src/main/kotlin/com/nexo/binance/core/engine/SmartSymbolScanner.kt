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

    fun rankWatchlist(
        seriesBySymbol: Map<String, List<AnalyzedCandle>>,
        telemetryBySymbol: Map<String, Pair<Double?, Double?>>,
        config: BotConfig,
        maxPicks: Int = 3
    ): List<SmartScanPick> {
        val cost = max(0.0002, SizingUtils.effectiveRoundTripCost(config).toDouble())
        val profile = config.activeProfile
        val minAtr = config.minAtrPctBase * profile.atrScale
        val maxAtr = config.maxAtrPctBase * profile.atrScale

        return seriesBySymbol.entries.mapNotNull { (symbol, series) ->
            val last = series.lastOrNull() ?: return@mapNotNull null
            val atrPct = last.atrPct ?: return@mapNotNull null
            val adx = last.adx ?: 15.0
            val volRatio = last.volumeAvg?.takeIf { it > 0.0 }?.let { last.candle.volume / it } ?: 1.0
            val (funding, spread) = telemetryBySymbol[symbol] ?: (null to null)

            if (spread != null && spread > config.maxSpreadPct) return@mapNotNull null

            val headroom = atrPct / cost
            var score = headroom * 1.4

            // Reward sweet-spot volatility inside strategy band, penalize dead or erratic spikes unless in Danger Mode.
            score += when {
                atrPct < minAtr -> -6.0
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

            val reason = String.format(
                Locale.US,
                "ATR %.2f%% • ADX %.0f • Vol %.1fx",
                atrPct * 100.0,
                adx,
                volRatio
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
}

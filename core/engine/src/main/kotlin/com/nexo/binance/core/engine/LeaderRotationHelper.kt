package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.PositionSide
import kotlin.math.sqrt

data class LeaderRankInfo(
    val symbol: String,
    val rank: Int,
    val total: Int,
    val rsScore: Double
) {
    val isTopLeader: Boolean get() = total >= 2 && (rank == 1 || rank <= maxOf(1, total / 3))
    val isBottomLaggard: Boolean get() = total >= 2 && (rank == total || rank > total - maxOf(1, total / 3))
}

/**
 * Cross-sectional Relative Strength Leader Rotation:
 * Ranks watchlist symbols by ATR-normalized excess return vs BTC over [lookbackBars].
 * Boosts Conviction & Sizing for top RS leaders (LONG) and bottom RS laggards (SHORT),
 * while penalizing weak counter-rank setups.
 */
object LeaderRotationHelper {

    fun rankWatchlist(
        analyzedBySymbol: Map<String, List<AnalyzedCandle>>,
        betaBySymbol: Map<String, Double> = emptyMap(),
        lookbackBars: Int = 24
    ): Map<String, LeaderRankInfo> {
        if (analyzedBySymbol.isEmpty()) return emptyMap()
        val btcSeries = analyzedBySymbol["BTCUSDT"]
        val btcZ = momentumZ(btcSeries, lookbackBars) ?: 0.0

        val rawScores = analyzedBySymbol.mapNotNull { (sym, series) ->
            val z = momentumZ(series, lookbackBars) ?: return@mapNotNull null
            val beta = (betaBySymbol[sym] ?: 1.0).coerceIn(0.4, 2.5)
            // Residual relative strength adjusted for excess beta over BTC
            val score = if (sym.equals("BTCUSDT", ignoreCase = true)) z else z - (beta - 1.0) * 0.35 * btcZ
            sym to score
        }.sortedByDescending { it.second }

        val total = rawScores.size
        if (total == 0) return emptyMap()
        return rawScores.mapIndexed { idx, (sym, score) ->
            sym to LeaderRankInfo(symbol = sym, rank = idx + 1, total = total, rsScore = score)
        }.toMap()
    }

    private fun momentumZ(series: List<AnalyzedCandle>?, lookbackBars: Int): Double? {
        if (series == null || series.size < 8) return null
        val tail = series.takeLast(lookbackBars.coerceAtLeast(8))
        val firstClose = tail.first().candle.close
        val last = tail.last()
        val lastClose = last.candle.close
        if (firstClose <= 0.0 || lastClose <= 0.0) return null
        val ret = (lastClose - firstClose) / firstClose
        val atrPct = maxOf(last.atrPct ?: 0.004, 0.001)
        return ret / (atrPct * sqrt(tail.size.toDouble()))
    }

    fun convictionAdjustment(
        side: PositionSide,
        rankInfo: LeaderRankInfo?,
        enabled: Boolean
    ): Pair<Int, String?> {
        if (!enabled || rankInfo == null || rankInfo.total < 3) return 0 to null
        return when {
            side == PositionSide.LONG && rankInfo.isTopLeader ->
                10 to "RS Leader #${rankInfo.rank}/${rankInfo.total}"
            side == PositionSide.SHORT && rankInfo.isBottomLaggard ->
                10 to "RS Laggard #${rankInfo.rank}/${rankInfo.total}"
            side == PositionSide.LONG && rankInfo.rank == rankInfo.total ->
                -12 to "đuối RS (#${rankInfo.rank}/${rankInfo.total})"
            side == PositionSide.SHORT && rankInfo.rank == 1 ->
                -12 to "ngược RS Leader (#1/${rankInfo.total})"
            else -> 0 to null
        }
    }

    fun sizeMultiplier(
        side: PositionSide,
        rankInfo: LeaderRankInfo?,
        enabled: Boolean
    ): Double {
        if (!enabled || rankInfo == null || rankInfo.total < 3) return 1.0
        return when {
            side == PositionSide.LONG && rankInfo.isTopLeader -> 1.15
            side == PositionSide.SHORT && rankInfo.isBottomLaggard -> 1.15
            side == PositionSide.LONG && rankInfo.rank == rankInfo.total -> 0.70
            side == PositionSide.SHORT && rankInfo.rank == 1 -> 0.70
            else -> 1.0
        }
    }
}

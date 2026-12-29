package com.nexo.binance.core.engine

import com.nexo.binance.core.model.ClosedTradeRecord
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.ceil

data class ExecutionSlippageReport(
    val sampleCount: Int,
    val p50SlippagePct: Double,
    val p75SlippagePct: Double,
    val p90SlippagePct: Double,
    val makerAttempts: Int,
    val makerFills: Int,
    val makerFillRatePct: Double?,
    val bySymbolP75Pct: Map<String, Double>
) {
    /** Recommended conservative slippage fraction (p75, clamped 0.01%..1.0%) once >= 5 samples exist. */
    fun recommendedSlippageRate(): BigDecimal? {
        if (sampleCount < 5 || p75SlippagePct <= 0.0) return null
        val frac = (p75SlippagePct / 100.0).coerceIn(0.0001, 0.01)
        return BigDecimal.valueOf(frac).setScale(5, RoundingMode.HALF_UP)
    }
}

object ExecutionFeedback {

    fun summarize(
        trades: List<ClosedTradeRecord>,
        makerFills: Int = 0,
        makerAttempts: Int = 0
    ): ExecutionSlippageReport {
        val samples = trades.mapNotNull { t ->
            val slip = when {
                t.slippagePct > 0.0 -> t.slippagePct
                t.expectedPrice > 0.0 && t.entryPrice > 0.0 ->
                    kotlin.math.abs(t.entryPrice - t.expectedPrice) / t.expectedPrice * 100.0
                else -> 0.0
            }
            if (slip > 0.0 && slip < 5.0) t.symbol to slip else null
        }
        val allSorted = samples.map { it.second }.sorted()
        val bySym = samples.groupBy({ it.first }, { it.second })
            .mapValues { (_, list) -> percentile(list.sorted(), 0.75) }
        val fillRate = if (makerAttempts > 0) (makerFills.toDouble() / makerAttempts.toDouble() * 100.0).coerceIn(0.0, 100.0) else null
        return ExecutionSlippageReport(
            sampleCount = allSorted.size,
            p50SlippagePct = percentile(allSorted, 0.50),
            p75SlippagePct = percentile(allSorted, 0.75),
            p90SlippagePct = percentile(allSorted, 0.90),
            makerAttempts = makerAttempts,
            makerFills = makerFills,
            makerFillRatePct = fillRate,
            bySymbolP75Pct = bySym
        )
    }

    private fun percentile(sorted: List<Double>, q: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = (ceil(q * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }
}

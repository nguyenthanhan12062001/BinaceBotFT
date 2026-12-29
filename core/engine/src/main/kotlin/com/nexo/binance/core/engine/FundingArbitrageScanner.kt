package com.nexo.binance.core.engine

import com.nexo.binance.core.model.FundingArbitrageOpportunity
import com.nexo.binance.core.model.OrderflowSnapshot
import kotlin.math.abs

/**
 * Identifies Delta-Neutral Funding Rate Arbitrage opportunities (Spot + Futures hedge).
 * Annualizes real Binance 8h funding rates (3 settlements/day * 365).
 */
object FundingArbitrageScanner {
    fun scan(
        liveFundingBySymbol: Map<String, Double>,
        orderflowBySymbol: Map<String, OrderflowSnapshot>,
        roundTripFeePct: Double = 0.0020,
        minAbsFundingRate: Double = 0.00015
    ): List<FundingArbitrageOpportunity> = liveFundingBySymbol.entries.mapNotNull { (sym, curRate) ->
        val avg7d = orderflowBySymbol[sym]?.fundingAvg7d ?: curRate
        val effectiveRate = curRate * 0.5 + avg7d * 0.5
        if (abs(effectiveRate) < minAbsFundingRate && abs(curRate) < minAbsFundingRate) return@mapNotNull null
        val aprPct = abs(effectiveRate) * 3.0 * 365.0 * 100.0
        val dailyPer1k = abs(effectiveRate) * 3.0 * 1000.0
        val breakEvenDays = if (dailyPer1k > 0.0) (roundTripFeePct * 1000.0) / dailyPer1k else 999.0
        val sideLabel = if (effectiveRate >= 0.0) "Long Spot + Short Perp" else "Short Spot/Borrow + Long Perp"
        FundingArbitrageOpportunity(
            symbol = sym,
            currentFundingRate = curRate,
            avgFunding7d = avg7d,
            annualizedAprPct = aprPct,
            recommendedSide = sideLabel,
            estDailyUsdPer1k = dailyPer1k,
            breakEvenDays = breakEvenDays
        )
    }.sortedByDescending { it.annualizedAprPct }
}

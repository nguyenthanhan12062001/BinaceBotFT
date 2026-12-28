package com.nexo.binance.core.engine

import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.EquityPoint
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TradeAnalytics
import kotlin.math.max
import kotlin.math.min

object AnalyticsCalculator {
    fun compute(trades: List<ClosedTradeRecord>, baseEquity: Double): TradeAnalytics {
        if (trades.isEmpty()) {
            return TradeAnalytics(
                totalTrades = 0,
                winRatePct = 0.0,
                profitFactor = 0.0,
                netPnl = 0.0,
                maxDrawdownPct = 0.0,
                equityCurve = emptyList(),
                strategyBreakdown = emptyMap()
            )
        }
        val sorted = trades.sortedBy { it.closeTimeMs }
        val wins = sorted.count { it.netPnl > 0.0 }
        val grossProfit = sorted.filter { it.netPnl > 0.0 }.sumOf { it.netPnl }
        val grossLoss = -sorted.filter { it.netPnl < 0.0 }.sumOf { it.netPnl }
        val pf = when {
            grossLoss > 0.0 -> min(grossProfit / grossLoss, 99.99)
            grossProfit > 0.0 -> 9.99
            else -> 0.0
        }

        var eq = baseEquity
        var peak = baseEquity
        var maxDdPct = 0.0
        val curve = mutableListOf<EquityPoint>()
        for (t in sorted) {
            eq += t.netPnl
            peak = max(peak, eq)
            val dd = if (peak > 0.0) ((peak - eq) / peak) * 100.0 else 0.0
            maxDdPct = max(maxDdPct, dd)
            curve += EquityPoint(t.closeTimeMs, eq, -dd)
        }

        val breakdown = StrategyId.entries.associateWith { stId ->
            sorted.filter { it.strategy == stId }.sumOf { it.netPnl }
        }

        return TradeAnalytics(
            totalTrades = sorted.size,
            winRatePct = (wins.toDouble() / sorted.size) * 100.0,
            profitFactor = pf,
            netPnl = sorted.sumOf { it.netPnl },
            maxDrawdownPct = maxDdPct,
            equityCurve = curve,
            strategyBreakdown = breakdown
        )
    }
}

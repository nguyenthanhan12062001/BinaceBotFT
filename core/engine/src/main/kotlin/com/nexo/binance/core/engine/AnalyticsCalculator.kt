package com.nexo.binance.core.engine

import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.EquityPoint
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.StrategyMetrics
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
                strategyBreakdown = emptyMap(),
                strategyMetrics = emptyMap()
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
        val metrics = StrategyId.entries.associateWith { stId ->
            computeStrategyMetrics(sorted.filter { it.strategy == stId }, baseEquity)
        }
        val avgMfe = sorted.map { it.mfePct }.average().takeIf { !it.isNaN() } ?: 0.0
        val avgMae = sorted.map { it.maePct }.average().takeIf { !it.isNaN() } ?: 0.0
        val totalFees = sorted.sumOf { it.feeUsdt }
        val feeDrag = if (grossProfit > 0.0) min((totalFees / grossProfit) * 100.0, 999.0) else 0.0
        val rValues = sorted.mapNotNull { t ->
            val riskEst = t.entryPrice * t.qty * t.slPct
            if (riskEst > 0.0) t.netPnl / riskEst else null
        }
        val expectancyR = if (rValues.isNotEmpty()) rValues.average() else 0.0

        return TradeAnalytics(
            totalTrades = sorted.size,
            winRatePct = (wins.toDouble() / sorted.size) * 100.0,
            profitFactor = pf,
            netPnl = sorted.sumOf { it.netPnl },
            maxDrawdownPct = maxDdPct,
            equityCurve = curve,
            strategyBreakdown = breakdown,
            strategyMetrics = metrics,
            avgMfePct = avgMfe,
            avgMaePct = avgMae,
            feeDragPct = feeDrag,
            expectancyR = expectancyR
        )
    }

    private fun computeStrategyMetrics(trades: List<ClosedTradeRecord>, baseEquity: Double): StrategyMetrics {
        if (trades.isEmpty()) return StrategyMetrics(0, 0.0, 0.0, 0.0, 0.0)
        val wins = trades.count { it.netPnl > 0.0 }
        val grossProfit = trades.filter { it.netPnl > 0.0 }.sumOf { it.netPnl }
        val grossLoss = -trades.filter { it.netPnl < 0.0 }.sumOf { it.netPnl }
        val pf = when {
            grossLoss > 0.0 -> min(grossProfit / grossLoss, 99.99)
            grossProfit > 0.0 -> 9.99
            else -> 0.0
        }
        var eq = baseEquity
        var peak = baseEquity
        var maxDd = 0.0
        for (t in trades) {
            eq += t.netPnl
            peak = max(peak, eq)
            val dd = if (peak > 0.0) ((peak - eq) / peak) * 100.0 else 0.0
            maxDd = max(maxDd, dd)
        }
        return StrategyMetrics(
            trades = trades.size,
            winRatePct = (wins.toDouble() / trades.size) * 100.0,
            profitFactor = pf,
            netPnl = trades.sumOf { it.netPnl },
            maxDrawdownPct = maxDd
        )
    }
}

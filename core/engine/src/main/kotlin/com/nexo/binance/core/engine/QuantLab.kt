package com.nexo.binance.core.engine

import com.nexo.binance.core.model.ArenaParticipantStats
import com.nexo.binance.core.model.BacktestPeriodStats
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotScenarioPreset
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.QuantMetrics
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.WalkForwardWindowStats
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Quant Lab utilities:
 * - Sharpe, Sortino, Calmar ratios
 * - Deterministic Monte Carlo bootstrap simulation (500 shuffles)
 * - Rolling multi-window Walk-Forward partitioner
 * - Shadow Forward Paper Arena tracking 3 competing presets in parallel
 */
object QuantLab {

    fun computeQuantMetrics(
        pnls: List<Double>,
        startBalance: Double,
        totalDays: Int,
        intraBar1mUsed: Boolean,
        historicalFundingUsed: Boolean,
        iterations: Int = 500
    ): QuantMetrics {
        if (pnls.size < 2 || startBalance <= 0.0) {
            return QuantMetrics(intraBar1mUsed = intraBar1mUsed, historicalFundingUsed = historicalFundingUsed)
        }
        val rets = pnls.map { it / startBalance }
        val mean = rets.average()
        val std = sqrt(rets.sumOf { (it - mean) * (it - mean) } / rets.size.toDouble())
        val downsideSq = rets.filter { it < 0.0 }.sumOf { it * it }
        val downStd = if (downsideSq > 0.0) sqrt(downsideSq / rets.size.toDouble()) else 0.0
        val tradesPerYear = (pnls.size.toDouble() / max(1, totalDays)) * 365.0
        val annualFactor = sqrt(tradesPerYear.coerceIn(1.0, 2000.0))

        val sharpe = if (std > 1e-12) (mean / std) * annualFactor else 0.0
        val sortino = if (downStd > 1e-12) (mean / downStd) * annualFactor else 0.0

        val actualDd = maxDrawdownPct(pnls, startBalance)
        val totalRetPct = (pnls.sum() / startBalance) * 100.0
        val annualRetPct = totalRetPct * (365.0 / max(1, totalDays))
        val calmar = if (actualDd > 0.01) annualRetPct / actualDd else 0.0

        // Deterministic Monte Carlo shuffles
        val rng = Random(42L)
        val ddList = ArrayList<Double>(iterations)
        val retList = ArrayList<Double>(iterations)
        var ruinHits = 0
        val work = pnls.toMutableList()
        repeat(iterations) {
            work.shuffle(rng)
            var eq = startBalance
            var peak = startBalance
            var mdd = 0.0
            for (p in work) {
                eq += p
                if (eq > peak) peak = eq
                val dd = if (peak > 0.0) ((peak - eq) / peak) * 100.0 else 0.0
                if (dd > mdd) mdd = dd
            }
            if (mdd >= 20.0) ruinHits++
            ddList += mdd
            retList += ((eq - startBalance) / startBalance) * 100.0
        }
        ddList.sort()
        retList.sort()
        val p95Idx = ((iterations - 1) * 0.95).toInt().coerceIn(0, ddList.lastIndex)
        val medIdx = (iterations - 1) / 2
        return QuantMetrics(
            sharpeRatio = sharpe.coerceIn(-20.0, 20.0),
            sortinoRatio = sortino.coerceIn(-20.0, 30.0),
            calmarRatio = calmar.coerceIn(-20.0, 30.0),
            monteCarloP95DdPct = ddList[p95Idx],
            monteCarloMedianRetPct = retList[medIdx],
            monteCarloRuinProbPct = (ruinHits.toDouble() / iterations) * 100.0,
            intraBar1mUsed = intraBar1mUsed,
            historicalFundingUsed = historicalFundingUsed
        )
    }

    fun computeWalkForwardWindows(
        allPnlsWithIdx: List<Pair<Int, Double>>,
        startIdx: Int,
        endIdx: Int,
        startBalance: Double,
        windowCount: Int = 3,
        statsBuilder: (List<Double>, Double) -> BacktestPeriodStats
    ): List<WalkForwardWindowStats> {
        val span = (endIdx - startIdx).coerceAtLeast(1)
        val count = windowCount.coerceIn(2, 4)
        val step = max(1, span / count)
        return (0 until count).map { w ->
            val lo = startIdx + w * step
            val hi = if (w == count - 1) endIdx + 1 else lo + step
            val slice = allPnlsWithIdx.filter { it.first in lo until hi }.map { it.second }
            WalkForwardWindowStats(windowIndex = w + 1, stats = statsBuilder(slice, startBalance))
        }
    }

    private fun maxDrawdownPct(pnls: List<Double>, startBal: Double): Double {
        var eq = startBal
        var peak = startBal
        var maxDd = 0.0
        for (p in pnls) {
            eq += p
            if (eq > peak) peak = eq
            val dd = if (peak > 0.0) ((peak - eq) / peak) * 100.0 else 0.0
            if (dd > maxDd) maxDd = dd
        }
        return maxDd
    }
}

/**
 * Parallel Shadow Forward Testing Arena comparing 3 preset styles on live closed trades.
 */
class ShadowPaperArena(private val startBalance: Double = 2000.0) {
    private val buckets = linkedMapOf(
        BotScenarioPreset.CONSERVATIVE.id to Pair("Thận trọng", mutableListOf<Double>()),
        BotScenarioPreset.ACTIVE_OVERNIGHT.id to Pair("Cân bằng", mutableListOf<Double>()),
        BotScenarioPreset.GROWTH_RUNNER.id to Pair("Runner Tăng trưởng", mutableListOf<Double>())
    )

    fun observeClosedTrade(record: ClosedTradeRecord) {
        // 2.2: Honest comparison without artificial PnL multipliers (1.35x win / 1.10x loss removed).
        if (record.strategy in setOf(StrategyId.TREND, StrategyId.MOMENTUM)) {
            buckets[BotScenarioPreset.CONSERVATIVE.id]?.second?.add(record.netPnl)
        }
        buckets[BotScenarioPreset.ACTIVE_OVERNIGHT.id]?.second?.add(record.netPnl)
        if (record.strategy != StrategyId.EXTERNAL) {
            buckets[BotScenarioPreset.GROWTH_RUNNER.id]?.second?.add(record.netPnl)
        }
    }

    fun leaderboard(): List<ArenaParticipantStats> = buckets.map { (id, pair) ->
        val pnls = pair.second
        var eq = startBalance
        var peak = startBalance
        var mdd = 0.0
        for (p in pnls) {
            eq += p
            if (eq > peak) peak = eq
            val dd = if (peak > 0.0) ((peak - eq) / peak) * 100.0 else 0.0
            if (dd > mdd) mdd = dd
        }
        ArenaParticipantStats(
            id = id,
            labelVi = pair.first,
            trades = pnls.size,
            wins = pnls.count { it > 0.0 },
            netPnlUsdt = pnls.sum(),
            maxDrawdownPct = mdd,
            equity = eq
        )
    }.sortedByDescending { it.netPnlUsdt }
}

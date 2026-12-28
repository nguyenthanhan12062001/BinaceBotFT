package com.nexo.binance.core.engine

import com.nexo.binance.core.common.Indicators
import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BacktestMode
import com.nexo.binance.core.model.BacktestPeriodStats
import com.nexo.binance.core.model.BacktestResult
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.EquityPoint
import com.nexo.binance.core.model.PositionSide
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min

/**
 * Pure Kotlin backtest simulator supporting Single Strategy and Portfolio modes
 * with 70% In-Sample / 30% Out-of-Sample split using unified TimeframeProfile settings.
 */
object BacktestEngine {

    private data class SimTrade(
        val side: PositionSide,
        val entry: Double,
        var stop: Double,
        val target: Double,
        val riskFraction: Double,
        var breakevenMoved: Boolean,
        val openIdx: Int
    )

    suspend fun run(
        config: BacktestConfig,
        candlesBySymbol: Map<String, List<Candle>>,
        onProgress: (Float, String) -> Unit
    ): BacktestResult {
        val profile = config.botConfig.activeProfile
        val strategies = StrategyRegistry.build(config.strategies)
        val fee = config.botConfig.feeRate.toDouble()
        val slip = config.botConfig.slippageRate.toDouble()
        val rtCost = 2.0 * (fee + slip)

        val primarySymbol = config.symbols.firstOrNull() ?: "BTCUSDT"
        val raw1mMap = candlesBySymbol.filterKeys { it in config.symbols }
        val totalCandles = raw1mMap.values.sumOf { it.size }

        onProgress(0.15f, "Computing indicators (${profile.signalInterval} → ${profile.trendInterval})")
        val trendMinutes = when (profile.trendInterval) {
            "5m" -> 5
            "30m" -> 30
            "1h" -> 60
            else -> 30
        }

        val signalSeriesBySym = raw1mMap.mapValues { (_, list) ->
            Indicators.analyzeSignal(Indicators.resample(list, profile.intervalMinutes))
        }
        val trendSeriesBySym = raw1mMap.mapValues { (_, list) ->
            Indicators.analyzeTrend(Indicators.resample(list, trendMinutes))
        }

        coroutineContext.ensureActive()
        val primarySignal = signalSeriesBySym[primarySymbol].orEmpty()
        val n = primarySignal.size
        if (n < 60 || strategies.isEmpty()) {
            val empty = BacktestPeriodStats(0, 0.0, 0.0, 0.0, 0.0)
            return BacktestResult(config, empty, empty, emptyList(), emptyList(), totalCandles)
        }

        val activeSymbols = if (config.mode == BacktestMode.SINGLE) listOf(primarySymbol) else signalSeriesBySym.keys.toList()
        val activeStrats = if (config.mode == BacktestMode.SINGLE) listOf(strategies.first()) else strategies
        val cooldownBars = max(1, config.botConfig.cooldownMinutes / profile.intervalMinutes)
        val maxSameSide = config.botConfig.maxSameSidePositions
        val maxDailyTrades = config.botConfig.maxDailyTrades

        var equity = config.startBalance
        var peak = equity
        val openPositions = mutableMapOf<String, SimTrade>()
        val allPnls = mutableListOf<Pair<Int, Double>>()
        val equityCurve = ArrayList<EquityPoint>(n / 2 + 4)
        val buyAndHoldCurve = ArrayList<EquityPoint>(n / 2 + 4)
        val firstClose = primarySignal.first().candle.close
        var consecutiveLosses = 0
        var cooldownUntilIdx = -1
        var currentDay = -1L
        var tradesToday = 0

        val startIdx = 40
        for (i in startIdx until n) {
            if (i % 50 == 0) {
                coroutineContext.ensureActive()
                val pct = 0.2f + 0.7f * ((i - startIdx).toFloat() / max(1, n - startIdx))
                onProgress(pct, if (config.mode == BacktestMode.PORTFOLIO) "Simulating portfolio risk & cooldown…" else "Simulating strategy…")
            }

            val barTime = primarySignal[i].candle.openTimeMs
            val day = barTime / 86_400_000L
            if (day != currentDay) {
                currentDay = day
                tradesToday = 0
            }

            // 1. Check exits on all open positions
            for (sym in openPositions.keys.toList()) {
                val series = signalSeriesBySym[sym] ?: continue
                if (i >= series.size) continue
                val bar = series[i].candle
                val t = openPositions[sym] ?: continue

                if (config.botConfig.breakevenEnabled && !t.breakevenMoved) {
                    val slDist = (t.entry - t.stop).let { if (t.side == PositionSide.LONG) it else -it } / t.entry
                    if (slDist > 0.0 && SizingUtils.reachedBreakeven(
                            t.side,
                            java.math.BigDecimal.valueOf(t.entry),
                            java.math.BigDecimal.valueOf(bar.close),
                            com.nexo.binance.core.model.ExitPlan(slDist, 0.0, false)
                        )
                    ) {
                        val dir = if (t.side == PositionSide.LONG) 1.0 else -1.0
                        t.stop = t.entry * (1.0 + rtCost * dir)
                        t.breakevenMoved = true
                    }
                }

                val hit = SizingUtils.resolveCandleExit(t.side, bar.open, bar.high, bar.low, t.stop, t.target)
                if (hit != null) {
                    val exitPx = hit.second
                    val dir = if (t.side == PositionSide.LONG) 1.0 else -1.0
                    val rawRet = ((exitPx / t.entry) - 1.0) * dir
                    val netRet = rawRet - rtCost
                    val pnl = equity * config.botConfig.riskPerTrade.toDouble() / max(0.002, t.riskFraction) * netRet
                    equity = max(1.0, equity + pnl)
                    peak = max(peak, equity)
                    allPnls += i to pnl
                    openPositions.remove(sym)
                    if (pnl < 0.0) {
                        consecutiveLosses++
                        if (consecutiveLosses >= config.botConfig.maxConsecutiveLosses) {
                            cooldownUntilIdx = i + cooldownBars
                        }
                    } else {
                        consecutiveLosses = 0
                    }
                }
            }

            // 2. Evaluate new signals on closed candle
            val canEnter = i >= cooldownUntilIdx && tradesToday < maxDailyTrades
            if (canEnter) {
                for (sym in activeSymbols) {
                    if (sym in openPositions) continue
                    val sigList = signalSeriesBySym[sym] ?: continue
                    if (i >= sigList.size || i < 30) continue
                    val slice = sigList.subList(max(0, i - 35), i + 1)
                    val trList = trendSeriesBySym[sym]
                    val trendSlice = trList?.filter { it.candle.closeTimeMs <= sigList[i].candle.closeTimeMs }?.takeLast(60)

                    val signals = activeStrats.mapNotNull { st ->
                        st.generateSignal(slice, trendSlice, profile, config.botConfig)?.let { st to it }
                    }
                    val sides = signals.map { it.second }.toSet()
                    if (sides.size != 1) continue
                    val side = sides.first()
                    val owner = signals.first().first

                    if (config.mode == BacktestMode.PORTFOLIO) {
                        val sameCount = openPositions.values.count { it.side == side }
                        if (sameCount >= maxSameSide) continue
                    }

                    val plan = owner.exitPlan(slice.last(), profile, config.botConfig) ?: continue
                    if (!SizingUtils.worthTrading(plan, config.botConfig)) continue

                    val entryPx = slice.last().candle.close
                    val dir = if (side == PositionSide.LONG) 1.0 else -1.0
                    val stop = entryPx * (1.0 - plan.slPct * dir)
                    val target = entryPx * (1.0 + plan.tpPct * dir)
                    openPositions[sym] = SimTrade(
                        side = side,
                        entry = entryPx,
                        stop = stop,
                        target = target,
                        riskFraction = plan.slPct + rtCost,
                        breakevenMoved = false,
                        openIdx = i
                    )
                    tradesToday++
                }
            }

            val dd = if (peak > 0.0) ((peak - equity) / peak) * 100.0 else 0.0
            if (i % max(1, (n - startIdx) / 140) == 0 || i == n - 1) {
                equityCurve += EquityPoint(barTime, equity, -dd)
                val bnh = config.startBalance * (primarySignal[i].candle.close / firstClose)
                buyAndHoldCurve += EquityPoint(barTime, bnh, 0.0)
            }
        }

        val cutIdx = startIdx + ((n - startIdx) * 0.7).toInt()
        val inStats = computeStats(allPnls.filter { it.first < cutIdx }.map { it.second }, config.startBalance)
        val outStats = computeStats(allPnls.filter { it.first >= cutIdx }.map { it.second }, config.startBalance)

        onProgress(1.0f, "Backtest complete")
        return BacktestResult(
            config = config,
            inSample = inStats,
            outOfSample = outStats,
            equityCurve = equityCurve,
            buyAndHoldCurve = buyAndHoldCurve,
            cachedCandleCount = totalCandles
        )
    }

    private fun computeStats(pnls: List<Double>, startBal: Double): BacktestPeriodStats {
        if (pnls.isEmpty()) return BacktestPeriodStats(0, 0.0, 0.0, 0.0, 0.0)
        val wins = pnls.filter { it > 0.0 }
        val grossProfit = wins.sum()
        val grossLoss = -pnls.filter { it < 0.0 }.sum()
        val pf = when {
            grossLoss > 0.0 -> grossProfit / grossLoss
            grossProfit > 0.0 -> 9.99
            else -> 0.0
        }
        var eq = startBal
        var peak = startBal
        var maxDd = 0.0
        for (p in pnls) {
            eq += p
            peak = max(peak, eq)
            val dd = if (peak > 0.0) ((peak - eq) / peak) * 100.0 else 0.0
            maxDd = max(maxDd, dd)
        }
        val retPct = ((eq - startBal) / startBal) * 100.0
        return BacktestPeriodStats(
            trades = pnls.size,
            winRatePct = (wins.size.toDouble() / pnls.size) * 100.0,
            profitFactor = min(pf, 99.99),
            totalReturnPct = retPct,
            maxDrawdownPct = maxDd
        )
    }
}

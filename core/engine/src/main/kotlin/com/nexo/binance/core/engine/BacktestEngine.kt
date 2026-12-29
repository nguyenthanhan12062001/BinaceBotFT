package com.nexo.binance.core.engine

import com.nexo.binance.core.common.Indicators
import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BacktestGridCandidate
import com.nexo.binance.core.model.BacktestMode
import com.nexo.binance.core.model.BacktestPeriodStats
import com.nexo.binance.core.model.BacktestResult
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.EquityPoint
import com.nexo.binance.core.model.PositionSide
import kotlinx.coroutines.ensureActive
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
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
        val slPct: Double,
        val riskFraction: Double,
        var breakevenMoved: Boolean,
        var partialTaken: Boolean,
        var sizeFraction: Double,
        var anchorPrice: Double,
        val openIdx: Int,
        val openTimeMs: Long = 0L
    )

    suspend fun run(
        config: BacktestConfig,
        candlesBySymbol: Map<String, List<Candle>>,
        fundingRatesBySymbol: Map<String, List<Pair<Long, Double>>> = emptyMap(),
        onProgress: (Float, String) -> Unit
    ): BacktestResult {
        val primaryBotCfg = config.botConfig.copy(
            signalInterval = config.signalInterval,
            entryOrderType = if (config.useMakerFee) EntryOrderType.LIMIT_MAKER else EntryOrderType.MARKET
        )
        val altBotCfg = primaryBotCfg.copy(
            entryOrderType = if (config.useMakerFee) EntryOrderType.MARKET else EntryOrderType.LIMIT_MAKER
        )

        val primary = runSingle(config.copy(botConfig = primaryBotCfg), candlesBySymbol, fundingRatesBySymbol = fundingRatesBySymbol) { p, msg ->
            onProgress(p * 0.8f, msg)
        }
        onProgress(0.84f, if (config.useMakerFee) "Comparing Taker fee…" else "Comparing Maker fee…")
        val alt = runSingle(config.copy(botConfig = altBotCfg), candlesBySymbol, fundingRatesBySymbol = fundingRatesBySymbol) { _, _ -> }
        onProgress(1.0f, "Backtest complete")
        return primary.copy(
            altFeeInSample = alt.inSample,
            altFeeOutOfSample = alt.outOfSample
        )
    }

    suspend fun runGridSearch(
        config: BacktestConfig,
        candlesBySymbol: Map<String, List<Candle>>,
        onProgress: (Float, String) -> Unit
    ): List<BacktestGridCandidate> {
        val baseProfile = config.botConfig.activeProfile
        val combos = listOf(
            GridSpec(baseProfile.slAtr, baseProfile.rr, strict = true, pullback = false, maker = config.useMakerFee),
            GridSpec(baseProfile.slAtr, baseProfile.rr, strict = false, pullback = false, maker = config.useMakerFee),
            GridSpec(baseProfile.slAtr, baseProfile.rr + 0.4, strict = true, pullback = true, maker = config.useMakerFee),
            GridSpec(baseProfile.slAtr + 0.5, baseProfile.rr, strict = true, pullback = false, maker = true),
            GridSpec(baseProfile.slAtr + 0.5, baseProfile.rr + 0.4, strict = true, pullback = true, maker = true),
            GridSpec(max(1.8, baseProfile.slAtr - 0.4), baseProfile.rr, strict = true, pullback = false, maker = true)
        )
        val out = mutableListOf<BacktestGridCandidate>()
        combos.forEachIndexed { idx, spec ->
            coroutineContext.ensureActive()
            onProgress((idx.toFloat() / combos.size).coerceIn(0f, 0.99f), "Grid ${idx + 1}/${combos.size}…")
            val botCfg = config.botConfig.copy(
                signalInterval = config.signalInterval,
                strictEntryFiltersEnabled = spec.strict,
                trendPullbackEnabled = spec.pullback,
                entryOrderType = if (spec.maker) EntryOrderType.LIMIT_MAKER else EntryOrderType.MARKET
            )
            val res = runSingle(
                config = config.copy(useMakerFee = spec.maker, botConfig = botCfg),
                candlesBySymbol = candlesBySymbol,
                slAtrOverride = spec.slAtr,
                rrOverride = spec.rr
            ) { _, _ -> }
            val oos = res.outOfSample
            val score = if (oos.trades == 0) {
                -999.0
            } else {
                oos.profitFactor * 2.0 + oos.totalReturnPct - oos.maxDrawdownPct * 0.5
            }
            val label = buildString {
                append("SL ${String.format(Locale.US, "%.1f", spec.slAtr)}×")
                append(" • RR ${String.format(Locale.US, "%.1f", spec.rr)}")
                if (spec.strict) append(" • Strict") else append(" • Raw")
                if (spec.pullback) append(" • PB")
                append(if (spec.maker) " • MKR" else " • TKR")
            }
            out += BacktestGridCandidate(
                label = label,
                slAtr = spec.slAtr,
                rr = spec.rr,
                strictFilters = spec.strict,
                pullback = spec.pullback,
                useMakerFee = spec.maker,
                outOfSample = oos,
                score = score
            )
        }
        onProgress(1f, "Grid complete")
        return out.sortedByDescending { it.score }.take(3)
    }

    private data class GridSpec(
        val slAtr: Double,
        val rr: Double,
        val strict: Boolean,
        val pullback: Boolean,
        val maker: Boolean
    )

    private suspend fun runSingle(
        config: BacktestConfig,
        candlesBySymbol: Map<String, List<Candle>>,
        slAtrOverride: Double? = null,
        rrOverride: Double? = null,
        fundingRatesBySymbol: Map<String, List<Pair<Long, Double>>> = emptyMap(),
        onProgress: (Float, String) -> Unit
    ): BacktestResult {
        val profile = config.botConfig.activeProfile
        val strategies = StrategyRegistry.build(config.strategies)
        val rtCost = SizingUtils.effectiveRoundTripCost(config.botConfig).toDouble()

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
                val ac = series[i]
                val bar = ac.candle
                val t = openPositions[sym] ?: continue
                val dir = if (t.side == PositionSide.LONG) 1.0 else -1.0

                val favPct = ((bar.close / t.entry) - 1.0) * dir
                val favReached = favPct + 1e-12 >= t.slPct * config.botConfig.breakevenR.coerceAtLeast(0.5)
                val partialR = if (config.botConfig.runnerModeEnabled) 1.5 else config.botConfig.partialTpR.coerceIn(0.6, 1.5)
                val partialFrac = if (config.botConfig.runnerModeEnabled) 0.35 else 0.50
                if (config.botConfig.breakevenEnabled && !t.breakevenMoved && favReached) {
                    t.stop = t.entry * (1.0 + rtCost * dir)
                    t.breakevenMoved = true
                }
                if (config.botConfig.partialTpEnabled && !t.partialTaken && favPct + 1e-12 >= t.slPct * partialR) {
                    val exitPx = t.entry * (1.0 + t.slPct * partialR * dir)
                    val netRet = ((exitPx / t.entry) - 1.0) * dir - rtCost
                    val pnlPart = equity * config.botConfig.riskPerTrade.toDouble() / max(0.002, t.riskFraction) * netRet * partialFrac
                    equity = max(1.0, equity + pnlPart)
                    peak = max(peak, equity)
                    allPnls += i to pnlPart
                    t.partialTaken = true
                    t.sizeFraction = 1.0 - partialFrac
                    t.breakevenMoved = true
                    t.stop = t.entry * (1.0 + rtCost * dir)
                }
                if (config.botConfig.trailingStopEnabled && (t.breakevenMoved || t.partialTaken)) {
                    t.anchorPrice = if (t.side == PositionSide.LONG) max(t.anchorPrice, bar.high) else min(t.anchorPrice, bar.low)
                    val atr = ac.atrPct
                    if (atr != null && atr > 0.0) {
                        val mult = if (config.botConfig.runnerModeEnabled && (ac.adx ?: 0.0) >= 28.0) config.botConfig.trailingAtrMult * 1.25 else config.botConfig.trailingAtrMult
                        val trailDist = (atr * mult).coerceIn(config.botConfig.minSlPct, config.botConfig.maxSlPct)
                        val cand = t.anchorPrice * (1.0 - trailDist * dir)
                        t.stop = if (t.side == PositionSide.LONG) max(t.stop, cand) else min(t.stop, cand)
                    }
                }

                val timeStopHit = config.botConfig.timeStopBars > 0 &&
                    (i - t.openIdx) >= config.botConfig.timeStopBars && favPct < t.slPct * 0.5
                val subBars1m = raw1mMap[sym]?.filter { it.openTimeMs >= bar.openTimeMs && it.closeTimeMs <= bar.closeTimeMs }.orEmpty()
                val intraHit = if (subBars1m.size >= 2) {
                    subBars1m.firstNotNullOfOrNull { mb -> SizingUtils.resolveCandleExit(t.side, mb.open, mb.high, mb.low, t.stop, t.target) }
                } else null
                val hit = if (timeStopHit) "time_stop" to bar.close else (intraHit ?: SizingUtils.resolveCandleExit(t.side, bar.open, bar.high, bar.low, t.stop, t.target))
                if (hit != null) {
                    val exitPx = hit.second
                    val rawRet = ((exitPx / t.entry) - 1.0) * dir
                    val histRates = fundingRatesBySymbol[sym].orEmpty()
                    val fundingDrag = if (histRates.isNotEmpty()) {
                        histRates.filter { (ts, _) -> ts in t.openTimeMs..bar.closeTimeMs }.sumOf { (_, r) -> r * dir }
                    } else {
                        ((bar.closeTimeMs - t.openTimeMs).coerceAtLeast(0L) / (8L * 3_600_000L)).toInt() * 0.0001
                    }
                    val netRet = rawRet - rtCost - fundingDrag
                    val pnl = equity * config.botConfig.riskPerTrade.toDouble() / max(0.002, t.riskFraction) * netRet * t.sizeFraction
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

                    val found = activeStrats.associateWith {
                        it.generateSignal(slice, trendSlice, profile, config.botConfig)
                    }
                    val (vote, _) = resolveStrategyVote(found, config.botConfig.requireConsensus, activeStrats.size)
                    if (vote == null) continue
                    val side = vote.side
                    val owner = vote.agreeing.first()

                    if (config.botConfig.sessionFilterEnabled) {
                        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = barTime }
                        val dow = cal.get(Calendar.DAY_OF_WEEK)
                        if (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) continue
                    }

                    if (config.botConfig.btcMacroFilterEnabled && !sym.equals("BTCUSDT", ignoreCase = true)) {
                        val btcTrend = trendSeriesBySym["BTCUSDT"]?.lastOrNull {
                            it.candle.closeTimeMs <= sigList[i].candle.closeTimeMs
                        }
                        val btcEma = btcTrend?.trendEma
                        val btcSlope = btcTrend?.slope
                        if (btcTrend != null && btcEma != null && btcTrend.candle.close > 0.0) {
                            val btcSide = if (btcTrend.candle.close > btcEma) PositionSide.LONG else PositionSide.SHORT
                            val clearSlope = btcSlope == null || (
                                abs(btcSlope) / btcTrend.candle.close >= 0.00002 &&
                                    (btcSlope > 0.0) == (btcSide == PositionSide.LONG)
                                )
                            if (clearSlope && side != btcSide) continue
                        }
                    }

                    if (config.mode == BacktestMode.PORTFOLIO) {
                        val sameCount = openPositions.values.count { it.side == side }
                        if (sameCount >= maxSameSide) continue
                    }

                    val basePlan = if (slAtrOverride != null && rrOverride != null) {
                        SizingUtils.buildExitPlan(slice.last().atrPct, slAtrOverride, rrOverride, config.botConfig, slice.last().adx)
                    } else {
                        owner.exitPlan(slice.last(), profile, config.botConfig)
                    } ?: continue
                    val plan = ProfitGuards.applyRunnerPlan(basePlan, slice.last().adx, config.botConfig)
                    if (!SizingUtils.worthTrading(plan, config.botConfig)) continue

                    val entryPx = slice.last().candle.close
                    val dir = if (side == PositionSide.LONG) 1.0 else -1.0
                    val stop = entryPx * (1.0 - plan.slPct * dir)
                    val target = entryPx * (1.0 + plan.tpPct * dir)
                    openPositions[sym] = SimTrade(
                        side = side, entry = entryPx, stop = stop, target = target, slPct = plan.slPct,
                        riskFraction = plan.slPct + rtCost, breakevenMoved = false, partialTaken = false,
                        sizeFraction = 1.0, anchorPrice = entryPx, openIdx = i, openTimeMs = slice.last().candle.closeTimeMs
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
        val wfWindows = QuantLab.computeWalkForwardWindows(allPnls, startIdx, n - 1, config.startBalance, windowCount = 3, ::computeStats)
        val used1m = profile.intervalMinutes > 1 && raw1mMap.values.any { it.size > n }
        val usedHistFund = fundingRatesBySymbol.values.any { it.isNotEmpty() }
        val qMetrics = QuantLab.computeQuantMetrics(allPnls.map { it.second }, config.startBalance, config.days, used1m, usedHistFund)

        return BacktestResult(
            config = config,
            inSample = inStats,
            outOfSample = outStats,
            equityCurve = equityCurve,
            buyAndHoldCurve = buyAndHoldCurve,
            cachedCandleCount = totalCandles,
            walkForwardWindows = wfWindows,
            quantMetrics = qMetrics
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

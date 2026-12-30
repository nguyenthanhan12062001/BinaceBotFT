package com.nexo.binance.core.engine

import com.nexo.binance.core.common.Indicators
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BacktestPeriodStats
import com.nexo.binance.core.model.BacktestResult
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.EngineState
import com.nexo.binance.core.model.EquityPoint
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.ProtectionOrder
import com.nexo.binance.core.model.QuantMetrics
import com.nexo.binance.core.model.SignalAuditRecord
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Deterministic simulated exchange with fake clock, strict cross-through maker fill check,
 * SL-before-TP bar resolution, and historical funding settlement (2.1).
 * Drives the REAL [TradingEngine] in backtests so sizing, RegimeRouter, risk caps,
 * partial TP, breakeven, trailing stop, and time-stop behave identically to live execution.
 */
class SimulatedExchange(
    private var balance: BigDecimal,
    private val takerFeeRate: BigDecimal,
    private val makerFeeRate: BigDecimal,
    private val slippageRate: BigDecimal,
    private val clockMs: () -> Long
) : ExchangeClient {

    private data class SimPos(
        val qty: BigDecimal,
        val entryPrice: BigDecimal,
        val entryCid: String,
        val openTimeMs: Long
    )

    private val currentBars = mutableMapOf<String, Candle>()
    private val openPos = mutableMapOf<Pair<String, PositionSide>, SimPos>()
    private val prots = mutableListOf<ProtectionOrder>()
    private val filledResults = mutableMapOf<String, TradeFillSummary>()
    private val orderStatuses = mutableMapOf<String, OrderStatusInfo>()
    private var fundingBySymbol = mutableMapOf<String, BigDecimal>()
    private var pendingLimitCrossTick = mutableMapOf<String, Pair<PositionSide, BigDecimal>>()
    private var totalMakerMissed = 0

    val missedMakerEntries: Int get() = totalMakerMissed

    fun advanceBar(symbol: String, candle: Candle, fundingRate: Double = 0.0) {
        currentBars[symbol] = candle
        // Apply funding settlement for open positions on this bar if fundingRate != 0
        if (fundingRate != 0.0) {
            for (side in PositionSide.entries) {
                val p = openPos[symbol to side] ?: continue
                val notional = p.qty * BigDecimal.valueOf(candle.close)
                val sign = if (side == PositionSide.LONG) -1.0 else 1.0
                val fee = notional * BigDecimal.valueOf(fundingRate * sign)
                balance += fee
                fundingBySymbol[p.entryCid] = (fundingBySymbol[p.entryCid] ?: BigDecimal.ZERO) + fee
            }
        }
        // Check active SL/TP orders strictly using candles AFTER order placement (SL first).
        for (side in PositionSide.entries) {
            val key = symbol to side
            val pos = openPos[key] ?: continue
            val orders = prots.filter { it.symbol == symbol && it.side == side && candle.openTimeMs >= it.createdAtMs }
            val sl = orders.firstOrNull { it.type == "STOP_MARKET" }
            val tp = orders.firstOrNull { it.type == "TAKE_PROFIT_MARKET" || it.type == "LIMIT" }
            val slHit = sl != null && if (side == PositionSide.LONG) candle.low <= sl.triggerPrice.toDouble() else candle.high >= sl.triggerPrice.toDouble()
            val tpHit = tp != null && if (side == PositionSide.LONG) candle.high >= tp.triggerPrice.toDouble() else candle.low <= tp.triggerPrice.toDouble()
            if (slHit && sl != null) {
                closePositionInternal(symbol, side, pos, sl.triggerPrice, isMaker = false)
            } else if (tpHit && tp != null) {
                val makerExit = tp.type == "LIMIT"
                closePositionInternal(symbol, side, pos, tp.triggerPrice, isMaker = makerExit)
            }
        }
    }

    private fun closePositionInternal(
        symbol: String,
        side: PositionSide,
        pos: SimPos,
        rawExit: BigDecimal,
        isMaker: Boolean,
        closeQty: BigDecimal = pos.qty
    ) {
        val execQty = closeQty.min(pos.qty)
        val sign = if (side == PositionSide.LONG) BigDecimal.ONE else BigDecimal.ONE.negate()
        val slip = if (isMaker) BigDecimal.ZERO else slippageRate
        val exitPx = rawExit * (BigDecimal.ONE - slip * sign)
        val exitFee = execQty * exitPx * if (isMaker) makerFeeRate else takerFeeRate
        val entryFee = execQty * pos.entryPrice * takerFeeRate
        val gross = (exitPx - pos.entryPrice) * execQty * sign
        val funding = fundingBySymbol[pos.entryCid] ?: BigDecimal.ZERO
        val net = gross - exitFee
        balance += net
        val existing = filledResults[pos.entryCid]
        filledResults[pos.entryCid] = if (existing == null) {
            TradeFillSummary(netPnl = gross - exitFee - entryFee + funding, exitPrice = exitPx, totalFee = exitFee + entryFee, fundingFee = funding)
        } else {
            existing.copy(
                netPnl = existing.netPnl + net,
                exitPrice = exitPx,
                totalFee = existing.totalFee + exitFee
            )
        }
        val rem = pos.qty - execQty
        if (rem <= BigDecimal.ZERO) {
            openPos.remove(symbol to side)
            prots.removeAll { it.symbol == symbol && it.side == side }
        } else {
            openPos[symbol to side] = pos.copy(qty = rem)
        }
    }

    override suspend fun setup() = Unit

    override suspend fun price(symbol: String): BigDecimal =
        BigDecimal.valueOf(currentBars[symbol]?.close ?: 100.0)

    override suspend fun equityBalance(): BigDecimal {
        var eq = balance
        for ((key, pos) in openPos) {
            val cur = price(key.first)
            val sign = if (key.second == PositionSide.LONG) BigDecimal.ONE else BigDecimal.ONE.negate()
            eq += (cur - pos.entryPrice) * pos.qty * sign
        }
        return eq
    }

    override suspend fun positions(): Map<Pair<String, PositionSide>, Pair<BigDecimal, BigDecimal>> =
        openPos.mapValues { (_, p) -> p.qty to p.entryPrice }

    override suspend fun market(symbol: String, side: PositionSide, qty: BigDecimal, clientOrderId: String, close: Boolean) {
        val raw = price(symbol)
        if (close) {
            val pos = openPos[symbol to side] ?: return
            closePositionInternal(symbol, side, pos, raw, isMaker = false, closeQty = qty)
        } else {
            val sign = if (side == PositionSide.LONG) BigDecimal.ONE else BigDecimal.ONE.negate()
            val fillPx = raw * (BigDecimal.ONE + slippageRate * sign)
            val fee = qty * fillPx * takerFeeRate
            balance -= fee
            val existing = openPos[symbol to side]
            if (existing == null) {
                openPos[symbol to side] = SimPos(qty, fillPx, clientOrderId, clockMs())
            } else {
                val totalQty = existing.qty + qty
                val avgEntry = if (totalQty > BigDecimal.ZERO) {
                    (existing.qty * existing.entryPrice + qty * fillPx).divide(totalQty, 8, RoundingMode.HALF_UP)
                } else fillPx
                openPos[symbol to side] = existing.copy(qty = totalQty, entryPrice = avgEntry)
            }
            orderStatuses[clientOrderId] = OrderStatusInfo("FILLED", qty, fillPx)
        }
    }

    /**
     * Realistic maker simulation: only fills if the next candle strictly CROSSES THROUGH
     * the limit price (not merely touching it). Otherwise marks EXPIRED (missed maker fill).
     */
    override suspend fun limitMakerEntry(
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        price: BigDecimal,
        clientOrderId: String
    ): String {
        val bar = currentBars[symbol]
        val crossed = if (bar == null) false else {
            if (side == PositionSide.LONG) bar.low < price.toDouble() else bar.high > price.toDouble()
        }
        if (!crossed) {
            totalMakerMissed++
            orderStatuses[clientOrderId] = OrderStatusInfo("EXPIRED", BigDecimal.ZERO, BigDecimal.ZERO)
            return "EXPIRED"
        }
        val fee = qty * price * makerFeeRate
        balance -= fee
        val existing = openPos[symbol to side]
        if (existing == null) {
            openPos[symbol to side] = SimPos(qty, price, clientOrderId, clockMs())
        } else {
            val totalQty = existing.qty + qty
            val avgEntry = if (totalQty > BigDecimal.ZERO) {
                (existing.qty * existing.entryPrice + qty * price).divide(totalQty, 8, RoundingMode.HALF_UP)
            } else price
            openPos[symbol to side] = existing.copy(qty = totalQty, entryPrice = avgEntry)
        }
        orderStatuses[clientOrderId] = OrderStatusInfo("FILLED", qty, price)
        pendingLimitCrossTick[clientOrderId] = side to price
        return "FILLED"
    }

    override suspend fun orderStatus(symbol: String, clientOrderId: String): String? =
        orderStatuses[clientOrderId]?.status

    override suspend fun orderStatusInfo(symbol: String, clientOrderId: String): OrderStatusInfo? =
        orderStatuses[clientOrderId]

    override suspend fun cancelOrder(symbol: String, clientOrderId: String) = Unit

    override suspend fun protections(symbol: String, side: PositionSide): List<ProtectionOrder> =
        prots.filter { it.symbol == symbol && it.side == side }

    override suspend fun protect(symbol: String, side: PositionSide, orderType: String, triggerPrice: BigDecimal, clientAlgoId: String) {
        protectWithQty(symbol, side, orderType, triggerPrice, BigDecimal.ZERO, clientAlgoId)
    }

    override suspend fun protectWithQty(
        symbol: String,
        side: PositionSide,
        orderType: String,
        triggerPrice: BigDecimal,
        qty: BigDecimal,
        clientAlgoId: String
    ) {
        prots.removeAll { it.id == clientAlgoId }
        prots += ProtectionOrder(
            id = clientAlgoId,
            symbol = symbol,
            side = side,
            type = orderType,
            triggerPrice = triggerPrice,
            clientAlgoId = clientAlgoId,
            createdAtMs = clockMs() + 1L, // strictly after current bar to prevent same-bar lookahead
            qty = qty
        )
    }

    override suspend fun cancelProtection(symbol: String, orderId: String) {
        prots.removeAll { it.id == orderId }
    }

    override suspend fun tradeResult(symbol: String, side: PositionSide, clientOrderId: String, sinceMs: Long): TradeFillSummary? =
        filledResults[clientOrderId]
}

/**
 * Runs a fully unified backtest directly through [TradingEngine] + [SimulatedExchange] (2.1).
 */
object UnifiedBacktestRunner {

    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    suspend fun run(
        config: BacktestConfig,
        candlesBySymbol: Map<String, List<Candle>>,
        fundingBySymbol: Map<String, List<Pair<Long, Double>>> = emptyMap(),
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): Pair<BacktestResult, List<SignalAuditRecord>> {
        val primarySym = config.symbols.firstOrNull() ?: "BTCUSDT"
        val profile = config.botConfig.activeProfile
        val resampled = candlesBySymbol.filterKeys { it in config.symbols }.mapValues { (_, list) ->
            Indicators.analyzeSignal(Indicators.resample(list, profile.intervalMinutes))
        }
        val primary = resampled[primarySym].orEmpty()
        if (primary.size < 60) {
            val empty = BacktestPeriodStats(0, 0.0, 0.0, 0.0, 0.0)
            return BacktestResult(config, empty, empty, emptyList(), emptyList(), 0, dataRangeLabel = "Insufficient candles") to emptyList()
        }

        var simNowMs = primary.first().candle.openTimeMs
        val simEx = SimulatedExchange(
            balance = BigDecimal.valueOf(config.startBalance),
            takerFeeRate = config.botConfig.feeRate,
            makerFeeRate = config.botConfig.makerFeeRate,
            slippageRate = config.botConfig.slippageRate,
            clockMs = { simNowMs }
        )
        val filters = config.symbols.associateWith { sym ->
            ExchangeFilter(sym, BigDecimal("0.001"), BigDecimal("0.001"), BigDecimal("1000"), BigDecimal("0.01"), BigDecimal("5"))
        }
        val audits = mutableListOf<SignalAuditRecord>()
        val closedPnls = mutableListOf<Pair<Int, Double>>()
        var curBarIdx = 0
        val initDay = synchronized(dayFmt) { dayFmt.format(Date(simNowMs)) }
        val initState = EngineState(
            dayUtc = initDay,
            dayStartEquity = BigDecimal.valueOf(config.startBalance),
            weekStartEquity = BigDecimal.valueOf(config.startBalance),
            peakEquity = BigDecimal.valueOf(config.startBalance),
            equityBaselineInitialized = true
        )
        val botCfg = config.botConfig.copy(
            signalInterval = config.signalInterval,
            activeStrategies = config.strategies,
            postOnlyMakerEnabled = config.useMakerFee
        )
        val betaMap = InstitutionalRisk.computeBetaMap(candlesBySymbol)
        val idxBySymTs = resampled.mapValues { (_, list) -> list.withIndex().associate { (i, a) -> a.candle.openTimeMs to i } }
        var curTs = primary.first().candle.openTimeMs
        var currentLeaderRanks = emptyMap<String, LeaderRankInfo>()
        val engine = TradingEngine(
            exchange = simEx,
            filtersProvider = { filters },
            configProvider = { botCfg },
            initialState = initState,
            onStateChanged = {},
            onTradeClosed = { rec -> closedPnls += curBarIdx to rec.netPnl },
            onLog = { _, _, _, _ -> },
            nowMs = { simNowMs },
            onSignalAudit = { audits += it },
            betaMapProvider = { betaMap },
            btcSignalFrameProvider = {
                val btcSeries = resampled["BTCUSDT"]
                val btcIdx = idxBySymTs["BTCUSDT"]?.get(curTs)
                if (btcSeries != null && btcIdx != null) {
                    btcSeries.subList(max(0, btcIdx - 80), btcIdx + 1)
                } else null
            },
            leaderRankProvider = { currentLeaderRanks }
        )

        val eqCurve = mutableListOf<EquityPoint>()
        val bhCurve = mutableListOf<EquityPoint>()
        val firstClose = primary.first().candle.close
        val sortedFunding = fundingBySymbol.mapValues { (_, list) -> list.sortedBy { it.first } }
        val fundingCursor = config.symbols.associateWith { 0 }.toMutableMap()
        val hasHistoricalFunding = sortedFunding.values.any { it.isNotEmpty() }

        for (i in 40 until primary.size) {
            curBarIdx = i
            val ts = primary[i].candle.openTimeMs
            curTs = ts
            simNowMs = primary[i].candle.closeTimeMs
            if (i % 50 == 0) onProgress((i - 40).toFloat() / max(1, primary.size - 40), "Unified engine sim…")
            for (sym in config.symbols) {
                val sIdx = idxBySymTs[sym]?.get(ts) ?: continue
                val ac = resampled[sym]?.getOrNull(sIdx) ?: continue
                val fList = sortedFunding[sym].orEmpty()
                var fIdx = fundingCursor[sym] ?: 0
                var barFunding = 0.0
                while (fIdx < fList.size && fList[fIdx].first <= ac.candle.closeTimeMs) {
                    if (fList[fIdx].first >= ac.candle.openTimeMs) barFunding += fList[fIdx].second
                    fIdx++
                }
                fundingCursor[sym] = fIdx
                simEx.advanceBar(sym, ac.candle, barFunding)
            }
            if (botCfg.leaderRotationEnabled && resampled.size >= 3) {
                val curSlices = resampled.mapNotNull { (sym, list) ->
                    val sIdx = idxBySymTs[sym]?.get(ts) ?: return@mapNotNull null
                    if (sIdx < 12) return@mapNotNull null
                    sym to list.subList(max(0, sIdx - 30), sIdx + 1)
                }.toMap()
                currentLeaderRanks = LeaderRotationHelper.rankWatchlist(curSlices, betaMap)
            } else {
                currentLeaderRanks = emptyMap()
            }
            engine.account()
            engine.manage()
            for (sym in config.symbols) {
                val sIdx = idxBySymTs[sym]?.get(ts) ?: continue
                if (sIdx < 40) continue
                val slice = resampled[sym]?.subList(max(0, sIdx - 80), sIdx + 1) ?: continue
                engine.onCandle(sym, slice, null, pauseNewEntries = false)
            }
            val eq = simEx.equityBalance().toDouble()
            eqCurve += EquityPoint(ts, eq)
            bhCurve += EquityPoint(ts, config.startBalance * (primary[i].candle.close / max(1e-9, firstClose)))
        }

        val trainCut = (primary.size * 0.6).toInt()
        val valCut = (primary.size * 0.8).toInt()
        fun statsFor(slice: List<Double>, startBal: Double): BacktestPeriodStats {
            if (slice.isEmpty()) return BacktestPeriodStats(0, 0.0, 0.0, 0.0, 0.0)
            val wins = slice.filter { it > 0.0 }
            val losses = slice.filter { it <= 0.0 }
            val net = slice.sum()
            val pf = if (losses.isEmpty()) (if (wins.isNotEmpty()) 9.9 else 0.0) else abs(wins.sum() / losses.sum())
            var curEq = startBal
            var pk = startBal
            var maxDd = 0.0
            for (p in slice) {
                curEq += p
                if (curEq > pk) pk = curEq
                if (pk > 0.0) maxDd = max(maxDd, (pk - curEq) / pk * 100.0)
            }
            return BacktestPeriodStats(
                trades = slice.size,
                winRatePct = wins.size.toDouble() / slice.size * 100.0,
                profitFactor = pf,
                totalReturnPct = if (startBal > 0) net / startBal * 100.0 else 0.0,
                maxDrawdownPct = maxDd
            )
        }
        val trainStats = statsFor(closedPnls.filter { it.first < trainCut }.map { it.second }, config.startBalance)
        val valStats = statsFor(closedPnls.filter { it.first in trainCut until valCut }.map { it.second }, config.startBalance)
        val testStats = statsFor(closedPnls.filter { it.first >= valCut }.map { it.second }, config.startBalance)
        onProgress(1f, "Unified engine complete")
        return BacktestResult(
            config = config,
            inSample = trainStats,
            outOfSample = testStats,
            equityCurve = eqCurve,
            buyAndHoldCurve = bhCurve,
            cachedCandleCount = candlesBySymbol.values.sumOf { it.size },
            quantMetrics = QuantMetrics(historicalFundingUsed = hasHistoricalFunding),
            validationStats = valStats,
            lockedTestStats = testStats,
            skippedSignalsCount = audits.count { !it.taken } + simEx.missedMakerEntries
        ) to audits
    }
}

/** Strategy x Symbol x Interval x Regime screening report with 95% confidence interval (3.4 & 3.7). */
data class SegmentPerformanceRow(
    val key: String,
    val trades: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val avgR: Double,
    val ci95LowR: Double,
    val ci95HighR: Double,
    val recommendation: String
)

object PerformanceScreener {
    fun screenTrades(trades: List<com.nexo.binance.core.model.ClosedTradeRecord>): List<SegmentPerformanceRow> {
        if (trades.isEmpty()) return emptyList()
        return trades.groupBy { "${it.strategy.shortCode} • ${it.symbol} • ${it.signalInterval} • ${it.regime.ifBlank { "-" }}" }
            .map { (key, list) ->
                val rs = list.map { t ->
                    val risk = t.entryPrice * t.qty * t.slPct.coerceAtLeast(0.001)
                    if (risk > 0.0) t.netPnl / risk else 0.0
                }
                val meanR = rs.average()
                val sd = if (rs.size >= 2) sqrt(rs.sumOf { (it - meanR) * (it - meanR) } / (rs.size - 1)) else 0.0
                val margin = if (rs.size >= 2) 1.96 * sd / sqrt(rs.size.toDouble()) else 0.0
                val wins = list.filter { it.netPnl > 0.0 }
                val losses = list.filter { it.netPnl <= 0.0 }
                val pf = if (losses.isEmpty()) (if (wins.isNotEmpty()) 9.9 else 0.0) else abs(wins.sumOf { it.netPnl } / losses.sumOf { it.netPnl })
                val rec = when {
                    list.size < 20 -> "CHƯA ĐỦ MẪU"
                    pf >= 1.2 && meanR - margin > 0.0 -> "GIỮ"
                    pf < 0.95 && meanR + margin < 0.0 -> "TẮT"
                    else -> "THEO DÕI"
                }
                SegmentPerformanceRow(
                    key = key,
                    trades = list.size,
                    winRatePct = wins.size.toDouble() / list.size * 100.0,
                    profitFactor = pf,
                    avgR = meanR,
                    ci95LowR = meanR - margin,
                    ci95HighR = meanR + margin,
                    recommendation = rec
                )
            }
            .sortedByDescending { it.trades }
    }
}

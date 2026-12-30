package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.common.Indicators
import com.nexo.binance.core.data.network.BinanceFuturesClient
import com.nexo.binance.core.data.network.BinanceStreamEvent
import com.nexo.binance.core.data.network.BinanceTelemetryClient
import com.nexo.binance.core.data.network.BinanceWebSocketClient
import com.nexo.binance.core.engine.StrategyRegistry
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.OrderflowSnapshot
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.SymbolMarketSnapshot
import com.nexo.binance.core.model.TrendCandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Owns Binance WebSocket lifecycle, thread-safe candle buffers (closed vs forming),
 * funding/spread telemetry caches, and REST staleness fallback.
 */
internal class MarketDataFeed(
    private val scope: CoroutineScope,
    private val onLog: (LogLevel, String, String, Boolean) -> Unit
) {
    val wsClient = BinanceWebSocketClient(
        onDiagnostic = { level, msg ->
            val lvl = if (level == "WARN") LogLevel.WARN else LogLevel.INFO
            onLog(lvl, "WS", msg, false)
        }
    )

    val connected: StateFlow<Boolean> get() = wsClient.connected

    private var wsCollectorJob: Job? = null
    private var activeWsKey: String = ""
    private var activeWsConfigKey: String = ""
    private val candleLock = Any()
    private val lastCandleBySymbol = ConcurrentHashMap<String, Long>()
    private val latestCandleBySymbol = ConcurrentHashMap<String, Candle>()
    private val formingCandleBySymbol = mutableMapOf<String, Candle>()
    private val signalRawBySymbol = mutableMapOf<String, MutableList<Candle>>()
    private val trendRawBySymbol = mutableMapOf<String, MutableList<Candle>>()
    private val liveMarkPrices = ConcurrentHashMap<String, Double>()
    private val fundingBySymbol = ConcurrentHashMap<String, Double>()
    private val nextFundingTimeBySymbol = ConcurrentHashMap<String, Long>()
    private val livePriceUpdatedMsBySymbol = ConcurrentHashMap<String, Long>()
    private val spreadBySymbol = ConcurrentHashMap<String, Double>()
    private val spreadUpdatedMsBySymbol = ConcurrentHashMap<String, Long>()
    private val bestBidAskBySymbol = ConcurrentHashMap<String, Pair<Double, Double>>()
    private val bestBookQtyBySymbol = ConcurrentHashMap<String, Pair<Double, Double>>()
    private val obiBySymbol = ConcurrentHashMap<String, Double>()
    @Volatile var leaderRankBySymbol: Map<String, com.nexo.binance.core.engine.LeaderRankInfo> = emptyMap()
        private set
    private val orderflowBySymbol = ConcurrentHashMap<String, OrderflowSnapshot>()
    private val liqEventsBySymbol = mutableMapOf<String, ArrayDeque<Triple<Long, String, Double>>>()
    private val lastAtrPctBySymbol = ConcurrentHashMap<String, Double>()
    val intrabarAttemptCache = ConcurrentHashMap<String, Long>()
    @Volatile private var lastTelemetryFetchMs: Long = 0L
    @Volatile private var lastOrderflowFetchMs: Long = 0L
    @Volatile private var lastStaleFallbackLogMs: Long = 0L

    @Volatile var onClosedCandle: ((symbol: String, interval: String, candle: Candle) -> Unit)? = null
    @Volatile var onLivePriceTick: ((symbol: String, price: Double, updatedMs: Long) -> Unit)? = null

    fun liveMarkPrice(symbol: String): Double? = liveMarkPrices[symbol]
    fun nextFundingTimeMs(symbol: String): Long? = nextFundingTimeBySymbol[symbol]
    fun lastPriceUpdatedMs(symbol: String): Long = livePriceUpdatedMsBySymbol[symbol] ?: 0L
    fun latestCandle(symbol: String): Candle? = latestCandleBySymbol[symbol]
    fun trendSnapshotFor(symbol: String): List<TrendCandle> =
        synchronized(candleLock) { trendRawBySymbol[symbol]?.toList().orEmpty() }
            .let { Indicators.analyzeTrend(it) }
    fun telemetryFor(symbol: String): Pair<Double?, Double?> = fundingBySymbol[symbol] to spreadBySymbol[symbol]
    fun liveBestBidAsk(symbol: String): Pair<Double, Double>? = bestBidAskBySymbol[symbol]
    fun atrPctFor(symbol: String): Double? = lastAtrPctBySymbol[symbol]
    fun orderflowFor(symbol: String): OrderflowSnapshot? {
        val now = System.currentTimeMillis()
        val base = orderflowBySymbol[symbol] ?: OrderflowSnapshot(symbol = symbol)
        val (l1, s1, l5, s5) = synchronized(liqEventsBySymbol) { summarizeLiq(symbol, now) }
        val ba = bestBidAskBySymbol[symbol]
        val qtyPair = bestBookQtyBySymbol[symbol]
        return base.copy(
            liqLongUsd1m = l1, liqShortUsd1m = s1, liqLongUsd5m = l5, liqShortUsd5m = s5,
            bestBid = ba?.first, bestAsk = ba?.second, spreadPct = spreadBySymbol[symbol],
            bidQty = qtyPair?.first, askQty = qtyPair?.second, orderBookImbalance = obiBySymbol[symbol]
        )
    }

    private fun computeObi(bidQty: Double?, askQty: Double?): Double? {
        if (bidQty == null || askQty == null) return null
        val total = bidQty + askQty
        return if (total > 0.0) ((bidQty - askQty) / total).coerceIn(-1.0, 1.0) else null
    }
    fun lastCandleOpenTime(symbol: String): Long? = lastCandleBySymbol[symbol]
    fun setLastCandleOpenTime(symbol: String, openTimeMs: Long) {
        lastCandleBySymbol[symbol] = openTimeMs
    }

    fun isWsSilent(nowMs: Long): Boolean = wsClient.isMarketStreamSilent(nowMs, 30_000L)

    fun resetBuffers() {
        synchronized(candleLock) {
            lastCandleBySymbol.clear()
            formingCandleBySymbol.clear()
            signalRawBySymbol.clear()
            trendRawBySymbol.clear()
            latestCandleBySymbol.clear()
        }
        intrabarAttemptCache.clear()
        activeWsKey = ""
        activeWsConfigKey = ""
    }

    fun triggerReconnectNow() {
        wsClient.triggerReconnectNow()
    }

    fun disconnect() {
        wsCollectorJob?.cancel()
        wsCollectorJob = null
        activeWsKey = ""
        activeWsConfigKey = ""
        wsClient.disconnect()
    }

    private fun wsConfigKeyFor(cfg: BotConfig): String =
        "${cfg.mode.id}|${cfg.signalInterval}|${cfg.activeProfile.trendInterval}"

    private fun wsKeyFor(cfg: BotConfig): String =
        "${wsConfigKeyFor(cfg)}|${cfg.symbols.joinToString(",")}"

    fun ensureWebSocketFor(cfg: BotConfig) {
        val expected = wsKeyFor(cfg)
        if (expected == activeWsKey) return
        startWebSocketFor(cfg, expected)
    }

    private fun startWebSocketFor(cfg: BotConfig, key: String) {
        val profile = cfg.activeProfile
        val configKey = wsConfigKeyFor(cfg)
        val keepSet = cfg.symbols.toSet()
        // Clear all candles when mode/interval changes; when only watchlist symbols change, retain kept pairs.
        synchronized(candleLock) {
            if (configKey != activeWsConfigKey) {
                lastCandleBySymbol.clear()
                formingCandleBySymbol.clear()
                signalRawBySymbol.clear()
                trendRawBySymbol.clear()
                latestCandleBySymbol.clear()
                intrabarAttemptCache.clear()
            } else {
                lastCandleBySymbol.keys.retainAll(keepSet)
                formingCandleBySymbol.keys.retainAll(keepSet)
                signalRawBySymbol.keys.retainAll(keepSet)
                trendRawBySymbol.keys.retainAll(keepSet)
                latestCandleBySymbol.keys.retainAll(keepSet)
            }
        }
        activeWsKey = key
        activeWsConfigKey = configKey
        wsCollectorJob?.cancel()
        // Subscribe BEFORE connect so initial stream frames are never dropped.
        wsCollectorJob = scope.launch {
            wsClient.events.collect { event ->
                val now = System.currentTimeMillis()
                when (event) {
                    is BinanceStreamEvent.MarkPriceUpdate -> {
                        liveMarkPrices[event.symbol] = event.markPrice
                        livePriceUpdatedMsBySymbol[event.symbol] = now
                        event.fundingRate?.let { fundingBySymbol[event.symbol] = it }
                        event.nextFundingTimeMs?.let { nextFundingTimeBySymbol[event.symbol] = it }
                        onLivePriceTick?.invoke(event.symbol, event.markPrice, now)
                    }
                    is BinanceStreamEvent.AggTradeUpdate -> {
                        livePriceUpdatedMsBySymbol[event.symbol] = now
                        onLivePriceTick?.invoke(event.symbol, event.price, now)
                    }
                    is BinanceStreamEvent.BookTickerUpdate -> {
                        bestBidAskBySymbol[event.symbol] = event.bestBid to event.bestAsk
                        if (event.bidQty != null && event.askQty != null) {
                            bestBookQtyBySymbol[event.symbol] = event.bidQty to event.askQty
                            computeObi(event.bidQty, event.askQty)?.let { obiBySymbol[event.symbol] = it }
                        }
                        val mid = (event.bestBid + event.bestAsk) / 2.0
                        if (mid > 0.0) {
                            spreadBySymbol[event.symbol] = (event.bestAsk - event.bestBid) / mid
                            spreadUpdatedMsBySymbol[event.symbol] = now
                        }
                    }
                    is BinanceStreamEvent.LiquidationEvent -> {
                        synchronized(liqEventsBySymbol) {
                            val q = liqEventsBySymbol.getOrPut(event.symbol) { ArrayDeque() }
                            q.addLast(Triple(event.timestampMs, event.side, event.notionalUsd))
                            val cutoff = now - 5 * 60_000L
                            while (q.isNotEmpty() && q.first().first < cutoff) q.removeFirst()
                        }
                    }
                    is BinanceStreamEvent.KlineUpdate -> {
                        var closedNotify = false
                        synchronized(candleLock) {
                            if (event.interval == profile.signalInterval) {
                                if (event.isClosed) {
                                    val list = signalRawBySymbol.getOrPut(event.symbol) { mutableListOf() }
                                    upsertClosedCandle(list, event.candle, maxSize = 240)
                                    latestCandleBySymbol[event.symbol] = event.candle
                                    val curForm = formingCandleBySymbol[event.symbol]
                                    if (curForm != null && curForm.openTimeMs <= event.candle.openTimeMs) {
                                        formingCandleBySymbol.remove(event.symbol)
                                    }
                                    closedNotify = true
                                } else {
                                    formingCandleBySymbol[event.symbol] = event.candle
                                    latestCandleBySymbol[event.symbol] = event.candle
                                }
                            } else if (event.interval == profile.trendInterval && event.isClosed) {
                                val list = trendRawBySymbol.getOrPut(event.symbol) { mutableListOf() }
                                upsertClosedCandle(list, event.candle, maxSize = 140)
                            }
                        }
                        if (closedNotify) {
                            onClosedCandle?.invoke(event.symbol, event.interval, event.candle)
                        }
                    }
                }
            }
        }
        wsClient.connect(cfg.mode, cfg.symbols, profile.signalInterval, profile.trendInterval, cfg.useDemoTestnetEndpoint)
    }

    fun buildChartDisplayMap(
        closedAnalyzed: Map<String, List<AnalyzedCandle>>,
        symbols: List<String>
    ): Map<String, List<AnalyzedCandle>> {
        val out = LinkedHashMap<String, List<AnalyzedCandle>>(closedAnalyzed.size)
        for (sym in symbols) {
            val base = closedAnalyzed[sym].orEmpty()
            val forming = synchronized(candleLock) { formingCandleBySymbol[sym] }
            val closedRaw = synchronized(candleLock) { signalRawBySymbol[sym]?.toList().orEmpty() }
            if (forming != null && closedRaw.isNotEmpty() && forming.openTimeMs > closedRaw.last().openTimeMs) {
                out[sym] = Indicators.analyzeSignal(closedRaw + forming)
            } else {
                out[sym] = base
            }
        }
        return out
    }

    private fun upsertClosedCandle(buf: MutableList<Candle>, c: Candle, maxSize: Int) {
        val idx = buf.indexOfFirst { it.openTimeMs == c.openTimeMs }
        if (idx >= 0) {
            buf[idx] = c
        } else {
            buf.add(c)
            if (buf.size > maxSize) buf.removeAt(0)
        }
    }

    private fun summarizeLiq(symbol: String, nowMs: Long): List<Double> {
        val q = liqEventsBySymbol[symbol] ?: return listOf(0.0, 0.0, 0.0, 0.0)
        val c5 = nowMs - 5 * 60_000L
        val c1 = nowMs - 60_000L
        while (q.isNotEmpty() && q.first().first < c5) q.removeFirst()
        var l1 = 0.0; var s1 = 0.0; var l5 = 0.0; var s5 = 0.0
        for ((ts, side, usd) in q) {
            val isLongLiq = side.equals("SELL", true) // SELL forceOrder liquidates LONG
            if (isLongLiq) { l5 += usd; if (ts >= c1) l1 += usd }
            else { s5 += usd; if (ts >= c1) s1 += usd }
        }
        return listOf(l1, s1, l5, s5)
    }

    suspend fun refreshTelemetryIfDue(client: BinanceFuturesClient, cfg: BotConfig, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastTelemetryFetchMs < 30_000L) return
        lastTelemetryFetchMs = now
        for (sym in cfg.symbols) {
            val (rate, nextTs) = client.fetchFundingInfo(sym)
            rate?.let { fundingBySymbol[sym] = it }
            nextTs?.let { nextFundingTimeBySymbol[sym] = it }
            val wsSpreadFresh = (now - (spreadUpdatedMsBySymbol[sym] ?: 0L)) < 15_000L
            if (!wsSpreadFresh || force) {
                client.fetchBookTickerQuote(sym)?.let { quote ->
                    bestBidAskBySymbol[sym] = quote.bid to quote.ask
                    spreadBySymbol[sym] = quote.spreadPct
                    spreadUpdatedMsBySymbol[sym] = now
                    if (quote.bidQty != null && quote.askQty != null) {
                        bestBookQtyBySymbol[sym] = quote.bidQty to quote.askQty
                        computeObi(quote.bidQty, quote.askQty)?.let { obiBySymbol[sym] = it }
                    }
                }
            }
        }
        val orderflowPollMs = when (cfg.signalInterval) {
            "1m", "5m" -> 2 * 60_000L
            "15m" -> 3 * 60_000L
            else -> 5 * 60_000L
        }
        if (force || now - lastOrderflowFetchMs >= orderflowPollMs) {
            lastOrderflowFetchMs = now
            val telemetry = BinanceTelemetryClient(client)
            val period = if (cfg.signalInterval in setOf("5m", "15m", "30m", "1h")) cfg.signalInterval else "15m"
            for (sym in cfg.symbols) {
                val snap = telemetry.fetchOrderflow(sym, period)
                orderflowBySymbol[sym] = snap
            }
        }
    }

    suspend fun loadMarketSnapshots(
        client: BinanceFuturesClient,
        cfg: BotConfig,
        forceRest: Boolean = true
    ): Triple<Map<String, List<AnalyzedCandle>>, Map<String, List<TrendCandle>>, List<SymbolMarketSnapshot>> {
        val profile = cfg.activeProfile
        val intervalMs = profile.intervalMinutes * 60_000L
        val trendIntervalMs = when (profile.trendInterval) {
            "5m" -> 5 * 60_000L
            "30m" -> 30 * 60_000L
            "1h" -> 60 * 60_000L
            "4h" -> 4 * 60 * 60_000L
            "1d" -> 24 * 60 * 60_000L
            else -> 30 * 60_000L
        }
        val now = System.currentTimeMillis() + client.currentOffsetMs()
        val analyzedMap = mutableMapOf<String, List<AnalyzedCandle>>()
        val trendMap = mutableMapOf<String, List<TrendCandle>>()
        val snaps = mutableListOf<SymbolMarketSnapshot>()
        val allStrats = StrategyRegistry.all()

        for (sym in cfg.symbols) {
            val cachedSig = synchronized(candleLock) { signalRawBySymbol[sym]?.toList().orEmpty() }
            val sigOverdue = cachedSig.isEmpty() || (now - cachedSig.last().closeTimeMs) >= (intervalMs + 15_000L)
            val sigRaw = if (forceRest || sigOverdue) {
                if (!forceRest && cachedSig.isNotEmpty() && now - lastStaleFallbackLogMs >= 60_000L) {
                    lastStaleFallbackLogMs = now
                    onLog(LogLevel.WARN, "WS", "Closed candle overdue for $sym; synced via REST fallback", false)
                }
                val fetched = client.fetchKlines(sym, profile.signalInterval, limit = 181, dropForming = false)
                val lastBar = fetched.lastOrNull()
                val closedOnly = if (lastBar != null && lastBar.closeTimeMs > now && fetched.size > 1) {
                    synchronized(candleLock) {
                        val existingForming = formingCandleBySymbol[sym]
                        if (existingForming == null || existingForming.openTimeMs <= lastBar.openTimeMs) {
                            formingCandleBySymbol[sym] = lastBar
                            latestCandleBySymbol[sym] = lastBar
                        }
                    }
                    fetched.dropLast(1)
                } else {
                    fetched
                }
                synchronized(candleLock) { signalRawBySymbol[sym] = closedOnly.toMutableList() }
                closedOnly
            } else {
                cachedSig
            }

            val cachedTr = synchronized(candleLock) { trendRawBySymbol[sym]?.toList().orEmpty() }
            val trOverdue = cachedTr.isEmpty() || (now - cachedTr.last().closeTimeMs) >= (trendIntervalMs + 20_000L)
            val trRaw = if (forceRest || trOverdue) {
                val fetched = client.fetchKlines(sym, profile.trendInterval, limit = 120, dropForming = true)
                synchronized(candleLock) { trendRawBySymbol[sym] = fetched.toMutableList() }
                fetched
            } else {
                cachedTr
            }

            val forming = synchronized(candleLock) { formingCandleBySymbol[sym] }
            if (sigRaw.isNotEmpty() && forming == null) latestCandleBySymbol[sym] = sigRaw.last()

            val analyzed = Indicators.analyzeSignal(sigRaw)
            val trend = Indicators.analyzeTrend(trRaw)
            analyzedMap[sym] = analyzed
            trendMap[sym] = trend

            val last = analyzed.lastOrNull() ?: continue
            last.atrPct?.let { lastAtrPctBySymbol[sym] = it }
            val first = analyzed.takeLast(48).firstOrNull() ?: last
            val displayPrice = liveMarkPrices[sym] ?: forming?.close ?: last.candle.close
            val change = if (first.candle.close > 0.0) ((displayPrice - first.candle.close) / first.candle.close) * 100.0 else 0.0
            val trLast = trend.lastOrNull()
            val trSide = trLast?.trendEma?.let { if (trLast.candle.close > it) PositionSide.LONG else PositionSide.SHORT }
            val slopeOk = trLast?.slope?.let { s ->
                val pct = abs(s) / trLast.candle.close
                pct >= 0.00002 && (s > 0) == (trSide == PositionSide.LONG)
            } ?: false

            val formingRangePct = forming?.let { f ->
                val ref = if (f.open > 0.0) f.open else displayPrice
                if (ref > 0.0) ((f.high - f.low) / ref).coerceAtLeast(0.0) else null
            }
            val adaptiveReg = if (analyzed.size >= 30) {
                com.nexo.binance.core.engine.AdaptiveRegimeDetector.detect(analyzed, trLast, cfg)
            } else null
            val scale = profile.atrScale
            val feeFloorAtr = com.nexo.binance.core.engine.SizingUtils.minAtrForFee(cfg)
            val baseMinAtr = cfg.minAtrPctBase * scale
            val isFormingSpike = formingRangePct != null && formingRangePct >= maxOf(feeFloorAtr * 1.4, baseMinAtr * 1.4)
            val atrRegime = when (val a = last.atrPct) {
                null -> if (isFormingSpike) "IMPULSE" else "WAIT"
                else -> when {
                    a > cfg.maxAtrPctBase * scale -> "HIGH VOL"
                    isFormingSpike && a < baseMinAtr -> "IMPULSE"
                    a < feeFloorAtr -> "FEE LOW"
                    a < baseMinAtr -> "LOW VOL"
                    (last.adx ?: 0.0) < profile.minAdx -> "SIDEWAY"
                    else -> "OK"
                }
            }

            val signals = allStrats.associate { it.id to it.generateSignal(analyzed, trend, profile, cfg) }
            val longs = signals.values.count { it == PositionSide.LONG }
            val shorts = signals.values.count { it == PositionSide.SHORT }
            val consensus = if (longs != shorts) maxOf(longs, shorts) else 0
            val nextClose = ((System.currentTimeMillis() / intervalMs) + 1) * intervalMs
            val funding = fundingBySymbol[sym]
            val spread = spreadBySymbol[sym]

            snaps += SymbolMarketSnapshot(
                symbol = sym,
                price = displayPrice,
                changePct = change,
                nextCandleCloseMs = nextClose,
                trendDirection = trSide,
                trendSlopeOk = slopeOk,
                adx = last.adx,
                rsi = last.rsi,
                atrPct = last.atrPct,
                atrRegimeLabel = atrRegime,
                sparkline = analyzed.takeLast(28).map { it.candle.close },
                strategySignals = signals,
                consensusCount = consensus,
                skipHint = buildSkipHint(last, funding, spread, consensus, cfg),
                fundingRate = funding,
                spreadPct = spread,
                nextFundingTimeMs = nextFundingTimeBySymbol[sym],
                adaptiveRegime = adaptiveReg,
                lastUpdatedMs = livePriceUpdatedMsBySymbol[sym] ?: now,
                obi = obiBySymbol[sym],
                formingRangePct = formingRangePct
            )
        }
        val betaMap = com.nexo.binance.core.engine.InstitutionalRisk.computeBetaMap(
            analyzedMap.mapValues { (_, list) -> list.map { it.candle } }
        )
        val ranks = com.nexo.binance.core.engine.LeaderRotationHelper.rankWatchlist(analyzedMap, betaMap)
        leaderRankBySymbol = ranks
        val btcAnalyzed = analyzedMap["BTCUSDT"] ?: if (com.nexo.binance.core.model.StrategyId.PAIR_SPREAD in cfg.activeStrategies) {
            runCatching {
                Indicators.analyzeSignal(client.fetchKlines("BTCUSDT", profile.signalInterval, limit = 120, dropForming = true))
            }.getOrNull()
        } else null
        val enrichedSnaps = snaps.map { snap ->
            val rankInfo = ranks[snap.symbol]
            val series = analyzedMap[snap.symbol]
            val tr = trendMap[snap.symbol]
            val pairSig = if (btcAnalyzed != null && series != null && !snap.symbol.equals("BTCUSDT", ignoreCase = true)) {
                val beta = betaMap[snap.symbol] ?: com.nexo.binance.core.engine.InstitutionalRisk.computeBetaVsBtc(
                    series.map { it.candle }, btcAnalyzed.map { it.candle }
                )
                com.nexo.binance.core.engine.PairSpreadStrategy.generateCrossSignal(
                    symbol = snap.symbol,
                    signal = series,
                    btcSignal = btcAnalyzed,
                    betaVsBtc = beta,
                    trend = tr,
                    profile = profile,
                    config = cfg
                )
            } else null
            val updatedSignals = if (pairSig != null) {
                snap.strategySignals + (com.nexo.binance.core.model.StrategyId.PAIR_SPREAD to pairSig)
            } else snap.strategySignals
            val longs = updatedSignals.values.count { it == PositionSide.LONG }
            val shorts = updatedSignals.values.count { it == PositionSide.SHORT }
            val consensus = if (longs != shorts) maxOf(longs, shorts) else 0
            snap.copy(
                strategySignals = updatedSignals,
                consensusCount = consensus,
                rsRank = rankInfo?.rank,
                rsTotalSymbols = rankInfo?.total ?: 0,
                obi = obiBySymbol[snap.symbol]
            )
        }
        return Triple(analyzedMap, trendMap, enrichedSnaps)
    }
}

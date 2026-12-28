package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.common.Indicators
import com.nexo.binance.core.data.network.BinanceFuturesClient
import com.nexo.binance.core.data.network.BinanceStreamEvent
import com.nexo.binance.core.data.network.BinanceWebSocketClient
import com.nexo.binance.core.engine.StrategyRegistry
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.SymbolMarketSnapshot
import com.nexo.binance.core.model.TrendCandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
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
    private val candleLock = Any()
    private val lastCandleBySymbol = mutableMapOf<String, Long>()
    private val latestCandleBySymbol = mutableMapOf<String, Candle>()
    private val formingCandleBySymbol = mutableMapOf<String, Candle>()
    private val signalRawBySymbol = mutableMapOf<String, MutableList<Candle>>()
    private val trendRawBySymbol = mutableMapOf<String, MutableList<Candle>>()
    private val liveMarkPrices = mutableMapOf<String, Double>()
    private val fundingBySymbol = mutableMapOf<String, Double>()
    private val spreadBySymbol = mutableMapOf<String, Double>()
    private val lastAtrPctBySymbol = mutableMapOf<String, Double>()
    private var lastTelemetryFetchMs: Long = 0L
    private var lastStaleFallbackLogMs: Long = 0L

    fun liveMarkPrice(symbol: String): Double? = liveMarkPrices[symbol]
    fun latestCandle(symbol: String): Candle? = latestCandleBySymbol[symbol]
    fun telemetryFor(symbol: String): Pair<Double?, Double?> = fundingBySymbol[symbol] to spreadBySymbol[symbol]
    fun atrPctFor(symbol: String): Double? = lastAtrPctBySymbol[symbol]
    fun lastCandleOpenTime(symbol: String): Long? = lastCandleBySymbol[symbol]
    fun setLastCandleOpenTime(symbol: String, openTimeMs: Long) {
        lastCandleBySymbol[symbol] = openTimeMs
    }

    fun isWsSilent(nowMs: Long): Boolean =
        !wsClient.connected.value || (wsClient.lastMessageMs > 0L && nowMs - wsClient.lastMessageMs > 30_000L)

    fun resetBuffers() {
        synchronized(candleLock) {
            lastCandleBySymbol.clear()
            formingCandleBySymbol.clear()
            signalRawBySymbol.clear()
            trendRawBySymbol.clear()
        }
        activeWsKey = ""
    }

    fun triggerReconnectNow() {
        wsClient.triggerReconnectNow()
    }

    fun disconnect() {
        wsCollectorJob?.cancel()
        wsCollectorJob = null
        activeWsKey = ""
        wsClient.disconnect()
    }

    private fun wsKeyFor(cfg: BotConfig): String =
        "${cfg.mode.id}|${cfg.symbols.joinToString(",")}|${cfg.signalInterval}|${cfg.activeProfile.trendInterval}"

    fun ensureWebSocketFor(cfg: BotConfig) {
        val expected = wsKeyFor(cfg)
        if (expected == activeWsKey) return
        startWebSocketFor(cfg, expected)
    }

    private fun startWebSocketFor(cfg: BotConfig, key: String) {
        val profile = cfg.activeProfile
        activeWsKey = key
        wsCollectorJob?.cancel()
        // Subscribe BEFORE connect so initial stream frames are never dropped.
        wsCollectorJob = scope.launch {
            wsClient.events.collect { event ->
                when (event) {
                    is BinanceStreamEvent.MarkPriceUpdate -> {
                        liveMarkPrices[event.symbol] = event.markPrice
                        event.fundingRate?.let { fundingBySymbol[event.symbol] = it }
                    }
                    is BinanceStreamEvent.KlineUpdate -> {
                        synchronized(candleLock) {
                            if (event.interval == profile.signalInterval) {
                                if (event.isClosed) {
                                    val list = signalRawBySymbol.getOrPut(event.symbol) { mutableListOf() }
                                    upsertClosedCandle(list, event.candle, maxSize = 200)
                                    latestCandleBySymbol[event.symbol] = event.candle
                                    val curForm = formingCandleBySymbol[event.symbol]
                                    if (curForm != null && curForm.openTimeMs <= event.candle.openTimeMs) {
                                        formingCandleBySymbol.remove(event.symbol)
                                    }
                                } else {
                                    formingCandleBySymbol[event.symbol] = event.candle
                                    latestCandleBySymbol[event.symbol] = event.candle
                                }
                            } else if (event.interval == profile.trendInterval && event.isClosed) {
                                val list = trendRawBySymbol.getOrPut(event.symbol) { mutableListOf() }
                                upsertClosedCandle(list, event.candle, maxSize = 140)
                            }
                        }
                    }
                }
            }
        }
        wsClient.connect(cfg.mode, cfg.symbols, profile.signalInterval, profile.trendInterval)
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

    suspend fun refreshTelemetryIfDue(client: BinanceFuturesClient, cfg: BotConfig, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastTelemetryFetchMs < 30_000L) return
        lastTelemetryFetchMs = now
        for (sym in cfg.symbols) {
            client.fetchFundingRate(sym)?.let { fundingBySymbol[sym] = it }
            client.fetchBookSpread(sym)?.let { spreadBySymbol[sym] = it }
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
                val fetched = client.fetchKlines(sym, profile.signalInterval, limit = 180, dropForming = true)
                synchronized(candleLock) { signalRawBySymbol[sym] = fetched.toMutableList() }
                fetched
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

            val scale = profile.atrScale
            val atrRegime = when (val a = last.atrPct) {
                null -> "WAIT"
                else -> when {
                    a < cfg.minAtrPctBase * scale -> "LOW VOL"
                    a > cfg.maxAtrPctBase * scale -> "HIGH VOL"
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
                spreadPct = spread
            )
        }
        return Triple(analyzedMap, trendMap, snaps)
    }
}

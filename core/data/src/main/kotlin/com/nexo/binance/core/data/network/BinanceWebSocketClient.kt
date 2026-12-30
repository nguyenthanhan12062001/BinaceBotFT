package com.nexo.binance.core.data.network

import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.Candle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.min

sealed interface BinanceStreamEvent {
    data class KlineUpdate(
        val symbol: String,
        val interval: String,
        val candle: Candle,
        val isClosed: Boolean
    ) : BinanceStreamEvent

    data class MarkPriceUpdate(
        val symbol: String,
        val markPrice: Double,
        val fundingRate: Double?,
        val nextFundingTimeMs: Long? = null
    ) : BinanceStreamEvent

    data class BookTickerUpdate(
        val symbol: String,
        val bestBid: Double,
        val bestAsk: Double,
        val bidQty: Double? = null,
        val askQty: Double? = null
    ) : BinanceStreamEvent

    data class AggTradeUpdate(
        val symbol: String,
        val price: Double,
        val timestampMs: Long
    ) : BinanceStreamEvent

    data class LiquidationEvent(
        val symbol: String,
        val side: String,
        val notionalUsd: Double,
        val timestampMs: Long
    ) : BinanceStreamEvent
}

/**
 * Binance USD-M Futures WebSocket client updated for the April 2026 endpoint split:
 * - `/public/stream`: high-frequency public streams (`@bookTicker`)
 * - `/market/stream`: regular market streams (`@kline`, `@markPrice@1s`, `@forceOrder`, `@aggTrade`)
 * Tracks staleness independently per stream category so silent kline/markPrice streams are detected
 * even while bookTicker keeps arriving (P0-1).
 */
class BinanceWebSocketClient(
    private val client: OkHttpClient = defaultWsClient(),
    private val onDiagnostic: (String, String) -> Unit = { _, _ -> }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _events = MutableSharedFlow<BinanceStreamEvent>(extraBufferCapacity = 512)
    val events: SharedFlow<BinanceStreamEvent> = _events.asSharedFlow()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    @Volatile private var publicSocket: WebSocket? = null
    @Volatile private var marketSocket: WebSocket? = null
    @Volatile private var publicConnected = false
    @Volatile private var marketConnected = false
    @Volatile private var intentionallyClosed = true

    @Volatile var lastMessageMs: Long = 0L
        private set
    @Volatile var lastPublicMsgMs: Long = 0L
        private set
    @Volatile var lastMarketMsgMs: Long = 0L
        private set
    @Volatile var lastKlineMsgMs: Long = 0L
        private set
    @Volatile var lastMarkPriceMsgMs: Long = 0L
        private set
    @Volatile private var lastErrorLogMs: Long = 0L

    private var publicReconnectJob: Job? = null
    private var marketReconnectJob: Job? = null
    private var publicBackoffMs = 1_500L
    private var marketBackoffMs = 1_500L

    private var lastMode: BotMode = BotMode.PAPER
    private var lastSymbols: List<String> = emptyList()
    private var lastSignalInterval: String = "15m"
    private var lastTrendInterval: String = "1h"
    private var lastUseDemoTestnet: Boolean = true

    fun isMarketStreamSilent(nowMs: Long, thresholdMs: Long = 30_000L): Boolean {
        if (!marketConnected) return true
        val oldestCritical = min(
            if (lastKlineMsgMs > 0L) lastKlineMsgMs else lastMarketMsgMs,
            if (lastMarkPriceMsgMs > 0L) lastMarkPriceMsgMs else lastMarketMsgMs
        )
        return oldestCritical > 0L && nowMs - oldestCritical > thresholdMs
    }

    fun connect(
        mode: BotMode,
        symbols: List<String>,
        signalInterval: String,
        trendInterval: String,
        useDemoTestnet: Boolean = true
    ) {
        if (symbols.isEmpty()) return
        lastMode = mode
        lastSymbols = symbols
        lastSignalInterval = signalInterval
        lastTrendInterval = trendInterval
        lastUseDemoTestnet = useDemoTestnet
        intentionallyClosed = false
        publicReconnectJob?.cancel()
        marketReconnectJob?.cancel()
        publicBackoffMs = 1_500L
        marketBackoffMs = 1_500L
        lastMessageMs = 0L
        lastPublicMsgMs = 0L
        lastMarketMsgMs = 0L
        lastKlineMsgMs = 0L
        lastMarkPriceMsgMs = 0L
        openPublicSocket()
        openMarketSocket()
    }

    fun triggerReconnectNow() {
        if (intentionallyClosed || lastSymbols.isEmpty()) return
        if (!publicConnected) {
            publicReconnectJob?.cancel()
            publicBackoffMs = 1_500L
            openPublicSocket()
        }
        if (!marketConnected) {
            marketReconnectJob?.cancel()
            marketBackoffMs = 1_500L
            openMarketSocket()
        }
    }

    fun disconnect() {
        intentionallyClosed = true
        publicReconnectJob?.cancel()
        marketReconnectJob?.cancel()
        publicReconnectJob = null
        marketReconnectJob = null
        val oldPub = publicSocket
        val oldMkt = marketSocket
        publicSocket = null
        marketSocket = null
        oldPub?.close(1000, "stopped")
        oldMkt?.close(1000, "stopped")
        publicConnected = false
        marketConnected = false
        _connected.value = false
    }

    private fun hostFor(mode: BotMode): String = when (mode) {
        BotMode.TESTNET -> if (lastUseDemoTestnet) "wss://demo-fstream.binance.com" else "wss://stream.binancefuture.com"
        BotMode.LIVE, BotMode.PAPER -> "wss://fstream.binance.com"
    }

    private fun updateConnectedState() {
        _connected.value = marketConnected || publicConnected
    }

    private fun openPublicSocket() {
        val prev = publicSocket
        publicSocket = null
        prev?.cancel()

        val streams = lastSymbols.mapNotNull { raw ->
            val s = raw.trim().lowercase()
            if (s.isEmpty()) null else "$s@bookTicker"
        }
        if (streams.isEmpty()) return
        val url = "${hostFor(lastMode)}/public/stream?streams=${streams.joinToString("/")}"
        val req = Request.Builder().url(url).build()

        val created = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== publicSocket) return
                publicBackoffMs = 1_500L
                publicConnected = true
                lastPublicMsgMs = System.currentTimeMillis()
                lastMessageMs = lastPublicMsgMs
                updateConnectedState()
                onDiagnostic("INFO", "WS /public connected (${lastSymbols.size} sym)")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== publicSocket) return
                val now = System.currentTimeMillis()
                lastPublicMsgMs = now
                lastMessageMs = now
                parseMessage(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== publicSocket) return
                publicConnected = false
                updateConnectedState()
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== publicSocket) return
                publicConnected = false
                updateConnectedState()
                if (!intentionallyClosed) schedulePublicReconnect()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== publicSocket) return
                publicConnected = false
                updateConnectedState()
                val httpCode = response?.code?.let { " HTTP $it" }.orEmpty()
                logThrottled("WARN", "WS /public failed$httpCode: ${t.message ?: t::class.simpleName}")
                schedulePublicReconnect()
            }
        })
        publicSocket = created
    }

    private fun openMarketSocket() {
        val prev = marketSocket
        marketSocket = null
        prev?.cancel()

        val streams = buildList {
            for (raw in lastSymbols) {
                val s = raw.trim().lowercase()
                if (s.isEmpty()) continue
                add("$s@kline_$lastSignalInterval")
                if (lastTrendInterval != lastSignalInterval) {
                    add("$s@kline_$lastTrendInterval")
                }
                add("$s@markPrice@1s")
                add("$s@forceOrder")
                add("$s@aggTrade")
            }
        }
        if (streams.isEmpty()) return
        val url = "${hostFor(lastMode)}/market/stream?streams=${streams.joinToString("/")}"
        val req = Request.Builder().url(url).build()

        val created = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== marketSocket) return
                marketBackoffMs = 1_500L
                marketConnected = true
                val now = System.currentTimeMillis()
                lastMarketMsgMs = now
                lastMessageMs = now
                updateConnectedState()
                onDiagnostic("INFO", "WS /market connected (${lastSymbols.size} sym | $lastSignalInterval→$lastTrendInterval)")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== marketSocket) return
                val now = System.currentTimeMillis()
                lastMarketMsgMs = now
                lastMessageMs = now
                parseMessage(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== marketSocket) return
                marketConnected = false
                updateConnectedState()
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== marketSocket) return
                marketConnected = false
                updateConnectedState()
                if (!intentionallyClosed) {
                    logThrottled("WARN", "WS /market closed ($code); reconnecting…")
                    scheduleMarketReconnect()
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== marketSocket) return
                marketConnected = false
                updateConnectedState()
                val httpCode = response?.code?.let { " HTTP $it" }.orEmpty()
                logThrottled("WARN", "WS /market failed$httpCode: ${t.message ?: t::class.simpleName}; fallback REST & retry")
                scheduleMarketReconnect()
            }
        })
        marketSocket = created
    }

    private fun logThrottled(level: String, msg: String) {
        val now = System.currentTimeMillis()
        if (now - lastErrorLogMs >= 30_000L) {
            lastErrorLogMs = now
            onDiagnostic(level, msg)
        }
    }

    private fun schedulePublicReconnect() {
        if (intentionallyClosed || publicReconnectJob?.isActive == true) return
        val delayNow = publicBackoffMs
        publicBackoffMs = min(30_000L, publicBackoffMs * 2L)
        publicReconnectJob = scope.launch {
            delay(delayNow)
            if (!intentionallyClosed) openPublicSocket()
        }
    }

    private fun scheduleMarketReconnect() {
        if (intentionallyClosed || marketReconnectJob?.isActive == true) return
        val delayNow = marketBackoffMs
        marketBackoffMs = min(30_000L, marketBackoffMs * 2L)
        marketReconnectJob = scope.launch {
            delay(delayNow)
            if (!intentionallyClosed) openMarketSocket()
        }
    }

    private fun parseMessage(text: String) {
        runCatching {
            val now = System.currentTimeMillis()
            val root = JSONObject(text)
            val data = root.optJSONObject("data") ?: root
            when (data.optString("e")) {
                "kline" -> {
                    lastKlineMsgMs = now
                    val sym = data.getString("s")
                    val k = data.getJSONObject("k")
                    val candle = Candle(
                        openTimeMs = k.getLong("t"),
                        open = k.getString("o").toDouble(),
                        high = k.getString("h").toDouble(),
                        low = k.getString("l").toDouble(),
                        close = k.getString("c").toDouble(),
                        volume = k.getString("v").toDouble(),
                        closeTimeMs = k.getLong("T")
                    )
                    _events.tryEmit(
                        BinanceStreamEvent.KlineUpdate(
                            symbol = sym,
                            interval = k.getString("i"),
                            candle = candle,
                            isClosed = k.optBoolean("x", false)
                        )
                    )
                }
                "markPriceUpdate" -> {
                    lastMarkPriceMsgMs = now
                    val sym = data.getString("s")
                    val mark = data.getString("p").toDouble()
                    val funding = data.optString("r").takeIf { it.isNotBlank() }?.toDoubleOrNull()
                    val nextFunding = data.optLong("T", 0L).takeIf { it > 0L }
                    _events.tryEmit(
                        BinanceStreamEvent.MarkPriceUpdate(
                            symbol = sym,
                            markPrice = mark,
                            fundingRate = funding,
                            nextFundingTimeMs = nextFunding
                        )
                    )
                }
                "aggTrade" -> {
                    val sym = data.optString("s")
                    val px = data.optString("p").toDoubleOrNull() ?: return
                    val ts = data.optLong("T", now)
                    if (sym.isNotBlank() && px > 0.0) {
                        _events.tryEmit(BinanceStreamEvent.AggTradeUpdate(sym, px, ts))
                    }
                }
                "bookTicker" -> {
                    val sym = data.optString("s")
                    val bid = data.optString("b").toDoubleOrNull()
                    val ask = data.optString("a").toDoubleOrNull()
                    val bidQty = data.optString("B").toDoubleOrNull()
                    val askQty = data.optString("A").toDoubleOrNull()
                    if (sym.isNotBlank() && bid != null && ask != null && bid > 0.0 && ask >= bid) {
                        _events.tryEmit(BinanceStreamEvent.BookTickerUpdate(sym, bid, ask, bidQty, askQty))
                    }
                }
                "forceOrder" -> {
                    val o = data.optJSONObject("o") ?: return
                    val sym = o.optString("s")
                    val side = o.optString("S")
                    val qty = o.optString("q").toDoubleOrNull() ?: 0.0
                    val px = o.optString("ap").toDoubleOrNull()?.takeIf { it > 0.0 }
                        ?: o.optString("p").toDoubleOrNull() ?: 0.0
                    val ts = o.optLong("T", now)
                    if (sym.isNotBlank() && qty * px > 0.0) {
                        _events.tryEmit(BinanceStreamEvent.LiquidationEvent(sym, side, qty * px, ts))
                    }
                }
            }
        }.onFailure { err ->
            logThrottled("WARN", "WS parse error: ${err.message ?: err::class.simpleName}")
        }
    }

    companion object {
        fun defaultWsClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }
}

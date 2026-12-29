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
        val fundingRate: Double?
    ) : BinanceStreamEvent

    data class BookTickerUpdate(
        val symbol: String,
        val bestBid: Double,
        val bestAsk: Double
    ) : BinanceStreamEvent

    data class LiquidationEvent(
        val symbol: String,
        val side: String,
        val notionalUsd: Double,
        val timestampMs: Long
    ) : BinanceStreamEvent
}

/**
 * Combined Binance USD-M Futures WebSocket client with automatic exponential backoff reconnect.
 * Streams @kline_<signal>, @kline_<trend>, and @markPrice@1s over a single persistent socket.
 */
class BinanceWebSocketClient(
    private val client: OkHttpClient = defaultWsClient(),
    private val onDiagnostic: (String, String) -> Unit = { _, _ -> }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _events = MutableSharedFlow<BinanceStreamEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<BinanceStreamEvent> = _events.asSharedFlow()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    @Volatile private var activeSocket: WebSocket? = null
    @Volatile private var intentionallyClosed = true
    @Volatile var lastMessageMs: Long = 0L
        private set
    @Volatile private var lastErrorLogMs: Long = 0L
    private var reconnectJob: Job? = null
    private var backoffMs = 1_500L

    private var lastMode: BotMode = BotMode.PAPER
    private var lastSymbols: List<String> = emptyList()
    private var lastSignalInterval: String = "5m"
    private var lastTrendInterval: String = "30m"

    fun connect(
        mode: BotMode,
        symbols: List<String>,
        signalInterval: String,
        trendInterval: String
    ) {
        if (symbols.isEmpty()) return
        lastMode = mode
        lastSymbols = symbols
        lastSignalInterval = signalInterval
        lastTrendInterval = trendInterval
        intentionallyClosed = false
        reconnectJob?.cancel()
        backoffMs = 1_500L
        lastMessageMs = 0L
        openSocket()
    }

    fun triggerReconnectNow() {
        if (intentionallyClosed || lastSymbols.isEmpty()) return
        if (_connected.value) return
        reconnectJob?.cancel()
        backoffMs = 1_500L
        openSocket()
    }

    fun disconnect() {
        intentionallyClosed = true
        reconnectJob?.cancel()
        reconnectJob = null
        val old = activeSocket
        activeSocket = null
        old?.close(1000, "stopped")
        _connected.value = false
    }

    private fun openSocket() {
        val prev = activeSocket
        activeSocket = null
        prev?.cancel()

        val host = when (lastMode) {
            BotMode.TESTNET -> "wss://stream.binancefuture.com"
            BotMode.LIVE, BotMode.PAPER -> "wss://fstream.binance.com"
        }
        val streams = buildList {
            for (raw in lastSymbols) {
                val s = raw.trim().lowercase()
                if (s.isEmpty()) continue
                add("$s@kline_$lastSignalInterval")
                if (lastTrendInterval != lastSignalInterval) {
                    add("$s@kline_$lastTrendInterval")
                }
                add("$s@markPrice@1s")
                add("$s@bookTicker")
                add("$s@forceOrder")
            }
        }
        if (streams.isEmpty()) return
        val url = "$host/stream?streams=${streams.joinToString("/")}"
        val req = Request.Builder().url(url).build()

        val created = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== activeSocket) return
                backoffMs = 1_500L
                lastMessageMs = System.currentTimeMillis()
                _connected.value = true
                onDiagnostic("INFO", "WS connected (${lastSymbols.size} sym | $lastSignalInterval→$lastTrendInterval)")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== activeSocket) return
                lastMessageMs = System.currentTimeMillis()
                parseMessage(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== activeSocket) return
                _connected.value = false
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== activeSocket) return
                _connected.value = false
                if (!intentionallyClosed) {
                    logThrottled("WARN", "WS closed ($code); reconnecting…")
                    scheduleReconnect()
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== activeSocket) return
                _connected.value = false
                val httpCode = response?.code?.let { " HTTP $it" }.orEmpty()
                logThrottled("WARN", "WS failed$httpCode: ${t.message ?: t::class.simpleName}; fallback REST & retry")
                scheduleReconnect()
            }
        })
        activeSocket = created
    }

    private fun logThrottled(level: String, msg: String) {
        val now = System.currentTimeMillis()
        if (now - lastErrorLogMs >= 30_000L) {
            lastErrorLogMs = now
            onDiagnostic(level, msg)
        }
    }

    private fun scheduleReconnect() {
        if (intentionallyClosed) return
        if (reconnectJob?.isActive == true) return
        val delayNow = backoffMs
        backoffMs = min(30_000L, backoffMs * 2L)
        reconnectJob = scope.launch {
            delay(delayNow)
            if (!intentionallyClosed) {
                openSocket()
            }
        }
    }

    private fun parseMessage(text: String) {
        runCatching {
            val root = JSONObject(text)
            val data = root.optJSONObject("data") ?: root
            when (data.optString("e")) {
                "kline" -> {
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
                    val sym = data.getString("s")
                    val mark = data.getString("p").toDouble()
                    val funding = data.optString("r").takeIf { it.isNotBlank() }?.toDoubleOrNull()
                    _events.tryEmit(
                        BinanceStreamEvent.MarkPriceUpdate(
                            symbol = sym,
                            markPrice = mark,
                            fundingRate = funding
                        )
                    )
                }
                "bookTicker" -> {
                    val sym = data.optString("s")
                    val bid = data.optString("b").toDoubleOrNull()
                    val ask = data.optString("a").toDoubleOrNull()
                    if (sym.isNotBlank() && bid != null && ask != null && bid > 0.0 && ask >= bid) {
                        _events.tryEmit(BinanceStreamEvent.BookTickerUpdate(sym, bid, ask))
                    }
                }
                "forceOrder" -> {
                    val o = data.optJSONObject("o") ?: return
                    val sym = o.optString("s")
                    val side = o.optString("S")
                    val qty = o.optString("q").toDoubleOrNull() ?: 0.0
                    val px = o.optString("ap").toDoubleOrNull()?.takeIf { it > 0.0 }
                        ?: o.optString("p").toDoubleOrNull() ?: 0.0
                    val ts = o.optLong("T", System.currentTimeMillis())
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

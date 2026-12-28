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
}

/**
 * Combined Binance USD-M Futures WebSocket client with automatic exponential backoff reconnect.
 * Streams @kline_<signal>, @kline_<trend>, and @markPrice@1s over a single persistent socket.
 */
class BinanceWebSocketClient(
    private val client: OkHttpClient = defaultWsClient()
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _events = MutableSharedFlow<BinanceStreamEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<BinanceStreamEvent> = _events.asSharedFlow()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    @Volatile private var activeSocket: WebSocket? = null
    @Volatile private var intentionallyClosed = true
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
        activeSocket?.close(1000, "stopped")
        activeSocket = null
        _connected.value = false
    }

    private fun openSocket() {
        activeSocket?.cancel()
        activeSocket = null

        val host = when (lastMode) {
            BotMode.TESTNET -> "wss://stream.binancefuture.com"
            BotMode.LIVE, BotMode.PAPER -> "wss://fstream.binance.com"
        }
        val streams = buildList {
            for (raw in lastSymbols) {
                val s = raw.lowercase()
                add("$s@kline_$lastSignalInterval")
                if (lastTrendInterval != lastSignalInterval) {
                    add("$s@kline_$lastTrendInterval")
                }
                add("$s@markPrice@1s")
            }
        }
        val url = "$host/stream?streams=${streams.joinToString("/")}"
        val req = Request.Builder().url(url).build()

        activeSocket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                backoffMs = 1_500L
                _connected.value = true
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                parseMessage(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                _connected.value = false
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                _connected.value = false
                scheduleReconnect()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                _connected.value = false
                scheduleReconnect()
            }
        })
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
            val data = root.optJSONObject("data") ?: return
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
            }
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

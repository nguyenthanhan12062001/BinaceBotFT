package com.nexo.binance.core.data.network

import com.nexo.binance.core.model.BotMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed interface UserDataStreamEvent {
    data class OrderUpdate(
        val symbol: String,
        val side: String,
        val orderType: String,
        val status: String,
        val clientOrderId: String,
        val avgPrice: Double,
        val realizedProfit: Double,
        val isMaker: Boolean
    ) : UserDataStreamEvent

    data class AccountUpdate(
        val reason: String
    ) : UserDataStreamEvent
}

/**
 * Manages Binance USD-M Futures User Data WebSocket stream (`listenKey` + 25m keepalive)
 * for instant LIMIT_MAKER/TP/SL fill feedback without aggressive REST polling.
 */
class BinanceUserDataStream(
    private val scope: CoroutineScope,
    private val onDiagnostic: (String, String) -> Unit = { _, _ -> },
    private val httpClient: OkHttpClient = defaultClient()
) {
    private val _events = MutableSharedFlow<UserDataStreamEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<UserDataStreamEvent> = _events.asSharedFlow()

    @Volatile private var activeSocket: WebSocket? = null
    @Volatile private var activeListenKey: String? = null
    @Volatile private var activeRest: BinanceFuturesClient? = null
    @Volatile private var intentionallyClosed = true
    private var keepaliveJob: Job? = null
    private var backoffMs = 2_000L

    fun start(restClient: BinanceFuturesClient) {
        if (restClient.botMode() == BotMode.PAPER || !restClient.hasCredentials()) return
        stop()
        activeRest = restClient
        intentionallyClosed = false
        backoffMs = 2_000L
        keepaliveJob = scope.launch(Dispatchers.IO) {
            while (!intentionallyClosed) {
                try {
                    val baseUrl = restClient.restBaseUrl()
                    val listenKey = createListenKey(baseUrl, restClient.apiKeyValue())
                    if (listenKey == null) {
                        delay(backoffMs)
                        backoffMs = minOf(60_000L, backoffMs * 2L)
                        continue
                    }
                    activeListenKey = listenKey
                    backoffMs = 2_000L
                    openSocket(restClient, listenKey)
                    onDiagnostic("INFO", "User Data Stream /private đã kết nối (real-time)")

                    while (!intentionallyClosed && activeSocket != null) {
                        delay(KEEPALIVE_INTERVAL_MS)
                        if (intentionallyClosed) break
                        val ok = keepaliveListenKey(baseUrl, restClient.apiKeyValue(), listenKey)
                        if (!ok) {
                            onDiagnostic("WARN", "Keepalive User Data Stream lỗi — đang tạo listenKey mới")
                            break
                        }
                    }
                    activeSocket?.close(1000, "refresh")
                    activeSocket = null
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Exception) {
                    onDiagnostic("WARN", "User Data Stream lỗi: ${err.message ?: err::class.simpleName}")
                }
                if (!intentionallyClosed) {
                    delay(backoffMs)
                    backoffMs = minOf(60_000L, backoffMs * 2L)
                }
            }
        }
    }

    fun stop() {
        intentionallyClosed = true
        keepaliveJob?.cancel()
        keepaliveJob = null
        activeSocket?.close(1000, "stopped")
        activeSocket = null
        val keyToClose = activeListenKey
        val rest = activeRest
        activeListenKey = null
        activeRest = null
        if (keyToClose != null && rest != null && rest.hasCredentials()) {
            scope.launch(Dispatchers.IO) {
                runCatching { closeListenKey(rest.restBaseUrl(), rest.apiKeyValue(), keyToClose) }
            }
        }
    }

    private fun openSocket(rest: BinanceFuturesClient, listenKey: String) {
        val host = when (rest.botMode()) {
            BotMode.TESTNET -> if (rest.usesDemoTestnet()) "wss://demo-fstream.binance.com" else "wss://stream.binancefuture.com"
            BotMode.LIVE, BotMode.PAPER -> "wss://fstream.binance.com"
        }
        val req = Request.Builder().url("$host/private/ws?listenKey=$listenKey").build()
        activeSocket = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== activeSocket) return
                parseUserMessage(text)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== activeSocket || intentionallyClosed) return
                activeSocket = null
                onDiagnostic("WARN", "User WS đóng ($code); tự động nối lại…")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== activeSocket || intentionallyClosed) return
                activeSocket = null
                onDiagnostic("WARN", "User WS ngắt: ${t.message ?: t::class.simpleName}; tự động nối lại…")
            }
        })
    }

    private fun parseUserMessage(text: String) {
        runCatching {
            val root = JSONObject(text)
            when (root.optString("e")) {
                "ORDER_TRADE_UPDATE" -> {
                    val o = root.optJSONObject("o") ?: return
                    _events.tryEmit(
                        UserDataStreamEvent.OrderUpdate(
                            symbol = o.optString("s"),
                            side = o.optString("S"),
                            orderType = o.optString("o"),
                            status = o.optString("X"),
                            clientOrderId = o.optString("c"),
                            avgPrice = o.optString("ap").toDoubleOrNull() ?: 0.0,
                            realizedProfit = o.optString("rp").toDoubleOrNull() ?: 0.0,
                            isMaker = o.optBoolean("m", false)
                        )
                    )
                }
                "ACCOUNT_UPDATE" -> {
                    val reason = root.optJSONObject("a")?.optString("m").orEmpty()
                    _events.tryEmit(UserDataStreamEvent.AccountUpdate(reason))
                }
            }
        }
    }

    private fun createListenKey(baseUrl: String, apiKey: String): String? {
        val req = Request.Builder()
            .url("$baseUrl/fapi/v1/listenKey")
            .header("X-MBX-APIKEY", apiKey)
            .post("".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    onDiagnostic("WARN", "Không tạo được listenKey (HTTP ${resp.code})")
                    return null
                }
                JSONObject(resp.body?.string().orEmpty()).optString("listenKey").takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    private fun keepaliveListenKey(baseUrl: String, apiKey: String, listenKey: String): Boolean {
        val req = Request.Builder()
            .url("$baseUrl/fapi/v1/listenKey")
            .header("X-MBX-APIKEY", apiKey)
            .put("listenKey=$listenKey".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .build()
        return runCatching { httpClient.newCall(req).execute().use { it.isSuccessful } }.getOrDefault(false)
    }

    private fun closeListenKey(baseUrl: String, apiKey: String, listenKey: String) {
        val req = Request.Builder()
            .url("$baseUrl/fapi/v1/listenKey")
            .header("X-MBX-APIKEY", apiKey)
            .delete()
            .build()
        httpClient.newCall(req).execute().close()
    }

    companion object {
        private const val KEEPALIVE_INTERVAL_MS = 25 * 60_000L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }
}

package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.engine.TradingViewWebhookParser
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.WebhookSignal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException

/**
 * Opt-in loopback-only HTTP webhook receiver (127.0.0.1) for TradingView/external JSON alerts.
 */
class LocalWebhookServer(
    private val scope: CoroutineScope,
    private val onSignal: (WebhookSignal) -> Unit,
    private val onLog: (LogLevel, String, String) -> Unit
) {
    private var serverSocket: ServerSocket? = null
    private var job: Job? = null

    fun start(port: Int, tokenProvider: () -> String) {
        stop()
        val safePort = port.coerceIn(1024, 65535)
        job = scope.launch(Dispatchers.IO) {
            runCatching {
                val ss = ServerSocket(safePort, 8, InetAddress.getByName("127.0.0.1"))
                ss.soTimeout = 1500
                serverSocket = ss
                onLog(LogLevel.INFO, "HOOK", "Webhook listener bật tại http://127.0.0.1:$safePort/webhook")
                while (isActive && !ss.isClosed) {
                    val sock = try { ss.accept() } catch (_: SocketTimeoutException) { continue }
                    sock.use { client ->
                        try {
                            client.soTimeout = 5_000
                            val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
                            var contentLen = 0
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isBlank()) break
                                if (line.startsWith("Content-Length:", true)) {
                                    contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                                }
                            }
                            val buf = CharArray(contentLen.coerceIn(0, 8192))
                            var read = 0
                            while (read < buf.size) {
                                val r = reader.read(buf, read, buf.size - read)
                                if (r <= 0) break
                                read += r
                            }
                            val body = String(buf, 0, read)
                            val parsed = TradingViewWebhookParser.parseAndValidate(body, tokenProvider())
                            val out = client.getOutputStream()
                            parsed.onSuccess { sig ->
                                onSignal(sig)
                                val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n{\"ok\":true}"
                                out.write(resp.toByteArray(Charsets.UTF_8))
                            }.onFailure { err ->
                                onLog(LogLevel.WARN, "HOOK", "Webhook từ chối: ${err.message}")
                                val resp = "HTTP/1.1 400 Bad Request\r\nContent-Type: application/json\r\n\r\n{\"ok\":false}"
                                out.write(resp.toByteArray(Charsets.UTF_8))
                            }
                            out.flush()
                        } catch (_: SocketTimeoutException) {
                            onLog(LogLevel.WARN, "HOOK", "Webhook client timeout (5s) — đã đóng kết nối")
                        }
                    }
                }
            }.onFailure { err ->
                onLog(LogLevel.WARN, "HOOK", "Webhook listener dừng: ${err.message}")
            }
        }
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        job?.cancel()
        job = null
    }
}

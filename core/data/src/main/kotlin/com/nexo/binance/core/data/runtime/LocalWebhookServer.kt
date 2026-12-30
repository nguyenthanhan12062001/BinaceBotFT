package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.engine.TradingViewWebhookParser
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.WebhookSignal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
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
                            val input = client.getInputStream()
                            val out = client.getOutputStream()

                            val requestLine = readAsciiLineBounded(input, MAX_HEADER_LINE_BYTES)
                            if (requestLine == null) {
                                writeJsonResponse(out, 400, "Bad Request", """{"ok":false}""")
                                return@use
                            }
                            val parts = requestLine.split(" ")
                            if (parts.size < 2) {
                                writeJsonResponse(out, 400, "Bad Request", """{"ok":false}""")
                                return@use
                            }
                            val method = parts[0].uppercase()
                            val path = parts[1].substringBefore("?")
                            if (method != "POST") {
                                writeJsonResponse(out, 405, "Method Not Allowed", """{"ok":false}""")
                                return@use
                            }
                            if (path != "/webhook" && path != "/webhook/") {
                                writeJsonResponse(out, 404, "Not Found", """{"ok":false}""")
                                return@use
                            }

                            var contentLen = 0
                            var hasChunked = false
                            var headerCount = 0
                            var headerTooLarge = false
                            var badContentLength = false
                            while (true) {
                                val line = readAsciiLineBounded(input, MAX_HEADER_LINE_BYTES)
                                if (line == null) {
                                    headerTooLarge = true
                                    break
                                }
                                if (line.isEmpty()) break
                                headerCount++
                                if (headerCount > MAX_HEADER_COUNT) {
                                    headerTooLarge = true
                                    break
                                }
                                if (line.startsWith("Content-Length:", true)) {
                                    val parsedLen = line.substringAfter(":").trim().toIntOrNull()
                                    if (parsedLen == null || parsedLen < 0) badContentLength = true
                                    else contentLen = parsedLen
                                } else if (line.startsWith("Transfer-Encoding:", true) &&
                                    line.contains("chunked", ignoreCase = true)
                                ) {
                                    hasChunked = true
                                }
                            }
                            if (headerTooLarge) {
                                writeJsonResponse(out, 431, "Request Header Fields Too Large", """{"ok":false}""")
                                return@use
                            }
                            if (hasChunked || badContentLength) {
                                writeJsonResponse(out, 400, "Bad Request", """{"ok":false}""")
                                return@use
                            }
                            if (contentLen > MAX_BODY_BYTES) {
                                writeJsonResponse(out, 413, "Payload Too Large", """{"ok":false}""")
                                return@use
                            }

                            val buf = ByteArray(contentLen)
                            var offset = 0
                            while (offset < contentLen) {
                                val r = input.read(buf, offset, contentLen - offset)
                                if (r <= 0) break
                                offset += r
                            }
                            if (offset < contentLen) {
                                writeJsonResponse(out, 400, "Bad Request", """{"ok":false}""")
                                return@use
                            }
                            val body = String(buf, 0, offset, Charsets.UTF_8)
                            val parsed = TradingViewWebhookParser.parseAndValidate(body, tokenProvider())
                            parsed.onSuccess { sig ->
                                onSignal(sig)
                                writeJsonResponse(out, 200, "OK", """{"ok":true}""")
                            }.onFailure { err ->
                                onLog(LogLevel.WARN, "HOOK", "Webhook từ chối: ${err.message}")
                                writeJsonResponse(out, 400, "Bad Request", """{"ok":false}""")
                            }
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

    private fun readAsciiLineBounded(input: InputStream, maxBytes: Int): String? {
        val out = ByteArrayOutputStream(minOf(128, maxBytes))
        while (true) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) "" else out.toString("ISO-8859-1")
            if (b == '\n'.code) {
                val raw = out.toByteArray()
                val end = if (raw.isNotEmpty() && raw.last() == '\r'.code.toByte()) raw.size - 1 else raw.size
                return String(raw, 0, end, Charsets.ISO_8859_1)
            }
            if (out.size() >= maxBytes) return null
            out.write(b)
        }
    }

    private fun writeJsonResponse(out: OutputStream, status: Int, reason: String, jsonBody: String) {
        val bodyBytes = jsonBody.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(headers.toByteArray(Charsets.ISO_8859_1))
        out.write(bodyBytes)
        out.flush()
    }

    companion object {
        private const val MAX_HEADER_COUNT = 64
        private const val MAX_HEADER_LINE_BYTES = 2048
        private const val MAX_BODY_BYTES = 8192
    }
}

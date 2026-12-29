package com.nexo.binance.core.data.network

import com.nexo.binance.core.model.LogLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Mirrors notify.py: sends trade/warning/critical alerts with 300s spam deduplication.
 * Failures never interrupt the trading engine.
 */
class TelegramNotifier(
    private val tokenProvider: () -> String,
    private val chatIdProvider: () -> String,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
) {
    private val lastSent = ConcurrentHashMap<String, Long>()
    private val dateTimeFmt = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault())

    private fun formatLocalNow(ms: Long): String = synchronized(dateTimeFmt) { dateTimeFmt.format(Date(ms)) }

    fun isConfigured(): Boolean = tokenProvider().isNotBlank() && chatIdProvider().isNotBlank()

    suspend fun notifyEvent(level: LogLevel, message: String, isTradeEvent: Boolean) {
        if (!isConfigured()) return
        if (level == LogLevel.INFO && !isTradeEvent) return
        val now = System.currentTimeMillis()
        val key = message.take(80)
        val prev = lastSent[key] ?: 0L
        if (!isTradeEvent && now - prev < 300_000L) return
        lastSent[key] = now
        val stamped = if ("🕒" in message) message else "$message\n🕒 ${formatLocalNow(now)}"
        sendRaw(stamped)
    }

    suspend fun sendTestMessage(): Result<String> = withContext(Dispatchers.IO) {
        val token = tokenProvider()
        val chat = chatIdProvider()
        if (token.isBlank() || chat.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Missing Telegram token or chat ID"))
        }
        sendRaw("BotFT connection test OK ✅\n🕒 ${formatLocalNow(System.currentTimeMillis())}")
    }

    suspend fun sendStatusReport(text: String) {
        if (!isConfigured()) return
        sendRaw(text)
    }

    @Volatile private var lastUpdateId: Long = 0L

    /**
     * Polls Telegram Bot API `getUpdates` for authorized operator commands from the configured chatId:
     * `/status`, `/pause`, `/resume`, `/closeall` (Section 5).
     */
    suspend fun pollCommands(onCommand: suspend (String) -> String): Int = withContext(Dispatchers.IO) {
        if (!isConfigured()) return@withContext 0
        val token = tokenProvider().trim()
        val allowedChat = chatIdProvider().trim()
        val offsetParam = if (lastUpdateId > 0L) "&offset=${lastUpdateId + 1L}" else ""
        val url = "https://api.telegram.org/bot$token/getUpdates?timeout=0&limit=10$offsetParam"
        val req = Request.Builder().url(url).get().build()
        var handled = 0
        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use
                val body = resp.body?.string().orEmpty()
                val arr = org.json.JSONObject(body).optJSONArray("result") ?: return@use
                for (i in 0 until arr.length()) {
                    val upd = arr.getJSONObject(i)
                    val uid = upd.optLong("update_id", 0L)
                    if (uid > lastUpdateId) lastUpdateId = uid
                    val msg = upd.optJSONObject("message") ?: continue
                    val fromChat = msg.optJSONObject("chat")?.opt("id")?.toString()?.trim().orEmpty()
                    if (fromChat != allowedChat) continue
                    val text = msg.optString("text", "").trim().lowercase()
                    if (text.startsWith("/status") || text.startsWith("/pause") || text.startsWith("/resume") || text.startsWith("/closeall")) {
                        val reply = onCommand(text.substringBefore(" ").substringBefore("@"))
                        sendRaw(reply)
                        handled++
                    }
                }
            }
        }
        handled
    }

    private suspend fun sendRaw(text: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val token = tokenProvider().trim()
            val chat = chatIdProvider().trim()
            val url = "https://api.telegram.org/bot$token/sendMessage"
            val body = FormBody.Builder()
                .add("chat_id", chat)
                .add("text", text.take(3500))
                .build()
            val req = Request.Builder().url(url).post(body).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("Telegram HTTP ${resp.code}")
                }
                "Telegram sent OK"
            }
        }
    }
}

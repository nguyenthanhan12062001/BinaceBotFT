package com.nexo.binance.core.data.network

import com.nexo.binance.core.model.LogLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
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

    fun isConfigured(): Boolean = tokenProvider().isNotBlank() && chatIdProvider().isNotBlank()

    suspend fun notifyEvent(level: LogLevel, message: String, isTradeEvent: Boolean) {
        if (!isConfigured()) return
        if (level == LogLevel.INFO && !isTradeEvent) return
        val now = System.currentTimeMillis()
        val key = message.take(80)
        val prev = lastSent[key] ?: 0L
        if (!isTradeEvent && now - prev < 300_000L) return
        lastSent[key] = now
        sendRaw(message)
    }

    suspend fun sendTestMessage(): Result<String> = withContext(Dispatchers.IO) {
        val token = tokenProvider()
        val chat = chatIdProvider()
        if (token.isBlank() || chat.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Missing Telegram token or chat ID"))
        }
        sendRaw("BotFT connection test OK ✅")
    }

    suspend fun sendStatusReport(text: String) {
        if (!isConfigured()) return
        sendRaw(text)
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

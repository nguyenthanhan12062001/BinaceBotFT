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

    suspend fun sendHtml(
        htmlText: String,
        silent: Boolean = false,
        inlineButtons: List<List<Pair<String, String>>>? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!isConfigured()) return@withContext Result.failure(IllegalStateException("Telegram not configured"))
        runCatching {
            val token = tokenProvider().trim()
            val chat = chatIdProvider().trim()
            val url = "https://api.telegram.org/bot$token/sendMessage"
            val form = FormBody.Builder()
                .add("chat_id", chat)
                .add("text", htmlText.take(3800))
                .add("parse_mode", "HTML")
                .add("disable_web_page_preview", "true")
                .add("disable_notification", silent.toString())

            if (!inlineButtons.isNullOrEmpty()) {
                val keyboardJson = org.json.JSONObject().apply {
                    val rows = org.json.JSONArray()
                    inlineButtons.forEach { row ->
                        val rowArr = org.json.JSONArray()
                        row.forEach { (label, cbData) ->
                            rowArr.put(org.json.JSONObject().apply {
                                put("text", label)
                                put("callback_data", cbData.take(64))
                            })
                        }
                        rows.put(rowArr)
                    }
                    put("inline_keyboard", rows)
                }.toString()
                form.add("reply_markup", keyboardJson)
            }

            val req = Request.Builder().url(url).post(form.build()).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Telegram HTTP ${resp.code}")
                "Telegram sent OK"
            }
        }
    }

    suspend fun answerCallbackQuery(callbackQueryId: String, text: String? = null) = withContext(Dispatchers.IO) {
        if (!isConfigured() || callbackQueryId.isBlank()) return@withContext
        runCatching {
            val token = tokenProvider().trim()
            val url = "https://api.telegram.org/bot$token/answerCallbackQuery"
            val form = FormBody.Builder().add("callback_query_id", callbackQueryId)
            if (!text.isNullOrBlank()) form.add("text", text.take(180))
            client.newCall(Request.Builder().url(url).post(form.build()).build()).execute().close()
        }
    }

    @Volatile private var lastUpdateId: Long = 0L

    /**
     * Polls Telegram Bot API `getUpdates` for authorized operator slash commands
     * (`/status`, `/pause`, `/resume`, `/closeall`, `/positions`, `/pnl`, `/skip`, `/preset`)
     * and interactive `callback_query` button presses (`be:`, `pt:`, `cl:`, `ta:`, `tr:`, `df:`).
     */
    suspend fun pollCommands(
        onCallback: (suspend (String) -> String)? = null,
        onCommand: suspend (String) -> String
    ): Int = withContext(Dispatchers.IO) {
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

                    val cb = upd.optJSONObject("callback_query")
                    if (cb != null) {
                        val cbChat = cb.optJSONObject("message")?.optJSONObject("chat")?.opt("id")?.toString()?.trim().orEmpty()
                        val cbId = cb.optString("id", "")
                        val cbData = cb.optString("data", "").trim()
                        if (cbChat == allowedChat && cbData.isNotEmpty() && onCallback != null) {
                            val reply = onCallback(cbData)
                            answerCallbackQuery(cbId, reply)
                            if (reply.isNotBlank()) sendHtml(reply)
                            handled++
                        } else if (cbId.isNotEmpty()) {
                            answerCallbackQuery(cbId, "Không hợp lệ")
                        }
                        continue
                    }

                    val msg = upd.optJSONObject("message") ?: continue
                    val fromChat = msg.optJSONObject("chat")?.opt("id")?.toString()?.trim().orEmpty()
                    if (fromChat != allowedChat) continue
                    val rawText = msg.optString("text", "").trim()
                    val cmdLower = rawText.lowercase()
                    if (cmdLower.startsWith("/")) {
                        val cleanHead = cmdLower.substringBefore(" ").substringBefore("@")
                        val supported = setOf("/status", "/pause", "/resume", "/closeall", "/positions", "/pnl", "/skip", "/preset")
                        if (cleanHead in supported) {
                            val fullArgCmd = if (cleanHead == "/preset") {
                                val arg = rawText.substringAfter(" ", "").trim()
                                if (arg.isNotEmpty()) "/preset $arg" else "/preset"
                            } else cleanHead
                            val reply = onCommand(fullArgCmd)
                            if ("<b>" in reply || "<code>" in reply) sendHtml(reply) else sendRaw(reply)
                            handled++
                        }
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

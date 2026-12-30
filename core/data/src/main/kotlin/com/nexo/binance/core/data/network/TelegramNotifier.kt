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
        .build(),
    initialLastUpdateId: Long = 0L,
    private val onLastUpdateIdChanged: (Long) -> Unit = {},
    private val allowedSenderIdProvider: () -> String = { "" }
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
        sendHtml(TelegramCardFormatter.formatEventHtml(message, now))
    }

    suspend fun sendTestMessage(): Result<String> = withContext(Dispatchers.IO) {
        val token = tokenProvider()
        val chat = chatIdProvider()
        if (token.isBlank() || chat.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Missing Telegram token or chat ID"))
        }
        registerBotCommands()
        val html = buildString {
            appendLine("✅ <b>Kết nối Telegram BotFT thành công!</b>")
            appendLine("━━━━━━━━━━━━━━━━━━")
            appendLine("Gõ <code>/help</code> để xem danh sách lệnh điều khiển &amp; báo cáo.")
            append("🕒 ${formatLocalNow(System.currentTimeMillis())}")
        }
        sendHtml(html)
    }

    suspend fun sendStatusReport(text: String) {
        if (!isConfigured()) return
        if (isTrustedBotFtHtml(text)) sendHtml(text)
        else sendHtml(TelegramCardFormatter.formatEventHtml(text, System.currentTimeMillis()))
    }

    suspend fun registerBotCommands() = withContext(Dispatchers.IO) {
        if (!isConfigured()) return@withContext
        runCatching {
            val token = tokenProvider().trim()
            val url = "https://api.telegram.org/bot$token/setMyCommands"
            val commands = org.json.JSONArray().apply {
                listOf(
                    "status" to "Trạng thái bot, Equity & vị thế",
                    "positions" to "Vị thế đang mở (kèm nút BE/50%/Đóng)",
                    "pnl" to "Thống kê PnL hôm nay & 7 ngày",
                    "skip" to "Top lý do bỏ qua kèo gần đây",
                    "preset" to "Đổi nhanh preset cấu hình",
                    "pause" to "Tạm dừng mở lệnh mới",
                    "resume" to "Mở lại tín hiệu vào lệnh",
                    "closeall" to "Đóng khẩn cấp toàn bộ vị thế",
                    "help" to "Hướng dẫn sử dụng các lệnh"
                ).forEach { (cmd, desc) ->
                    put(org.json.JSONObject().apply {
                        put("command", cmd)
                        put("description", desc)
                    })
                }
            }.toString()
            val form = FormBody.Builder().add("commands", commands).build()
            client.newCall(Request.Builder().url(url).post(form).build()).execute().close()
        }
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

    @Volatile private var lastUpdateId: Long = initialLastUpdateId

    private fun isTrustedBotFtHtml(text: String): Boolean {
        if ("<b>" !in text && "<code>" !in text) return false
        val stripped = text
            .replace("<b>", "").replace("</b>", "")
            .replace("<code>", "").replace("</code>", "")
            .replace("&amp;", "").replace("&lt;", "").replace("&gt;", "")
        return '<' !in stripped && '>' !in stripped
    }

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
        val allowedSender = allowedSenderIdProvider().trim()
        val offsetParam = if (lastUpdateId > 0L) "&offset=${lastUpdateId + 1L}" else ""
        val url = "https://api.telegram.org/bot$token/getUpdates?timeout=0&limit=10$offsetParam"
        val req = Request.Builder().url(url).get().build()
        var handled = 0
        var prevOffset = lastUpdateId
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
                        val cbChatObj = cb.optJSONObject("message")?.optJSONObject("chat")
                        val cbChat = cbChatObj?.opt("id")?.toString()?.trim().orEmpty()
                        val cbFrom = cb.optJSONObject("from")?.opt("id")?.toString()?.trim().orEmpty()
                        val cbChatType = cbChatObj?.optString("type").orEmpty()
                        val isGroup = cbChatType == "group" || cbChatType == "supergroup"
                        val senderOk = allowedSender.isEmpty() || cbFrom == allowedSender
                        val cbId = cb.optString("id", "")
                        val cbData = cb.optString("data", "").trim()
                        val groupAllowed = !isGroup || allowedSender.isNotEmpty() || cbChat == allowedChat
                        if (cbChat == allowedChat && senderOk && groupAllowed && cbData.isNotEmpty() && onCallback != null) {
                            val reply = onCallback(cbData)
                            answerCallbackQuery(cbId, reply)
                            if (reply.isNotBlank()) sendHtml(TelegramCardFormatter.escapeHtml(reply))
                            handled++
                        } else if (cbId.isNotEmpty()) {
                            answerCallbackQuery(cbId, "Không hợp lệ")
                        }
                        continue
                    }

                    val msg = upd.optJSONObject("message") ?: continue
                    val chatObj = msg.optJSONObject("chat")
                    val fromChat = chatObj?.opt("id")?.toString()?.trim().orEmpty()
                    if (fromChat != allowedChat) continue
                    val fromUser = msg.optJSONObject("from")?.opt("id")?.toString()?.trim().orEmpty()
                    if (allowedSender.isNotEmpty() && fromUser != allowedSender) continue
                    val rawText = msg.optString("text", "").trim()
                    val cmdLower = rawText.lowercase()
                    if (cmdLower.startsWith("/")) {
                        val cleanHead = cmdLower.substringBefore(" ").substringBefore("@")
                        val supported = setOf(
                            "/status", "/pause", "/resume", "/closeall",
                            "/positions", "/pnl", "/skip", "/preset", "/help", "/start"
                        )
                        if (cleanHead in supported) {
                            val fullArgCmd = if (cleanHead == "/preset") {
                                val arg = rawText.substringAfter(" ", "").trim()
                                if (arg.isNotEmpty()) "/preset $arg" else "/preset"
                            } else cleanHead
                            val reply = onCommand(fullArgCmd)
                            if (reply.isNotBlank()) {
                                if (isTrustedBotFtHtml(reply)) sendHtml(reply)
                                else sendHtml(TelegramCardFormatter.formatEventHtml(reply, System.currentTimeMillis()))
                            }
                            handled++
                        }
                    }
                }
            }
        }
        if (lastUpdateId > prevOffset) {
            onLastUpdateIdChanged(lastUpdateId)
        }
        handled
    }

    private suspend fun sendRaw(text: String): Result<String> = sendHtml(TelegramCardFormatter.escapeHtml(text))
}

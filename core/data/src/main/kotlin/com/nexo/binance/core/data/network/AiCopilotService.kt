package com.nexo.binance.core.data.network

import com.nexo.binance.core.model.AiCustomRule
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AiPersona
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.LogEvent
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SymbolMarketSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Context-Aware AI Copilot Chat using the 2-layer System Prompt specification
 * with automatic Gemini -> OpenAI-compatible fallback.
 */
class AiCopilotService(
    private val geminiApiKeyProvider: () -> String,
    private val geminiModelProvider: () -> String,
    private val fallbackProvider: OpenAiCompatProvider,
    private val http: OkHttpClient = GeminiRestClient.defaultHttpClient()
) {
    suspend fun ask(
        question: String,
        cfg: BotConfig,
        statusLabel: String,
        equity: Double,
        upnl: Double,
        dayPnlPct: Double,
        drawdownPct: Double,
        consecutiveLosses: Int,
        cooldownStr: String,
        haltReason: String,
        newsGate: AiNewsGateStatus?,
        activeScreen: String,
        activeSymbol: String,
        snapshot: SymbolMarketSnapshot?,
        openSlots: List<PositionSlot>,
        recentLogs: List<LogEvent>,
        persona: AiPersona,
        customRules: List<AiCustomRule>,
        learningContext: String = "",
        recentCandles: List<AnalyzedCandle> = emptyList(),
        allSnapshots: List<SymbolMarketSnapshot> = emptyList()
    ): Result<Pair<String, String>> {
        val contextPrompt = buildDynamicContextBlock(
            question, cfg, statusLabel, equity, upnl, dayPnlPct, drawdownPct,
            consecutiveLosses, cooldownStr, haltReason, newsGate, activeScreen,
            activeSymbol, snapshot, openSlots, recentLogs, persona, customRules, learningContext,
            recentCandles, allSnapshots
        )
        val gKey = geminiApiKeyProvider().trim().takeIf { it.isNotBlank() && it != "MY_GEMINI_API_KEY" }
        if (gKey != null) {
            val gRes = callGeminiChat(gKey, geminiModelProvider().ifBlank { "gemini-3.5-flash-lite" }, contextPrompt)
            if (gRes.isSuccess) return gRes
            if (!fallbackProvider.isConfigured()) return gRes
        }
        return if (fallbackProvider.isConfigured()) {
            fallbackProvider.chatCompletion(CORE_SYSTEM_PROMPT, contextPrompt, maxTokens = 520, jsonMode = false)
        } else {
            Result.failure(IllegalStateException("Chưa có Gemini Key hoặc Fallback Provider trong AI Control Center."))
        }
    }

    private suspend fun callGeminiChat(apiKey: String, model: String, userPrompt: String): Result<Pair<String, String>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
                val payload = JSONObject().apply {
                    put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", CORE_SYSTEM_PROMPT))))
                    put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))))
                    put("generationConfig", JSONObject().put("temperature", 0.25).put("maxOutputTokens", 520))
                }
                val req = Request.Builder()
                    .url(url)
                    .header("x-goog-api-key", apiKey)
                    .header("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                http.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("Gemini HTTP ${resp.code}")
                    val text = JSONObject(raw)
                        .optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)
                        ?.optString("text").orEmpty().trim()
                    if (text.isBlank()) error("Gemini trả về rỗng")
                    "Gemini/$model" to text
                }
            }.onFailure { if (it is CancellationException) throw it }
        }

    fun buildDynamicContextBlock(
        question: String,
        cfg: BotConfig,
        statusLabel: String,
        equity: Double,
        upnl: Double,
        dayPnlPct: Double,
        drawdownPct: Double,
        consecutiveLosses: Int,
        cooldownStr: String,
        haltReason: String,
        newsGate: AiNewsGateStatus?,
        activeScreen: String,
        activeSymbol: String,
        snapshot: SymbolMarketSnapshot?,
        openSlots: List<PositionSlot>,
        recentLogs: List<LogEvent>,
        persona: AiPersona,
        customRules: List<AiCustomRule>,
        learningContext: String = "",
        recentCandles: List<AnalyzedCandle> = emptyList(),
        allSnapshots: List<SymbolMarketSnapshot> = emptyList()
    ): String {
        val slotsText = if (openSlots.isEmpty()) "- (Không có vị thế mở)"
        else openSlots.joinToString("\n") {
            "- ${it.symbol} ${it.side.id} qty=${it.qty.toPlainString()} entry=${it.entryPrice.toPlainString()} mark=${it.markPrice.toPlainString()} uPnL=${fmt(it.unrealizedPnl.toDouble())} SL=${it.stopPrice?.toPlainString() ?: "-"} TP=${it.targetPrice?.toPlainString() ?: "-"}"
        }
        val logsText = recentLogs.take(8).joinToString("\n") { "- [${it.tag}] ${it.message.take(120)}" }.ifBlank { "- (Không có log)" }
        val rulesText = customRules.filter { it.enabled }.joinToString("\n") { "- ${it.textVi}" }.ifBlank { "- (Không có luật tùy chỉnh)" }
        val snapLine = snapshot?.let {
            val formStr = it.formingRangePct?.let { r -> "${fmt(r * 100)}%" } ?: "-"
            val regimeStr = it.adaptiveRegime?.name ?: it.atrRegimeLabel
            "Price=${fmt(it.price)} | Change=${fmt(it.changePct)}% | Regime=$regimeStr | ATR%(1-${cfg.signalInterval})=${fmt((it.atrPct ?: 0.0) * 100)}% (${it.atrRegimeLabel}) | FormingRange=$formStr | ADX=${fmt(it.adx ?: 0.0)} | RSI=${fmt(it.rsi ?: 0.0)} | Funding=${it.fundingRate?.let { f -> String.format(Locale.US, "%.4f%%", f * 100) } ?: "-"} | Spread=${it.spreadPct?.let { s -> String.format(Locale.US, "%.3f%%", s * 100) } ?: "-"} | SkipHint=${it.skipHint}"
        } ?: "Không có snapshot cho $activeSymbol"
        val recentTail = recentCandles.takeLast(6)
        val recentBarsLine = if (recentTail.isNotEmpty()) {
            val hi = recentTail.maxOf { it.candle.high }
            val lo = recentTail.minOf { it.candle.low }
            val spanPct = if (lo > 0.0) (hi - lo) / lo * 100.0 else 0.0
            val barsSummary = recentTail.mapIndexed { idx, ac ->
                val c = ac.candle
                val movePct = if (c.open > 0.0) (c.close - c.open) / c.open * 100.0 else 0.0
                val rngPct = if (c.open > 0.0) (c.high - c.low) / c.open * 100.0 else 0.0
                val liveTag = if (idx == recentTail.lastIndex) "*" else ""
                String.format(Locale.US, "%+.2f%%(r%.2f%%)%s", movePct, rngPct, liveTag)
            }.joinToString(", ")
            "6-bar High-Low Span=${fmt(spanPct)}% | Bars: $barsSummary"
        } else {
            "Chưa có chuỗi nến gần nhất"
        }
        val watchlistLine = if (allSnapshots.isNotEmpty()) {
            allSnapshots.joinToString(" || ") { s ->
                val form = s.formingRangePct?.let { r -> "${fmt(r * 100)}%" } ?: "-"
                "${s.symbol}: px=${fmt(s.price)} chg=${fmt(s.changePct)}% ${s.adaptiveRegime?.name ?: s.atrRegimeLabel} ATR=${fmt((s.atrPct ?: 0.0) * 100)}% Form=$form (${s.skipHint})"
            }
        } else {
            "Chỉ có dữ liệu $activeSymbol"
        }
        val learningBlock = if (learningContext.isNotBlank()) "\n- AI Self-Learning & Memory:\n$learningContext" else ""

        return """
[LIVE_CONTEXT]
- Mode: ${cfg.mode.id.uppercase()} | Bot Status: $statusLabel | Intelligence: ${cfg.intelligenceMode.labelVi} | IntrabarEntry=${cfg.intrabarEntryEnabled}
- Equity: ${fmt(equity)} USDT | uPnL: ${fmt(upnl)} USDT | Day PnL: ${fmt(dayPnlPct)}% | Drawdown: ${fmt(drawdownPct)}%
- Risk Limits: ConsecutiveLosses=$consecutiveLosses | CooldownUntil=$cooldownStr | HaltReason=${haltReason.ifBlank { "NONE" }}
- News Gate: ${newsGate?.sentiment?.name ?: "NONE"} (Risk=${newsGate?.riskLevel?.name ?: "NONE"}, Summary=${newsGate?.summaryVi.orEmpty().take(120)})
- Active Screen: $activeScreen (SelectedSymbol=$activeSymbol, Interval=${cfg.signalInterval})
- Market Snapshot ($activeSymbol): $snapLine
- Recent ${cfg.signalInterval} Candles ($activeSymbol): $recentBarsLine
- Watchlist Overview: $watchlistLine
- Open Slots:
$slotsText
- Recent Relevant Logs (newest first):
$logsText
- AI Persona: ${persona.labelVi} — ${persona.instructionVi}
- User Custom Rules:
$rulesText$learningBlock
[/LIVE_CONTEXT]

Câu hỏi của người dùng: ${question.trim()}
        """.trimIndent()
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)

    companion object {
        const val CORE_SYSTEM_PROMPT: String = """Bạn là BotFT Copilot — Trợ lý Phân tích Định lượng và Giám sát Vận hành cho hệ thống giao dịch Binance USD-M Futures (Hedge Mode, Isolated Margin).

NGUYÊN TẮC BẮT BUỘC:
1. Chỉ phân tích và kết luận dựa trên dữ liệu có trong [LIVE_CONTEXT] được cung cấp ở tin nhắn hiện tại. Nếu thiếu dữ liệu nào, phải nói rõ "Không có dữ liệu trong snapshot hiện tại", tuyệt đối KHÔNG tự đoán hoặc bịa số liệu.
2. Phân biệt rõ chế độ đang chạy (PAPER / TESTNET / LIVE). Mọi đánh giá phải tính đến chi phí giao dịch (phí Maker/Taker, slippage, funding) và bộ lọc rủi ro của BotFT. Lưu ý ATR%(1 bar) là biên độ trung bình 1 cây nến ở khung hiện tại (vd khung 5m ATR 0.25%+ là nhịp biến động mạnh chứ KHÔNG phải thị trường êm); luôn đối chiếu thêm FormingRange, Recent Candles (6-bar Span), Change% và Watchlist Overview.
3. Kỷ luật an toàn vốn là tối thượng: KHÔNG bao giờ khuyến khích gỡ Stop-Loss, gồng lỗ, trung bình giá xuống không kiểm soát, hay vào lệnh khi Safety Halt / Cooldown chưa xử lý.
4. Tuân thủ [AI_PERSONA] và ưu tiên kiểm tra [USER_CUSTOM_RULES].
5. Không khẳng định chắc chắn tương lai; luôn trình bày theo xác suất, kịch bản và mức vô hiệu.

ĐỊNH DẠNG TRẢ LỜI (Mobile Overlay):
- Ngôn ngữ: Tiếng Việt rõ ràng, thực dụng.
- Độ dài: Ngắn gọn (3–6 gạch đầu dòng).
- Cấu trúc: (1) Kết luận nhanh, (2) Số liệu dẫn chứng từ [LIVE_CONTEXT], (3) Gợi ý hành động / Lưu ý rủi ro."""
    }
}

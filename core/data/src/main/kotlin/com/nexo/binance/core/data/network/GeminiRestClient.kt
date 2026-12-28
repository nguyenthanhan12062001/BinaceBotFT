package com.nexo.binance.core.data.network

import com.nexo.binance.core.model.AiBacktestAdvice
import com.nexo.binance.core.model.AiChartAnalysis
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BacktestGridCandidate
import com.nexo.binance.core.model.BacktestResult
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.GeminiModelOption
import com.nexo.binance.core.model.NewsHeadline
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SymbolMarketSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Direct Gemini Free-Tier REST API client via OkHttp.
 * Uses user-configured or BuildConfig key via `x-goog-api-key` header (never in URL or logs).
 */
class GeminiRestClient(
    private val apiKeyProvider: () -> String,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(28, TimeUnit.SECONDS)
        .build()
) {
    @Volatile
    var preferredModel: String = ""

    @Volatile
    private var autoDiscoveredModel: String? = null

    fun isConfigured(): Boolean = resolveKey().isNotBlank()

    private fun resolveKey(): String {
        val raw = apiKeyProvider().trim()
        return if (raw.isBlank() || raw == "MY_GEMINI_API_KEY") "" else raw
    }

    suspend fun listSupportedModels(): Result<List<GeminiModelOption>> = withContext(Dispatchers.IO) {
        val key = resolveKey()
        if (key.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Chưa có Gemini API Key. Nhập key miễn phí trước khi tải model."))
        }
        runCatching {
            val collected = mutableListOf<GeminiModelOption>()
            var pageToken: String? = null
            var pages = 0
            while (pages < 2) {
                pages++
                val baseUrl = "https://generativelanguage.googleapis.com/v1beta/models?pageSize=100"
                val url = if (pageToken.isNullOrBlank()) baseUrl else "$baseUrl&pageToken=$pageToken"
                val req = Request.Builder()
                    .url(url)
                    .header("x-goog-api-key", key)
                    .get()
                    .build()
                val raw = client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (resp.code == 401 || resp.code == 403) {
                        error("Gemini API Key không hợp lệ hoặc bị từ chối (HTTP ${resp.code}).")
                    }
                    if (!resp.isSuccessful) {
                        val msg = runCatching { JSONObject(body).optJSONObject("error")?.optString("message") }.getOrNull().orEmpty()
                        error("Load models HTTP ${resp.code}${if (msg.isNotBlank()) ": $msg" else ""}")
                    }
                    body
                }
                val root = JSONObject(raw)
                val arr = root.optJSONArray("models") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val methods = obj.optJSONArray("supportedGenerationMethods") ?: continue
                    var supportsGen = false
                    for (j in 0 until methods.length()) {
                        if (methods.optString(j) == "generateContent") {
                            supportsGen = true
                            break
                        }
                    }
                    if (!supportsGen) continue
                    val id = obj.optString("name").removePrefix("models/").trim()
                    if (id.isBlank()) continue
                    if (id.contains("embedding", true) || id.contains("imagen", true) || id.contains("veo", true) || id.contains("aqa", true)) continue
                    collected += GeminiModelOption(
                        id = id,
                        displayName = obj.optString("displayName").ifBlank { id },
                        description = obj.optString("description").take(100)
                    )
                }
                pageToken = root.optString("nextPageToken").takeIf { it.isNotBlank() }
                if (pageToken == null) break
            }
            val sorted = collected.distinctBy { it.id }.sortedBy { modelPriority(it.id) }
            sorted.firstOrNull()?.let { autoDiscoveredModel = it.id }
            sorted
        }
    }

    suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        val prompt = "Reply ONLY with JSON: {\"status\":\"ok\"}"
        generateJsonWithModel(prompt, maxTokens = 80).map { (usedModel, _) ->
            "Gemini OK ($usedModel)"
        }
    }

    suspend fun evaluateNewsGate(
        headlines: List<NewsHeadline>,
        sourceCount: Int,
        snapshots: List<SymbolMarketSnapshot>
    ): Result<AiNewsGateStatus> = withContext(Dispatchers.IO) {
        val prompt = GeminiPromptCodec.buildNewsGatePrompt(headlines, sourceCount, snapshots)
        generateJson(prompt, maxTokens = 550).map { json ->
            GeminiPromptCodec.parseNewsGate(json, headlines, sourceCount)
        }
    }

    suspend fun analyzeChartWithNews(
        symbol: String,
        interval: String,
        candles: List<AnalyzedCandle>,
        slot: PositionSlot?,
        snapshot: SymbolMarketSnapshot?,
        headlines: List<NewsHeadline>,
        sourceCount: Int
    ): Result<AiChartAnalysis> = withContext(Dispatchers.IO) {
        val prompt = GeminiPromptCodec.buildChartAnalysisPrompt(symbol, interval, candles, slot, snapshot, headlines, sourceCount)
        generateJson(prompt, maxTokens = 700).map { json ->
            GeminiPromptCodec.parseChartAnalysis(json, symbol, headlines, sourceCount)
        }
    }

    suspend fun parseBacktestGoal(
        userPrompt: String,
        currentConfig: BotConfig,
        availableSymbols: List<String>
    ): Result<BacktestConfig> = withContext(Dispatchers.IO) {
        val prompt = GeminiPromptCodec.buildBacktestGoalPrompt(userPrompt, availableSymbols)
        generateJson(prompt, maxTokens = 450).map { json ->
            GeminiPromptCodec.parseBacktestConfig(json, currentConfig, availableSymbols)
        }
    }

    suspend fun reviewBacktestAndGrid(
        result: BacktestResult?,
        gridCandidates: List<BacktestGridCandidate>
    ): Result<AiBacktestAdvice> = withContext(Dispatchers.IO) {
        val prompt = GeminiPromptCodec.buildBacktestReviewPrompt(result, gridCandidates)
        generateJson(prompt, maxTokens = 600).map { json ->
            GeminiPromptCodec.parseBacktestAdvice(json, gridCandidates)
        }
    }

    private suspend fun generateJson(prompt: String, maxTokens: Int): Result<JSONObject> =
        generateJsonWithModel(prompt, maxTokens).map { it.second }

    private suspend fun generateJsonWithModel(prompt: String, maxTokens: Int): Result<Pair<String, JSONObject>> {
        val key = resolveKey()
        if (key.isBlank()) {
            return Result.failure(IllegalStateException("Chưa có Gemini API Key. Nhập key miễn phí trong Cài đặt → API & Bảo mật."))
        }
        val candidates = LinkedHashSet<String>()
        preferredModel.trim().takeIf { it.isNotEmpty() }?.let { candidates += it }
        autoDiscoveredModel?.takeIf { it.isNotEmpty() }?.let { candidates += it }
        candidates.addAll(DEFAULT_FALLBACK_MODELS)

        var lastFailure: Throwable? = null
        for (modelId in candidates) {
            val res = callGeminiModel(modelId, key, prompt, maxTokens)
            if (res.isSuccess) return Result.success(modelId to res.getOrThrow())
            lastFailure = res.exceptionOrNull()
            if (!isModelNotFoundError(lastFailure)) return Result.failure(lastFailure!!)
        }

        // All static/cached candidates 404'd: dynamically query GET /v1beta/models for this key.
        val liveModels = listSupportedModels().getOrNull().orEmpty()
        for (opt in liveModels) {
            if (opt.id in candidates) continue
            val res = callGeminiModel(opt.id, key, prompt, maxTokens)
            if (res.isSuccess) {
                autoDiscoveredModel = opt.id
                return Result.success(opt.id to res.getOrThrow())
            }
            lastFailure = res.exceptionOrNull()
            if (!isModelNotFoundError(lastFailure)) return Result.failure(lastFailure!!)
        }
        return Result.failure(lastFailure ?: IllegalStateException("Không tìm thấy model Gemini khả dụng cho API Key này."))
    }

    private fun isModelNotFoundError(err: Throwable?): Boolean {
        val msg = err?.message.orEmpty()
        return msg.contains("HTTP 404") || msg.contains("not found", ignoreCase = true) || msg.contains("not supported for generateContent", ignoreCase = true)
    }

    private fun modelPriority(id: String): Int {
        val low = id.lowercase()
        return when {
            low == "gemini-flash-latest" -> 0
            low == "gemini-2.5-flash-lite" -> 1
            low.startsWith("gemini-3") && low.contains("flash-lite") -> 2
            low.startsWith("gemini-3") && low.contains("flash") -> 3
            low.contains("flash-lite") -> 4
            low.contains("flash") -> 5
            low.contains("pro") -> 6
            else -> 7
        }
    }

    private fun callGeminiModel(
        model: String,
        apiKey: String,
        prompt: String,
        maxTokens: Int
    ): Result<JSONObject> = runCatching {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        val payload = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            }))
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.2)
                put("maxOutputTokens", maxTokens)
                put("responseMimeType", "application/json")
            })
        }
        val req = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 429) {
                error("Gemini Free-Tier đạt giới hạn tốc độ (HTTP 429). Vui lòng đợi 30–60s rồi thử lại.")
            }
            if (resp.code == 401 || resp.code == 403) {
                error("Gemini API Key không hợp lệ hoặc bị từ chối (HTTP ${resp.code}).")
            }
            if (!resp.isSuccessful) {
                val msg = runCatching {
                    JSONObject(raw).optJSONObject("error")?.optString("message")
                }.getOrNull().orEmpty()
                error("Gemini HTTP ${resp.code} ($model)${if (msg.isNotBlank()) ": $msg" else ""}")
            }
            val root = JSONObject(raw)
            val text = root.optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.optJSONObject(0)
                ?.optString("text")
                .orEmpty()
            if (text.isBlank()) error("Gemini trả về nội dung trống")
            extractJsonObject(text)
        }
    }

    private fun extractJsonObject(text: String): JSONObject {
        val cleaned = text.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        val slice = if (start in 0..<end) cleaned.substring(start, end + 1) else cleaned
        return JSONObject(slice)
    }

    companion object {
        private val DEFAULT_FALLBACK_MODELS = listOf(
            "gemini-flash-latest",
            "gemini-2.5-flash-lite",
            "gemini-3-flash-preview",
            "gemini-2.5-flash"
        )
    }
}

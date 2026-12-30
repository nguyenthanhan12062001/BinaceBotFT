package com.nexo.binance.core.data.network

import com.nexo.binance.core.model.AiBacktestAdvice
import com.nexo.binance.core.model.AiChartAnalysis
import com.nexo.binance.core.model.AiEntryDecision
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AiPositionWatchAdvice
import com.nexo.binance.core.model.AiPostTradeAudit
import com.nexo.binance.core.model.AiRegimeProposal
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BacktestGridCandidate
import com.nexo.binance.core.model.BacktestResult
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.GeminiModelOption
import com.nexo.binance.core.model.NewsHeadline
import com.nexo.binance.core.model.OrderflowSnapshot
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.SymbolMarketSnapshot
import com.nexo.binance.core.model.TrendCandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

internal object Ipv4FirstDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val all = Dns.SYSTEM.lookup(hostname)
        val ipv4 = all.filterIsInstance<Inet4Address>()
        val ipv6 = all.filterNot { it is Inet4Address }
        return if (ipv4.isNotEmpty()) ipv4 + ipv6 else all
    }
}

/**
 * Direct Gemini Free-Tier REST API client via OkHttp.
 * Uses user-configured or BuildConfig key via `x-goog-api-key` header (never in URL or logs).
 */
class GeminiRestClient(
    private val apiKeyProvider: () -> String,
    private val client: OkHttpClient = defaultHttpClient()
) {
    val quota = AiQuotaManager()

    @Volatile var preferredModel: String = ""
    @Volatile var personaRulesProvider: () -> String = { "" }
    @Volatile var fallbackJsonProvider: (suspend (String, String, Int) -> Result<Pair<String, String>>)? = null
    @Volatile private var autoDiscoveredModel: String? = null
    @Volatile private var cachedLiveModels: List<GeminiModelOption> = emptyList()

    fun isConfigured(): Boolean = resolveKey().isNotBlank()

    fun hasLoadedLiveModels(): Boolean = cachedLiveModels.isNotEmpty()

    fun currentAvailableModels(): List<GeminiModelOption> =
        if (cachedLiveModels.isNotEmpty()) cachedLiveModels else BUILTIN_FREE_TIER_MODELS

    private fun resolveKey(): String {
        val raw = apiKeyProvider().trim()
        return if (raw.isBlank() || raw == "MY_GEMINI_API_KEY") "" else raw
    }

    suspend fun listSupportedModels(): Result<List<GeminiModelOption>> = withContext(Dispatchers.IO) {
        val key = resolveKey()
        if (key.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Chưa có Gemini API Key. Nhập key miễn phí trước khi tải model."))
        }
        val probeClient = client.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
        runCatching {
            val collected = mutableListOf<GeminiModelOption>()
            var pageToken: String? = null
            var pages = 0
            while (pages < 2) {
                pages++
                val baseUrl = "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000"
                val url = if (pageToken.isNullOrBlank()) baseUrl else "$baseUrl&pageToken=${URLEncoder.encode(pageToken, "UTF-8")}"
                val req = Request.Builder()
                    .url(url)
                    .header("x-goog-api-key", key)
                    .get()
                    .build()
                val raw = try {
                    probeClient.newCall(req).execute().use { resp ->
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
                } catch (io: IOException) {
                    client.connectionPool.evictAll()
                    throw io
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
            if (sorted.isNotEmpty()) {
                cachedLiveModels = sorted
                autoDiscoveredModel = sorted.first().id
            }
            sorted
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        val prompt = "Reply ONLY with JSON: {\"status\":\"ok\"}"
        generateJsonWithModel(prompt, maxTokens = 80, fastProbe = true).map { (usedModel, _) ->
            "Gemini OK ($usedModel)"
        }
    }

    suspend fun evaluateNewsGate(
        headlines: List<NewsHeadline>,
        sourceCount: Int,
        snapshots: List<SymbolMarketSnapshot>,
        macroCount: Int = 0,
        memoryContext: String = "",
        isAuto: Boolean = false
    ): Result<AiNewsGateStatus> = withContext(Dispatchers.IO) {
        val prompt = GeminiPromptCodec.buildNewsGatePrompt(headlines, sourceCount, macroCount, snapshots, memoryContext)
        val track = if (isAuto) AiModelTrack.FAST else AiModelTrack.DEEP
        val prio = if (isAuto) AiQuotaPriority.STANDARD_AUTO else AiQuotaPriority.CRITICAL_OR_MANUAL
        generateJson(prompt, maxTokens = 550, track = track, priority = prio).map { json ->
            GeminiPromptCodec.parseNewsGate(json, headlines, sourceCount, macroCount)
        }
    }

    suspend fun analyzeChartWithNews(
        symbol: String,
        interval: String,
        candles: List<AnalyzedCandle>,
        slot: PositionSlot?,
        snapshot: SymbolMarketSnapshot?,
        headlines: List<NewsHeadline>,
        sourceCount: Int,
        macroCount: Int = 0,
        memoryContext: String = ""
    ): Result<AiChartAnalysis> = withContext(Dispatchers.IO) {
        val prompt = GeminiPromptCodec.buildChartAnalysisPrompt(
            symbol, interval, candles, slot, snapshot, headlines, sourceCount, macroCount, memoryContext
        )
        generateJson(prompt, maxTokens = 700).map { json ->
            GeminiPromptCodec.parseChartAnalysis(json, symbol, headlines, sourceCount, macroCount)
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
        generateJson(prompt, maxTokens = 600, track = AiModelTrack.DEEP).map { json ->
            GeminiPromptCodec.parseBacktestAdvice(json, gridCandidates)
        }
    }

    suspend fun evaluatePreEntry(
        symbol: String,
        side: PositionSide,
        strategy: StrategyId,
        signalFrame: List<AnalyzedCandle>,
        trendFrame: List<TrendCandle>?,
        newsStatus: AiNewsGateStatus?,
        fundingRate: Double?,
        spreadPct: Double?,
        memoryContext: String = "",
        orderflow: OrderflowSnapshot? = null
    ): Result<AiEntryDecision> = withContext(Dispatchers.IO) {
        val prompt = AiAutopilotCodec.buildPreEntryPrompt(
            symbol, side, strategy, signalFrame, trendFrame, newsStatus, fundingRate, spreadPct, memoryContext, orderflow
        )
        generateJsonWithModel(
            prompt = prompt,
            maxTokens = 180,
            fastProbe = true,
            track = AiModelTrack.FAST,
            priority = AiQuotaPriority.BACKGROUND_FILTER,
            dedupKey = "$symbol:${side.id}"
        ).map { (_, json) -> AiAutopilotCodec.parseEntryDecision(json) }
    }

    suspend fun watchOpenPositions(
        slots: Map<String, PositionSlot>,
        analyzedBySymbol: Map<String, List<AnalyzedCandle>>,
        newsStatus: AiNewsGateStatus?,
        memoryContext: String = ""
    ): Result<List<AiPositionWatchAdvice>> = withContext(Dispatchers.IO) {
        val prompt = AiAutopilotCodec.buildPositionWatcherPrompt(slots, analyzedBySymbol, newsStatus, memoryContext)
        generateJson(
            prompt = prompt,
            maxTokens = 400,
            track = AiModelTrack.FAST,
            priority = AiQuotaPriority.STANDARD_AUTO
        ).map { AiAutopilotCodec.parsePositionWatchList(it) }
    }

    suspend fun proposeRegimeAdaptation(
        cfg: BotConfig,
        snapshots: List<SymbolMarketSnapshot>,
        newsStatus: AiNewsGateStatus?,
        recentSkipHints: List<String>,
        memoryContext: String = ""
    ): Result<AiRegimeProposal> = withContext(Dispatchers.IO) {
        val prompt = AiAutopilotCodec.buildRegimeTunerPrompt(cfg, snapshots, newsStatus, recentSkipHints, memoryContext)
        generateJson(
            prompt = prompt,
            maxTokens = 400,
            track = AiModelTrack.FAST,
            priority = AiQuotaPriority.STANDARD_AUTO
        ).map { AiAutopilotCodec.parseRegimeProposal(it, cfg) }
    }

    suspend fun runBriefingPrompt(prompt: String): Result<JSONObject> = withContext(Dispatchers.IO) {
        generateJson(
            prompt = prompt,
            maxTokens = 280,
            track = AiModelTrack.FAST,
            priority = AiQuotaPriority.STANDARD_AUTO
        )
    }

    suspend fun auditClosedTrades(
        trades: List<ClosedTradeRecord>,
        cfg: BotConfig,
        manual: Boolean,
        memoryContext: String = "",
        equityUsdt: Double? = null,
        extraFeedback: String = ""
    ): Result<AiPostTradeAudit> = withContext(Dispatchers.IO) {
        val prompt = AiAutopilotCodec.buildPostTradeAuditPrompt(trades, cfg, memoryContext, equityUsdt, extraFeedback)
        val prio = if (manual) AiQuotaPriority.CRITICAL_OR_MANUAL else AiQuotaPriority.STANDARD_AUTO
        generateJson(prompt, maxTokens = 550, track = AiModelTrack.DEEP, priority = prio)
            .map { AiAutopilotCodec.parsePostTradeAudit(it) }
    }

    private suspend fun generateJson(
        prompt: String,
        maxTokens: Int,
        track: AiModelTrack = AiModelTrack.DEEP,
        priority: AiQuotaPriority = AiQuotaPriority.CRITICAL_OR_MANUAL
    ): Result<JSONObject> =
        generateJsonWithModel(prompt, maxTokens, fastProbe = false, track = track, priority = priority).map { it.second }

    private suspend fun tryFallbackJson(sysInst: String, prompt: String, maxTokens: Int): Result<Pair<String, JSONObject>>? {
        val fb = fallbackJsonProvider ?: return null
        val res = fb(sysInst, prompt, maxTokens)
        return res.mapCatching { (tag, text) -> tag to extractJsonObject(text) }
    }

    private suspend fun generateJsonWithModel(
        prompt: String,
        maxTokens: Int,
        fastProbe: Boolean,
        track: AiModelTrack = AiModelTrack.DEEP,
        priority: AiQuotaPriority = AiQuotaPriority.CRITICAL_OR_MANUAL,
        dedupKey: String? = null
    ): Result<Pair<String, JSONObject>> {
        val sysInst = personaRulesProvider().trim()
        val key = resolveKey()
        if (key.isBlank()) {
            tryFallbackJson(sysInst, prompt, maxTokens)?.takeIf { it.isSuccess }?.let { return it }
            return Result.failure(IllegalStateException("Chưa có Gemini API Key. Nhập key miễn phí trong Cài đặt → API & Bảo mật."))
        }
        if (!quota.tryAcquire(priority, dedupKey)) {
            tryFallbackJson(sysInst, prompt, maxTokens)?.takeIf { it.isSuccess }?.let { return it }
            val br = quota.breakerStatus()
            val msg = if (br.tripped) "AI tạm ngắt (${br.reason}) — tự động chạy BOT THUẦN" else "AI Quota Guard: tạm hoãn (${quota.statusSummary()})."
            return Result.failure(IllegalStateException(msg))
        }
        val activeClient = if (fastProbe) client.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build() else client
        val candidates = quota.candidateOrder(track, preferredModel, autoDiscoveredModel, DEFAULT_FALLBACK_MODELS)

        var lastFailure: Throwable? = null
        var transientRetries = 0
        for (modelId in candidates) {
            val res = callGeminiModel(activeClient, modelId, key, sysInst, prompt, maxTokens)
            if (res.isSuccess) {
                quota.recordSuccess()
                return Result.success(modelId to res.getOrThrow())
            }
            lastFailure = res.exceptionOrNull()
            if (isModelNotFoundError(lastFailure)) continue
            if (isTransientModelError(lastFailure) && transientRetries < 2) { transientRetries++; continue }
            if (lastFailure?.message?.contains("429") != true && lastFailure?.message?.contains("401") != true && lastFailure?.message?.contains("403") != true) {
                quota.recordNetworkFailure()
            }
            tryFallbackJson(sysInst, prompt, maxTokens)?.takeIf { it.isSuccess }?.let { return it }
            return Result.failure(friendlyFailure(lastFailure!!))
        }

        val liveModels = listSupportedModels().getOrNull().orEmpty()
        for (opt in liveModels) {
            if (opt.id in candidates) continue
            val res = callGeminiModel(activeClient, opt.id, key, sysInst, prompt, maxTokens)
            if (res.isSuccess) {
                autoDiscoveredModel = opt.id
                return Result.success(opt.id to res.getOrThrow())
            }
            lastFailure = res.exceptionOrNull()
            if (!isModelNotFoundError(lastFailure)) {
                tryFallbackJson(sysInst, prompt, maxTokens)?.takeIf { it.isSuccess }?.let { return it }
                return Result.failure(friendlyFailure(lastFailure!!))
            }
        }
        tryFallbackJson(sysInst, prompt, maxTokens)?.takeIf { it.isSuccess }?.let { return it }
        return Result.failure(lastFailure?.let(::friendlyFailure) ?: IllegalStateException("Không tìm thấy model Gemini khả dụng cho API Key này."))
    }

    private fun isModelNotFoundError(err: Throwable?): Boolean {
        val msg = err?.message.orEmpty()
        return msg.contains("HTTP 404") || msg.contains("not found", ignoreCase = true) || msg.contains("not supported for generateContent", ignoreCase = true)
    }

    private fun isTransientModelError(err: Throwable?): Boolean {
        if (err is SocketTimeoutException) return true
        val msg = err?.message.orEmpty()
        return msg.contains("HTTP 500") || msg.contains("HTTP 502") || msg.contains("HTTP 503") || msg.contains("HTTP 504") ||
            msg.contains("timeout", ignoreCase = true)
    }

    private fun friendlyFailure(err: Throwable): Throwable =
        if (err is SocketTimeoutException || err.message?.contains("timeout", ignoreCase = true) == true) {
            SocketTimeoutException("Gemini bị timeout — kiểm tra mạng/VPN hoặc bấm Tải Models để chọn model nhẹ hơn (vd: gemini-3.5-flash-lite).")
        } else {
            err
        }

    private fun modelPriority(id: String): Int {
        val low = id.lowercase()
        return when {
            low == "gemini-3.5-flash-lite" -> 0
            low == "gemini-helium" -> 1
            low == "gemini-4-hydrogen" -> 2
            low == "gemini-3.8-flash" -> 3
            low == "gemini-3.6-flash" -> 4
            low == "gemini-flash-latest" -> 5
            low == "gemini-2.5-flash-lite" -> 6
            low.contains("flash-lite") -> 7
            low.contains("flash") -> 8
            low.contains("pro") -> 9
            else -> 10
        }
    }

    private fun callGeminiModel(
        http: OkHttpClient,
        model: String,
        apiKey: String,
        systemInst: String,
        prompt: String,
        maxTokens: Int
    ): Result<JSONObject> = runCatching {
        require(MODEL_ID_REGEX.matches(model)) { "Tên model Gemini không hợp lệ: $model" }
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        val payload = JSONObject().apply {
            if (systemInst.isNotBlank()) {
                put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInst))))
            }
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

        try {
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.code == 429) {
                    val waitMin = quota.recordHttp429() / 60_000L
                    error("Gemini Free-Tier đạt giới hạn (HTTP 429) — Circuit Breaker tạm nghỉ ${waitMin}p, bot vẫn chạy thuần.")
                }
                if (resp.code == 401 || resp.code == 403) {
                    quota.recordAuthFailure(resp.code)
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
        } catch (io: IOException) {
            client.connectionPool.evictAll()
            throw io
        }
    }.onFailure { if (it is CancellationException) throw it }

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
        private val MODEL_ID_REGEX = Regex("^[a-zA-Z0-9._-]{1,80}$")
        private val DEFAULT_FALLBACK_MODELS = listOf(
            "gemini-3.5-flash-lite",
            "gemini-helium",
            "gemini-4-hydrogen",
            "gemini-flash-latest",
            "gemini-2.5-flash-lite"
        )

        val BUILTIN_FREE_TIER_MODELS = listOf(
            GeminiModelOption("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite", "Free Tier • Siêu nhanh"),
            GeminiModelOption("gemini-helium", "Gemini Helium", "Free Tier • Nhanh & thông minh"),
            GeminiModelOption("gemini-4-hydrogen", "Gemini 4 Hydrogen", "Free Tier • Cân bằng"),
            GeminiModelOption("gemini-3.8-flash", "Gemini 3.8 Flash", "Free Tier • Flash mới"),
            GeminiModelOption("gemini-3.6-flash", "Gemini 3.6 Flash", "Free Tier • Flash"),
            GeminiModelOption("gemini-flash-latest", "Gemini Flash Latest", "Alias Flash mới nhất"),
            GeminiModelOption("gemini-2.5-flash-lite", "Gemini 2.5 Flash-Lite", "Legacy Flash-Lite")
        )

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .dns(Ipv4FirstDns)
            .retryOnConnectionFailure(true)
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }
}

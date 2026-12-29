package com.nexo.binance.core.data.network

import com.nexo.binance.core.model.AiFallbackProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * OpenAI-compatible Multi-LLM fallback client (Groq / OpenRouter / DeepSeek).
 * Keeps API keys strictly in SecureCredentialVault (never hardcoded or logged).
 */
class OpenAiCompatProvider(
    private val providerGetter: () -> AiFallbackProvider,
    private val modelGetter: () -> String,
    private val apiKeyGetter: () -> String,
    private val http: OkHttpClient = GeminiRestClient.defaultHttpClient()
) {
    fun isConfigured(): Boolean =
        providerGetter() != AiFallbackProvider.NONE && apiKeyGetter().trim().isNotBlank()

    fun activeProviderLabel(): String {
        val p = providerGetter()
        return if (p == AiFallbackProvider.NONE) "None" else p.label
    }

    suspend fun chatCompletion(
        systemPrompt: String,
        userMessage: String,
        maxTokens: Int = 520,
        jsonMode: Boolean = false
    ): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        val provider = providerGetter()
        val key = apiKeyGetter().trim()
        if (provider == AiFallbackProvider.NONE || key.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Chưa cấu hình provider dự phòng (Groq/OpenRouter/DeepSeek)."))
        }
        val model = modelGetter().trim().ifBlank { provider.defaultModel }
        runCatching {
            val payload = JSONObject().apply {
                put("model", model)
                put("temperature", 0.25)
                put("max_tokens", maxTokens)
                if (jsonMode) put("response_format", JSONObject().put("type", "json_object"))
                put("messages", JSONArray().apply {
                    if (systemPrompt.isNotBlank()) {
                        put(JSONObject().put("role", "system").put("content", systemPrompt))
                    }
                    put(JSONObject().put("role", "user").put("content", userMessage))
                })
            }
            val req = Request.Builder()
                .url(provider.defaultEndpoint)
                .header("Authorization", "Bearer $key")
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val msg = runCatching { JSONObject(raw).optJSONObject("error")?.optString("message") }.getOrNull().orEmpty()
                    error("${provider.label} HTTP ${resp.code}${if (msg.isNotBlank()) ": $msg" else ""}")
                }
                val text = JSONObject(raw)
                    .optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    .orEmpty()
                    .trim()
                if (text.isBlank()) error("${provider.label} trả về nội dung trống")
                "${provider.label}/$model" to text
            }
        }.onFailure { if (it is CancellationException) throw it }
    }
}

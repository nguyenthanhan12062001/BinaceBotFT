package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.data.network.GeminiRestClient
import com.nexo.binance.core.model.AiMarketBias
import com.nexo.binance.core.model.AiMarketBriefing
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.OrderflowSnapshot
import com.nexo.binance.core.model.SymbolMarketSnapshot
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Generates an asynchronous 15-minute Macro Briefing stored in AiContextBiasCache
 * so fast (<15m) candle entries read market regime & risk budget multiplier in 0ms.
 * Verifies prior briefings after 60m to dynamically track briefing accuracy.
 */
internal object AiBriefingHelper {
    private const val BRIEFING_INTERVAL_MS = 15 * 60_000L
    private val lastBriefingMs = AtomicLong(0L)

    fun buildPrompt(
        snapshots: List<SymbolMarketSnapshot>,
        orderflowBySymbol: Map<String, OrderflowSnapshot>,
        newsStatus: AiNewsGateStatus?,
        memoryContext: String = "",
        accuracySummary: String = ""
    ): String {
        val snapText = snapshots.take(6).joinToString("\n") { s ->
            val flow = orderflowBySymbol[s.symbol]
            val flowStr = flow?.let { f ->
                "OI=${f.oiChangePct?.let { "${fmt(it)}%" } ?: "-"}, Taker=${f.takerBuySellRatio?.let(::fmt) ?: "-"}"
            } ?: "N/A"
            "- ${s.symbol}: px=${fmt(s.price)}, ATR=${s.atrPct?.let { fmt(it * 100) } ?: "-"}%, ADX=${s.adx?.let(::fmt) ?: "-"}, $flowStr"
        }
        val newsLine = newsStatus?.let { "${it.riskLevel.name}/${it.sentiment.name}: ${it.summaryVi}" } ?: "NORMAL"
        val accBlock = if (accuracySummary.isNotBlank()) "\n$accuracySummary" else ""
        val memBlock = if (memoryContext.isNotBlank()) "\n$memoryContext\n" else ""
        return """
You are BotFT 15-minute Macro Briefing Analyst. Summarize short-term futures conditions concisely.
Be calibrated: use NEUTRAL when direction is mixed or choppy rather than forcing a directional bias.
MARKETS:
$snapText
NEWS: $newsLine$accBlock$memBlock
Return STRICT JSON only:
{
  "expectedVolatility": "LOW" | "NORMAL" | "HIGH",
  "preferredRegime": "QUIET_RANGE" | "SQUEEZE_COIL" | "CLEAN_TREND" | "CHOPPY_WHIPSAW" | "DEFENSIVE",
  "btcBias": "BULLISH" | "BEARISH" | "NEUTRAL",
  "riskBudgetMultiplier": 0.50..1.25,
  "summary_vi": "1 câu tóm tắt ngắn"
}
        """.trimIndent()
    }

    fun parseBriefing(json: JSONObject, nowMs: Long = System.currentTimeMillis()): AiMarketBriefing {
        val vol = json.optString("expectedVolatility", "NORMAL").trim().uppercase()
            .takeIf { it in setOf("LOW", "NORMAL", "HIGH") } ?: "NORMAL"
        val reg = json.optString("preferredRegime", "TREND").trim().uppercase()
        val bias = AiMarketBias.fromRaw(json.optString("btcBias", "NEUTRAL"))
        val mult = json.optDouble("riskBudgetMultiplier", 1.0).coerceIn(0.50, 1.25)
        return AiMarketBriefing(
            expectedVolatility = vol,
            preferredRegime = reg,
            btcBias = bias,
            riskBudgetMultiplier = mult,
            summaryVi = json.optString("summary_vi", ""),
            updatedAtMs = nowMs
        )
    }

    suspend fun refreshIfDue(
        gemini: GeminiRestClient,
        biasCache: AiContextBiasCache,
        snapshots: List<SymbolMarketSnapshot>,
        orderflowBySymbol: Map<String, OrderflowSnapshot>,
        newsStatus: AiNewsGateStatus?,
        onLog: (LogLevel, String, String) -> Unit,
        accuracyTracker: AiBriefingAccuracyTracker? = null,
        memoryContext: String = "",
        onStateChanged: () -> Unit = {}
    ) {
        if (snapshots.isNotEmpty() && accuracyTracker != null) {
            val btcPx = snapshots.firstOrNull { it.symbol == "BTCUSDT" }?.price ?: 0.0
            val avgAtr = snapshots.mapNotNull { it.atrPct }.takeIf { it.isNotEmpty() }?.average() ?: 0.0
            accuracyTracker.verifyDue(btcPx, avgAtr)?.let { msg ->
                onLog(LogLevel.INFO, "AI-BRIEF", "Kiểm chứng $msg (độ đúng=${accuracyTracker.accuracyPct().toInt()}%, w=${fmt(accuracyTracker.effectiveWeight())})")
                onStateChanged()
            }
        }
        if (!gemini.isConfigured() || snapshots.isEmpty() || gemini.quota.isBreakerTripped()) return
        val now = System.currentTimeMillis()
        val prev = lastBriefingMs.get()
        if (now - prev < BRIEFING_INTERVAL_MS) return
        if (!lastBriefingMs.compareAndSet(prev, now)) return

        val prompt = buildPrompt(
            snapshots = snapshots,
            orderflowBySymbol = orderflowBySymbol,
            newsStatus = newsStatus,
            memoryContext = memoryContext,
            accuracySummary = accuracyTracker?.buildPromptSummary().orEmpty()
        )
        gemini.runBriefingPrompt(prompt)
            .onSuccess { json ->
                val briefing = parseBriefing(json, now)
                biasCache.updateBriefing(briefing)
                val btcPx = snapshots.firstOrNull { it.symbol == "BTCUSDT" }?.price ?: 0.0
                val avgAtr = snapshots.mapNotNull { it.atrPct }.takeIf { it.isNotEmpty() }?.average() ?: 0.0
                if (accuracyTracker != null) {
                    accuracyTracker.record(briefing, btcPx, avgAtr, now)
                    onStateChanged()
                }
                onLog(
                    LogLevel.INFO,
                    "AI-BRIEF",
                    "Briefing 15p: vol=${briefing.expectedVolatility} | regime=${briefing.preferredRegime} | BTC=${briefing.btcBias.name} | budget=${fmt(briefing.riskBudgetMultiplier)}x — ${briefing.summaryVi}"
                )
            }
            .onFailure { err ->
                if (err is CancellationException) throw err
                onLog(LogLevel.WARN, "AI-BRIEF", "Bỏ qua briefing 15p: ${err.message}")
            }
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)
}

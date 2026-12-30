package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.model.AiMarketBias
import com.nexo.binance.core.model.AiMarketBriefing
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * Structured causal taxonomy for closed trades so AI memory stops merging
 * unrelated lessons by text prefix and learns actionable root causes.
 */
enum class TradeLessonTag(val labelVi: String, val isLossTag: Boolean) {
    FALSE_BREAKOUT("Phá vỡ giả (False Breakout)", true),
    COUNTER_BTC("Ngược xu hướng BTC", true),
    LATE_CHASE("Đuổi giá muộn (Late Chase)", true),
    SL_TOO_TIGHT_NOISE("SL quá sát nhiễu", true),
    EARLY_EXIT_LOW_TP("Chốt non so với MFE", true),
    FEE_DRAG("Bị ăn phí (Fee Drag)", true),
    FUNDING_SQUEEZE("Ép Funding/Crowded", true),
    NEWS_SHOCK("Sốc tin tức/biến động", true),
    WIN_CLEAN_MOMENTUM("Sóng xung lực sạch", false),
    WIN_RANGE_FADE("Đảo chiều biên sạch", false),
    WIN_TRAIL_RUNNER("Trailing gồng sóng dài", false),
    GENERIC_LOSS("Lỗ cấu trúc chung", true),
    GENERIC_WIN("Lãi kỷ luật chung", false);

    companion object {
        fun fromRaw(raw: String?): TradeLessonTag? {
            if (raw.isNullOrBlank()) return null
            val norm = raw.trim().uppercase(Locale.US)
            return entries.firstOrNull { it.name == norm }
        }
    }
}

/**
 * Snapshot captured at entry time to close the feedback loop on close:
 * stores which AI lessons were actually injected, confidence, regime, and metrics.
 */
data class EntryContextSnapshot(
    val symbol: String,
    val side: PositionSide,
    val strategy: StrategyId,
    val regime: String = "",
    val rsi: Double? = null,
    val adx: Double? = null,
    val atrPct: Double? = null,
    val fundingRate: Double? = null,
    val spreadPct: Double? = null,
    val btcTrendAligned: Boolean? = null,
    val aiWasEvaluated: Boolean = false,
    val aiConfidence: Int = 50,
    val aiRiskScale: Double = 1.0,
    val aiAllowed: Boolean = true,
    val appliedLessonIds: List<Long> = emptyList(),
    val briefingRiskMult: Double = 1.0,
    val briefingBias: AiMarketBias = AiMarketBias.NEUTRAL,
    val newsRiskHigh: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class ConfidenceBucketStat(
    val label: String,
    val total: Int,
    val wins: Int
) {
    val winRatePct: Double get() = if (total == 0) 0.0 else wins * 100.0 / total
}

data class AiLearningHealthSnapshot(
    val verifiedCount: Int = 0,
    val shadowCount: Int = 0,
    val candidateCount: Int = 0,
    val demotedCount: Int = 0,
    val pinnedCount: Int = 0,
    val aiEvaluatedCount: Int = 0,
    val aiTimeoutFallbackCount: Int = 0,
    val briefingSampleCount: Int = 0,
    val briefingAccuracyPct: Double = 0.0,
    val briefingWeight: Double = 1.0,
    val confidenceBuckets: List<ConfidenceBucketStat> = emptyList(),
    val isOverconfident: Boolean = false,
    val topFailureTags: List<Pair<TradeLessonTag, Int>> = emptyList(),
    val topWinTags: List<Pair<TradeLessonTag, Int>> = emptyList(),
    val activeWeightBuckets: Int = 0,
    val lastConsolidatedAtMs: Long = 0L
)

object AiLearningEngine {
    const val STATUS_CANDIDATE = "CANDIDATE"
    const val STATUS_SHADOW = "SHADOW"
    const val STATUS_VERIFIED = "VERIFIED"
    const val STATUS_DEMOTED = "DEMOTED"
    const val STATUS_PINNED = "PINNED"

    private const val HALF_LIFE_DAYS = 14.0
    private val LN2 = ln(2.0)

    /**
     * Classifies a closed trade into a causal lesson tag using execution metrics
     * plus optional entry-time telemetry snapshot.
     */
    fun classifyOutcome(closed: ClosedTradeRecord, snap: EntryContextSnapshot?): TradeLessonTag {
        val isWin = closed.netPnl > 0.0
        val grossMag = abs(closed.netPnl)
        val exitLow = closed.exitReason.lowercase(Locale.US)
        val slPctPct = closed.slPct * 100.0

        if (!isWin) {
            if (snap?.newsRiskHigh == true) return TradeLessonTag.NEWS_SHOCK
            if (closed.feeUsdt > 0.0 && (grossMag <= closed.feeUsdt * 1.35 || closed.feeUsdt >= grossMag * 0.35)) {
                return TradeLessonTag.FEE_DRAG
            }
            if (snap?.fundingRate != null) {
                val adverseCrowd = (closed.side == PositionSide.LONG && snap.fundingRate >= 0.00035) ||
                    (closed.side == PositionSide.SHORT && snap.fundingRate <= -0.00035)
                if (adverseCrowd) return TradeLessonTag.FUNDING_SQUEEZE
            }
            if (snap?.btcTrendAligned == false) return TradeLessonTag.COUNTER_BTC
            if (snap?.rsi != null) {
                val chased = (closed.side == PositionSide.LONG && snap.rsi >= 68.0) ||
                    (closed.side == PositionSide.SHORT && snap.rsi <= 32.0)
                if (chased) return TradeLessonTag.LATE_CHASE
            }
            if (slPctPct > 0.0 && closed.mfePct >= slPctPct * 0.65 && "sl" in exitLow) {
                return TradeLessonTag.SL_TOO_TIGHT_NOISE
            }
            val durationMs = (closed.closeTimeMs - closed.openTimeMs).coerceAtLeast(0L)
            if (closed.strategy in setOf(StrategyId.SQUEEZE, StrategyId.MOMENTUM, StrategyId.VOLATILITY_SPIKE, StrategyId.TREND) &&
                "sl" in exitLow && durationMs in 1..45L * 60_000L
            ) {
                return TradeLessonTag.FALSE_BREAKOUT
            }
            return TradeLessonTag.GENERIC_LOSS
        } else {
            val slPctSafe = closed.slPct * 100.0
            if (closed.mfePct > 0.0 && slPctSafe > 0.0 && closed.mfePct >= slPctSafe * 1.8 && closed.maePct <= slPctSafe * 0.5) {
                val achievedPct = if (closed.entryPrice > 0.0) {
                    val dir = if (closed.side == PositionSide.LONG) 1.0 else -1.0
                    ((closed.exitPrice - closed.entryPrice) / closed.entryPrice) * 100.0 * dir
                } else 0.0
                if (achievedPct > 0.0 && achievedPct < closed.mfePct * 0.45 && "early" in exitLow) {
                    return TradeLessonTag.EARLY_EXIT_LOW_TP
                }
            }
            if ("trail" in exitLow || "runner" in exitLow) return TradeLessonTag.WIN_TRAIL_RUNNER
            if (closed.strategy in setOf(StrategyId.MEAN_REVERSION, StrategyId.VWAP_REVERSION, StrategyId.LIQUIDITY_SWEEP)) {
                return TradeLessonTag.WIN_RANGE_FADE
            }
            if (closed.strategy in setOf(StrategyId.TREND, StrategyId.MOMENTUM, StrategyId.SQUEEZE, StrategyId.VOLATILITY_SPIKE)) {
                return TradeLessonTag.WIN_CLEAN_MOMENTUM
            }
            return TradeLessonTag.GENERIC_WIN
        }
    }

    /**
     * Exponential time decay toward neutral 50% confidence (14-day half-life).
     * Pinned rules never decay.
     */
    fun decayedConfidence(
        confidence: Int,
        updatedAtMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        isPinned: Boolean = false
    ): Int {
        if (isPinned || updatedAtMs <= 0L || nowMs <= updatedAtMs) return confidence.coerceIn(10, 98)
        val ageDays = (nowMs - updatedAtMs).toDouble() / 86_400_000.0
        val factor = exp(-LN2 * (ageDays / HALF_LIFE_DAYS)).coerceIn(0.0, 1.0)
        val decayed = 50.0 + (confidence - 50.0) * factor
        return decayed.toInt().coerceIn(10, 98)
    }

    /**
     * Builds concise quantitative diagnostics (MFE/MAE, exit-reason breakdown, worst/best regime & strategy)
     * to replace vague prose in AI Coach and Copilot prompts.
     */
    fun buildQuantitativeDiagnostics(trades: List<ClosedTradeRecord>): String {
        val recent = trades.take(60)
        if (recent.isEmpty()) return ""
        val withExc = recent.filter { it.mfePct > 0.0 || it.maePct > 0.0 }
        val avgMfe = if (withExc.isNotEmpty()) withExc.map { it.mfePct }.average() else 0.0
        val avgMae = if (withExc.isNotEmpty()) withExc.map { it.maePct }.average() else 0.0
        val winners = recent.filter { it.netPnl > 0 }
        val losers = recent.filter { it.netPnl < 0 }
        val totalFees = recent.sumOf { it.feeUsdt }
        val grossWin = winners.sumOf { it.netPnl }
        val feeDrag = if (grossWin > 0.0) (totalFees / grossWin * 100.0).coerceAtMost(999.0) else 0.0

        val tightSlHits = losers.count { t ->
            t.slPct > 0.0 && t.mfePct >= t.slPct * 100.0 * 0.6 && t.exitReason.contains("sl", true)
        }
        val earlyTrailPct = winners.count { it.exitReason.contains("trail", true) }
        val byRegime = recent.filter { it.regime.isNotBlank() }
            .groupBy { it.regime.uppercase(Locale.US) }
            .entries.sortedBy { it.value.sumOf { t -> t.netPnl } }
        val worstReg = byRegime.firstOrNull()?.let { (r, list) ->
            "$r (${list.count { it.netPnl > 0 }}/${list.size}W, ${fmt(list.sumOf { it.netPnl })}$)"
        }
        val bestReg = byRegime.lastOrNull()?.takeIf { byRegime.size > 1 && it.value.sumOf { t -> t.netPnl } > 0 }?.let { (r, list) ->
            "$r (${list.count { it.netPnl > 0 }}/${list.size}W, +${fmt(list.sumOf { it.netPnl })}$)"
        }
        val btcStratCount = recent.count { it.exitReason.contains("lead", true) }
        return buildString {
            append("QUANT_DIAG (last ${recent.size}): AvgMFE=+${fmt(avgMfe)}%, AvgMAE=-${fmt(avgMae)}%, FeeVsGrossWin=${fmt(feeDrag)}%, TightSL=${tightSlHits}/${losers.size}L, TrailWins=$earlyTrailPct")
            if (worstReg != null) append(", WorstRegime=$worstReg")
            if (bestReg != null) append(", BestRegime=$bestReg")
            if (btcStratCount > 0) append(", LeadLagExits=$btcStratCount")
        }
    }

    fun mergeMetaJson(existingJson: String, updates: Map<String, Any?>): String {
        val obj = if (existingJson.isNotBlank()) {
            runCatching { JSONObject(existingJson) }.getOrElse { JSONObject() }
        } else JSONObject()
        updates.forEach { (k, v) ->
            when (v) {
                null -> obj.remove(k)
                is String -> obj.put(k, v)
                is Int -> obj.put(k, v)
                is Long -> obj.put(k, v)
                is Double -> obj.put(k, v)
                is Boolean -> obj.put(k, v)
                else -> obj.put(k, v.toString())
            }
        }
        return obj.toString()
    }

    fun readMetaString(metaJson: String, key: String): String {
        if (metaJson.isBlank()) return ""
        return runCatching { JSONObject(metaJson).optString(key, "") }.getOrDefault("").trim()
    }

    fun structuredDedupKey(
        category: String,
        symbol: String,
        strategyTag: String,
        regime: String,
        tag: String
    ): String {
        return "${category.uppercase(Locale.US)}|${symbol.uppercase(Locale.US)}|${strategyTag.uppercase(Locale.US)}|${regime.uppercase(Locale.US)}|${tag.uppercase(Locale.US)}"
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)
}

/**
 * Tracks realized win rate across AI Pre-Entry confidence buckets.
 * When AI claims high confidence (70%+) but loses (<45% realized WR over >=6 trades),
 * it automatically caps AI riskScale boosts until recalibrated.
 */
class AiConfidenceCalibrator {
    private val buckets = linkedMapOf(
        "<55" to IntArray(2),
        "55-69" to IntArray(2),
        "70-84" to IntArray(2),
        "85+" to IntArray(2)
    )

    @Synchronized
    fun record(confidence: Int, isWin: Boolean) {
        val key = bucketKey(confidence)
        val pair = buckets.getOrPut(key) { IntArray(2) }
        pair[0] += 1
        if (isWin) pair[1] += 1
    }

    @Synchronized
    fun bucketStats(): List<ConfidenceBucketStat> =
        buckets.map { (k, v) -> ConfidenceBucketStat(k, v[0], v[1]) }

    @Synchronized
    fun isOverconfident(): Boolean {
        val high = buckets["70-84"] ?: IntArray(2)
        val veryHigh = buckets["85+"] ?: IntArray(2)
        val total = high[0] + veryHigh[0]
        val wins = high[1] + veryHigh[1]
        return total >= 6 && (wins.toDouble() / total) < 0.45
    }

    @Synchronized
    fun maxAllowedBoostScale(): Double {
        val high = buckets["70-84"] ?: IntArray(2)
        val veryHigh = buckets["85+"] ?: IntArray(2)
        val total = high[0] + veryHigh[0]
        val wins = high[1] + veryHigh[1]
        val wr = if (total > 0) wins.toDouble() / total else 0.5
        return when {
            total >= 8 && wr < 0.35 -> 0.85
            total >= 6 && wr < 0.45 -> 1.00
            total >= 6 && wr < 0.52 -> 1.12
            else -> 1.35
        }
    }

    @Synchronized
    fun buildPromptSummary(): String {
        val active = bucketStats().filter { it.total > 0 }
        if (active.isEmpty()) return ""
        val parts = active.joinToString(", ") { "${it.label}: ${it.wins}/${it.total}W (${it.winRatePct.toInt()}%)" }
        val warn = if (isOverconfident()) " [OVERCONFIDENT -> cap boost ${String.format(Locale.US, "%.2f", maxAllowedBoostScale())}x]" else ""
        return "AI_CONFIDENCE_CALIBRATION: $parts$warn"
    }

    @Synchronized
    fun exportJson(): JSONObject = JSONObject().apply {
        buckets.forEach { (k, v) ->
            put(k, JSONArray().put(v[0]).put(v[1]))
        }
    }

    @Synchronized
    fun importJson(obj: JSONObject?) {
        if (obj == null) return
        buckets.keys.toList().forEach { k ->
            val arr = obj.optJSONArray(k)
            if (arr != null && arr.length() >= 2) {
                buckets[k] = intArrayOf(arr.optInt(0, 0).coerceAtLeast(0), arr.optInt(1, 0).coerceAtLeast(0))
            }
        }
    }

    @Synchronized
    fun reset() {
        buckets.values.forEach { it[0] = 0; it[1] = 0 }
    }

    private fun bucketKey(confidence: Int): String = when {
        confidence < 55 -> "<55"
        confidence < 70 -> "55-69"
        confidence < 85 -> "70-84"
        else -> "85+"
    }
}

private data class PendingBriefingRecord(
    val btcBias: AiMarketBias,
    val expectedVolatility: String,
    val refBtcPx: Double,
    val refAvgAtrPct: Double,
    val createdAtMs: Long,
    val verifyAtMs: Long,
    val outcome: String = "PENDING",
    val actualMovePct: Double = 0.0
)

/**
 * Tracks 15-minute macro briefing predictions and verifies them after 60 minutes.
 * Automatically shrinks briefing influence toward neutral (0..1 weight) when accuracy drops.
 */
class AiBriefingAccuracyTracker {
    private val records = CopyOnWriteArrayList<PendingBriefingRecord>()

    fun record(
        briefing: AiMarketBriefing,
        btcPx: Double,
        avgAtrPct: Double,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (btcPx <= 0.0) return
        records.add(
            PendingBriefingRecord(
                btcBias = briefing.btcBias,
                expectedVolatility = briefing.expectedVolatility.uppercase(Locale.US),
                refBtcPx = btcPx,
                refAvgAtrPct = avgAtrPct.coerceAtLeast(0.0),
                createdAtMs = nowMs,
                verifyAtMs = nowMs + VERIFY_HORIZON_MS
            )
        )
        while (records.size > 40) records.removeAt(0)
    }

    fun verifyDue(
        currentBtcPx: Double,
        currentAvgAtrPct: Double,
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        if (currentBtcPx <= 0.0) return null
        var lastMsg: String? = null
        for (i in records.indices) {
            val r = records[i]
            if (r.outcome != "PENDING" || nowMs < r.verifyAtMs || r.refBtcPx <= 0.0) continue
            val pctMove = (currentBtcPx - r.refBtcPx) / r.refBtcPx * 100.0
            val biasHit = when (r.btcBias) {
                AiMarketBias.BULLISH -> pctMove >= 0.15
                AiMarketBias.BEARISH -> pctMove <= -0.15
                AiMarketBias.NEUTRAL -> abs(pctMove) < 0.75
            }
            val volHit = if (r.refAvgAtrPct > 0.0 && currentAvgAtrPct > 0.0) {
                val ratio = currentAvgAtrPct / r.refAvgAtrPct
                when (r.expectedVolatility) {
                    "HIGH" -> ratio >= 1.05 || currentAvgAtrPct >= 0.008
                    "LOW" -> ratio <= 1.05 || currentAvgAtrPct <= 0.0035
                    else -> ratio in 0.65..1.50
                }
            } else true
            val hit = biasHit && volHit
            val outcome = if (hit) "HIT" else "MISS"
            records[i] = r.copy(outcome = outcome, actualMovePct = pctMove)
            lastMsg = "Briefing ${r.btcBias.name}/${r.expectedVolatility}: $outcome (BTC ${String.format(Locale.US, "%+.2f%%", pctMove)})"
        }
        return lastMsg
    }

    fun sampleCount(): Int = records.count { it.outcome == "HIT" || it.outcome == "MISS" }

    fun accuracyPct(): Double {
        val done = records.filter { it.outcome == "HIT" || it.outcome == "MISS" }
        if (done.isEmpty()) return 0.0
        return done.count { it.outcome == "HIT" } * 100.0 / done.size
    }

    /**
     * Scales briefing multiplier impact (0.0 = ignore briefing, 1.0 = full weight).
     * Requires >= 6 verified briefings before penalizing poor accuracy.
     */
    fun effectiveWeight(): Double {
        val n = sampleCount()
        if (n < 6) return 1.0
        val acc = accuracyPct()
        return when {
            acc < 35.0 -> 0.20
            acc < 45.0 -> 0.45
            acc < 55.0 -> 0.75
            else -> 1.0
        }
    }

    fun buildPromptSummary(): String {
        val n = sampleCount()
        if (n == 0) return ""
        val w = effectiveWeight()
        return "BRIEFING_ACCURACY: ${accuracyPct().toInt()}% ($n verified, weight=${String.format(Locale.US, "%.2f", w)})"
    }

    fun exportJson(): JSONArray = JSONArray().apply {
        for (r in records) {
            put(JSONObject().apply {
                put("btcBias", r.btcBias.name)
                put("expectedVolatility", r.expectedVolatility)
                put("refBtcPx", r.refBtcPx)
                put("refAvgAtrPct", r.refAvgAtrPct)
                put("createdAtMs", r.createdAtMs)
                put("verifyAtMs", r.verifyAtMs)
                put("outcome", r.outcome)
                put("actualMovePct", r.actualMovePct)
            })
        }
    }

    fun importJson(arr: JSONArray?) {
        if (arr == null) return
        records.clear()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            records.add(
                PendingBriefingRecord(
                    btcBias = AiMarketBias.fromRaw(o.optString("btcBias", "NEUTRAL")),
                    expectedVolatility = o.optString("expectedVolatility", "NORMAL"),
                    refBtcPx = o.optDouble("refBtcPx", 0.0),
                    refAvgAtrPct = o.optDouble("refAvgAtrPct", 0.0),
                    createdAtMs = o.optLong("createdAtMs", 0L),
                    verifyAtMs = o.optLong("verifyAtMs", 0L),
                    outcome = o.optString("outcome", "PENDING"),
                    actualMovePct = o.optDouble("actualMovePct", 0.0)
                )
            )
        }
    }

    fun reset() {
        records.clear()
    }

    companion object {
        const val VERIFY_HORIZON_MS = 60L * 60_000L
    }
}

package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.data.local.LocalBotStore
import com.nexo.binance.core.model.AiMarketBias
import com.nexo.binance.core.model.AiMemoryLesson
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AiPostTradeAudit
import com.nexo.binance.core.model.AiRegimeProposal
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.StrategyId
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

/**
 * Provides AI Long-Term Memory with DUAL LEARNING (Mistakes AND Winning Edge Patterns),
 * lesson outcome verification (demotes ineffective lessons), and verifiable macro theses.
 */
class AiMemoryManager(
    private val localStore: LocalBotStore
) {
    @Volatile private var cachedWeights: Map<Pair<String, StrategyId>, Double> = emptyMap()
    @Volatile private var cached3dWeights: Map<Triple<String, StrategyId, String>, Double> = emptyMap()

    fun weightFor(symbol: String, strategy: StrategyId, regime: String = ""): Double {
        val sym = symbol.uppercase()
        val reg = regime.trim().uppercase()
        if (reg.isNotBlank()) {
            cached3dWeights[Triple(sym, strategy, reg)]?.let { return it }
        }
        return cachedWeights[sym to strategy] ?: 1.0
    }

    fun refreshWeightsCache(trades: List<ClosedTradeRecord>) {
        val cutoff = System.currentTimeMillis() - 30L * 86_400_000L
        val recent = trades.filter { it.closeTimeMs >= cutoff }
        val next2d = mutableMapOf<Pair<String, StrategyId>, Double>()
        recent.groupBy { it.symbol.uppercase() to it.strategy }.forEach { (key, list) ->
            if (list.size >= 20) next2d[key] = computeStatWeight(list, fullShrinkN = 60.0)
        }
        val next3d = mutableMapOf<Triple<String, StrategyId, String>, Double>()
        recent.filter { it.regime.isNotBlank() }
            .groupBy { Triple(it.symbol.uppercase(), it.strategy, it.regime.trim().uppercase()) }
            .forEach { (key, list) ->
                if (list.size >= 12) next3d[key] = computeStatWeight(list, fullShrinkN = 30.0)
            }
        cachedWeights = next2d
        cached3dWeights = next3d
    }

    fun clearCache() {
        cachedWeights = emptyMap()
        cached3dWeights = emptyMap()
    }

    private fun computeStatWeight(list: List<ClosedTradeRecord>, fullShrinkN: Double): Double {
        val wins = list.count { it.netPnl > 0 }
        val wr = wins.toDouble() / list.size
        val gp = list.filter { it.netPnl > 0 }.sumOf { it.netPnl }
        val gl = list.filter { it.netPnl < 0 }.sumOf { abs(it.netPnl) }
        val pf = if (gl > 0) gp / gl else if (gp > 0) 2.5 else 0.0
        val rawMult = when {
            pf >= 1.5 && wr >= 0.50 -> 1.25
            pf >= 1.15 -> 1.10
            pf < 0.70 || wr < 0.30 -> 0.70
            pf < 0.90 -> 0.85
            else -> 1.0
        }
        val shrink = (list.size / fullShrinkN).coerceIn(0.0, 1.0)
        return 1.0 + (rawMult - 1.0) * shrink
    }

    suspend fun buildMemoryContext(
        symbol: String? = null,
        strategy: StrategyId? = null,
        recentTrades: List<ClosedTradeRecord>? = null,
        regime: String? = null
    ): String {
        val normReg = regime?.trim()?.uppercase().orEmpty()
        val memories = runCatching { localStore.loadTopAiMemories(40) }.getOrDefault(emptyList())
        val active = memories.filter { m ->
            val memReg = extractLessonRegime(m)
            val regimeOk = normReg.isBlank() || memReg.isBlank() || memReg == "ALL" || memReg.equals(normReg, true)
            m.status != "DEMOTED" &&
                (symbol == null || m.symbol == "ALL" || m.symbol.equals(symbol, true)) &&
                (strategy == null || m.strategyTag == "ALL" || m.strategyTag.equals(strategy.name, true)) &&
                regimeOk
        }.sortedByDescending { m ->
            val memReg = extractLessonRegime(m)
            val exactRegBonus = if (normReg.isNotBlank() && memReg.equals(normReg, true)) 100 else 0
            exactRegBonus + m.confidence
        }
        val relevant = (active.filter { it.category == "WIN_PATTERN" }.take(2) +
            active.filter { it.category == "MISTAKE" }.take(2) +
            active.filter { it.category != "WIN_PATTERN" && it.category != "MISTAKE" }.take(2))
            .distinctBy { it.id }
            .take(6)

        val trades = recentTrades.orEmpty()
        val scorecard = if (trades.isNotEmpty()) buildPerformanceScorecard(trades, symbol, strategy) else ""
        val macroAcc = computeMacroAccuracy(memories)
        if (relevant.isEmpty() && scorecard.isBlank() && macroAcc.isBlank()) return ""

        return buildString {
            if (scorecard.isNotBlank()) {
                appendLine("30D PERFORMANCE SCORECARD:")
                appendLine(scorecard)
            }
            if (macroAcc.isNotBlank()) {
                appendLine("MACRO VERIFICATION: $macroAcc")
            }
            if (relevant.isNotEmpty()) {
                appendLine("LONG-TERM MEMORY (3D: SYMBOL/STRATEGY/REGIME):")
                relevant.forEach { m ->
                    val regLabel = extractLessonRegime(m).takeIf { it.isNotBlank() && it != "ALL" }?.let { "/$it" } ?: ""
                    val stats = if (m.usedCount > 0) " wr=${m.winAfterApplied}/${m.usedCount}" else ""
                    appendLine("- [${m.category} ${m.symbol}/${m.strategyTag}$regLabel conf=${m.confidence}%$stats] ${m.lessonVi}")
                }
            }
        }.trim()
    }

    suspend fun learnFromClosedTrade(
        closed: ClosedTradeRecord,
        recentTrades: List<ClosedTradeRecord>,
        entryWasAiScaled: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        val cutoff30d = now - 30L * 86_400_000L
        val sameBucket = recentTrades.filter {
            it.closeTimeMs >= cutoff30d && it.symbol == closed.symbol && it.strategy == closed.strategy
        }
        refreshWeightsCache(listOf(closed) + recentTrades)
        val bucketPlus = (listOf(closed) + sameBucket).distinctBy { it.id }
        val isWin = closed.netPnl > 0

        // 1) Verify & reinforce/demote existing memories matching this trade's 3D scope
        val closedReg = closed.regime.trim().uppercase()
        val existing = runCatching { localStore.loadTopAiMemories(40) }.getOrDefault(emptyList())
        for (m in existing) {
            val memReg = extractLessonRegime(m)
            val matchesScope = (m.symbol == "ALL" || m.symbol == closed.symbol) &&
                (m.strategyTag == "ALL" || m.strategyTag == closed.strategy.name) &&
                (memReg.isBlank() || memReg == "ALL" || closedReg.isBlank() || memReg.equals(closedReg, true))
            if (!matchesScope || m.category == "MACRO_THESIS") continue
            val nextUsed = m.usedCount + 1
            val nextWins = if (isWin) m.winAfterApplied + 1 else m.winAfterApplied
            val delta = when {
                m.category == "MISTAKE" && !isWin -> +6
                m.category == "MISTAKE" && isWin -> -5
                m.category == "WIN_PATTERN" && isWin -> +6
                m.category == "WIN_PATTERN" && !isWin -> -6
                isWin -> +4
                else -> -4
            }
            val nextConf = (m.confidence + delta).coerceIn(15, 98)
            val wrAfter = if (nextUsed > 0) nextWins.toDouble() / nextUsed else 1.0
            val nextStatus = when {
                m.status == "PINNED" -> "PINNED"
                m.category != "MISTAKE" && nextUsed >= 5 && wrAfter < 0.35 -> "DEMOTED"
                m.category == "MISTAKE" && nextUsed >= 6 && wrAfter >= 0.65 -> "DEMOTED"
                nextUsed >= 4 && wrAfter >= 0.55 -> "VERIFIED"
                else -> m.status.ifBlank { "ACTIVE" }
            }
            runCatching {
                localStore.upsertAiMemory(
                    m.copy(
                        confidence = nextConf,
                        hitCount = if (delta > 0) m.hitCount + 1 else m.hitCount,
                        usedCount = nextUsed,
                        winAfterApplied = nextWins,
                        status = nextStatus,
                        updatedAtMs = now
                    )
                )
            }
        }

        val total = bucketPlus.size
        val wins = bucketPlus.count { it.netPnl > 0 }
        val wrPct = if (total > 0) wins * 100.0 / total else 0.0
        val gp = bucketPlus.filter { it.netPnl > 0 }.sumOf { it.netPnl }
        val gl = bucketPlus.filter { it.netPnl < 0 }.sumOf { abs(it.netPnl) }
        val pf = if (gl > 0) gp / gl else if (gp > 0) 2.5 else 0.0

        val regTag = closed.regime.takeIf { it.isNotBlank() }?.let { " @$it" } ?: ""
        // 2A) Learn from LOSS clusters & fee drag
        if (!isWin) {
            val consecutiveLossInBucket = bucketPlus.takeWhile { it.netPnl < 0 }.size
            val grossLoss = abs(closed.netPnl)
            val highFeeDrag = closed.feeUsdt > 0 && closed.feeUsdt >= grossLoss * 0.35
            if (consecutiveLossInBucket >= 2 || (total >= 4 && wrPct < 35.0)) {
                val lesson = "Tránh ${closed.symbol} ${closed.strategy.shortCode} (${closed.signalInterval.ifBlank { "cur" }}$regTag): thua $consecutiveLossInBucket lệnh liên tiếp (WR ${wrPct.toInt()}%/$total) — hạ riskScale 0.5x."
                upsertMergedLesson("MISTAKE", closed.symbol, closed.strategy.name, lesson, confidence = 78, now = now, regime = closedReg)
            } else if (highFeeDrag) {
                val lesson = "${closed.symbol} ${closed.strategy.shortCode}$regTag fee drag cao (${fmt(closed.feeUsdt)} USDT phí vs lỗ ${fmt(grossLoss)}) — ưu tiên LIMIT_MAKER."
                upsertMergedLesson("MISTAKE", closed.symbol, closed.strategy.name, lesson, confidence = 72, now = now, regime = closedReg)
            } else if (entryWasAiScaled && closed.exitReason.contains("sl", ignoreCase = true)) {
                val lesson = "${closed.symbol} ${closed.side.id} (${closed.strategy.shortCode}$regTag) dính SL dù đã tăng risk — thận trọng trước cản gần."
                upsertMergedLesson("MISTAKE", closed.symbol, closed.strategy.name, lesson, confidence = 66, now = now, regime = closedReg)
            }
        } else {
            // 2B) Learn from WINNING trades & strong repeatable edge patterns
            val consecutiveWins = bucketPlus.takeWhile { it.netPnl > 0 }.size
            val riskUsd = if (closed.entryPrice > 0 && closed.slPct > 0) {
                closed.entryPrice * closed.qty * closed.slPct
            } else 0.0
            val rMult = if (riskUsd > 0) closed.netPnl / riskUsd else 0.0
            val lowFeeShare = closed.feeUsdt <= closed.netPnl * 0.20

            if (rMult >= 1.2 || consecutiveWins >= 2 || (total >= 3 && pf >= 1.45 && wrPct >= 55.0)) {
                val edgeNote = when {
                    closed.exitReason.contains("trail", true) -> "trailing chốt sóng dài"
                    closed.exitReason.contains("tp", true) -> "chạm đúng TP"
                    else -> "giữ kỷ luật thoát lệnh"
                }
                val feeNote = if (closed.feeTier.equals("MAKER", true) && lowFeeShare) "Maker phí thấp" else closed.feeTier
                val lesson = "Ưu tiên ${closed.symbol} ${closed.strategy.shortCode} (${closed.signalInterval.ifBlank { "cur" }}$regTag, $feeNote): lãi tốt ${if (rMult > 0) "+${fmt(rMult)}R" else "+${fmt(closed.netPnl)}$"} nhờ $edgeNote (WR ${wrPct.toInt()}%, PF ${fmt(pf)})."
                upsertMergedLesson("WIN_PATTERN", closed.symbol, closed.strategy.name, lesson, confidence = 76, now = now, regime = closedReg)
            }
        }
    }

    suspend fun recordCoachAuditLesson(audit: AiPostTradeAudit, trades: List<ClosedTradeRecord>) {
        val rawRule = audit.learnedRuleVi?.trim().orEmpty()
        if (rawRule.isBlank()) return
        val scopeParts = audit.learnedRuleScope?.split(":", "/")?.map { it.trim().uppercase() }.orEmpty()
        val sym = scopeParts.getOrNull(0)?.takeIf { it.isNotBlank() && (it == "ALL" || it.endsWith("USDT") || it.endsWith("USDC")) } ?: "ALL"
        val strat = scopeParts.getOrNull(1)?.let { raw ->
            StrategyId.entries.firstOrNull { it.name.equals(raw, true) || it.shortCode.equals(raw, true) }?.name
        } ?: "ALL"
        val cat = when (audit.learnedCategory?.uppercase()) {
            "WIN_PATTERN" -> "WIN_PATTERN"
            "MISTAKE" -> "MISTAKE"
            else -> if (trades.take(3).count { it.netPnl < 0 } >= 2 || rawRule.contains("tránh", true)) "MISTAKE"
            else if (trades.take(3).count { it.netPnl > 0 } >= 2 || rawRule.contains("ưu tiên", true)) "WIN_PATTERN"
            else "LESSON"
        }
        upsertMergedLesson(cat, sym, strat, rawRule.take(180), confidence = 75)
    }

    suspend fun recordRegimeOutcome(proposal: AiRegimeProposal) {
        val pfStr = proposal.verifiedPf?.let { fmt(it) } ?: "-"
        val strats = proposal.targetStrategies.joinToString("+") { it.shortCode }
        val lesson = if (proposal.applied) {
            "Chế độ ${proposal.regimeLabel}: $strats (${proposal.targetInterval}, ${if (proposal.useMakerFee) "MAKER" else "TAKER"}) đạt OOS PF=$pfStr (${proposal.verifiedTrades} lệnh)."
        } else {
            "Đề xuất ${proposal.regimeLabel} ($strats ${proposal.targetInterval}) thất bại OOS PF=$pfStr — tránh lặp lại."
        }
        upsertMergedLesson(
            category = if (proposal.applied) "REGIME_RULE" else "MISTAKE",
            symbol = "ALL",
            strategyTag = proposal.targetStrategies.firstOrNull()?.name ?: "ALL",
            lessonVi = lesson.take(180),
            confidence = if (proposal.applied) 76 else 70
        )
    }

    suspend fun recordMacroThesis(status: AiNewsGateStatus, btcPrice: Double = 0.0) {
        if (status.summaryVi.isBlank()) return
        val now = System.currentTimeMillis()
        val meta = JSONObject().apply {
            put("refPrice", btcPrice)
            put("horizonMs", now + 24L * 3_600_000L)
            put("expectedBias", status.sentiment.name)
            put("verifiedOutcome", "PENDING")
        }.toString()
        val lesson = "Vĩ mô (${status.sentiment.name}, ${status.macroCount} tin 3-30d): ${status.summaryVi}".take(180)
        upsertMergedLesson("MACRO_THESIS", "ALL", "ALL", lesson, confidence = 70, now = now, metaJson = meta)
    }

    suspend fun verifyMacroIfDue(currentBtcPrice: Double): String? {
        if (currentBtcPrice <= 0.0) return null
        val now = System.currentTimeMillis()
        val all = runCatching { localStore.loadTopAiMemories(30) }.getOrDefault(emptyList())
        val thesis = all.firstOrNull { it.category == "MACRO_THESIS" && it.metaJson.isNotBlank() } ?: return null
        val meta = runCatching { JSONObject(thesis.metaJson) }.getOrNull() ?: return null
        if (meta.optString("verifiedOutcome") != "PENDING") return null
        val horizonMs = meta.optLong("horizonMs", 0L)
        val refPx = meta.optDouble("refPrice", 0.0)
        if (horizonMs <= 0L || now < horizonMs || refPx <= 0.0) return null

        val bias = AiMarketBias.fromRaw(meta.optString("expectedBias", "NEUTRAL"))
        val pctMove = (currentBtcPrice - refPx) / refPx * 100.0
        val hit = when (bias) {
            AiMarketBias.BULLISH -> pctMove >= 0.3
            AiMarketBias.BEARISH -> pctMove <= -0.3
            AiMarketBias.NEUTRAL -> abs(pctMove) < 1.8
        }
        val outcome = if (hit) "HIT" else "MISS"
        meta.put("verifiedOutcome", outcome)
        meta.put("actualMovePct", pctMove)
        val nextConf = (thesis.confidence + if (hit) 6 else -8).coerceIn(20, 95)
        runCatching {
            localStore.upsertAiMemory(thesis.copy(confidence = nextConf, status = if (hit) "VERIFIED" else "ACTIVE", metaJson = meta.toString(), updatedAtMs = now))
        }
        return "Dự báo vĩ mô ${bias.name} 24h: $outcome (BTC ${if (pctMove >= 0) "+" else ""}${fmt(pctMove)}%)"
    }

    private fun computeMacroAccuracy(memories: List<AiMemoryLesson>): String {
        val verified = memories.filter { it.category == "MACRO_THESIS" && it.metaJson.isNotBlank() }.mapNotNull {
            runCatching { JSONObject(it.metaJson).optString("verifiedOutcome") }.getOrNull()
        }.filter { it == "HIT" || it == "MISS" }
        if (verified.isEmpty()) return ""
        val hits = verified.count { it == "HIT" }
        return "$hits/${verified.size} thesis đúng (${hits * 100 / verified.size}%)"
    }

    private suspend fun upsertMergedLesson(
        category: String,
        symbol: String,
        strategyTag: String,
        lessonVi: String,
        confidence: Int,
        now: Long = System.currentTimeMillis(),
        metaJson: String = "",
        regime: String = ""
    ) {
        val normReg = regime.trim().uppercase()
        val effectiveMeta = if (normReg.isNotBlank()) {
            runCatching {
                val obj = if (metaJson.isNotBlank()) JSONObject(metaJson) else JSONObject()
                obj.put("regime", normReg)
                obj.toString()
            }.getOrDefault(metaJson)
        } else metaJson

        val all = runCatching { localStore.loadTopAiMemories(40) }.getOrDefault(emptyList())
        val match = all.firstOrNull {
            val existingReg = extractLessonRegime(it)
            it.category == category && it.symbol == symbol && it.strategyTag == strategyTag &&
                existingReg.equals(normReg, true) &&
                (it.lessonVi.take(28).equals(lessonVi.take(28), true) || (category == "MACRO_THESIS" && it.metaJson.contains("PENDING")))
        }
        val merged = if (match != null) {
            match.copy(
                lessonVi = lessonVi,
                confidence = (match.confidence + 5).coerceAtMost(96),
                hitCount = match.hitCount + 1,
                status = if (match.status == "PINNED") "PINNED" else "ACTIVE",
                metaJson = effectiveMeta.ifBlank { match.metaJson },
                updatedAtMs = now
            )
        } else {
            AiMemoryLesson(
                category = category,
                symbol = symbol,
                strategyTag = strategyTag,
                lessonVi = lessonVi,
                confidence = confidence,
                hitCount = 1,
                updatedAtMs = now,
                metaJson = effectiveMeta
            )
        }
        runCatching { localStore.upsertAiMemory(merged) }
    }

    private fun extractLessonRegime(lesson: AiMemoryLesson): String {
        if (lesson.metaJson.isNotBlank()) {
            val parsed = runCatching { JSONObject(lesson.metaJson).optString("regime", "") }.getOrDefault("").trim().uppercase()
            if (parsed.isNotBlank()) return parsed
        }
        val match = REGIME_TAG_REGEX.find(lesson.lessonVi)
        return match?.groupValues?.getOrNull(1)?.trim()?.uppercase().orEmpty()
    }

    companion object {
        private val REGIME_TAG_REGEX = Regex("@([A-Z_]{3,24})")
    }

    private fun buildPerformanceScorecard(
        trades: List<ClosedTradeRecord>,
        focusSym: String?,
        focusStrat: StrategyId?
    ): String {
        val cutoff = System.currentTimeMillis() - 30L * 86_400_000L
        val recent = trades.filter { it.closeTimeMs >= cutoff }.take(200)
        if (recent.isEmpty()) return ""
        val grouped = recent.groupBy { it.symbol to it.strategy }
            .entries
            .sortedByDescending { (k, v) -> (if (k.first == focusSym || k.second == focusStrat) 1000 else 0) + v.size }
            .take(5)
        return grouped.joinToString("\n") { (pair, list) ->
            val wins = list.count { it.netPnl > 0 }
            val net = list.sumOf { it.netPnl }
            val gp = list.filter { it.netPnl > 0 }.sumOf { it.netPnl }
            val gl = list.filter { it.netPnl < 0 }.sumOf { abs(it.netPnl) }
            val pf = if (gl > 0) gp / gl else if (gp > 0) 9.9 else 0.0
            "- ${pair.first}/${pair.second.shortCode}: ${list.size} trades, WR=${(wins * 100 / list.size)}%, PF=${fmt(pf)}, Net=${fmt(net)}"
        }
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)
}

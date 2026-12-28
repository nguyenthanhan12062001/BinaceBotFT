package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.data.local.LocalBotStore
import com.nexo.binance.core.model.AiMemoryLesson
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AiPostTradeAudit
import com.nexo.binance.core.model.AiRegimeProposal
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.StrategyId
import java.util.Locale
import kotlin.math.abs

/**
 * Provides AI Long-Term Memory and Self-Learning from Mistakes:
 * - Aggregates 30-day closed trade outcomes by (Symbol x Strategy)
 * - Persists distilled MISTAKE / LESSON / REGIME_RULE / MACRO_THESIS rules in Room
 * - Reinforces rules confirmed by future outcomes and decays/removes stale ones
 * - Injects relevant memory + mistake warnings into Pre-Entry, Watcher, Tuner, Chart & Coach prompts.
 */
class AiMemoryManager(
    private val localStore: LocalBotStore
) {
    /**
     * Builds a compact, grounded memory block combining:
     * 1) Real 30d performance scorecard across (Symbol x Strategy)
     * 2) Top matching distilled lessons & past mistake alerts
     */
    suspend fun buildMemoryContext(
        symbol: String? = null,
        strategy: StrategyId? = null,
        recentTrades: List<ClosedTradeRecord>? = null
    ): String {
        val memories = runCatching { localStore.loadTopAiMemories(24) }.getOrDefault(emptyList())
        val relevant = memories.filter { m ->
            val symMatch = symbol == null || m.symbol == "ALL" || m.symbol.equals(symbol, true)
            val stratMatch = strategy == null || m.strategyTag == "ALL" || m.strategyTag.equals(strategy.name, true)
            symMatch && stratMatch
        }.take(6)

        val trades = recentTrades.orEmpty()
        val scorecard = if (trades.isNotEmpty()) buildPerformanceScorecard(trades, symbol, strategy) else ""
        if (relevant.isEmpty() && scorecard.isBlank()) return ""

        return buildString {
            if (scorecard.isNotBlank()) {
                appendLine("30D PERFORMANCE SCORECARD:")
                appendLine(scorecard)
            }
            if (relevant.isNotEmpty()) {
                appendLine("LONG-TERM AI MEMORY & PAST MISTAKES:")
                relevant.forEach { m ->
                    appendLine("- [${m.category} ${m.symbol}/${m.strategyTag} conf=${m.confidence}% x${m.hitCount}] ${m.lessonVi}")
                }
            }
        }.trim()
    }

    /**
     * Deterministic feedback hook invoked every time a real/paper position closes.
     * Learns immediately from repeated mistakes, fee drag, and validates/decays existing rules.
     */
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
        val bucketPlus = (listOf(closed) + sameBucket).distinctBy { it.id }

        // 1) Reinforce or decay existing memories matching this trade's scope
        val existing = runCatching { localStore.loadTopAiMemories(30) }.getOrDefault(emptyList())
        for (m in existing) {
            val matchesScope = (m.symbol == "ALL" || m.symbol == closed.symbol) &&
                (m.strategyTag == "ALL" || m.strategyTag == closed.strategy.name)
            if (!matchesScope || m.category == "MACRO_THESIS") continue
            val delta = when {
                m.category == "MISTAKE" && closed.netPnl < 0 -> +6
                m.category == "MISTAKE" && closed.netPnl > 0 -> -5
                m.category != "MISTAKE" && closed.netPnl > 0 -> +4
                else -> -4
            }
            val nextConf = (m.confidence + delta).coerceIn(15, 98)
            val nextHits = if (delta > 0) m.hitCount + 1 else m.hitCount
            runCatching {
                localStore.upsertAiMemory(m.copy(confidence = nextConf, hitCount = nextHits, updatedAtMs = now))
            }
        }

        // 2) Record mistake automatically on loss clusters or severe fee drag
        if (closed.netPnl < 0) {
            val consecutiveLossInBucket = bucketPlus.takeWhile { it.netPnl < 0 }.size
            val total = bucketPlus.size
            val wins = bucketPlus.count { it.netPnl > 0 }
            val wrPct = if (total > 0) wins * 100.0 / total else 0.0
            val grossLoss = abs(closed.netPnl)
            val highFeeDrag = closed.feeUsdt > 0 && closed.feeUsdt >= grossLoss * 0.35

            if (consecutiveLossInBucket >= 2 || (total >= 4 && wrPct < 35.0)) {
                val lesson = "Tránh ${closed.symbol} ${closed.strategy.shortCode} (${closed.signalInterval.ifBlank { "cur" }}): thua $consecutiveLossInBucket lệnh liên tiếp (WR ${wrPct.toInt()}%/$total lệnh) — hạ riskScale 0.5x hoặc SKIP nếu cấu trúc yếu."
                upsertMergedLesson("MISTAKE", closed.symbol, closed.strategy.name, lesson, confidence = 78, now = now)
            } else if (highFeeDrag) {
                val lesson = "${closed.symbol} ${closed.strategy.shortCode} bị fee drag cao (${fmt(closed.feeUsdt)} USDT phí vs lỗ ${fmt(grossLoss)}) — ưu tiên LIMIT_MAKER hoặc khung lớn hơn."
                upsertMergedLesson("MISTAKE", closed.symbol, closed.strategy.name, lesson, confidence = 72, now = now)
            } else if (entryWasAiScaled && closed.exitReason.contains("sl", ignoreCase = true)) {
                val lesson = "${closed.symbol} ${closed.side.id} (${closed.strategy.shortCode}) từng bị SL dù đã tăng risk — thận trọng trước kháng cự/hỗ trợ gần."
                upsertMergedLesson("MISTAKE", closed.symbol, closed.strategy.name, lesson, confidence = 66, now = now)
            }
        }
    }

    suspend fun recordCoachAuditLesson(audit: AiPostTradeAudit, trades: List<ClosedTradeRecord>) {
        val rawRule = audit.learnedRuleVi?.trim().orEmpty()
        if (rawRule.isBlank()) return
        val scopeParts = audit.learnedRuleScope?.split(":", "/")?.map { it.trim().uppercase() }.orEmpty()
        val sym = scopeParts.getOrNull(0)?.takeIf { it.isNotBlank() && (it == "ALL" || it.endsWith("USDT")) } ?: "ALL"
        val strat = scopeParts.getOrNull(1)?.let { raw ->
            StrategyId.entries.firstOrNull { it.name.equals(raw, true) || it.shortCode.equals(raw, true) }?.name
        } ?: "ALL"
        val isMistake = trades.take(3).count { it.netPnl < 0 } >= 2 || rawRule.contains("tránh", true) || rawRule.contains("lỗ", true)
        upsertMergedLesson(
            category = if (isMistake) "MISTAKE" else "LESSON",
            symbol = sym,
            strategyTag = strat,
            lessonVi = rawRule.take(180),
            confidence = 75
        )
    }

    suspend fun recordRegimeOutcome(proposal: AiRegimeProposal) {
        val pfStr = proposal.verifiedPf?.let { fmt(it) } ?: "-"
        val strats = proposal.targetStrategies.joinToString("+") { it.shortCode }
        val lesson = if (proposal.applied) {
            "Chế độ ${proposal.regimeLabel}: $strats (${proposal.targetInterval}, ${if (proposal.useMakerFee) "MAKER" else "TAKER"}) đạt OOS PF=$pfStr (${proposal.verifiedTrades} lệnh)."
        } else {
            "Đề xuất ${proposal.regimeLabel} ($strats ${proposal.targetInterval}) thất bại OOS PF=$pfStr — không lặp lại trong regime tương tự."
        }
        upsertMergedLesson(
            category = if (proposal.applied) "REGIME_RULE" else "MISTAKE",
            symbol = "ALL",
            strategyTag = proposal.targetStrategies.firstOrNull()?.name ?: "ALL",
            lessonVi = lesson.take(180),
            confidence = if (proposal.applied) 76 else 70
        )
    }

    suspend fun recordMacroThesis(status: AiNewsGateStatus) {
        if (status.summaryVi.isBlank()) return
        val lesson = "Vĩ mô (${status.sentiment.name}, ${status.macroCount} tin 3-30d): ${status.summaryVi}".take(180)
        upsertMergedLesson("MACRO_THESIS", "ALL", "ALL", lesson, confidence = 70)
    }

    private suspend fun upsertMergedLesson(
        category: String,
        symbol: String,
        strategyTag: String,
        lessonVi: String,
        confidence: Int,
        now: Long = System.currentTimeMillis()
    ) {
        val all = runCatching { localStore.loadTopAiMemories(30) }.getOrDefault(emptyList())
        val match = all.firstOrNull {
            it.category == category && it.symbol == symbol && it.strategyTag == strategyTag &&
                (it.lessonVi.take(28).equals(lessonVi.take(28), true) || category == "MACRO_THESIS")
        }
        val merged = if (match != null) {
            match.copy(
                lessonVi = lessonVi,
                confidence = (match.confidence + 5).coerceAtMost(96),
                hitCount = match.hitCount + 1,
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
                updatedAtMs = now
            )
        }
        runCatching { localStore.upsertAiMemory(merged) }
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
            .sortedByDescending { (k, v) ->
                val boost = if (k.first == focusSym || k.second == focusStrat) 1000 else 0
                boost + v.size
            }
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

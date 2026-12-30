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
 * Provides AI Long-Term Memory with:
 * - Dual Learning (Mistakes AND Winning Edge Patterns) + structured causal taxonomy tags,
 * - Causal credit assignment (only updates lessons actually injected into the trade),
 * - Lifecycle promotion/demotion (CANDIDATE -> SHADOW -> VERIFIED / DEMOTED / PINNED),
 * - 14-day exponential time decay toward 50% confidence,
 * - Structured dedupKey in metaJson (no brittle text-prefix merging),
 * - Verification of ALL pending macro theses + automatic consolidation/cleanup.
 */
class AiMemoryManager(
    private val localStore: LocalBotStore
) {
    @Volatile private var cachedWeights: Map<Pair<String, StrategyId>, Double> = emptyMap()
    @Volatile private var cached3dWeights: Map<Triple<String, StrategyId, String>, Double> = emptyMap()
    @Volatile private var lastConsolidatedAtMs: Long = 0L

    fun weightFor(symbol: String, strategy: StrategyId, regime: String = ""): Double {
        val sym = symbol.uppercase()
        val reg = regime.trim().uppercase()
        if (reg.isNotBlank()) {
            cached3dWeights[Triple(sym, strategy, reg)]?.let { return it }
        }
        return cachedWeights[sym to strategy] ?: 1.0
    }

    fun activeWeightBucketCount(): Int = cachedWeights.size + cached3dWeights.size

    fun refreshWeightsCache(trades: List<ClosedTradeRecord>) {
        val cutoff = System.currentTimeMillis() - 30L * 86_400_000L
        val recent = trades.filter { it.closeTimeMs >= cutoff }
        val next2d = mutableMapOf<Pair<String, StrategyId>, Double>()
        recent.groupBy { it.symbol.uppercase() to it.strategy }.forEach { (key, list) ->
            if (list.size >= 8) next2d[key] = computeStatWeight(list, fullShrinkN = 24.0)
        }
        val next3d = mutableMapOf<Triple<String, StrategyId, String>, Double>()
        recent.filter { it.regime.isNotBlank() }
            .groupBy { Triple(it.symbol.uppercase(), it.strategy, it.regime.trim().uppercase()) }
            .forEach { (key, list) ->
                if (list.size >= 5) next3d[key] = computeStatWeight(list, fullShrinkN = 14.0)
            }
        cachedWeights = next2d
        cached3dWeights = next3d
    }

    fun clearCache() {
        cachedWeights = emptyMap()
        cached3dWeights = emptyMap()
        lastConsolidatedAtMs = 0L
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
    ): String = buildMemoryContextWithIds(symbol, strategy, recentTrades, regime).first

    suspend fun buildMemoryContextWithIds(
        symbol: String? = null,
        strategy: StrategyId? = null,
        recentTrades: List<ClosedTradeRecord>? = null,
        regime: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<String, List<Long>> {
        val normReg = regime?.trim()?.uppercase().orEmpty()
        val memories = runCatching { localStore.loadTopAiMemories(50) }.getOrDefault(emptyList())
        val active = memories.filter { m ->
            val memReg = extractLessonRegime(m)
            val regimeOk = normReg.isBlank() || memReg.isBlank() || memReg == "ALL" || memReg.equals(normReg, true)
            m.status != AiLearningEngine.STATUS_DEMOTED &&
                (symbol == null || m.symbol == "ALL" || m.symbol.equals(symbol, true)) &&
                (strategy == null || m.strategyTag == "ALL" || m.strategyTag.equals(strategy.name, true)) &&
                regimeOk
        }.sortedByDescending { m ->
            val memReg = extractLessonRegime(m)
            val exactRegBonus = if (normReg.isNotBlank() && memReg.equals(normReg, true)) 120 else 0
            val statusBonus = when (m.status) {
                AiLearningEngine.STATUS_PINNED -> 90
                AiLearningEngine.STATUS_VERIFIED -> 55
                "ACTIVE" -> 25
                AiLearningEngine.STATUS_SHADOW -> 10
                else -> 0
            }
            val effConf = AiLearningEngine.decayedConfidence(
                m.confidence, m.updatedAtMs, nowMs, m.status == AiLearningEngine.STATUS_PINNED
            )
            exactRegBonus + statusBonus + effConf
        }
        val relevant = (active.filter { it.category == "WIN_PATTERN" }.take(2) +
            active.filter { it.category == "MISTAKE" }.take(2) +
            active.filter { it.category != "WIN_PATTERN" && it.category != "MISTAKE" }.take(2))
            .distinctBy { it.id }
            .take(6)

        val trades = recentTrades.orEmpty()
        val scorecard = if (trades.isNotEmpty()) buildPerformanceScorecard(trades, symbol, strategy) else ""
        val macroAcc = computeMacroAccuracy(memories)
        if (relevant.isEmpty() && scorecard.isBlank() && macroAcc.isBlank()) return "" to emptyList()

        val text = buildString {
            if (scorecard.isNotBlank()) {
                appendLine("30D PERFORMANCE SCORECARD:")
                appendLine(scorecard)
            }
            if (macroAcc.isNotBlank()) {
                appendLine("MACRO VERIFICATION: $macroAcc")
            }
            if (relevant.isNotEmpty()) {
                appendLine("LONG-TERM MEMORY (3D: SYMBOL/STRATEGY/REGIME, DECAYED):")
                relevant.forEach { m ->
                    val regLabel = extractLessonRegime(m).takeIf { it.isNotBlank() && it != "ALL" }?.let { "/$it" } ?: ""
                    val tagLabel = extractLessonTag(m).takeIf { it.isNotBlank() }?.let { " #$it" } ?: ""
                    val effConf = AiLearningEngine.decayedConfidence(
                        m.confidence, m.updatedAtMs, nowMs, m.status == AiLearningEngine.STATUS_PINNED
                    )
                    val stats = if (m.usedCount > 0) " wr=${m.winAfterApplied}/${m.usedCount}" else ""
                    appendLine("- [${m.status} ${m.category} ${m.symbol}/${m.strategyTag}$regLabel$tagLabel conf=${effConf}%$stats] ${m.lessonVi}")
                }
            }
        }.trim()
        return text to relevant.map { it.id }.filter { it > 0L }
    }

    suspend fun learnFromClosedTrade(
        closed: ClosedTradeRecord,
        recentTrades: List<ClosedTradeRecord>,
        entryWasAiScaled: Boolean = false,
        entrySnapshot: EntryContextSnapshot? = null
    ) {
        val now = System.currentTimeMillis()
        val cutoff30d = now - 30L * 86_400_000L
        val sameBucket = recentTrades.filter {
            it.closeTimeMs >= cutoff30d && it.symbol == closed.symbol && it.strategy == closed.strategy
        }
        refreshWeightsCache(listOf(closed) + recentTrades)
        val bucketPlus = (listOf(closed) + sameBucket).distinctBy { it.id }
        val isWin = closed.netPnl > 0
        val closedReg = closed.regime.trim().uppercase().ifBlank { entrySnapshot?.regime.orEmpty().trim().uppercase() }
        val causalTag = AiLearningEngine.classifyOutcome(closed, entrySnapshot)

        // 1) Causal Credit Assignment: only update lessons actually applied to this trade
        // (or exact tag+regime match when snapshot had no applied IDs).
        val existing = runCatching { localStore.loadTopAiMemories(50) }.getOrDefault(emptyList())
        val appliedSet = entrySnapshot?.appliedLessonIds?.toSet().orEmpty()
        for (m in existing) {
            if (m.category == "MACRO_THESIS") continue
            val isExplicitlyApplied = m.id in appliedSet
            val memReg = extractLessonRegime(m)
            val memTag = extractLessonTag(m)
            val isExactCausalFallback = appliedSet.isEmpty() &&
                m.symbol.equals(closed.symbol, true) &&
                m.strategyTag.equals(closed.strategy.name, true) &&
                (closedReg.isBlank() || memReg.equals(closedReg, true)) &&
                memTag.equals(causalTag.name, true)

            if (!isExplicitlyApplied && !isExactCausalFallback) continue

            val nextUsed = m.usedCount + 1
            val nextWins = if (isWin) m.winAfterApplied + 1 else m.winAfterApplied
            val delta = when {
                m.category == "MISTAKE" && !isWin -> +5
                m.category == "MISTAKE" && isWin -> -4
                m.category == "WIN_PATTERN" && isWin -> +6
                m.category == "WIN_PATTERN" && !isWin -> -6
                isWin -> +4
                else -> -4
            }
            val nextConf = (m.confidence + delta).coerceIn(15, 98)
            val wrAfter = if (nextUsed > 0) nextWins.toDouble() / nextUsed else 1.0
            val nextStatus = when {
                m.status == AiLearningEngine.STATUS_PINNED -> AiLearningEngine.STATUS_PINNED
                m.category != "MISTAKE" && nextUsed >= 4 && wrAfter < 0.35 -> AiLearningEngine.STATUS_DEMOTED
                m.category == "MISTAKE" && nextUsed >= 5 && wrAfter >= 0.65 -> AiLearningEngine.STATUS_DEMOTED
                nextUsed >= 3 && (
                    (m.category != "MISTAKE" && wrAfter >= 0.55) ||
                        (m.category == "MISTAKE" && wrAfter <= 0.40)
                    ) -> AiLearningEngine.STATUS_VERIFIED
                nextUsed >= 1 -> AiLearningEngine.STATUS_SHADOW
                else -> m.status.ifBlank { AiLearningEngine.STATUS_CANDIDATE }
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
                    ),
                    maxKeep = 45
                )
            }
        }

        val total = bucketPlus.size
        val wins = bucketPlus.count { it.netPnl > 0 }
        val wrPct = if (total > 0) wins * 100.0 / total else 0.0
        val gp = bucketPlus.filter { it.netPnl > 0 }.sumOf { it.netPnl }
        val gl = bucketPlus.filter { it.netPnl < 0 }.sumOf { abs(it.netPnl) }
        val pf = if (gl > 0) gp / gl else if (gp > 0) 2.5 else 0.0

        val regTag = closedReg.takeIf { it.isNotBlank() }?.let { " @$it" } ?: ""
        // 2A) Learn from LOSS clusters & causal failure tags
        if (!isWin) {
            val consecutiveLossInBucket = bucketPlus.takeWhile { it.netPnl < 0 }.size
            val grossLoss = abs(closed.netPnl)
            val actionHint = when (causalTag) {
                TradeLessonTag.FEE_DRAG -> "ưu tiên LIMIT_MAKER / tránh scalp biên mỏng"
                TradeLessonTag.FALSE_BREAKOUT -> "đợi nến đóng xác nhận / giảm riskScale 0.6x"
                TradeLessonTag.COUNTER_BTC -> "không đánh ngược xung lực BTC"
                TradeLessonTag.LATE_CHASE -> "tránh đuổi RSI quá mua/bán, chờ hồi"
                TradeLessonTag.SL_TOO_TIGHT_NOISE -> "nới SL theo ATR để tránh quét nhiễu"
                TradeLessonTag.FUNDING_SQUEEZE -> "hạ size khi Funding quá lệch đám đông"
                TradeLessonTag.NEWS_SHOCK -> "đứng ngoài khi biến động tin tức cao"
                else -> "hạ riskScale 0.55x"
            }
            val shouldRecord = consecutiveLossInBucket >= 2 ||
                (total >= 4 && wrPct < 35.0) ||
                causalTag in setOf(
                    TradeLessonTag.FEE_DRAG,
                    TradeLessonTag.FALSE_BREAKOUT,
                    TradeLessonTag.COUNTER_BTC,
                    TradeLessonTag.LATE_CHASE,
                    TradeLessonTag.SL_TOO_TIGHT_NOISE,
                    TradeLessonTag.FUNDING_SQUEEZE,
                    TradeLessonTag.NEWS_SHOCK
                ) ||
                (entryWasAiScaled && closed.exitReason.contains("sl", ignoreCase = true))

            if (shouldRecord) {
                val confBase = if (consecutiveLossInBucket >= 2) 74 else 62
                val lesson = "${closed.symbol} ${closed.strategy.shortCode}$regTag [${causalTag.labelVi}]: lỗ ${fmt(grossLoss)}$ (WR ${wrPct.toInt()}%/$total) — $actionHint."
                upsertMergedLesson(
                    category = "MISTAKE",
                    symbol = closed.symbol,
                    strategyTag = closed.strategy.name,
                    lessonVi = lesson,
                    confidence = confBase,
                    now = now,
                    regime = closedReg,
                    lessonTag = causalTag.name
                )
            }
        } else {
            // 2B) Learn from WINNING trades & repeatable edge patterns
            val consecutiveWins = bucketPlus.takeWhile { it.netPnl > 0 }.size
            val riskUsd = if (closed.entryPrice > 0 && closed.slPct > 0) {
                closed.entryPrice * closed.qty * closed.slPct
            } else 0.0
            val rMult = if (riskUsd > 0) closed.netPnl / riskUsd else 0.0
            val lowFeeShare = closed.feeUsdt <= closed.netPnl * 0.20

            if (rMult >= 1.1 || consecutiveWins >= 2 || (total >= 3 && pf >= 1.4 && wrPct >= 52.0)) {
                val feeNote = if (closed.feeTier.equals("MAKER", true) && lowFeeShare) "Maker phí thấp" else closed.feeTier
                val gainStr = if (rMult > 0) "+${fmt(rMult)}R" else "+${fmt(closed.netPnl)}$"
                val lesson = "Ưu tiên ${closed.symbol} ${closed.strategy.shortCode}$regTag [${causalTag.labelVi}, $feeNote]: lãi $gainStr (WR ${wrPct.toInt()}%, PF ${fmt(pf)})."
                upsertMergedLesson(
                    category = "WIN_PATTERN",
                    symbol = closed.symbol,
                    strategyTag = closed.strategy.name,
                    lessonVi = lesson,
                    confidence = 70,
                    now = now,
                    regime = closedReg,
                    lessonTag = causalTag.name
                )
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
        val explicitRegime = scopeParts.getOrNull(2)?.takeIf { it.length >= 3 && it != "ALL" }.orEmpty()
        val inferredRegime = explicitRegime.ifBlank {
            trades.firstOrNull { sym == "ALL" || it.symbol.equals(sym, true) }?.regime.orEmpty().trim().uppercase()
        }
        val cat = when (audit.learnedCategory?.uppercase()) {
            "WIN_PATTERN" -> "WIN_PATTERN"
            "MISTAKE" -> "MISTAKE"
            else -> if (trades.take(3).count { it.netPnl < 0 } >= 2 || rawRule.contains("tránh", true)) "MISTAKE"
            else if (trades.take(3).count { it.netPnl > 0 } >= 2 || rawRule.contains("ưu tiên", true)) "WIN_PATTERN"
            else "LESSON"
        }
        val parsedTag = TradeLessonTag.fromRaw(audit.failureTag)?.name
            ?: if (cat == "MISTAKE") TradeLessonTag.GENERIC_LOSS.name else TradeLessonTag.GENERIC_WIN.name
        upsertMergedLesson(
            category = cat,
            symbol = sym,
            strategyTag = strat,
            lessonVi = rawRule.take(180),
            confidence = 72,
            regime = inferredRegime,
            lessonTag = parsedTag
        )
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
            confidence = if (proposal.applied) 74 else 68,
            regime = proposal.regimeLabel.trim().uppercase(),
            lessonTag = if (proposal.applied) "OOS_PASS" else "OOS_FAIL"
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
        upsertMergedLesson(
            category = "MACRO_THESIS",
            symbol = "ALL",
            strategyTag = "ALL",
            lessonVi = lesson,
            confidence = 68,
            now = now,
            metaJson = meta,
            lessonTag = "MACRO_${status.sentiment.name}"
        )
    }

    suspend fun verifyMacroIfDue(currentBtcPrice: Double, nowMs: Long = System.currentTimeMillis()): String? {
        if (currentBtcPrice <= 0.0) return null
        val all = runCatching { localStore.loadTopAiMemories(50) }.getOrDefault(emptyList())
        val pendingTheses = all.filter { it.category == "MACRO_THESIS" && it.metaJson.isNotBlank() }
        var latestMsg: String? = null
        for (thesis in pendingTheses) {
            val meta = runCatching { JSONObject(thesis.metaJson) }.getOrNull() ?: continue
            if (meta.optString("verifiedOutcome") != "PENDING") continue
            val horizonMs = meta.optLong("horizonMs", 0L)
            val refPx = meta.optDouble("refPrice", 0.0)
            if (horizonMs <= 0L || nowMs < horizonMs || refPx <= 0.0) continue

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
            val nextStatus = when {
                thesis.status == AiLearningEngine.STATUS_PINNED -> AiLearningEngine.STATUS_PINNED
                hit -> AiLearningEngine.STATUS_VERIFIED
                else -> AiLearningEngine.STATUS_DEMOTED
            }
            runCatching {
                localStore.upsertAiMemory(
                    thesis.copy(confidence = nextConf, status = nextStatus, metaJson = meta.toString(), updatedAtMs = nowMs),
                    maxKeep = 45
                )
            }
            latestMsg = "Dự báo vĩ mô ${bias.name} 24h: $outcome (BTC ${if (pctMove >= 0) "+" else ""}${fmt(pctMove)}%)"
        }
        return latestMsg
    }

    /**
     * Merges duplicate structured keys, decays stale unverified lessons,
     * and trims bloated DEMOTED history to keep the memory bank sharp.
     */
    suspend fun consolidateMemories(nowMs: Long = System.currentTimeMillis()): Int {
        val all = runCatching { localStore.loadTopAiMemories(100) }.getOrDefault(emptyList())
        if (all.isEmpty()) return 0
        var changed = 0

        // 1) Merge duplicates sharing the same structured dedupKey
        val byKey = all.filter { it.category != "MACRO_THESIS" }
            .groupBy { extractOrBuildDedupKey(it) }
        for ((_, group) in byKey) {
            if (group.size <= 1) continue
            val keeper = group.maxWithOrNull(compareBy<AiMemoryLesson> { it.status == AiLearningEngine.STATUS_PINNED }
                .thenBy { it.status == AiLearningEngine.STATUS_VERIFIED }
                .thenBy { it.usedCount }
                .thenBy { it.updatedAtMs }) ?: continue
            val dupes = group.filter { it.id != keeper.id && it.status != AiLearningEngine.STATUS_PINNED }
            if (dupes.isEmpty()) continue
            val mergedHits = keeper.hitCount + dupes.sumOf { it.hitCount }
            val mergedUsed = keeper.usedCount + dupes.sumOf { it.usedCount }
            val mergedWins = keeper.winAfterApplied + dupes.sumOf { it.winAfterApplied }
            val mergedConf = ((keeper.confidence + dupes.maxOf { it.confidence }) / 2).coerceIn(20, 96)
            runCatching {
                localStore.upsertAiMemory(
                    keeper.copy(
                        confidence = mergedConf,
                        hitCount = mergedHits,
                        usedCount = mergedUsed,
                        winAfterApplied = mergedWins,
                        updatedAtMs = maxOf(keeper.updatedAtMs, dupes.maxOf { it.updatedAtMs })
                    ),
                    maxKeep = 45
                )
            }
            dupes.forEach { runCatching { localStore.deleteAiMemory(it.id) }; changed++ }
        }

        // 2) Demote stale low-confidence lessons older than 30 days
        val refreshed = runCatching { localStore.loadTopAiMemories(100) }.getOrDefault(emptyList())
        val staleCutoff = nowMs - 30L * 86_400_000L
        for (m in refreshed) {
            if (m.status == AiLearningEngine.STATUS_PINNED || m.status == AiLearningEngine.STATUS_DEMOTED) continue
            val eff = AiLearningEngine.decayedConfidence(m.confidence, m.updatedAtMs, nowMs, false)
            if (m.updatedAtMs < staleCutoff && eff <= 52 && m.usedCount < 3) {
                runCatching {
                    localStore.upsertAiMemory(m.copy(status = AiLearningEngine.STATUS_DEMOTED, confidence = eff), maxKeep = 45)
                }
                changed++
            }
        }

        // 3) Trim oldest DEMOTED entries beyond 6
        val demotedOld = runCatching { localStore.loadTopAiMemories(100) }.getOrDefault(emptyList())
            .filter { it.status == AiLearningEngine.STATUS_DEMOTED }
            .sortedByDescending { it.updatedAtMs }
            .drop(6)
        demotedOld.forEach { runCatching { localStore.deleteAiMemory(it.id) }; changed++ }
        lastConsolidatedAtMs = nowMs
        return changed
    }

    suspend fun buildHealthSnapshot(
        aiEvaluatedCount: Int,
        aiTimeoutFallbackCount: Int,
        calibrator: AiConfidenceCalibrator,
        briefingTracker: AiBriefingAccuracyTracker
    ): AiLearningHealthSnapshot {
        val all = runCatching { localStore.loadTopAiMemories(100) }.getOrDefault(emptyList())
        val tagCountsFail = mutableMapOf<TradeLessonTag, Int>()
        val tagCountsWin = mutableMapOf<TradeLessonTag, Int>()
        for (m in all) {
            if (m.status == AiLearningEngine.STATUS_DEMOTED) continue
            val tag = TradeLessonTag.fromRaw(extractLessonTag(m)) ?: continue
            if (tag.isLossTag) tagCountsFail[tag] = (tagCountsFail[tag] ?: 0) + m.hitCount.coerceAtLeast(1)
            else tagCountsWin[tag] = (tagCountsWin[tag] ?: 0) + m.hitCount.coerceAtLeast(1)
        }
        return AiLearningHealthSnapshot(
            verifiedCount = all.count { it.status == AiLearningEngine.STATUS_VERIFIED },
            shadowCount = all.count { it.status == AiLearningEngine.STATUS_SHADOW || it.status == "ACTIVE" },
            candidateCount = all.count { it.status == AiLearningEngine.STATUS_CANDIDATE },
            demotedCount = all.count { it.status == AiLearningEngine.STATUS_DEMOTED },
            pinnedCount = all.count { it.status == AiLearningEngine.STATUS_PINNED },
            aiEvaluatedCount = aiEvaluatedCount,
            aiTimeoutFallbackCount = aiTimeoutFallbackCount,
            briefingSampleCount = briefingTracker.sampleCount(),
            briefingAccuracyPct = briefingTracker.accuracyPct(),
            briefingWeight = briefingTracker.effectiveWeight(),
            confidenceBuckets = calibrator.bucketStats(),
            isOverconfident = calibrator.isOverconfident(),
            topFailureTags = tagCountsFail.entries.sortedByDescending { it.value }.take(3).map { it.key to it.value },
            topWinTags = tagCountsWin.entries.sortedByDescending { it.value }.take(3).map { it.key to it.value },
            activeWeightBuckets = activeWeightBucketCount(),
            lastConsolidatedAtMs = lastConsolidatedAtMs
        )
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
        regime: String = "",
        lessonTag: String = ""
    ) {
        val normReg = regime.trim().uppercase()
        val normTag = lessonTag.trim().uppercase()
        val dedupKey = AiLearningEngine.structuredDedupKey(category, symbol, strategyTag, normReg, normTag)
        val effectiveMeta = AiLearningEngine.mergeMetaJson(
            metaJson,
            buildMap {
                put("dedupKey", dedupKey)
                if (normReg.isNotBlank()) put("regime", normReg)
                if (normTag.isNotBlank()) put("tag", normTag)
            }
        )

        val all = runCatching { localStore.loadTopAiMemories(50) }.getOrDefault(emptyList())
        val match = all.firstOrNull {
            if (category == "MACRO_THESIS") {
                it.category == "MACRO_THESIS" && it.metaJson.contains("\"PENDING\"") &&
                    AiLearningEngine.readMetaString(it.metaJson, "expectedBias") ==
                    AiLearningEngine.readMetaString(effectiveMeta, "expectedBias")
            } else {
                val existingKey = AiLearningEngine.readMetaString(it.metaJson, "dedupKey")
                (existingKey.isNotBlank() && existingKey == dedupKey) ||
                    (it.category == category && it.symbol == symbol && it.strategyTag == strategyTag &&
                        extractLessonRegime(it).equals(normReg, true) &&
                        normTag.isNotBlank() && extractLessonTag(it).equals(normTag, true))
            }
        }
        val merged = if (match != null) {
            val nextHits = match.hitCount + 1
            val promoted = when {
                match.status == AiLearningEngine.STATUS_PINNED -> AiLearningEngine.STATUS_PINNED
                match.status == AiLearningEngine.STATUS_VERIFIED -> AiLearningEngine.STATUS_VERIFIED
                nextHits >= 2 -> AiLearningEngine.STATUS_SHADOW
                else -> AiLearningEngine.STATUS_CANDIDATE
            }
            match.copy(
                lessonVi = lessonVi,
                confidence = (match.confidence + 5).coerceAtMost(95),
                hitCount = nextHits,
                status = promoted,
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
                status = if (category == "MACRO_THESIS") "ACTIVE" else AiLearningEngine.STATUS_CANDIDATE,
                updatedAtMs = now,
                metaJson = effectiveMeta
            )
        }
        runCatching { localStore.upsertAiMemory(merged, maxKeep = 45) }
    }

    private fun extractOrBuildDedupKey(lesson: AiMemoryLesson): String {
        val stored = AiLearningEngine.readMetaString(lesson.metaJson, "dedupKey")
        if (stored.isNotBlank()) return stored
        return AiLearningEngine.structuredDedupKey(
            lesson.category, lesson.symbol, lesson.strategyTag,
            extractLessonRegime(lesson), extractLessonTag(lesson)
        )
    }

    private fun extractLessonTag(lesson: AiMemoryLesson): String {
        return AiLearningEngine.readMetaString(lesson.metaJson, "tag").uppercase()
    }

    private fun extractLessonRegime(lesson: AiMemoryLesson): String {
        val parsed = AiLearningEngine.readMetaString(lesson.metaJson, "regime").uppercase()
        if (parsed.isNotBlank()) return parsed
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

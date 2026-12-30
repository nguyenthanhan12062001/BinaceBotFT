package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.model.AiScorecardSnapshot
import com.nexo.binance.core.model.AiVirtualOutcome
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Tracks virtual SL/TP outcomes for entries blocked by AI to quantify
 * real AI Net Value Added (saved loss - missed gain) and detect over-blocking.
 */
class AiScorecardTracker {
    private val outcomes = CopyOnWriteArrayList<AiVirtualOutcome>()
    private var totalEvaluated = 0
    private val _snapshot = MutableStateFlow(AiScorecardSnapshot())
    val snapshot: StateFlow<AiScorecardSnapshot> = _snapshot.asStateFlow()

    private var onPersist: ((String) -> Unit)? = null

    fun setPersistenceCallback(callback: (String) -> Unit) {
        onPersist = callback
    }

    fun recordEvaluated(allowed: Boolean) {
        totalEvaluated++
        if (allowed) {
            publish()
            persist()
        }
    }

    fun recordBlocked(
        symbol: String,
        side: PositionSide,
        strategy: StrategyId,
        entryPrice: Double,
        slPct: Double,
        tpPct: Double,
        estRiskUsdt: Double = 10.0,
        roundTripFeePct: Double = 0.0010
    ) {
        if (entryPrice <= 0.0 || slPct <= 0.0 || tpPct <= 0.0) return
        val dir = if (side == PositionSide.LONG) 1.0 else -1.0
        val slPx = entryPrice * (1.0 - slPct * dir)
        val tpPx = entryPrice * (1.0 + tpPct * dir)
        val notional = estRiskUsdt / slPct
        val feeCost = notional * roundTripFeePct.coerceAtLeast(0.0)
        val rr = tpPct / slPct
        outcomes.add(
            AiVirtualOutcome(
                id = UUID.randomUUID().toString(),
                symbol = symbol,
                side = side,
                strategy = strategy,
                entryPrice = entryPrice,
                slPrice = slPx,
                tpPrice = tpPx,
                estRiskUsdt = estRiskUsdt,
                estRewardUsdt = estRiskUsdt * rr,
                createdAtMs = System.currentTimeMillis(),
                feeCostUsdt = feeCost
            )
        )
        while (outcomes.size > 120) outcomes.removeAt(0)
        publish()
        persist()
    }

    fun evaluateAgainstPrices(livePrices: Map<String, Double>) {
        var changed = false
        val now = System.currentTimeMillis()
        for (i in outcomes.indices) {
            val o = outcomes[i]
            if (o.resolved) continue
            val px = livePrices[o.symbol] ?: continue
            val hitTp = if (o.side == PositionSide.LONG) px >= o.tpPrice else px <= o.tpPrice
            val hitSl = if (o.side == PositionSide.LONG) px <= o.slPrice else px >= o.slPrice
            if (hitTp || hitSl) {
                outcomes[i] = o.copy(resolved = true, hitTp = if (hitSl) false else true, resolvedAtMs = now)
                changed = true
            }
        }
        if (changed) {
            publish()
            persist()
        }
    }

    /**
     * Evaluates pending blocked entries against OHLC candle wicks so SL/TP hits
     * occurring while the app slept or reconnected are still captured accurately.
     * Uses conservative SL-first tie-breaking when both wicks touch on the same bar.
     */
    fun evaluateAgainstCandles(
        candlesBySymbol: Map<String, List<com.nexo.binance.core.model.Candle>>,
        nowMs: Long = System.currentTimeMillis()
    ) {
        var changed = false
        for (i in outcomes.indices) {
            val o = outcomes[i]
            if (o.resolved) continue
            val candles = candlesBySymbol[o.symbol] ?: continue
            for (c in candles) {
                // Only inspect candles that closed after the blocked signal was created.
                val barEndMs = if (c.closeTimeMs > 0L) c.closeTimeMs else c.openTimeMs
                if (barEndMs < o.createdAtMs) continue
                val hitSl = if (o.side == PositionSide.LONG) c.low <= o.slPrice else c.high >= o.slPrice
                val hitTp = if (o.side == PositionSide.LONG) c.high >= o.tpPrice else c.low <= o.tpPrice
                if (hitSl || hitTp) {
                    outcomes[i] = o.copy(resolved = true, hitTp = if (hitSl) false else true, resolvedAtMs = nowMs)
                    changed = true
                    break
                }
            }
        }
        if (changed) {
            publish()
            persist()
        }
    }

    fun buildPromptFeedbackSummary(): String {
        val snap = _snapshot.value
        val resolved = snap.savedCount + snap.missedCount
        if (resolved < 3) return ""
        val warn = if (snap.overBlockingWarning) {
            " WARNING: OVER-BLOCKING (>55% blocked trades would have won) — prefer trimming riskScale instead of hard allow=false!"
        } else ""
        return "AI_SCORECARD: blocked=${snap.blockedCount} (saved=${snap.savedCount} +${"%.1f".format(snap.savedUsdt)}$, missed=${snap.missedCount} -${"%.1f".format(snap.missedUsdt)}$, net=${"%+.1f".format(snap.netValueAddedUsdt)}$, blockedWR=${"%.0f".format(snap.blockedWinRatePct)}%).$warn"
    }

    fun exportJson(): String {
        val root = org.json.JSONObject()
        root.put("totalEvaluated", totalEvaluated)
        val arr = org.json.JSONArray()
        for (o in outcomes) {
            arr.put(org.json.JSONObject().apply {
                put("id", o.id)
                put("symbol", o.symbol)
                put("side", o.side.id)
                put("strategy", o.strategy.id)
                put("entryPrice", o.entryPrice)
                put("slPrice", o.slPrice)
                put("tpPrice", o.tpPrice)
                put("estRiskUsdt", o.estRiskUsdt)
                put("estRewardUsdt", o.estRewardUsdt)
                put("createdAtMs", o.createdAtMs)
                put("resolved", o.resolved)
                o.hitTp?.let { put("hitTp", it) }
                put("resolvedAtMs", o.resolvedAtMs)
                put("feeCostUsdt", o.feeCostUsdt)
            })
        }
        root.put("outcomes", arr)
        return root.toString()
    }

    fun importJson(raw: String) {
        if (raw.isBlank()) return
        runCatching {
            val root = org.json.JSONObject(raw)
            totalEvaluated = root.optInt("totalEvaluated", 0)
            val arr = root.optJSONArray("outcomes") ?: return
            outcomes.clear()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                outcomes.add(
                    AiVirtualOutcome(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        symbol = obj.optString("symbol"),
                        side = PositionSide.entries.firstOrNull {
                            it.id.equals(obj.optString("side", PositionSide.LONG.id), ignoreCase = true)
                        } ?: PositionSide.LONG,
                        strategy = StrategyId.fromId(obj.optString("strategy", StrategyId.TREND.id)),
                        entryPrice = obj.optDouble("entryPrice", 0.0),
                        slPrice = obj.optDouble("slPrice", 0.0),
                        tpPrice = obj.optDouble("tpPrice", 0.0),
                        estRiskUsdt = obj.optDouble("estRiskUsdt", 0.0),
                        estRewardUsdt = obj.optDouble("estRewardUsdt", 0.0),
                        createdAtMs = obj.optLong("createdAtMs", 0L),
                        resolved = obj.optBoolean("resolved", false),
                        hitTp = if (obj.has("hitTp")) obj.optBoolean("hitTp") else null,
                        resolvedAtMs = obj.optLong("resolvedAtMs", 0L),
                        feeCostUsdt = obj.optDouble("feeCostUsdt", 0.0)
                    )
                )
            }
            publish()
        }
    }

    fun reset() {
        outcomes.clear()
        totalEvaluated = 0
        publish()
        persist()
    }

    private fun persist() {
        onPersist?.let { cb -> runCatching { cb(exportJson()) } }
    }

    private fun publish() {
        val resolved = outcomes.filter { it.resolved }
        val saved = resolved.filter { it.hitTp == false }
        val missed = resolved.filter { it.hitTp == true }
        // Net of round-trip fees: hitting SL loses risk + fee; hitting TP wins reward - fee.
        val savedUsd = saved.sumOf { it.estRiskUsdt + it.feeCostUsdt }
        val missedUsd = missed.sumOf { (it.estRewardUsdt - it.feeCostUsdt).coerceAtLeast(0.0) }
        val blockedWr = if (resolved.isEmpty()) 0.0 else (missed.size.toDouble() / resolved.size) * 100.0
        _snapshot.value = AiScorecardSnapshot(
            totalEvaluated = totalEvaluated,
            blockedCount = outcomes.size,
            savedCount = saved.size,
            missedCount = missed.size,
            pendingCount = outcomes.size - resolved.size,
            savedUsdt = savedUsd,
            missedUsdt = missedUsd,
            netValueAddedUsdt = savedUsd - missedUsd,
            blockedWinRatePct = blockedWr,
            overBlockingWarning = resolved.size >= 20 && blockedWr > 55.0
        )
    }
}

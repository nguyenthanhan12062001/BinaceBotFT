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

    fun recordEvaluated(allowed: Boolean) {
        totalEvaluated++
        if (allowed) publish()
    }

    fun recordBlocked(
        symbol: String,
        side: PositionSide,
        strategy: StrategyId,
        entryPrice: Double,
        slPct: Double = 0.008,
        tpPct: Double = 0.014,
        estRiskUsdt: Double = 10.0
    ) {
        if (entryPrice <= 0.0) return
        val dir = if (side == PositionSide.LONG) 1.0 else -1.0
        val slPx = entryPrice * (1.0 - slPct * dir)
        val tpPx = entryPrice * (1.0 + tpPct * dir)
        val rr = if (slPct > 0.0) tpPct / slPct else 1.5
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
                createdAtMs = System.currentTimeMillis()
            )
        )
        while (outcomes.size > 120) outcomes.removeAt(0)
        publish()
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
                outcomes[i] = o.copy(resolved = true, hitTp = hitTp, resolvedAtMs = now)
                changed = true
            }
        }
        if (changed) publish()
    }

    private fun publish() {
        val resolved = outcomes.filter { it.resolved }
        val saved = resolved.filter { it.hitTp == false }
        val missed = resolved.filter { it.hitTp == true }
        val savedUsd = saved.sumOf { it.estRiskUsdt }
        val missedUsd = missed.sumOf { it.estRewardUsdt }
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

package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.model.AiContextBias
import com.nexo.binance.core.model.AiEntryDecision
import com.nexo.binance.core.model.AiMarketBias
import com.nexo.binance.core.model.AiMarketBriefing
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AiRiskLevel
import com.nexo.binance.core.model.PositionSide
import java.util.concurrent.ConcurrentHashMap

/**
 * Asynchronous AI Context Bias cache so fast (<15m) candle entries read AI bias in <1ms
 * instead of blocking on a network call inside TradingEngine.
 *
 * Separates:
 * 1) Macro news gate (applies portfolio-wide without overwriting per-symbol entry biases),
 * 2) Per-symbol directional bias (only updated when AI actually allows or explicitly signals bias),
 * 3) Per-(symbol, side) short block cooldown (so skipping one crowded/spread-wide LONG never flips the symbol BEARISH).
 */
class AiContextBiasCache(private val ttlMs: Long = 30 * 60_000L) {
    private val bySymbol = ConcurrentHashMap<String, AiContextBias>()
    private val blockedSides = ConcurrentHashMap<String, Pair<Long, String>>()
    @Volatile private var latestBriefing: AiMarketBriefing? = null
    @Volatile private var newsGateBias: AiContextBias? = null
    @Volatile private var briefingWeightProvider: () -> Double = { 1.0 }

    fun setBriefingWeightProvider(provider: () -> Double) {
        briefingWeightProvider = provider
    }

    fun updateBriefing(briefing: AiMarketBriefing) {
        latestBriefing = briefing.copy(
            riskBudgetMultiplier = briefing.riskBudgetMultiplier.coerceIn(0.50, 1.25),
            updatedAtMs = briefing.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
        )
    }

    fun currentBriefing(nowMs: Long = System.currentTimeMillis()): AiMarketBriefing? {
        val b = latestBriefing ?: return null
        return if (nowMs - b.updatedAtMs <= ttlMs) b else null
    }

    fun updateFromNewsGate(
        status: AiNewsGateStatus,
        symbols: List<String>,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val now = nowMs
        val riskScale = when (status.riskLevel) {
            AiRiskLevel.HIGH -> 0.55
            AiRiskLevel.ELEVATED -> 0.80
            AiRiskLevel.NORMAL -> 1.05
        }
        val blocked = status.pauseRecommended
        // Store macro news gate separately so it doesn't wipe per-symbol AI entry biases.
        newsGateBias = AiContextBias(
            symbol = "ALL",
            bias = status.sentiment,
            riskScale = riskScale,
            blocked = blocked,
            reasonVi = status.summaryVi.take(90),
            updatedAtMs = now
        )
        // If news demands a full pause, clear temporary side blocks to stay clean on resume.
        if (blocked) blockedSides.clear()
        // Populate symbols map ONLY for symbols with no fresh entry bias so snapshot() remains informative.
        for (sym in symbols) {
            val key = sym.uppercase()
            val existing = bySymbol[key]
            if (existing == null || now - existing.updatedAtMs > ttlMs) {
                bySymbol[key] = AiContextBias(
                    symbol = key,
                    bias = status.sentiment,
                    riskScale = riskScale,
                    blocked = blocked,
                    reasonVi = status.summaryVi.take(90),
                    updatedAtMs = now
                )
            }
        }
    }

    fun updateFromEntryDecision(
        symbol: String,
        side: PositionSide,
        decision: AiEntryDecision,
        blockCooldownMs: Long = minOf(ttlMs, 10 * 60_000L),
        nowMs: Long = System.currentTimeMillis()
    ) {
        val symKey = symbol.uppercase()
        val sideKey = "$symKey:${side.id}"
        if (!decision.allow) {
            // Skipping one entry (spread, chase, trap) must NOT flip global symbol bias to the opposite direction.
            blockedSides[sideKey] = (nowMs + blockCooldownMs) to decision.reasonVi.take(90)
            // Keep existing bias if present, only gently trim riskScale slightly.
            val prev = bySymbol[symKey]
            if (prev == null) {
                bySymbol[symKey] = AiContextBias(
                    symbol = symKey,
                    bias = AiMarketBias.NEUTRAL,
                    riskScale = decision.riskScale.coerceIn(0.40, 1.0),
                    blocked = false,
                    reasonVi = "Tạm hoãn ${side.id}: ${decision.reasonVi.take(70)}",
                    updatedAtMs = nowMs
                )
            }
            return
        }
        blockedSides.remove(sideKey)
        val bias = when (side) {
            PositionSide.LONG -> if (decision.riskScale >= 0.85) AiMarketBias.BULLISH else AiMarketBias.NEUTRAL
            PositionSide.SHORT -> if (decision.riskScale >= 0.85) AiMarketBias.BEARISH else AiMarketBias.NEUTRAL
        }
        bySymbol[symKey] = AiContextBias(
            symbol = symKey,
            bias = bias,
            riskScale = decision.riskScale.coerceIn(0.40, 1.35),
            blocked = false,
            reasonVi = decision.reasonVi.take(90),
            updatedAtMs = nowMs
        )
    }

    fun readInstantDecision(
        symbol: String,
        side: PositionSide,
        fallbackRiskScaleOnStale: Double? = null,
        nowMs: Long = System.currentTimeMillis(),
        briefingWeightOverride: Double? = null
    ): AiEntryDecision? {
        val symKey = symbol.uppercase()
        val sideKey = "$symKey:${side.id}"
        val macroNews = newsGateBias?.takeIf { nowMs - it.updatedAtMs <= ttlMs }
        if (macroNews?.blocked == true) {
            return AiEntryDecision(
                allow = false,
                riskScale = 0.0,
                confidence = 85,
                reasonVi = "News Gate tạm khóa: ${macroNews.reasonVi}"
            )
        }
        blockedSides[sideKey]?.let { (untilMs, reason) ->
            if (nowMs < untilMs) {
                return AiEntryDecision(
                    allow = false,
                    riskScale = 0.0,
                    confidence = 75,
                    reasonVi = "Tạm hoãn ${side.id} (${(untilMs - nowMs) / 1000L}s): $reason"
                )
            } else {
                blockedSides.remove(sideKey)
            }
        }

        val briefing = currentBriefing(nowMs)
        val briefW = (briefingWeightOverride ?: briefingWeightProvider()).coerceIn(0.0, 1.0)
        // Shrink briefing multiplier toward 1.0 when briefing track record is poor.
        val effectiveBriefMult = briefing?.let { 1.0 + (it.riskBudgetMultiplier - 1.0) * briefW } ?: 1.0

        val entry = bySymbol[symKey] ?: return fallbackRiskScaleOnStale?.let { staleScale ->
            val newsFactor = macroNews?.riskScale ?: 1.0
            val clamped = (staleScale * effectiveBriefMult * newsFactor.coerceAtMost(1.0)).coerceIn(0.40, 1.35)
            AiEntryDecision(
                allow = true,
                riskScale = clamped,
                confidence = 50,
                reasonVi = "Chưa có AI Bias tươi — điều chỉnh ${"%.2f".format(clamped)}x"
            )
        }
        if (nowMs - entry.updatedAtMs > ttlMs) {
            return fallbackRiskScaleOnStale?.let { staleScale ->
                val clamped = (staleScale * effectiveBriefMult).coerceIn(0.40, 1.35)
                AiEntryDecision(
                    allow = true,
                    riskScale = clamped,
                    confidence = 45,
                    reasonVi = "AI Bias hết hạn (stale) — điều chỉnh ${"%.2f".format(clamped)}x"
                )
            }
        }
        if (entry.blocked) {
            return AiEntryDecision(
                allow = false,
                riskScale = 0.0,
                confidence = 80,
                reasonVi = "AI Bias Cache tạm khóa: ${entry.reasonVi}"
            )
        }
        val aligned = (side == PositionSide.LONG && entry.bias == AiMarketBias.BULLISH) ||
            (side == PositionSide.SHORT && entry.bias == AiMarketBias.BEARISH)
        val clampedBase = entry.riskScale.coerceIn(0.40, 1.35)
        var rawScale = if (entry.bias == AiMarketBias.NEUTRAL) clampedBase
        else if (aligned) (clampedBase * effectiveBriefMult)
        else (clampedBase * 0.75 * effectiveBriefMult)
        // Apply macro news risk ceiling without destroying per-symbol direction.
        if (macroNews != null && macroNews.riskScale < 1.0) {
            rawScale *= macroNews.riskScale
        }
        var conf = if (aligned) 76 else 58
        val briefingNotes = mutableListOf<String>()

        if (briefing != null && briefW >= 0.35) {
            when (briefing.expectedVolatility.uppercase()) {
                "HIGH" -> {
                    rawScale *= (1.0 - 0.15 * briefW)
                    conf -= (6 * briefW).toInt()
                    briefingNotes += "Vol:HIGH"
                }
                "LOW" -> {
                    if (entry.bias != AiMarketBias.NEUTRAL) rawScale *= (1.0 - 0.05 * briefW)
                    briefingNotes += "Vol:LOW"
                }
            }
            when (briefing.preferredRegime.uppercase()) {
                "DEFENSIVE", "CHOPPY_WHIPSAW" -> {
                    val cap = 1.0 - 0.30 * briefW
                    rawScale = minOf(rawScale, cap.coerceAtLeast(0.70))
                    conf -= (10 * briefW).toInt()
                    briefingNotes += briefing.preferredRegime.uppercase()
                }
            }
            val btcBias = briefing.btcBias
            if (btcBias != AiMarketBias.NEUTRAL) {
                val btcAligned = (side == PositionSide.LONG && btcBias == AiMarketBias.BULLISH) ||
                    (side == PositionSide.SHORT && btcBias == AiMarketBias.BEARISH)
                if (!btcAligned) {
                    rawScale *= (1.0 - 0.15 * briefW)
                    conf -= (8 * briefW).toInt()
                    briefingNotes += "BTC:${btcBias.name}"
                }
            }
        }
        if (macroNews != null && macroNews.bias != AiMarketBias.NEUTRAL) {
            val macroAligned = (side == PositionSide.LONG && macroNews.bias == AiMarketBias.BULLISH) ||
                (side == PositionSide.SHORT && macroNews.bias == AiMarketBias.BEARISH)
            if (!macroAligned) {
                rawScale *= 0.90
                briefingNotes += "News:${macroNews.bias.name}"
            }
        }

        val scale = rawScale.coerceIn(0.40, 1.35)
        val noteSuffix = if (briefingNotes.isNotEmpty()) " [${briefingNotes.joinToString(",")}]" else ""
        return AiEntryDecision(
            allow = true,
            riskScale = scale,
            confidence = conf.coerceIn(20, 95),
            reasonVi = "Bias Cache (${entry.bias.name}, ${"%.2f".format(scale)}x)$noteSuffix: ${entry.reasonVi}"
        )
    }

    fun snapshot(): Map<String, AiContextBias> = bySymbol.toMap()

    fun clear() {
        bySymbol.clear()
        blockedSides.clear()
        latestBriefing = null
        newsGateBias = null
    }
}

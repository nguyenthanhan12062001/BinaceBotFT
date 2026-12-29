package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.model.AiContextBias
import com.nexo.binance.core.model.AiEntryDecision
import com.nexo.binance.core.model.AiMarketBias
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AiRiskLevel
import com.nexo.binance.core.model.PositionSide
import java.util.concurrent.ConcurrentHashMap

/**
 * Asynchronous AI Context Bias cache so fast (<15m) candle entries read AI bias in <1ms
 * instead of blocking on a 3.5s Gemini network call inside TradingEngine.
 */
class AiContextBiasCache(private val ttlMs: Long = 30 * 60_000L) {
    private val bySymbol = ConcurrentHashMap<String, AiContextBias>()
    @Volatile private var latestBriefing: com.nexo.binance.core.model.AiMarketBriefing? = null

    fun updateBriefing(briefing: com.nexo.binance.core.model.AiMarketBriefing) {
        latestBriefing = briefing.copy(
            riskBudgetMultiplier = briefing.riskBudgetMultiplier.coerceIn(0.50, 1.25),
            updatedAtMs = briefing.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
        )
    }

    fun currentBriefing(nowMs: Long = System.currentTimeMillis()): com.nexo.binance.core.model.AiMarketBriefing? {
        val b = latestBriefing ?: return null
        return if (nowMs - b.updatedAtMs <= ttlMs) b else null
    }

    fun updateFromNewsGate(status: AiNewsGateStatus, symbols: List<String>) {
        val now = System.currentTimeMillis()
        val riskScale = when (status.riskLevel) {
            AiRiskLevel.HIGH -> 0.55
            AiRiskLevel.ELEVATED -> 0.80
            AiRiskLevel.NORMAL -> 1.05
        }
        val blocked = status.pauseRecommended
        for (sym in symbols) {
            bySymbol[sym.uppercase()] = AiContextBias(
                symbol = sym.uppercase(),
                bias = status.sentiment,
                riskScale = riskScale,
                blocked = blocked,
                reasonVi = status.summaryVi.take(90),
                updatedAtMs = now
            )
        }
    }

    fun updateFromEntryDecision(symbol: String, side: PositionSide, decision: AiEntryDecision) {
        val bias = when {
            !decision.allow && side == PositionSide.LONG -> AiMarketBias.BEARISH
            !decision.allow && side == PositionSide.SHORT -> AiMarketBias.BULLISH
            decision.allow && side == PositionSide.LONG -> AiMarketBias.BULLISH
            decision.allow && side == PositionSide.SHORT -> AiMarketBias.BEARISH
            else -> AiMarketBias.NEUTRAL
        }
        bySymbol[symbol.uppercase()] = AiContextBias(
            symbol = symbol.uppercase(),
            bias = bias,
            riskScale = decision.riskScale.coerceIn(0.40, 1.35),
            blocked = false,
            reasonVi = decision.reasonVi.take(90),
            updatedAtMs = System.currentTimeMillis()
        )
    }

    fun readInstantDecision(
        symbol: String,
        side: PositionSide,
        fallbackRiskScaleOnStale: Double? = null,
        nowMs: Long = System.currentTimeMillis()
    ): AiEntryDecision? {
        val briefing = currentBriefing(nowMs)
        val briefMult = briefing?.riskBudgetMultiplier ?: 1.0
        val entry = bySymbol[symbol.uppercase()] ?: return fallbackRiskScaleOnStale?.let { staleScale ->
            val clamped = (staleScale * briefMult).coerceIn(0.40, 1.35)
            AiEntryDecision(
                allow = true,
                riskScale = clamped,
                confidence = 50,
                reasonVi = "Chưa có AI Bias tươi — điều chỉnh ${"%.2f".format(clamped)}x"
            )
        }
        if (nowMs - entry.updatedAtMs > ttlMs) {
            return fallbackRiskScaleOnStale?.let { staleScale ->
                val clamped = (staleScale * briefMult).coerceIn(0.40, 1.35)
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
        val rawScale = if (entry.bias == AiMarketBias.NEUTRAL) clampedBase
        else if (aligned) (clampedBase * briefMult)
        else (clampedBase * 0.75 * briefMult)
        val scale = rawScale.coerceIn(0.40, 1.35)
        return AiEntryDecision(
            allow = true,
            riskScale = scale,
            confidence = if (aligned) 76 else 58,
            reasonVi = "Bias Cache (${entry.bias.name}, ${"%.2f".format(scale)}x): ${entry.reasonVi}"
        )
    }

    fun snapshot(): Map<String, AiContextBias> = bySymbol.toMap()
}

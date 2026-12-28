package com.nexo.binance.core.model

enum class AiRiskLevel {
    NORMAL,
    ELEVATED,
    HIGH;

    companion object {
        fun fromRaw(raw: String): AiRiskLevel = when (raw.trim().uppercase()) {
            "HIGH", "CRITICAL" -> HIGH
            "ELEVATED", "MEDIUM", "WARN" -> ELEVATED
            else -> NORMAL
        }
    }
}

enum class AiMarketBias {
    BULLISH,
    BEARISH,
    NEUTRAL;

    companion object {
        fun fromRaw(raw: String): AiMarketBias = when (raw.trim().uppercase()) {
            "BULLISH", "LONG", "UP" -> BULLISH
            "BEARISH", "SHORT", "DOWN" -> BEARISH
            else -> NEUTRAL
        }
    }
}

data class NewsHeadline(
    val title: String,
    val source: String,
    val summary: String = "",
    val publishedAt: String = "",
    val publishedAtMs: Long = 0L,
    val ageTag: String = ""
)

data class AiNewsGateStatus(
    val riskLevel: AiRiskLevel = AiRiskLevel.NORMAL,
    val sentiment: AiMarketBias = AiMarketBias.NEUTRAL,
    val pauseRecommended: Boolean = false,
    val summaryVi: String = "",
    val reasonsVi: List<String> = emptyList(),
    val sourceCount: Int = 0,
    val macroCount: Int = 0,
    val headlines: List<NewsHeadline> = emptyList(),
    val updatedAtMs: Long = 0L
)

data class AiChartAnalysis(
    val symbol: String,
    val bias: AiMarketBias = AiMarketBias.NEUTRAL,
    val confidence: Int = 50,
    val summaryVi: String = "",
    val keyLevelsVi: String = "",
    val newsImpactVi: String = "",
    val riskNoteVi: String = "",
    val headlines: List<NewsHeadline> = emptyList(),
    val sourceCount: Int = 0,
    val macroCount: Int = 0,
    val generatedAtMs: Long = 0L
)

data class AiBacktestAdvice(
    val summaryVi: String = "",
    val overfittingWarningVi: String = "",
    val suggestedActionVi: String = "",
    val recommendedCandidateIndex: Int? = null,
    val generatedAtMs: Long = 0L
)

data class GeminiModelOption(
    val id: String,
    val displayName: String,
    val description: String = ""
)

data class AiEntryDecision(
    val allow: Boolean = true,
    val riskScale: Double = 1.0,
    val confidence: Int = 50,
    val reasonVi: String = ""
)

enum class AiWatchAction {
    HOLD,
    MOVE_BE,
    TIGHTEN_TRAIL,
    CLOSE_EARLY;

    companion object {
        fun fromRaw(raw: String): AiWatchAction = when (raw.trim().uppercase()) {
            "MOVE_BE", "BREAKEVEN", "BE" -> MOVE_BE
            "TIGHTEN_TRAIL", "TIGHTEN", "TRAIL" -> TIGHTEN_TRAIL
            "CLOSE_EARLY", "CLOSE", "EXIT" -> CLOSE_EARLY
            else -> HOLD
        }
    }
}

data class AiPositionWatchAdvice(
    val slotKey: String,
    val action: AiWatchAction = AiWatchAction.HOLD,
    val confidence: Int = 50,
    val reasonVi: String = ""
)

data class AiRegimeProposal(
    val regimeLabel: String = "",
    val targetInterval: String = "5m",
    val targetStrategies: Set<StrategyId> = emptySet(),
    val useMakerFee: Boolean = true,
    val reasonVi: String = "",
    val verifiedPf: Double? = null,
    val verifiedTrades: Int = 0,
    val applied: Boolean = false,
    val generatedAtMs: Long = 0L
)

data class AiPostTradeAudit(
    val summaryVi: String = "",
    val rootCauseVi: String = "",
    val recommendationVi: String = "",
    val suggestedInterval: String? = null,
    val suggestedStrategies: Set<StrategyId>? = null,
    val suggestedMaker: Boolean? = null,
    val learnedRuleVi: String? = null,
    val learnedRuleScope: String? = null,
    val generatedAtMs: Long = 0L
)

data class AiMemoryLesson(
    val id: Long = 0L,
    val category: String = "LESSON",
    val symbol: String = "ALL",
    val strategyTag: String = "ALL",
    val lessonVi: String = "",
    val confidence: Int = 65,
    val hitCount: Int = 1,
    val updatedAtMs: Long = 0L
)

data class SmartScanPick(
    val symbol: String,
    val score: Double,
    val atrPct: Double,
    val adx: Double,
    val reason: String
)


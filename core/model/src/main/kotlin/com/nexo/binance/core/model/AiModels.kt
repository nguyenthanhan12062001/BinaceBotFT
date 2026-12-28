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
    val publishedAt: String = ""
)

data class AiNewsGateStatus(
    val riskLevel: AiRiskLevel = AiRiskLevel.NORMAL,
    val sentiment: AiMarketBias = AiMarketBias.NEUTRAL,
    val pauseRecommended: Boolean = false,
    val summaryVi: String = "",
    val reasonsVi: List<String> = emptyList(),
    val sourceCount: Int = 0,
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

package com.nexo.binance.core.model

enum class AiPersona(val id: String, val labelVi: String, val instructionVi: String) {
    CONSERVATIVE("conservative", "Thận trọng", "Ưu tiên bảo toàn vốn tuyệt đối, chỉ duyệt setup xác suất cao, giảm size khi thị trường nhiễu."),
    BALANCED("balanced", "Cân bằng", "Cân bằng giữa bảo toàn vốn và nắm bắt sóng rõ ràng; giữ kỷ luật R:R >= 1.5."),
    AGGRESSIVE("aggressive", "Săn sóng", "Ưu tiên bắt sóng lớn có ADX/volume mạnh, cho phép giữ Runner dài hơn khi xu hướng thuận lợi.");

    companion object {
        fun fromId(id: String): AiPersona = entries.firstOrNull { it.id.equals(id, true) } ?: BALANCED
    }
}

enum class AiBubbleFilter(val id: String, val labelVi: String) {
    ALL("all", "Tất cả"),
    TRADES_ALERTS("trades", "Chỉ kèo & Cảnh báo"),
    OFF("off", "Tắt bong bóng");

    companion object {
        fun fromId(id: String): AiBubbleFilter = entries.firstOrNull { it.id.equals(id, true) } ?: TRADES_ALERTS
    }
}

enum class AiFallbackProvider(val id: String, val label: String, val defaultEndpoint: String, val defaultModel: String) {
    NONE("none", "Không dùng", "", ""),
    GROQ("groq", "Groq", "https://api.groq.com/openai/v1/chat/completions", "llama-3.3-70b-versatile"),
    OPENROUTER("openrouter", "OpenRouter", "https://openrouter.ai/api/v1/chat/completions", "meta-llama/llama-3.3-70b-instruct:free"),
    DEEPSEEK("deepseek", "DeepSeek", "https://api.deepseek.com/v1/chat/completions", "deepseek-chat");

    companion object {
        fun fromId(id: String): AiFallbackProvider = entries.firstOrNull { it.id.equals(id, true) } ?: NONE
    }
}

data class AiCustomRule(
    val id: String,
    val textVi: String,
    val enabled: Boolean = true
)

data class AiContextBias(
    val symbol: String,
    val bias: AiMarketBias = AiMarketBias.NEUTRAL,
    val riskScale: Double = 1.0,
    val blocked: Boolean = false,
    val reasonVi: String = "",
    val updatedAtMs: Long = 0L
)

enum class AiApprovalSource(val tag: String) {
    WATCH("AI-WATCH"),
    TUNER("AI-TUNER"),
    NEWS("AI-NEWS")
}

data class AiPendingApproval(
    val id: String,
    val source: AiApprovalSource,
    val titleVi: String,
    val symbolSideLabel: String,
    val actionLabelVi: String,
    val reasonVi: String,
    val confidence: Int,
    val createdAtMs: Long,
    val ttlMs: Long = 90_000L,
    val watchAdvice: AiPositionWatchAdvice? = null,
    val regimeProposal: AiRegimeProposal? = null,
    val pauseTrading: Boolean = false
) {
    fun remainingFraction(nowMs: Long): Float {
        val elapsed = (nowMs - createdAtMs).coerceAtLeast(0L)
        return (1f - elapsed.toFloat() / ttlMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
    }

    fun isExpired(nowMs: Long): Boolean = nowMs - createdAtMs >= ttlMs
}

data class AiVirtualOutcome(
    val id: String,
    val symbol: String,
    val side: PositionSide,
    val strategy: StrategyId,
    val entryPrice: Double,
    val slPrice: Double,
    val tpPrice: Double,
    val estRiskUsdt: Double,
    val estRewardUsdt: Double,
    val createdAtMs: Long,
    val resolved: Boolean = false,
    val hitTp: Boolean? = null,
    val resolvedAtMs: Long = 0L,
    val feeCostUsdt: Double = 0.0
)

data class AiScorecardSnapshot(
    val totalEvaluated: Int = 0,
    val blockedCount: Int = 0,
    val savedCount: Int = 0,
    val missedCount: Int = 0,
    val pendingCount: Int = 0,
    val savedUsdt: Double = 0.0,
    val missedUsdt: Double = 0.0,
    val netValueAddedUsdt: Double = 0.0,
    val blockedWinRatePct: Double = 0.0,
    val overBlockingWarning: Boolean = false
)

data class AiChatMessage(
    val id: Long,
    val isUser: Boolean,
    val text: String,
    val timestampMs: Long,
    val providerTag: String = ""
)

data class AiOverlayPreferences(
    val bubbleFilter: AiBubbleFilter = AiBubbleFilter.TRADES_ALERTS,
    val showTelemetryPill: Boolean = true,
    val persona: AiPersona = AiPersona.BALANCED,
    val coPilotMode: Boolean = false,
    val asyncBiasEnabled: Boolean = true,
    val fallbackProvider: AiFallbackProvider = AiFallbackProvider.NONE,
    val fallbackModel: String = "",
    val webhookEnabled: Boolean = false,
    val webhookPort: Int = 8788,
    val chasingLimitEnabled: Boolean = true,
    val scaledExitEnabled: Boolean = false,
    val twapSlices: Int = 1,
    val equityCurveTradingEnabled: Boolean = true,
    val realCorrelationEnabled: Boolean = true,
    val liqGuardEnabled: Boolean = true
)

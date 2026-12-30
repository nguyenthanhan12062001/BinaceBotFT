package com.nexo.binance.feature.settings.api

import com.nexo.binance.core.model.AiOverlayMode
import com.nexo.binance.core.model.AppLanguage
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotIntelligenceMode
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.BotScenarioPreset
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.GeminiModelOption
import com.nexo.binance.core.model.StrategyId

object SettingsRoute {
    const val ROUTE = "settings"
}

enum class SettingsTab {
    GENERAL,
    STRATEGY,
    RISK_AI,
    API_SAFETY
}

enum class BotToggle {
    FULL_AUTO_MANAGE,
    DANGER_MARKET,
    BREAKEVEN,
    PARTIAL_TP,
    TRAILING_STOP,
    TIME_STOP,
    STRICT_FILTERS,
    TREND_PULLBACK,
    REQUIRE_CONSENSUS,
    BTC_MACRO,
    SESSION_FILTER,
    SMART_SCANNER,
    REGIME_ROUTING,
    POST_ONLY_MAKER,
    MARKET_FALLBACK_TIMEOUT,
    MAKER_TP,
    ORDERFLOW_FILTER,
    RS_FUNDING_GUARD,
    RUNNER_MODE,
    FREE_ROLL_RISK,
    BIOMETRIC_LOCK,
    AI_NEWS_GATE,
    AI_PRE_ENTRY,
    AI_FAIL_OPEN,
    AI_WATCHER,
    AI_AUTO_TUNER,
    AI_COACH,
    AI_AUTO_FALLBACK_PURE,
    AI_SHADOW,
    PAPER_WICK_SIM,
    USE_DEMO_TESTNET,
    BASIC_SETTINGS_MODE,
    SKIP_IF_SL_EXCEEDS_CAP,
    ANTI_CROWD_MODE,
    SMART_MONEY_MODE,
    BTC_BETA_MODE,
    SESSION_PLAYBOOK,
    CROWD_PAIN_SIGNALS,
    EARLY_THESIS_DECAY,
    PYRAMIDING,
    BANDIT_WEIGHTING,
    BTC_LEAD_LAG,
    OBI_FILTER,
    MEAN_TARGET_EXIT,
    TIME_DECAY_ROI,
    LEADER_ROTATION,
    SMART_LADDER,
    INTRABAR_ENTRY
}

data class SettingsUiState(
    val selectedTab: SettingsTab = SettingsTab.GENERAL,
    val language: AppLanguage = AppLanguage.SYSTEM,
    val config: BotConfig = BotConfig(),
    val symbolsText: String = "BTCUSDT,ETHUSDT",
    val maxOpenRiskText: String = "0.50",
    val maxMarginText: String = "20.0",
    val riskPerTradeText: String = "0.10",
    val dailyLossText: String = "1.00",
    val maxDdText: String = "6.00",
    val paperBalanceText: String = "2000",
    val apiKey: String = "",
    val apiSecret: String = "",
    val telegramToken: String = "",
    val telegramChatId: String = "",
    val geminiApiKey: String = "",
    val geminiModels: List<GeminiModelOption> = emptyList(),
    val isLoadingModels: Boolean = false,
    val statusMessage: String? = null,
    val statusIsError: Boolean = false,
    val showLiveDialog: Boolean = false,
    val showResetBaselineDialog: Boolean = false,
    val showResetLossStreakDialog: Boolean = false,
    val showResetPaperDialog: Boolean = false,
    val showClearAiMemoryDialog: Boolean = false,
    val pendingPresetPreview: BotScenarioPreset? = null,
    val hasPreviousPresetConfig: Boolean = false,
    val haltReason: String? = null,
    val cachedFiltersCount: Int = 0
)

sealed interface SettingsUiEvent {
    data class SelectTab(val tab: SettingsTab) : SettingsUiEvent
    data class SetLanguage(val language: AppLanguage) : SettingsUiEvent
    data class RequestMode(val mode: BotMode) : SettingsUiEvent
    data object DismissLiveDialog : SettingsUiEvent
    data object ConfirmLiveMode : SettingsUiEvent
    data class ApplyScenarioPreset(val preset: BotScenarioPreset) : SettingsUiEvent
    data object DismissPresetPreview : SettingsUiEvent
    data object ConfirmPresetPreview : SettingsUiEvent
    data object RestorePreviousPreset : SettingsUiEvent
    data class UpdateSymbols(val raw: String) : SettingsUiEvent
    data class SelectInterval(val interval: String) : SettingsUiEvent
    data class ToggleStrategy(val strategy: StrategyId) : SettingsUiEvent
    data class SelectLeverage(val leverage: Int) : SettingsUiEvent
    data class SetEntryOrderType(val orderType: EntryOrderType) : SettingsUiEvent
    data class SetIntelligenceMode(val mode: BotIntelligenceMode) : SettingsUiEvent
    data class SetAiOverlayMode(val mode: AiOverlayMode) : SettingsUiEvent
    data class ToggleSetting(val toggle: BotToggle, val enabled: Boolean) : SettingsUiEvent
    data class UpdateRiskFields(
        val maxOpenRisk: String,
        val maxMargin: String,
        val riskPerTrade: String,
        val dailyLoss: String,
        val maxDd: String,
        val paperBalance: String
    ) : SettingsUiEvent
    data class UpdateAdvancedRules(
        val minAtrPct: String,
        val maxAtrPct: String,
        val maxSlPct: String,
        val maxMarginFractionPct: String,
        val maxSameSide: String,
        val correlationPenalty: String,
        val hardMarginCapUsdt: String,
        val slAtrOverride: String,
        val rrOverride: String
    ) : SettingsUiEvent
    data class SaveCredentials(
        val apiKey: String,
        val apiSecret: String,
        val telegramToken: String,
        val telegramChatId: String,
        val geminiApiKey: String
    ) : SettingsUiEvent
    data class SelectGeminiModel(val modelId: String) : SettingsUiEvent
    data class LoadGeminiModels(val apiKeyDraft: String = "") : SettingsUiEvent
    data object TestBinance : SettingsUiEvent
    data object TestTelegram : SettingsUiEvent
    data class TestGemini(val apiKeyDraft: String = "") : SettingsUiEvent
    data object RefreshFilters : SettingsUiEvent
    data object RequestResetBaseline : SettingsUiEvent
    data object DismissResetBaseline : SettingsUiEvent
    data object ConfirmResetBaseline : SettingsUiEvent
    data object RequestResetLossStreak : SettingsUiEvent
    data object DismissResetLossStreak : SettingsUiEvent
    data object ConfirmResetLossStreak : SettingsUiEvent
    data object RequestResetPaper : SettingsUiEvent
    data object DismissResetPaper : SettingsUiEvent
    data object ConfirmResetPaper : SettingsUiEvent
    data object RequestClearAiMemory : SettingsUiEvent
    data object DismissClearAiMemory : SettingsUiEvent
    data object ConfirmClearAiMemory : SettingsUiEvent
    data object ClearHalt : SettingsUiEvent
    data object DismissStatus : SettingsUiEvent
}

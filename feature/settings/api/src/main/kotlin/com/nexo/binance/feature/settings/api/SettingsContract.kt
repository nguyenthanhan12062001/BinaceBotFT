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

data class SettingsUiState(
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
    val showResetPaperDialog: Boolean = false,
    val haltReason: String? = null,
    val cachedFiltersCount: Int = 0
)

sealed interface SettingsUiEvent {
    data class SetLanguage(val language: AppLanguage) : SettingsUiEvent
    data class RequestMode(val mode: BotMode) : SettingsUiEvent
    data object DismissLiveDialog : SettingsUiEvent
    data object ConfirmLiveMode : SettingsUiEvent
    data class UpdateSymbols(val raw: String) : SettingsUiEvent
    data class SelectInterval(val interval: String) : SettingsUiEvent
    data class ToggleStrategy(val strategy: StrategyId) : SettingsUiEvent
    data class SelectLeverage(val leverage: Int) : SettingsUiEvent
    data class SetBreakeven(val enabled: Boolean) : SettingsUiEvent
    data class SetPaperWickSim(val enabled: Boolean) : SettingsUiEvent
    data class SetEntryOrderType(val orderType: EntryOrderType) : SettingsUiEvent
    data class SetPartialTp(val enabled: Boolean) : SettingsUiEvent
    data class SetTrailingStop(val enabled: Boolean) : SettingsUiEvent
    data class SetStrictFilters(val enabled: Boolean) : SettingsUiEvent
    data class SetTrendPullback(val enabled: Boolean) : SettingsUiEvent
    data class SetRequireConsensus(val enabled: Boolean) : SettingsUiEvent
    data class SetBtcMacroFilter(val enabled: Boolean) : SettingsUiEvent
    data class SetTimeStop(val enabled: Boolean) : SettingsUiEvent
    data class SetSessionFilter(val enabled: Boolean) : SettingsUiEvent
    data class SetBiometricLock(val enabled: Boolean) : SettingsUiEvent
    data class SetAiAutoNewsGate(val enabled: Boolean) : SettingsUiEvent
    data class SetAiPreEntryFilter(val enabled: Boolean) : SettingsUiEvent
    data class SetAiPositionWatcher(val enabled: Boolean) : SettingsUiEvent
    data class SetAiAutoTuner(val enabled: Boolean) : SettingsUiEvent
    data class SetAiPostTradeCoach(val enabled: Boolean) : SettingsUiEvent
    data class SetSmartScanner(val enabled: Boolean) : SettingsUiEvent
    data class SetRegimeRouting(val enabled: Boolean) : SettingsUiEvent
    data class SetPostOnlyMaker(val enabled: Boolean) : SettingsUiEvent
    data class SetMarketFallbackOnTimeout(val enabled: Boolean) : SettingsUiEvent
    data class SetIntelligenceMode(val mode: BotIntelligenceMode) : SettingsUiEvent
    data class SetAutoFallbackPure(val enabled: Boolean) : SettingsUiEvent
    data class SetShadowAi(val enabled: Boolean) : SettingsUiEvent
    data class SetAiOverlayMode(val mode: AiOverlayMode) : SettingsUiEvent
    data class SetMakerTp(val enabled: Boolean) : SettingsUiEvent
    data class SetOrderflowFilter(val enabled: Boolean) : SettingsUiEvent
    data class SetRsFundingGuard(val enabled: Boolean) : SettingsUiEvent
    data class SetRunnerMode(val enabled: Boolean) : SettingsUiEvent
    data class SetFreeRollRisk(val enabled: Boolean) : SettingsUiEvent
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
    data class ApplyScenarioPreset(val preset: BotScenarioPreset) : SettingsUiEvent
    data class SetDangerMarketMode(val enabled: Boolean) : SettingsUiEvent
    data class UpdateRiskFields(
        val maxOpenRisk: String,
        val maxMargin: String,
        val riskPerTrade: String,
        val dailyLoss: String,
        val maxDd: String,
        val paperBalance: String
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
    data object RequestResetPaper : SettingsUiEvent
    data object DismissResetPaper : SettingsUiEvent
    data object ConfirmResetPaper : SettingsUiEvent
    data object ClearHalt : SettingsUiEvent
}

package com.nexo.binance.feature.settings.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.BotScenarioPreset
import com.nexo.binance.feature.settings.api.SettingsUiEvent
import com.nexo.binance.feature.settings.api.SettingsUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.math.RoundingMode

class SettingsViewModel(
    private val runtime: BotRuntimeManager
) : ViewModel() {
    private val _state = MutableStateFlow(
        SettingsUiState(
            apiKey = runtime.vault.binanceApiKey,
            apiSecret = runtime.vault.binanceApiSecret,
            telegramToken = runtime.vault.telegramToken,
            telegramChatId = runtime.vault.telegramChatId,
            geminiApiKey = runtime.vault.geminiApiKey,
            geminiModels = runtime.ai.availableModels()
        )
    )
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    init {
        if (runtime.ai.isGeminiConfigured() && !runtime.ai.hasLoadedLiveModels()) {
            viewModelScope.launch {
                runtime.ai.loadSupportedModels().onSuccess { models ->
                    if (models.isNotEmpty()) _state.update { it.copy(geminiModels = models) }
                }
            }
        }
        viewModelScope.launch {
            combine(runtime.languageFlow, runtime.configFlow, runtime.snapshot) { lang, cfg, snap ->
                Triple(lang, cfg, snap)
            }.collect { (lang, cfg, snap) ->
                _state.update { cur ->
                    cur.copy(
                        language = lang,
                        config = cfg,
                        symbolsText = cfg.symbols.joinToString(", "),
                        maxOpenRiskText = cfg.maxOpenRiskPct?.let { pctString(it) }.orEmpty(),
                        maxMarginText = cfg.maxPortfolioMarginPct?.let { pctString(it) }.orEmpty(),
                        riskPerTradeText = pctString(cfg.riskPerTrade),
                        dailyLossText = pctString(cfg.maxDailyLossPct),
                        maxDdText = pctString(cfg.maxDrawdownPct),
                        paperBalanceText = cfg.paperBalance.toPlainString(),
                        haltReason = snap.engineState.haltReason,
                        cachedFiltersCount = snap.cachedFiltersCount
                    )
                }
            }
        }
    }

    private fun pctString(fraction: BigDecimal): String =
        fraction.multiply(DecimalMath.HUNDRED).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    private fun parsePctFraction(raw: String): BigDecimal? {
        val v = raw.trim().toBigDecimalOrNull() ?: return null
        if (v <= BigDecimal.ZERO || v > DecimalMath.HUNDRED) return null
        return v.divide(DecimalMath.HUNDRED, 6, RoundingMode.HALF_UP)
    }

    fun onEvent(event: SettingsUiEvent) {
        when (event) {
            is SettingsUiEvent.SetLanguage -> viewModelScope.launch { runtime.prefs.setLanguage(event.language) }
            is SettingsUiEvent.RequestMode -> {
                if (event.mode == BotMode.LIVE) {
                    _state.update { it.copy(showLiveDialog = true) }
                } else {
                    viewModelScope.launch {
                        runtime.prefs.saveConfig(_state.value.config.copy(mode = event.mode))
                        _state.update { it.copy(statusMessage = "Mode set to ${event.mode.name}", statusIsError = false) }
                    }
                }
            }
            SettingsUiEvent.DismissLiveDialog -> _state.update { it.copy(showLiveDialog = false) }
            SettingsUiEvent.ConfirmLiveMode -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(mode = BotMode.LIVE, liveConfirmed = true))
                _state.update { it.copy(showLiveDialog = false, statusMessage = "LIVE mode activated", statusIsError = false) }
            }
            is SettingsUiEvent.UpdateSymbols -> viewModelScope.launch {
                val parsed = event.raw.split(",").map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct()
                if (parsed.isNotEmpty()) runtime.prefs.saveConfig(_state.value.config.copy(symbols = parsed))
            }
            is SettingsUiEvent.SelectInterval -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(signalInterval = event.interval))
            }
            is SettingsUiEvent.ToggleStrategy -> viewModelScope.launch {
                val next = _state.value.config.activeStrategies.toMutableSet()
                if (!next.add(event.strategy) && next.size > 1) next.remove(event.strategy)
                runtime.prefs.saveConfig(_state.value.config.copy(activeStrategies = next))
            }
            is SettingsUiEvent.SelectLeverage -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(leverage = event.leverage))
            }
            is SettingsUiEvent.SetBreakeven -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(breakevenEnabled = event.enabled))
            }
            is SettingsUiEvent.SetPaperWickSim -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(paperWickSimulation = event.enabled))
            }
            is SettingsUiEvent.SetEntryOrderType -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(entryOrderType = event.orderType))
            }
            is SettingsUiEvent.SetPartialTp -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(partialTpEnabled = event.enabled))
            }
            is SettingsUiEvent.SetTrailingStop -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(trailingStopEnabled = event.enabled))
            }
            is SettingsUiEvent.SetStrictFilters -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(strictEntryFiltersEnabled = event.enabled))
            }
            is SettingsUiEvent.SetTrendPullback -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(trendPullbackEnabled = event.enabled))
            }
            is SettingsUiEvent.SetRequireConsensus -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(requireConsensus = event.enabled))
            }
            is SettingsUiEvent.SetBtcMacroFilter -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(btcMacroFilterEnabled = event.enabled))
            }
            is SettingsUiEvent.SetTimeStop -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(timeStopBars = if (event.enabled) 12 else 0))
            }
            is SettingsUiEvent.SetSessionFilter -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(sessionFilterEnabled = event.enabled))
            }
            is SettingsUiEvent.SetBiometricLock -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(biometricLockEnabled = event.enabled))
            }
            is SettingsUiEvent.SetAiAutoNewsGate -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(aiAutoNewsGateEnabled = event.enabled))
            }
            is SettingsUiEvent.SetAiPreEntryFilter -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(aiPreEntryFilterEnabled = event.enabled))
            }
            is SettingsUiEvent.SetAiPositionWatcher -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(aiPositionWatcherEnabled = event.enabled))
            }
            is SettingsUiEvent.SetAiAutoTuner -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(aiAutoTunerEnabled = event.enabled))
            }
            is SettingsUiEvent.SetAiPostTradeCoach -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(aiPostTradeCoachEnabled = event.enabled))
            }
            is SettingsUiEvent.SetSmartScanner -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(smartScannerEnabled = event.enabled))
            }
            is SettingsUiEvent.SetRegimeRouting -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(regimeRoutingEnabled = event.enabled))
            }
            is SettingsUiEvent.SetPostOnlyMaker -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(postOnlyMakerEnabled = event.enabled))
            }
            is SettingsUiEvent.SetMarketFallbackOnTimeout -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(marketFallbackOnTimeoutEnabled = event.enabled))
            }
            is SettingsUiEvent.SetIntelligenceMode -> viewModelScope.launch {
                runtime.setIntelligenceMode(event.mode)
                _state.update { it.copy(statusMessage = "Đã chuyển chế độ: ${event.mode.labelVi}", statusIsError = false) }
            }
            is SettingsUiEvent.SetAutoFallbackPure -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(autoFallbackToPureOnLimit = event.enabled))
            }
            is SettingsUiEvent.SetShadowAi -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(shadowAiEnabled = event.enabled))
            }
            is SettingsUiEvent.SetAiOverlayMode -> {
                runtime.setAiOverlayMode(event.mode)
                _state.update { it.copy(statusMessage = "Log AI nổi: ${event.mode.labelVi}", statusIsError = false) }
            }
            is SettingsUiEvent.SetMakerTp -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(makerTpEnabled = event.enabled))
            }
            is SettingsUiEvent.SetOrderflowFilter -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(orderflowFilterEnabled = event.enabled))
            }
            is SettingsUiEvent.SetRsFundingGuard -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(rsFundingGuardEnabled = event.enabled))
            }
            is SettingsUiEvent.SetRunnerMode -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(runnerModeEnabled = event.enabled))
            }
            is SettingsUiEvent.SetFreeRollRisk -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(freeRollRiskEnabled = event.enabled))
            }
            is SettingsUiEvent.UpdateAdvancedRules -> viewModelScope.launch {
                val cur = _state.value.config
                val minAtr = event.minAtrPct.trim().toDoubleOrNull()?.div(100.0)?.takeIf { it in 0.0001..0.05 } ?: cur.minAtrPctBase
                val maxAtr = event.maxAtrPct.trim().toDoubleOrNull()?.div(100.0)?.takeIf { it > minAtr && it <= 0.15 } ?: cur.maxAtrPctBase
                val maxSl = event.maxSlPct.trim().toDoubleOrNull()?.div(100.0)?.takeIf { it in 0.002..0.15 } ?: cur.maxSlPct
                val slotMargin = parsePctFraction(event.maxMarginFractionPct) ?: cur.maxMarginFraction
                val sameSide = event.maxSameSide.trim().toIntOrNull()?.coerceIn(1, 5) ?: cur.maxSameSidePositions
                val corr = event.correlationPenalty.trim().toBigDecimalOrNull()?.takeIf { it in BigDecimal("0.1")..BigDecimal.ONE } ?: cur.correlationPenalty
                val hardCap = event.hardMarginCapUsdt.trim().toBigDecimalOrNull()?.takeIf { it >= BigDecimal.ZERO } ?: cur.hardMarginCapUsdt
                val slAtr = event.slAtrOverride.trim().takeIf { it.isNotBlank() }?.toDoubleOrNull()?.takeIf { it in 0.8..8.0 }
                val rr = event.rrOverride.trim().takeIf { it.isNotBlank() }?.toDoubleOrNull()?.takeIf { it in 0.8..6.0 }
                runtime.prefs.saveConfig(
                    cur.copy(
                        minAtrPctBase = minAtr,
                        maxAtrPctBase = maxAtr,
                        maxSlPct = maxSl,
                        maxMarginFraction = slotMargin,
                        maxSameSidePositions = sameSide,
                        correlationPenalty = corr,
                        hardMarginCapUsdt = hardCap,
                        slAtrOverride = slAtr,
                        rrOverride = rr
                    )
                )
                _state.update { it.copy(statusMessage = "Đã lưu luật nâng cao", statusIsError = false) }
            }
            is SettingsUiEvent.ApplyScenarioPreset -> viewModelScope.launch {
                runtime.applyScenarioPreset(event.preset)
                val label = when (event.preset) {
                    BotScenarioPreset.CONSERVATIVE -> "An toàn (Safe)"
                    BotScenarioPreset.ACTIVE_OVERNIGHT -> "Cân bằng (Overnight)"
                    BotScenarioPreset.GROWTH_RUNNER -> "Tăng trưởng (Runner)"
                    BotScenarioPreset.DANGER_HUNTER -> "Biến động mạnh (Danger)"
                    BotScenarioPreset.SCALP_HIGH_WR -> "Lướt sóng Winrate cao"
                }
                _state.update { it.copy(statusMessage = "Applied scenario: $label", statusIsError = false) }
            }
            is SettingsUiEvent.SetDangerMarketMode -> viewModelScope.launch {
                val cur = _state.value.config
                val next = if (event.enabled) {
                    cur.copy(
                        dangerMarketMode = true,
                        maxAtrPctBase = maxOf(cur.maxAtrPctBase, 0.018),
                        maxSlPct = maxOf(cur.maxSlPct, 0.025),
                        maxSpreadPct = maxOf(cur.maxSpreadPct, 0.0018),
                        maxFundingRateAbs = maxOf(cur.maxFundingRateAbs, 0.0012)
                    )
                } else {
                    cur.copy(
                        dangerMarketMode = false,
                        maxAtrPctBase = 0.004,
                        maxSlPct = 0.012,
                        maxSpreadPct = 0.0008,
                        maxFundingRateAbs = 0.0005
                    )
                }
                runtime.prefs.saveConfig(next)
            }
            is SettingsUiEvent.UpdateRiskFields -> viewModelScope.launch {
                val cur = _state.value.config
                val updated = cur.copy(
                    maxOpenRiskPct = if (event.maxOpenRisk.isBlank()) null else parsePctFraction(event.maxOpenRisk) ?: cur.maxOpenRiskPct,
                    maxPortfolioMarginPct = if (event.maxMargin.isBlank()) null else parsePctFraction(event.maxMargin) ?: cur.maxPortfolioMarginPct,
                    riskPerTrade = parsePctFraction(event.riskPerTrade) ?: cur.riskPerTrade,
                    maxDailyLossPct = parsePctFraction(event.dailyLoss) ?: cur.maxDailyLossPct,
                    maxDrawdownPct = parsePctFraction(event.maxDd) ?: cur.maxDrawdownPct,
                    paperBalance = event.paperBalance.trim().toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO } ?: cur.paperBalance
                )
                runtime.prefs.saveConfig(updated)
                _state.update { it.copy(statusMessage = "Risk settings saved", statusIsError = false) }
            }
            is SettingsUiEvent.SaveCredentials -> {
                runtime.vault.binanceApiKey = event.apiKey
                runtime.vault.binanceApiSecret = event.apiSecret
                runtime.vault.telegramToken = event.telegramToken
                runtime.vault.telegramChatId = event.telegramChatId
                runtime.vault.geminiApiKey = event.geminiApiKey
                _state.update {
                    it.copy(
                        apiKey = event.apiKey,
                        apiSecret = event.apiSecret,
                        telegramToken = event.telegramToken,
                        telegramChatId = event.telegramChatId,
                        geminiApiKey = event.geminiApiKey,
                        statusMessage = "Credentials encrypted via Android Keystore",
                        statusIsError = false
                    )
                }
                if (event.geminiApiKey.isNotBlank()) {
                    viewModelScope.launch {
                        runtime.ai.loadSupportedModels().onSuccess { models ->
                            if (models.isNotEmpty()) _state.update { it.copy(geminiModels = models) }
                        }
                    }
                }
            }
            is SettingsUiEvent.SelectGeminiModel -> viewModelScope.launch {
                val label = event.modelId.ifBlank { "Auto" }
                runtime.prefs.saveConfig(_state.value.config.copy(geminiModel = event.modelId))
                _state.update { it.copy(statusMessage = "AI model set to $label", statusIsError = false) }
            }
            is SettingsUiEvent.LoadGeminiModels -> viewModelScope.launch {
                val draft = event.apiKeyDraft.trim()
                if (draft.isNotEmpty() && draft != runtime.vault.geminiApiKey) {
                    runtime.vault.geminiApiKey = draft
                    _state.update { it.copy(geminiApiKey = draft) }
                }
                _state.update { it.copy(isLoadingModels = true) }
                val res = runtime.ai.loadSupportedModels()
                res.onSuccess { models ->
                    val list = models.ifEmpty { runtime.ai.availableModels() }
                    _state.update {
                        it.copy(
                            geminiModels = list,
                            isLoadingModels = false,
                            statusMessage = "Loaded ${models.size} Gemini models",
                            statusIsError = false
                        )
                    }
                }.onFailure { err ->
                    _state.update {
                        it.copy(
                            geminiModels = runtime.ai.availableModels(),
                            isLoadingModels = false,
                            statusMessage = err.message ?: "Failed to load Gemini models",
                            statusIsError = true
                        )
                    }
                }
            }
            SettingsUiEvent.TestBinance -> viewModelScope.launch {
                val res = runtime.testBinanceApi()
                _state.update { it.copy(statusMessage = res.getOrElse { e -> e.message ?: "API test failed" }, statusIsError = res.isFailure) }
            }
            SettingsUiEvent.TestTelegram -> viewModelScope.launch {
                if (!runtime.telegram.isConfigured()) {
                    _state.update { it.copy(statusMessage = "Telegram is optional — add Token & Chat ID to enable alerts", statusIsError = false) }
                    return@launch
                }
                val res = runtime.telegram.sendTestMessage()
                _state.update { it.copy(statusMessage = res.getOrElse { e -> e.message ?: "Telegram test failed" }, statusIsError = res.isFailure) }
            }
            is SettingsUiEvent.TestGemini -> viewModelScope.launch {
                val draft = event.apiKeyDraft.trim()
                if (draft.isNotEmpty() && draft != runtime.vault.geminiApiKey) {
                    runtime.vault.geminiApiKey = draft
                    _state.update { it.copy(geminiApiKey = draft) }
                }
                val res = runtime.ai.testGemini()
                if (res.isSuccess && !runtime.ai.hasLoadedLiveModels()) {
                    runtime.ai.loadSupportedModels().onSuccess { models ->
                        if (models.isNotEmpty()) _state.update { it.copy(geminiModels = models) }
                    }
                }
                _state.update { it.copy(statusMessage = res.getOrElse { e -> e.message ?: "Gemini test failed" }, statusIsError = res.isFailure) }
            }
            SettingsUiEvent.RefreshFilters -> viewModelScope.launch {
                val res = runtime.refreshFilters()
                _state.update {
                    it.copy(
                        statusMessage = res.fold({ n -> "Loaded $n exchange filters" }, { e -> e.message ?: "Filter error" }),
                        statusIsError = res.isFailure
                    )
                }
            }
            SettingsUiEvent.RequestResetBaseline -> _state.update { it.copy(showResetBaselineDialog = true) }
            SettingsUiEvent.DismissResetBaseline -> _state.update { it.copy(showResetBaselineDialog = false) }
            SettingsUiEvent.ConfirmResetBaseline -> viewModelScope.launch {
                _state.update { it.copy(showResetBaselineDialog = false) }
                runtime.resetDailyBaseline()
                _state.update { it.copy(statusMessage = "Day/Peak baseline reset", statusIsError = false) }
            }
            SettingsUiEvent.RequestResetPaper -> _state.update { it.copy(showResetPaperDialog = true) }
            SettingsUiEvent.DismissResetPaper -> _state.update { it.copy(showResetPaperDialog = false) }
            SettingsUiEvent.ConfirmResetPaper -> viewModelScope.launch {
                _state.update { it.copy(showResetPaperDialog = false) }
                val res = runtime.resetPaperAccount()
                _state.update { it.copy(statusMessage = res.fold({ "Paper account reset" }, { e -> e.message ?: "Reset failed" }), statusIsError = res.isFailure) }
            }
            SettingsUiEvent.ClearHalt -> viewModelScope.launch {
                runtime.clearSafetyHalt()
                _state.update { it.copy(statusMessage = "Safety Halt cleared", statusIsError = false) }
            }
        }
    }
}

package com.nexo.binance.feature.settings.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.BotScenarioPreset
import com.nexo.binance.feature.settings.api.BotToggle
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
            combine(runtime.languageFlow, runtime.configFlow, runtime.snapshot, runtime.hasPreviousPresetConfig) { lang, cfg, snap, hasPrev ->
                SettingsCombined(lang, cfg, snap, hasPrev)
            }.collect { (lang, cfg, snap, hasPrev) ->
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
                        hasPreviousPresetConfig = hasPrev,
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
            is SettingsUiEvent.SelectTab -> _state.update { it.copy(selectedTab = event.tab) }
            is SettingsUiEvent.SetLanguage -> viewModelScope.launch { runtime.prefs.setLanguage(event.language) }
            is SettingsUiEvent.RequestMode -> handleModeRequest(event.mode)
            SettingsUiEvent.DismissLiveDialog -> _state.update { it.copy(showLiveDialog = false) }
            SettingsUiEvent.ConfirmLiveMode -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(mode = BotMode.LIVE, liveConfirmed = true))
                setStatus("LIVE mode activated", isError = false, extra = { it.copy(showLiveDialog = false) })
            }
            is SettingsUiEvent.ApplyScenarioPreset -> _state.update { it.copy(pendingPresetPreview = event.preset) }
            SettingsUiEvent.DismissPresetPreview -> _state.update { it.copy(pendingPresetPreview = null) }
            SettingsUiEvent.ConfirmPresetPreview -> {
                val preset = _state.value.pendingPresetPreview ?: return
                _state.update { it.copy(pendingPresetPreview = null) }
                applyPreset(preset)
            }
            SettingsUiEvent.RestorePreviousPreset -> viewModelScope.launch {
                val ok = runtime.restorePreviousPresetConfig()
                setStatus(if (ok) "Đã khôi phục cấu hình trước preset" else "Không có bản lưu trước đó", isError = !ok)
            }
            is SettingsUiEvent.UpdateSymbols -> viewModelScope.launch {
                val parsed = event.raw.split(",").map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct()
                if (parsed.isNotEmpty()) runtime.prefs.saveConfig(_state.value.config.copy(symbols = parsed))
            }
            is SettingsUiEvent.SelectInterval -> viewModelScope.launch {
                val cur = _state.value.config
                val nextPreset = if (cur.signalInterval == event.interval) cur.activeScenarioPreset else null
                runtime.prefs.saveConfig(cur.copy(signalInterval = event.interval, activeScenarioPreset = nextPreset))
            }
            is SettingsUiEvent.ToggleStrategy -> viewModelScope.launch {
                val cur = _state.value.config
                val next = cur.activeStrategies.toMutableSet()
                if (!next.add(event.strategy) && next.size > 1) next.remove(event.strategy)
                runtime.prefs.saveConfig(cur.copy(activeStrategies = next, activeScenarioPreset = null))
            }
            is SettingsUiEvent.SelectLeverage -> viewModelScope.launch {
                val cur = _state.value.config
                val nextPreset = if (cur.leverage == event.leverage) cur.activeScenarioPreset else null
                runtime.prefs.saveConfig(cur.copy(leverage = event.leverage, activeScenarioPreset = nextPreset))
            }
            is SettingsUiEvent.SetEntryOrderType -> viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(entryOrderType = event.orderType, activeScenarioPreset = null))
            }
            is SettingsUiEvent.SetIntelligenceMode -> viewModelScope.launch {
                runtime.setIntelligenceMode(event.mode)
                setStatus("Đã chuyển chế độ: ${event.mode.labelVi}")
            }
            is SettingsUiEvent.SetAiOverlayMode -> {
                runtime.setAiOverlayMode(event.mode)
                setStatus("Log AI nổi: ${event.mode.labelVi}")
            }
            is SettingsUiEvent.ToggleSetting -> handleToggle(event.toggle, event.enabled)
            is SettingsUiEvent.UpdateRiskFields -> saveRiskFields(event)
            is SettingsUiEvent.UpdateAdvancedRules -> saveAdvancedRules(event)
            is SettingsUiEvent.SaveCredentials -> saveCredentials(event)
            is SettingsUiEvent.SelectGeminiModel -> viewModelScope.launch {
                val label = event.modelId.ifBlank { "Auto" }
                runtime.prefs.saveConfig(_state.value.config.copy(geminiModel = event.modelId))
                setStatus("AI model set to $label")
            }
            is SettingsUiEvent.LoadGeminiModels -> loadModels(event.apiKeyDraft)
            SettingsUiEvent.TestBinance -> viewModelScope.launch {
                val res = runtime.testBinanceApi()
                setStatus(res.getOrElse { e -> e.message ?: "API test failed" }, isError = res.isFailure)
            }
            SettingsUiEvent.TestTelegram -> viewModelScope.launch {
                if (!runtime.telegram.isConfigured()) {
                    setStatus("Telegram is optional — add Token & Chat ID to enable alerts")
                    return@launch
                }
                val res = runtime.telegram.sendTestMessage()
                setStatus(res.getOrElse { e -> e.message ?: "Telegram test failed" }, isError = res.isFailure)
            }
            is SettingsUiEvent.TestGemini -> testGemini(event.apiKeyDraft)
            SettingsUiEvent.RefreshFilters -> viewModelScope.launch {
                val res = runtime.refreshFilters()
                setStatus(res.fold({ n -> "Loaded $n exchange filters" }, { e -> e.message ?: "Filter error" }), isError = res.isFailure)
            }
            SettingsUiEvent.RequestResetBaseline -> _state.update { it.copy(showResetBaselineDialog = true) }
            SettingsUiEvent.DismissResetBaseline -> _state.update { it.copy(showResetBaselineDialog = false) }
            SettingsUiEvent.ConfirmResetBaseline -> viewModelScope.launch {
                _state.update { it.copy(showResetBaselineDialog = false) }
                runtime.resetDailyBaseline()
                setStatus("Day/Peak baseline reset")
            }
            SettingsUiEvent.RequestResetLossStreak -> _state.update { it.copy(showResetLossStreakDialog = true) }
            SettingsUiEvent.DismissResetLossStreak -> _state.update { it.copy(showResetLossStreakDialog = false) }
            SettingsUiEvent.ConfirmResetLossStreak -> viewModelScope.launch {
                _state.update { it.copy(showResetLossStreakDialog = false) }
                val res = runtime.resetLossStreak()
                setStatus(res.fold({ "Đã reset chuỗi thua & cooldown" }, { e -> e.message ?: "Reset failed" }), isError = res.isFailure)
            }
            SettingsUiEvent.RequestResetPaper -> _state.update { it.copy(showResetPaperDialog = true) }
            SettingsUiEvent.DismissResetPaper -> _state.update { it.copy(showResetPaperDialog = false) }
            SettingsUiEvent.ConfirmResetPaper -> viewModelScope.launch {
                _state.update { it.copy(showResetPaperDialog = false) }
                val res = runtime.resetPaperAccount()
                setStatus(res.fold({ "Paper account reset" }, { e -> e.message ?: "Reset failed" }), isError = res.isFailure)
            }
            SettingsUiEvent.RequestClearAiMemory -> _state.update { it.copy(showClearAiMemoryDialog = true) }
            SettingsUiEvent.DismissClearAiMemory -> _state.update { it.copy(showClearAiMemoryDialog = false) }
            SettingsUiEvent.ConfirmClearAiMemory -> viewModelScope.launch {
                _state.update { it.copy(showClearAiMemoryDialog = false) }
                runtime.clearAiMemories()
                setStatus("Đã xóa toàn bộ dữ liệu đã học của AI")
            }
            SettingsUiEvent.ClearHalt -> viewModelScope.launch {
                runtime.clearSafetyHalt()
                setStatus("Safety Halt cleared")
            }
            SettingsUiEvent.DismissStatus -> _state.update { it.copy(statusMessage = null) }
        }
    }

    private fun handleModeRequest(mode: BotMode) {
        if (mode == BotMode.LIVE) {
            _state.update { it.copy(showLiveDialog = true) }
        } else {
            viewModelScope.launch {
                runtime.prefs.saveConfig(_state.value.config.copy(mode = mode))
                setStatus("Mode set to ${mode.name}")
            }
        }
    }

    private fun applyPreset(preset: BotScenarioPreset) {
        viewModelScope.launch {
            runtime.applyScenarioPreset(preset)
            val label = when (preset) {
                BotScenarioPreset.AI_AUTO -> "AI Tự quyết (OOS Auto)"
                BotScenarioPreset.CONSERVATIVE -> "An toàn (Safe)"
                BotScenarioPreset.ACTIVE_OVERNIGHT -> "Đêm / Sideway (Smart Overnight)"
                BotScenarioPreset.GROWTH_RUNNER -> "Tăng trưởng (Runner)"
                BotScenarioPreset.DANGER_HUNTER -> "Biến động mạnh (Danger)"
                BotScenarioPreset.SCALP_HIGH_WR -> "Lướt sóng 1m WR"
                BotScenarioPreset.HYPER_SCALP -> "Siêu lướt 5m (Smart Scalp)"
                BotScenarioPreset.SMALL_CAPITAL -> "Vốn nhỏ (Small Capital)"
                BotScenarioPreset.ANTI_CROWD -> "Chống bắt bài (Anti-Crowd)"
                BotScenarioPreset.SMART_MONEY -> "Theo dòng tiền lớn (Smart Money)"
                BotScenarioPreset.BTC_BETA -> "BTC Beta"
                BotScenarioPreset.QUANT_ALPHA -> "Alpha Thích Ứng"
            }
            setStatus("Đã áp dụng: $label")
        }
    }

    private fun handleToggle(toggle: BotToggle, enabled: Boolean) {
        viewModelScope.launch {
            val cur = _state.value.config
            val next = applyToggle(cur, toggle, enabled)
            runtime.prefs.saveConfig(next)
        }
    }

    private fun applyToggle(cur: BotConfig, toggle: BotToggle, on: Boolean): BotConfig = when (toggle) {
        BotToggle.FULL_AUTO_MANAGE -> cur.copy(fullAutoManageEnabled = on)
        BotToggle.BIOMETRIC_LOCK -> cur.copy(biometricLockEnabled = on)
        BotToggle.AI_NEWS_GATE -> cur.copy(aiAutoNewsGateEnabled = on)
        BotToggle.AI_PRE_ENTRY -> cur.copy(aiPreEntryFilterEnabled = on)
        BotToggle.AI_FAIL_OPEN -> cur.copy(aiFailOpenOnError = on)
        BotToggle.AI_WATCHER -> cur.copy(aiPositionWatcherEnabled = on)
        BotToggle.AI_AUTO_TUNER -> cur.copy(aiAutoTunerEnabled = on)
        BotToggle.AI_COACH -> cur.copy(aiPostTradeCoachEnabled = on)
        BotToggle.AI_AUTO_FALLBACK_PURE -> cur.copy(autoFallbackToPureOnLimit = on)
        BotToggle.AI_SHADOW -> cur.copy(shadowAiEnabled = on)
        BotToggle.SMART_SCANNER -> cur.copy(smartScannerEnabled = on)
        BotToggle.PAPER_WICK_SIM -> cur.copy(paperWickSimulation = on)
        BotToggle.USE_DEMO_TESTNET -> cur.copy(useDemoTestnetEndpoint = on)
        BotToggle.BASIC_SETTINGS_MODE -> cur.copy(basicSettingsMode = on)
        BotToggle.SKIP_IF_SL_EXCEEDS_CAP -> cur.copy(skipIfSlExceedsCap = on, activeScenarioPreset = null)
        BotToggle.ANTI_CROWD_MODE -> cur.copy(antiCrowdMode = on)
        BotToggle.SMART_MONEY_MODE -> cur.copy(smartMoneyMode = on)
        BotToggle.BTC_BETA_MODE -> cur.copy(btcBetaMode = on)
        BotToggle.DANGER_MARKET -> if (on) {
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
                activeScenarioPreset = if (cur.activeScenarioPreset == BotScenarioPreset.DANGER_HUNTER) null else cur.activeScenarioPreset
            )
        }
        BotToggle.TIME_STOP -> {
            val defaultBars = when (cur.signalInterval) { "1m" -> 15; "5m" -> 12; else -> 14 }
            cur.copy(timeStopBars = if (on) defaultBars else 0, activeScenarioPreset = null)
        }
        BotToggle.BREAKEVEN -> cur.copy(breakevenEnabled = on, activeScenarioPreset = null)
        BotToggle.PARTIAL_TP -> cur.copy(partialTpEnabled = on, activeScenarioPreset = null)
        BotToggle.TRAILING_STOP -> cur.copy(trailingStopEnabled = on, activeScenarioPreset = null)
        BotToggle.STRICT_FILTERS -> cur.copy(strictEntryFiltersEnabled = on, activeScenarioPreset = null)
        BotToggle.TREND_PULLBACK -> cur.copy(trendPullbackEnabled = on, activeScenarioPreset = null)
        BotToggle.REQUIRE_CONSENSUS -> cur.copy(requireConsensus = on, activeScenarioPreset = null)
        BotToggle.BTC_MACRO -> cur.copy(btcMacroFilterEnabled = on, activeScenarioPreset = null)
        BotToggle.SESSION_FILTER -> cur.copy(sessionFilterEnabled = on, activeScenarioPreset = null)
        BotToggle.REGIME_ROUTING -> cur.copy(regimeRoutingEnabled = on, activeScenarioPreset = null)
        BotToggle.POST_ONLY_MAKER -> cur.copy(postOnlyMakerEnabled = on, activeScenarioPreset = null)
        BotToggle.MARKET_FALLBACK_TIMEOUT -> cur.copy(marketFallbackOnTimeoutEnabled = on, activeScenarioPreset = null)
        BotToggle.MAKER_TP -> cur.copy(makerTpEnabled = on, activeScenarioPreset = null)
        BotToggle.ORDERFLOW_FILTER -> cur.copy(orderflowFilterEnabled = on, activeScenarioPreset = null)
        BotToggle.RS_FUNDING_GUARD -> cur.copy(rsFundingGuardEnabled = on, activeScenarioPreset = null)
        BotToggle.RUNNER_MODE -> cur.copy(runnerModeEnabled = on, activeScenarioPreset = null)
        BotToggle.FREE_ROLL_RISK -> cur.copy(freeRollRiskEnabled = on, activeScenarioPreset = null)
        BotToggle.SESSION_PLAYBOOK -> cur.copy(sessionPlaybookEnabled = on, activeScenarioPreset = null)
        BotToggle.CROWD_PAIN_SIGNALS -> cur.copy(crowdPainSignalsEnabled = on, activeScenarioPreset = null)
        BotToggle.EARLY_THESIS_DECAY -> cur.copy(earlyThesisDecayEnabled = on, activeScenarioPreset = null)
        BotToggle.PYRAMIDING -> cur.copy(pyramidingEnabled = on, activeScenarioPreset = null)
        BotToggle.BANDIT_WEIGHTING -> cur.copy(banditWeightingEnabled = on, activeScenarioPreset = null)
        BotToggle.BTC_LEAD_LAG -> cur.copy(btcLeadLagEnabled = on, activeScenarioPreset = null)
        BotToggle.OBI_FILTER -> cur.copy(obiFilterEnabled = on, activeScenarioPreset = null)
        BotToggle.MEAN_TARGET_EXIT -> cur.copy(meanTargetExitEnabled = on, activeScenarioPreset = null)
        BotToggle.TIME_DECAY_ROI -> cur.copy(timeDecayRoiEnabled = on, activeScenarioPreset = null)
        BotToggle.LEADER_ROTATION -> cur.copy(leaderRotationEnabled = on, activeScenarioPreset = null)
        BotToggle.SMART_LADDER -> cur.copy(smartLadderEnabled = on, activeScenarioPreset = null)
        BotToggle.INTRABAR_ENTRY -> cur.copy(intrabarEntryEnabled = on)
    }

    private fun saveRiskFields(e: SettingsUiEvent.UpdateRiskFields) {
        viewModelScope.launch {
            val cur = _state.value.config
            val updated = cur.copy(
                maxOpenRiskPct = if (e.maxOpenRisk.isBlank()) null else parsePctFraction(e.maxOpenRisk) ?: cur.maxOpenRiskPct,
                maxPortfolioMarginPct = if (e.maxMargin.isBlank()) null else parsePctFraction(e.maxMargin) ?: cur.maxPortfolioMarginPct,
                riskPerTrade = parsePctFraction(e.riskPerTrade) ?: cur.riskPerTrade,
                maxDailyLossPct = parsePctFraction(e.dailyLoss) ?: cur.maxDailyLossPct,
                maxDrawdownPct = parsePctFraction(e.maxDd) ?: cur.maxDrawdownPct,
                paperBalance = e.paperBalance.trim().toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO } ?: cur.paperBalance,
                activeScenarioPreset = null
            )
            runtime.prefs.saveConfig(updated)
            setStatus("Risk settings saved")
        }
    }

    private fun saveAdvancedRules(e: SettingsUiEvent.UpdateAdvancedRules) {
        viewModelScope.launch {
            val cur = _state.value.config
            val minAtr = e.minAtrPct.trim().toDoubleOrNull()?.div(100.0)?.takeIf { it in 0.0001..0.05 } ?: cur.minAtrPctBase
            val maxAtr = e.maxAtrPct.trim().toDoubleOrNull()?.div(100.0)?.takeIf { it > minAtr && it <= 0.15 } ?: cur.maxAtrPctBase
            val maxSl = e.maxSlPct.trim().toDoubleOrNull()?.div(100.0)?.takeIf { it in 0.002..0.15 } ?: cur.maxSlPct
            val slotMargin = parsePctFraction(e.maxMarginFractionPct) ?: cur.maxMarginFraction
            val sameSide = e.maxSameSide.trim().toIntOrNull()?.coerceIn(1, 5) ?: cur.maxSameSidePositions
            val corr = e.correlationPenalty.trim().toBigDecimalOrNull()?.takeIf { it in BigDecimal("0.1")..BigDecimal.ONE } ?: cur.correlationPenalty
            val hardCap = e.hardMarginCapUsdt.trim().toBigDecimalOrNull()?.takeIf { it >= BigDecimal.ZERO } ?: cur.hardMarginCapUsdt
            val slAtr = e.slAtrOverride.trim().takeIf { it.isNotBlank() }?.toDoubleOrNull()?.takeIf { it in 0.8..8.0 }
            val rr = e.rrOverride.trim().takeIf { it.isNotBlank() }?.toDoubleOrNull()?.takeIf { it in 0.8..6.0 }
            runtime.prefs.saveConfig(
                cur.copy(
                    minAtrPctBase = minAtr, maxAtrPctBase = maxAtr, maxSlPct = maxSl,
                    maxMarginFraction = slotMargin, maxSameSidePositions = sameSide,
                    correlationPenalty = corr, hardMarginCapUsdt = hardCap,
                    slAtrOverride = slAtr, rrOverride = rr, activeScenarioPreset = null
                )
            )
            setStatus("Đã lưu luật nâng cao")
        }
    }

    private fun saveCredentials(e: SettingsUiEvent.SaveCredentials) {
        runtime.vault.binanceApiKey = e.apiKey
        runtime.vault.binanceApiSecret = e.apiSecret
        runtime.vault.telegramToken = e.telegramToken
        runtime.vault.telegramChatId = e.telegramChatId
        runtime.vault.geminiApiKey = e.geminiApiKey
        setStatus(
            "Credentials encrypted via Android Keystore",
            extra = { it.copy(apiKey = e.apiKey, apiSecret = e.apiSecret, telegramToken = e.telegramToken, telegramChatId = e.telegramChatId, geminiApiKey = e.geminiApiKey) }
        )
        if (e.geminiApiKey.isNotBlank()) {
            viewModelScope.launch {
                runtime.ai.loadSupportedModels().onSuccess { models ->
                    if (models.isNotEmpty()) _state.update { it.copy(geminiModels = models) }
                }
            }
        }
    }

    private fun loadModels(apiKeyDraft: String) {
        viewModelScope.launch {
            val draft = apiKeyDraft.trim()
            if (draft.isNotEmpty() && draft != runtime.vault.geminiApiKey) {
                runtime.vault.geminiApiKey = draft
                _state.update { it.copy(geminiApiKey = draft) }
            }
            _state.update { it.copy(isLoadingModels = true) }
            runtime.ai.loadSupportedModels().onSuccess { models ->
                setStatus("Loaded ${models.size} Gemini models", extra = { it.copy(geminiModels = models.ifEmpty { runtime.ai.availableModels() }, isLoadingModels = false) })
            }.onFailure { err ->
                setStatus(err.message ?: "Failed to load Gemini models", isError = true, extra = { it.copy(geminiModels = runtime.ai.availableModels(), isLoadingModels = false) })
            }
        }
    }

    private fun testGemini(apiKeyDraft: String) {
        viewModelScope.launch {
            val draft = apiKeyDraft.trim()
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
            setStatus(res.getOrElse { e -> e.message ?: "Gemini test failed" }, isError = res.isFailure)
        }
    }

    private fun setStatus(msg: String, isError: Boolean = false, extra: (SettingsUiState) -> SettingsUiState = { it }) {
        _state.update { extra(it).copy(statusMessage = msg, statusIsError = isError) }
    }
}

private data class SettingsCombined(
    val language: com.nexo.binance.core.model.AppLanguage,
    val config: BotConfig,
    val snapshot: com.nexo.binance.core.data.runtime.LiveRuntimeSnapshot,
    val hasPreviousPreset: Boolean
)

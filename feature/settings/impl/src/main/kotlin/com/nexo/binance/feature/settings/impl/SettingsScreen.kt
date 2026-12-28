package com.nexo.binance.feature.settings.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Balance
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.designsystem.components.ConfirmActionDialog
import com.nexo.binance.core.designsystem.components.LiveConfirmationDialog
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.model.AppLanguage
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.StrategyId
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
            telegramChatId = runtime.vault.telegramChatId
        )
    )
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    init {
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
            is SettingsUiEvent.SetLanguage -> viewModelScope.launch {
                runtime.prefs.setLanguage(event.language)
            }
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
                if (parsed.isNotEmpty()) {
                    runtime.prefs.saveConfig(_state.value.config.copy(symbols = parsed))
                }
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
                _state.update {
                    it.copy(
                        apiKey = event.apiKey,
                        apiSecret = event.apiSecret,
                        telegramToken = event.telegramToken,
                        telegramChatId = event.telegramChatId,
                        statusMessage = "Credentials encrypted via Android Keystore",
                        statusIsError = false
                    )
                }
            }
            SettingsUiEvent.TestBinance -> viewModelScope.launch {
                val res = runtime.testBinanceApi()
                _state.update {
                    it.copy(
                        statusMessage = res.getOrElse { e -> e.message ?: "API test failed" },
                        statusIsError = res.isFailure
                    )
                }
            }
            SettingsUiEvent.TestTelegram -> viewModelScope.launch {
                if (!runtime.telegram.isConfigured()) {
                    _state.update {
                        it.copy(
                            statusMessage = "Telegram is optional — add Token & Chat ID to enable alerts",
                            statusIsError = false
                        )
                    }
                    return@launch
                }
                val res = runtime.telegram.sendTestMessage()
                _state.update {
                    it.copy(
                        statusMessage = res.getOrElse { e -> e.message ?: "Telegram test failed" },
                        statusIsError = res.isFailure
                    )
                }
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
                _state.update {
                    it.copy(
                        statusMessage = res.fold({ "Paper account reset" }, { e -> e.message ?: "Reset failed" }),
                        statusIsError = res.isFailure
                    )
                }
            }
            SettingsUiEvent.ClearHalt -> viewModelScope.launch {
                runtime.clearSafetyHalt()
                _state.update { it.copy(statusMessage = "Safety Halt cleared", statusIsError = false) }
            }
        }
    }
}

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: (() -> Unit)? = null
) {
    val s = LocalBotStrings.current
    val st = viewModel.state.collectAsStateWithLifecycle().value

    var maxOpenDraft by remember(st.maxOpenRiskText) { mutableStateOf(st.maxOpenRiskText) }
    var maxMarginDraft by remember(st.maxMarginText) { mutableStateOf(st.maxMarginText) }
    var riskTradeDraft by remember(st.riskPerTradeText) { mutableStateOf(st.riskPerTradeText) }
    var dailyLossDraft by remember(st.dailyLossText) { mutableStateOf(st.dailyLossText) }
    var maxDdDraft by remember(st.maxDdText) { mutableStateOf(st.maxDdText) }
    var paperBalDraft by remember(st.paperBalanceText) { mutableStateOf(st.paperBalanceText) }
    var symbolsDraft by remember(st.symbolsText) { mutableStateOf(st.symbolsText) }
    var editingSymbols by remember { mutableStateOf(false) }

    var apiKeyDraft by remember(st.apiKey) { mutableStateOf(st.apiKey) }
    var apiSecretDraft by remember(st.apiSecret) { mutableStateOf(st.apiSecret) }
    var tgTokenDraft by remember(st.telegramToken) { mutableStateOf(st.telegramToken) }
    var tgChatDraft by remember(st.telegramChatId) { mutableStateOf(st.telegramChatId) }

    if (st.showLiveDialog) {
        LiveConfirmationDialog(
            onDismiss = { viewModel.onEvent(SettingsUiEvent.DismissLiveDialog) },
            onConfirm = { viewModel.onEvent(SettingsUiEvent.ConfirmLiveMode) }
        )
    }

    if (st.showResetBaselineDialog) {
        ConfirmActionDialog(
            title = s.confirmResetTitle,
            body = s.confirmResetBody,
            confirmText = s.confirm,
            confirmColor = BotColors.Warning,
            onDismiss = { viewModel.onEvent(SettingsUiEvent.DismissResetBaseline) },
            onConfirm = { viewModel.onEvent(SettingsUiEvent.ConfirmResetBaseline) }
        )
    }

    if (st.showResetPaperDialog) {
        ConfirmActionDialog(
            title = s.confirmResetPaperTitle,
            body = s.confirmResetPaperBody,
            confirmText = s.confirm,
            confirmColor = BotColors.Loss,
            onDismiss = { viewModel.onEvent(SettingsUiEvent.DismissResetPaper) },
            onConfirm = { viewModel.onEvent(SettingsUiEvent.ConfirmResetPaper) }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BotColors.Background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Top Header (matches mockup)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = BotColors.Accent
                        )
                    }
                }
                Text(
                    text = s.settingsTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
            }
            Icon(
                imageVector = Icons.Filled.Settings,
                contentDescription = null,
                tint = BotColors.Accent,
                modifier = Modifier.padding(end = 6.dp).size(22.dp)
            )
        }

        st.statusMessage?.let { msg ->
            QuantCard(
                borderColor = if (st.statusIsError) BotColors.Loss else BotColors.Profit,
                containerColor = if (st.statusIsError) BotColors.LossSoft else BotColors.ProfitSoft
            ) {
                Text(msg, fontSize = 12.sp, color = if (st.statusIsError) BotColors.Loss else BotColors.Profit)
            }
        }

        // 1. Language & Appearance
        QuantCard {
            SettingsSectionHeader(Icons.Filled.Palette, BotColors.Accent, s.langAppearance)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsPillButton(
                    label = s.langSystem,
                    selected = st.language == AppLanguage.SYSTEM,
                    accent = BotColors.Accent,
                    leadingIcon = Icons.Filled.Smartphone,
                    testTag = "lang_system",
                    modifier = Modifier.weight(1f)
                ) { viewModel.onEvent(SettingsUiEvent.SetLanguage(AppLanguage.SYSTEM)) }
                SettingsPillButton(
                    label = "VI",
                    selected = st.language == AppLanguage.VI,
                    accent = BotColors.Accent,
                    leadingBadge = "🇻🇳",
                    testTag = "lang_vi",
                    modifier = Modifier.weight(1f)
                ) { viewModel.onEvent(SettingsUiEvent.SetLanguage(AppLanguage.VI)) }
                SettingsPillButton(
                    label = "EN",
                    selected = st.language == AppLanguage.EN,
                    accent = BotColors.Accent,
                    leadingBadge = "🇬🇧",
                    testTag = "lang_en",
                    modifier = Modifier.weight(1f)
                ) { viewModel.onEvent(SettingsUiEvent.SetLanguage(AppLanguage.EN)) }
            }
            Spacer(Modifier.height(8.dp))
            SettingsInlineCheckBadge(s.appliedImmediately, BotColors.Profit)
        }

        // 2. Trading Mode
        QuantCard {
            SettingsSectionHeader(Icons.AutoMirrored.Filled.ShowChart, BotColors.Accent, s.tradingMode)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsPillButton(
                    label = "PAPER",
                    selected = st.config.mode == BotMode.PAPER,
                    accent = BotColors.Accent,
                    leadingIcon = Icons.Filled.School,
                    testTag = "mode_paper",
                    modifier = Modifier.weight(1f)
                ) { viewModel.onEvent(SettingsUiEvent.RequestMode(BotMode.PAPER)) }
                SettingsPillButton(
                    label = "TESTNET",
                    selected = st.config.mode == BotMode.TESTNET,
                    accent = BotColors.Accent,
                    leadingIcon = Icons.Filled.Storage,
                    testTag = "mode_testnet",
                    modifier = Modifier.weight(1f)
                ) { viewModel.onEvent(SettingsUiEvent.RequestMode(BotMode.TESTNET)) }
                SettingsPillButton(
                    label = "LIVE",
                    selected = st.config.mode == BotMode.LIVE,
                    accent = BotColors.Warning,
                    leadingIcon = Icons.Filled.WorkspacePremium,
                    trailingIcon = Icons.Filled.Warning,
                    testTag = "mode_live",
                    modifier = Modifier.weight(1f)
                ) { viewModel.onEvent(SettingsUiEvent.RequestMode(BotMode.LIVE)) }
            }
            Spacer(Modifier.height(10.dp))

            // Symbols row (dropdown presets or custom comma-separated edit)
            SettingsRowFrame(Icons.Filled.Inventory2, BotColors.Accent, s.symbols) {
                if (!editingSymbols) {
                    SettingsDropdownBox(
                        selectedLabel = st.symbolsText,
                        options = listOf(
                            "BTCUSDT, ETHUSDT" to "BTCUSDT, ETHUSDT",
                            "BTCUSDT" to "BTCUSDT",
                            "ETHUSDT" to "ETHUSDT",
                            "BTCUSDT, ETHUSDT, SOLUSDT" to "BTCUSDT, ETHUSDT, SOLUSDT",
                            "__custom__" to "Custom…"
                        ),
                        onSelect = { pick ->
                            if (pick == "__custom__") {
                                editingSymbols = true
                            } else {
                                symbolsDraft = pick
                                viewModel.onEvent(SettingsUiEvent.UpdateSymbols(pick))
                            }
                        }
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SettingsInlineInputRow(
                            icon = Icons.Filled.Inventory2,
                            iconTint = BotColors.Accent,
                            label = "",
                            value = symbolsDraft,
                            placeholder = "BTCUSDT,ETHUSDT"
                        ) { symbolsDraft = it }
                    }
                }
            }
            if (editingSymbols) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Text(
                        text = "Apply Symbols",
                        color = BotColors.Profit,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                editingSymbols = false
                                viewModel.onEvent(SettingsUiEvent.UpdateSymbols(symbolsDraft))
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            // Timeframe Profile row
            val tfMap = listOf("1m" to "1m → 5m", "5m" to "5m → 30m", "15m" to "15m → 1h")
            val activeTfLabel = tfMap.firstOrNull { it.first == st.config.signalInterval }?.second ?: "5m → 30m"
            SettingsRowFrame(Icons.Filled.Schedule, BotColors.Accent, s.timeframeProfile) {
                SettingsDropdownBox(
                    selectedLabel = activeTfLabel,
                    options = tfMap,
                    onSelect = { viewModel.onEvent(SettingsUiEvent.SelectInterval(it)) }
                )
            }

            // Strategies row (compact check pills)
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.Bolt, null, tint = BotColors.Accent, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(10.dp))
                Text(s.strategies, fontSize = 12.sp, color = BotColors.TextPrimary)
            }
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StrategyId.entries.forEach { id ->
                    val shortLabel = when (id) {
                        StrategyId.MEAN_REVERSION -> "Mean Rev"
                        else -> id.displayLabel
                    }
                    StrategyCheckPill(
                        label = shortLabel,
                        active = id in st.config.activeStrategies,
                        onClick = { viewModel.onEvent(SettingsUiEvent.ToggleStrategy(id)) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(Modifier.height(6.dp))
            // Leverage row
            val levOptions = listOf(1, 2, 3, 5, 10).map { it.toString() to "${it}x ISOLATED" }
            SettingsRowFrame(Icons.Filled.Balance, BotColors.Accent, s.leverage) {
                SettingsDropdownBox(
                    selectedLabel = "${st.config.leverage}x ISOLATED",
                    options = levOptions,
                    onSelect = { v -> v.toIntOrNull()?.let { viewModel.onEvent(SettingsUiEvent.SelectLeverage(it)) } }
                )
            }

            SettingsToggleRow(
                icon = Icons.Filled.VerifiedUser,
                iconTint = BotColors.Profit,
                label = s.breakevenToggle,
                checked = st.config.breakevenEnabled
            ) { viewModel.onEvent(SettingsUiEvent.SetBreakeven(it)) }

            SettingsToggleRow(
                icon = Icons.Filled.AutoFixHigh,
                iconTint = BotColors.Profit,
                label = s.paperWickToggle,
                checked = st.config.paperWickSimulation
            ) { viewModel.onEvent(SettingsUiEvent.SetPaperWickSim(it)) }

            SettingsToggleRow(
                icon = Icons.Filled.SwapVert,
                iconTint = BotColors.Accent,
                label = s.makerOrderToggle,
                checked = st.config.entryOrderType == EntryOrderType.LIMIT_MAKER
            ) { checked ->
                viewModel.onEvent(
                    SettingsUiEvent.SetEntryOrderType(
                        if (checked) EntryOrderType.LIMIT_MAKER else EntryOrderType.MARKET
                    )
                )
            }

            SettingsToggleRow(
                icon = Icons.Filled.PieChart,
                iconTint = BotColors.Cyan,
                label = s.partialTpToggle,
                checked = st.config.partialTpEnabled
            ) { viewModel.onEvent(SettingsUiEvent.SetPartialTp(it)) }

            SettingsToggleRow(
                icon = Icons.AutoMirrored.Filled.ShowChart,
                iconTint = BotColors.Warning,
                label = s.trailingStopToggle,
                checked = st.config.trailingStopEnabled
            ) { viewModel.onEvent(SettingsUiEvent.SetTrailingStop(it)) }

            SettingsToggleRow(
                icon = Icons.Filled.Shield,
                iconTint = BotColors.Profit,
                label = s.strictFiltersToggle,
                checked = st.config.strictEntryFiltersEnabled
            ) { viewModel.onEvent(SettingsUiEvent.SetStrictFilters(it)) }

            SettingsToggleRow(
                icon = Icons.AutoMirrored.Filled.ShowChart,
                iconTint = BotColors.Accent,
                label = s.trendPullbackToggle,
                checked = st.config.trendPullbackEnabled
            ) { viewModel.onEvent(SettingsUiEvent.SetTrendPullback(it)) }

            SettingsToggleRow(
                icon = Icons.Filled.Bolt,
                iconTint = BotColors.Purple,
                label = s.consensusToggle,
                checked = st.config.requireConsensus
            ) { viewModel.onEvent(SettingsUiEvent.SetRequireConsensus(it)) }

            SettingsToggleRow(
                icon = Icons.Filled.Balance,
                iconTint = BotColors.Cyan,
                label = s.btcMacroToggle,
                checked = st.config.btcMacroFilterEnabled
            ) { viewModel.onEvent(SettingsUiEvent.SetBtcMacroFilter(it)) }

            SettingsToggleRow(
                icon = Icons.Filled.Schedule,
                iconTint = BotColors.Warning,
                label = s.timeStopToggle,
                checked = st.config.timeStopBars > 0
            ) { viewModel.onEvent(SettingsUiEvent.SetTimeStop(it)) }

            SettingsToggleRow(
                icon = Icons.Filled.CalendarToday,
                iconTint = BotColors.TextSecondary,
                label = s.weekendSkipToggle,
                checked = st.config.sessionFilterEnabled
            ) { viewModel.onEvent(SettingsUiEvent.SetSessionFilter(it)) }
        }

        // 3. Risk & Cooldown (uses % of Equity matching TradingEngine!)
        QuantCard {
            SettingsSectionHeader(Icons.Filled.Shield, BotColors.Accent, s.riskCooldownGroup)
            SettingsStepperRow(
                Icons.Filled.Warning, BotColors.Loss, s.maxOpenRiskPct,
                maxOpenDraft, BigDecimal("0.05"), BigDecimal("0.05"), BigDecimal("5.00")
            ) { maxOpenDraft = it }
            SettingsStepperRow(
                Icons.Filled.PieChart, BotColors.Accent, s.maxMarginPct,
                maxMarginDraft, BigDecimal("1.0"), BigDecimal("1.0"), BigDecimal("100.0")
            ) { maxMarginDraft = it }
            SettingsStepperRow(
                Icons.Filled.SwapVert, BotColors.Profit, s.riskPerTradePct,
                riskTradeDraft, BigDecimal("0.05"), BigDecimal("0.05"), BigDecimal("5.00")
            ) { riskTradeDraft = it }
            SettingsStepperRow(
                Icons.AutoMirrored.Filled.TrendingDown, BotColors.Loss, s.maxDrawdownLimitPct,
                maxDdDraft, BigDecimal("0.50"), BigDecimal("0.50"), BigDecimal("50.0")
            ) { maxDdDraft = it }
            SettingsStepperRow(
                Icons.Filled.CalendarToday, BotColors.Warning, s.dailyLossLimitPct,
                dailyLossDraft, BigDecimal("0.25"), BigDecimal("0.25"), BigDecimal("25.0")
            ) { dailyLossDraft = it }
            SettingsStepperRow(
                Icons.Filled.AccountBalanceWallet, BotColors.Accent, s.paperBalanceUsdt,
                paperBalDraft, BigDecimal("100"), BigDecimal("50"), BigDecimal("1000000")
            ) { paperBalDraft = it }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    viewModel.onEvent(
                        SettingsUiEvent.UpdateRiskFields(
                            maxOpenDraft, maxMarginDraft, riskTradeDraft, dailyLossDraft, maxDdDraft, paperBalDraft
                        )
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BotColors.Accent)
            ) {
                Icon(Icons.Filled.Save, null, tint = BotColors.Background, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(s.saveRiskRules, color = BotColors.Background, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }

        // 4. API & Security (+ Optional Telegram)
        QuantCard {
            SettingsSectionHeader(Icons.Filled.Lock, BotColors.Profit, s.apiSecurityGroup)
            SettingsInlineInputRow(Icons.Filled.Key, BotColors.Profit, s.apiKey, apiKeyDraft, "••••••", isSecret = true) {
                apiKeyDraft = it
            }
            SettingsInlineInputRow(Icons.Filled.Lock, BotColors.Profit, s.apiSecret, apiSecretDraft, "••••••", isSecret = true) {
                apiSecretDraft = it
            }
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                SettingsInlineCheckBadge(s.encryptedKeystore, BotColors.Profit)
            }

            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = BotColors.Border)
            Spacer(Modifier.height(8.dp))

            // Optional Telegram sub-section
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Telegram", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = BotColors.TextSecondary)
                StatusPill(s.optionalLabel, BotColors.TextSecondary)
            }
            Text(s.telegramOptionalHint, fontSize = 10.sp, color = BotColors.TextMuted)
            Spacer(Modifier.height(4.dp))
            SettingsInlineInputRow(
                Icons.AutoMirrored.Filled.Send, BotColors.Accent, s.telegramToken, tgTokenDraft, s.optionalLabel, isSecret = true
            ) { tgTokenDraft = it }
            SettingsInlineInputRow(
                Icons.Filled.ChatBubbleOutline, BotColors.Accent, s.telegramChatId, tgChatDraft, s.optionalLabel, isSecret = false
            ) { tgChatDraft = it }

            SettingsToggleRow(
                icon = Icons.Filled.Fingerprint,
                iconTint = BotColors.Accent,
                label = s.biometricLock,
                checked = st.config.biometricLockEnabled
            ) { viewModel.onEvent(SettingsUiEvent.SetBiometricLock(it)) }

            Spacer(Modifier.height(6.dp))
            Button(
                onClick = {
                    viewModel.onEvent(SettingsUiEvent.SaveCredentials(apiKeyDraft, apiSecretDraft, tgTokenDraft, tgChatDraft))
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BotColors.Profit)
            ) {
                Icon(Icons.Filled.Lock, null, tint = BotColors.Background, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(s.saveCredentials, color = BotColors.Background, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SettingsOutlinePillAction(
                    label = s.testBinance,
                    icon = Icons.Filled.Science,
                    color = BotColors.Accent,
                    modifier = Modifier.weight(1f)
                ) { viewModel.onEvent(SettingsUiEvent.TestBinance) }
                SettingsOutlinePillAction(
                    label = s.testTelegram,
                    icon = Icons.AutoMirrored.Filled.Send,
                    color = BotColors.Accent,
                    enabled = tgTokenDraft.isNotBlank() && tgChatDraft.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) { viewModel.onEvent(SettingsUiEvent.TestTelegram) }
                SettingsOutlinePillAction(
                    label = s.refreshFilters,
                    icon = Icons.Filled.Refresh,
                    color = BotColors.Profit,
                    modifier = Modifier.weight(1f)
                ) { viewModel.onEvent(SettingsUiEvent.RefreshFilters) }
            }
        }

        // 5. Safety Actions
        QuantCard(borderColor = BotColors.Loss.copy(alpha = 0.70f)) {
            SettingsSectionHeader(Icons.Filled.Warning, BotColors.Loss, s.safetyActions)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsOutlinePillAction(
                    label = s.resetBaseline,
                    icon = Icons.Filled.Refresh,
                    color = BotColors.Warning,
                    modifier = Modifier.weight(1f)
                ) { viewModel.onEvent(SettingsUiEvent.RequestResetBaseline) }
                SettingsOutlinePillAction(
                    label = s.clearSafetyHalt,
                    icon = Icons.Filled.DeleteOutline,
                    color = BotColors.Loss,
                    modifier = Modifier.weight(1f)
                ) { viewModel.onEvent(SettingsUiEvent.ClearHalt) }
            }
            Spacer(Modifier.height(8.dp))
            SettingsOutlinePillAction(
                label = s.resetPaperAccount,
                icon = Icons.Filled.AccountBalanceWallet,
                color = BotColors.Accent,
                enabled = st.config.mode == BotMode.PAPER,
                modifier = Modifier.fillMaxWidth()
            ) { viewModel.onEvent(SettingsUiEvent.RequestResetPaper) }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp, bottom = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SettingsInlineCheckBadge(s.savedAuto, BotColors.Profit)
        }
    }
}

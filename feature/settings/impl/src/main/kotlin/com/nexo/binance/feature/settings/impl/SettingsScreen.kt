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
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Balance
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WorkspacePremium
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.binance.core.designsystem.components.ConfirmActionDialog
import com.nexo.binance.core.designsystem.components.LiveConfirmationDialog
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.model.AppLanguage
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.BotScenarioPreset
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.feature.settings.api.SettingsUiEvent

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
    var geminiKeyDraft by remember(st.geminiApiKey) { mutableStateOf(st.geminiApiKey) }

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
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = BotColors.Accent)
                    }
                }
                Text(s.settingsTitle, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
            Icon(Icons.Filled.Settings, contentDescription = null, tint = BotColors.Accent, modifier = Modifier.padding(end = 6.dp).size(22.dp))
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
                SettingsPillButton(s.langSystem, st.language == AppLanguage.SYSTEM, BotColors.Accent, Modifier.weight(1f), leadingIcon = Icons.Filled.Smartphone, testTag = "lang_system") {
                    viewModel.onEvent(SettingsUiEvent.SetLanguage(AppLanguage.SYSTEM))
                }
                SettingsPillButton("VI", st.language == AppLanguage.VI, BotColors.Accent, Modifier.weight(1f), leadingBadge = "🇻🇳", testTag = "lang_vi") {
                    viewModel.onEvent(SettingsUiEvent.SetLanguage(AppLanguage.VI))
                }
                SettingsPillButton("EN", st.language == AppLanguage.EN, BotColors.Accent, Modifier.weight(1f), leadingBadge = "🇬🇧", testTag = "lang_en") {
                    viewModel.onEvent(SettingsUiEvent.SetLanguage(AppLanguage.EN))
                }
            }
            Spacer(Modifier.height(8.dp))
            SettingsInlineCheckBadge(s.appliedImmediately, BotColors.Profit)
        }

        // 2. Trading Mode & Strategy Toggles
        QuantCard {
            SettingsSectionHeader(Icons.AutoMirrored.Filled.ShowChart, BotColors.Accent, s.tradingMode)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsPillButton("PAPER", st.config.mode == BotMode.PAPER, BotColors.Accent, Modifier.weight(1f), leadingIcon = Icons.Filled.School, testTag = "mode_paper") {
                    viewModel.onEvent(SettingsUiEvent.RequestMode(BotMode.PAPER))
                }
                SettingsPillButton("TESTNET", st.config.mode == BotMode.TESTNET, BotColors.Accent, Modifier.weight(1f), leadingIcon = Icons.Filled.Storage, testTag = "mode_testnet") {
                    viewModel.onEvent(SettingsUiEvent.RequestMode(BotMode.TESTNET))
                }
                SettingsPillButton("LIVE", st.config.mode == BotMode.LIVE, BotColors.Warning, Modifier.weight(1f), leadingIcon = Icons.Filled.WorkspacePremium, trailingIcon = Icons.Filled.Warning, testTag = "mode_live") {
                    viewModel.onEvent(SettingsUiEvent.RequestMode(BotMode.LIVE))
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(s.scenarioPresetsTitle, fontSize = 11.sp, color = BotColors.TextSecondary)
            Spacer(Modifier.height(6.dp))
            val cfg = st.config
            val activePreset = when {
                cfg.dangerMarketMode -> BotScenarioPreset.DANGER_HUNTER
                cfg.signalInterval == "5m" && !cfg.runnerModeEnabled && cfg.partialTpR <= 0.90 && (cfg.rrOverride ?: 1.6) <= 1.35 -> BotScenarioPreset.SCALP_HIGH_WR
                cfg.runnerModeEnabled && cfg.freeRollRiskEnabled -> BotScenarioPreset.GROWTH_RUNNER
                !cfg.strictEntryFiltersEnabled && cfg.activeStrategies.size >= 5 -> BotScenarioPreset.ACTIVE_OVERNIGHT
                cfg.strictEntryFiltersEnabled && cfg.btcMacroFilterEnabled -> BotScenarioPreset.CONSERVATIVE
                else -> null
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SettingsPillButton(
                    s.presetScalpHighWr,
                    activePreset == BotScenarioPreset.SCALP_HIGH_WR,
                    BotColors.Profit,
                    Modifier.fillMaxWidth(),
                    leadingIcon = Icons.Filled.Bolt,
                    testTag = "preset_scalp_high_wr"
                ) {
                    viewModel.onEvent(SettingsUiEvent.ApplyScenarioPreset(BotScenarioPreset.SCALP_HIGH_WR))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SettingsPillButton(s.presetConservative, activePreset == BotScenarioPreset.CONSERVATIVE, BotColors.Profit, Modifier.weight(1f), leadingIcon = Icons.Filled.Shield, testTag = "preset_conservative") {
                        viewModel.onEvent(SettingsUiEvent.ApplyScenarioPreset(BotScenarioPreset.CONSERVATIVE))
                    }
                    SettingsPillButton(s.presetOvernight, activePreset == BotScenarioPreset.ACTIVE_OVERNIGHT, BotColors.Cyan, Modifier.weight(1f), leadingIcon = Icons.Filled.Schedule, testTag = "preset_overnight") {
                        viewModel.onEvent(SettingsUiEvent.ApplyScenarioPreset(BotScenarioPreset.ACTIVE_OVERNIGHT))
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SettingsPillButton(
                        if (s.isVi) "Tăng trưởng (Runner)" else "Growth Runner",
                        activePreset == BotScenarioPreset.GROWTH_RUNNER,
                        BotColors.Purple,
                        Modifier.weight(1f),
                        leadingIcon = Icons.Filled.Bolt,
                        testTag = "preset_growth_runner"
                    ) {
                        viewModel.onEvent(SettingsUiEvent.ApplyScenarioPreset(BotScenarioPreset.GROWTH_RUNNER))
                    }
                    SettingsPillButton(s.presetDanger, activePreset == BotScenarioPreset.DANGER_HUNTER, BotColors.Warning, Modifier.weight(1f), leadingIcon = Icons.Filled.Warning, testTag = "preset_danger") {
                        viewModel.onEvent(SettingsUiEvent.ApplyScenarioPreset(BotScenarioPreset.DANGER_HUNTER))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))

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
                            if (pick == "__custom__") editingSymbols = true
                            else {
                                symbolsDraft = pick
                                viewModel.onEvent(SettingsUiEvent.UpdateSymbols(pick))
                            }
                        }
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SettingsInlineInputRow(Icons.Filled.Inventory2, BotColors.Accent, "", symbolsDraft, "BTCUSDT,ETHUSDT") { symbolsDraft = it }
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

            val tfMap = listOf("1m" to "1m → 5m", "5m" to "5m → 30m", "15m" to "15m → 1h")
            val activeTfLabel = tfMap.firstOrNull { it.first == st.config.signalInterval }?.second ?: "5m → 30m"
            SettingsRowFrame(Icons.Filled.Schedule, BotColors.Accent, s.timeframeProfile) {
                SettingsDropdownBox(activeTfLabel, tfMap) { viewModel.onEvent(SettingsUiEvent.SelectInterval(it)) }
            }

            Spacer(Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Bolt, null, tint = BotColors.Accent, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(10.dp))
                Text(s.strategies, fontSize = 12.sp, color = BotColors.TextPrimary)
            }
            Spacer(Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StrategyId.entries.chunked(3).forEach { rowItems ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        rowItems.forEach { id ->
                            val shortLabel = if (id == StrategyId.MEAN_REVERSION) "Mean Rev" else id.displayLabel
                            StrategyCheckPill(shortLabel, id in st.config.activeStrategies, { viewModel.onEvent(SettingsUiEvent.ToggleStrategy(id)) }, Modifier.weight(1f), testTag = "strategy_${id.id}")
                        }
                        repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            val levOptions = listOf(1, 2, 3, 5, 10).map { it.toString() to "${it}x ISOLATED" }
            SettingsRowFrame(Icons.Filled.Balance, BotColors.Accent, s.leverage) {
                SettingsDropdownBox("${st.config.leverage}x ISOLATED", levOptions) { v ->
                    v.toIntOrNull()?.let { viewModel.onEvent(SettingsUiEvent.SelectLeverage(it)) }
                }
            }

            SettingsToggleRow(Icons.Filled.Warning, BotColors.Warning, s.dangerMarketToggle, st.config.dangerMarketMode) {
                viewModel.onEvent(SettingsUiEvent.SetDangerMarketMode(it))
            }
            SettingsToggleRow(Icons.Filled.VerifiedUser, BotColors.Profit, s.breakevenToggle, st.config.breakevenEnabled) {
                viewModel.onEvent(SettingsUiEvent.SetBreakeven(it))
            }
            SettingsToggleRow(Icons.Filled.AutoFixHigh, BotColors.Profit, s.paperWickToggle, st.config.paperWickSimulation) {
                viewModel.onEvent(SettingsUiEvent.SetPaperWickSim(it))
            }
            SettingsToggleRow(Icons.Filled.SwapVert, BotColors.Accent, s.makerOrderToggle, st.config.entryOrderType == EntryOrderType.LIMIT_MAKER) { checked ->
                viewModel.onEvent(SettingsUiEvent.SetEntryOrderType(if (checked) EntryOrderType.LIMIT_MAKER else EntryOrderType.MARKET))
            }
            SettingsToggleRow(Icons.Filled.PieChart, BotColors.Cyan, s.partialTpToggle, st.config.partialTpEnabled) {
                viewModel.onEvent(SettingsUiEvent.SetPartialTp(it))
            }
            SettingsToggleRow(Icons.AutoMirrored.Filled.ShowChart, BotColors.Warning, s.trailingStopToggle, st.config.trailingStopEnabled) {
                viewModel.onEvent(SettingsUiEvent.SetTrailingStop(it))
            }
            SettingsToggleRow(Icons.Filled.Shield, BotColors.Profit, s.strictFiltersToggle, st.config.strictEntryFiltersEnabled) {
                viewModel.onEvent(SettingsUiEvent.SetStrictFilters(it))
            }
            SettingsToggleRow(Icons.AutoMirrored.Filled.ShowChart, BotColors.Accent, s.trendPullbackToggle, st.config.trendPullbackEnabled) {
                viewModel.onEvent(SettingsUiEvent.SetTrendPullback(it))
            }
            SettingsToggleRow(Icons.Filled.Bolt, BotColors.Purple, s.consensusToggle, st.config.requireConsensus) {
                viewModel.onEvent(SettingsUiEvent.SetRequireConsensus(it))
            }
            SettingsToggleRow(Icons.Filled.Balance, BotColors.Cyan, s.btcMacroToggle, st.config.btcMacroFilterEnabled) {
                viewModel.onEvent(SettingsUiEvent.SetBtcMacroFilter(it))
            }
            SettingsToggleRow(Icons.Filled.Schedule, BotColors.Warning, s.timeStopToggle, st.config.timeStopBars > 0) {
                viewModel.onEvent(SettingsUiEvent.SetTimeStop(it))
            }
            SettingsToggleRow(Icons.Filled.CalendarToday, BotColors.TextSecondary, s.weekendSkipToggle, st.config.sessionFilterEnabled) {
                viewModel.onEvent(SettingsUiEvent.SetSessionFilter(it))
            }
        }

        // 2b. AI Autopilot & Smart Scanner
        SettingsAiAutopilotCard(s = s, st = st, onEvent = viewModel::onEvent)

        // 3. Risk & Cooldown
        SettingsRiskCard(
            s = s,
            maxOpenDraft = maxOpenDraft,
            maxMarginDraft = maxMarginDraft,
            riskTradeDraft = riskTradeDraft,
            maxDdDraft = maxDdDraft,
            dailyLossDraft = dailyLossDraft,
            paperBalDraft = paperBalDraft,
            onMaxOpenChange = { maxOpenDraft = it },
            onMaxMarginChange = { maxMarginDraft = it },
            onRiskTradeChange = { riskTradeDraft = it },
            onMaxDdChange = { maxDdDraft = it },
            onDailyLossChange = { dailyLossDraft = it },
            onPaperBalChange = { paperBalDraft = it },
            onSave = {
                viewModel.onEvent(
                    SettingsUiEvent.UpdateRiskFields(maxOpenDraft, maxMarginDraft, riskTradeDraft, dailyLossDraft, maxDdDraft, paperBalDraft)
                )
            }
        )

        // 3b. Advanced Rules & Execution
        SettingsAdvancedRulesCard(isVi = s.isVi, st = st, onEvent = viewModel::onEvent)

        // 4. API & Security (+ Gemini Free + Optional Telegram)
        SettingsCredentialsCard(
            s = s,
            st = st,
            apiKeyDraft = apiKeyDraft,
            apiSecretDraft = apiSecretDraft,
            tgTokenDraft = tgTokenDraft,
            tgChatDraft = tgChatDraft,
            geminiKeyDraft = geminiKeyDraft,
            onApiKeyChange = { apiKeyDraft = it },
            onApiSecretChange = { apiSecretDraft = it },
            onTgTokenChange = { tgTokenDraft = it },
            onTgChatChange = { tgChatDraft = it },
            onGeminiKeyChange = { geminiKeyDraft = it },
            onEvent = viewModel::onEvent
        )

        // 5. Safety Actions
        SettingsSafetyActionsCard(s = s, st = st, onEvent = viewModel::onEvent)

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SettingsInlineCheckBadge(s.savedAuto, BotColors.Profit)
        }
    }
}

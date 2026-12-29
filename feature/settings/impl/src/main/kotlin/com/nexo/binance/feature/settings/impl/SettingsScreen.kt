package com.nexo.binance.feature.settings.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.binance.core.designsystem.components.ConfirmActionDialog
import com.nexo.binance.core.designsystem.components.LiveConfirmationDialog
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.i18n.BotStrings
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.model.AppLanguage
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.BotScenarioPreset
import com.nexo.binance.feature.settings.api.BotToggle
import com.nexo.binance.feature.settings.api.SettingsTab
import com.nexo.binance.feature.settings.api.SettingsUiEvent
import com.nexo.binance.feature.settings.api.SettingsUiState

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: (() -> Unit)? = null,
    onOpenPermissions: (() -> Unit)? = null
) {
    val s = LocalBotStrings.current
    val st = viewModel.state.collectAsStateWithLifecycle().value

    if (st.showLiveDialog) {
        LiveConfirmationDialog(
            onDismiss = { viewModel.onEvent(SettingsUiEvent.DismissLiveDialog) },
            onConfirm = { viewModel.onEvent(SettingsUiEvent.ConfirmLiveMode) }
        )
    }
    if (st.showResetBaselineDialog) {
        ConfirmActionDialog(
            title = s.confirmResetTitle, body = s.confirmResetBody,
            confirmText = s.confirm, confirmColor = BotColors.Warning,
            onDismiss = { viewModel.onEvent(SettingsUiEvent.DismissResetBaseline) },
            onConfirm = { viewModel.onEvent(SettingsUiEvent.ConfirmResetBaseline) }
        )
    }
    if (st.showResetPaperDialog) {
        ConfirmActionDialog(
            title = s.confirmResetPaperTitle, body = s.confirmResetPaperBody,
            confirmText = s.confirm, confirmColor = BotColors.Loss,
            onDismiss = { viewModel.onEvent(SettingsUiEvent.DismissResetPaper) },
            onConfirm = { viewModel.onEvent(SettingsUiEvent.ConfirmResetPaper) }
        )
    }

    val tabs = listOf(
        Triple(SettingsTab.GENERAL, s.tabGeneral, Icons.Filled.Tune),
        Triple(SettingsTab.STRATEGY, s.tabStrategy, Icons.Filled.Bolt),
        Triple(SettingsTab.RISK_AI, s.tabRiskAi, Icons.Filled.Shield),
        Triple(SettingsTab.API_SAFETY, s.tabApiSafety, Icons.Filled.Lock)
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BotColors.Background)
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
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(msg, fontSize = 12.sp, color = if (st.statusIsError) BotColors.Loss else BotColors.Profit, modifier = Modifier.weight(1f))
                    IconButton(onClick = { viewModel.onEvent(SettingsUiEvent.DismissStatus) }) {
                        Icon(Icons.Filled.Close, contentDescription = "Dismiss status", tint = BotColors.TextSecondary, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        val configWarnings = st.config.validateConstraints()
        if (configWarnings.isNotEmpty()) {
            QuantCard(
                borderColor = BotColors.Warning,
                containerColor = BotColors.WarningSoft
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    configWarnings.forEach { warning ->
                        Text("• $warning", fontSize = 12.sp, color = BotColors.Warning)
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SettingsPillButton(
                label = s.basicModeLabel,
                selected = st.config.basicSettingsMode,
                accent = BotColors.Accent,
                modifier = Modifier.weight(1f),
                leadingIcon = Icons.Filled.Tune,
                testTag = "settings_mode_basic"
            ) { viewModel.onEvent(SettingsUiEvent.ToggleSetting(BotToggle.BASIC_SETTINGS_MODE, true)) }
            SettingsPillButton(
                label = s.advancedModeLabel,
                selected = !st.config.basicSettingsMode,
                accent = BotColors.Accent,
                modifier = Modifier.weight(1f),
                leadingIcon = Icons.Filled.Settings,
                testTag = "settings_mode_advanced"
            ) { viewModel.onEvent(SettingsUiEvent.ToggleSetting(BotToggle.BASIC_SETTINGS_MODE, false)) }
        }

        if (!st.config.basicSettingsMode) {
            SettingsTabSelector(
                selected = st.selectedTab,
                items = tabs,
                onSelect = { viewModel.onEvent(SettingsUiEvent.SelectTab(it)) }
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (st.config.basicSettingsMode) {
                SettingsBasicContent(
                    s = s,
                    st = st,
                    onEvent = viewModel::onEvent,
                    onOpenPermissions = onOpenPermissions
                )
            } else {
                when (st.selectedTab) {
                    SettingsTab.GENERAL -> SettingsGeneralTab(s = s, st = st, onEvent = viewModel::onEvent)
                    SettingsTab.STRATEGY -> SettingsStrategyTab(s = s, st = st, onEvent = viewModel::onEvent)
                    SettingsTab.RISK_AI -> SettingsRiskAiTab(s = s, st = st, onEvent = viewModel::onEvent)
                    SettingsTab.API_SAFETY -> SettingsApiSafetyTab(
                        s = s,
                        st = st,
                        onEvent = viewModel::onEvent,
                        onOpenPermissions = onOpenPermissions
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                SettingsInlineCheckBadge(s.savedAuto, BotColors.Profit)
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun SettingsBasicContent(
    s: BotStrings,
    st: SettingsUiState,
    onEvent: (SettingsUiEvent) -> Unit,
    onOpenPermissions: (() -> Unit)?
) {
    val cfg = st.config
    var hardCapDraft by remember(cfg.hardMarginCapUsdt) {
        mutableStateOf(cfg.hardMarginCapUsdt.stripTrailingZeros().toPlainString())
    }

    QuantCard {
        SettingsSectionHeader(Icons.AutoMirrored.Filled.ShowChart, BotColors.Accent, s.tradingMode)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsPillButton("PAPER", cfg.mode == BotMode.PAPER, BotColors.Accent, Modifier.weight(1f), leadingIcon = Icons.Filled.School, testTag = "basic_mode_paper") {
                onEvent(SettingsUiEvent.RequestMode(BotMode.PAPER))
            }
            SettingsPillButton("TESTNET", cfg.mode == BotMode.TESTNET, BotColors.Accent, Modifier.weight(1f), leadingIcon = Icons.Filled.Storage, testTag = "basic_mode_testnet") {
                onEvent(SettingsUiEvent.RequestMode(BotMode.TESTNET))
            }
            SettingsPillButton("LIVE", cfg.mode == BotMode.LIVE, BotColors.Warning, Modifier.weight(1f), leadingIcon = Icons.Filled.WorkspacePremium, testTag = "basic_mode_live") {
                onEvent(SettingsUiEvent.RequestMode(BotMode.LIVE))
            }
        }
        if (cfg.mode == BotMode.TESTNET) {
            Spacer(Modifier.height(6.dp))
            SettingsToggleRow(
                icon = Icons.Filled.Storage,
                iconTint = BotColors.Accent,
                label = if (s.isVi) "Dùng endpoint Demo (demo-fapi.binance.com)" else "Use Demo endpoint (demo-fapi.binance.com)",
                checked = cfg.useDemoTestnetEndpoint
            ) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.USE_DEMO_TESTNET, it)) }
        }
    }

    QuantCard(borderColor = BotColors.Profit.copy(alpha = 0.45f)) {
        SettingsSectionHeader(Icons.Filled.Shield, BotColors.Profit, if (s.isVi) "Mức rủi ro" else "Risk Preset")
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsPillButton(
                label = if (s.isVi) "An toàn" else "Safe",
                selected = cfg.activeScenarioPreset == BotScenarioPreset.CONSERVATIVE,
                accent = BotColors.Profit,
                modifier = Modifier.weight(1f),
                leadingIcon = Icons.Filled.Shield,
                testTag = "basic_preset_safe"
            ) { onEvent(SettingsUiEvent.ApplyScenarioPreset(BotScenarioPreset.CONSERVATIVE)) }
            SettingsPillButton(
                label = if (s.isVi) "Cân bằng" else "Balanced",
                selected = cfg.activeScenarioPreset == BotScenarioPreset.ACTIVE_OVERNIGHT,
                accent = BotColors.Accent,
                modifier = Modifier.weight(1f),
                leadingIcon = Icons.Filled.Schedule,
                testTag = "basic_preset_balanced"
            ) { onEvent(SettingsUiEvent.ApplyScenarioPreset(BotScenarioPreset.ACTIVE_OVERNIGHT)) }
            SettingsPillButton(
                label = if (s.isVi) "Tăng trưởng" else "Growth",
                selected = cfg.activeScenarioPreset == BotScenarioPreset.GROWTH_RUNNER,
                accent = BotColors.Warning,
                modifier = Modifier.weight(1f),
                leadingIcon = Icons.Filled.Bolt,
                testTag = "basic_preset_growth"
            ) { onEvent(SettingsUiEvent.ApplyScenarioPreset(BotScenarioPreset.GROWTH_RUNNER)) }
        }
    }

    QuantCard {
        SettingsSectionHeader(Icons.Filled.Lock, BotColors.Accent, if (s.isVi) "Vốn tối đa mỗi lệnh" else "Max Capital per Trade")
        SettingsInlineInputRow(
            icon = Icons.Filled.Warning,
            iconTint = BotColors.Warning,
            label = if (s.isVi) "Trần margin (USDT)" else "Margin cap (USDT)",
            value = hardCapDraft,
            placeholder = "0 = auto",
            onValueChange = { hardCapDraft = it }
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                onEvent(
                    SettingsUiEvent.UpdateAdvancedRules(
                        minAtrPct = "%.2f".format(cfg.minAtrPctBase * 100.0),
                        maxAtrPct = "%.2f".format(cfg.maxAtrPctBase * 100.0),
                        maxSlPct = "%.2f".format(cfg.maxSlPct * 100.0),
                        maxMarginFractionPct = "%.1f".format(cfg.maxMarginFraction.toDouble() * 100.0),
                        maxSameSide = cfg.maxSameSidePositions.toString(),
                        correlationPenalty = cfg.correlationPenalty.toPlainString(),
                        hardMarginCapUsdt = hardCapDraft,
                        slAtrOverride = cfg.slAtrOverride?.toString().orEmpty(),
                        rrOverride = cfg.rrOverride?.toString().orEmpty()
                    )
                )
            },
            modifier = Modifier.fillMaxWidth().testTag("basic_save_cap_btn"),
            colors = ButtonDefaults.buttonColors(containerColor = BotColors.Accent)
        ) {
            Text(if (s.isVi) "Lưu mức vốn" else "Save Capital Limit", color = BotColors.Background, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        }
    }

    QuantCard {
        SettingsSectionHeader(Icons.Filled.Palette, BotColors.Accent, s.langAppearance)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsPillButton(s.langSystem, st.language == AppLanguage.SYSTEM, BotColors.Accent, Modifier.weight(1f), leadingIcon = Icons.Filled.Smartphone) {
                onEvent(SettingsUiEvent.SetLanguage(AppLanguage.SYSTEM))
            }
            SettingsPillButton("VI", st.language == AppLanguage.VI, BotColors.Accent, Modifier.weight(1f), leadingBadge = "🇻🇳") {
                onEvent(SettingsUiEvent.SetLanguage(AppLanguage.VI))
            }
            SettingsPillButton("EN", st.language == AppLanguage.EN, BotColors.Accent, Modifier.weight(1f), leadingBadge = "🇬🇧") {
                onEvent(SettingsUiEvent.SetLanguage(AppLanguage.EN))
            }
        }
        Spacer(Modifier.height(8.dp))
        SettingsOutlinePillAction(
            label = if (s.isVi) "Mở API Key & Cài đặt nâng cao" else "Open API Keys & Advanced",
            icon = Icons.Filled.Lock,
            color = BotColors.Accent,
            modifier = Modifier.fillMaxWidth(),
            testTag = "basic_open_advanced_btn"
        ) {
            onEvent(SettingsUiEvent.SelectTab(SettingsTab.API_SAFETY))
            onEvent(SettingsUiEvent.ToggleSetting(BotToggle.BASIC_SETTINGS_MODE, false))
        }
        if (onOpenPermissions != null) {
            Spacer(Modifier.height(6.dp))
            SettingsOutlinePillAction(
                label = s.navPermissions,
                icon = Icons.Filled.Security,
                color = BotColors.Profit,
                modifier = Modifier.fillMaxWidth(),
                onClick = onOpenPermissions
            )
        }
    }
}


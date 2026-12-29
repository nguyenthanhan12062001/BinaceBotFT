package com.nexo.binance.feature.settings.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.i18n.BotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.model.AiOverlayMode
import com.nexo.binance.core.model.AppLanguage
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.BotScenarioPreset
import com.nexo.binance.feature.settings.api.BotToggle
import com.nexo.binance.feature.settings.api.SettingsUiEvent
import com.nexo.binance.feature.settings.api.SettingsUiState

@Composable
internal fun SettingsGeneralTab(
    s: BotStrings,
    st: SettingsUiState,
    onEvent: (SettingsUiEvent) -> Unit
) {
    val cfg = st.config
    val activePreset = cfg.activeScenarioPreset

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        QuantCard {
            SettingsSectionHeader(Icons.AutoMirrored.Filled.ShowChart, BotColors.Accent, s.tradingMode)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsPillButton("PAPER", cfg.mode == BotMode.PAPER, BotColors.Accent, Modifier.weight(1f), leadingIcon = Icons.Filled.School, testTag = "mode_paper") {
                    onEvent(SettingsUiEvent.RequestMode(BotMode.PAPER))
                }
                SettingsPillButton("TESTNET", cfg.mode == BotMode.TESTNET, BotColors.Accent, Modifier.weight(1f), leadingIcon = Icons.Filled.Storage, testTag = "mode_testnet") {
                    onEvent(SettingsUiEvent.RequestMode(BotMode.TESTNET))
                }
                SettingsPillButton("LIVE", cfg.mode == BotMode.LIVE, BotColors.Warning, Modifier.weight(1f), leadingIcon = Icons.Filled.WorkspacePremium, trailingIcon = Icons.Filled.Warning, testTag = "mode_live") {
                    onEvent(SettingsUiEvent.RequestMode(BotMode.LIVE))
                }
            }
            if (cfg.mode == BotMode.TESTNET) {
                Spacer(Modifier.height(6.dp))
                SettingsToggleRow(
                    icon = Icons.Filled.Storage,
                    iconTint = BotColors.Accent,
                    label = if (s.isVi) "Dùng endpoint Demo mới (demo-fapi.binance.com)" else "Use Demo endpoint (demo-fapi.binance.com)",
                    checked = cfg.useDemoTestnetEndpoint
                ) {
                    onEvent(SettingsUiEvent.ToggleSetting(BotToggle.USE_DEMO_TESTNET, it))
                }
            }
        }

        QuantCard(borderColor = BotColors.Profit.copy(alpha = 0.45f)) {
            SettingsSectionHeader(Icons.Filled.Bolt, BotColors.Profit, s.scenarioPresetsTitle)
            SettingsPillButton(
                label = s.presetSmallCapital,
                selected = activePreset == BotScenarioPreset.SMALL_CAPITAL,
                accent = BotColors.Accent,
                modifier = Modifier.fillMaxWidth(),
                leadingIcon = Icons.Filled.Shield,
                testTag = "preset_small_capital"
            ) { onEvent(SettingsUiEvent.ApplyScenarioPreset(BotScenarioPreset.SMALL_CAPITAL)) }
            Text(
                text = if (s.isVi) "15m → 1h • Rủi ro 0.5% • Tối đa 1 lệnh cùng chiều • CostR ≤ 0.15 • Bỏ qua nếu SL > trần"
                else "15m → 1h • 0.5% risk • Max 1 same-side • CostR ≤ 0.15 • Skip if SL > cap",
                fontSize = 11.sp,
                color = BotColors.TextSecondary,
                modifier = Modifier.padding(top = 4.dp, bottom = 6.dp)
            )
            SettingsPillButton(
                label = s.presetAntiCrowd,
                selected = activePreset == BotScenarioPreset.ANTI_CROWD,
                accent = BotColors.Cyan,
                modifier = Modifier.fillMaxWidth(),
                leadingIcon = Icons.Filled.Shield,
                testTag = "preset_anti_crowd"
            ) { onEvent(SettingsUiEvent.ApplyScenarioPreset(BotScenarioPreset.ANTI_CROWD)) }
            Text(
                text = if (s.isVi) "30m → 4h • Limit hồi (tắt chase/jitter) • SL né số tròn & râu • Failed Breakout 2 nến • Thanh lý 5m/Whipsaw"
                else "30m → 4h • Passive Limit (no-chase/jitter) • Structural/round SL • 2-bar Failed Break • 5m Liq/Whipsaw",
                fontSize = 11.sp,
                color = BotColors.TextSecondary,
                modifier = Modifier.padding(top = 4.dp, bottom = 6.dp)
            )
            SettingsPillButton(
                label = s.presetScalpHighWr,
                selected = activePreset == BotScenarioPreset.SCALP_HIGH_WR,
                accent = BotColors.Profit,
                modifier = Modifier.fillMaxWidth(),
                leadingIcon = Icons.Filled.Bolt,
                testTag = "preset_scalp_high_wr"
            ) { onEvent(SettingsUiEvent.ApplyScenarioPreset(BotScenarioPreset.SCALP_HIGH_WR)) }

            Text(
                text = if (s.isVi) "1m → 5m • Scalping nhanh (khuyến nghị Paper) • BE/TP 0.65R • Giữ Halt-Guard"
                else "1m → 5m • Fast scalping (Paper recommended) • BE/TP 0.65R • Halt-Guard kept on",
                fontSize = 11.sp,
                color = BotColors.TextSecondary,
                modifier = Modifier.padding(top = 4.dp, bottom = 6.dp)
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SettingsPillButton(s.presetConservative, activePreset == BotScenarioPreset.CONSERVATIVE, BotColors.Profit, Modifier.weight(1f), leadingIcon = Icons.Filled.Shield, testTag = "preset_conservative") {
                    onEvent(SettingsUiEvent.ApplyScenarioPreset(BotScenarioPreset.CONSERVATIVE))
                }
                SettingsPillButton(s.presetOvernight, activePreset == BotScenarioPreset.ACTIVE_OVERNIGHT, BotColors.Cyan, Modifier.weight(1f), leadingIcon = Icons.Filled.Schedule, testTag = "preset_overnight") {
                    onEvent(SettingsUiEvent.ApplyScenarioPreset(BotScenarioPreset.ACTIVE_OVERNIGHT))
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SettingsPillButton(
                    label = if (s.isVi) "Tăng trưởng" else "Growth Runner",
                    selected = activePreset == BotScenarioPreset.GROWTH_RUNNER,
                    accent = BotColors.Purple,
                    modifier = Modifier.weight(1f),
                    leadingIcon = Icons.Filled.Bolt,
                    testTag = "preset_growth_runner"
                ) { onEvent(SettingsUiEvent.ApplyScenarioPreset(BotScenarioPreset.GROWTH_RUNNER)) }
                SettingsPillButton(s.presetDanger, activePreset == BotScenarioPreset.DANGER_HUNTER, BotColors.Warning, Modifier.weight(1f), leadingIcon = Icons.Filled.Warning, testTag = "preset_danger") {
                    onEvent(SettingsUiEvent.ApplyScenarioPreset(BotScenarioPreset.DANGER_HUNTER))
                }
            }
            if (st.hasPreviousPresetConfig) {
                Spacer(Modifier.height(8.dp))
                SettingsPillButton(
                    label = s.restorePresetBtn,
                    selected = false,
                    accent = BotColors.Warning,
                    modifier = Modifier.fillMaxWidth(),
                    leadingIcon = Icons.Filled.Schedule,
                    testTag = "preset_restore_previous"
                ) { onEvent(SettingsUiEvent.RestorePreviousPreset) }
            }
        }

        QuantCard {
            SettingsSectionHeader(Icons.Filled.Palette, BotColors.Accent, s.langAppearance)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsPillButton(s.langSystem, st.language == AppLanguage.SYSTEM, BotColors.Accent, Modifier.weight(1f), leadingIcon = Icons.Filled.Smartphone, testTag = "lang_system") {
                    onEvent(SettingsUiEvent.SetLanguage(AppLanguage.SYSTEM))
                }
                SettingsPillButton("VI", st.language == AppLanguage.VI, BotColors.Accent, Modifier.weight(1f), leadingBadge = "🇻🇳", testTag = "lang_vi") {
                    onEvent(SettingsUiEvent.SetLanguage(AppLanguage.VI))
                }
                SettingsPillButton("EN", st.language == AppLanguage.EN, BotColors.Accent, Modifier.weight(1f), leadingBadge = "🇬🇧", testTag = "lang_en") {
                    onEvent(SettingsUiEvent.SetLanguage(AppLanguage.EN))
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (s.isVi) "Hiển thị log AI nổi" else "In-App AI Overlay",
                color = BotColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AiOverlayMode.entries.forEach { mode ->
                    val active = cfg.aiOverlayMode == mode
                    val label = when (mode) {
                        AiOverlayMode.FLOATING_PET -> if (s.isVi) "Bóng nổi" else "Pet Orb"
                        AiOverlayMode.COLLAPSIBLE_BAR -> if (s.isVi) "Thanh gập" else "Mini Bar"
                        AiOverlayMode.OFF -> if (s.isVi) "Tắt" else "Off"
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (active) BotColors.Cyan.copy(alpha = 0.20f) else BotColors.SurfaceTerminal)
                            .border(1.dp, if (active) BotColors.Cyan else BotColors.Border, RoundedCornerShape(10.dp))
                            .clickable { onEvent(SettingsUiEvent.SetAiOverlayMode(mode)) }
                            .padding(horizontal = 8.dp, vertical = 10.dp)
                            .testTag("ai_overlay_mode_${mode.id}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(label, color = if (active) BotColors.Cyan else BotColors.TextSecondary, fontSize = 11.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            SettingsToggleRow(Icons.Filled.Fingerprint, BotColors.Accent, s.biometricLock, cfg.biometricLockEnabled) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.BIOMETRIC_LOCK, it))
            }
            Spacer(Modifier.height(4.dp))
            SettingsInlineCheckBadge(s.appliedImmediately, BotColors.Profit)
        }
    }
}

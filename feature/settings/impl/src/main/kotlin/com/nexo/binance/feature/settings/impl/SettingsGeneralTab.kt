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

        SettingsPresetListCard(
            s = s,
            activePreset = activePreset,
            hasPreviousPresetConfig = st.hasPreviousPresetConfig,
            title = s.scenarioPresetsTitle,
            testTagPrefix = "preset_",
            config = cfg,
            onToggleModifier = { toggle, enabled -> onEvent(SettingsUiEvent.ToggleSetting(toggle, enabled)) },
            onSelect = { onEvent(SettingsUiEvent.ApplyScenarioPreset(it)) },
            onRestorePrevious = { onEvent(SettingsUiEvent.RestorePreviousPreset) }
        )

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

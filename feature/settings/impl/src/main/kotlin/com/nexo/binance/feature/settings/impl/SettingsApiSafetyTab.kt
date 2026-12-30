package com.nexo.binance.feature.settings.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.BotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.feature.settings.api.SettingsUiEvent
import com.nexo.binance.feature.settings.api.SettingsUiState

@Composable
internal fun SettingsApiSafetyTab(
    s: BotStrings,
    st: SettingsUiState,
    onEvent: (SettingsUiEvent) -> Unit,
    onOpenPermissions: (() -> Unit)? = null
) {
    var apiKeyDraft by remember(st.apiKey) { mutableStateOf(st.apiKey) }
    var apiSecretDraft by remember(st.apiSecret) { mutableStateOf(st.apiSecret) }
    var tgTokenDraft by remember(st.telegramToken) { mutableStateOf(st.telegramToken) }
    var tgChatDraft by remember(st.telegramChatId) { mutableStateOf(st.telegramChatId) }
    var geminiKeyDraft by remember(st.geminiApiKey) { mutableStateOf(st.geminiApiKey) }
    var showTelegramGuide by remember { mutableStateOf(false) }

    if (showTelegramGuide) {
        TelegramGuideDialog(s = s, onDismiss = { showTelegramGuide = false })
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        QuantCard {
            SettingsSectionHeader(Icons.Filled.Lock, BotColors.Profit, s.apiSecurityGroup)
            SettingsInlineInputRow(Icons.Filled.Key, BotColors.Profit, s.apiKey, apiKeyDraft, "••••••", isSecret = true) { apiKeyDraft = it }
            SettingsInlineInputRow(Icons.Filled.Lock, BotColors.Profit, s.apiSecret, apiSecretDraft, "••••••", isSecret = true) { apiSecretDraft = it }

            HorizontalDivider(color = BotColors.Border, modifier = Modifier.padding(vertical = 8.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Gemini AI", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = BotColors.Cyan)
                StatusPill("FREE TIER", BotColors.Cyan)
            }
            Text(s.geminiFreeHint, fontSize = 10.sp, color = BotColors.TextMuted)
            Spacer(Modifier.height(4.dp))
            SettingsInlineInputRow(Icons.Filled.AutoAwesome, BotColors.Cyan, s.geminiApiKey, geminiKeyDraft, "AIza...", isSecret = true) { geminiKeyDraft = it }

            val currentModelId = st.config.geminiModel
            val modelOptions = buildList {
                add("" to s.geminiModelAuto)
                st.geminiModels.forEach { m -> add(m.id to "${m.displayName} (${m.id})") }
                if (currentModelId.isNotBlank() && st.geminiModels.none { it.id == currentModelId }) add(currentModelId to currentModelId)
            }
            val activeModelLabel = modelOptions.firstOrNull { it.first == currentModelId }?.second ?: s.geminiModelAuto
            SettingsRowFrame(Icons.Filled.AutoAwesome, BotColors.Cyan, s.geminiModelLabel) {
                SettingsDropdownBox(activeModelLabel, modelOptions, testTag = "settings_gemini_model_dropdown") { picked ->
                    onEvent(SettingsUiEvent.SelectGeminiModel(picked))
                }
            }

            HorizontalDivider(color = BotColors.Border, modifier = Modifier.padding(vertical = 8.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Telegram", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = BotColors.TextSecondary)
                    StatusPill(s.optionalLabel, BotColors.TextSecondary)
                }
                TextButton(
                    onClick = { showTelegramGuide = true },
                    modifier = Modifier.testTag("settings_telegram_guide_btn")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                        contentDescription = if (s.isVi) "Hướng dẫn kết nối và lệnh Telegram" else "Telegram setup and command guide",
                        tint = BotColors.Cyan,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (s.isVi) "Hướng dẫn & Lệnh" else "Guide & Commands",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = BotColors.Cyan
                    )
                }
            }
            Text(s.telegramOptionalHint, fontSize = 10.sp, color = BotColors.TextMuted)
            Spacer(Modifier.height(4.dp))
            SettingsInlineInputRow(Icons.AutoMirrored.Filled.Send, BotColors.Accent, s.telegramToken, tgTokenDraft, s.optionalLabel, isSecret = true) { tgTokenDraft = it }
            SettingsInlineInputRow(Icons.Filled.ChatBubbleOutline, BotColors.Accent, s.telegramChatId, tgChatDraft, s.optionalLabel) { tgChatDraft = it }

            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                SettingsInlineCheckBadge(s.encryptedKeystore, BotColors.Profit)
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { onEvent(SettingsUiEvent.SaveCredentials(apiKeyDraft, apiSecretDraft, tgTokenDraft, tgChatDraft, geminiKeyDraft)) },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BotColors.Profit)
            ) {
                Icon(Icons.Filled.Lock, null, tint = BotColors.Background, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(s.saveCredentials, color = BotColors.Background, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SettingsOutlinePillAction(s.testGemini, Icons.Filled.AutoAwesome, BotColors.Cyan, Modifier.weight(1f), testTag = "settings_test_gemini_btn") {
                    onEvent(SettingsUiEvent.TestGemini(geminiKeyDraft))
                }
                SettingsOutlinePillAction(if (st.isLoadingModels) "…" else s.loadModelsBtn, Icons.Filled.Refresh, BotColors.Cyan, Modifier.weight(1f), enabled = !st.isLoadingModels, testTag = "settings_load_models_btn") {
                    onEvent(SettingsUiEvent.LoadGeminiModels(geminiKeyDraft))
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SettingsOutlinePillAction(s.testBinance, Icons.Filled.Science, BotColors.Accent, Modifier.weight(1f)) { onEvent(SettingsUiEvent.TestBinance) }
                SettingsOutlinePillAction(s.testTelegram, Icons.AutoMirrored.Filled.Send, BotColors.Accent, Modifier.weight(1f), enabled = tgTokenDraft.isNotBlank() && tgChatDraft.isNotBlank()) {
                    onEvent(SettingsUiEvent.TestTelegram)
                }
                SettingsOutlinePillAction(s.refreshFilters, Icons.Filled.Refresh, BotColors.Profit, Modifier.weight(1f)) { onEvent(SettingsUiEvent.RefreshFilters) }
            }
        }

        QuantCard(borderColor = BotColors.Loss.copy(alpha = 0.70f)) {
            SettingsSectionHeader(Icons.Filled.Warning, BotColors.Loss, s.safetyActions)
            if (!st.haltReason.isNullOrBlank()) {
                Text("Safety Halt: ${st.haltReason}", fontSize = 11.sp, color = BotColors.Loss, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsOutlinePillAction(s.resetBaseline, Icons.Filled.Refresh, BotColors.Warning, Modifier.weight(1f)) { onEvent(SettingsUiEvent.RequestResetBaseline) }
                SettingsOutlinePillAction(s.clearSafetyHalt, Icons.Filled.DeleteOutline, BotColors.Loss, Modifier.weight(1f)) { onEvent(SettingsUiEvent.ClearHalt) }
            }
            if (st.config.mode == BotMode.PAPER || st.config.mode == BotMode.TESTNET) {
                Spacer(Modifier.height(8.dp))
                SettingsOutlinePillAction(
                    label = s.resetLossStreak,
                    icon = Icons.Filled.Refresh,
                    color = BotColors.Cyan,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "settings_reset_loss_streak_btn"
                ) {
                    onEvent(SettingsUiEvent.RequestResetLossStreak)
                }
            }
            Spacer(Modifier.height(8.dp))
            SettingsOutlinePillAction(s.resetPaperAccount, Icons.Filled.AccountBalanceWallet, BotColors.Accent, Modifier.fillMaxWidth(), enabled = st.config.mode == BotMode.PAPER) {
                onEvent(SettingsUiEvent.RequestResetPaper)
            }
            if (onOpenPermissions != null) {
                Spacer(Modifier.height(8.dp))
                SettingsOutlinePillAction(
                    label = s.navPermissions,
                    icon = Icons.Filled.Security,
                    color = BotColors.Profit,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "settings_permissions_btn",
                    onClick = onOpenPermissions
                )
            }
        }
    }
}

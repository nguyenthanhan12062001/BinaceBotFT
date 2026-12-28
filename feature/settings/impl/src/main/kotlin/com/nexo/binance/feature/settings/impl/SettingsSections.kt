package com.nexo.binance.feature.settings.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import java.math.BigDecimal

@Composable
internal fun SettingsAiAutopilotCard(
    s: BotStrings,
    st: SettingsUiState,
    onEvent: (SettingsUiEvent) -> Unit
) {
    QuantCard(borderColor = BotColors.Cyan.copy(alpha = 0.45f)) {
        SettingsSectionHeader(Icons.Filled.AutoAwesome, BotColors.Cyan, s.aiAutopilotTitle)
        SettingsToggleRow(Icons.Filled.AutoAwesome, BotColors.Cyan, s.aiAutoNewsGateToggle, st.config.aiAutoNewsGateEnabled) {
            onEvent(SettingsUiEvent.SetAiAutoNewsGate(it))
        }
        SettingsToggleRow(Icons.Filled.Shield, BotColors.Profit, s.aiPreEntryFilterToggle, st.config.aiPreEntryFilterEnabled) {
            onEvent(SettingsUiEvent.SetAiPreEntryFilter(it))
        }
        SettingsToggleRow(Icons.Filled.VerifiedUser, BotColors.Warning, s.aiPositionWatcherToggle, st.config.aiPositionWatcherEnabled) {
            onEvent(SettingsUiEvent.SetAiPositionWatcher(it))
        }
        SettingsToggleRow(Icons.Filled.Science, BotColors.Accent, s.aiAutoTunerToggle, st.config.aiAutoTunerEnabled) {
            onEvent(SettingsUiEvent.SetAiAutoTuner(it))
        }
        SettingsToggleRow(Icons.Filled.School, BotColors.Purple, s.aiPostTradeCoachToggle, st.config.aiPostTradeCoachEnabled) {
            onEvent(SettingsUiEvent.SetAiPostTradeCoach(it))
        }
        SettingsToggleRow(Icons.Filled.Search, BotColors.Profit, s.smartScannerToggle, st.config.smartScannerEnabled) {
            onEvent(SettingsUiEvent.SetSmartScanner(it))
        }
    }
}

@Composable
internal fun SettingsRiskCard(
    s: BotStrings,
    maxOpenDraft: String,
    maxMarginDraft: String,
    riskTradeDraft: String,
    maxDdDraft: String,
    dailyLossDraft: String,
    paperBalDraft: String,
    onMaxOpenChange: (String) -> Unit,
    onMaxMarginChange: (String) -> Unit,
    onRiskTradeChange: (String) -> Unit,
    onMaxDdChange: (String) -> Unit,
    onDailyLossChange: (String) -> Unit,
    onPaperBalChange: (String) -> Unit,
    onSave: () -> Unit
) {
    QuantCard {
        SettingsSectionHeader(Icons.Filled.Shield, BotColors.Accent, s.riskCooldownGroup)
        SettingsStepperRow(
            Icons.Filled.Warning, BotColors.Loss, s.maxOpenRiskPct,
            maxOpenDraft, BigDecimal("0.05"), BigDecimal("0.05"), BigDecimal("5.00"), onMaxOpenChange
        )
        SettingsStepperRow(
            Icons.Filled.PieChart, BotColors.Accent, s.maxMarginPct,
            maxMarginDraft, BigDecimal("1.0"), BigDecimal("1.0"), BigDecimal("100.0"), onMaxMarginChange
        )
        SettingsStepperRow(
            Icons.Filled.SwapVert, BotColors.Profit, s.riskPerTradePct,
            riskTradeDraft, BigDecimal("0.05"), BigDecimal("0.05"), BigDecimal("5.00"), onRiskTradeChange
        )
        SettingsStepperRow(
            Icons.AutoMirrored.Filled.TrendingDown, BotColors.Loss, s.maxDrawdownLimitPct,
            maxDdDraft, BigDecimal("0.50"), BigDecimal("0.50"), BigDecimal("50.0"), onMaxDdChange
        )
        SettingsStepperRow(
            Icons.Filled.CalendarToday, BotColors.Warning, s.dailyLossLimitPct,
            dailyLossDraft, BigDecimal("0.25"), BigDecimal("0.25"), BigDecimal("25.0"), onDailyLossChange
        )
        SettingsStepperRow(
            Icons.Filled.AccountBalanceWallet, BotColors.Accent, s.paperBalanceUsdt,
            paperBalDraft, BigDecimal("100"), BigDecimal("50"), BigDecimal("1000000"), onPaperBalChange
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = onSave,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(999.dp),
            colors = ButtonDefaults.buttonColors(containerColor = BotColors.Accent)
        ) {
            Icon(Icons.Filled.Save, null, tint = BotColors.Background, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(s.saveRiskRules, color = BotColors.Background, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        }
    }
}

@Composable
internal fun SettingsCredentialsCard(
    s: BotStrings,
    st: SettingsUiState,
    apiKeyDraft: String,
    apiSecretDraft: String,
    tgTokenDraft: String,
    tgChatDraft: String,
    geminiKeyDraft: String,
    onApiKeyChange: (String) -> Unit,
    onApiSecretChange: (String) -> Unit,
    onTgTokenChange: (String) -> Unit,
    onTgChatChange: (String) -> Unit,
    onGeminiKeyChange: (String) -> Unit,
    onEvent: (SettingsUiEvent) -> Unit
) {
    QuantCard {
        SettingsSectionHeader(Icons.Filled.Lock, BotColors.Profit, s.apiSecurityGroup)
        SettingsInlineInputRow(Icons.Filled.Key, BotColors.Profit, s.apiKey, apiKeyDraft, "••••••", isSecret = true, onApiKeyChange)
        SettingsInlineInputRow(Icons.Filled.Lock, BotColors.Profit, s.apiSecret, apiSecretDraft, "••••••", isSecret = true, onApiSecretChange)
        Spacer(Modifier.height(6.dp))
        HorizontalDivider(color = BotColors.Border)
        Spacer(Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Gemini AI", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = BotColors.Cyan)
            StatusPill("FREE TIER", BotColors.Cyan)
        }
        Text(s.geminiFreeHint, fontSize = 10.sp, color = BotColors.TextMuted)
        Spacer(Modifier.height(4.dp))
        SettingsInlineInputRow(Icons.Filled.AutoAwesome, BotColors.Cyan, s.geminiApiKey, geminiKeyDraft, "AIza...", isSecret = true, onGeminiKeyChange)

        val currentModelId = st.config.geminiModel
        val modelOptions = buildList {
            add("" to s.geminiModelAuto)
            st.geminiModels.forEach { m ->
                add(m.id to "${m.displayName} (${m.id})")
            }
            if (currentModelId.isNotBlank() && st.geminiModels.none { it.id == currentModelId }) {
                add(currentModelId to currentModelId)
            }
        }
        val activeModelLabel = modelOptions.firstOrNull { it.first == currentModelId }?.second ?: s.geminiModelAuto
        SettingsRowFrame(Icons.Filled.AutoAwesome, BotColors.Cyan, s.geminiModelLabel) {
            SettingsDropdownBox(
                selectedLabel = activeModelLabel,
                options = modelOptions,
                testTag = "settings_gemini_model_dropdown"
            ) { picked ->
                onEvent(SettingsUiEvent.SelectGeminiModel(picked))
            }
        }

        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            SettingsInlineCheckBadge(s.encryptedKeystore, BotColors.Profit)
        }

        Spacer(Modifier.height(8.dp))
        HorizontalDivider(color = BotColors.Border)
        Spacer(Modifier.height(8.dp))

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
        SettingsInlineInputRow(Icons.AutoMirrored.Filled.Send, BotColors.Accent, s.telegramToken, tgTokenDraft, s.optionalLabel, isSecret = true, onTgTokenChange)
        SettingsInlineInputRow(Icons.Filled.ChatBubbleOutline, BotColors.Accent, s.telegramChatId, tgChatDraft, s.optionalLabel, isSecret = false, onTgChatChange)

        SettingsToggleRow(
            icon = Icons.Filled.Fingerprint,
            iconTint = BotColors.Accent,
            label = s.biometricLock,
            checked = st.config.biometricLockEnabled
        ) { onEvent(SettingsUiEvent.SetBiometricLock(it)) }

        Spacer(Modifier.height(6.dp))
        Button(
            onClick = {
                onEvent(SettingsUiEvent.SaveCredentials(apiKeyDraft, apiSecretDraft, tgTokenDraft, tgChatDraft, geminiKeyDraft))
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
                label = s.testGemini,
                icon = Icons.Filled.AutoAwesome,
                color = BotColors.Cyan,
                testTag = "settings_test_gemini_btn",
                modifier = Modifier.weight(1f)
            ) { onEvent(SettingsUiEvent.TestGemini(geminiKeyDraft)) }
            SettingsOutlinePillAction(
                label = if (st.isLoadingModels) "…" else s.loadModelsBtn,
                icon = Icons.Filled.Refresh,
                color = BotColors.Cyan,
                enabled = !st.isLoadingModels,
                testTag = "settings_load_models_btn",
                modifier = Modifier.weight(1f)
            ) { onEvent(SettingsUiEvent.LoadGeminiModels(geminiKeyDraft)) }
        }
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsOutlinePillAction(
                label = s.testBinance,
                icon = Icons.Filled.Science,
                color = BotColors.Accent,
                modifier = Modifier.weight(1f)
            ) { onEvent(SettingsUiEvent.TestBinance) }
            SettingsOutlinePillAction(
                label = s.testTelegram,
                icon = Icons.AutoMirrored.Filled.Send,
                color = BotColors.Accent,
                enabled = tgTokenDraft.isNotBlank() && tgChatDraft.isNotBlank(),
                modifier = Modifier.weight(1f)
            ) { onEvent(SettingsUiEvent.TestTelegram) }
            SettingsOutlinePillAction(
                label = s.refreshFilters,
                icon = Icons.Filled.Refresh,
                color = BotColors.Profit,
                modifier = Modifier.weight(1f)
            ) { onEvent(SettingsUiEvent.RefreshFilters) }
        }
        st.statusMessage?.let { msg ->
            Spacer(Modifier.height(6.dp))
            Text(
                text = msg,
                fontSize = 11.sp,
                color = if (st.statusIsError) BotColors.Loss else BotColors.Profit
            )
        }
    }
}

@Composable
internal fun SettingsSafetyActionsCard(
    s: BotStrings,
    st: SettingsUiState,
    onEvent: (SettingsUiEvent) -> Unit
) {
    QuantCard(borderColor = BotColors.Loss.copy(alpha = 0.70f)) {
        SettingsSectionHeader(Icons.Filled.Warning, BotColors.Loss, s.safetyActions)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsOutlinePillAction(
                label = s.resetBaseline,
                icon = Icons.Filled.Refresh,
                color = BotColors.Warning,
                modifier = Modifier.weight(1f)
            ) { onEvent(SettingsUiEvent.RequestResetBaseline) }
            SettingsOutlinePillAction(
                label = s.clearSafetyHalt,
                icon = Icons.Filled.DeleteOutline,
                color = BotColors.Loss,
                modifier = Modifier.weight(1f)
            ) { onEvent(SettingsUiEvent.ClearHalt) }
        }
        Spacer(Modifier.height(8.dp))
        SettingsOutlinePillAction(
            label = s.resetPaperAccount,
            icon = Icons.Filled.AccountBalanceWallet,
            color = BotColors.Accent,
            enabled = st.config.mode == BotMode.PAPER,
            modifier = Modifier.fillMaxWidth()
        ) { onEvent(SettingsUiEvent.RequestResetPaper) }
    }
}

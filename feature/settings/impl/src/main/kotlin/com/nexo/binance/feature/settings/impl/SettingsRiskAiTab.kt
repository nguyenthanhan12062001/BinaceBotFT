package com.nexo.binance.feature.settings.impl

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Balance
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.BotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.model.BotIntelligenceMode
import com.nexo.binance.feature.settings.api.BotToggle
import com.nexo.binance.feature.settings.api.SettingsUiEvent
import com.nexo.binance.feature.settings.api.SettingsUiState
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
internal fun SettingsRiskAiTab(
    s: BotStrings,
    st: SettingsUiState,
    onEvent: (SettingsUiEvent) -> Unit
) {
    val cfg = st.config
    var maxOpenDraft by remember(st.maxOpenRiskText) { mutableStateOf(st.maxOpenRiskText) }
    var maxMarginDraft by remember(st.maxMarginText) { mutableStateOf(st.maxMarginText) }
    var riskTradeDraft by remember(st.riskPerTradeText) { mutableStateOf(st.riskPerTradeText) }
    var dailyLossDraft by remember(st.dailyLossText) { mutableStateOf(st.dailyLossText) }
    var maxDdDraft by remember(st.maxDdText) { mutableStateOf(st.maxDdText) }
    var paperBalDraft by remember(st.paperBalanceText) { mutableStateOf(st.paperBalanceText) }
    var advExpanded by remember { mutableStateOf(false) }

    fun pctStr(v: Double) = BigDecimal.valueOf(v * 100.0).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    fun bdPctStr(v: BigDecimal) = v.multiply(BigDecimal("100")).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    var minAtr by remember(cfg.minAtrPctBase) { mutableStateOf(pctStr(cfg.minAtrPctBase)) }
    var maxAtr by remember(cfg.maxAtrPctBase) { mutableStateOf(pctStr(cfg.maxAtrPctBase)) }
    var maxSl by remember(cfg.maxSlPct) { mutableStateOf(pctStr(cfg.maxSlPct)) }
    var maxMarginSlot by remember(cfg.maxMarginFraction) { mutableStateOf(bdPctStr(cfg.maxMarginFraction)) }
    var maxSameSide by remember(cfg.maxSameSidePositions) { mutableStateOf(cfg.maxSameSidePositions.toString()) }
    var corrPenalty by remember(cfg.correlationPenalty) { mutableStateOf(cfg.correlationPenalty.stripTrailingZeros().toPlainString()) }
    var hardCap by remember(cfg.hardMarginCapUsdt) { mutableStateOf(cfg.hardMarginCapUsdt.stripTrailingZeros().toPlainString()) }
    var slAtr by remember(cfg.slAtrOverride) { mutableStateOf(cfg.slAtrOverride?.toString().orEmpty()) }
    var rr by remember(cfg.rrOverride) { mutableStateOf(cfg.rrOverride?.toString().orEmpty()) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        QuantCard(borderColor = BotColors.Profit.copy(alpha = 0.55f)) {
            SettingsSectionHeader(Icons.Filled.AutoAwesome, BotColors.Profit, if (s.isVi) "Quyền tự động & AI" else "Full Auto & Intelligence") {
                StatusPill(if (cfg.fullAutoManageEnabled) "AUTO-FULL" else "HALT-GUARD", if (cfg.fullAutoManageEnabled) BotColors.Profit else BotColors.Warning)
            }
            SettingsToggleRow(
                icon = Icons.Filled.VerifiedUser, iconTint = BotColors.Profit,
                label = s.fullAutoManageToggle, checked = cfg.fullAutoManageEnabled,
                subtitle = s.fullAutoManageDesc, testTag = "toggle_full_auto_manage"
            ) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.FULL_AUTO_MANAGE, it)) }
            HorizontalDivider(color = BotColors.Border, modifier = Modifier.padding(vertical = 4.dp))
            SettingsToggleRow(
                Icons.Filled.AutoAwesome, BotColors.Cyan,
                if (s.isVi) "Chế độ BOT AI (tắt = BOT THUẦN)" else "BOT AI Mode (off = PURE BOT)",
                cfg.intelligenceMode == BotIntelligenceMode.AI_HYBRID
            ) { onEvent(SettingsUiEvent.SetIntelligenceMode(if (it) BotIntelligenceMode.AI_HYBRID else BotIntelligenceMode.PURE_BOT)) }
            SettingsToggleRow(
                Icons.Filled.Shield, BotColors.Warning,
                if (s.isVi) "Tự về BOT THUẦN khi AI chạm trần" else "Auto-fallback to Pure Bot on AI limit",
                cfg.autoFallbackToPureOnLimit
            ) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.AI_AUTO_FALLBACK_PURE, it)) }
            SettingsToggleRow(
                Icons.Filled.AutoAwesome, BotColors.Purple,
                if (s.isVi) "Shadow AI (chấm điểm ngầm)" else "Shadow AI (score silently in Pure mode)",
                cfg.shadowAiEnabled
            ) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.AI_SHADOW, it)) }
        }

        QuantCard(borderColor = BotColors.Cyan.copy(alpha = 0.45f)) {
            SettingsSectionHeader(Icons.Filled.AutoAwesome, BotColors.Cyan, s.aiAutopilotTitle)
            SettingsToggleRow(Icons.Filled.AutoAwesome, BotColors.Cyan, s.aiAutoNewsGateToggle, cfg.aiAutoNewsGateEnabled) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.AI_NEWS_GATE, it)) }
            SettingsToggleRow(Icons.Filled.Shield, BotColors.Profit, s.aiPreEntryFilterToggle, cfg.aiPreEntryFilterEnabled) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.AI_PRE_ENTRY, it)) }
            SettingsToggleRow(Icons.Filled.Warning, BotColors.Warning, if (s.isVi) "Cho qua lệnh khi AI lỗi/timeout (Fail-Open)" else "Allow entry on AI timeout/error (Fail-Open)", cfg.aiFailOpenOnError) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.AI_FAIL_OPEN, it)) }
            SettingsToggleRow(Icons.Filled.VerifiedUser, BotColors.Warning, s.aiPositionWatcherToggle, cfg.aiPositionWatcherEnabled) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.AI_WATCHER, it)) }
            SettingsToggleRow(Icons.Filled.Science, BotColors.Accent, s.aiAutoTunerToggle, cfg.aiAutoTunerEnabled) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.AI_AUTO_TUNER, it)) }
            SettingsToggleRow(Icons.Filled.School, BotColors.Purple, s.aiPostTradeCoachToggle, cfg.aiPostTradeCoachEnabled) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.AI_COACH, it)) }
            HorizontalDivider(color = BotColors.Border, modifier = Modifier.padding(vertical = 6.dp))
            OutlinedButton(
                onClick = { onEvent(SettingsUiEvent.RequestClearAiMemory) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("settings_clear_ai_memory_btn"),
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, BotColors.Loss.copy(alpha = 0.65f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = BotColors.LossSoft,
                    contentColor = BotColors.Loss
                )
            ) {
                Icon(
                    imageVector = Icons.Filled.DeleteOutline,
                    contentDescription = if (s.isVi) "Xóa dữ liệu đã học của AI" else "Clear AI learned data",
                    tint = BotColors.Loss,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (s.isVi) "Xóa dữ liệu đã học của AI" else "Clear AI Learned Data",
                    color = BotColors.Loss,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp
                )
            }
        }

        QuantCard {
            SettingsSectionHeader(Icons.Filled.Shield, BotColors.Accent, s.riskCooldownGroup)
            SettingsStepperRow(Icons.Filled.Warning, BotColors.Loss, s.maxOpenRiskPct, maxOpenDraft, BigDecimal("0.05"), BigDecimal("0.05"), BigDecimal("5.00")) { maxOpenDraft = it }
            SettingsStepperRow(Icons.Filled.PieChart, BotColors.Accent, s.maxMarginPct, maxMarginDraft, BigDecimal("1.0"), BigDecimal("1.0"), BigDecimal("100.0")) { maxMarginDraft = it }
            SettingsStepperRow(Icons.Filled.SwapVert, BotColors.Profit, s.riskPerTradePct, riskTradeDraft, BigDecimal("0.05"), BigDecimal("0.05"), BigDecimal("5.00")) { riskTradeDraft = it }
            SettingsStepperRow(Icons.AutoMirrored.Filled.TrendingDown, BotColors.Loss, s.maxDrawdownLimitPct, maxDdDraft, BigDecimal("0.50"), BigDecimal("0.50"), BigDecimal("50.0")) { maxDdDraft = it }
            SettingsStepperRow(Icons.Filled.CalendarToday, BotColors.Warning, s.dailyLossLimitPct, dailyLossDraft, BigDecimal("0.25"), BigDecimal("0.25"), BigDecimal("25.0")) { dailyLossDraft = it }
            SettingsStepperRow(Icons.Filled.AccountBalanceWallet, BotColors.Accent, s.paperBalanceUsdt, paperBalDraft, BigDecimal("100"), BigDecimal("50"), BigDecimal("1000000")) { paperBalDraft = it }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { onEvent(SettingsUiEvent.UpdateRiskFields(maxOpenDraft, maxMarginDraft, riskTradeDraft, dailyLossDraft, maxDdDraft, paperBalDraft)) },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BotColors.Accent)
            ) {
                Icon(Icons.Filled.Save, null, tint = BotColors.Background, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(s.saveRiskRules, color = BotColors.Background, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }

        SettingsCollapsibleCard(
            icon = Icons.Filled.Tune, iconTint = BotColors.Purple,
            title = if (s.isVi) "Thông số Quant nâng cao & Overrides" else "Advanced Quant & Overrides",
            expanded = advExpanded, onToggleExpand = { advExpanded = !advExpanded }, testTag = "settings_advanced_quant_toggle"
        ) {
            SettingsToggleRow(Icons.Filled.Shield, BotColors.Profit, if (s.isVi) "Lọc Orderflow (OI/Taker/Funding)" else "Orderflow Filter", cfg.orderflowFilterEnabled) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.ORDERFLOW_FILTER, it)) }
            SettingsToggleRow(Icons.Filled.Balance, BotColors.Profit, if (s.isVi) "Lọc RS BTC & Né Funding (20p)" else "BTC RS & Funding Guard", cfg.rsFundingGuardEnabled) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.RS_FUNDING_GUARD, it)) }
            SettingsToggleRow(Icons.Filled.Bolt, BotColors.Purple, if (s.isVi) "Runner Mode (giãn TP/Trail ADX≥28)" else "Runner Mode (ADX≥28)", cfg.runnerModeEnabled) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.RUNNER_MODE, it)) }
            SettingsToggleRow(Icons.Filled.PieChart, BotColors.Warning, if (s.isVi) "Free-Roll & EV Sizing" else "Free-Roll & EV Sizing", cfg.freeRollRiskEnabled) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.FREE_ROLL_RISK, it)) }
            SettingsToggleRow(Icons.Filled.Shield, BotColors.Cyan, if (s.isVi) "Bỏ qua lệnh nếu ATR SL > trần SL" else "Skip trade if ATR SL > SL cap", cfg.skipIfSlExceedsCap) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.SKIP_IF_SL_EXCEEDS_CAP, it)) }
            SettingsToggleRow(Icons.Filled.Shield, BotColors.Cyan, if (s.isVi) "Chế độ chống bắt bài (SL+18%, Room-to-TP, CHOP)" else "Anti-Crowd Mode (SL+18%, Room-to-TP, CHOP)", cfg.antiCrowdMode) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.ANTI_CROWD_MODE, it)) }
            SettingsToggleRow(Icons.Filled.Balance, BotColors.Profit, if (s.isVi) "Chế độ theo dòng tiền lớn (Top trader, OI, Taker)" else "Smart Money Mode (Top trader, OI, Taker)", cfg.smartMoneyMode) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.SMART_MONEY_MODE, it)) }
            SettingsToggleRow(Icons.Filled.Bolt, BotColors.Accent, if (s.isVi) "Chế độ BTC Beta (beta ≥1.15, tự giảm size)" else "BTC Beta Mode (beta ≥1.15, beta sizing)", cfg.btcBetaMode) { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.BTC_BETA_MODE, it)) }
            HorizontalDivider(color = BotColors.Border, modifier = Modifier.padding(vertical = 4.dp))
            SettingsToggleRow(Icons.Filled.CalendarToday, BotColors.Cyan, if (s.isVi) "Alpha Tầng 1: Playbook theo phiên UTC & Funding" else "Alpha L1: UTC Session Playbook & Funding", cfg.sessionPlaybookEnabled, testTag = "toggle_alpha_session") { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.SESSION_PLAYBOOK, it)) }
            SettingsToggleRow(Icons.Filled.Warning, BotColors.Cyan, if (s.isVi) "Alpha Tầng 2: Tín hiệu Squeeze Trap & Post-Flush" else "Alpha L2: Squeeze Trap & Post-Flush Signals", cfg.crowdPainSignalsEnabled, testTag = "toggle_alpha_crowd_pain") { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.CROWD_PAIN_SIGNALS, it)) }
            SettingsToggleRow(Icons.Filled.Science, BotColors.Cyan, if (s.isVi) "Alpha Tầng 2: Bandit tự xoay trọng số chiến lược" else "Alpha L2: Bandit Strategy Weighting", cfg.banditWeightingEnabled, testTag = "toggle_alpha_bandit") { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.BANDIT_WEIGHTING, it)) }
            SettingsToggleRow(Icons.Filled.Bolt, BotColors.Cyan, if (s.isVi) "Alpha Tầng 2: BTC Lead-Lag (Alt Beta ≥1.3 trễ pha)" else "Alpha L2: BTC Lead-Lag (Beta ≥1.3 catch-up)", cfg.btcLeadLagEnabled, testTag = "toggle_alpha_btc_lead_lag") { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.BTC_LEAD_LAG, it)) }
            SettingsToggleRow(Icons.AutoMirrored.Filled.TrendingDown, BotColors.Warning, if (s.isVi) "Alpha Tầng 3: Early Thesis Decay (cắt kẹt 4 nến)" else "Alpha L3: Early Thesis Decay (4-bar cut)", cfg.earlyThesisDecayEnabled, testTag = "toggle_alpha_decay") { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.EARLY_THESIS_DECAY, it)) }
            SettingsToggleRow(Icons.Filled.AutoAwesome, BotColors.Profit, if (s.isVi) "Alpha Tầng 3: Nhồi Free-Roll (+0.5x khi BE xác nhận)" else "Alpha L3: Free-Roll Pyramiding (+0.5x post-BE)", cfg.pyramidingEnabled, testTag = "toggle_alpha_pyramid") { onEvent(SettingsUiEvent.ToggleSetting(BotToggle.PYRAMIDING, it)) }
            HorizontalDivider(color = BotColors.Border, modifier = Modifier.padding(vertical = 4.dp))
            SettingsInlineInputRow(Icons.Filled.Bolt, BotColors.Accent, if (s.isVi) "ATR tối thiểu (%)" else "Min ATR (%)", minAtr, "0.025") { minAtr = it }
            SettingsInlineInputRow(Icons.Filled.Bolt, BotColors.Warning, if (s.isVi) "ATR tối đa (%)" else "Max ATR (%)", maxAtr, "1.00") { maxAtr = it }
            SettingsInlineInputRow(Icons.Filled.Shield, BotColors.Loss, if (s.isVi) "Trần Stop-Loss (%)" else "Max SL Cap (%)", maxSl, "1.80") { maxSl = it }
            SettingsInlineInputRow(Icons.Filled.PieChart, BotColors.Accent, if (s.isVi) "Margin tối đa / lệnh (%)" else "Max Margin / Slot (%)", maxMarginSlot, "20") { maxMarginSlot = it }
            SettingsInlineInputRow(Icons.Filled.Balance, BotColors.Cyan, if (s.isVi) "Số lệnh cùng chiều tối đa" else "Max Same-Side", maxSameSide, "3") { maxSameSide = it }
            SettingsInlineInputRow(Icons.Filled.Warning, BotColors.Warning, if (s.isVi) "Hệ số phạt tương quan" else "Correlation Penalty", corrPenalty, "0.85") { corrPenalty = it }
            SettingsInlineInputRow(Icons.Filled.AccountBalanceWallet, BotColors.TextSecondary, if (s.isVi) "Trần cứng USDT/lệnh (0=tắt)" else "Hard Cap USDT (0=off)", hardCap, "0") { hardCap = it }
            SettingsInlineInputRow(Icons.Filled.Tune, BotColors.Profit, if (s.isVi) "SL ATR override" else "SL ATR override", slAtr, "1.35") { slAtr = it }
            SettingsInlineInputRow(Icons.Filled.Tune, BotColors.Profit, if (s.isVi) "RR override" else "RR override", rr, "1.0") { rr = it }
            Spacer(Modifier.height(6.dp))
            Button(
                onClick = { onEvent(SettingsUiEvent.UpdateAdvancedRules(minAtr, maxAtr, maxSl, maxMarginSlot, maxSameSide, corrPenalty, hardCap, slAtr, rr)) },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BotColors.Purple)
            ) {
                Icon(Icons.Filled.Save, null, tint = BotColors.Background, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (s.isVi) "Lưu thông số nâng cao" else "Save Advanced Rules", color = BotColors.Background, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }
    }
}

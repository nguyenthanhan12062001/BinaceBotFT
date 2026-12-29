package com.nexo.binance.feature.settings.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Balance
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.model.AiOverlayMode
import com.nexo.binance.feature.settings.api.SettingsUiEvent
import com.nexo.binance.feature.settings.api.SettingsUiState
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
internal fun SettingsAdvancedRulesCard(
    isVi: Boolean,
    st: SettingsUiState,
    onEvent: (SettingsUiEvent) -> Unit
) {
    val cfg = st.config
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

    QuantCard(borderColor = BotColors.Accent.copy(alpha = 0.45f)) {
        SettingsSectionHeader(
            Icons.Filled.Tune,
            BotColors.Accent,
            if (isVi) "Luật nâng cao & Khớp lệnh" else "Advanced Rules & Execution"
        )
        SettingsToggleRow(
            Icons.Filled.AutoAwesome,
            BotColors.Cyan,
            if (isVi) "Chế độ BOT AI (tắt = BOT THUẦN, 0 request Gemini)" else "BOT AI Mode (off = PURE BOT)",
            cfg.intelligenceMode == com.nexo.binance.core.model.BotIntelligenceMode.AI_HYBRID
        ) { onEvent(SettingsUiEvent.SetIntelligenceMode(if (it) com.nexo.binance.core.model.BotIntelligenceMode.AI_HYBRID else com.nexo.binance.core.model.BotIntelligenceMode.PURE_BOT)) }
        SettingsToggleRow(
            Icons.Filled.Shield,
            BotColors.Warning,
            if (isVi) "Tự về BOT THUẦN khi AI chạm trần/lỗi (Circuit Breaker)" else "Auto-fallback to Pure Bot on AI limit",
            cfg.autoFallbackToPureOnLimit
        ) { onEvent(SettingsUiEvent.SetAutoFallbackPure(it)) }
        SettingsToggleRow(
            Icons.Filled.AutoAwesome,
            BotColors.Purple,
            if (isVi) "Shadow AI (chấm điểm ngầm khi chạy BOT THUẦN)" else "Shadow AI (score silently in Pure mode)",
            cfg.shadowAiEnabled
        ) { onEvent(SettingsUiEvent.SetShadowAi(it)) }
        Text(
            text = if (isVi) "Hiển thị log suy luận AI trong app (kính mờ)" else "In-App AI Reasoning Overlay",
            color = BotColors.TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AiOverlayMode.entries.forEach { mode ->
                val active = cfg.aiOverlayMode == mode
                val label = when (mode) {
                    AiOverlayMode.FLOATING_PET -> if (isVi) "Bóng nổi" else "Pet Orb"
                    AiOverlayMode.COLLAPSIBLE_BAR -> if (isVi) "Thanh gập" else "Mini Bar"
                    AiOverlayMode.OFF -> if (isVi) "Tắt" else "Off"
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
                    Text(
                        text = label,
                        color = if (active) BotColors.Cyan else BotColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        SettingsToggleRow(
            Icons.Filled.AutoAwesome,
            BotColors.Cyan,
            if (isVi) "Regime Routing + Signal Score (ưu tiên theo thị trường & trí nhớ AI)" else "Regime Routing + Signal Score",
            cfg.regimeRoutingEnabled
        ) { onEvent(SettingsUiEvent.SetRegimeRouting(it)) }
        SettingsToggleRow(
            Icons.Filled.SwapVert,
            BotColors.Profit,
            if (isVi) "Đặt lệnh LIMIT_MAKER GTX thật (Chasing 2 nhịp)" else "True Post-Only LIMIT_MAKER (GTX, 2x Chase)",
            cfg.postOnlyMakerEnabled
        ) { onEvent(SettingsUiEvent.SetPostOnlyMaker(it)) }
        SettingsToggleRow(
            Icons.Filled.Bolt,
            BotColors.Cyan,
            if (isVi) "Khớp MARKET nếu GTX quá giờ & spread ≤ 0.08%" else "Market fallback on GTX timeout (spread ≤ 0.08%)",
            cfg.marketFallbackOnTimeoutEnabled
        ) { onEvent(SettingsUiEvent.SetMarketFallbackOnTimeout(it)) }

        Text(
            text = if (isVi) "Nhóm 1 — Tối ưu hiệu suất (mặc định bật, không tăng rủi ro)" else "Group 1 — Edge & Fee Optimization (Default ON)",
            color = BotColors.Profit,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
        )
        SettingsToggleRow(
            Icons.Filled.SwapVert,
            BotColors.Profit,
            if (isVi) "TP Maker (tính phí 0.02% / trượt giá 0 khi khớp TP)" else "Maker TP Exit (0.02% fee, 0 slip)",
            cfg.makerTpEnabled
        ) { onEvent(SettingsUiEvent.SetMakerTp(it)) }
        SettingsToggleRow(
            Icons.Filled.Shield,
            BotColors.Profit,
            if (isVi) "Lọc Orderflow thuần (chặn crowding OI / Taker / 7d Funding)" else "Pure Orderflow Filter (OI/Taker/Funding)",
            cfg.orderflowFilterEnabled
        ) { onEvent(SettingsUiEvent.SetOrderflowFilter(it)) }
        SettingsToggleRow(
            Icons.Filled.Balance,
            BotColors.Profit,
            if (isVi) "Lọc RS so với BTC & né giờ chốt Funding (20 phút)" else "BTC RS & Funding Window Guard",
            cfg.rsFundingGuardEnabled
        ) { onEvent(SettingsUiEvent.SetRsFundingGuard(it)) }

        Text(
            text = if (isVi) "Nhóm 2 — Tăng lợi nhuận (tùy chọn riêng, biến động cao hơn)" else "Group 2 — Upside Mode (Opt-in, Higher Variance)",
            color = BotColors.Purple,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
        )
        SettingsToggleRow(
            Icons.Filled.Bolt,
            BotColors.Purple,
            if (isVi) "Runner Mode (BE +1R, chốt 35% +1.5R, giãn trail/TP khi ADX≥28)" else "Runner Mode (35% @ +1.5R, ADX≥28 trail/TP)",
            cfg.runnerModeEnabled
        ) { onEvent(SettingsUiEvent.SetRunnerMode(it)) }
        SettingsToggleRow(
            Icons.Filled.PieChart,
            BotColors.Warning,
            if (isVi) "Free-Roll & EV Sizing (trừ lệnh đã BE khỏi risk, boost 1.0–1.25x)" else "Free-Roll Risk & EV Sizing (1.0–1.25x)",
            cfg.freeRollRiskEnabled
        ) { onEvent(SettingsUiEvent.SetFreeRollRisk(it)) }

        SettingsInlineInputRow(
            Icons.Filled.Bolt, BotColors.Accent,
            if (isVi) "ATR tối thiểu (%)" else "Min ATR Base (%)",
            minAtr, "0.05", isSecret = false
        ) { minAtr = it }
        SettingsInlineInputRow(
            Icons.Filled.Bolt, BotColors.Warning,
            if (isVi) "ATR tối đa (%)" else "Max ATR Base (%)",
            maxAtr, "0.70", isSecret = false
        ) { maxAtr = it }
        SettingsInlineInputRow(
            Icons.Filled.Shield, BotColors.Loss,
            if (isVi) "Trần Stop-Loss (%)" else "Max SL Cap (%)",
            maxSl, "1.80", isSecret = false
        ) { maxSl = it }
        SettingsInlineInputRow(
            Icons.Filled.PieChart, BotColors.Accent,
            if (isVi) "Margin tối đa / lệnh (%)" else "Max Margin / Slot (%)",
            maxMarginSlot, "25", isSecret = false
        ) { maxMarginSlot = it }
        SettingsInlineInputRow(
            Icons.Filled.Balance, BotColors.Cyan,
            if (isVi) "Số lệnh cùng chiều tối đa" else "Max Same-Side Positions",
            maxSameSide, "2", isSecret = false
        ) { maxSameSide = it }
        SettingsInlineInputRow(
            Icons.Filled.Warning, BotColors.Warning,
            if (isVi) "Hệ số phạt tương quan" else "Correlation Penalty",
            corrPenalty, "0.6", isSecret = false
        ) { corrPenalty = it }
        SettingsInlineInputRow(
            Icons.Filled.AccountBalanceWallet, BotColors.TextSecondary,
            if (isVi) "Trần cứng USDT/lệnh (0 = không giới hạn)" else "Hard Margin Cap USDT (0 = none)",
            hardCap, "0", isSecret = false
        ) { hardCap = it }
        SettingsInlineInputRow(
            Icons.Filled.Tune, BotColors.Profit,
            if (isVi) "SL ATR override (trống = mặc định khung)" else "SL ATR override (blank = profile)",
            slAtr, "2.5", isSecret = false
        ) { slAtr = it }
        SettingsInlineInputRow(
            Icons.Filled.Tune, BotColors.Profit,
            if (isVi) "RR override (trống = mặc định khung)" else "RR override (blank = profile)",
            rr, "1.8", isSecret = false
        ) { rr = it }

        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                onEvent(
                    SettingsUiEvent.UpdateAdvancedRules(
                        minAtrPct = minAtr,
                        maxAtrPct = maxAtr,
                        maxSlPct = maxSl,
                        maxMarginFractionPct = maxMarginSlot,
                        maxSameSide = maxSameSide,
                        correlationPenalty = corrPenalty,
                        hardMarginCapUsdt = hardCap,
                        slAtrOverride = slAtr,
                        rrOverride = rr
                    )
                )
            },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(999.dp),
            colors = ButtonDefaults.buttonColors(containerColor = BotColors.Accent)
        ) {
            Icon(Icons.Filled.Save, null, tint = BotColors.Background, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                if (isVi) "Lưu luật nâng cao" else "Save Advanced Rules",
                color = BotColors.Background,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp
            )
        }
    }
}

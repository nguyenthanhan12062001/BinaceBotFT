package com.nexo.binance.feature.dashboard.impl

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.BotIntelligenceMode
import com.nexo.binance.feature.dashboard.api.DashboardUiEvent
import com.nexo.binance.feature.dashboard.api.DashboardUiState

@Composable
internal fun DashboardModeStatusCard(
    st: DashboardUiState,
    onEvent: (DashboardUiEvent) -> Unit
) {
    val isPure = st.config.intelligenceMode == BotIntelligenceMode.PURE_BOT
    val border = when {
        st.aiBreakerTripped && !isPure -> BotColors.Warning
        isPure -> BotColors.Accent.copy(alpha = 0.55f)
        else -> BotColors.Cyan.copy(alpha = 0.55f)
    }
    val pillColor = when {
        st.aiBreakerTripped && !isPure -> BotColors.Warning
        isPure -> BotColors.Accent
        else -> BotColors.Cyan
    }
    val nextMode = if (isPure) BotIntelligenceMode.AI_HYBRID else BotIntelligenceMode.PURE_BOT

    QuantCard(borderColor = border, containerColor = BotColors.SurfaceTerminal) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatusPill(st.aiEffectiveModeLabel, pillColor)
            OutlinedButton(
                onClick = { onEvent(DashboardUiEvent.SetIntelligenceMode(nextMode)) },
                border = BorderStroke(1.dp, pillColor.copy(alpha = 0.7f))
            ) {
                Text(
                    if (isPure) "Bật BOT AI" else "Về BOT THUẦN",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = pillColor,
                    maxLines = 1
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        val makerPct = if (st.makerAttempts > 0) "${st.makerFills * 100 / st.makerAttempts}% (${st.makerFills}/${st.makerAttempts})" else "-"
        val quotaLine = if (st.aiDailyQuotaText.isNotBlank()) st.aiDailyQuotaText else st.aiQuotaStatus.ifBlank { "Quota: -" }
        Text(
            text = "Quota: $quotaLine • Maker Fill: $makerPct",
            fontFamily = MonoFontFamily,
            fontSize = 10.sp,
            color = BotColors.TextSecondary
        )
        if (st.shadowStatsText.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(st.shadowStatsText, fontFamily = MonoFontFamily, fontSize = 10.sp, color = BotColors.Purple)
        }
        if (!st.ufrWarning.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text("UFR cảnh báo: ${st.ufrWarning}", fontFamily = MonoFontFamily, fontSize = 10.sp, color = BotColors.Warning)
        }
        if (st.aiBreakerTripped && !isPure) {
            Spacer(Modifier.height(6.dp))
            val remTxt = when {
                st.aiBreakerRemainingSec < 0 -> "Cần sửa API key"
                st.aiBreakerRemainingSec >= 60 -> "còn ${st.aiBreakerRemainingSec / 60}p${st.aiBreakerRemainingSec % 60}s"
                else -> "còn ${st.aiBreakerRemainingSec}s"
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Ngắt AI: ${st.aiBreakerReason} ($remTxt)",
                    fontSize = 10.sp,
                    color = BotColors.Warning,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = { onEvent(DashboardUiEvent.ResetAiBreaker) },
                    border = BorderStroke(1.dp, BotColors.Warning)
                ) {
                    Text("Mở lại", fontSize = 10.sp, color = BotColors.Warning, maxLines = 1)
                }
            }
        }
    }
}

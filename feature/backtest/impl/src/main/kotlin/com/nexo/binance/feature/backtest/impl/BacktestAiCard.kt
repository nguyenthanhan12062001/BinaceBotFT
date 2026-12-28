package com.nexo.binance.feature.backtest.impl

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.feature.backtest.api.BacktestUiEvent
import com.nexo.binance.feature.backtest.api.BacktestUiState

@Composable
internal fun BacktestAiPromptCard(
    s: BotStrings,
    st: BacktestUiState,
    onEvent: (BacktestUiEvent) -> Unit
) {
    QuantCard(borderColor = BotColors.Cyan.copy(alpha = 0.55f)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = BotColors.Cyan, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("AI Backtest Copilot", style = MaterialTheme.typography.titleSmall, color = BotColors.Cyan, fontWeight = FontWeight.Bold)
            }
            StatusPill("AUTO", BotColors.Cyan)
        }
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = st.aiPrompt,
            onValueChange = { onEvent(BacktestUiEvent.UpdateAiPrompt(it)) },
            placeholder = { Text(s.aiPromptPlaceholder, fontSize = 11.sp, color = BotColors.TextMuted) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodySmall.copy(color = BotColors.TextPrimary, fontSize = 12.sp),
            shape = RoundedCornerShape(10.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = BotColors.Cyan,
                unfocusedBorderColor = BotColors.Border,
                focusedContainerColor = BotColors.SurfaceTerminal,
                unfocusedContainerColor = BotColors.SurfaceTerminal
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("backtest_ai_prompt_input")
        )
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onEvent(BacktestUiEvent.RunAiConfiguredBacktest) },
                enabled = st.aiPrompt.isNotBlank() && !st.isAiWorking && !st.isRunning,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("backtest_ai_run_btn"),
                colors = ButtonDefaults.buttonColors(containerColor = BotColors.Cyan)
            ) {
                if (st.isAiWorking) {
                    CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = BotColors.Background)
                } else {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = BotColors.Background, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(4.dp))
                Text(if (st.isAiWorking) s.analyzingAi else s.aiConfigureRunBtn, color = BotColors.Background, fontWeight = FontWeight.Bold, fontSize = 11.sp, maxLines = 1)
            }
            if (st.result != null || st.gridCandidates.isNotEmpty()) {
                OutlinedButton(
                    onClick = { onEvent(BacktestUiEvent.ReviewBacktestWithAi) },
                    enabled = !st.isAiWorking && !st.isRunning,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("backtest_ai_review_btn"),
                    border = BorderStroke(1.dp, BotColors.Accent)
                ) {
                    Text(s.aiReviewBtn, color = BotColors.Accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
        st.aiErrorText?.let { err ->
            Spacer(Modifier.height(6.dp))
            Text(err, fontSize = 11.sp, color = BotColors.Loss)
        }
        st.appliedBanner?.let { msg ->
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = BotColors.Profit, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(5.dp))
                Text("${s.appliedToBotMsg} ($msg)", fontSize = 11.sp, color = BotColors.Profit, fontFamily = MonoFontFamily)
            }
        }
    }
}

@Composable
internal fun BacktestAiAdviceCard(
    s: BotStrings,
    st: BacktestUiState
) {
    val advice = st.aiAdvice ?: return
    QuantCard(borderColor = BotColors.Purple.copy(alpha = 0.65f), containerColor = BotColors.SurfaceTerminal) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(s.aiReviewTitle, style = MaterialTheme.typography.titleSmall, color = BotColors.Cyan, fontWeight = FontWeight.Bold)
            advice.recommendedCandidateIndex?.let { idx ->
                StatusPill("Pick #${idx + 1}", BotColors.Profit)
            }
        }
        if (advice.summaryVi.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(advice.summaryVi, fontSize = 12.sp, color = BotColors.TextPrimary)
        }
        if (advice.overfittingWarningVi.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text("⚠ Overfitting: ${advice.overfittingWarningVi}", fontSize = 11.sp, color = BotColors.Warning)
        }
        if (advice.suggestedActionVi.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text("→ ${advice.suggestedActionVi}", fontSize = 11.sp, color = BotColors.Profit)
        }
    }
}

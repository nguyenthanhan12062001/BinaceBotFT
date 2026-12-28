package com.nexo.binance.feature.chart.impl

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.BotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.AiMarketBias
import com.nexo.binance.core.model.AiRiskLevel
import com.nexo.binance.feature.chart.api.ChartUiEvent
import com.nexo.binance.feature.chart.api.ChartUiState

@Composable
internal fun ChartAiCopilotSection(
    s: BotStrings,
    st: ChartUiState,
    onEvent: (ChartUiEvent) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Button(
            onClick = { onEvent(ChartUiEvent.AnalyzeChartWithAi) },
            enabled = !st.isAnalyzingAi,
            modifier = Modifier
                .weight(1.2f)
                .height(48.dp)
                .testTag("chart_ai_analyze_btn"),
            colors = ButtonDefaults.buttonColors(containerColor = BotColors.Cyan)
        ) {
            if (st.isAnalyzingAi) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = BotColors.Background)
            } else {
                Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = BotColors.Background, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (st.isAnalyzingAi) s.analyzingAi else s.analyzeChartAiBtn,
                color = BotColors.Background,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                maxLines = 1
            )
        }

        OutlinedButton(
            onClick = { onEvent(ChartUiEvent.RefreshNewsGate) },
            enabled = !st.isAnalyzingAi,
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .testTag("chart_news_gate_btn"),
            border = BorderStroke(1.dp, BotColors.Accent)
        ) {
            Icon(Icons.Filled.Newspaper, contentDescription = null, tint = BotColors.Accent, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(5.dp))
            Text(s.refreshNewsGateBtn, color = BotColors.Accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }

    st.aiError?.let { err ->
        QuantCard(borderColor = BotColors.Loss, containerColor = BotColors.LossSoft) {
            Text(err, fontSize = 11.sp, color = BotColors.Loss)
        }
    }

    st.aiNewsGate?.let { gate ->
        val riskColor = when (gate.riskLevel) {
            AiRiskLevel.HIGH -> BotColors.Loss
            AiRiskLevel.ELEVATED -> BotColors.Warning
            AiRiskLevel.NORMAL -> BotColors.Profit
        }
        QuantCard(borderColor = riskColor.copy(alpha = 0.65f), containerColor = BotColors.SurfaceTerminal) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                val macroSuffix = if (gate.macroCount > 0) " • ${gate.macroCount} tin 3-30d" else ""
                Text("${s.multiSourceNewsTitle} (${gate.sourceCount} feeds$macroSuffix)", style = MaterialTheme.typography.titleSmall, color = BotColors.Cyan, fontWeight = FontWeight.Bold)
                StatusPill("${gate.riskLevel.name} • ${gate.sentiment.name}", riskColor)
            }
            if (gate.summaryVi.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(gate.summaryVi, fontSize = 11.sp, color = BotColors.TextPrimary)
            }
            if (gate.reasonsVi.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                gate.reasonsVi.forEach { r ->
                    Text("• $r", fontSize = 10.sp, color = BotColors.TextSecondary)
                }
            }
        }
    }

    st.aiAnalysis?.let { ai ->
        val biasColor = when (ai.bias) {
            AiMarketBias.BULLISH -> BotColors.Profit
            AiMarketBias.BEARISH -> BotColors.Loss
            AiMarketBias.NEUTRAL -> BotColors.Warning
        }
        QuantCard(borderColor = BotColors.Cyan.copy(alpha = 0.60f)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("${s.aiChartSummaryTitle} • ${ai.symbol}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                StatusPill("${ai.bias.name} ${ai.confidence}%", biasColor)
            }
            if (ai.summaryVi.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(ai.summaryVi, fontSize = 12.sp, color = BotColors.TextPrimary)
            }
            if (ai.keyLevelsVi.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text("${s.keyLevelsLabel}: ${ai.keyLevelsVi}", fontSize = 11.sp, color = BotColors.Accent, fontFamily = MonoFontFamily)
            }
            if (ai.newsImpactVi.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text("${s.newsImpactLabel}: ${ai.newsImpactVi}", fontSize = 11.sp, color = BotColors.TextSecondary)
            }
            if (ai.riskNoteVi.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text("⚠ ${ai.riskNoteVi}", fontSize = 10.sp, color = BotColors.Warning)
            }
            if (ai.headlines.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                HorizontalDivider(color = BotColors.Border)
                Spacer(Modifier.height(6.dp))
                val macroInfo = if (ai.macroCount > 0) " | ${ai.macroCount} macro 3-30d" else ""
                Text("${s.multiSourceNewsTitle} (${ai.sourceCount}$macroInfo)", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = BotColors.TextSecondary)
                Spacer(Modifier.height(4.dp))
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    ai.headlines.take(10).forEach { h ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(BotColors.SurfaceTerminal)
                                .border(1.dp, BotColors.Border, RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            val badge = if (h.ageTag.isNotBlank()) "${h.source}·${h.ageTag}" else h.source
                            Text(
                                text = badge,
                                fontSize = 9.sp,
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                color = if (h.ageTag.endsWith("d")) BotColors.Warning else BotColors.Cyan
                            )
                            Text(
                                text = h.title,
                                fontSize = 10.sp,
                                color = BotColors.TextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

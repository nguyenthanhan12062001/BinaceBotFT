package com.nexo.binance.feature.history.impl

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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.nexo.binance.feature.history.api.HistoryUiEvent
import com.nexo.binance.feature.history.api.HistoryUiState

@Composable
internal fun HistoryAiCoachCard(
    s: BotStrings,
    st: HistoryUiState,
    onEvent: (HistoryUiEvent) -> Unit
) {
    QuantCard(
        borderColor = BotColors.Cyan.copy(alpha = 0.50f),
        containerColor = BotColors.SurfaceTerminal
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = BotColors.Cyan, modifier = Modifier.size(18.dp))
                Text(s.aiCoachTitle, style = MaterialTheme.typography.titleSmall, color = BotColors.Cyan, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = { onEvent(HistoryUiEvent.AuditTradesWithAi) },
                enabled = !st.isAuditingTrades && st.trades.isNotEmpty(),
                modifier = Modifier.height(48.dp).testTag("history_ai_audit_btn"),
                border = BorderStroke(1.dp, BotColors.Cyan)
            ) {
                Text(
                    if (st.isAuditingTrades) s.analyzingAi else s.aiAuditTradesBtn,
                    fontSize = 11.sp,
                    color = BotColors.Cyan,
                    maxLines = 1
                )
            }
        }

        st.auditError?.let { err ->
            Spacer(Modifier.height(6.dp))
            Text(err, fontSize = 11.sp, color = BotColors.Loss)
        }

        val audit = st.aiAudit
        if (audit != null) {
            Spacer(Modifier.height(8.dp))
            if (audit.summaryVi.isNotBlank()) Text(audit.summaryVi, fontSize = 11.sp, color = BotColors.TextPrimary)
            if (audit.rootCauseVi.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text("${s.aiCoachRootCauseLabel}: ${audit.rootCauseVi}", fontSize = 11.sp, color = BotColors.Warning)
            }
            if (audit.recommendationVi.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(audit.recommendationVi, fontSize = 11.sp, color = BotColors.Profit)
            }
            audit.learnedRuleVi?.let { rule ->
                Spacer(Modifier.height(4.dp))
                Text("★ $rule", fontSize = 10.sp, color = BotColors.Cyan)
            }
            val tags = buildList {
                audit.suggestedInterval?.let { add("TF $it") }
                audit.suggestedStrategies?.takeIf { it.isNotEmpty() }?.let { list -> add(list.joinToString("+") { it.shortCode }) }
                audit.suggestedMaker?.let { add(if (it) "MAKER" else "TAKER") }
            }
            if (tags.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    tags.forEach { StatusPill(it, BotColors.Accent) }
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { onEvent(HistoryUiEvent.ApplyAuditAdvice) },
                    modifier = Modifier.fillMaxWidth().height(48.dp).testTag("history_ai_apply_btn"),
                    colors = ButtonDefaults.buttonColors(containerColor = BotColors.Profit)
                ) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = BotColors.Background, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (st.auditApplied) s.appliedToBotMsg else s.aiApplyCoachBtn,
                        color = BotColors.Background,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }
            }
        } else if (st.trades.isEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(s.noDataYet, fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.TextMuted)
        }

        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = BotColors.Border)
        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.Psychology, contentDescription = null, tint = BotColors.Purple, modifier = Modifier.size(16.dp))
                Text("${s.aiLongTermMemoryTitle} (${st.aiMemories.size})", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = BotColors.TextPrimary)
            }
            if (st.aiMemories.isNotEmpty()) {
                TextButton(
                    onClick = { onEvent(HistoryUiEvent.ClearMemories) },
                    modifier = Modifier.height(48.dp).testTag("history_ai_memory_clear_btn")
                ) {
                    Text(s.clearMemoryBtn, fontSize = 11.sp, color = BotColors.Loss)
                }
            }
        }

        if (st.aiMemories.isEmpty()) {
            Text(s.aiMemoryEmptyHint, fontSize = 10.sp, color = BotColors.TextMuted)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                st.aiMemories.take(10).forEach { mem ->
                    val pillColor = when (mem.category) {
                        "MISTAKE" -> BotColors.Loss
                        "REGIME_RULE" -> BotColors.Profit
                        "MACRO_THESIS" -> BotColors.Warning
                        else -> BotColors.Cyan
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(BotColors.Surface)
                            .border(1.dp, BotColors.Border, RoundedCornerShape(8.dp))
                            .padding(start = 8.dp, top = 4.dp, bottom = 4.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                StatusPill(mem.category, pillColor)
                                Text(
                                    "${mem.symbol}/${mem.strategyTag} • ${mem.confidence}% • x${mem.hitCount}",
                                    fontSize = 9.sp,
                                    fontFamily = MonoFontFamily,
                                    color = BotColors.TextSecondary
                                )
                            }
                            Text(mem.lessonVi, fontSize = 10.sp, color = BotColors.TextPrimary)
                        }
                        IconButton(
                            onClick = { onEvent(HistoryUiEvent.DeleteMemory(mem.id)) },
                            modifier = Modifier.testTag("history_ai_memory_del_${mem.id}")
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = s.clearMemoryBtn, tint = BotColors.TextMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}

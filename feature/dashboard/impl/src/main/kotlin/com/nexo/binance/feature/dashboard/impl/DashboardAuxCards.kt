package com.nexo.binance.feature.dashboard.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.i18n.BotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.feature.dashboard.api.DashboardUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max

@Composable
internal fun DashboardStrategyBreakdownCard(st: DashboardUiState, s: BotStrings) {
    QuantCard {
        Text(s.portfolioBreakdown, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        val maxAbs = max(1.0, st.strategyBreakdown.values.maxOfOrNull { abs(it) } ?: 1.0)
        val palette = mapOf(
            StrategyId.TREND to BotColors.Profit,
            StrategyId.MOMENTUM to BotColors.Accent,
            StrategyId.MEAN_REVERSION to BotColors.Purple,
            StrategyId.SQUEEZE to BotColors.Cyan,
            StrategyId.LIQUIDITY_SWEEP to BotColors.Warning,
            StrategyId.VWAP_REVERSION to BotColors.Profit,
            StrategyId.VOLATILITY_SPIKE to BotColors.Loss,
            StrategyId.SESSION_ORB to BotColors.Cyan,
            StrategyId.PAIR_SPREAD to BotColors.Purple
        )
        StrategyId.entries.filter { it != StrategyId.EXTERNAL }.forEach { id ->
            val color = palette[id] ?: BotColors.Accent
            val v = st.strategyBreakdown[id] ?: 0.0
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(id.displayLabel, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(72.dp))
                LinearProgressIndicator(
                    progress = { (abs(v) / maxAbs).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(50)),
                    color = if (v >= 0) color else BotColors.Loss,
                    trackColor = BotColors.Border
                )
                Text(
                    DecimalMath.formatUsdt(v, true),
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = if (v >= 0) BotColors.Profit else BotColors.Loss
                )
            }
        }
    }
}

@Composable
internal fun DashboardRecentEventsCard(
    st: DashboardUiState,
    s: BotStrings,
    onOpenLogs: () -> Unit
) {
    QuantCard {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(s.recentEvents, style = MaterialTheme.typography.titleMedium)
            Text(s.navLogs, style = MaterialTheme.typography.bodySmall, color = BotColors.Accent, modifier = Modifier.clickable { onOpenLogs() }.padding(4.dp))
        }
        Spacer(Modifier.height(6.dp))
        if (st.recentEvents.isEmpty()) {
            Text(s.noDataYet, style = MaterialTheme.typography.bodySmall, color = BotColors.TextMuted)
        } else {
            val fmt = SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getDefault() }
            st.recentEvents.forEach { ev ->
                val stripe = when {
                    ev.isTradeEvent -> BotColors.Profit
                    ev.level == LogLevel.CRITICAL -> BotColors.Loss
                    ev.level == LogLevel.WARN -> BotColors.Warning
                    else -> BotColors.Accent
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.width(3.dp).height(18.dp).background(stripe, RoundedCornerShape(2.dp)))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${fmt.format(Date(ev.timestampMs))} • ${ev.message}",
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = BotColors.TextSecondary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
internal fun DashboardAiAutopilotCard(st: DashboardUiState, s: BotStrings) {
    val activeFlags = buildList {
        if (st.config.aiPreEntryFilterEnabled) add("Pre-Entry")
        if (st.config.aiPositionWatcherEnabled) add("Watcher")
        if (st.config.aiAutoTunerEnabled) add("Auto-Tuner")
        if (st.config.aiPostTradeCoachEnabled) add("Coach")
        if (st.config.smartScannerEnabled) add("Scanner")
    }
    if (activeFlags.isEmpty() && st.aiQuotaStatus.isBlank() && st.aiRegimeProposal == null && st.smartScannerPicks.isEmpty()) return

    QuantCard(borderColor = BotColors.Cyan.copy(alpha = 0.45f), containerColor = BotColors.SurfaceTerminal) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(s.aiAutopilotTitle, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = BotColors.Cyan)
            if (st.aiQuotaStatus.isNotBlank()) {
                Text(st.aiQuotaStatus, fontSize = 9.sp, fontFamily = MonoFontFamily, color = BotColors.TextMuted)
            }
        }
        if (activeFlags.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(activeFlags.joinToString(" • "), fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.Profit)
        }
        st.aiRegimeProposal?.let { prop ->
            Spacer(Modifier.height(4.dp))
            val tag = if (prop.applied) "APPLIED" else "SKIPPED"
            Text(
                "Tuner [$tag | ${prop.regimeLabel}]: ${prop.targetInterval} | ${prop.targetStrategies.joinToString { it.shortCode }}${prop.verifiedPf?.let { " | PF=${String.format(Locale.US, "%.2f", it)}" }.orEmpty()}",
                fontSize = 10.sp,
                fontFamily = MonoFontFamily,
                color = if (prop.applied) BotColors.Profit else BotColors.TextSecondary
            )
        }
        if (st.smartScannerPicks.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                "Top Picks: " + st.smartScannerPicks.joinToString(" | ") { "${it.symbol} (${it.reason})" },
                fontSize = 9.sp,
                fontFamily = MonoFontFamily,
                color = BotColors.Accent
            )
        }
    }
}

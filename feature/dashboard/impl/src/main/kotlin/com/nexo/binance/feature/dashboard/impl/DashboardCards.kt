package com.nexo.binance.feature.dashboard.impl

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.designsystem.components.GuardMeter
import com.nexo.binance.core.designsystem.components.PositionRangeBar
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.BotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.feature.dashboard.api.DashboardUiEvent
import com.nexo.binance.feature.dashboard.api.DashboardUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max

@Composable
internal fun DashboardHeroEquityCard(
    st: DashboardUiState,
    s: BotStrings,
    dayDeltaUsdt: Double,
    dayDeltaPct: Double,
    ddPct: Double,
    maxDayLossPct: Double,
    maxDdPct: Double
) {
    QuantCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1.35f)) {
                Text(s.equity, style = MaterialTheme.typography.bodySmall, color = BotColors.TextSecondary)
                Text(
                    text = "${DecimalMath.formatUsdt(st.equity)} USDT",
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 22.sp,
                    color = BotColors.TextPrimary
                )
                Text(
                    text = "${s.realized} ${DecimalMath.formatUsdt(st.realizedBalance)} • uPnL ${DecimalMath.formatUsdt(st.unrealizedPnl, true)}",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = if (st.unrealizedPnl >= 0.0) BotColors.Profit else BotColors.Loss
                )
            }
            Column(modifier = Modifier.weight(0.95f), horizontalAlignment = Alignment.End) {
                Text(s.dayPnl, style = MaterialTheme.typography.bodySmall, color = BotColors.TextSecondary)
                Text(
                    text = DecimalMath.formatPct(dayDeltaPct, true),
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = if (dayDeltaPct >= 0.0) BotColors.Profit else BotColors.Loss
                )
                Text(
                    text = "(${DecimalMath.formatUsdt(dayDeltaUsdt, true)})",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = if (dayDeltaUsdt >= 0.0) BotColors.Profit else BotColors.Loss
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1.55f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                val dayLossUsed = (-dayDeltaPct).coerceAtLeast(0.0).let { if (abs(it) < 0.0001) 0.0 else it }
                GuardMeter(
                    label = s.dayLoss,
                    valueText = "${DecimalMath.formatPct(dayLossUsed)} / ${DecimalMath.formatPct(maxDayLossPct)}",
                    progress = (dayLossUsed / max(0.01, maxDayLossPct)).toFloat(),
                    barColor = if (dayLossUsed > maxDayLossPct * 0.7) BotColors.Loss else BotColors.Profit
                )
                GuardMeter(
                    label = s.drawdown,
                    valueText = "${DecimalMath.formatPct(ddPct)} / ${DecimalMath.formatPct(maxDdPct)}",
                    progress = (ddPct / max(0.01, maxDdPct)).toFloat(),
                    barColor = if (ddPct > maxDdPct * 0.6) BotColors.Warning else BotColors.Accent
                )
                GuardMeter(
                    label = s.trades,
                    valueText = "${st.tradesToday} / ${st.config.maxDailyTrades}",
                    progress = st.tradesToday.toFloat() / max(1, st.config.maxDailyTrades),
                    barColor = BotColors.Purple
                )
            }
            Column(
                modifier = Modifier.weight(0.65f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(s.lossStreak, style = MaterialTheme.typography.bodySmall, color = BotColors.TextSecondary)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    val maxL = st.config.maxConsecutiveLosses.coerceAtLeast(1)
                    repeat(maxL.coerceAtMost(5)) { idx ->
                        val filled = idx < st.consecutiveLosses
                        val color = when {
                            !filled -> Color.Transparent
                            st.consecutiveLosses >= maxL -> BotColors.Loss
                            else -> BotColors.Warning
                        }
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(color)
                                .border(1.5.dp, if (filled) color else BotColors.BorderStrong, CircleShape)
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "(${st.consecutiveLosses}/${st.config.maxConsecutiveLosses})",
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = if (st.consecutiveLosses == 0) BotColors.TextSecondary else BotColors.Warning
                )
                if (st.cooldownRemainingSec > 0) {
                    Text(
                        text = "${st.cooldownRemainingSec / 60}m${"%02d".format(st.cooldownRemainingSec % 60)}s",
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = BotColors.Warning
                    )
                }
            }
        }
    }
}

@Composable
internal fun DashboardRiskExposureCard(
    st: DashboardUiState,
    s: BotStrings,
    maxOpenRiskPct: Double?,
    maxMarginPct: Double?
) {
    val profile = st.config.activeProfile
    QuantCard {
        Text(s.portfolioRisk, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GuardMeter(
                label = s.openRisk,
                valueText = "${DecimalMath.formatPct(st.openRiskPctUsed)} / ${maxOpenRiskPct?.let { DecimalMath.formatPct(it) } ?: "UNSET"}",
                progress = if (maxOpenRiskPct != null && maxOpenRiskPct > 0.0) (st.openRiskPctUsed / maxOpenRiskPct).toFloat() else 1f,
                barColor = if (maxOpenRiskPct == null) BotColors.Loss else BotColors.Profit,
                modifier = Modifier.weight(1f)
            )
            GuardMeter(
                label = s.margin,
                valueText = "${DecimalMath.formatPct(st.marginPctUsed)} / ${maxMarginPct?.let { DecimalMath.formatPct(it) } ?: "UNSET"}",
                progress = if (maxMarginPct != null && maxMarginPct > 0.0) (st.marginPctUsed / maxMarginPct).toFloat() else 1f,
                barColor = if (maxMarginPct == null) BotColors.Loss else BotColors.Accent,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("LONG ${st.longCount}/${st.config.maxSameSidePositions}", fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.Profit)
            Text("SHORT ${st.shortCount}/${st.config.maxSameSidePositions}", fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.Loss)
        }
        Spacer(Modifier.height(4.dp))
        val totalSide = max(1, st.longCount + st.shortCount)
        Row(modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)).background(BotColors.Border)) {
            if (st.longCount > 0) Box(Modifier.weight(st.longCount.toFloat() / totalSide).height(5.dp).background(BotColors.Profit))
            if (st.shortCount > 0) Box(Modifier.weight(st.shortCount.toFloat() / totalSide).height(5.dp).background(BotColors.Loss))
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill("${profile.signalInterval}→${profile.trendInterval}", BotColors.Accent)
            StatusPill("HEDGE • ISO ${st.config.leverage}x", BotColors.Purple)
            StatusPill(if (st.config.breakevenEnabled) "BE ON" else "BE OFF", if (st.config.breakevenEnabled) BotColors.Warning else BotColors.TextMuted)
        }
    }
}

@Composable
internal fun DashboardControlBar(
    st: DashboardUiState,
    s: BotStrings,
    onEvent: (DashboardUiEvent) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val pauseTint = if (st.isServiceRunning) BotColors.Warning else BotColors.TextMuted
            val showResume = st.isServiceRunning && st.pauseNewEntries
            OutlinedButton(
                onClick = { onEvent(DashboardUiEvent.TogglePauseEntries) },
                enabled = st.isServiceRunning,
                modifier = Modifier.weight(1f).height(48.dp),
                border = BorderStroke(1.dp, if (st.isServiceRunning) BotColors.Warning else BotColors.BorderStrong)
            ) {
                Icon(if (showResume) Icons.Filled.PlayArrow else Icons.Filled.Pause, null, tint = pauseTint, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (showResume) s.resumeEntries else s.pauseEntries, fontSize = 11.sp, color = pauseTint, maxLines = 1)
            }
            Button(
                onClick = { onEvent(DashboardUiEvent.ToggleStartStop) },
                modifier = Modifier.weight(1f).height(48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = if (st.isServiceRunning) BotColors.SurfaceElevated else BotColors.Profit)
            ) {
                Icon(
                    if (st.isServiceRunning) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                    null,
                    tint = if (st.isServiceRunning) BotColors.TextPrimary else BotColors.Background,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    if (st.isServiceRunning) s.stopBot else s.startBot,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (st.isServiceRunning) BotColors.TextPrimary else BotColors.Background,
                    maxLines = 1
                )
            }
            OutlinedButton(
                onClick = { onEvent(DashboardUiEvent.RequestEmergencyClose) },
                modifier = Modifier.weight(1f).height(48.dp),
                border = BorderStroke(1.dp, BotColors.Loss)
            ) {
                Icon(Icons.Filled.Warning, null, tint = BotColors.Loss, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(s.emergencyClose, fontSize = 10.sp, color = BotColors.Loss, maxLines = 1)
            }
        }
        val hintText = when {
            !st.isServiceRunning -> s.controlHintStopped
            st.pauseNewEntries -> s.controlHintPaused
            else -> s.controlHintActive
        }
        val hintColor = when {
            !st.isServiceRunning -> BotColors.TextMuted
            st.pauseNewEntries -> BotColors.Warning
            else -> BotColors.Profit
        }
        Text(
            text = "● $hintText",
            style = MaterialTheme.typography.bodySmall,
            fontSize = 11.sp,
            color = hintColor,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}

@Composable
internal fun DashboardPositionsPeekCard(
    st: DashboardUiState,
    s: BotStrings,
    onOpenPositions: () -> Unit
) {
    QuantCard {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("${s.activePositions} (${st.activeSlots.size})", style = MaterialTheme.typography.titleMedium)
            Text(
                s.viewAll,
                style = MaterialTheme.typography.bodySmall,
                color = BotColors.Accent,
                modifier = Modifier.clickable { onOpenPositions() }.padding(4.dp)
            )
        }
        Spacer(Modifier.height(8.dp))
        if (st.activeSlots.isEmpty()) {
            Text(s.noPositions, style = MaterialTheme.typography.bodySmall, color = BotColors.TextMuted)
        } else {
            st.activeSlots.forEach { slot ->
                val pnl = slot.unrealizedPnl.toDouble()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.width(108.dp)) {
                        Text(slot.symbol, fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(slot.side.id, fontSize = 9.sp, fontFamily = MonoFontFamily, color = if (slot.side == PositionSide.LONG) BotColors.Profit else BotColors.Loss)
                            Text(slot.strategy.displayLabel, fontSize = 9.sp, color = BotColors.TextSecondary)
                            if (slot.plan.breakevenMoved) Text("BE", fontSize = 9.sp, color = BotColors.Warning)
                        }
                    }
                    if (slot.stopPrice != null && slot.targetPrice != null) {
                        PositionRangeBar(
                            side = slot.side,
                            stop = slot.stopPrice!!.toDouble(),
                            entry = slot.entryPrice.toDouble(),
                            mark = slot.markPrice.toDouble(),
                            target = slot.targetPrice!!.toDouble(),
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    Text(
                        text = "${if (pnl >= 0) "+" else ""}${DecimalMath.formatUsdt(pnl)}",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = if (pnl >= 0) BotColors.Profit else BotColors.Loss
                    )
                }
            }
        }
    }
}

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
            StrategyId.VOLATILITY_SPIKE to BotColors.Loss
        )
        StrategyId.entries.forEach { id ->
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

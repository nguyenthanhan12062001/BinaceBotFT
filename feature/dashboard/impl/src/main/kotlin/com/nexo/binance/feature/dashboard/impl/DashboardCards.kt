package com.nexo.binance.feature.dashboard.impl

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.designsystem.components.GuardMeter
import com.nexo.binance.core.designsystem.components.PositionRangeBar
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.BotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.feature.dashboard.api.DashboardUiEvent
import com.nexo.binance.feature.dashboard.api.DashboardUiState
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
            StatusPill("HEDGE • ISO ${st.config.leverage}x", BotColors.TextSecondary)
            if (st.effectiveRiskPct > 0.0) {
                StatusPill("EffR ${DecimalMath.formatPct(st.effectiveRiskPct * 100.0)}", BotColors.Warning)
            } else {
                StatusPill(if (st.config.breakevenEnabled) "BE ON" else "BE OFF", if (st.config.breakevenEnabled) BotColors.Warning else BotColors.TextMuted)
            }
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
            HoldToConfirmEmergencyButton(
                label = s.holdToCloseLabel,
                contentDesc = s.emergencyClose,
                modifier = Modifier.weight(1f),
                onConfirmed = { onEvent(DashboardUiEvent.RequestEmergencyClose) }
            )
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
    val totalCount = st.activeSlots.size + st.unmanagedExchangePositions.size
    QuantCard {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("${s.activePositions} ($totalCount)", style = MaterialTheme.typography.titleMedium)
            Text(
                s.viewAll,
                style = MaterialTheme.typography.bodySmall,
                color = BotColors.Accent,
                modifier = Modifier.clickable { onOpenPositions() }.padding(4.dp)
            )
        }
        Spacer(Modifier.height(8.dp))
        if (totalCount == 0) {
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
            st.unmanagedExchangePositions.forEach { pos ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onOpenPositions() }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${pos.symbol} (${pos.leverage}x)", fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        val warn = if (!pos.hasStopLoss) "Ngoài bot • Chưa có SL" else "Ngoài bot • Trên sàn"
                        Text("${pos.side.id} • $warn", fontSize = 9.sp, fontFamily = MonoFontFamily, color = if (!pos.hasStopLoss) BotColors.Warning else BotColors.Cyan)
                    }
                    Text(
                        text = DecimalMath.formatUsdt(pos.unrealizedPnl, true),
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = if (pos.unrealizedPnl >= 0) BotColors.Profit else BotColors.Loss
                    )
                }
            }
        }
    }
}

@Composable
private fun HoldToConfirmEmergencyButton(
    label: String,
    contentDesc: String,
    modifier: Modifier = Modifier,
    holdDurationMs: Long = 2_000L,
    onConfirmed: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var progress by remember { mutableFloatStateOf(0f) }
    val shape = RoundedCornerShape(999.dp)

    Box(
        modifier = modifier
            .height(48.dp)
            .clip(shape)
            .background(BotColors.LossSoft)
            .border(1.dp, BotColors.Loss, shape)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = contentDesc
                onClick(label = contentDesc) {
                    onConfirmed()
                    true
                }
            }
            .pointerInput(holdDurationMs) {
                detectTapGestures(
                    onPress = {
                        val stepMs = 40L
                        val steps = (holdDurationMs / stepMs).toInt().coerceAtLeast(1)
                        val job = scope.launch {
                            for (i in 1..steps) {
                                delay(stepMs)
                                progress = i.toFloat() / steps.toFloat()
                            }
                            progress = 0f
                            onConfirmed()
                        }
                        try {
                            tryAwaitRelease()
                        } finally {
                            job.cancel()
                            progress = 0f
                        }
                    }
                )
            }
            .testTag("emergency_close_hold"),
        contentAlignment = Alignment.Center
    ) {
        if (progress > 0f) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxWidth(progress.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .background(BotColors.Loss.copy(alpha = 0.55f))
            )
        }
        Row(
            modifier = Modifier.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(Icons.Filled.Warning, contentDescription = null, tint = if (progress > 0.45f) Color.White else BotColors.Loss, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(
                text = if (progress > 0f) "${((1f - progress) * 2f).let { "%.1f".format(it.coerceAtLeast(0f)) }}s" else label,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (progress > 0.45f) Color.White else BotColors.Loss,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

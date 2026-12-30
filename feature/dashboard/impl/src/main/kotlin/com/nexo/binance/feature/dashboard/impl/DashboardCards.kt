package com.nexo.binance.feature.dashboard.impl

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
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
import com.nexo.binance.core.designsystem.components.AiBoostPill
import com.nexo.binance.core.designsystem.components.ElevatedQuantCard
import com.nexo.binance.core.designsystem.components.GuardMeterV2
import com.nexo.binance.core.designsystem.components.LivePulseDot
import com.nexo.binance.core.designsystem.components.MiniSparkline
import com.nexo.binance.core.designsystem.components.PositionRangeBarV2
import com.nexo.binance.core.designsystem.components.RegimeChip
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.BotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.feature.dashboard.api.DashboardUiEvent
import com.nexo.binance.feature.dashboard.api.DashboardUiState
import java.util.Locale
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
    val pnlColor = if (dayDeltaUsdt >= 0.0) BotColors.Profit else BotColors.Loss
    val animatedEquity by animateFloatAsState(
        targetValue = st.equity.toFloat(),
        animationSpec = tween(520, easing = FastOutSlowInEasing),
        label = "hero_equity_anim"
    )
    val sparkValues = remember(st.equityCurve) {
        st.equityCurve.takeLast(24).map { it.equity }
    }

    ElevatedQuantCard(glowColor = pnlColor, cornerRadius = 20.dp, contentPadding = 16.dp) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                LivePulseDot(
                    color = if (st.isServiceRunning) BotColors.Profit else BotColors.TextMuted,
                    active = st.isServiceRunning,
                    size = 7.dp
                )
                Text(
                    text = s.equity.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = BotColors.TextSecondary,
                    letterSpacing = 0.8.sp,
                    fontSize = 11.sp
                )
            }
            StatusPill(
                label = "${DecimalMath.formatPct(dayDeltaPct, true)} (${DecimalMath.formatUsdt(dayDeltaUsdt, true)})",
                color = pnlColor
            )
        }

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = DecimalMath.formatUsdt(animatedEquity.toDouble()),
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 30.sp,
                    color = BotColors.TextPrimary
                )
                Text(
                    text = "USDT",
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = BotColors.TextMuted,
                    modifier = Modifier.padding(bottom = 5.dp)
                )
            }
            if (sparkValues.size >= 2) {
                MiniSparkline(
                    values = sparkValues,
                    positive = dayDeltaUsdt >= 0.0,
                    modifier = Modifier
                        .width(86.dp)
                        .height(34.dp)
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(BotColors.Border.copy(alpha = 0.65f))
        )
        Spacer(Modifier.height(10.dp))

        // 3 clear KPI columns
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            MetricMiniColumn(
                label = s.realized,
                value = "${DecimalMath.formatUsdt(st.realizedBalance)} $",
                valueColor = BotColors.TextPrimary
            )
            MetricMiniColumn(
                label = "uPnL",
                value = "${DecimalMath.formatUsdt(st.unrealizedPnl, true)} $",
                valueColor = if (st.unrealizedPnl >= 0.0) BotColors.Profit else BotColors.Loss,
                center = true
            )
            val pfTxt = if (st.totalClosedTrades == 0) "—" else String.format(Locale.US, "%.0f%% / %.2f", st.winRatePct, st.profitFactor)
            MetricMiniColumn(
                label = "Win% / PF",
                value = pfTxt,
                valueColor = if (st.profitFactor >= 1.2 && st.totalClosedTrades > 0) BotColors.Profit else BotColors.TextSecondary,
                alignEnd = true
            )
        }

        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1.55f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val dayLossUsed = (-dayDeltaPct).coerceAtLeast(0.0).let { if (abs(it) < 0.0001) 0.0 else it }
                GuardMeterV2(
                    label = s.dayLoss,
                    valueText = "${DecimalMath.formatPct(dayLossUsed)} / ${DecimalMath.formatPct(maxDayLossPct)}",
                    progress = (dayLossUsed / max(0.01, maxDayLossPct)).toFloat()
                )
                GuardMeterV2(
                    label = s.drawdown,
                    valueText = "${DecimalMath.formatPct(ddPct)} / ${DecimalMath.formatPct(maxDdPct)}",
                    progress = (ddPct / max(0.01, maxDdPct)).toFloat()
                )
                GuardMeterV2(
                    label = s.trades,
                    valueText = "${st.tradesToday} / ${st.config.maxDailyTrades}",
                    progress = st.tradesToday.toFloat() / max(1, st.config.maxDailyTrades)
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
private fun MetricMiniColumn(
    label: String,
    value: String,
    valueColor: Color,
    center: Boolean = false,
    alignEnd: Boolean = false
) {
    val align = when {
        alignEnd -> Alignment.End
        center -> Alignment.CenterHorizontally
        else -> Alignment.Start
    }
    Column(horizontalAlignment = align) {
        Text(text = label, fontSize = 11.sp, color = BotColors.TextMuted)
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            fontFamily = MonoFontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            color = valueColor
        )
    }
}

/**
 * Market Regime & Bot Mind Strip visualizing real-time regime, top conviction score,
 * and AI Copilot status directly below the Hero Equity Card.
 */
@Composable
internal fun DashboardRegimeMindStrip(
    st: DashboardUiState,
    s: BotStrings
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        st.activeRegime?.let { reg ->
            RegimeChip(regime = reg, compact = false)
        } ?: StatusPill(
            label = if (s.isVi) "REGIME: CHỜ DỮ LIỆU" else "REGIME: WAITING",
            color = BotColors.TextSecondary
        )
        val conv = st.topConvictionScore
        StatusPill(
            label = if (conv != null) "Conviction $conv/100" else "Conviction —",
            color = when {
                conv != null && conv >= 70 -> BotColors.Profit
                conv != null && conv >= 50 -> BotColors.Warning
                else -> BotColors.TextSecondary
            }
        )
        val watchCount = st.activeSlots.size
        AiBoostPill(
            label = if (watchCount > 0) "${st.aiEffectiveModeLabel} • ${if (s.isVi) "Theo dõi $watchCount lệnh" else "Watch $watchCount"}"
            else "${st.aiEffectiveModeLabel} • 0ms Cache"
        )
        val skipLabel = st.topSkipSummary.takeIf { it.isNotBlank() }?.let { "Skip: $it" }
            ?: if (s.isVi) "Skip: 0" else "Skips: 0"
        StatusPill(
            label = skipLabel,
            color = if (st.topSkipSummary.isNotBlank()) BotColors.Cyan else BotColors.TextMuted
        )
        if (st.lossStreakRiskHalf) {
            StatusPill(
                label = if (s.isVi) "Risk 0.5x (≥3L)" else "0.5x Risk (3L)",
                color = BotColors.Loss
            )
        }
        if (!st.diagnosticAlertVi.isNullOrBlank()) {
            StatusPill(
                label = if (s.isVi) "Bác sĩ Kèo: Cần chú ý" else "Doctor Alert",
                color = BotColors.Warning
            )
        }
    }
}

@Composable
internal fun DashboardDiagnosticBannerCard(
    st: DashboardUiState,
    s: BotStrings,
    onEvent: (DashboardUiEvent) -> Unit
) {
    val alert = st.diagnosticAlertVi?.takeIf { it.isNotBlank() } ?: return
    val fixToken = st.diagnosticFixToken?.takeIf { it.isNotBlank() }
    val fixLabel = st.diagnosticFixLabelVi?.takeIf { it.isNotBlank() }
        ?: if (s.isVi) "Áp dụng đề xuất" else "Apply Fix"

    ElevatedQuantCard(glowColor = BotColors.Warning, cornerRadius = 16.dp, contentPadding = 14.dp) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = if (s.isVi) "Cảnh báo Bác sĩ Kèo" else "Trade Doctor alert",
                tint = BotColors.Warning,
                modifier = Modifier.padding(top = 2.dp).size(20.dp)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = if (s.isVi) "Bác sĩ Kèo (>4h chưa có lệnh)" else "Trade Doctor (>4h idle)",
                    style = MaterialTheme.typography.titleSmall,
                    color = BotColors.Warning,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = alert,
                    style = MaterialTheme.typography.bodySmall,
                    color = BotColors.TextPrimary,
                    fontSize = 12.sp
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (fixToken != null) {
                Button(
                    onClick = { onEvent(DashboardUiEvent.ApplyDiagnosticFix(fixToken)) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("dashboard_diagnostic_fix_btn"),
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = BotColors.Warning)
                ) {
                    Text(
                        text = fixLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = BotColors.Background,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            OutlinedButton(
                onClick = { onEvent(DashboardUiEvent.DismissDiagnosticAlert) },
                modifier = Modifier
                    .height(48.dp)
                    .testTag("dashboard_diagnostic_dismiss_btn"),
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, BotColors.BorderStrong)
            ) {
                Text(
                    text = if (s.isVi) "Bỏ qua" else "Dismiss",
                    fontSize = 12.sp,
                    color = BotColors.TextSecondary,
                    maxLines = 1
                )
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
    ElevatedQuantCard(cornerRadius = 16.dp, contentPadding = 14.dp) {
        Text(s.portfolioRisk, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GuardMeterV2(
                label = s.openRisk,
                valueText = "${DecimalMath.formatPct(st.openRiskPctUsed)} / ${maxOpenRiskPct?.let { DecimalMath.formatPct(it) } ?: "UNSET"}",
                progress = if (maxOpenRiskPct != null && maxOpenRiskPct > 0.0) (st.openRiskPctUsed / maxOpenRiskPct).toFloat() else 1f,
                modifier = Modifier.weight(1f)
            )
            GuardMeterV2(
                label = s.margin,
                valueText = "${DecimalMath.formatPct(st.marginPctUsed)} / ${maxMarginPct?.let { DecimalMath.formatPct(it) } ?: "UNSET"}",
                progress = if (maxMarginPct != null && maxMarginPct > 0.0) (st.marginPctUsed / maxMarginPct).toFloat() else 1f,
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
    ElevatedQuantCard(cornerRadius = 16.dp, contentPadding = 14.dp) {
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
                            Text(slot.strategy.shortCode, fontSize = 9.sp, color = BotColors.TextSecondary)
                            if (slot.plan.breakevenMoved) Text("BE", fontSize = 9.sp, color = BotColors.Warning)
                        }
                    }
                    if (slot.stopPrice != null && slot.targetPrice != null) {
                        PositionRangeBarV2(
                            side = slot.side,
                            stop = slot.stopPrice!!.toDouble(),
                            entry = slot.entryPrice.toDouble(),
                            mark = slot.markPrice.toDouble(),
                            target = slot.targetPrice!!.toDouble(),
                            isBreakeven = slot.plan.breakevenMoved,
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

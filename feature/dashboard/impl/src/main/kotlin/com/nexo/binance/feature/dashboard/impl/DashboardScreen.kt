package com.nexo.binance.feature.dashboard.impl

import android.os.PowerManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.designsystem.components.BotStatusBadge
import com.nexo.binance.core.designsystem.components.ConfirmActionDialog
import com.nexo.binance.core.designsystem.components.EquityAndDrawdownChart
import com.nexo.binance.core.designsystem.components.MiniSparkline
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.SymbolMarketSnapshot
import com.nexo.binance.feature.dashboard.api.ChartRange
import com.nexo.binance.feature.dashboard.api.DashboardEffect
import com.nexo.binance.feature.dashboard.api.DashboardUiEvent
import java.util.Locale
import kotlin.math.abs

@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
    onRequestService: (Boolean) -> Unit,
    onOpenPositions: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenChart: (String) -> Unit,
    onOpenAiCenter: (() -> Unit)? = null
) {
    val s = LocalBotStrings.current
    val st by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        val pm = context.getSystemService(PowerManager::class.java)
        viewModel.onEvent(DashboardUiEvent.UpdateBatteryStatus(pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true))
        viewModel.effects.collect { eff ->
            when (eff) {
                is DashboardEffect.RequestServiceStart -> onRequestService(eff.start)
                DashboardEffect.NavigateToPositions -> onOpenPositions()
                DashboardEffect.NavigateToLogs -> onOpenLogs()
                DashboardEffect.NavigateToSettings -> onOpenSettings()
                is DashboardEffect.NavigateToChart -> onOpenChart(eff.symbol)
            }
        }
    }

    val dayDeltaUsdt = st.equity - st.dayStartEquity
    val dayDeltaPct = if (st.dayStartEquity > 0.0) (dayDeltaUsdt / st.dayStartEquity) * 100.0 else 0.0
    val ddPct = if (st.peakEquity > 0.0) ((st.peakEquity - st.equity) / st.peakEquity * 100.0).coerceAtLeast(0.0) else 0.0
    val maxDayLossPct = st.config.maxDailyLossPct.toDouble() * 100.0
    val maxDdPct = st.config.maxDrawdownPct.toDouble() * 100.0
    val maxOpenRiskPct = st.config.maxOpenRiskPct?.let { it.toDouble() * 100.0 }
    val maxMarginPct = st.config.maxPortfolioMarginPct?.let { it.toDouble() * 100.0 }

    if (st.showEmergencyDialog) {
        val openList = (st.activeSlots.map { "${it.symbol} ${it.side.id}" } +
            st.unmanagedExchangePositions.map { "${it.symbol} ${it.side.id} (ex)" }).distinct()
        val body = if (openList.isEmpty()) s.confirmCloseAllBody
        else "${s.confirmCloseAllBody}\n\n${openList.joinToString(", ")}"
        ConfirmActionDialog(
            title = s.confirmCloseAllTitle,
            body = body,
            confirmText = s.confirm,
            onDismiss = { viewModel.onEvent(DashboardUiEvent.DismissEmergencyClose) },
            onConfirm = { viewModel.onEvent(DashboardUiEvent.ConfirmEmergencyClose) }
        )
    }
    if (st.showClearHaltDialog) {
        ConfirmActionDialog(
            title = s.clearSafetyHalt,
            body = st.haltReason.orEmpty().ifBlank { s.clearHaltPrompt },
            confirmText = s.confirm,
            confirmColor = BotColors.Warning,
            onDismiss = { viewModel.onEvent(DashboardUiEvent.DismissClearHalt) },
            onConfirm = { viewModel.onEvent(DashboardUiEvent.ConfirmClearHalt) }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BotColors.Background)
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("BotFT", style = MaterialTheme.typography.headlineSmall)
                        BotStatusBadge(st.status)
                        StatusPill(
                            label = st.config.mode.name,
                            color = when (st.config.mode.name) {
                                "LIVE" -> BotColors.Loss
                                "TESTNET" -> BotColors.Accent
                                else -> BotColors.TextSecondary
                            }
                        )
                        if (st.config.dangerMarketMode) StatusPill(s.dangerActiveBadge, BotColors.Warning)
                    }
                    Spacer(Modifier.height(2.dp))
                    val linkTag = if (st.wsConnected) "WS" else "REST"
                    Text(
                        text = if (st.syncError == null) {
                            "● $linkTag • ${st.latencyMs}ms • ${if (st.timeOffsetMs >= 0) "+" else ""}${st.timeOffsetMs}ms • V${st.config.version}"
                        } else {
                            "● Sync error • V${st.config.version}"
                        },
                        fontSize = 10.sp,
                        fontFamily = MonoFontFamily,
                        color = if (st.syncError == null) BotColors.Profit else BotColors.Warning
                    )
                }
                Row {
                    if (onOpenAiCenter != null) {
                        IconButton(
                            onClick = onOpenAiCenter,
                            modifier = Modifier.testTag("dashboard_ai_center_button")
                        ) {
                            Icon(Icons.Filled.AutoAwesome, contentDescription = "AI Control Center", tint = BotColors.Accent)
                        }
                    }
                    IconButton(onClick = { viewModel.onEvent(DashboardUiEvent.RefreshMarket) }) {
                        Icon(Icons.Filled.Refresh, contentDescription = s.refresh, tint = BotColors.TextSecondary)
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = s.navSettings, tint = BotColors.TextSecondary)
                    }
                }
            }
        }

        if (!st.syncError.isNullOrBlank()) {
            item {
                QuantCard(borderColor = BotColors.Warning, containerColor = BotColors.Warning.copy(alpha = 0.10f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.Warning, null, tint = BotColors.Warning, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(st.syncError.orEmpty(), style = MaterialTheme.typography.bodySmall, color = BotColors.TextPrimary, fontSize = 11.sp)
                        }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = { viewModel.onEvent(DashboardUiEvent.RefreshMarket) },
                            border = BorderStroke(1.dp, BotColors.Warning)
                        ) {
                            Text(s.refresh, fontSize = 11.sp, color = BotColors.Warning, maxLines = 1)
                        }
                    }
                }
            }
        }

        if (st.config.mode == com.nexo.binance.core.model.BotMode.LIVE) {
            item {
                QuantCard(borderColor = BotColors.Loss, containerColor = BotColors.Loss) {
                    Text(
                        text = if (s.isVi) "CHẾ ĐỘ TIỀN THẬT (LIVE) — MỌI LỆNH DÙNG VỐN BINANCE THẬT"
                        else "LIVE TRADING — REAL BINANCE CAPITAL AT RISK",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
        }

        if (st.missingSlSymbols.isNotEmpty()) {
            item {
                QuantCard(borderColor = BotColors.Loss, containerColor = BotColors.LossSoft) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.Warning, null, tint = BotColors.Loss, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(
                                    if (s.isVi) "THIẾU STOP LOSS!" else "MISSING STOP LOSS!",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = BotColors.Loss,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    st.missingSlSymbols.joinToString(", "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = BotColors.TextPrimary
                                )
                            }
                        }
                        OutlinedButton(onClick = onOpenPositions, border = BorderStroke(1.dp, BotColors.Loss)) {
                            Text(if (s.isVi) "Đặt SL" else "Set SL", fontSize = 12.sp, color = Color.White)
                        }
                    }
                }
            }
        }

        if (!st.haltReason.isNullOrBlank()) {
            item {
                QuantCard(borderColor = BotColors.Loss, containerColor = BotColors.LossSoft) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.Warning, null, tint = BotColors.Loss, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("SAFETY HALT", style = MaterialTheme.typography.titleSmall, color = BotColors.Loss, fontWeight = FontWeight.Bold)
                                Text(st.haltReason.orEmpty(), style = MaterialTheme.typography.bodySmall, color = BotColors.TextPrimary)
                            }
                        }
                        OutlinedButton(
                            onClick = { viewModel.onEvent(DashboardUiEvent.RequestClearHalt) },
                            border = BorderStroke(1.dp, BotColors.Loss)
                        ) {
                            Text(s.clearHaltPrompt, fontSize = 12.sp, color = BotColors.TextPrimary)
                        }
                    }
                }
            }
        }

        if (st.aiAutoPaused || st.aiNewsGate != null) {
            item {
                val gate = st.aiNewsGate
                val border = when {
                    st.aiAutoPaused || gate?.riskLevel == com.nexo.binance.core.model.AiRiskLevel.HIGH -> BotColors.Loss
                    gate?.riskLevel == com.nexo.binance.core.model.AiRiskLevel.ELEVATED -> BotColors.Warning
                    else -> BotColors.Cyan.copy(alpha = 0.65f)
                }
                QuantCard(borderColor = border, containerColor = BotColors.SurfaceTerminal) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (st.aiAutoPaused) s.aiAutoPausedBanner else "AI News Gate (${gate?.sourceCount ?: 0} sources)",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (st.aiAutoPaused) BotColors.Loss else BotColors.Cyan,
                            modifier = Modifier.weight(1f)
                        )
                        gate?.let {
                            StatusPill(it.riskLevel.name, border)
                        }
                    }
                    if (gate != null && gate.summaryVi.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(gate.summaryVi, fontSize = 11.sp, color = BotColors.TextSecondary)
                    }
                }
            }
        }

        item { DashboardModeStatusCard(st, viewModel::onEvent) }
        item { DashboardAiAutopilotCard(st, s) }

        item {
            DashboardHeroEquityCard(st, s, dayDeltaUsdt, dayDeltaPct, ddPct, maxDayLossPct, maxDdPct)
        }

        item {
            QuantCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(s.equityCurve, style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ChartRange.entries.forEach { r ->
                            val selected = r == st.selectedRange
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) BotColors.AccentSoft else Color.Transparent)
                                    .border(1.dp, if (selected) BotColors.Accent else BotColors.Border, RoundedCornerShape(8.dp))
                                    .clickable { viewModel.onEvent(DashboardUiEvent.SelectRange(r)) }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(r.label, fontSize = 10.sp, fontFamily = MonoFontFamily, color = if (selected) BotColors.Accent else BotColors.TextSecondary)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                EquityAndDrawdownChart(
                    points = st.equityCurve,
                    peakReference = st.peakEquity,
                    dayStartReference = st.dayStartEquity,
                    lineColor = if (dayDeltaPct >= 0.0) BotColors.Profit else BotColors.Loss
                )
                Spacer(Modifier.height(4.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val ddText = if (abs(ddPct) < 0.005) "0.00%" else "-${DecimalMath.formatPct(ddPct)}"
                    Text("${s.peak}: ${DecimalMath.formatUsdt(st.peakEquity)}", fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.Accent)
                    Text("${s.underwaterDrawdown}: $ddText", fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.Loss)
                }
            }
        }

        item { DashboardRiskExposureCard(st, s, maxOpenRiskPct, maxMarginPct) }
        item { DashboardControlBar(st, s, viewModel::onEvent) }

        item {
            QuantCard {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(s.marketMatrix, style = MaterialTheme.typography.titleMedium)
                    Icon(Icons.Filled.Bolt, null, tint = BotColors.Accent, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.height(8.dp))
                if (st.marketSnapshots.isEmpty()) {
                    Text(s.noDataYet, style = MaterialTheme.typography.bodySmall, color = BotColors.TextSecondary)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        st.marketSnapshots.chunked(2).forEach { rowSnaps ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                rowSnaps.forEach { snap ->
                                    SymbolMatrixCard(
                                        snap = snap,
                                        modifier = Modifier.weight(1f),
                                        onClick = { onOpenChart(snap.symbol) }
                                    )
                                }
                                if (rowSnaps.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        item { DashboardPositionsPeekCard(st, s, onOpenPositions) }
        item { DashboardStrategyBreakdownCard(st, s) }

        item {
            DashboardRecentEventsCard(st, s, onOpenLogs)
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                Text(
                    "${s.batteryOptLabel}: ${if (st.batteryUnrestricted) "OK" else "Limited"}",
                    fontSize = 10.sp,
                    fontFamily = MonoFontFamily,
                    color = if (st.batteryUnrestricted) BotColors.Profit else BotColors.Warning
                )
                Text(
                    "${s.telegramLabel}: ${if (st.telegramConfigured) "ON" else s.telegramOffOptional}",
                    fontSize = 10.sp,
                    fontFamily = MonoFontFamily,
                    color = if (st.telegramConfigured) BotColors.Profit else BotColors.TextMuted
                )
            }
        }
    }
}

@Composable
private fun SymbolMatrixCard(
    snap: SymbolMarketSnapshot,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val positive = snap.changePct >= 0.0
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(BotColors.SurfaceTerminal)
            .border(1.dp, BotColors.Border, RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(10.dp)
    ) {
        Text(snap.symbol, fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = BotColors.TextPrimary)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(DecimalMath.formatPrice(snap.price), fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(DecimalMath.formatPct(snap.changePct, true), fontFamily = MonoFontFamily, fontSize = 9.sp, color = if (positive) BotColors.Profit else BotColors.Loss)
        }
        Spacer(Modifier.height(4.dp))
        MiniSparkline(snap.sparkline, positive, Modifier.fillMaxWidth().height(34.dp))
        Spacer(Modifier.height(4.dp))
        val arrow = when (snap.trendDirection) {
            PositionSide.LONG -> "↑ EMA50"
            PositionSide.SHORT -> "↓ EMA50"
            null -> "– EMA50"
        }
        Text(
            "$arrow  •  ${snap.atrRegimeLabel}",
            fontFamily = MonoFontFamily,
            fontSize = 9.sp,
            color = when (snap.trendDirection) {
                PositionSide.LONG -> BotColors.Profit
                PositionSide.SHORT -> BotColors.Loss
                null -> BotColors.TextMuted
            }
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "ADX ${snap.adx?.let { "%.1f".format(it) } ?: "-"} • RSI ${snap.rsi?.let { "%.0f".format(it) } ?: "-"}",
            fontFamily = MonoFontFamily,
            fontSize = 9.sp,
            color = BotColors.TextSecondary
        )
        Spacer(Modifier.height(4.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            StrategyId.entries.chunked(3).forEach { rowStrats ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    rowStrats.forEach { id ->
                        val sig = snap.strategySignals[id]
                        val symTxt = when (sig) {
                            PositionSide.LONG -> "↑"
                            PositionSide.SHORT -> "↓"
                            null -> "–"
                        }
                        val col = when (sig) {
                            PositionSide.LONG -> BotColors.Profit
                            PositionSide.SHORT -> BotColors.Loss
                            null -> BotColors.TextMuted
                        }
                        Text("${id.shortCode}:$symTxt", fontSize = 9.sp, fontFamily = MonoFontFamily, color = col)
                    }
                }
            }
            if (snap.consensusCount >= 2) {
                Text("${snap.consensusCount}/${StrategyId.entries.size} AGREE", fontSize = 9.sp, fontFamily = MonoFontFamily, color = BotColors.Cyan, fontWeight = FontWeight.Bold)
            }
        }
        val secsLeft = ((snap.nextCandleCloseMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
        val hintColor = if (snap.skipHint == "SIGNAL READY") BotColors.Profit else BotColors.Warning
        if (snap.skipHint.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(snap.skipHint, fontSize = 8.sp, fontFamily = MonoFontFamily, color = hintColor, maxLines = 1)
                Text("${secsLeft}s", fontSize = 8.sp, fontFamily = MonoFontFamily, color = BotColors.TextMuted, maxLines = 1)
            }
        }
        if (snap.fundingRate != null || snap.spreadPct != null) {
            val fundTxt = snap.fundingRate?.let { String.format(Locale.US, "F:%.3f%%", it * 100.0) }.orEmpty()
            val sprdTxt = snap.spreadPct?.let { String.format(Locale.US, "S:%.3f%%", it * 100.0) }.orEmpty()
            val meta = listOf(fundTxt, sprdTxt).filter { it.isNotEmpty() }.joinToString(" ")
            Text(meta, fontSize = 8.sp, fontFamily = MonoFontFamily, color = BotColors.TextMuted, maxLines = 1)
        }
    }
}

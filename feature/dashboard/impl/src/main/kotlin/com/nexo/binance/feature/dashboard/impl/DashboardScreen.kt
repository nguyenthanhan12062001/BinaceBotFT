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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.designsystem.components.BotStatusBadge
import com.nexo.binance.core.designsystem.components.ConfirmActionDialog
import com.nexo.binance.core.designsystem.components.EquityAndDrawdownChart
import com.nexo.binance.core.designsystem.components.GuardMeter
import com.nexo.binance.core.designsystem.components.MiniSparkline
import com.nexo.binance.core.designsystem.components.PositionRangeBar
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.SymbolMarketSnapshot
import com.nexo.binance.feature.dashboard.api.ChartRange
import com.nexo.binance.feature.dashboard.api.DashboardEffect
import com.nexo.binance.feature.dashboard.api.DashboardUiEvent
import com.nexo.binance.feature.dashboard.api.DashboardUiState
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max

class DashboardViewModel(
    private val runtime: BotRuntimeManager
) : ViewModel() {
    private val _state = MutableStateFlow(DashboardUiState())
    val state: StateFlow<DashboardUiState> = _state.asStateFlow()

    private val _effects = Channel<DashboardEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    init {
        viewModelScope.launch {
            combine(
                runtime.snapshot,
                runtime.configState,
                runtime.observeEquityForCurrentMode(),
                runtime.tradesFlow,
                runtime.logsFlow
            ) { snap, cfg, equityPts, trades, logs ->
                val es = snap.engineState
                val eq = snap.equity
                val currentRiskUsdt = es.slots.values.sumOf { it.riskUsdt.toDouble() }
                val currentMarginUsdt = es.slots.values.sumOf { it.marginUsdt.toDouble() }
                val riskPct = if (eq > 0.0) (currentRiskUsdt / eq) * 100.0 else 0.0
                val marginPct = if (eq > 0.0) (currentMarginUsdt / eq) * 100.0 else 0.0
                val cdLeft = ((es.cooldownUntilMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
                val analytics = runtime.computeAnalytics(trades.filter { it.mode == cfg.mode }, cfg.paperBalance.toDouble())
                val rangeMs = when (_state.value.selectedRange) {
                    ChartRange.D1 -> 86_400_000L
                    ChartRange.D7 -> 7 * 86_400_000L
                    ChartRange.D30 -> 30 * 86_400_000L
                    ChartRange.ALL -> Long.MAX_VALUE
                }
                val cutoff = if (rangeMs == Long.MAX_VALUE) 0L else System.currentTimeMillis() - rangeMs
                val filteredPts = equityPts.filter { it.timestampMs >= cutoff }

                _state.value.copy(
                    status = snap.status,
                    isServiceRunning = snap.isServiceRunning,
                    pauseNewEntries = snap.pauseNewEntries,
                    config = cfg,
                    equity = eq,
                    realizedBalance = snap.realizedBalance,
                    unrealizedPnl = snap.unrealizedPnl,
                    dayStartEquity = es.dayStartEquity.toDouble().ifZero(eq),
                    peakEquity = es.peakEquity.toDouble().ifZero(eq),
                    tradesToday = es.tradesToday,
                    consecutiveLosses = es.consecutiveLosses,
                    cooldownRemainingSec = cdLeft,
                    haltReason = es.haltReason,
                    latencyMs = snap.latencyMs,
                    timeOffsetMs = snap.timeOffsetMs,
                    wsConnected = snap.wsConnected,
                    openRiskPctUsed = riskPct,
                    marginPctUsed = marginPct,
                    longCount = es.slots.values.count { it.side == PositionSide.LONG },
                    shortCount = es.slots.values.count { it.side == PositionSide.SHORT },
                    equityCurve = filteredPts,
                    marketSnapshots = snap.marketSnapshots,
                    activeSlots = es.slots.values.toList(),
                    strategyBreakdown = analytics.strategyBreakdown,
                    recentEvents = logs.take(4),
                    telegramConfigured = runtime.telegram.isConfigured(),
                    syncError = snap.lastSyncError
                )
            }.collect { _state.value = it }
        }
    }

    fun onEvent(event: DashboardUiEvent) {
        when (event) {
            is DashboardUiEvent.SelectRange -> _state.update { it.copy(selectedRange = event.range) }
            DashboardUiEvent.ToggleStartStop -> viewModelScope.launch {
                _effects.send(DashboardEffect.RequestServiceStart(!_state.value.isServiceRunning))
            }
            DashboardUiEvent.TogglePauseEntries -> runtime.togglePauseNewEntries()
            DashboardUiEvent.RequestEmergencyClose -> _state.update { it.copy(showEmergencyDialog = true) }
            DashboardUiEvent.DismissEmergencyClose -> _state.update { it.copy(showEmergencyDialog = false) }
            DashboardUiEvent.ConfirmEmergencyClose -> viewModelScope.launch {
                _state.update { it.copy(showEmergencyDialog = false) }
                runtime.emergencyCloseAll()
            }
            DashboardUiEvent.RefreshMarket -> viewModelScope.launch { runtime.refreshMarketReadOnly() }
            is DashboardUiEvent.UpdateBatteryStatus -> _state.update { it.copy(batteryUnrestricted = event.unrestricted) }
        }
    }

    private fun Double.ifZero(fallback: Double): Double = if (this <= 0.0) fallback else this
}

@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
    onRequestService: (Boolean) -> Unit,
    onOpenPositions: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenChart: (String) -> Unit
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
    val profile = st.config.activeProfile

    if (st.showEmergencyDialog) {
        ConfirmActionDialog(
            title = s.confirmCloseAllTitle,
            body = s.confirmCloseAllBody,
            confirmText = s.confirm,
            onDismiss = { viewModel.onEvent(DashboardUiEvent.DismissEmergencyClose) },
            onConfirm = { viewModel.onEvent(DashboardUiEvent.ConfirmEmergencyClose) }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BotColors.Background)
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header bar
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
                    IconButton(onClick = { viewModel.onEvent(DashboardUiEvent.RefreshMarket) }) {
                        Icon(Icons.Filled.Refresh, contentDescription = s.refresh, tint = BotColors.TextSecondary)
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = s.navSettings, tint = BotColors.TextSecondary)
                    }
                }
            }
        }

        // Network / geo-restriction warning banner (e.g. Binance HTTP 451)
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
                            Text(
                                text = st.syncError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = BotColors.TextPrimary,
                                fontSize = 11.sp
                            )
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

        // Safety Halt alert banner (when triggered)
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
                        OutlinedButton(onClick = onOpenSettings, border = BorderStroke(1.dp, BotColors.Loss)) {
                            Text(s.clearHaltPrompt, fontSize = 11.sp, color = BotColors.TextPrimary)
                        }
                    }
                }
            }
        }

        // Hero Equity & Safety Guard Meters
        item {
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
                    // Fixed Loss Streak indicator: empty dots when 0/3!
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

        // Dual Performance Chart Card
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

        // Portfolio Risk & Exposure (fixed typo "Open Risk")
        item {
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

        // Control Bar
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val pauseTint = if (st.isServiceRunning) BotColors.Warning else BotColors.TextMuted
                    val showResume = st.isServiceRunning && st.pauseNewEntries
                    OutlinedButton(
                        onClick = { viewModel.onEvent(DashboardUiEvent.TogglePauseEntries) },
                        enabled = st.isServiceRunning,
                        modifier = Modifier.weight(1f).height(48.dp),
                        border = BorderStroke(1.dp, if (st.isServiceRunning) BotColors.Warning else BotColors.BorderStrong)
                    ) {
                        Icon(if (showResume) Icons.Filled.PlayArrow else Icons.Filled.Pause, null, tint = pauseTint, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (showResume) s.resumeEntries else s.pauseEntries, fontSize = 11.sp, color = pauseTint, maxLines = 1)
                    }
                    Button(
                        onClick = { viewModel.onEvent(DashboardUiEvent.ToggleStartStop) },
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
                        onClick = { viewModel.onEvent(DashboardUiEvent.RequestEmergencyClose) },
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

        // Market & Signal Matrix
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
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        st.marketSnapshots.take(2).forEach { snap ->
                            SymbolMatrixCard(
                                snap = snap,
                                modifier = Modifier.weight(1f),
                                onClick = { onOpenChart(snap.symbol) }
                            )
                        }
                    }
                }
            }
        }

        // Active Positions Peek
        item {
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

        // Strategy Breakdown
        item {
            QuantCard {
                Text(s.portfolioBreakdown, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                val maxAbs = max(1.0, st.strategyBreakdown.values.maxOfOrNull { abs(it) } ?: 1.0)
                listOf(StrategyId.TREND to BotColors.Profit, StrategyId.MOMENTUM to BotColors.Accent, StrategyId.MEAN_REVERSION to BotColors.Purple).forEach { (id, color) ->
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

        // Recent Events + Health footer
        item {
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
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            StrategyId.entries.forEach { id ->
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
            if (snap.consensusCount >= 2) {
                Text("${snap.consensusCount}/3", fontSize = 9.sp, fontFamily = MonoFontFamily, color = BotColors.Cyan, fontWeight = FontWeight.Bold)
            }
        }
        val secsLeft = ((snap.nextCandleCloseMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
        val hintColor = if (snap.skipHint == "SIGNAL READY") BotColors.Profit else BotColors.Warning
        if (snap.skipHint.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = snap.skipHint,
                    fontSize = 8.sp,
                    fontFamily = MonoFontFamily,
                    color = hintColor,
                    maxLines = 1
                )
                Text(
                    text = "${secsLeft}s",
                    fontSize = 8.sp,
                    fontFamily = MonoFontFamily,
                    color = BotColors.TextMuted,
                    maxLines = 1
                )
            }
        }
        if (snap.fundingRate != null || snap.spreadPct != null) {
            val fundTxt = snap.fundingRate?.let { String.format(Locale.US, "F:%.3f%%", it * 100.0) }.orEmpty()
            val sprdTxt = snap.spreadPct?.let { String.format(Locale.US, "S:%.3f%%", it * 100.0) }.orEmpty()
            val meta = listOf(fundTxt, sprdTxt).filter { it.isNotEmpty() }.joinToString(" ")
            Text(
                text = meta,
                fontSize = 8.sp,
                fontFamily = MonoFontFamily,
                color = BotColors.TextMuted,
                maxLines = 1
            )
        }
    }
}

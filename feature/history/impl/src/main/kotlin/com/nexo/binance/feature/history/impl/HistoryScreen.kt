package com.nexo.binance.feature.history.impl

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.designsystem.components.EquityAndDrawdownChart
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.components.SignedPnlBarChart
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.feature.history.api.HistoryEffect
import com.nexo.binance.feature.history.api.HistoryUiEvent
import com.nexo.binance.feature.history.api.HistoryUiState
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max

class HistoryViewModel(
    private val runtime: BotRuntimeManager
) : ViewModel() {
    private val _state = MutableStateFlow(HistoryUiState())
    val state: StateFlow<HistoryUiState> = _state.asStateFlow()

    private val _effects = Channel<HistoryEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private val filtersFlow = MutableStateFlow(Triple<BotMode?, String?, StrategyId?>(null, null, null))
    private val auditUiFlow = MutableStateFlow(Triple(false, null as String?, false))

    init {
        viewModelScope.launch {
            combine(
                runtime.tradesFlow,
                runtime.configState,
                combine(runtime.snapshot, runtime.aiMemoriesFlow, ::Pair),
                filtersFlow,
                auditUiFlow
            ) { allTrades, cfg, (snap, memories), (mode, sym, strat), (auditing, err, applied) ->
                val filtered = allTrades.filter { t ->
                    (mode == null || t.mode == mode) &&
                        (sym == null || t.symbol == sym) &&
                        (strat == null || t.strategy == strat)
                }
                val analytics = runtime.computeAnalytics(filtered, cfg.paperBalance.toDouble())
                HistoryUiState(
                    modeFilter = mode,
                    symbolFilter = sym,
                    strategyFilter = strat,
                    availableSymbols = (cfg.symbols + allTrades.map { it.symbol }).distinct(),
                    trades = filtered,
                    analytics = analytics,
                    aiAudit = snap.aiPostTradeAudit,
                    aiMemories = memories,
                    isAuditingTrades = auditing,
                    auditError = err,
                    auditApplied = applied
                )
            }.collect { _state.value = it }
        }
    }

    fun onEvent(event: HistoryUiEvent) {
        when (event) {
            is HistoryUiEvent.SelectMode -> filtersFlow.update { it.copy(first = event.mode) }
            is HistoryUiEvent.SelectSymbol -> filtersFlow.update { it.copy(second = event.symbol) }
            is HistoryUiEvent.SelectStrategy -> filtersFlow.update { it.copy(third = event.strategy) }
            HistoryUiEvent.ExportCsv -> viewModelScope.launch {
                val csv = runtime.buildTradesCsv(_state.value.trades)
                _effects.send(HistoryEffect.ShareCsv("botft_trades.csv", csv))
            }
            HistoryUiEvent.ExportSignalAuditsCsv -> viewModelScope.launch {
                val csv = runtime.buildSignalAuditsCsv()
                _effects.send(HistoryEffect.ShareCsv("botft_signal_journal.csv", csv))
            }
            HistoryUiEvent.AuditTradesWithAi -> viewModelScope.launch {
                auditUiFlow.value = Triple(true, null, false)
                val res = runtime.auditTradesWithAi(_state.value.trades)
                auditUiFlow.value = Triple(false, res.exceptionOrNull()?.message, false)
            }
            HistoryUiEvent.ApplyAuditAdvice -> viewModelScope.launch {
                val audit = _state.value.aiAudit ?: return@launch
                runtime.applyPostTradeAuditAdvice(audit)
                auditUiFlow.update { it.copy(third = true) }
            }
            is HistoryUiEvent.DeleteMemory -> viewModelScope.launch { runtime.deleteAiMemory(event.id) }
            HistoryUiEvent.ClearMemories -> viewModelScope.launch { runtime.clearAiMemories() }
            is HistoryUiEvent.DisableStrategy -> viewModelScope.launch { runtime.disableStrategy(event.strategy) }
        }
    }
}

@Composable
fun HistoryScreen(
    viewModel: HistoryViewModel,
    onExportText: (String, String) -> Unit,
    onOpenBacktest: (() -> Unit)? = null,
    onOpenLogs: (() -> Unit)? = null
) {
    val s = LocalBotStrings.current
    val st = viewModel.state.collectAsStateWithLifecycle().value

    LaunchedEffect(Unit) {
        viewModel.effects.collect { eff ->
            if (eff is HistoryEffect.ShareCsv) onExportText(eff.filename, eff.content)
        }
    }

    val screened = remember(st.trades) {
        com.nexo.binance.core.engine.PerformanceScreener.screenTrades(st.trades)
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
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(s.historyTitle, style = MaterialTheme.typography.headlineSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { viewModel.onEvent(HistoryUiEvent.ExportSignalAuditsCsv) },
                        border = BorderStroke(1.dp, BotColors.Cyan)
                    ) {
                        Icon(Icons.Filled.Download, null, tint = BotColors.Cyan, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (s.isVi) "Journal" else "Journal", fontSize = 12.sp, color = BotColors.Cyan)
                    }
                    OutlinedButton(
                        onClick = { viewModel.onEvent(HistoryUiEvent.ExportCsv) },
                        border = BorderStroke(1.dp, BotColors.Accent)
                    ) {
                        Icon(Icons.Filled.Download, null, tint = BotColors.Accent, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(s.exportCsv, fontSize = 12.sp, color = BotColors.Accent)
                    }
                }
            }
            if (onOpenBacktest != null || onOpenLogs != null) {
                Spacer(Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onOpenBacktest != null) {
                        OutlinedButton(
                            onClick = onOpenBacktest,
                            modifier = Modifier.weight(1f),
                            border = BorderStroke(1.dp, BotColors.BorderStrong)
                        ) {
                            Text(s.navBacktest, fontSize = 12.sp, color = BotColors.TextPrimary, maxLines = 1)
                        }
                    }
                    if (onOpenLogs != null) {
                        OutlinedButton(
                            onClick = onOpenLogs,
                            modifier = Modifier.weight(1f),
                            border = BorderStroke(1.dp, BotColors.BorderStrong)
                        ) {
                            Text(s.navLogs, fontSize = 12.sp, color = BotColors.TextPrimary, maxLines = 1)
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChipPill(s.allModes, st.modeFilter == null) { viewModel.onEvent(HistoryUiEvent.SelectMode(null)) }
                BotMode.entries.forEach { m ->
                    FilterChipPill(m.name, st.modeFilter == m) { viewModel.onEvent(HistoryUiEvent.SelectMode(if (st.modeFilter == m) null else m)) }
                }
                st.availableSymbols.forEach { sym ->
                    FilterChipPill(sym, st.symbolFilter == sym) { viewModel.onEvent(HistoryUiEvent.SelectSymbol(if (st.symbolFilter == sym) null else sym)) }
                }
                StrategyId.entries.forEach { id ->
                    FilterChipPill(id.displayLabel, st.strategyFilter == id) { viewModel.onEvent(HistoryUiEvent.SelectStrategy(if (st.strategyFilter == id) null else id)) }
                }
            }
        }

        // 2x2 Bento KPIs
        item {
            val a = st.analytics
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KpiTile(s.winRate, DecimalMath.formatPct(a.winRatePct), BotColors.Profit, Modifier.weight(1f))
                KpiTile(s.profitFactor, String.format("%.2f", a.profitFactor), BotColors.Accent, Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KpiTile(s.netPnl, "${DecimalMath.formatUsdt(a.netPnl, true)} USDT", if (a.netPnl >= 0) BotColors.Profit else BotColors.Loss, Modifier.weight(1f))
                KpiTile(s.maxDrawdown, "-${DecimalMath.formatPct(a.maxDrawdownPct)}", BotColors.Loss, Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            QuantCard {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    MiniMetric(
                        label = "MFE TB",
                        value = "+${String.format(java.util.Locale.US, "%.2f%%", a.avgMfePct)}",
                        color = BotColors.Profit,
                        modifier = Modifier.weight(1f)
                    )
                    MiniMetric(
                        label = "MAE TB",
                        value = "-${String.format(java.util.Locale.US, "%.2f%%", a.avgMaePct)}",
                        color = BotColors.Loss,
                        modifier = Modifier.weight(1f)
                    )
                    MiniMetric(
                        label = "Fee Drag",
                        value = "${String.format(java.util.Locale.US, "%.1f%%", a.feeDragPct)}",
                        color = if (a.feeDragPct > 25.0) BotColors.Warning else BotColors.Cyan,
                        modifier = Modifier.weight(1f)
                    )
                    MiniMetric(
                        label = "Exp (R)",
                        value = String.format(java.util.Locale.US, "%+.2fR", a.expectancyR),
                        color = if (a.expectancyR >= 0.0) BotColors.Profit else BotColors.Loss,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Equity & Drawdown + Signed PnL Bars
        item {
            QuantCard {
                Text(s.equityCurve, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                EquityAndDrawdownChart(
                    points = st.analytics.equityCurve,
                    lineColor = if (st.analytics.netPnl >= 0) BotColors.Profit else BotColors.Loss
                )
            }
        }

        item {
            QuantCard {
                Text(s.pnlPerTrade, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                SignedPnlBarChart(pnls = st.trades.asReversed().map { it.netPnl })
            }
        }

        item {
            HistoryAiCoachCard(s = s, st = st, onEvent = viewModel::onEvent)
        }

        item {
            QuantCard {
                Text(s.strategyBreakdown, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                val maxAbs = max(1.0, st.analytics.strategyBreakdown.values.maxOfOrNull { abs(it) } ?: 1.0)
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
                    val v = st.analytics.strategyBreakdown[id] ?: 0.0
                    val m = st.analytics.strategyMetrics[id]
                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(id.displayLabel, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(74.dp))
                            LinearProgressIndicator(
                                progress = { (abs(v) / maxAbs).toFloat().coerceIn(0f, 1f) },
                                modifier = Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(50)),
                                color = if (v >= 0) color else BotColors.Loss,
                                trackColor = BotColors.Border
                            )
                            Text(DecimalMath.formatUsdt(v, true), fontFamily = MonoFontFamily, fontSize = 11.sp, color = if (v >= 0) BotColors.Profit else BotColors.Loss)
                        }
                        if (m != null && m.trades > 0) {
                            Text(
                                "${m.trades} trades • Win ${DecimalMath.formatPct(m.winRatePct)} • PF ${String.format(java.util.Locale.US, "%.2f", m.profitFactor)} • DD -${DecimalMath.formatPct(m.maxDrawdownPct)}",
                                fontFamily = MonoFontFamily,
                                fontSize = 9.sp,
                                color = BotColors.TextMuted,
                                modifier = Modifier.padding(start = 82.dp, top = 2.dp)
                            )
                        }
                    }
                }
            }
        }

        // Strategy x Symbol x Interval x Regime screening report with 95% CI (3.4 & 3.7)
        if (screened.isNotEmpty()) {
            item {
                QuantCard {
                    Text(
                        s.screeningTitle,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.height(6.dp))
                    screened.take(8).forEach { row ->
                        val badgeColor = when (row.recommendation) {
                            "GIỮ" -> BotColors.Profit
                            "TẮT" -> BotColors.Loss
                            "THEO DÕI" -> BotColors.Warning
                            else -> BotColors.TextSecondary
                        }
                        val matchedStrat = if (row.recommendation == "TẮT") {
                            val code = row.key.substringBefore(" • ").trim()
                            StrategyId.entries.firstOrNull { it.shortCode.equals(code, ignoreCase = true) }
                        } else null
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(row.key, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = BotColors.TextPrimary)
                                Text(
                                    "${row.trades}t • WR ${DecimalMath.formatPct(row.winRatePct)} • PF ${String.format(java.util.Locale.US, "%.2f", row.profitFactor)} • R ${String.format(java.util.Locale.US, "%+.2f [%.2f..%.2f]", row.avgR, row.ci95LowR, row.ci95HighR)}",
                                    fontFamily = MonoFontFamily,
                                    fontSize = 10.sp,
                                    color = BotColors.TextSecondary
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                StatusPill(row.recommendation, badgeColor)
                                if (matchedStrat != null) {
                                    OutlinedButton(
                                        onClick = { viewModel.onEvent(HistoryUiEvent.DisableStrategy(matchedStrat)) },
                                        border = BorderStroke(1.dp, BotColors.Loss)
                                    ) {
                                        Text(s.disableStrategyBtn, fontSize = 11.sp, color = BotColors.Loss)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            val digest = remember(st.trades) {
                com.nexo.binance.core.engine.ResearchJournal.buildWeeklyDigest(st.trades, lookbackDays = 7, minSamples = 30)
            }
            QuantCard(borderColor = if (digest.sufficientOverall) BotColors.Profit.copy(alpha = 0.45f) else BotColors.Warning.copy(alpha = 0.45f)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (s.isVi) "Tổng hợp nghiên cứu (7 ngày)" else "Weekly Research Digest (7d)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    StatusPill(
                        label = "${digest.totalTrades}/${digest.minSamples}",
                        color = if (digest.sufficientOverall) BotColors.Profit else BotColors.Warning
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = digest.toSummaryTextVi(),
                    fontSize = 12.sp,
                    color = BotColors.TextSecondary,
                    lineHeight = 16.sp
                )
                digest.warningsVi.take(2).forEach { w ->
                    Spacer(Modifier.height(2.dp))
                    Text("• $w", fontSize = 11.sp, color = BotColors.Warning)
                }
            }
        }

        item {
            Text("${s.closedTrades} (${st.trades.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))
        }

        if (st.trades.isEmpty()) {
            item {
                QuantCard {
                    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                        Text(s.noDataYet, color = BotColors.TextMuted, fontSize = 12.sp)
                    }
                }
            }
        } else {
            items(st.trades, key = { it.id }) { t -> TradeRow(t) }
        }
        item { Spacer(Modifier.height(14.dp)) }
    }
}

@Composable
private fun KpiTile(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    QuantCard(modifier = modifier) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = BotColors.TextSecondary)
        Spacer(Modifier.height(4.dp))
        Text(value, fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = accent)
    }
}

@Composable
private fun MiniMetric(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 10.sp, color = BotColors.TextMuted)
        Spacer(Modifier.height(2.dp))
        Text(value, fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = color)
    }
}

@Composable
private fun TradeRow(t: ClosedTradeRecord) {
    val durMin = (t.durationMs / 60_000L).coerceAtLeast(1L)
    val metaParts = buildList {
        add("${durMin}m")
        if (t.signalInterval.isNotBlank()) add(t.signalInterval)
        if (t.feeTier.isNotBlank()) add(t.feeTier)
        add("Fee ${DecimalMath.formatUsdt(t.feeUsdt)}")
        if (t.slPct > 0.0) {
            add("SL ${String.format(java.util.Locale.US, "%.2f%%", t.slPct * 100)} / TP ${String.format(java.util.Locale.US, "%.2f%%", t.tpPct * 100)}")
        }
        if (t.mfePct > 0.0 || t.maePct > 0.0) {
            add("MFE +${String.format(java.util.Locale.US, "%.2f%%", t.mfePct)} / MAE -${String.format(java.util.Locale.US, "%.2f%%", t.maePct)}")
        }
        add(t.exitReason)
    }
    QuantCard {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(t.symbol, fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    StatusPill(t.side.id, if (t.side == PositionSide.LONG) BotColors.Profit else BotColors.Loss)
                    Text(t.strategy.displayLabel, fontSize = 10.sp, color = BotColors.TextSecondary)
                }
                Text(metaParts.joinToString(" • "), fontFamily = MonoFontFamily, fontSize = 9.sp, color = BotColors.TextMuted)
            }
            Text(
                "${DecimalMath.formatUsdt(t.netPnl, true)} USDT",
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                color = if (t.netPnl >= 0) BotColors.Profit else BotColors.Loss
            )
        }
    }
}

@Composable
private fun FilterChipPill(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) BotColors.AccentSoft else BotColors.Surface)
            .border(1.dp, if (active) BotColors.Accent else BotColors.Border, RoundedCornerShape(50))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Text(label, fontSize = 11.sp, fontFamily = MonoFontFamily, color = if (active) BotColors.Accent else BotColors.TextSecondary)
    }
}

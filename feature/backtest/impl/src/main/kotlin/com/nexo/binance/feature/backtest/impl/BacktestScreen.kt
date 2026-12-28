package com.nexo.binance.feature.backtest.impl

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BacktestMode
import com.nexo.binance.core.model.BacktestPeriodStats
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.feature.backtest.api.BacktestUiEvent
import com.nexo.binance.feature.backtest.api.BacktestUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class BacktestViewModel(
    private val runtime: BotRuntimeManager
) : ViewModel() {
    private val _state = MutableStateFlow(BacktestUiState())
    val state: StateFlow<BacktestUiState> = _state.asStateFlow()
    private var btJob: Job? = null

    init {
        viewModelScope.launch {
            runtime.configState.collect { cfg ->
                val count = runCatching { runtime.getCachedCandleSummary(cfg.symbols) }.getOrDefault(0)
                _state.update {
                    it.copy(
                        availableSymbols = cfg.symbols,
                        selectedSymbols = it.selectedSymbols.intersect(cfg.symbols.toSet()).ifEmpty { cfg.symbols.toSet() },
                        interval = cfg.signalInterval,
                        cachedCandleCount = count
                    )
                }
            }
        }
    }

    fun onEvent(event: BacktestUiEvent) {
        when (event) {
            is BacktestUiEvent.SelectMode -> _state.update { it.copy(mode = event.mode) }
            is BacktestUiEvent.SelectDays -> _state.update { it.copy(days = event.days) }
            is BacktestUiEvent.SelectInterval -> _state.update { it.copy(interval = event.interval) }
            is BacktestUiEvent.ToggleStrategy -> _state.update { cur ->
                val next = cur.selectedStrategies.toMutableSet()
                if (!next.add(event.strategy) && next.size > 1) next.remove(event.strategy)
                cur.copy(selectedStrategies = next)
            }
            is BacktestUiEvent.ToggleSymbol -> _state.update { cur ->
                val next = cur.selectedSymbols.toMutableSet()
                if (!next.add(event.symbol) && next.size > 1) next.remove(event.symbol)
                cur.copy(selectedSymbols = next)
            }
            is BacktestUiEvent.SetUseMakerFee -> _state.update { it.copy(useMakerFee = event.useMaker) }
            BacktestUiEvent.Run -> startBacktest()
            BacktestUiEvent.RunGridSearch -> startGridSearch()
            BacktestUiEvent.Cancel -> {
                btJob?.cancel()
                btJob = null
                _state.update { it.copy(isRunning = false, statusText = "Canceled") }
            }
        }
    }

    private fun startBacktest() {
        if (btJob?.isActive == true) return
        val cur = _state.value
        btJob = viewModelScope.launch {
            _state.update { it.copy(isRunning = true, progress = 0.02f, errorText = null, statusText = "Preparing candles…") }
            try {
                val baseCfg = runtime.configState.value.copy(signalInterval = cur.interval)
                val res = runtime.runBacktest(
                    BacktestConfig(
                        mode = cur.mode,
                        days = cur.days,
                        symbols = cur.selectedSymbols.toList(),
                        signalInterval = cur.interval,
                        strategies = cur.selectedStrategies,
                        startBalance = baseCfg.paperBalance.toDouble(),
                        useMakerFee = cur.useMakerFee,
                        botConfig = baseCfg
                    )
                ) { pct, msg ->
                    _state.update { it.copy(progress = pct, statusText = msg) }
                }
                _state.update { it.copy(isRunning = false, progress = 1f, result = res, cachedCandleCount = res.cachedCandleCount) }
            } catch (_: CancellationException) {
                _state.update { it.copy(isRunning = false, statusText = "Canceled") }
            } catch (err: Exception) {
                _state.update { it.copy(isRunning = false, errorText = err.message ?: "Backtest error") }
            }
        }
    }

    private fun startGridSearch() {
        if (btJob?.isActive == true) return
        val cur = _state.value
        btJob = viewModelScope.launch {
            _state.update { it.copy(isRunning = true, progress = 0.02f, errorText = null, statusText = "Preparing grid search…") }
            try {
                val baseCfg = runtime.configState.value.copy(signalInterval = cur.interval)
                val top = runtime.runBacktestGridSearch(
                    BacktestConfig(
                        mode = cur.mode,
                        days = cur.days,
                        symbols = cur.selectedSymbols.toList(),
                        signalInterval = cur.interval,
                        strategies = cur.selectedStrategies,
                        startBalance = baseCfg.paperBalance.toDouble(),
                        useMakerFee = cur.useMakerFee,
                        botConfig = baseCfg
                    )
                ) { pct, msg ->
                    _state.update { it.copy(progress = pct, statusText = msg) }
                }
                _state.update { it.copy(isRunning = false, progress = 1f, gridCandidates = top, statusText = "Grid complete") }
            } catch (_: CancellationException) {
                _state.update { it.copy(isRunning = false, statusText = "Canceled") }
            } catch (err: Exception) {
                _state.update { it.copy(isRunning = false, errorText = err.message ?: "Grid search error") }
            }
        }
    }
}

@Composable
fun BacktestScreen(viewModel: BacktestViewModel) {
    val s = LocalBotStrings.current
    val st = viewModel.state.collectAsStateWithLifecycle().value

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BotColors.Background)
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(s.backtestTitle, style = MaterialTheme.typography.headlineSmall)
            StatusPill("${s.cachedCandles}: ${st.cachedCandleCount}", BotColors.Accent)
        }

        // Mode segmented toggle
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SegPill(s.singleStrategy, st.mode == BacktestMode.SINGLE, Modifier.weight(1f)) {
                viewModel.onEvent(BacktestUiEvent.SelectMode(BacktestMode.SINGLE))
            }
            SegPill(s.portfolioMode, st.mode == BacktestMode.PORTFOLIO, Modifier.weight(1f)) {
                viewModel.onEvent(BacktestUiEvent.SelectMode(BacktestMode.PORTFOLIO))
            }
        }

        // Days selector
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(7, 14, 30, 90).forEach { d ->
                SegPill("${d}d", st.days == d, Modifier.weight(1f)) {
                    viewModel.onEvent(BacktestUiEvent.SelectDays(d))
                }
            }
        }

        QuantCard {
            Text(s.timeframeProfile, style = MaterialTheme.typography.bodySmall, color = BotColors.TextSecondary)
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("1m" to "1m→5m", "5m" to "5m→30m", "15m" to "15m→1h").forEach { (iv, lbl) ->
                    SegPill(lbl, st.interval == iv, Modifier.weight(1f)) {
                        viewModel.onEvent(BacktestUiEvent.SelectInterval(iv))
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(s.strategies, style = MaterialTheme.typography.bodySmall, color = BotColors.TextSecondary)
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StrategyId.entries.forEach { id ->
                    SegPill(id.displayLabel, id in st.selectedStrategies, Modifier.weight(1f)) {
                        viewModel.onEvent(BacktestUiEvent.ToggleStrategy(id))
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SegPill("Taker 0.05%", !st.useMakerFee, Modifier.weight(1f)) {
                    viewModel.onEvent(BacktestUiEvent.SetUseMakerFee(false))
                }
                SegPill("Maker 0.02%", st.useMakerFee, Modifier.weight(1f)) {
                    viewModel.onEvent(BacktestUiEvent.SetUseMakerFee(true))
                }
            }
            Spacer(Modifier.height(12.dp))
            if (st.isRunning) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(st.statusText, style = MaterialTheme.typography.bodySmall, color = BotColors.Accent, modifier = Modifier.weight(1f))
                    Text("${(st.progress * 100).toInt()}%", fontFamily = MonoFontFamily, fontSize = 11.sp, color = BotColors.Accent)
                }
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(progress = { st.progress }, modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)), color = BotColors.Accent, trackColor = BotColors.Border)
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = { viewModel.onEvent(BacktestUiEvent.Cancel) }, modifier = Modifier.fillMaxWidth(), border = BorderStroke(1.dp, BotColors.Loss)) {
                    Text(s.cancel, color = BotColors.Loss)
                }
            } else {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { viewModel.onEvent(BacktestUiEvent.Run) },
                        modifier = Modifier.weight(1.2f).height(48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BotColors.Accent)
                    ) {
                        Text(s.runBacktest, color = BotColors.Background, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { viewModel.onEvent(BacktestUiEvent.RunGridSearch) },
                        modifier = Modifier.weight(1f).height(48.dp),
                        border = BorderStroke(1.dp, BotColors.Cyan)
                    ) {
                        Text(s.optimizeGridBtn, color = BotColors.Cyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
            }
            st.errorText?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, color = BotColors.Loss, fontSize = 11.sp)
            }
        }

        st.result?.let { res ->
            QuantCard {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatsColumn(s.inSample, res.inSample, BotColors.Accent, Modifier.weight(1f))
                    Box(Modifier.width(1.dp).height(110.dp).background(BotColors.Border))
                    StatsColumn(s.outOfSample, res.outOfSample, BotColors.Purple, Modifier.weight(1f))
                }
            }
            QuantCard {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(s.equityCurve, style = MaterialTheme.typography.titleMedium)
                    Text("● ${res.config.mode.name}   -- ${s.buyAndHold}", fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.TextSecondary)
                }
                Spacer(Modifier.height(8.dp))
                EquityAndDrawdownChart(
                    points = res.equityCurve,
                    comparisonPoints = res.buyAndHoldCurve,
                    lineColor = BotColors.Accent
                )
            }
            val altIs = res.altFeeInSample
            val altOos = res.altFeeOutOfSample
            if (altIs != null && altOos != null) {
                val altLabel = if (res.config.useMakerFee) "TAKER 0.05%" else "MAKER 0.02%"
                QuantCard(containerColor = BotColors.SurfaceTerminal) {
                    Text("${s.feeComparisonLabel} ($altLabel)", style = MaterialTheme.typography.titleSmall, color = BotColors.Cyan, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatsColumn("IS ($altLabel)", altIs, BotColors.TextSecondary, Modifier.weight(1f))
                        Box(Modifier.width(1.dp).height(96.dp).background(BotColors.Border))
                        StatsColumn("OOS ($altLabel)", altOos, BotColors.TextSecondary, Modifier.weight(1f))
                    }
                }
            }
            // Consistent status footer matching actual result mode!
            QuantCard(containerColor = BotColors.SurfaceTerminal) {
                val feeTag = if (res.config.useMakerFee) "MAKER" else "TAKER"
                Text(
                    "Mode: ${res.config.mode.name} | Fee: $feeTag | Period: ${res.config.days}d | Profile: ${res.config.signalInterval} | Symbols: ${res.config.symbols.size}",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = BotColors.TextSecondary
                )
            }
        }
        if (st.gridCandidates.isNotEmpty()) {
            QuantCard(containerColor = BotColors.SurfaceTerminal, borderColor = BotColors.Cyan.copy(alpha = 0.55f)) {
                Text(s.gridTopTitle, style = MaterialTheme.typography.titleSmall, color = BotColors.Cyan, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                st.gridCandidates.forEachIndexed { idx, c ->
                    val oos = c.outOfSample
                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(
                            "#${idx + 1}  ${c.label}",
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = BotColors.TextPrimary
                        )
                        Text(
                            "OOS: ${oos.trades} trades • Win ${DecimalMath.formatPct(oos.winRatePct)} • PF ${String.format(java.util.Locale.US, "%.2f", oos.profitFactor)} • Ret ${DecimalMath.formatPct(oos.totalReturnPct, true)} • DD -${DecimalMath.formatPct(oos.maxDrawdownPct)}",
                            fontFamily = MonoFontFamily,
                            fontSize = 9.sp,
                            color = if (oos.totalReturnPct >= 0.0) BotColors.Profit else BotColors.Loss
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun StatsColumn(title: String, stats: BacktestPeriodStats, color: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = color, fontWeight = FontWeight.Bold)
        StatLine("Trades", "${stats.trades}")
        StatLine("Win Rate", DecimalMath.formatPct(stats.winRatePct), BotColors.Profit)
        StatLine("PF", String.format("%.2f", stats.profitFactor))
        StatLine("Return", DecimalMath.formatPct(stats.totalReturnPct, true), if (stats.totalReturnPct >= 0) BotColors.Profit else BotColors.Loss)
        StatLine("Max DD", "-${DecimalMath.formatPct(stats.maxDrawdownPct)}", BotColors.Loss)
    }
}

@Composable
private fun StatLine(label: String, value: String, valueColor: androidx.compose.ui.graphics.Color = BotColors.TextPrimary) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 11.sp, color = BotColors.TextSecondary)
        Text(value, fontFamily = MonoFontFamily, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = valueColor)
    }
}

@Composable
private fun SegPill(label: String, active: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) BotColors.AccentSoft else BotColors.Surface)
            .border(1.dp, if (active) BotColors.Accent else BotColors.Border, RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 11.sp, fontFamily = MonoFontFamily, color = if (active) BotColors.Accent else BotColors.TextSecondary, maxLines = 1)
    }
}

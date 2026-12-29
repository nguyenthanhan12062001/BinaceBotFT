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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.designsystem.components.EquityAndDrawdownChart
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.BacktestExitMode
import com.nexo.binance.core.model.BacktestMode
import com.nexo.binance.core.model.BacktestPeriodStats
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.feature.backtest.api.BacktestUiEvent
import java.util.Locale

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

        BacktestAiPromptCard(s = s, st = st, onEvent = viewModel::onEvent)

        // Mode segmented toggle
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SegPill(s.singleStrategy, st.mode == BacktestMode.SINGLE, Modifier.weight(1f)) {
                viewModel.onEvent(BacktestUiEvent.SelectMode(BacktestMode.SINGLE))
            }
            SegPill(s.portfolioMode, st.mode == BacktestMode.PORTFOLIO, Modifier.weight(1f)) {
                viewModel.onEvent(BacktestUiEvent.SelectMode(BacktestMode.PORTFOLIO))
            }
        }

        // Fast Runner vs Unified TradingEngine toggle
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SegPill(s.fastRunnerLabel, !st.useUnifiedEngine, Modifier.weight(1f).testTag("backtest_fast_runner")) {
                viewModel.onEvent(BacktestUiEvent.SetUseUnifiedEngine(false))
            }
            SegPill(s.unifiedEngineLabel, st.useUnifiedEngine, Modifier.weight(1f).testTag("backtest_unified_engine")) {
                viewModel.onEvent(BacktestUiEvent.SetUseUnifiedEngine(true))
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

        // Diverse Symbols + Preset Profiles + Advanced Overrides
        BacktestDiverseControlsSection(s = s, st = st, onEvent = viewModel::onEvent)

        QuantCard {
            Text(s.timeframeProfile, style = MaterialTheme.typography.bodySmall, color = BotColors.TextSecondary)
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("1m", "5m", "15m", "30m", "1h", "4h").forEach { iv ->
                    SegPill(iv, st.interval == iv, Modifier.weight(1f)) {
                        viewModel.onEvent(BacktestUiEvent.SelectInterval(iv))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(if (s.isVi) "Chế độ thoát lệnh (ablation)" else "Exit Mode (ablation)", style = MaterialTheme.typography.bodySmall, color = BotColors.TextSecondary)
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BacktestExitMode.entries.forEach { mode ->
                    val shortLbl = when (mode) {
                        BacktestExitMode.DEFAULT -> "Default"
                        BacktestExitMode.FIXED_TP -> "Fixed TP"
                        BacktestExitMode.TRAILING_ONLY -> "Trail"
                        BacktestExitMode.NO_PARTIAL -> "No Part"
                    }
                    SegPill(shortLbl, st.exitMode == mode, Modifier.weight(1f)) {
                        viewModel.onEvent(BacktestUiEvent.SelectExitMode(mode))
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(s.strategies, style = MaterialTheme.typography.bodySmall, color = BotColors.TextSecondary)
            Spacer(Modifier.height(6.dp))
            val testableStrategies = StrategyId.entries.filter { it != StrategyId.EXTERNAL }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                testableStrategies.chunked(3).forEach { rowStrats ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        rowStrats.forEach { id ->
                            SegPill(id.displayLabel, id in st.selectedStrategies, Modifier.weight(1f)) {
                                viewModel.onEvent(BacktestUiEvent.ToggleStrategy(id))
                            }
                        }
                        repeat(3 - rowStrats.size) { Spacer(Modifier.weight(1f)) }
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
                OutlinedButton(onClick = { viewModel.onEvent(BacktestUiEvent.Cancel) }, modifier = Modifier.fillMaxWidth().height(48.dp), border = BorderStroke(1.dp, BotColors.Loss)) {
                    Text(s.cancel, color = BotColors.Loss)
                }
            } else {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { viewModel.onEvent(BacktestUiEvent.Run) },
                        modifier = Modifier.weight(1.2f).height(48.dp).testTag("backtest_run_btn"),
                        colors = ButtonDefaults.buttonColors(containerColor = BotColors.Accent)
                    ) {
                        Text(s.runBacktest, color = BotColors.Background, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { viewModel.onEvent(BacktestUiEvent.RunGridSearch) },
                        modifier = Modifier.weight(1f).height(48.dp).testTag("backtest_grid_btn"),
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

        // Batch Multi-Scenario Benchmark Card & Leaderboard
        BacktestBatchBenchmarkCard(s = s, st = st, onEvent = viewModel::onEvent)

        if (st.slippageSampleCount > 0 || st.makerFillRatePct != null) {
            QuantCard(containerColor = BotColors.SurfaceTerminal) {
                Text(s.executionFeedbackTitle, style = MaterialTheme.typography.titleSmall, color = BotColors.Accent, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                val fillTxt = st.makerFillRatePct?.let { String.format(Locale.US, " • Maker %.0f%%", it) }.orEmpty()
                Text(
                    "n=${st.slippageSampleCount} • p50 ${String.format(Locale.US, "%.3f%%", st.slippageP50Pct)} • p75 ${String.format(Locale.US, "%.3f%%", st.slippageP75Pct)} • p90 ${String.format(Locale.US, "%.3f%%", st.slippageP90Pct)}$fillTxt",
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = BotColors.TextSecondary
                )
                if (st.recommendedSlippageRate != null) {
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { viewModel.onEvent(BacktestUiEvent.ApplyCalibratedSlippage) },
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("backtest_apply_slippage_btn"),
                        border = BorderStroke(1.dp, BotColors.Accent)
                    ) {
                        Text(s.applySlippageBtn, fontSize = 12.sp, color = BotColors.Accent, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        BacktestAiAdviceCard(s = s, st = st)

        st.result?.let { res ->
            QuantCard {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatsColumn(s.inSample, res.inSample, BotColors.Accent, Modifier.weight(1f))
                    Box(Modifier.width(1.dp).height(110.dp).background(BotColors.Border))
                    StatsColumn(s.outOfSample, res.outOfSample, BotColors.Purple, Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { viewModel.onEvent(BacktestUiEvent.ApplyCurrentToBot) },
                    modifier = Modifier.fillMaxWidth().height(48.dp).testTag("backtest_apply_current_btn"),
                    border = BorderStroke(1.dp, BotColors.Profit)
                ) {
                    Text(s.applyToBotBtn, color = BotColors.Profit, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            QuantCard {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(s.equityCurve, style = MaterialTheme.typography.titleMedium)
                    Text("● ${res.config.mode.name}   -- ${s.buyAndHold}", fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.TextSecondary)
                }
                Spacer(Modifier.height(8.dp))
                EquityAndDrawdownChart(points = res.equityCurve, comparisonPoints = res.buyAndHoldCurve, lineColor = BotColors.Accent)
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
            QuantCard(containerColor = BotColors.SurfaceTerminal) {
                val feeTag = if (res.config.useMakerFee) "MAKER" else "TAKER"
                val q = res.quantMetrics
                val precisionTag = buildString {
                    if (q.intraBar1mUsed) append(" | 1m Intra-bar")
                    if (q.historicalFundingUsed) append(" | Hist Funding")
                }
                Text(
                    "Mode: ${res.config.mode.name} | Fee: $feeTag | Exit: ${res.config.exitMode.name} | Period: ${res.config.days}d | Profile: ${res.config.signalInterval}$precisionTag",
                    fontFamily = MonoFontFamily, fontSize = 10.sp, color = BotColors.TextSecondary
                )
                if (res.dataRangeLabel.isNotBlank() || res.skippedSignalsCount > 0 || res.combosTested > 1) {
                    Spacer(Modifier.height(4.dp))
                    val stressLabel = when (res.stressTestPositive) {
                        true -> "PASS"
                        false -> "FAIL"
                        null -> "N/A"
                    }
                    val stressColor = when (res.stressTestPositive) {
                        true -> BotColors.Profit
                        false -> BotColors.Warning
                        null -> BotColors.TextSecondary
                    }
                    Text(
                        "Data: ${res.dataRangeLabel.ifBlank { "-" }} • Combos: ${res.combosTested} • Skipped: ${res.skippedSignalsCount} • +50% Cost Stress: $stressLabel",
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = stressColor
                    )
                }
                res.validationStats?.let { v ->
                    res.lockedTestStats?.let { lt ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Val (20%): ${v.trades}t PF ${String.format(Locale.US, "%.2f", v.profitFactor)} Ret ${DecimalMath.formatPct(v.totalReturnPct, true)}  |  Locked Test (20%): ${lt.trades}t PF ${String.format(Locale.US, "%.2f", lt.profitFactor)} Ret ${DecimalMath.formatPct(lt.totalReturnPct, true)}",
                            fontFamily = MonoFontFamily,
                            fontSize = 10.sp,
                            color = BotColors.Accent
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Quant: Sharpe ${String.format(Locale.US, "%.2f", q.sharpeRatio)} • Sortino ${String.format(Locale.US, "%.2f", q.sortinoRatio)} • Calmar ${String.format(Locale.US, "%.2f", q.calmarRatio)} | MC(500x) Med ${DecimalMath.formatPct(q.monteCarloMedianRetPct, true)} • P95 DD -${DecimalMath.formatPct(q.monteCarloP95DdPct)} • Ruin ${String.format(Locale.US, "%.1f%%", q.monteCarloRuinProbPct)}",
                    fontFamily = MonoFontFamily, fontSize = 10.sp, color = BotColors.TextSecondary
                )
            }
            if (st.skipReasonBreakdown.isNotEmpty()) {
                QuantCard(containerColor = BotColors.SurfaceTerminal) {
                    Text(s.skipReasonsTitle, style = MaterialTheme.typography.titleSmall, color = BotColors.Warning, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    st.skipReasonBreakdown.forEach { (reason, count) ->
                        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(reason, fontSize = 11.sp, color = BotColors.TextPrimary, modifier = Modifier.weight(1f))
                            Text("${count}x", fontFamily = MonoFontFamily, fontSize = 11.sp, color = BotColors.Warning)
                        }
                    }
                }
            }
            if (res.walkForwardWindows.isNotEmpty()) {
                QuantCard(containerColor = BotColors.SurfaceTerminal) {
                    Text("Walk-Forward (${res.walkForwardWindows.size} cửa sổ cuốn chiếu)", style = MaterialTheme.typography.titleSmall, color = BotColors.Purple, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    res.walkForwardWindows.forEach { w ->
                        val ws = w.stats
                        Text(
                            "W${w.windowIndex}: ${ws.trades} lệnh • Win ${DecimalMath.formatPct(ws.winRatePct)} • PF ${String.format(Locale.US, "%.2f", ws.profitFactor)} • Ret ${DecimalMath.formatPct(ws.totalReturnPct, true)} • DD -${DecimalMath.formatPct(ws.maxDrawdownPct)}",
                            fontFamily = MonoFontFamily, fontSize = 10.sp,
                            color = if (ws.totalReturnPct >= 0.0) BotColors.Profit else BotColors.Loss
                        )
                    }
                }
            }
        }
        if (st.gridCandidates.isNotEmpty()) {
            QuantCard(containerColor = BotColors.SurfaceTerminal, borderColor = BotColors.Cyan.copy(alpha = 0.55f)) {
                Text(s.gridTopTitle, style = MaterialTheme.typography.titleSmall, color = BotColors.Cyan, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                st.gridCandidates.forEachIndexed { idx, c ->
                    val oos = c.outOfSample
                    val isAiPick = st.aiAdvice?.recommendedCandidateIndex == idx
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "#${idx + 1}  ${c.label}${if (isAiPick) " ★ AI" else ""}",
                                fontFamily = MonoFontFamily,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isAiPick) BotColors.Profit else BotColors.TextPrimary
                            )
                            Text(
                                "OOS: ${oos.trades} trades • Win ${DecimalMath.formatPct(oos.winRatePct)} • PF ${String.format(Locale.US, "%.2f", oos.profitFactor)} • Ret ${DecimalMath.formatPct(oos.totalReturnPct, true)} • DD -${DecimalMath.formatPct(oos.maxDrawdownPct)}",
                                fontFamily = MonoFontFamily,
                                fontSize = 9.sp,
                                color = if (oos.totalReturnPct >= 0.0) BotColors.Profit else BotColors.Loss
                            )
                        }
                        OutlinedButton(
                            onClick = { viewModel.onEvent(BacktestUiEvent.ApplyGridCandidateToBot(c)) },
                            modifier = Modifier.height(48.dp).testTag("backtest_apply_grid_$idx"),
                            border = BorderStroke(1.dp, BotColors.Profit)
                        ) {
                            Text(s.applyToBotBtn, fontSize = 10.sp, color = BotColors.Profit, maxLines = 1)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(92.dp))
    }
}

@Composable
private fun StatsColumn(title: String, stats: BacktestPeriodStats, color: Color, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = color, fontWeight = FontWeight.Bold)
        StatLine("Trades", "${stats.trades}")
        StatLine("Win Rate", DecimalMath.formatPct(stats.winRatePct), BotColors.Profit)
        StatLine("PF", String.format(Locale.US, "%.2f", stats.profitFactor))
        StatLine("Return", DecimalMath.formatPct(stats.totalReturnPct, true), if (stats.totalReturnPct >= 0) BotColors.Profit else BotColors.Loss)
        StatLine("Max DD", "-${DecimalMath.formatPct(stats.maxDrawdownPct)}", BotColors.Loss)
    }
}

@Composable
private fun StatLine(label: String, value: String, valueColor: Color = BotColors.TextPrimary) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 11.sp, color = BotColors.TextSecondary)
        Text(value, fontFamily = MonoFontFamily, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = valueColor)
    }
}

@Composable
private fun SegPill(label: String, active: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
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

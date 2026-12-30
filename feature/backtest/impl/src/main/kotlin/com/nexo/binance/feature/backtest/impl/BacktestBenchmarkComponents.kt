package com.nexo.binance.feature.backtest.impl

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.BotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.BacktestBenchmarkType
import com.nexo.binance.core.model.BotScenarioPreset
import com.nexo.binance.feature.backtest.api.BacktestUiEvent
import com.nexo.binance.feature.backtest.api.BacktestUiState
import java.util.Locale

private val BACKTEST_PRESETS: List<Pair<BotScenarioPreset, String>> = listOf(
    BotScenarioPreset.CONSERVATIVE to "An toàn",
    BotScenarioPreset.ACTIVE_OVERNIGHT to "Đêm / Sideway",
    BotScenarioPreset.GROWTH_RUNNER to "Gồng sóng",
    BotScenarioPreset.HYPER_SCALP to "Siêu lướt 5m",
    BotScenarioPreset.DANGER_HUNTER to "Biến động",
    BotScenarioPreset.ANTI_CROWD to "Anti-Crowd",
    BotScenarioPreset.SMART_MONEY to "Smart Money",
    BotScenarioPreset.QUANT_ALPHA to "Alpha"
)

@Composable
internal fun BacktestDiverseControlsSection(
    s: BotStrings,
    st: BacktestUiState,
    onEvent: (BacktestUiEvent) -> Unit
) {
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }

    // 1. Coin Pair Multi-Select
    QuantCard {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(if (s.isVi) "Cặp coin kiểm thử (${st.selectedSymbols.size})" else "Test Symbols (${st.selectedSymbols.size})", style = MaterialTheme.typography.bodySmall, color = BotColors.TextSecondary)
            Text(if (s.isVi) "Chọn 1 hoặc nhiều cặp" else "Multi-select", fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.TextMuted)
        }
        Spacer(Modifier.height(6.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            st.availableSymbols.chunked(3).forEach { rowSyms ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    rowSyms.forEach { sym ->
                        BtChoicePill(
                            label = sym.removeSuffix("USDT"),
                            active = sym in st.selectedSymbols,
                            modifier = Modifier.weight(1f).testTag("backtest_sym_$sym")
                        ) { onEvent(BacktestUiEvent.ToggleSymbol(sym)) }
                    }
                    repeat(3 - rowSyms.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        // 2. Quick Preset Loader
        Text(if (s.isVi) "Nạp nhanh Hồ sơ Preset" else "Load Preset Profile", style = MaterialTheme.typography.bodySmall, color = BotColors.TextSecondary)
        Spacer(Modifier.height(6.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            BACKTEST_PRESETS.chunked(4).forEach { rowPresets ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    rowPresets.forEach { (preset, label) ->
                        BtChoicePill(
                            label = label,
                            active = st.selectedPreset == preset,
                            accent = if (preset == BotScenarioPreset.HYPER_SCALP) BotColors.Warning else BotColors.Accent,
                            modifier = Modifier.weight(1f).testTag("backtest_preset_${preset.id}")
                        ) { onEvent(BacktestUiEvent.LoadPreset(preset)) }
                    }
                    repeat(4 - rowPresets.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }

    // 3. Collapsible Advanced Tuning Card
    QuantCard(containerColor = BotColors.SurfaceTerminal) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable { advancedExpanded = !advancedExpanded }
                .testTag("backtest_advanced_toggle"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.Tune, contentDescription = null, tint = BotColors.Cyan, modifier = Modifier.size(18.dp))
                Column {
                    Text(if (s.isVi) "Tinh chỉnh tham số nâng cao" else "Advanced Parameter Overrides", style = MaterialTheme.typography.titleSmall, color = BotColors.TextPrimary)
                    Text(
                        "${st.leverage}x • Risk ${String.format(Locale.US, "%.2f%%", st.riskPerTradePct)} • SL ${st.slAtrOverride?.let { "${it}×" } ?: "Auto"} • RR ${st.rrOverride?.toString() ?: "Auto"}",
                        fontSize = 10.sp,
                        fontFamily = MonoFontFamily,
                        color = BotColors.Cyan
                    )
                }
            }
            Icon(
                imageVector = if (advancedExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = if (advancedExpanded) "Collapse" else "Expand",
                tint = BotColors.TextSecondary,
                modifier = Modifier.size(20.dp)
            )
        }
        AnimatedVisibility(visible = advancedExpanded) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                ParamSelectorRow(
                    title = if (s.isVi) "Đòn bẩy" else "Leverage",
                    items = listOf(1 to "1x", 3 to "3x", 5 to "5x", 10 to "10x"),
                    selected = st.leverage,
                    onSelect = { onEvent(BacktestUiEvent.SelectLeverage(it)) }
                )
                ParamSelectorRow(
                    title = if (s.isVi) "Rủi ro / lệnh" else "Risk / trade",
                    items = listOf(0.25 to "0.25%", 0.5 to "0.5%", 1.0 to "1.0%", 2.0 to "2.0%"),
                    selected = st.riskPerTradePct,
                    onSelect = { onEvent(BacktestUiEvent.SelectRiskPct(it)) }
                )
                ParamSelectorRow(
                    title = "SL × ATR",
                    items = listOf(null to "Auto", 1.2 to "1.2×", 1.8 to "1.8×", 2.5 to "2.5×", 3.2 to "3.2×"),
                    selected = st.slAtrOverride,
                    onSelect = { onEvent(BacktestUiEvent.SelectSlAtr(it)) }
                )
                ParamSelectorRow(
                    title = "Target R:R",
                    items = listOf(null to "Auto", 1.0 to "1.0", 1.5 to "1.5", 2.2 to "2.2", 3.0 to "3.0"),
                    selected = st.rrOverride,
                    onSelect = { onEvent(BacktestUiEvent.SelectRr(it)) }
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BtChoicePill("Strict", st.strictFilters, Modifier.weight(1f)) { onEvent(BacktestUiEvent.ToggleStrictFilters) }
                    BtChoicePill("Pullback", st.trendPullback, Modifier.weight(1f)) { onEvent(BacktestUiEvent.ToggleTrendPullback) }
                    BtChoicePill("Regime", st.regimeRoutingEnabled, Modifier.weight(1f)) { onEvent(BacktestUiEvent.ToggleRegimeRouting) }
                    BtChoicePill("Runner", st.runnerModeEnabled, Modifier.weight(1f)) { onEvent(BacktestUiEvent.ToggleRunnerMode) }
                }
            }
        }
    }
}

@Composable
internal fun BacktestBatchBenchmarkCard(
    s: BotStrings,
    st: BacktestUiState,
    onEvent: (BacktestUiEvent) -> Unit
) {
    QuantCard(borderColor = BotColors.Purple.copy(alpha = 0.55f)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.CompareArrows, contentDescription = null, tint = BotColors.Purple, modifier = Modifier.size(18.dp))
                Text(if (s.isVi) "Đấu trường Backtest đa kịch bản" else "Multi-Scenario Benchmark", style = MaterialTheme.typography.titleSmall, color = BotColors.Purple, fontWeight = FontWeight.Bold)
            }
            StatusPill("${st.days}d", BotColors.Purple)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            if (s.isVi) "Tải nến 1 lần rồi chạy so sánh hàng loạt Preset, Khung giờ, Chiến lược hoặc Chế độ thoát lệnh."
            else "Downloads candles once and ranks Presets, Timeframes, Solo Strategies, or Exit/Filter Ablations side-by-side.",
            fontSize = 11.sp,
            color = BotColors.TextSecondary
        )
        Spacer(Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            BacktestBenchmarkType.entries.chunked(2).forEach { pair ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    pair.forEach { t ->
                        BtChoicePill(
                            label = if (s.isVi) t.labelVi else t.labelEn,
                            active = st.benchmarkType == t,
                            accent = BotColors.Purple,
                            modifier = Modifier.weight(1f).testTag("backtest_bench_type_${t.id}")
                        ) { onEvent(BacktestUiEvent.SelectBenchmarkType(t)) }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { onEvent(BacktestUiEvent.RunBenchmark) },
            enabled = !st.isRunning,
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("backtest_run_benchmark_btn"),
            colors = ButtonDefaults.buttonColors(containerColor = BotColors.Purple)
        ) {
            Text(
                if (s.isVi) "Chạy so sánh (${st.benchmarkType.labelVi})" else "Run Benchmark (${st.benchmarkType.labelEn})",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp
            )
        }

        if (st.benchmarkEntries.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(
                if (s.isVi) "Bảng xếp hạng (Out-of-Sample + Stress +50% phí)" else "Benchmark Leaderboard (Locked OOS + 50% Cost Stress)",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = BotColors.TextPrimary
            )
            Spacer(Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                st.benchmarkEntries.forEachIndexed { idx, entry ->
                    val oos = entry.outOfSample
                    val selected = entry.id == st.selectedBenchmarkId
                    val retColor = if (oos.totalReturnPct >= 0.0) BotColors.Profit else BotColors.Loss
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) BotColors.Purple.copy(alpha = 0.14f) else BotColors.SurfaceTerminal)
                            .border(1.dp, if (selected) BotColors.Purple else BotColors.Border, RoundedCornerShape(10.dp))
                            .clickable { onEvent(BacktestUiEvent.InspectBenchmarkEntry(entry)) }
                            .padding(10.dp)
                            .testTag("backtest_bench_row_$idx")
                    ) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "#${idx + 1} ${entry.title}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (idx == 0) BotColors.Accent else BotColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(entry.subtitle, fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                StatusPill(
                                    label = if (entry.stressPositive) "PASS" else "FAIL",
                                    color = if (entry.stressPositive) BotColors.Profit else BotColors.Warning
                                )
                                OutlinedButton(
                                    onClick = { onEvent(BacktestUiEvent.ApplyBenchmarkEntry(entry)) },
                                    modifier = Modifier.height(48.dp).testTag("backtest_bench_apply_$idx"),
                                    border = BorderStroke(1.dp, BotColors.Profit)
                                ) {
                                    Text(if (s.isVi) "Áp dụng" else "Apply", fontSize = 10.sp, color = BotColors.Profit, maxLines = 1)
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "${oos.trades} lệnh • Win ${DecimalMath.formatPct(oos.winRatePct)} • PF ${String.format(Locale.US, "%.2f", oos.profitFactor)} • Ret ${DecimalMath.formatPct(oos.totalReturnPct, true)} • DD -${DecimalMath.formatPct(oos.maxDrawdownPct)} • Sh ${String.format(Locale.US, "%.2f", entry.sharpeRatio)}",
                            fontSize = 10.sp,
                            fontFamily = MonoFontFamily,
                            color = retColor
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> ParamSelectorRow(
    title: String,
    items: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, fontSize = 10.sp, color = BotColors.TextSecondary)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items.forEach { (value, label) ->
                BtChoicePill(
                    label = label,
                    active = value == selected,
                    accent = BotColors.Cyan,
                    modifier = Modifier.weight(1f)
                ) { onSelect(value) }
            }
        }
    }
}

@Composable
internal fun BtChoicePill(
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    accent: Color = BotColors.Accent,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) accent.copy(alpha = 0.16f) else BotColors.Surface)
            .border(1.dp, if (active) accent else BotColors.Border, RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(vertical = 10.dp, horizontal = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            fontSize = 10.sp,
            fontFamily = MonoFontFamily,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            color = if (active) accent else BotColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

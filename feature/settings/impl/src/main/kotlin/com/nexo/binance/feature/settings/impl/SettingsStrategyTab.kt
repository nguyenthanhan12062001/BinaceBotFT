package com.nexo.binance.feature.settings.impl

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Balance
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.BotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.feature.settings.api.BotToggle
import com.nexo.binance.feature.settings.api.SettingsUiEvent
import com.nexo.binance.feature.settings.api.SettingsUiState

@Composable
internal fun SettingsStrategyTab(
    s: BotStrings,
    st: SettingsUiState,
    onEvent: (SettingsUiEvent) -> Unit
) {
    val cfg = st.config
    var symbolsDraft by remember(st.symbolsText) { mutableStateOf(st.symbolsText) }
    var editingSymbols by remember { mutableStateOf(false) }
    var execExpanded by remember { mutableStateOf(true) }
    var filtersExpanded by remember { mutableStateOf(false) }
    var exitExpanded by remember { mutableStateOf(false) }

    val execOn = listOf(
        cfg.entryOrderType == EntryOrderType.LIMIT_MAKER,
        cfg.postOnlyMakerEnabled,
        cfg.marketFallbackOnTimeoutEnabled,
        cfg.smartScannerEnabled,
        cfg.regimeRoutingEnabled,
        cfg.smartLadderEnabled,
        cfg.leaderRotationEnabled,
        cfg.intrabarEntryEnabled
    ).count { it }
    val filtersOn = listOf(
        cfg.strictEntryFiltersEnabled,
        cfg.trendPullbackEnabled,
        cfg.requireConsensus,
        cfg.btcMacroFilterEnabled,
        cfg.sessionFilterEnabled,
        cfg.obiFilterEnabled,
        cfg.dangerMarketMode
    ).count { it }
    val exitOn = listOf(
        cfg.breakevenEnabled,
        cfg.partialTpEnabled,
        cfg.trailingStopEnabled,
        cfg.timeStopBars > 0,
        cfg.meanTargetExitEnabled,
        cfg.timeDecayRoiEnabled,
        cfg.makerTpEnabled,
        cfg.paperWickSimulation
    ).count { it }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        QuantCard {
            SettingsSectionHeader(Icons.Filled.Schedule, BotColors.Accent, if (s.isVi) "Cặp giao dịch & Khung giờ" else "Pairs & Timeframe")

            SettingsRowFrame(Icons.Filled.Inventory2, BotColors.Accent, s.symbols) {
                if (!editingSymbols) {
                    SettingsDropdownBox(
                        selectedLabel = st.symbolsText,
                        options = listOf(
                            "BTCUSDT, ETHUSDT" to "BTCUSDT, ETHUSDT",
                            "BTCUSDT, ETHUSDT, SOLUSDT" to "BTCUSDT, ETHUSDT, SOLUSDT",
                            "BTCUSDT, ETHUSDT, SOLUSDT, NEARUSDT" to "BTC, ETH, SOL, NEAR",
                            "BTCUSDT" to "BTCUSDT",
                            "__custom__" to if (s.isVi) "Tùy chỉnh…" else "Custom…"
                        ),
                        onSelect = { pick ->
                            if (pick == "__custom__") editingSymbols = true
                            else {
                                symbolsDraft = pick
                                onEvent(SettingsUiEvent.UpdateSymbols(pick))
                            }
                        }
                    )
                } else {
                    SettingsInlineInputRow(Icons.Filled.Inventory2, BotColors.Accent, "", symbolsDraft, "BTCUSDT,ETHUSDT") { symbolsDraft = it }
                }
            }
            if (editingSymbols) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Text(
                        text = if (s.isVi) "Áp dụng cặp" else "Apply Symbols",
                        color = BotColors.Profit,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                editingSymbols = false
                                onEvent(SettingsUiEvent.UpdateSymbols(symbolsDraft))
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            val tfMap = listOf(
                "1m" to "1m → 5m (Scalp)",
                "5m" to "5m → 30m",
                "15m" to "15m → 1h",
                "30m" to "30m → 4h",
                "1h" to "1h → 4h",
                "4h" to "4h → 1d"
            )
            val activeTfLabel = tfMap.firstOrNull { it.first == cfg.signalInterval }?.second ?: "15m → 1h"
            SettingsRowFrame(Icons.Filled.Schedule, BotColors.Accent, s.timeframeProfile) {
                SettingsDropdownBox(activeTfLabel, tfMap) { onEvent(SettingsUiEvent.SelectInterval(it)) }
            }

            val levOptions = listOf(1, 2, 3, 5, 10, 20).map { it.toString() to "${it}x ISOLATED" }
            SettingsRowFrame(Icons.Filled.Balance, BotColors.Accent, s.leverage) {
                SettingsDropdownBox("${cfg.leverage}x ISOLATED", levOptions) { v ->
                    v.toIntOrNull()?.let { onEvent(SettingsUiEvent.SelectLeverage(it)) }
                }
            }

        }

        QuantCard {
            val selectableStrategies = StrategyId.entries.filter { it != StrategyId.EXTERNAL }
            SettingsSectionHeader(Icons.Filled.Bolt, BotColors.Accent, s.strategies) {
                StatusPill("${cfg.activeStrategies.count { it != StrategyId.EXTERNAL }}/${selectableStrategies.size}", BotColors.Accent)
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                selectableStrategies.chunked(3).forEach { rowItems ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        rowItems.forEach { id ->
                            val shortLabel = if (id == StrategyId.MEAN_REVERSION) "Mean Rev" else id.displayLabel
                            StrategyCheckPill(shortLabel, id in cfg.activeStrategies, { onEvent(SettingsUiEvent.ToggleStrategy(id)) }, Modifier.weight(1f), testTag = "strategy_${id.id}")
                        }
                        repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }

        SettingsCollapsibleCard(
            icon = Icons.Filled.SwapVert,
            iconTint = BotColors.Cyan,
            title = if (s.isVi) "Khớp lệnh & Quét thông minh ($execOn/8)" else "Execution & Scanner ($execOn/8)",
            expanded = execExpanded,
            onToggleExpand = { execExpanded = !execExpanded },
            testTag = "settings_strategy_exec_toggle"
        ) {
            SettingsToggleRow(Icons.Filled.Bolt, BotColors.Profit, if (s.isVi) "Vào lệnh giữa nến (Intrabar)" else "Mid-Candle Intrabar Entry", cfg.intrabarEntryEnabled, testTag = "toggle_intrabar_entry") {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.INTRABAR_ENTRY, it))
            }
            SettingsToggleRow(Icons.Filled.SwapVert, BotColors.Accent, s.makerOrderToggle, cfg.entryOrderType == EntryOrderType.LIMIT_MAKER) { checked ->
                onEvent(SettingsUiEvent.SetEntryOrderType(if (checked) EntryOrderType.LIMIT_MAKER else EntryOrderType.MARKET))
            }
            SettingsToggleRow(Icons.Filled.SwapVert, BotColors.Profit, if (s.isVi) "Post-Only GTX thật (Chasing)" else "Post-Only LIMIT_MAKER (GTX)", cfg.postOnlyMakerEnabled) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.POST_ONLY_MAKER, it))
            }
            SettingsToggleRow(Icons.Filled.Bolt, BotColors.Cyan, if (s.isVi) "Fallback MARKET khi GTX quá giờ" else "Market fallback on GTX timeout", cfg.marketFallbackOnTimeoutEnabled) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.MARKET_FALLBACK_TIMEOUT, it))
            }
            SettingsToggleRow(Icons.Filled.Search, BotColors.Profit, s.smartScannerToggle, cfg.smartScannerEnabled) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.SMART_SCANNER, it))
            }
            SettingsToggleRow(Icons.Filled.AutoAwesome, BotColors.Cyan, if (s.isVi) "Regime Routing + Điểm tín hiệu" else "Regime Routing + Signal Score", cfg.regimeRoutingEnabled) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.REGIME_ROUTING, it))
            }
            SettingsToggleRow(Icons.Filled.Bolt, BotColors.Warning, if (s.isVi) "Rải lệnh thông minh (DCA 3 nhịp)" else "Smart Order Laddering (3-step DCA)", cfg.smartLadderEnabled, testTag = "toggle_smart_ladder") {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.SMART_LADDER, it))
            }
            SettingsToggleRow(Icons.AutoMirrored.Filled.ShowChart, BotColors.Profit, if (s.isVi) "Xoay vòng Leader RS (Relative Strength)" else "Cross-Sectional Leader Rotation", cfg.leaderRotationEnabled, testTag = "toggle_leader_rotation") {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.LEADER_ROTATION, it))
            }
        }

        SettingsCollapsibleCard(
            icon = Icons.Filled.Shield,
            iconTint = BotColors.Profit,
            title = if (s.isVi) "Bộ lọc vào lệnh ($filtersOn/7)" else "Entry Filters ($filtersOn/7)",
            expanded = filtersExpanded,
            onToggleExpand = { filtersExpanded = !filtersExpanded },
            testTag = "settings_strategy_filters_toggle"
        ) {
            SettingsToggleRow(Icons.Filled.Shield, BotColors.Profit, s.strictFiltersToggle, cfg.strictEntryFiltersEnabled) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.STRICT_FILTERS, it))
            }
            SettingsToggleRow(Icons.AutoMirrored.Filled.ShowChart, BotColors.Accent, s.trendPullbackToggle, cfg.trendPullbackEnabled) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.TREND_PULLBACK, it))
            }
            SettingsToggleRow(Icons.Filled.Bolt, BotColors.Purple, s.consensusToggle, cfg.requireConsensus) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.REQUIRE_CONSENSUS, it))
            }
            SettingsToggleRow(Icons.Filled.Balance, BotColors.Cyan, s.btcMacroToggle, cfg.btcMacroFilterEnabled) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.BTC_MACRO, it))
            }
            SettingsToggleRow(Icons.Filled.CalendarToday, BotColors.TextSecondary, s.weekendSkipToggle, cfg.sessionFilterEnabled) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.SESSION_FILTER, it))
            }
            SettingsToggleRow(Icons.Filled.Shield, BotColors.Cyan, if (s.isVi) "Chặn lệch sổ lệnh L1 (OBI)" else "L1 Order Book Imbalance Guard", cfg.obiFilterEnabled, testTag = "toggle_obi_filter") {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.OBI_FILTER, it))
            }
            SettingsToggleRow(Icons.Filled.Warning, BotColors.Warning, s.dangerMarketToggle, cfg.dangerMarketMode) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.DANGER_MARKET, it))
            }
        }

        SettingsCollapsibleCard(
            icon = Icons.Filled.VerifiedUser,
            iconTint = BotColors.Warning,
            title = if (s.isVi) "Kế hoạch thoát lệnh ($exitOn/8)" else "Exit Plan ($exitOn/8)",
            expanded = exitExpanded,
            onToggleExpand = { exitExpanded = !exitExpanded },
            testTag = "settings_strategy_exit_toggle"
        ) {
            SettingsToggleRow(Icons.Filled.VerifiedUser, BotColors.Profit, s.breakevenToggle, cfg.breakevenEnabled) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.BREAKEVEN, it))
            }
            SettingsToggleRow(Icons.Filled.PieChart, BotColors.Cyan, s.partialTpToggle, cfg.partialTpEnabled) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.PARTIAL_TP, it))
            }
            SettingsToggleRow(Icons.AutoMirrored.Filled.ShowChart, BotColors.Warning, s.trailingStopToggle, cfg.trailingStopEnabled) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.TRAILING_STOP, it))
            }
            SettingsToggleRow(Icons.Filled.Schedule, BotColors.Warning, s.timeStopToggle, cfg.timeStopBars > 0) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.TIME_STOP, it))
            }
            SettingsToggleRow(Icons.AutoMirrored.Filled.ShowChart, BotColors.Cyan, if (s.isVi) "Chốt hồi về Mean (BB/VWAP)" else "Mean-Target Exit (BB/VWAP)", cfg.meanTargetExitEnabled, testTag = "toggle_mean_target_exit") {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.MEAN_TARGET_EXIT, it))
            }
            SettingsToggleRow(Icons.Filled.Schedule, BotColors.Accent, if (s.isVi) "Time-Decay ROI (hạ TP theo thời gian)" else "Time-Decay ROI Exit", cfg.timeDecayRoiEnabled, testTag = "toggle_time_decay_roi") {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.TIME_DECAY_ROI, it))
            }
            SettingsToggleRow(Icons.Filled.SwapVert, BotColors.Profit, if (s.isVi) "TP Maker (phí 0.02%, 0 trượt)" else "Maker TP Exit (0.02% fee)", cfg.makerTpEnabled) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.MAKER_TP, it))
            }
            SettingsToggleRow(Icons.Filled.AutoFixHigh, BotColors.Profit, s.paperWickToggle, cfg.paperWickSimulation) {
                onEvent(SettingsUiEvent.ToggleSetting(BotToggle.PAPER_WICK_SIM, it))
            }
        }
    }
}

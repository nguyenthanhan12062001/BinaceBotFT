package com.nexo.binance.feature.chart.impl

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.designsystem.components.ElevatedQuantCard
import com.nexo.binance.core.designsystem.components.InteractiveCandlestickSuite
import com.nexo.binance.core.designsystem.components.PositionRangeBarV2
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.BotDesignTokens
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.feature.chart.api.ChartUiEvent
import com.nexo.binance.feature.chart.api.ChartUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ChartViewModel(
    private val runtime: BotRuntimeManager
) : ViewModel() {
    private val _state = MutableStateFlow(ChartUiState())
    val state: StateFlow<ChartUiState> = _state.asStateFlow()

    private val customCandles = MutableStateFlow<List<com.nexo.binance.core.model.Candle>>(emptyList())
    private val selectedIntervalFlow = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch {
            combine(runtime.snapshot, runtime.configState, selectedIntervalFlow, customCandles) { snap, cfg, customTf, extraRaw ->
                val syms = cfg.symbols.ifEmpty { listOf("BTCUSDT", "ETHUSDT") }
                val activeSym = _state.value.selectedSymbol.takeIf { it in syms } ?: syms.first()
                runtime.control.activeSymbol = activeSym
                val viewTf = customTf ?: cfg.activeProfile.signalInterval
                val candles = if (viewTf == cfg.activeProfile.signalInterval && extraRaw.isEmpty()) {
                    snap.analyzedBySymbol[activeSym].orEmpty()
                } else if (extraRaw.isNotEmpty()) {
                    com.nexo.binance.core.common.Indicators.analyzeSignal(extraRaw)
                } else {
                    snap.analyzedBySymbol[activeSym].orEmpty()
                }
                val market = snap.marketSnapshots.firstOrNull { it.symbol == activeSym }
                val slot = snap.engineState.slots.values.firstOrNull { it.symbol == activeSym }
                val livePx = snap.livePrices[activeSym] ?: market?.price ?: candles.lastOrNull()?.candle?.close ?: 0.0
                val liveTs = snap.livePricesUpdatedMs[activeSym] ?: market?.lastUpdatedMs ?: 0L

                _state.value.copy(
                    symbols = syms,
                    selectedSymbol = activeSym,
                    signalInterval = cfg.activeProfile.signalInterval,
                    trendInterval = cfg.activeProfile.trendInterval,
                    chartInterval = viewTf,
                    candles = candles,
                    activeSlot = slot,
                    latestPrice = livePx,
                    lastPriceUpdatedMs = liveTs,
                    changePct = market?.changePct ?: 0.0,
                    syncError = snap.lastSyncError,
                    aiNewsGate = snap.aiNewsGate ?: _state.value.aiNewsGate,
                    fundingRate = market?.fundingRate,
                    nextFundingTimeMs = market?.nextFundingTimeMs
                )
            }.collect { _state.value = it }
        }
    }

    private fun fetchHistoryFor(symbol: String, interval: String) {
        viewModelScope.launch {
            _state.update { it.copy(isRefreshing = true) }
            val loaded = runtime.loadChartCandles(symbol, interval, limit = 500)
            if (loaded.isNotEmpty()) customCandles.value = loaded
            _state.update { it.copy(isRefreshing = false) }
        }
    }

    fun onEvent(event: ChartUiEvent) {
        when (event) {
            is ChartUiEvent.SelectSymbol -> {
                runtime.control.activeSymbol = event.symbol
                customCandles.value = emptyList()
                _state.update {
                    val snap = runtime.snapshot.value
                    val candles = snap.analyzedBySymbol[event.symbol].orEmpty()
                    val m = snap.marketSnapshots.firstOrNull { s -> s.symbol == event.symbol }
                    it.copy(
                        selectedSymbol = event.symbol,
                        candles = candles,
                        activeSlot = snap.engineState.slots.values.firstOrNull { s -> s.symbol == event.symbol },
                        latestPrice = snap.livePrices[event.symbol] ?: m?.price ?: candles.lastOrNull()?.candle?.close ?: 0.0,
                        lastPriceUpdatedMs = snap.livePricesUpdatedMs[event.symbol] ?: m?.lastUpdatedMs ?: 0L,
                        changePct = m?.changePct ?: 0.0,
                        fundingRate = m?.fundingRate,
                        nextFundingTimeMs = m?.nextFundingTimeMs
                    )
                }
                fetchHistoryFor(event.symbol, _state.value.chartInterval)
            }
            is ChartUiEvent.SelectChartInterval -> {
                selectedIntervalFlow.value = event.interval
                customCandles.value = emptyList()
                fetchHistoryFor(_state.value.selectedSymbol, event.interval)
            }
            ChartUiEvent.LoadMoreHistory -> {
                val cur = _state.value
                if (cur.isLoadingMore || cur.candles.isEmpty()) return
                val oldestMs = cur.candles.first().candle.openTimeMs
                viewModelScope.launch {
                    _state.update { it.copy(isLoadingMore = true) }
                    val older = runtime.loadOlderChartCandles(cur.selectedSymbol, cur.chartInterval, oldestMs, limit = 300)
                    if (older.isNotEmpty()) {
                        val existing = customCandles.value.ifEmpty { cur.candles.map { it.candle } }
                        customCandles.value = (older + existing).associateBy { it.openTimeMs }.values.sortedBy { it.openTimeMs }.takeLast(1200)
                    }
                    _state.update { it.copy(isLoadingMore = false) }
                }
            }
            ChartUiEvent.ToggleEma -> _state.update { it.copy(showEma = !it.showEma) }
            ChartUiEvent.ToggleEma50 -> _state.update { it.copy(showEma50 = !it.showEma50) }
            ChartUiEvent.ToggleBb -> _state.update { it.copy(showBb = !it.showBb) }
            ChartUiEvent.ToggleRsi -> _state.update { it.copy(showRsi = !it.showRsi) }
            ChartUiEvent.ToggleAdx -> _state.update { it.copy(showAdx = !it.showAdx) }
            ChartUiEvent.Refresh -> viewModelScope.launch {
                _state.update { it.copy(isRefreshing = true) }
                runtime.refreshMarketReadOnly()
                val loaded = runtime.loadChartCandles(_state.value.selectedSymbol, _state.value.chartInterval, limit = 500)
                if (loaded.isNotEmpty()) customCandles.value = loaded
                _state.update { it.copy(isRefreshing = false) }
            }
            ChartUiEvent.AnalyzeChartWithAi -> viewModelScope.launch {
                val cur = _state.value
                _state.update { it.copy(isAnalyzingAi = true, aiError = null) }
                val snap = runtime.snapshot.value
                val mkt = snap.marketSnapshots.firstOrNull { it.symbol == cur.selectedSymbol }
                val res = runtime.ai.analyzeChartWithNews(
                    symbol = cur.selectedSymbol,
                    interval = cur.signalInterval,
                    candles = cur.candles,
                    slot = cur.activeSlot,
                    snapshot = mkt
                )
                _state.update {
                    it.copy(
                        isAnalyzingAi = false,
                        aiAnalysis = res.getOrNull() ?: it.aiAnalysis,
                        aiError = res.exceptionOrNull()?.message
                    )
                }
            }
            ChartUiEvent.RefreshNewsGate -> viewModelScope.launch {
                _state.update { it.copy(isAnalyzingAi = true, aiError = null) }
                val res = runtime.ai.refreshNewsGate(runtime.snapshot.value.marketSnapshots)
                _state.update {
                    it.copy(
                        isAnalyzingAi = false,
                        aiNewsGate = res.getOrNull() ?: it.aiNewsGate,
                        aiError = res.exceptionOrNull()?.message
                    )
                }
            }
        }
    }
}

@Composable
fun ChartScreen(
    viewModel: ChartViewModel,
    onOpenSettings: (() -> Unit)? = null
) {
    val s = LocalBotStrings.current
    val st = viewModel.state.collectAsStateWithLifecycle().value
    var symbolMenuOpen by remember { mutableStateOf(false) }
    var aiExpanded by remember { mutableStateOf(false) }
    val nowMs = System.currentTimeMillis()
    val ageSec = if (st.lastPriceUpdatedMs > 0L) ((nowMs - st.lastPriceUpdatedMs) / 1000.0).coerceAtLeast(0.0) else -1.0
    val isStale = ageSec > 5.0
    val tfMs = when (st.chartInterval) {
        "1m" -> 60_000L; "3m" -> 180_000L; "5m" -> 300_000L; "15m" -> 900_000L
        "30m" -> 1_800_000L; "1h" -> 3_600_000L; "4h" -> 14_400_000L; "1d" -> 86_400_000L
        else -> 900_000L
    }
    val remainSec = ((tfMs - (nowMs % tfMs)) / 1000L).coerceAtLeast(0L)
    val countdownText = String.format(java.util.Locale.US, "%02d:%02d", remainSec / 60L, remainSec % 60L)

    val priceColor = (if (st.changePct >= 0.0) BotColors.Profit else BotColors.Loss).copy(alpha = if (isStale) 0.55f else 1f)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BotColors.Background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Header Bar: Coin selector | Live price + freshness | Refresh + Settings
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Box {
                Row(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { symbolMenuOpen = true }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(st.selectedSymbol, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = BotColors.TextPrimary)
                            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Select symbol", tint = BotColors.TextSecondary, modifier = Modifier.size(20.dp))
                        }
                        Text(
                            if (ageSec >= 0.0) "${st.chartInterval} • ${String.format(java.util.Locale.US, "%.1fs", ageSec)} trước${if (isStale) " (cũ)" else ""}"
                            else "${st.chartInterval} • Bot ${st.signalInterval}→${st.trendInterval}",
                            fontSize = 11.sp,
                            fontFamily = MonoFontFamily,
                            color = if (isStale) BotColors.Warning else BotColors.TextSecondary
                        )
                    }
                }
                DropdownMenu(
                    expanded = symbolMenuOpen,
                    onDismissRequest = { symbolMenuOpen = false },
                    containerColor = BotColors.SurfaceElevated
                ) {
                    st.symbols.forEach { sym ->
                        DropdownMenuItem(
                            text = { Text(sym, color = BotColors.TextPrimary, fontFamily = MonoFontFamily) },
                            onClick = {
                                symbolMenuOpen = false
                                viewModel.onEvent(ChartUiEvent.SelectSymbol(sym))
                            }
                        )
                    }
                }
            }

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = if (st.latestPrice > 0.0) DecimalMath.formatPrice(st.latestPrice) else "—",
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = priceColor
                )
                Text(
                    text = DecimalMath.formatPct(st.changePct, true),
                    fontFamily = MonoFontFamily,
                    fontSize = 12.sp,
                    color = priceColor
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { viewModel.onEvent(ChartUiEvent.Refresh) }) {
                    Icon(Icons.Filled.Refresh, contentDescription = s.refresh, tint = BotColors.TextSecondary)
                }
                if (onOpenSettings != null) {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = s.navSettings, tint = BotColors.TextSecondary)
                    }
                }
            }
        }

        // Compact TradingView-style telemetry strip: Funding rate + next funding countdown + candle close timer
        val fundingText = st.fundingRate?.let { f ->
            val pct = f * 100.0
            String.format(java.util.Locale.US, "%+.4f%%", pct)
        }
        val fundingCountdown = st.nextFundingTimeMs?.takeIf { it > nowMs }?.let { target ->
            val sec = ((target - nowMs) / 1000L).coerceAtLeast(0L)
            val hh = sec / 3600L
            val mm = (sec % 3600L) / 60L
            String.format(java.util.Locale.US, "%02dh%02dm", hh, mm)
        }
        val fundingAdverse = (st.fundingRate ?: 0.0).let { kotlin.math.abs(it) >= 0.0005 }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (fundingText != null) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (fundingAdverse) BotColors.Warning.copy(alpha = 0.14f) else BotColors.SurfaceTerminal)
                        .border(1.dp, if (fundingAdverse) BotColors.Warning.copy(alpha = 0.45f) else BotColors.Border, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text("Funding", fontSize = 10.sp, color = BotColors.TextSecondary)
                    Text(
                        fundingText,
                        fontSize = 10.sp,
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        color = if (fundingAdverse) BotColors.Warning else BotColors.Profit
                    )
                    if (fundingCountdown != null) {
                        Text("• $fundingCountdown", fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.TextMuted)
                    }
                }
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(BotColors.SurfaceTerminal)
                    .border(1.dp, BotColors.Border, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(if (s.isVi) "Đóng nến" else "Close", fontSize = 10.sp, color = BotColors.TextSecondary)
                Text(countdownText, fontSize = 10.sp, fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold, color = BotColors.Accent)
            }
            if (st.showBb) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(BotDesignTokens.AiPrimary.copy(alpha = 0.12f))
                        .border(1.dp, BotDesignTokens.AiPrimary.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(BotDesignTokens.AiPrimary))
                    Text("BB Squeeze", fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotDesignTokens.AiSecondary)
                }
            }
        }

        // Independent multi-timeframe selector (decoupled from bot trading TF)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("1m", "3m", "5m", "15m", "30m", "1h", "4h", "1d").forEach { tf ->
                val active = st.chartInterval == tf
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) BotColors.AccentSoft else BotColors.Surface)
                        .border(1.dp, if (active) BotColors.Accent else BotColors.Border, RoundedCornerShape(8.dp))
                        .clickable { viewModel.onEvent(ChartUiEvent.SelectChartInterval(tf)) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        tf,
                        fontSize = 12.sp,
                        fontFamily = MonoFontFamily,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        color = if (active) BotColors.Accent else BotColors.TextSecondary
                    )
                }
            }
        }

        // Indicator Pills Row (matches mockup: EMA 8/21 | EMA 50 | BB | RSI | ADX)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IndicatorPill(
                label = "EMA 8/21",
                active = st.showEma,
                accent = BotColors.Accent,
                showTrendIcon = true
            ) { viewModel.onEvent(ChartUiEvent.ToggleEma) }
            IndicatorPill(
                label = "EMA 50",
                active = st.showEma50,
                accent = BotColors.Purple
            ) { viewModel.onEvent(ChartUiEvent.ToggleEma50) }
            IndicatorPill(
                label = "BB",
                active = st.showBb,
                accent = BotColors.Accent
            ) { viewModel.onEvent(ChartUiEvent.ToggleBb) }
            IndicatorPill(
                label = "RSI",
                active = st.showRsi,
                accent = BotColors.Purple
            ) { viewModel.onEvent(ChartUiEvent.ToggleRsi) }
            IndicatorPill(
                label = "ADX",
                active = st.showAdx,
                accent = BotColors.TextPrimary
            ) { viewModel.onEvent(ChartUiEvent.ToggleAdx) }
        }

        // Main Candlestick + Volume + RSI/ADX terminal suite
        if (st.candles.isEmpty()) {
            QuantCard(
                borderColor = if (st.syncError != null) BotColors.Warning.copy(alpha = 0.6f) else BotColors.Border
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(310.dp)
                        .padding(horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = if (st.syncError != null) Icons.Filled.Warning else Icons.AutoMirrored.Filled.ShowChart,
                        contentDescription = null,
                        tint = if (st.syncError != null) BotColors.Warning else BotColors.Accent,
                        modifier = Modifier.size(34.dp)
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = st.syncError ?: s.noCandles,
                        style = MaterialTheme.typography.bodySmall,
                        color = BotColors.TextSecondary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(14.dp))
                    OutlinedButton(
                        onClick = { viewModel.onEvent(ChartUiEvent.Refresh) },
                        border = BorderStroke(1.dp, BotColors.Accent)
                    ) {
                        Text(s.refresh, color = BotColors.Accent, fontSize = 12.sp)
                    }
                }
            }
        } else {
            InteractiveCandlestickSuite(
                candles = st.candles,
                activeSlot = st.activeSlot,
                showEma = st.showEma,
                showEma50 = st.showEma50,
                showBb = st.showBb,
                showRsi = st.showRsi,
                showAdx = st.showAdx,
                countdownText = countdownText,
                onNearStart = { viewModel.onEvent(ChartUiEvent.LoadMoreHistory) }
            )
        }

        // Active Position overlay summary card
        st.activeSlot?.let { slot ->
            val mark = st.latestPrice.takeIf { it > 0.0 } ?: slot.entryPrice.toDouble()
            val sideColor = if (slot.side.id == "LONG") BotColors.Profit else BotColors.Loss
            ElevatedQuantCard(
                borderColor = sideColor.copy(alpha = 0.50f),
                glowColor = sideColor.copy(alpha = 0.55f)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${slot.symbol} • ${slot.side.id} • [${slot.strategy.shortCode}] ${slot.strategy.displayLabel}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "${slot.consensusCount}/${slot.totalStrategies}",
                        fontFamily = MonoFontFamily,
                        fontSize = 12.sp,
                        color = BotColors.Profit
                    )
                }
                Spacer(Modifier.height(6.dp))
                val entryPx = slot.entryPrice.toDouble()
                PositionRangeBarV2(
                    side = slot.side,
                    stop = slot.stopPrice?.toDouble() ?: entryPx,
                    entry = entryPx,
                    mark = mark,
                    target = slot.targetPrice?.toDouble() ?: entryPx,
                    isBreakeven = slot.plan.breakevenMoved
                )
                Spacer(Modifier.height(4.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("E ${DecimalMath.formatPrice(slot.entryPrice.toDouble())}", fontFamily = MonoFontFamily, fontSize = 11.sp, color = BotColors.Accent)
                    Text(
                        "${if (slot.plan.breakevenMoved) "BE" else "SL"} ${slot.stopPrice?.let { DecimalMath.formatPrice(it.toDouble()) } ?: "-"}",
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = if (slot.plan.breakevenMoved) BotColors.Warning else BotColors.Loss
                    )
                    Text("TP ${slot.targetPrice?.let { DecimalMath.formatPrice(it.toDouble()) } ?: "-"}", fontFamily = MonoFontFamily, fontSize = 11.sp, color = BotColors.Profit)
                }
            }
        }
        // Collapsible AI drawer below the chart so candles dominate the screen
        OutlinedButton(
            onClick = { aiExpanded = !aiExpanded },
            modifier = Modifier.fillMaxWidth().height(48.dp),
            border = BorderStroke(1.dp, BotColors.BorderStrong)
        ) {
            Text(
                if (aiExpanded) (if (s.isVi) "Ẩn phân tích AI" else "Hide AI Analysis")
                else (if (s.isVi) "Phân tích biểu đồ bằng AI & Tin tức" else "AI Chart & News Analysis"),
                color = BotColors.Accent,
                fontSize = 13.sp
            )
        }
        if (aiExpanded) {
            ChartAiCopilotSection(s = s, st = st, onEvent = viewModel::onEvent)
        }
        Spacer(Modifier.height(96.dp))
    }
}

@Composable
private fun IndicatorPill(
    label: String,
    active: Boolean,
    accent: Color,
    showTrendIcon: Boolean = false,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(shape)
            .background(if (active) accent.copy(alpha = 0.16f) else BotColors.Surface)
            .border(1.dp, if (active) accent else BotColors.Border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (showTrendIcon) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ShowChart,
                contentDescription = null,
                tint = if (active) accent else BotColors.TextMuted,
                modifier = Modifier.size(14.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (active) accent else BotColors.TextMuted)
            )
        }
        Text(
            text = label,
            fontSize = 11.sp,
            fontFamily = MonoFontFamily,
            fontWeight = FontWeight.Medium,
            color = if (active) Color.White else BotColors.TextSecondary,
            maxLines = 1
        )
    }
}

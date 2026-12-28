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
import com.nexo.binance.core.designsystem.components.InteractiveCandlestickSuite
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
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

    init {
        viewModelScope.launch {
            combine(runtime.snapshot, runtime.configState) { snap, cfg ->
                val syms = cfg.symbols.ifEmpty { listOf("BTCUSDT", "ETHUSDT") }
                val activeSym = _state.value.selectedSymbol.takeIf { it in syms } ?: syms.first()
                val candles = snap.analyzedBySymbol[activeSym].orEmpty()
                val market = snap.marketSnapshots.firstOrNull { it.symbol == activeSym }
                val slot = snap.engineState.slots.values.firstOrNull { it.symbol == activeSym }

                _state.value.copy(
                    symbols = syms,
                    selectedSymbol = activeSym,
                    signalInterval = cfg.activeProfile.signalInterval,
                    trendInterval = cfg.activeProfile.trendInterval,
                    candles = candles,
                    activeSlot = slot,
                    latestPrice = market?.price ?: candles.lastOrNull()?.candle?.close ?: 0.0,
                    changePct = market?.changePct ?: 0.0,
                    syncError = snap.lastSyncError,
                    aiNewsGate = snap.aiNewsGate ?: _state.value.aiNewsGate
                )
            }.collect { _state.value = it }
        }
    }

    fun onEvent(event: ChartUiEvent) {
        when (event) {
            is ChartUiEvent.SelectSymbol -> _state.update {
                val snap = runtime.snapshot.value
                val candles = snap.analyzedBySymbol[event.symbol].orEmpty()
                val m = snap.marketSnapshots.firstOrNull { s -> s.symbol == event.symbol }
                it.copy(
                    selectedSymbol = event.symbol,
                    candles = candles,
                    activeSlot = snap.engineState.slots.values.firstOrNull { s -> s.symbol == event.symbol },
                    latestPrice = m?.price ?: candles.lastOrNull()?.candle?.close ?: 0.0,
                    changePct = m?.changePct ?: 0.0
                )
            }
            ChartUiEvent.ToggleEma -> _state.update { it.copy(showEma = !it.showEma) }
            ChartUiEvent.ToggleEma50 -> _state.update { it.copy(showEma50 = !it.showEma50) }
            ChartUiEvent.ToggleBb -> _state.update { it.copy(showBb = !it.showBb) }
            ChartUiEvent.ToggleRsi -> _state.update { it.copy(showRsi = !it.showRsi) }
            ChartUiEvent.ToggleAdx -> _state.update { it.copy(showAdx = !it.showAdx) }
            ChartUiEvent.Refresh -> viewModelScope.launch {
                _state.update { it.copy(isRefreshing = true) }
                runtime.refreshMarketReadOnly()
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

    val coinColor = when {
        st.selectedSymbol.startsWith("BTC") -> BotColors.Warning
        st.selectedSymbol.startsWith("ETH") -> BotColors.Accent
        st.selectedSymbol.startsWith("SOL") -> BotColors.Purple
        else -> BotColors.Cyan
    }
    val coinLetter = st.selectedSymbol.firstOrNull()?.toString() ?: "C"
    val priceColor = if (st.changePct >= 0.0) BotColors.Profit else BotColors.Loss

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BotColors.Background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Header Bar (matches Chart mockup: Coin badge + Symbol dropdown | Price + % | Refresh + Settings)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Box {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { symbolMenuOpen = true }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(coinColor),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(coinLetter, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color.White)
                    }
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(st.selectedSymbol, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = BotColors.TextPrimary)
                            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = BotColors.TextSecondary, modifier = Modifier.size(18.dp))
                        }
                        Text(
                            "Futures • ${st.signalInterval} → ${st.trendInterval}",
                            fontSize = 10.sp,
                            fontFamily = MonoFontFamily,
                            color = BotColors.TextSecondary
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
                    fontSize = 17.sp,
                    color = priceColor
                )
                Text(
                    text = "(${DecimalMath.formatPct(st.changePct, true)})",
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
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
                showAdx = st.showAdx
            )
        }

        // Active Position overlay summary card
        st.activeSlot?.let { slot ->
            QuantCard(borderColor = BotColors.Accent.copy(alpha = 0.55f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${slot.symbol} • ${slot.side.id} • ${slot.strategy.displayLabel}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "${slot.consensusCount}/${slot.totalStrategies}",
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = BotColors.Profit
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("E ${DecimalMath.formatPrice(slot.entryPrice.toDouble())}", fontFamily = MonoFontFamily, fontSize = 11.sp, color = BotColors.Accent)
                    Text("SL ${slot.stopPrice?.let { DecimalMath.formatPrice(it.toDouble()) } ?: "-"}", fontFamily = MonoFontFamily, fontSize = 11.sp, color = BotColors.Loss)
                    Text("TP ${slot.targetPrice?.let { DecimalMath.formatPrice(it.toDouble()) } ?: "-"}", fontFamily = MonoFontFamily, fontSize = 11.sp, color = BotColors.Profit)
                }
            }
        }
        ChartAiCopilotSection(s = s, st = st, onEvent = viewModel::onEvent)
        Spacer(Modifier.height(8.dp))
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

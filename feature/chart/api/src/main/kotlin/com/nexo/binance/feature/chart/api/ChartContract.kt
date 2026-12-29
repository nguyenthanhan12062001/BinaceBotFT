package com.nexo.binance.feature.chart.api

import com.nexo.binance.core.model.AiChartAnalysis
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.PositionSlot

object ChartRoute {
    const val ROUTE = "chart"
}

data class ChartUiState(
    val symbols: List<String> = listOf("BTCUSDT", "ETHUSDT"),
    val selectedSymbol: String = "BTCUSDT",
    val signalInterval: String = "15m",
    val trendInterval: String = "1h",
    val chartInterval: String = "15m",
    val candles: List<AnalyzedCandle> = emptyList(),
    val activeSlot: PositionSlot? = null,
    val latestPrice: Double = 0.0,
    val lastPriceUpdatedMs: Long = 0L,
    val changePct: Double = 0.0,
    val showEma: Boolean = true,
    val showEma50: Boolean = true,
    val showBb: Boolean = true,
    val showRsi: Boolean = true,
    val showAdx: Boolean = true,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val syncError: String? = null,
    val isAnalyzingAi: Boolean = false,
    val aiError: String? = null,
    val aiAnalysis: AiChartAnalysis? = null,
    val aiNewsGate: AiNewsGateStatus? = null,
    val fundingRate: Double? = null,
    val nextFundingTimeMs: Long? = null
)

sealed interface ChartUiEvent {
    data class SelectSymbol(val symbol: String) : ChartUiEvent
    data class SelectChartInterval(val interval: String) : ChartUiEvent
    data object LoadMoreHistory : ChartUiEvent
    data object ToggleEma : ChartUiEvent
    data object ToggleEma50 : ChartUiEvent
    data object ToggleBb : ChartUiEvent
    data object ToggleRsi : ChartUiEvent
    data object ToggleAdx : ChartUiEvent
    data object Refresh : ChartUiEvent
    data object AnalyzeChartWithAi : ChartUiEvent
    data object RefreshNewsGate : ChartUiEvent
}

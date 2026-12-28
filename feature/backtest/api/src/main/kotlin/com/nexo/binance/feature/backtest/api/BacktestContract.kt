package com.nexo.binance.feature.backtest.api

import com.nexo.binance.core.model.BacktestGridCandidate
import com.nexo.binance.core.model.BacktestMode
import com.nexo.binance.core.model.BacktestResult
import com.nexo.binance.core.model.StrategyId

object BacktestRoute {
    const val ROUTE = "backtest"
}

data class BacktestUiState(
    val mode: BacktestMode = BacktestMode.PORTFOLIO,
    val days: Int = 30,
    val availableSymbols: List<String> = listOf("BTCUSDT", "ETHUSDT"),
    val selectedSymbols: Set<String> = setOf("BTCUSDT", "ETHUSDT"),
    val interval: String = "5m",
    val selectedStrategies: Set<StrategyId> = setOf(StrategyId.TREND, StrategyId.MOMENTUM),
    val useMakerFee: Boolean = false,
    val cachedCandleCount: Int = 0,
    val isRunning: Boolean = false,
    val progress: Float = 0f,
    val statusText: String = "",
    val errorText: String? = null,
    val result: BacktestResult? = null,
    val gridCandidates: List<BacktestGridCandidate> = emptyList()
)

sealed interface BacktestUiEvent {
    data class SelectMode(val mode: BacktestMode) : BacktestUiEvent
    data class SelectDays(val days: Int) : BacktestUiEvent
    data class SelectInterval(val interval: String) : BacktestUiEvent
    data class ToggleStrategy(val strategy: StrategyId) : BacktestUiEvent
    data class ToggleSymbol(val symbol: String) : BacktestUiEvent
    data class SetUseMakerFee(val useMaker: Boolean) : BacktestUiEvent
    data object Run : BacktestUiEvent
    data object RunGridSearch : BacktestUiEvent
    data object Cancel : BacktestUiEvent
}

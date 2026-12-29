package com.nexo.binance.feature.backtest.api

import com.nexo.binance.core.model.AiBacktestAdvice
import com.nexo.binance.core.model.BacktestBenchmarkEntry
import com.nexo.binance.core.model.BacktestBenchmarkType
import com.nexo.binance.core.model.BacktestExitMode
import com.nexo.binance.core.model.BacktestGridCandidate
import com.nexo.binance.core.model.BacktestMode
import com.nexo.binance.core.model.BacktestResult
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotScenarioPreset
import com.nexo.binance.core.model.StrategyId

object BacktestRoute {
    const val ROUTE = "backtest"
}

data class BacktestUiState(
    val mode: BacktestMode = BacktestMode.PORTFOLIO,
    val days: Int = 30,
    val availableSymbols: List<String> = listOf("BTCUSDT", "ETHUSDT", "SOLUSDT", "BNBUSDT", "XRPUSDT", "DOGEUSDT"),
    val selectedSymbols: Set<String> = setOf("BTCUSDT", "ETHUSDT"),
    val selectedPreset: BotScenarioPreset? = null,
    val interval: String = "15m",
    val selectedStrategies: Set<StrategyId> = setOf(StrategyId.TREND, StrategyId.MOMENTUM),
    val useMakerFee: Boolean = false,
    val leverage: Int = 3,
    val riskPerTradePct: Double = 0.5,
    val slAtrOverride: Double? = null,
    val rrOverride: Double? = null,
    val strictFilters: Boolean = false,
    val trendPullback: Boolean = true,
    val regimeRoutingEnabled: Boolean = true,
    val runnerModeEnabled: Boolean = false,
    val cachedCandleCount: Int = 0,
    val isRunning: Boolean = false,
    val progress: Float = 0f,
    val statusText: String = "",
    val errorText: String? = null,
    val result: BacktestResult? = null,
    val gridCandidates: List<BacktestGridCandidate> = emptyList(),
    val benchmarkType: BacktestBenchmarkType = BacktestBenchmarkType.PRESETS,
    val benchmarkEntries: List<BacktestBenchmarkEntry> = emptyList(),
    val selectedBenchmarkId: String? = null,
    val aiPrompt: String = "",
    val isAiWorking: Boolean = false,
    val aiErrorText: String? = null,
    val aiAdvice: AiBacktestAdvice? = null,
    val appliedBanner: String? = null,
    val aiBotConfigOverride: BotConfig? = null,
    val exitMode: BacktestExitMode = BacktestExitMode.DEFAULT,
    val useUnifiedEngine: Boolean = false,
    val skipReasonBreakdown: List<Pair<String, Int>> = emptyList(),
    val slippageSampleCount: Int = 0,
    val slippageP50Pct: Double = 0.0,
    val slippageP75Pct: Double = 0.0,
    val slippageP90Pct: Double = 0.0,
    val makerFillRatePct: Double? = null,
    val recommendedSlippageRate: java.math.BigDecimal? = null
)

sealed interface BacktestUiEvent {
    data class SelectMode(val mode: BacktestMode) : BacktestUiEvent
    data class SelectDays(val days: Int) : BacktestUiEvent
    data class SelectInterval(val interval: String) : BacktestUiEvent
    data class LoadPreset(val preset: BotScenarioPreset) : BacktestUiEvent
    data class ToggleStrategy(val strategy: StrategyId) : BacktestUiEvent
    data class ToggleSymbol(val symbol: String) : BacktestUiEvent
    data class SetUseMakerFee(val useMaker: Boolean) : BacktestUiEvent
    data class SelectLeverage(val leverage: Int) : BacktestUiEvent
    data class SelectRiskPct(val riskPct: Double) : BacktestUiEvent
    data class SelectSlAtr(val slAtr: Double?) : BacktestUiEvent
    data class SelectRr(val rr: Double?) : BacktestUiEvent
    data object ToggleStrictFilters : BacktestUiEvent
    data object ToggleTrendPullback : BacktestUiEvent
    data object ToggleRegimeRouting : BacktestUiEvent
    data object ToggleRunnerMode : BacktestUiEvent
    data class SelectBenchmarkType(val type: BacktestBenchmarkType) : BacktestUiEvent
    data object Run : BacktestUiEvent
    data object RunGridSearch : BacktestUiEvent
    data object RunBenchmark : BacktestUiEvent
    data class InspectBenchmarkEntry(val entry: BacktestBenchmarkEntry) : BacktestUiEvent
    data class ApplyBenchmarkEntry(val entry: BacktestBenchmarkEntry) : BacktestUiEvent
    data object Cancel : BacktestUiEvent
    data class UpdateAiPrompt(val text: String) : BacktestUiEvent
    data object RunAiConfiguredBacktest : BacktestUiEvent
    data object ReviewBacktestWithAi : BacktestUiEvent
    data object ApplyCurrentToBot : BacktestUiEvent
    data class ApplyGridCandidateToBot(val candidate: BacktestGridCandidate) : BacktestUiEvent
    data class SelectExitMode(val exitMode: BacktestExitMode) : BacktestUiEvent
    data class SetUseUnifiedEngine(val enabled: Boolean) : BacktestUiEvent
    data object ApplyCalibratedSlippage : BacktestUiEvent
}

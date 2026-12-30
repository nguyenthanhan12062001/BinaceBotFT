package com.nexo.binance.feature.dashboard.api

import com.nexo.binance.core.model.AdaptiveRegime
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AiRegimeProposal
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotIntelligenceMode
import com.nexo.binance.core.model.BotRuntimeStatus
import com.nexo.binance.core.model.EquityPoint
import com.nexo.binance.core.model.ExchangePositionSnapshot
import com.nexo.binance.core.model.LogEvent
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SmartScanPick
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.SymbolMarketSnapshot

object DashboardRoute {
    const val ROUTE = "dashboard"
}

enum class ChartRange(val label: String) {
    D1("1D"), D7("7D"), D30("30D"), ALL("ALL")
}

data class DashboardUiState(
    val status: BotRuntimeStatus = BotRuntimeStatus.STOPPED,
    val isServiceRunning: Boolean = false,
    val pauseNewEntries: Boolean = false,
    val aiAutoPaused: Boolean = false,
    val aiNewsGate: AiNewsGateStatus? = null,
    val config: BotConfig = BotConfig(),
    val equity: Double = 2000.0,
    val realizedBalance: Double = 2000.0,
    val unrealizedPnl: Double = 0.0,
    val dayStartEquity: Double = 2000.0,
    val peakEquity: Double = 2000.0,
    val tradesToday: Int = 0,
    val consecutiveLosses: Int = 0,
    val cooldownRemainingSec: Long = 0L,
    val haltReason: String? = null,
    val latencyMs: Long = 0L,
    val timeOffsetMs: Long = 0L,
    val wsConnected: Boolean = false,
    val openRiskPctUsed: Double = 0.0,
    val marginPctUsed: Double = 0.0,
    val longCount: Int = 0,
    val shortCount: Int = 0,
    val selectedRange: ChartRange = ChartRange.D1,
    val equityCurve: List<EquityPoint> = emptyList(),
    val marketSnapshots: List<SymbolMarketSnapshot> = emptyList(),
    val activeSlots: List<PositionSlot> = emptyList(),
    val unmanagedExchangePositions: List<ExchangePositionSnapshot> = emptyList(),
    val strategyBreakdown: Map<StrategyId, Double> = emptyMap(),
    val recentEvents: List<LogEvent> = emptyList(),
    val batteryUnrestricted: Boolean = false,
    val telegramConfigured: Boolean = false,
    val syncError: String? = null,
    val showEmergencyDialog: Boolean = false,
    val aiQuotaStatus: String = "",
    val aiRegimeProposal: AiRegimeProposal? = null,
    val smartScannerPicks: List<SmartScanPick> = emptyList(),
    val aiEffectiveModeLabel: String = "BOT AI",
    val aiBreakerTripped: Boolean = false,
    val aiBreakerReason: String = "",
    val aiBreakerRemainingSec: Long = 0L,
    val aiDailyQuotaText: String = "",
    val makerFills: Int = 0,
    val makerAttempts: Int = 0,
    val ufrWarning: String? = null,
    val shadowStatsText: String = "",
    val effectiveRiskPct: Double = 0.0,
    val missingSlSymbols: List<String> = emptyList(),
    val showClearHaltDialog: Boolean = false,
    val winRatePct: Double = 0.0,
    val profitFactor: Double = 1.0,
    val totalClosedTrades: Int = 0,
    val activeRegime: AdaptiveRegime? = null,
    val topConvictionScore: Int? = null,
    val topSkipSummary: String = "",
    val lossStreakRiskHalf: Boolean = false,
    val diagnosticAlertVi: String? = null,
    val diagnosticFixLabelVi: String? = null,
    val diagnosticFixToken: String? = null
)

sealed interface DashboardUiEvent {
    data class SelectRange(val range: ChartRange) : DashboardUiEvent
    data object ToggleStartStop : DashboardUiEvent
    data object TogglePauseEntries : DashboardUiEvent
    data object RequestEmergencyClose : DashboardUiEvent
    data object DismissEmergencyClose : DashboardUiEvent
    data object ConfirmEmergencyClose : DashboardUiEvent
    data object RefreshMarket : DashboardUiEvent
    data class UpdateBatteryStatus(val unrestricted: Boolean) : DashboardUiEvent
    data class SetIntelligenceMode(val mode: BotIntelligenceMode) : DashboardUiEvent
    data object ResetAiBreaker : DashboardUiEvent
    data object RequestClearHalt : DashboardUiEvent
    data object DismissClearHalt : DashboardUiEvent
    data object ConfirmClearHalt : DashboardUiEvent
    data class ApplyDiagnosticFix(val token: String) : DashboardUiEvent
    data object DismissDiagnosticAlert : DashboardUiEvent
}

sealed interface DashboardEffect {
    data class RequestServiceStart(val start: Boolean) : DashboardEffect
    data object NavigateToPositions : DashboardEffect
    data object NavigateToLogs : DashboardEffect
    data object NavigateToSettings : DashboardEffect
    data class NavigateToChart(val symbol: String) : DashboardEffect
}

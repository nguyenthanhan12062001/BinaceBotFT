package com.nexo.binance.feature.dashboard.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.feature.dashboard.api.ChartRange
import com.nexo.binance.feature.dashboard.api.DashboardEffect
import com.nexo.binance.feature.dashboard.api.DashboardUiEvent
import com.nexo.binance.feature.dashboard.api.DashboardUiState
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class DashboardViewModel(
    private val runtime: BotRuntimeManager
) : ViewModel() {
    private val _state = MutableStateFlow(DashboardUiState())
    val state: StateFlow<DashboardUiState> = _state.asStateFlow()

    private val _effects = Channel<DashboardEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    init {
        viewModelScope.launch {
            combine(
                runtime.snapshot,
                runtime.configState,
                runtime.observeEquityForCurrentMode(),
                runtime.tradesFlow,
                runtime.logsFlow
            ) { snap, cfg, equityPts, trades, logs ->
                val es = snap.engineState
                val eq = snap.equity
                val unmanaged = snap.exchangePositions.filter { it.slotKey !in es.slots.keys }
                val currentRiskUsdt = es.slots.values.sumOf { it.riskUsdt.toDouble() }
                val currentMarginUsdt = es.slots.values.sumOf { it.marginUsdt.toDouble() } + unmanaged.sumOf { it.marginUsdt }
                val riskPct = if (eq > 0.0) (currentRiskUsdt / eq) * 100.0 else 0.0
                val marginPct = if (eq > 0.0) (currentMarginUsdt / eq) * 100.0 else 0.0
                val cdLeft = ((es.cooldownUntilMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
                val analytics = runtime.computeAnalytics(trades.filter { it.mode == cfg.mode }, cfg.paperBalance.toDouble())
                val rangeMs = when (_state.value.selectedRange) {
                    ChartRange.D1 -> 86_400_000L
                    ChartRange.D7 -> 7 * 86_400_000L
                    ChartRange.D30 -> 30 * 86_400_000L
                    ChartRange.ALL -> Long.MAX_VALUE
                }
                val cutoff = if (rangeMs == Long.MAX_VALUE) 0L else System.currentTimeMillis() - rangeMs
                val filteredPts = equityPts.filter { it.timestampMs >= cutoff }

                _state.value.copy(
                    status = snap.status,
                    isServiceRunning = snap.isServiceRunning,
                    pauseNewEntries = snap.pauseNewEntries,
                    aiAutoPaused = snap.aiAutoPaused,
                    aiNewsGate = snap.aiNewsGate,
                    config = cfg,
                    equity = eq,
                    realizedBalance = snap.realizedBalance,
                    unrealizedPnl = snap.unrealizedPnl,
                    dayStartEquity = es.dayStartEquity.toDouble().ifZero(eq),
                    peakEquity = es.peakEquity.toDouble().ifZero(eq),
                    tradesToday = es.tradesToday,
                    consecutiveLosses = es.consecutiveLosses,
                    cooldownRemainingSec = cdLeft,
                    haltReason = es.haltReason,
                    latencyMs = snap.latencyMs,
                    timeOffsetMs = snap.timeOffsetMs,
                    wsConnected = snap.wsConnected,
                    openRiskPctUsed = riskPct,
                    marginPctUsed = marginPct,
                    longCount = es.slots.values.count { it.side == PositionSide.LONG } + unmanaged.count { it.side == PositionSide.LONG },
                    shortCount = es.slots.values.count { it.side == PositionSide.SHORT } + unmanaged.count { it.side == PositionSide.SHORT },
                    equityCurve = filteredPts,
                    marketSnapshots = snap.marketSnapshots,
                    activeSlots = es.slots.values.toList(),
                    unmanagedExchangePositions = unmanaged,
                    strategyBreakdown = analytics.strategyBreakdown,
                    recentEvents = logs.take(4),
                    telegramConfigured = runtime.telegram.isConfigured(),
                    syncError = snap.lastSyncError,
                    aiQuotaStatus = snap.aiQuotaStatus,
                    aiRegimeProposal = snap.aiRegimeProposal,
                    smartScannerPicks = snap.smartScannerPicks,
                    aiEffectiveModeLabel = snap.aiEffectiveModeLabel,
                    aiBreakerTripped = snap.aiBreakerTripped,
                    aiBreakerReason = snap.aiBreakerReason,
                    aiBreakerRemainingSec = snap.aiBreakerRemainingSec,
                    aiDailyQuotaText = snap.aiDailyQuotaText,
                    makerFills = snap.makerFills,
                    makerAttempts = snap.makerAttempts,
                    ufrWarning = snap.ufrWarning,
                    shadowStatsText = snap.shadowStatsText,
                    effectiveRiskPct = snap.effectiveRiskPct,
                    missingSlSymbols = snap.missingSlSymbols,
                    winRatePct = analytics.winRatePct,
                    profitFactor = analytics.profitFactor,
                    totalClosedTrades = trades.filter { it.mode == cfg.mode }.size,
                    activeRegime = snap.marketSnapshots.firstOrNull()?.adaptiveRegime,
                    topConvictionScore = snap.marketSnapshots.maxOfOrNull { it.convictionScore ?: 0 }?.takeIf { it > 0 },
                    topSkipSummary = snap.topSkipSummary,
                    lossStreakRiskHalf = snap.lossStreakRiskHalf,
                    diagnosticAlertVi = snap.diagnosticAlertVi,
                    diagnosticFixLabelVi = snap.diagnosticFixLabelVi,
                    diagnosticFixToken = snap.diagnosticFixToken
                )
            }.collect { _state.value = it }
        }
    }

    fun onEvent(event: DashboardUiEvent) {
        when (event) {
            is DashboardUiEvent.SelectRange -> _state.update { it.copy(selectedRange = event.range) }
            DashboardUiEvent.ToggleStartStop -> viewModelScope.launch {
                _effects.send(DashboardEffect.RequestServiceStart(!_state.value.isServiceRunning))
            }
            DashboardUiEvent.TogglePauseEntries -> runtime.togglePauseNewEntries()
            DashboardUiEvent.RequestEmergencyClose -> _state.update { it.copy(showEmergencyDialog = true) }
            DashboardUiEvent.DismissEmergencyClose -> _state.update { it.copy(showEmergencyDialog = false) }
            DashboardUiEvent.ConfirmEmergencyClose -> viewModelScope.launch {
                _state.update { it.copy(showEmergencyDialog = false) }
                runCatching { runtime.emergencyCloseAll() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            }
            DashboardUiEvent.RefreshMarket -> viewModelScope.launch {
                runCatching { runtime.refreshMarketReadOnly() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            }
            is DashboardUiEvent.UpdateBatteryStatus -> _state.update { it.copy(batteryUnrestricted = event.unrestricted) }
            is DashboardUiEvent.SetIntelligenceMode -> viewModelScope.launch {
                runCatching { runtime.setIntelligenceMode(event.mode) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            }
            DashboardUiEvent.ResetAiBreaker -> runtime.resetAiBreaker()
            DashboardUiEvent.RequestClearHalt -> _state.update { it.copy(showClearHaltDialog = true) }
            DashboardUiEvent.DismissClearHalt -> _state.update { it.copy(showClearHaltDialog = false) }
            DashboardUiEvent.ConfirmClearHalt -> viewModelScope.launch {
                _state.update { it.copy(showClearHaltDialog = false) }
                runCatching { runtime.clearSafetyHalt() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            }
            is DashboardUiEvent.ApplyDiagnosticFix -> viewModelScope.launch {
                runCatching { runtime.applyDiagnosticFix(event.token) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            }
            DashboardUiEvent.DismissDiagnosticAlert -> viewModelScope.launch {
                runCatching { runtime.applyDiagnosticFix("df:ignore") }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            }
        }
    }

    private fun Double.ifZero(fallback: Double): Double = if (this <= 0.0) fallback else this
}

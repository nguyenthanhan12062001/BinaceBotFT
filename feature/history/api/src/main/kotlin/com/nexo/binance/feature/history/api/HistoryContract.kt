package com.nexo.binance.feature.history.api

import com.nexo.binance.core.model.AiMemoryLesson
import com.nexo.binance.core.model.AiPostTradeAudit
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TradeAnalytics

object HistoryRoute {
    const val ROUTE = "history"
}

data class HistoryUiState(
    val modeFilter: BotMode? = null,
    val symbolFilter: String? = null,
    val strategyFilter: StrategyId? = null,
    val availableSymbols: List<String> = listOf("BTCUSDT", "ETHUSDT"),
    val trades: List<ClosedTradeRecord> = emptyList(),
    val analytics: TradeAnalytics = TradeAnalytics(0, 0.0, 0.0, 0.0, 0.0, emptyList(), emptyMap()),
    val aiAudit: AiPostTradeAudit? = null,
    val aiMemories: List<AiMemoryLesson> = emptyList(),
    val isAuditingTrades: Boolean = false,
    val auditError: String? = null,
    val auditApplied: Boolean = false
)

sealed interface HistoryUiEvent {
    data class SelectMode(val mode: BotMode?) : HistoryUiEvent
    data class SelectSymbol(val symbol: String?) : HistoryUiEvent
    data class SelectStrategy(val strategy: StrategyId?) : HistoryUiEvent
    data object ExportCsv : HistoryUiEvent
    data object ExportSignalAuditsCsv : HistoryUiEvent
    data object AuditTradesWithAi : HistoryUiEvent
    data object ApplyAuditAdvice : HistoryUiEvent
    data class DeleteMemory(val id: Long) : HistoryUiEvent
    data object ClearMemories : HistoryUiEvent
    data class DisableStrategy(val strategy: StrategyId) : HistoryUiEvent
}

sealed interface HistoryEffect {
    data class ShareCsv(val filename: String, val content: String) : HistoryEffect
}

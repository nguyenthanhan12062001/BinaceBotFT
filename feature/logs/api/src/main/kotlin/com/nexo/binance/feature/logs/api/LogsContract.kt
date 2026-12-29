package com.nexo.binance.feature.logs.api

import com.nexo.binance.core.model.LogEvent
import com.nexo.binance.core.model.LogLevel

object LogsRoute {
    const val ROUTE = "logs"
}

data class LogsUiState(
    val levelFilter: LogLevel? = null,
    val categoryFilter: String = "ALL",
    val query: String = "",
    val pauseScroll: Boolean = false,
    val events: List<LogEvent> = emptyList(),
    val totalCount: Int = 0
)

sealed interface LogsUiEvent {
    data class SelectLevel(val level: LogLevel?) : LogsUiEvent
    data class SelectCategory(val category: String) : LogsUiEvent
    data class UpdateQuery(val query: String) : LogsUiEvent
    data object TogglePauseScroll : LogsUiEvent
    data object ClearLogs : LogsUiEvent
    data object ExportLogs : LogsUiEvent
}

sealed interface LogsEffect {
    data class ShareText(val filename: String, val content: String) : LogsEffect
}

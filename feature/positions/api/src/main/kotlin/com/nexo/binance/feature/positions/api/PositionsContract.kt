package com.nexo.binance.feature.positions.api

import com.nexo.binance.core.model.ExchangePositionSnapshot
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.ProtectionOrder

object PositionsRoute {
    const val ROUTE = "positions"
}

data class PositionsUiState(
    val slots: List<PositionSlot> = emptyList(),
    val unmanagedPositions: List<ExchangePositionSnapshot> = emptyList(),
    val protections: List<ProtectionOrder> = emptyList(),
    val openRiskPctUsed: Double = 0.0,
    val maxOpenRiskPct: Double? = 0.5,
    val leverage: Int = 2,
    val isBotRunning: Boolean = false,
    val pendingCloseKey: String? = null,
    val pendingExternalClose: ExchangePositionSnapshot? = null,
    val protectionsExpanded: Boolean = true,
    val actionFeedback: String? = null,
    val actionIsError: Boolean = false,
    val estRtCostBySlot: Map<String, Double> = emptyMap()
)

sealed interface PositionsUiEvent {
    data class RequestClose(val key: String) : PositionsUiEvent
    data object DismissClose : PositionsUiEvent
    data object ConfirmClose : PositionsUiEvent
    data class RequestMoveBe(val key: String) : PositionsUiEvent
    data class RequestTakePartial50(val key: String) : PositionsUiEvent
    data class RequestAdoptExternal(val pos: ExchangePositionSnapshot) : PositionsUiEvent
    data class RequestCloseExternal(val pos: ExchangePositionSnapshot) : PositionsUiEvent
    data object DismissCloseExternal : PositionsUiEvent
    data object ConfirmCloseExternal : PositionsUiEvent
    data object ToggleProtections : PositionsUiEvent
    data object DismissActionFeedback : PositionsUiEvent
}

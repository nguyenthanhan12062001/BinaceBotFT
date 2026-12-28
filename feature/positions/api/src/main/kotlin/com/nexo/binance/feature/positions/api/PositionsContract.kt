package com.nexo.binance.feature.positions.api

import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.ProtectionOrder

object PositionsRoute {
    const val ROUTE = "positions"
}

data class PositionsUiState(
    val slots: List<PositionSlot> = emptyList(),
    val protections: List<ProtectionOrder> = emptyList(),
    val openRiskPctUsed: Double = 0.0,
    val maxOpenRiskPct: Double? = 0.5,
    val leverage: Int = 2,
    val pendingCloseKey: String? = null,
    val protectionsExpanded: Boolean = true
)

sealed interface PositionsUiEvent {
    data class RequestClose(val key: String) : PositionsUiEvent
    data object DismissClose : PositionsUiEvent
    data object ConfirmClose : PositionsUiEvent
    data object ToggleProtections : PositionsUiEvent
}

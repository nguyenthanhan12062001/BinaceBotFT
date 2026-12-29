package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.model.AiPendingApproval
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages TTL-bounded interactive approval cards for Co-Pilot Mode.
 */
class AiApprovalQueue {
    private val _items = MutableStateFlow<List<AiPendingApproval>>(emptyList())
    val items: StateFlow<List<AiPendingApproval>> = _items.asStateFlow()

    fun enqueue(card: AiPendingApproval) {
        val now = System.currentTimeMillis()
        val live = _items.value.filterNot { it.isExpired(now) || it.id == card.id }
        _items.value = (listOf(card) + live).take(10)
    }

    fun pruneExpired(nowMs: Long = System.currentTimeMillis()) {
        val next = _items.value.filterNot { it.isExpired(nowMs) }
        if (next.size != _items.value.size) _items.value = next
    }

    fun pop(id: String): AiPendingApproval? {
        val now = System.currentTimeMillis()
        val found = _items.value.firstOrNull { it.id == id && !it.isExpired(now) }
        _items.value = _items.value.filterNot { it.id == id || it.isExpired(now) }
        return found
    }

    fun dismiss(id: String) {
        _items.value = _items.value.filterNot { it.id == id }
    }
}

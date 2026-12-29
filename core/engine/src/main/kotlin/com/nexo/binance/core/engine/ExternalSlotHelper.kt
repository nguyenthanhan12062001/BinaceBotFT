package com.nexo.binance.core.engine

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.EngineState
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SlotStatus
import com.nexo.binance.core.model.StrategyId
import java.math.BigDecimal
import java.math.RoundingMode

internal object ExternalSlotHelper {
    fun buildAdoptedSlot(
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        entryPrice: BigDecimal,
        markPrice: BigDecimal,
        atrPct: Double?,
        filter: ExchangeFilter,
        cfg: BotConfig,
        nowMs: Long
    ): PositionSlot {
        val effAtr = atrPct?.takeIf { it > 0.0 } ?: cfg.minSlPct
        val profile = cfg.activeProfile
        val slAtr = cfg.slAtrOverride ?: profile.slAtr
        val rr = cfg.rrOverride ?: profile.rr
        val basePlan = SizingUtils.buildExitPlan(effAtr, slAtr, rr, cfg)
            ?: ExitPlan(slPct = cfg.minSlPct, tpPct = cfg.minSlPct * rr)
        val levels = SizingUtils.protectionLevels(side, entryPrice, filter.tickSize, basePlan, cfg)
        val notional = qty * entryPrice
        val cost = DecimalMath.TWO * (cfg.feeRate + cfg.slippageRate)
        val risk = notional * (BigDecimal.valueOf(basePlan.slPct) + cost)
        val margin = notional.divide(BigDecimal.valueOf(cfg.leverage.coerceAtLeast(1).toLong()), 8, RoundingMode.HALF_UP)
        return PositionSlot(
            key = "$symbol:${side.id}",
            symbol = symbol,
            side = side,
            status = SlotStatus.OPEN,
            strategy = StrategyId.EXTERNAL,
            consensusCount = 1,
            totalStrategies = 1,
            clientOrderId = newEngineOrderId("AD"),
            openTimeMs = nowMs,
            qty = qty,
            entryPrice = entryPrice,
            markPrice = markPrice,
            plan = basePlan,
            riskUsdt = risk,
            marginUsdt = margin,
            riskMult = BigDecimal.ONE,
            stopPrice = levels.first,
            targetPrice = levels.second
        )
    }

    suspend fun adoptExternal(
        exchange: ExchangeClient,
        state: EngineState,
        symbol: String,
        side: PositionSide,
        atrPct: Double?,
        filter: ExchangeFilter,
        cfg: BotConfig,
        nowMs: Long,
        onCommit: suspend (EngineState) -> Unit,
        onLog: (com.nexo.binance.core.model.LogLevel, String, String, Boolean) -> Unit,
        onProtect: suspend (String, PositionSlot) -> Unit
    ): Boolean {
        val pos = exchange.positions()[symbol to side] ?: return false
        val key = "$symbol:${side.id}"
        val mark = runCatching { exchange.price(symbol) }.getOrDefault(pos.second)
        val adopted = buildAdoptedSlot(symbol, side, pos.first, pos.second, mark, atrPct, filter, cfg, nowMs)
        val remainingForeign = exchange.positions().keys.map { "${it.first}:${it.second.id}" }.toSet() - (state.slots.keys + key)
        val nextHalt = if (remainingForeign.isEmpty() && state.haltReason?.startsWith("foreign position") == true) null else state.haltReason
        onCommit(state.copy(slots = state.slots + (key to adopted), haltReason = nextHalt))
        onLog(com.nexo.binance.core.model.LogLevel.INFO, "TRADE", "Nhận quản lý vị thế sàn $key @ ${DecimalMath.formatPlain(pos.second)}", true)
        onProtect(key, adopted)
        return true
    }

    suspend fun reconcileForeignPositions(
        exchange: ExchangeClient,
        livePositions: Map<Pair<String, PositionSide>, Pair<BigDecimal, BigDecimal>>,
        stateProvider: () -> EngineState,
        filters: Map<String, ExchangeFilter>,
        cfg: BotConfig,
        atrPctProvider: (String) -> Double?,
        nowMs: Long,
        onCommit: suspend (EngineState) -> Unit,
        onHalt: suspend (String) -> Unit,
        onLog: (com.nexo.binance.core.model.LogLevel, String, String, Boolean) -> Unit,
        onProtect: suspend (String, PositionSlot) -> Unit
    ) {
        val state = stateProvider()
        val liveKeys = livePositions.keys.map { "${it.first}:${it.second.id}" }.toSet()
        val foreignKeys = (liveKeys - state.slots.keys).sorted()
        if (foreignKeys.isNotEmpty()) {
            if (!cfg.fullAutoManageEnabled) {
                val expected = "foreign position ${foreignKeys.joinToString(",")}"
                if (state.haltReason != expected) onHalt(expected)
                return
            }
            val missingFilters = mutableListOf<String>()
            for (fk in foreignKeys) {
                val parts = fk.split(":")
                val sym = parts[0]
                val side = PositionSide.valueOf(parts[1])
                val filter = filters[sym]
                if (filter != null) {
                    adoptExternal(
                        exchange, stateProvider(), sym, side, atrPctProvider(sym),
                        filter, cfg, nowMs, onCommit, onLog, onProtect
                    )
                } else {
                    missingFilters += fk
                }
            }
            if (missingFilters.isNotEmpty()) {
                val expected = "foreign position ${missingFilters.joinToString(",")}"
                if (stateProvider().haltReason != expected) onHalt(expected)
            }
        } else if (cfg.fullAutoManageEnabled && state.haltReason?.startsWith("foreign position") == true) {
            onCommit(state.copy(haltReason = null))
        }
    }

    suspend fun reconcileClosing(
        exchange: ExchangeClient,
        key: String,
        slot: PositionSlot,
        nowMs: Long,
        onReopen: suspend (PositionSlot) -> Unit,
        onLog: (com.nexo.binance.core.model.LogLevel, String, String, Boolean) -> Unit
    ) {
        val closeCid = slot.closeClientOrderId ?: return
        val status = exchange.orderStatus(slot.symbol, closeCid)
        val timedOut = nowMs - (slot.closeTimeMs ?: 0L) > 60_000L
        if (status in setOf("CANCELED", "REJECTED", "EXPIRED") || (status == null && timedOut)) {
            onReopen(slot.copy(status = SlotStatus.OPEN))
        } else if (status == "PARTIALLY_FILLED" || (status == "NEW" && timedOut)) {
            try {
                exchange.cancelOrder(slot.symbol, closeCid)
                val verified = exchange.orderStatus(slot.symbol, closeCid)
                if (verified in setOf("CANCELED", "EXPIRED", null)) {
                    onReopen(slot.copy(status = SlotStatus.OPEN))
                }
            } catch (exc: Exception) {
                onLog(com.nexo.binance.core.model.LogLevel.WARN, "ENGINE", "Cannot cancel hanging close order $closeCid: ${exc.message}", false)
            }
        }
    }

    suspend fun closeExternal(
        exchange: ExchangeClient,
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        onLog: (com.nexo.binance.core.model.LogLevel, String, String, Boolean) -> Unit,
        onManage: suspend () -> Unit
    ) {
        val cid = newEngineOrderId("EX")
        exchange.market(symbol, side, qty, cid, close = true)
        onLog(com.nexo.binance.core.model.LogLevel.WARN, "TRADE", "Đã gửi lệnh đóng vị thế sàn $symbol ${side.id} qty=${DecimalMath.formatQty(qty)}", true)
        onManage()
    }
}


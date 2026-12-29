package com.nexo.binance.core.engine

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SlotStatus
import java.math.BigDecimal
import java.math.RoundingMode

internal object TradingEngineQuickActions {

    suspend fun moveToBreakeven(
        key: String,
        slot: PositionSlot?,
        filter: ExchangeFilter?,
        cfg: BotConfig,
        exchange: ExchangeClient,
        onCommit: suspend (PositionSlot) -> Unit,
        onCloseEarly: suspend (String, String) -> Unit,
        onHalt: suspend (String) -> Unit,
        onLog: (LogLevel, String, String, Boolean) -> Unit
    ): Boolean {
        if (slot == null || filter == null || slot.status != SlotStatus.OPEN) return false
        if (slot.plan.breakevenMoved || slot.entryPrice <= BigDecimal.ZERO) return false

        val currentMark = runCatching { exchange.price(slot.symbol) }.getOrDefault(slot.markPrice)
        if (currentMark <= BigDecimal.ZERO) return false
        val inProfit = if (slot.side == PositionSide.LONG) {
            currentMark > slot.entryPrice
        } else {
            currentMark < slot.entryPrice
        }
        if (!inProfit) return false

        val updatedPlan = slot.plan.copy(breakevenMoved = true)
        val (feeAdjustedStop, newTarget) = SizingUtils.protectionLevels(
            side = slot.side,
            entry = slot.entryPrice,
            tickSize = filter.tickSize,
            plan = updatedPlan,
            config = cfg
        )
        // Guard against immediate-trigger (-2021) if mark is between entry and fee-adjusted BE
        val safeTriggerCandidate = if (slot.side == PositionSide.LONG && feeAdjustedStop >= currentMark) {
            DecimalMath.roundStep(slot.entryPrice, filter.tickSize, RoundingMode.DOWN)
        } else if (slot.side == PositionSide.SHORT && feeAdjustedStop <= currentMark) {
            DecimalMath.roundStep(slot.entryPrice, filter.tickSize, RoundingMode.UP)
        } else {
            feeAdjustedStop
        }
        val finalStop = tightenStopPrice(slot.side, slot.stopPrice, safeTriggerCandidate)
        val stopValidVsMark = finalStop != null && if (slot.side == PositionSide.LONG) finalStop < currentMark else finalStop > currentMark
        if (!stopValidVsMark || finalStop == null) return false

        val updated = slot.copy(
            markPrice = currentMark,
            plan = updatedPlan,
            stopPrice = finalStop,
            targetPrice = newTarget
        )
        onCommit(updated)
        onLog(
            LogLevel.INFO,
            "TRADE",
            "Đã dời SL về hòa vốn (BE) cho $key @ ${DecimalMath.formatPrice(finalStop.toDouble())}",
            false
        )
        verifyAndProtectSlot(key, updated, exchange, cfg, filter, onLog, onHalt, onCloseEarly)
        return true
    }

    suspend fun takePartial(
        key: String,
        slot: PositionSlot?,
        fraction: Double,
        filter: ExchangeFilter?,
        cfg: BotConfig,
        exchange: ExchangeClient,
        onCommit: suspend (PositionSlot) -> Unit,
        onCloseEarly: suspend (String, String) -> Unit,
        onHalt: suspend (String) -> Unit,
        onLog: (LogLevel, String, String, Boolean) -> Unit
    ): Boolean {
        if (slot == null || filter == null || slot.status != SlotStatus.OPEN) return false
        if (slot.plan.partialTpTaken || slot.qty <= BigDecimal.ZERO) return false

        val currentMark = runCatching { exchange.price(slot.symbol) }.getOrDefault(slot.markPrice)
        if (currentMark <= BigDecimal.ZERO) return false

        val minNotionalQty = DecimalMath.roundStep(
            filter.minNotional.divide(currentMark, 10, RoundingMode.UP),
            filter.stepSize,
            RoundingMode.UP
        )
        val minAllowed = filter.minQty.max(minNotionalQty)
        val safeFraction = fraction.coerceIn(0.10, 0.90)
        val partQty = DecimalMath.roundStep(
            slot.qty.multiply(BigDecimal.valueOf(safeFraction)),
            filter.stepSize,
            RoundingMode.DOWN
        )
        val remaining = slot.qty - partQty
        if (partQty < minAllowed || remaining < minAllowed) {
            onLog(
                LogLevel.WARN,
                "TRADE",
                "Không thể chốt ${(safeFraction * 100).toInt()}% cho $key: khối lượng tách (${DecimalMath.formatQty(partQty)}) hoặc phần còn lại (${DecimalMath.formatQty(remaining)}) nhỏ hơn tối thiểu sàn (${DecimalMath.formatQty(minAllowed)})",
                false
            )
            return false
        }

        val executed = runCatching {
            exchange.partialTakeProfit(
                symbol = slot.symbol,
                side = slot.side,
                qty = partQty,
                price = currentMark,
                clientOrderId = newEngineOrderId("MP"),
                useMaker = cfg.makerTpEnabled
            )
            true
        }.getOrElse { err ->
            onLog(LogLevel.WARN, "ENGINE", "Chốt một phần $key thất bại: ${err.message}", false)
            false
        }
        if (!executed) return false

        val shouldMoveBe = if (slot.side == PositionSide.LONG) currentMark > slot.entryPrice else currentMark < slot.entryPrice
        val updatedPlan = slot.plan.copy(
            partialTpTaken = true,
            breakevenMoved = slot.plan.breakevenMoved || shouldMoveBe
        )
        val (newStop, newTarget) = SizingUtils.protectionLevels(
            side = slot.side,
            entry = slot.entryPrice,
            tickSize = filter.tickSize,
            plan = updatedPlan,
            config = cfg
        )
        val safeCandidate = if (updatedPlan.breakevenMoved) {
            if (slot.side == PositionSide.LONG && newStop >= currentMark) DecimalMath.roundStep(slot.entryPrice, filter.tickSize, RoundingMode.DOWN)
            else if (slot.side == PositionSide.SHORT && newStop <= currentMark) DecimalMath.roundStep(slot.entryPrice, filter.tickSize, RoundingMode.UP)
            else newStop
        } else {
            newStop
        }
        val safeStop = tightenStopPrice(slot.side, slot.stopPrice, safeCandidate)
        val finalStop = if (safeStop != null && ((slot.side == PositionSide.LONG && safeStop < currentMark) || (slot.side == PositionSide.SHORT && safeStop > currentMark))) {
            safeStop
        } else {
            slot.stopPrice
        }

        val updated = slot.copy(
            qty = remaining,
            markPrice = currentMark,
            plan = updatedPlan,
            stopPrice = finalStop,
            targetPrice = newTarget
        )
        onCommit(updated)
        onLog(
            LogLevel.INFO,
            "TRADE",
            "Đã chốt ${(safeFraction * 100).toInt()}% vị thế $key (qty=${DecimalMath.formatQty(partQty)}, còn ${DecimalMath.formatQty(remaining)})",
            true
        )
        verifyAndProtectSlot(key, updated, exchange, cfg, filter, onLog, onHalt, onCloseEarly)
        return true
    }
}

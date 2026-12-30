package com.nexo.binance.core.engine

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.model.AiPositionWatchAdvice
import com.nexo.binance.core.model.AiWatchAction
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Executes extended AI Position Watcher advices (TAKE_PARTIAL_NOW, EXTEND_TP, MOVE_BE,
 * TIGHTEN_TRAIL, CLOSE_EARLY) while enforcing minQty/minNotional, monotonic stop tightening,
 * and hard R-cap bounds on extended TP.
 */
internal object AiWatchActionExecutor {

    suspend fun execute(
        advice: AiPositionWatchAdvice,
        slot: PositionSlot,
        filter: ExchangeFilter,
        currentMark: BigDecimal,
        atrPct: Double?,
        cfg: BotConfig,
        exchange: ExchangeClient,
        onCommit: suspend (PositionSlot) -> Unit,
        onCloseEarly: suspend (String, String) -> Unit,
        onHalt: suspend (String) -> Unit,
        onLog: (LogLevel, String, String, Boolean) -> Unit
    ): Boolean {
        if (advice.action == AiWatchAction.CLOSE_EARLY) {
            val thesisTriggered = advice.thesisInvalidated && slot.invalidationThesisVi.isNotBlank()
            val minConf = if (thesisTriggered) 75 else 80
            if (advice.confidence < minConf) {
                onLog(LogLevel.INFO, "AI-WATCH", "Giữ ${advice.slotKey} (CLOSE_EARLY bị chặn vì conf=${advice.confidence}% < $minConf%): ${advice.reasonVi}", false)
                return false
            }
            val thesisNote = if (thesisTriggered) " [Vi phạm Thesis]" else ""
            onLog(LogLevel.WARN, "AI-WATCH", "Đóng sớm$thesisNote ${advice.slotKey} (${advice.confidence}%): ${advice.reasonVi}", true)
            onCloseEarly(advice.slotKey, if (thesisTriggered) "ai_thesis_invalidated" else "ai_watcher")
            return true
        }

        if (slot.entryPrice <= BigDecimal.ZERO || currentMark <= BigDecimal.ZERO || slot.plan.slPct <= 0.0) {
            return false
        }
        val dir = if (slot.side == PositionSide.LONG) 1.0 else -1.0
        val curR = ((currentMark.toDouble() / slot.entryPrice.toDouble()) - 1.0) * dir / slot.plan.slPct

        val updated: PositionSlot? = when (advice.action) {
            AiWatchAction.TAKE_PARTIAL_NOW -> {
                if (advice.confidence < 70 || curR < 0.6 || slot.plan.partialTpTaken) null
                else {
                    val minNotionalQty = DecimalMath.roundStep(
                        filter.minNotional.divide(currentMark, 10, RoundingMode.UP),
                        filter.stepSize, RoundingMode.UP
                    )
                    val minAllowed = filter.minQty.max(minNotionalQty)
                    val frac = (advice.partialPct ?: 0.45).coerceIn(0.25, 0.65)
                    val partQty = DecimalMath.roundStep(slot.qty.multiply(BigDecimal.valueOf(frac)), filter.stepSize, RoundingMode.DOWN)
                    val remaining = slot.qty - partQty
                    if (partQty >= minAllowed && remaining >= minAllowed) {
                        val executed = runCatching {
                            exchange.partialTakeProfit(slot.symbol, slot.side, partQty, currentMark, newEngineOrderId("AP"), cfg.makerTpEnabled)
                            true
                        }.getOrDefault(false)
                        if (!executed) null else {
                            val updatedPlan = slot.plan.copy(partialTpTaken = true, breakevenMoved = true)
                            val (newStop, newTarget) = SizingUtils.protectionLevels(slot.side, slot.entryPrice, filter.tickSize, updatedPlan, cfg, slot.strategy)
                            val safeStop = tightenStopPrice(slot.side, slot.stopPrice, newStop)
                            slot.copy(qty = remaining, plan = updatedPlan, stopPrice = safeStop, targetPrice = newTarget)
                        }
                    } else null
                }
            }
            AiWatchAction.EXTEND_TP -> {
                if (advice.confidence < 70 || curR < 0.3) null
                else {
                    val rtCost = SizingUtils.effectiveRoundTripCost(cfg, slot.strategy).toDouble()
                    val hardCap = minOf(slot.plan.slPct * 3.8 + rtCost, slot.plan.tpPct * 1.65)
                    val targetTp = (slot.plan.tpPct * 1.35).coerceAtMost(hardCap)
                    if (targetTp <= slot.plan.tpPct * 1.05) null else {
                        val updatedPlan = slot.plan.copy(tpPct = targetTp)
                        val (_, newTarget) = SizingUtils.protectionLevels(slot.side, slot.entryPrice, filter.tickSize, updatedPlan, cfg, slot.strategy)
                        slot.copy(plan = updatedPlan, targetPrice = newTarget)
                    }
                }
            }
            AiWatchAction.MOVE_BE, AiWatchAction.TIGHTEN_TRAIL ->
                computeAiSlotUpdate(slot, advice, currentMark, atrPct, filter, cfg)
            AiWatchAction.HOLD, AiWatchAction.CLOSE_EARLY -> null
        }

        if (updated == null) {
            onLog(LogLevel.INFO, "AI-WATCH", "${advice.action.name} ${advice.slotKey} không đủ điều kiện áp dụng: ${advice.reasonVi}", false)
            return false
        }
        onCommit(updated)
        onLog(LogLevel.INFO, "AI-WATCH", "${advice.action.name} ${advice.slotKey} (${advice.confidence}%): ${advice.reasonVi}", advice.action == AiWatchAction.TAKE_PARTIAL_NOW)
        verifyAndProtectSlot(advice.slotKey, updated, exchange, cfg, filter, onLog, onHalt, onCloseEarly)
        return true
    }
}

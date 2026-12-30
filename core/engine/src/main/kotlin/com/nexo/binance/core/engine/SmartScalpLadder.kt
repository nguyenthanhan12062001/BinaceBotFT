package com.nexo.binance.core.engine

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.OrderflowSnapshot
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SlotStatus
import com.nexo.binance.core.model.StrategyId
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Smart Order Laddering ("Rải lệnh thông minh") for HYPER_SCALP and opt-in smart scalping:
 * - Splits initial entry into a ~50% probe tranche, keeping reserve risk/margin budget.
 * - Adds up to 2 bounded ATR-spaced DCA tranches on controlled adverse dips when momentum
 *   is not aggressively breaking down and order book skew isn't heavily toxic.
 * - Tightens TP target around the new blended entry price so mean-reversion bounces lock profit faster.
 * - Strictly obeys all per-slot, portfolio margin, open risk, and BTC-beta caps.
 */
object SmartScalpLadder {

    const val MAX_DCA_TRANCHES = 2

    fun effectiveProbeScale(cfg: BotConfig): Double =
        if (cfg.pyramidingEnabled || cfg.smartLadderEnabled) 0.50 else 1.0

    /**
     * Returns add-on qty fraction relative to current slot qty (0.60 on DCA #1 -> 0.80x, 0.40 on DCA #2 -> 1.12x),
     * or null if no safety ladder add-on is warranted.
     */
    fun evaluateAddOnFraction(
        slot: PositionSlot,
        currentPrice: Double,
        ac: AnalyzedCandle?,
        flow: OrderflowSnapshot?,
        cfg: BotConfig,
        nowMs: Long
    ): Double? {
        if (!cfg.smartLadderEnabled) return null
        if (slot.strategy == StrategyId.EXTERNAL || slot.status != SlotStatus.OPEN) return null
        if (slot.plan.dcaCount >= MAX_DCA_TRANCHES) return null
        if (slot.plan.partialTpTaken || slot.plan.breakevenMoved) return null
        if (slot.entryPrice <= BigDecimal.ZERO || currentPrice <= 0.0 || slot.plan.slPct <= 0.0) return null

        val barMs = cfg.activeProfile.intervalMinutes * 60_000L
        val lastTouchMs = maxOf(slot.openTimeMs, slot.lastDcaTimeMs)
        if (nowMs - lastTouchMs < barMs) return null

        val dir = if (slot.side == PositionSide.LONG) 1.0 else -1.0
        val adversePct = -((currentPrice / slot.entryPrice.toDouble() - 1.0) * dir)
        if (adversePct <= 0.0) return null

        val atrPct = ac?.atrPct ?: (slot.plan.slPct / 2.0)
        val (minAdv, maxAdv, ratio) = if (slot.plan.dcaCount == 0) {
            Triple(maxOf(atrPct * 0.85, slot.plan.slPct * 0.42), slot.plan.slPct * 0.82, 0.60)
        } else {
            Triple(maxOf(atrPct * 1.55, slot.plan.slPct * 0.68), slot.plan.slPct * 0.90, 0.40)
        }
        if (adversePct < minAdv || adversePct >= maxAdv) return null

        // Anti-knife-catching filter: skip adding into violent runaway candle with opposing ADX
        if (ac != null) {
            val adx = ac.adx ?: 18.0
            val closeLoc = closeLocationRatio(ac.candle)
            if (adx >= 32.0) {
                val runawayLong = slot.side == PositionSide.LONG && closeLoc < 0.25 && ac.candle.close < ac.candle.open
                val runawayShort = slot.side == PositionSide.SHORT && closeLoc > 0.75 && ac.candle.close > ac.candle.open
                if (runawayLong || runawayShort) return null
            }
        }

        // Reject DCA add-on if live L1 order book skew is heavily stacked against our bounce direction
        if (cfg.obiFilterEnabled && flow?.orderBookImbalance != null) {
            val obi = flow.orderBookImbalance!!
            if (slot.side == PositionSide.LONG && obi < -0.60) return null
            if (slot.side == PositionSide.SHORT && obi > 0.60) return null
        }

        return ratio
    }

    fun computeAddOnQty(
        currentQty: BigDecimal,
        addFraction: Double,
        currentMark: BigDecimal,
        filter: ExchangeFilter
    ): BigDecimal? {
        if (currentQty <= BigDecimal.ZERO || currentMark <= BigDecimal.ZERO || addFraction <= 0.0) return null
        val addRaw = currentQty.multiply(BigDecimal.valueOf(addFraction))
        val addQty = DecimalMath.roundStep(addRaw, filter.stepSize, RoundingMode.DOWN)
        val minNotionalQty = DecimalMath.roundStep(
            filter.minNotional.divide(currentMark, 10, RoundingMode.UP),
            filter.stepSize,
            RoundingMode.UP
        )
        val floorQty = filter.minQty.max(minNotionalQty)
        return if (addQty >= floorQty && currentQty + addQty <= filter.maxQty) addQty else null
    }

    /**
     * Updates ExitPlan after filling a DCA tranche: increments dcaCount and pulls TP closer
     * around the improved average entry price so bounce exits win cleanly without shrinking SL room.
     */
    fun recomputePlanAfterDca(
        oldPlan: ExitPlan,
        cfg: BotConfig,
        strategy: StrategyId
    ): ExitPlan {
        val nextCount = oldPlan.dcaCount + 1
        val rtCost = SizingUtils.effectiveRoundTripCost(cfg, strategy).toDouble()
        val quickRr = if (nextCount >= 2) 1.0 else 1.12
        val targetFromSl = (oldPlan.slPct * quickRr + (quickRr + 1.0) * rtCost).coerceAtLeast(rtCost * 3.0)
        return oldPlan.copy(
            dcaCount = nextCount,
            tpPct = minOf(oldPlan.tpPct, targetFromSl),
            breakevenMoved = false,
            breakevenConfirmed = false
        )
    }
}

package com.nexo.binance.core.engine

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.ScaledTpTier
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Pure Kotlin Smart Order Execution helpers:
 * - Chasing Limit price pegging within slippage budget
 * - Multi-Target Scaled Exit tiers (30% @ 1.0R, 30% @ 2.0R, 40% runner trail)
 * - TWAP order slicing for oversized positions
 */
object SmartExecution {
    val DEFAULT_SCALED_TIERS: List<ScaledTpTier> = listOf(
        ScaledTpTier(fraction = 0.30, rMultiple = 1.0),
        ScaledTpTier(fraction = 0.30, rMultiple = 2.0),
        ScaledTpTier(fraction = 0.40, rMultiple = 3.2)
    )

    fun chaseLimitPrice(
        side: PositionSide,
        initialRefPrice: BigDecimal,
        liveBid: BigDecimal?,
        liveAsk: BigDecimal?,
        tickSize: BigDecimal,
        maxChasePct: Double = 0.0012
    ): BigDecimal? {
        if (initialRefPrice <= BigDecimal.ZERO) return null
        val targetRaw = if (side == PositionSide.LONG) liveBid else liveAsk
        val target = targetRaw?.takeIf { it > BigDecimal.ZERO } ?: return null
        val driftPct = (target.toDouble() - initialRefPrice.toDouble()) / initialRefPrice.toDouble()
        val adverseDrift = if (side == PositionSide.LONG) driftPct else -driftPct
        if (adverseDrift > maxChasePct) return null
        return DecimalMath.roundStep(
            target,
            tickSize,
            if (side == PositionSide.LONG) RoundingMode.DOWN else RoundingMode.UP
        )
    }

    fun scaledExitLevels(
        side: PositionSide,
        entryPrice: BigDecimal,
        totalQty: BigDecimal,
        slPct: Double,
        filter: ExchangeFilter,
        tiers: List<ScaledTpTier> = DEFAULT_SCALED_TIERS
    ): List<Pair<BigDecimal, BigDecimal>> {
        if (entryPrice <= BigDecimal.ZERO || totalQty <= BigDecimal.ZERO || slPct <= 0.0) return emptyList()
        val dir = if (side == PositionSide.LONG) 1.0 else -1.0
        var remaining = totalQty
        return tiers.mapIndexedNotNull { idx, tier ->
            val rawQty = if (idx == tiers.lastIndex) remaining else totalQty.multiply(BigDecimal.valueOf(tier.fraction))
            val qty = DecimalMath.roundStep(rawQty, filter.stepSize, RoundingMode.DOWN).min(remaining)
            if (qty < filter.minQty) return@mapIndexedNotNull null
            remaining -= qty
            val targetPx = DecimalMath.roundStep(
                BigDecimal.valueOf(entryPrice.toDouble() * (1.0 + slPct * tier.rMultiple * dir)),
                filter.tickSize,
                if (side == PositionSide.LONG) RoundingMode.UP else RoundingMode.DOWN
            )
            qty to targetPx
        }
    }

    fun planTwapSlices(
        totalQty: BigDecimal,
        price: BigDecimal,
        filter: ExchangeFilter,
        requestedSlices: Int
    ): List<BigDecimal> {
        val safeSlices = requestedSlices.coerceIn(1, 6)
        if (safeSlices <= 1 || price <= BigDecimal.ZERO) return listOf(totalQty)
        val minSliceQty = filter.minQty.max(
            DecimalMath.roundStep(filter.minNotional.divide(price, 10, RoundingMode.UP), filter.stepSize, RoundingMode.UP)
        )
        val each = DecimalMath.roundStep(totalQty.divide(BigDecimal.valueOf(safeSlices.toLong()), 10, RoundingMode.DOWN), filter.stepSize, RoundingMode.DOWN)
        if (each < minSliceQty) return listOf(totalQty)
        val list = MutableList(safeSlices - 1) { each }
        val last = DecimalMath.roundStep(totalQty - each.multiply(BigDecimal.valueOf((safeSlices - 1).toLong())), filter.stepSize, RoundingMode.DOWN)
        if (last >= minSliceQty) list += last else list[list.lastIndex] = list.last() + last
        return list
    }
}

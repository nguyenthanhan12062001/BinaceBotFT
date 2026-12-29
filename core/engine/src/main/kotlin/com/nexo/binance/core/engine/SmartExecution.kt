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
        maxChasePct: Double = 0.0012,
        maxChaseTicks: Int = Int.MAX_VALUE
    ): BigDecimal? {
        if (initialRefPrice <= BigDecimal.ZERO) return null
        val targetRaw = if (side == PositionSide.LONG) liveBid else liveAsk
        val target = targetRaw?.takeIf { it > BigDecimal.ZERO } ?: return null
        val driftPct = (target.toDouble() - initialRefPrice.toDouble()) / initialRefPrice.toDouble()
        val adverseDrift = if (side == PositionSide.LONG) driftPct else -driftPct
        if (adverseDrift > maxChasePct) return null
        val rounded = DecimalMath.roundStep(
            target,
            tickSize,
            if (side == PositionSide.LONG) RoundingMode.DOWN else RoundingMode.UP
        )
        if (maxChaseTicks < Int.MAX_VALUE && tickSize > BigDecimal.ZERO) {
            val tickDiff = rounded.subtract(initialRefPrice).abs()
            val maxTickOffset = tickSize.multiply(BigDecimal.valueOf(maxChaseTicks.toLong()))
            if (tickDiff > maxTickOffset) return null
        }
        return rounded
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

    /**
     * Computes a passive maker entry price resting inside a 15% retracement of the signal bar
     * (capped at 0.25% from ref book price) so Anti-Crowd orders never chase breakout closes.
     */
    fun passiveAntiCrowdLimitPrice(
        side: PositionSide,
        bookRefPrice: BigDecimal,
        signalCandle: com.nexo.binance.core.model.Candle?,
        tickSize: BigDecimal,
        retracementFraction: Double = 0.15,
        maxPullbackPct: Double = 0.0025
    ): BigDecimal {
        if (bookRefPrice <= BigDecimal.ZERO) return bookRefPrice
        val refDouble = bookRefPrice.toDouble()
        val rawTarget = if (signalCandle != null && signalCandle.high > signalCandle.low && signalCandle.close > 0.0) {
            val barPullback = (signalCandle.high - signalCandle.low) * retracementFraction.coerceIn(0.05, 0.35)
            val maxOffset = refDouble * maxPullbackPct.coerceIn(0.0005, 0.01)
            val offset = minOf(barPullback, maxOffset)
            if (side == PositionSide.LONG) minOf(refDouble, signalCandle.close - offset)
            else maxOf(refDouble, signalCandle.close + offset)
        } else {
            refDouble
        }
        return DecimalMath.roundStep(
            BigDecimal.valueOf(rawTarget),
            tickSize,
            if (side == PositionSide.LONG) RoundingMode.DOWN else RoundingMode.UP
        )
    }

    /**
     * Deterministic per-(symbol, candle) entry jitter in [minMs..maxMs] to avoid firing orders
     * synchronously at the :00 candle-close stampede.
     */
    fun antiCrowdEntryJitterMs(
        symbol: String,
        candleOpenTimeMs: Long,
        minMs: Long = 1_500L,
        maxMs: Long = 6_500L
    ): Long {
        if (candleOpenTimeMs <= 0L || maxMs <= minMs) return 0L
        val span = (maxMs - minMs) + 1L
        val seed = (symbol.uppercase().hashCode().toLong() * 31L) xor (candleOpenTimeMs * 17L)
        val bucket = ((seed % span) + span) % span
        return minMs + bucket
    }
}

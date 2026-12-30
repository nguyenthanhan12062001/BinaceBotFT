package com.nexo.binance.core.engine

import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.PaperStoreState
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.ProtectionOrder
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Mark-to-market Paper Exchange with results keyed strictly by clientOrderId (fixes V7 overwrite bug)
 * and optional candle wick checking for SL/TP triggers.
 */
class PaperExchange(
    private val priceProvider: suspend (String) -> BigDecimal,
    private val latestCandleProvider: (String) -> Candle? = { null },
    initialStore: PaperStoreState,
    private val feeRate: BigDecimal,
    private val slippageRate: BigDecimal,
    private val simulateWicks: () -> Boolean = { true },
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val makerFeeRate: BigDecimal = feeRate,
    private val makerTpEnabled: () -> Boolean = { false },
    private val effectiveFeeRateProvider: (() -> BigDecimal)? = null
) : ExchangeClient {

    private data class PendingMakerEntry(
        val key: String,
        val symbol: String,
        val side: PositionSide,
        val qty: BigDecimal,
        val limitPrice: BigDecimal,
        val clientOrderId: String,
        val placedAtMs: Long
    )

    private var realizedBalance: BigDecimal = initialStore.realizedBalance
    private val positionsMap = initialStore.positions.toMutableMap()
    private val ordersByCid = initialStore.ordersByCid.toMutableMap()
    private val resultsByCid = initialStore.resultsByCid.toMutableMap()
    private val cidBySlot = initialStore.cidBySlot.toMutableMap()
    private val entryFeeByCid = initialStore.entryFeeByCid.toMutableMap()
    private val protectionsMap = initialStore.protections.toMutableMap()
    private val exitPriceByCid = initialStore.exitPriceByCid.toMutableMap()
    private val totalFeeByCid = initialStore.totalFeeByCid.toMutableMap()
    private val pendingMakerByCid = mutableMapOf<String, PendingMakerEntry>()
    private val protectionCandleOpenAtPlace = mutableMapOf<String, Long>()
    private val orderFillQtyByCid = mutableMapOf<String, BigDecimal>()
    private val orderFillPriceByCid = mutableMapOf<String, BigDecimal>()
    private val closedQtyByCid = mutableMapOf<String, BigDecimal>()

    fun snapshot(): PaperStoreState = PaperStoreState(
        realizedBalance = realizedBalance,
        positions = positionsMap.toMap(),
        ordersByCid = ordersByCid.toMap(),
        resultsByCid = resultsByCid.toMap(),
        cidBySlot = cidBySlot.toMap(),
        entryFeeByCid = entryFeeByCid.toMap(),
        totalFeeByCid = totalFeeByCid.toMap(),
        exitPriceByCid = exitPriceByCid.toMap(),
        protections = protectionsMap.toMap()
    )

    override suspend fun setup() = Unit

    override suspend fun price(symbol: String): BigDecimal = priceProvider(symbol)

    override suspend fun equityBalance(): BigDecimal {
        var equity = realizedBalance
        for ((key, pos) in positionsMap) {
            val parts = key.split(":")
            val symbol = parts[0]
            val side = PositionSide.valueOf(parts[1])
            val sign = if (side == PositionSide.LONG) BigDecimal.ONE else BigDecimal.ONE.negate()
            val curPrice = priceProvider(symbol)
            equity += (curPrice - pos.second) * pos.first * sign
        }
        return equity
    }

    private fun applyFill(
        key: String,
        qty: BigDecimal,
        rawPrice: BigDecimal,
        close: Boolean,
        cid: String,
        isMakerExit: Boolean = false
    ) {
        val side = PositionSide.valueOf(key.substringAfter(":"))
        val sign = if (side == PositionSide.LONG) BigDecimal.ONE else BigDecimal.ONE.negate()
        val useMaker = close && isMakerExit
        val activeTakerFee = effectiveFeeRateProvider?.invoke() ?: feeRate
        val appliedFeeRate = if (useMaker) makerFeeRate else activeTakerFee
        val appliedSlip = if (useMaker) BigDecimal.ZERO else slippageRate
        val slipFactor = appliedSlip * sign * if (close) BigDecimal.ONE.negate() else BigDecimal.ONE
        val fillPrice = rawPrice * (BigDecimal.ONE + slipFactor)
        val fee = qty * fillPrice * appliedFeeRate

        if (close) {
            val entryCid = cidBySlot[key] ?: cid
            val pos = positionsMap[key] ?: return
            val execQty = qty.min(pos.first)
            val feePartial = execQty * fillPrice * appliedFeeRate
            val pnl = (fillPrice - pos.second) * execQty * sign - feePartial
            val prior = resultsByCid[entryCid] ?: BigDecimal.ZERO
            resultsByCid[entryCid] = prior + pnl
            totalFeeByCid[entryCid] = (totalFeeByCid[entryCid] ?: entryFeeByCid[entryCid] ?: BigDecimal.ZERO) + feePartial
            val prevClosedQty = closedQtyByCid[entryCid] ?: BigDecimal.ZERO
            val prevExitPx = exitPriceByCid[entryCid] ?: BigDecimal.ZERO
            val newClosedQty = prevClosedQty + execQty
            exitPriceByCid[entryCid] = if (newClosedQty > BigDecimal.ZERO) {
                (prevExitPx * prevClosedQty + fillPrice * execQty).divide(newClosedQty, 10, RoundingMode.HALF_UP)
            } else fillPrice
            closedQtyByCid[entryCid] = newClosedQty
            orderFillQtyByCid[cid] = execQty
            orderFillPriceByCid[cid] = fillPrice
            val remaining = pos.first - execQty
            if (remaining > BigDecimal.ZERO) {
                positionsMap[key] = remaining to pos.second
            } else {
                positionsMap.remove(key)
            }
            realizedBalance += pnl
        } else {
            val existing = positionsMap[key]
            if (existing != null) {
                // Pyramid scale-in: compute weighted-average entry and accumulate onto existing slot cid.
                val entryCid = cidBySlot[key] ?: cid
                val newQty = existing.first + qty
                val avgEntry = (existing.second * existing.first + fillPrice * qty).divide(newQty, 10, RoundingMode.HALF_UP)
                positionsMap[key] = newQty to avgEntry
                entryFeeByCid[entryCid] = (entryFeeByCid[entryCid] ?: BigDecimal.ZERO) + fee
                totalFeeByCid[entryCid] = (totalFeeByCid[entryCid] ?: BigDecimal.ZERO) + fee
                resultsByCid[entryCid] = (resultsByCid[entryCid] ?: BigDecimal.ZERO) - fee
            } else {
                positionsMap[key] = qty to fillPrice
                cidBySlot[key] = cid
                entryFeeByCid[cid] = fee
                totalFeeByCid[cid] = fee
                resultsByCid[cid] = fee.negate()
            }
            orderFillQtyByCid[cid] = qty
            orderFillPriceByCid[cid] = fillPrice
            realizedBalance -= fee
        }
    }

    override suspend fun positions(): Map<Pair<String, PositionSide>, Pair<BigDecimal, BigDecimal>> {
        for (cid in pendingMakerByCid.keys.toList()) {
            tryFillPendingMaker(cid)
        }
        val useWicks = simulateWicks()
        for (key in positionsMap.keys.toList()) {
            val symbol = key.substringBefore(":")
            val side = PositionSide.valueOf(key.substringAfter(":"))
            val sign = if (side == PositionSide.LONG) BigDecimal.ONE else BigDecimal.ONE.negate()
            val curPrice = priceProvider(symbol)
            val candle = if (useWicks) latestCandleProvider(symbol) else null
            val matching = protectionsMap.values.filter { it.symbol == symbol && it.side == side }

            var triggeredPrice: BigDecimal? = null
            var isTpTrigger = false
            for (o in matching.sortedBy { if (it.type == "STOP_MARKET") 0 else 1 }) {
                val trigger = o.triggerPrice
                val placedOnOpenTime = protectionCandleOpenAtPlace[o.id]
                val candleIsAfterPlacement = candle != null &&
                    candle.closeTimeMs > o.createdAtMs &&
                    (placedOnOpenTime?.let { candle.openTimeMs > it } ?: (candle.openTimeMs > o.createdAtMs))
                if (candleIsAfterPlacement && candle != null) {
                    val stopTrig = if (o.type == "STOP_MARKET") {
                        if (side == PositionSide.LONG) candle.low <= trigger.toDouble()
                        else candle.high >= trigger.toDouble()
                    } else false
                    val tpTrig = if (o.type == "TAKE_PROFIT_MARKET" || o.type == "LIMIT") {
                        if (side == PositionSide.LONG) candle.high >= trigger.toDouble()
                        else candle.low <= trigger.toDouble()
                    } else false
                    if (stopTrig || tpTrig) {
                        triggeredPrice = trigger
                        isTpTrigger = tpTrig && !stopTrig
                        break
                    }
                } else {
                    val diff = (curPrice - trigger) * sign
                    val hit = (o.type == "STOP_MARKET" && diff <= BigDecimal.ZERO) ||
                        (o.type != "STOP_MARKET" && diff >= BigDecimal.ZERO)
                    if (hit) {
                        triggeredPrice = curPrice
                        isTpTrigger = o.type == "TAKE_PROFIT_MARKET" || o.type == "LIMIT"
                        break
                    }
                }
            }

            if (triggeredPrice != null) {
                val pos = positionsMap[key] ?: continue
                val entryCid = cidBySlot[key] ?: continue
                applyFill(
                    key = key,
                    qty = pos.first,
                    rawPrice = triggeredPrice,
                    close = true,
                    cid = entryCid,
                    isMakerExit = isTpTrigger && makerTpEnabled()
                )
            }
        }
        return positionsMap.entries.associate { (k, v) ->
            val sym = k.substringBefore(":")
            val side = PositionSide.valueOf(k.substringAfter(":"))
            (sym to side) to v
        }
    }

    override suspend fun market(
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        clientOrderId: String,
        close: Boolean
    ) {
        val key = "$symbol:${side.id}"
        val exists = key in positionsMap
        if (close && !exists) {
            throw ExchangeException.Rejected("Paper position state mismatch for $key (close=true, exists=false)")
        }
        val fillBasePrice = priceProvider(symbol)
        applyFill(key, qty, fillBasePrice, close = close, cid = clientOrderId)
        ordersByCid[clientOrderId] = "FILLED"
    }

    override suspend fun bestBidAsk(symbol: String): Pair<BigDecimal, BigDecimal> {
        val mid = priceProvider(symbol)
        return mid to mid
    }

    private suspend fun tryFillPendingMaker(clientOrderId: String): Boolean {
        val pending = pendingMakerByCid[clientOrderId] ?: return false
        if (pending.key in positionsMap) {
            pendingMakerByCid.remove(clientOrderId)
            return false
        }
        val curPrice = priceProvider(pending.symbol)
        val candle = latestCandleProvider(pending.symbol)
        val candleTouched = candle != null && candle.closeTimeMs >= pending.placedAtMs &&
            if (pending.side == PositionSide.LONG) candle.low <= pending.limitPrice.toDouble()
            else candle.high >= pending.limitPrice.toDouble()
        val markTouched = if (pending.side == PositionSide.LONG) curPrice <= pending.limitPrice else curPrice >= pending.limitPrice
        if (!markTouched && !candleTouched) return false

        pendingMakerByCid.remove(clientOrderId)
        val fee = pending.qty * pending.limitPrice * makerFeeRate
        positionsMap[pending.key] = pending.qty to pending.limitPrice
        cidBySlot[pending.key] = clientOrderId
        entryFeeByCid[clientOrderId] = fee
        totalFeeByCid[clientOrderId] = fee
        resultsByCid[clientOrderId] = fee.negate()
        realizedBalance -= fee
        ordersByCid[clientOrderId] = "FILLED"
        orderFillQtyByCid[clientOrderId] = pending.qty
        orderFillPriceByCid[clientOrderId] = pending.limitPrice
        return true
    }

    override suspend fun limitMakerEntry(
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        price: BigDecimal,
        clientOrderId: String
    ): String {
        val key = "$symbol:${side.id}"
        if (key in positionsMap) {
            throw ExchangeException.Rejected("Paper position already exists for $key")
        }
        val curPrice = priceProvider(symbol)
        val hasCandleFeed = latestCandleProvider(symbol) != null
        val immediateTouch = !hasCandleFeed ||
            (if (side == PositionSide.LONG) curPrice <= price else curPrice >= price)
        if (!immediateTouch) {
            pendingMakerByCid[clientOrderId] = PendingMakerEntry(
                key = key,
                symbol = symbol,
                side = side,
                qty = qty,
                limitPrice = price,
                clientOrderId = clientOrderId,
                placedAtMs = nowMs()
            )
            ordersByCid[clientOrderId] = "NEW"
            orderFillQtyByCid[clientOrderId] = BigDecimal.ZERO
            return "NEW"
        }
        val fee = qty * price * makerFeeRate
        positionsMap[key] = qty to price
        cidBySlot[key] = clientOrderId
        entryFeeByCid[clientOrderId] = fee
        totalFeeByCid[clientOrderId] = fee
        resultsByCid[clientOrderId] = fee.negate()
        realizedBalance -= fee
        ordersByCid[clientOrderId] = "FILLED"
        orderFillQtyByCid[clientOrderId] = qty
        orderFillPriceByCid[clientOrderId] = price
        return "FILLED"
    }

    override suspend fun orderStatus(symbol: String, clientOrderId: String): String? {
        tryFillPendingMaker(clientOrderId)
        return ordersByCid[clientOrderId]
    }

    override suspend fun orderStatusInfo(symbol: String, clientOrderId: String): OrderStatusInfo? {
        tryFillPendingMaker(clientOrderId)
        val status = ordersByCid[clientOrderId] ?: return null
        return OrderStatusInfo(
            status = status,
            executedQty = orderFillQtyByCid[clientOrderId] ?: BigDecimal.ZERO,
            avgPrice = orderFillPriceByCid[clientOrderId] ?: priceProvider(symbol)
        )
    }

    override suspend fun protections(symbol: String, side: PositionSide): List<ProtectionOrder> =
        protectionsMap.values.filter { it.symbol == symbol && it.side == side }

    override suspend fun protect(
        symbol: String,
        side: PositionSide,
        orderType: String,
        triggerPrice: BigDecimal,
        clientAlgoId: String
    ) {
        protectWithQty(symbol, side, orderType, triggerPrice, BigDecimal.ZERO, clientAlgoId)
    }

    override suspend fun protectWithQty(
        symbol: String,
        side: PositionSide,
        orderType: String,
        triggerPrice: BigDecimal,
        qty: BigDecimal,
        clientAlgoId: String
    ) {
        protectionsMap[clientAlgoId] = ProtectionOrder(
            id = clientAlgoId,
            symbol = symbol,
            side = side,
            type = orderType,
            triggerPrice = triggerPrice,
            clientAlgoId = clientAlgoId,
            createdAtMs = nowMs(),
            qty = qty
        )
        latestCandleProvider(symbol)?.let { protectionCandleOpenAtPlace[clientAlgoId] = it.openTimeMs }
    }

    override val supportsMakerLimitTp: Boolean get() = true

    override suspend fun placeLimitTp(
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        price: BigDecimal,
        clientOrderId: String
    ): String {
        val id = "LIMIT:$clientOrderId"
        protectionsMap[id] = ProtectionOrder(
            id = id, symbol = symbol, side = side,
            type = "LIMIT", triggerPrice = price, clientAlgoId = clientOrderId, createdAtMs = nowMs(), qty = qty
        )
        latestCandleProvider(symbol)?.let { protectionCandleOpenAtPlace[id] = it.openTimeMs }
        ordersByCid[clientOrderId] = "NEW"
        return "NEW"
    }

    override suspend fun partialTakeProfit(
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        price: BigDecimal,
        clientOrderId: String,
        useMaker: Boolean
    ) {
        val key = "$symbol:${side.id}"
        if (key !in positionsMap) throw ExchangeException.Rejected("Paper position missing for $key")
        applyFill(key, qty, price, close = true, cid = clientOrderId, isMakerExit = useMaker && makerTpEnabled())
        ordersByCid[clientOrderId] = "FILLED"
    }

    override suspend fun cancelProtection(symbol: String, orderId: String) {
        protectionsMap.remove(orderId)
        protectionCandleOpenAtPlace.remove(orderId)
    }

    override suspend fun cancelOrder(symbol: String, clientOrderId: String) {
        pendingMakerByCid.remove(clientOrderId)
        if (ordersByCid[clientOrderId] in setOf("NEW", "PARTIALLY_FILLED")) {
            ordersByCid[clientOrderId] = "CANCELED"
        }
    }

    override suspend fun tradeResult(
        symbol: String,
        side: PositionSide,
        clientOrderId: String,
        sinceMs: Long
    ): TradeFillSummary? {
        val net = resultsByCid[clientOrderId] ?: return null
        val key = "$symbol:${side.id}"
        if (key in positionsMap) return null
        val fee = totalFeeByCid[clientOrderId] ?: BigDecimal.ZERO
        val exitPx = exitPriceByCid[clientOrderId] ?: priceProvider(symbol)
        return TradeFillSummary(netPnl = net, totalFee = fee, exitPrice = exitPx)
    }
}

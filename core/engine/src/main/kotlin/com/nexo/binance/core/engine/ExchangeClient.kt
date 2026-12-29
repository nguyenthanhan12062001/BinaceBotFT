package com.nexo.binance.core.engine

import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.ProtectionOrder
import java.math.BigDecimal

sealed class ExchangeException(message: String, cause: Throwable? = null) : RuntimeException(message, cause) {
    /** Exchange definitively rejected the order (safe to drop/revert slot). */
    class Rejected(message: String, val code: Int? = null, cause: Throwable? = null) : ExchangeException(message, cause)

    /** Network timeout or ambiguous failure (never auto-retry market entry). */
    class Ambiguous(message: String, val code: Int? = null, cause: Throwable? = null) : ExchangeException(message, cause)
}

data class OrderStatusInfo(
    val status: String,
    val executedQty: BigDecimal = BigDecimal.ZERO,
    val avgPrice: BigDecimal = BigDecimal.ZERO
)

data class TradeFillSummary(
    val netPnl: BigDecimal,
    val totalFee: BigDecimal,
    val exitPrice: BigDecimal,
    val fundingFee: BigDecimal = BigDecimal.ZERO
)

interface ExchangeClient {
    suspend fun setup()
    val isHedgeMode: Boolean get() = true
    suspend fun refreshPositionMode(): Boolean = isHedgeMode
    suspend fun price(symbol: String): BigDecimal
    suspend fun equityBalance(): BigDecimal
    suspend fun positions(): Map<Pair<String, PositionSide>, Pair<BigDecimal, BigDecimal>>
    suspend fun market(symbol: String, side: PositionSide, qty: BigDecimal, clientOrderId: String, close: Boolean = false)
    suspend fun bestBidAsk(symbol: String): Pair<BigDecimal, BigDecimal>? = null
    suspend fun limitMakerEntry(
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        price: BigDecimal,
        clientOrderId: String
    ): String = throw ExchangeException.Rejected("LIMIT_MAKER not supported on this exchange")
    val supportsMakerLimitTp: Boolean get() = false
    suspend fun placeLimitTp(
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        price: BigDecimal,
        clientOrderId: String
    ): String = throw ExchangeException.Rejected("LIMIT TP not supported on this exchange")
    suspend fun partialTakeProfit(
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        price: BigDecimal,
        clientOrderId: String,
        useMaker: Boolean
    ) = market(symbol, side, qty, clientOrderId, close = true)
    suspend fun orderStatus(symbol: String, clientOrderId: String): String?
    suspend fun orderStatusInfo(symbol: String, clientOrderId: String): OrderStatusInfo? =
        orderStatus(symbol, clientOrderId)?.let { OrderStatusInfo(status = it) }
    suspend fun protections(symbol: String, side: PositionSide): List<ProtectionOrder>
    suspend fun protect(symbol: String, side: PositionSide, orderType: String, triggerPrice: BigDecimal, clientAlgoId: String)
    suspend fun protectWithQty(
        symbol: String,
        side: PositionSide,
        orderType: String,
        triggerPrice: BigDecimal,
        qty: BigDecimal,
        clientAlgoId: String
    ) = protect(symbol, side, orderType, triggerPrice, clientAlgoId)
    suspend fun cancelProtection(symbol: String, orderId: String)
    suspend fun cancelOrder(symbol: String, clientOrderId: String)
    suspend fun tradeResult(symbol: String, side: PositionSide, clientOrderId: String, sinceMs: Long): TradeFillSummary?
}

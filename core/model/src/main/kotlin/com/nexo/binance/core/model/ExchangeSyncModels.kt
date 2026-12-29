package com.nexo.binance.core.model

data class ExchangeAccountOverview(
    val totalEquityUsdt: Double,
    val walletBalanceUsdt: Double,
    val unrealizedPnlUsdt: Double
)

data class ExchangePositionSnapshot(
    val symbol: String,
    val side: PositionSide,
    val qty: Double,
    val entryPrice: Double,
    val markPrice: Double,
    val unrealizedPnl: Double,
    val leverage: Int,
    val marginUsdt: Double,
    val liquidationPrice: Double = 0.0,
    val isolated: Boolean = true,
    val hasStopLoss: Boolean = false,
    val hasTakeProfit: Boolean = false,
    val openOrdersCount: Int = 0
) {
    val slotKey: String get() = "$symbol:${side.id}"
}

package com.nexo.binance.core.engine

import com.nexo.binance.core.model.GridBotPlan
import com.nexo.binance.core.model.GridLevel
import com.nexo.binance.core.model.GridMode
import com.nexo.binance.core.model.PositionSide
import kotlin.math.abs

/**
 * Pure Kotlin planner for Futures Grid Bot (Neutral / Long / Short) in sideway regimes.
 */
object GridBotPlanner {
    fun buildPlan(
        symbol: String,
        currentPrice: Double,
        lowerPrice: Double,
        upperPrice: Double,
        gridCount: Int,
        totalMarginUsdt: Double,
        leverage: Int,
        mode: GridMode = GridMode.NEUTRAL,
        makerFeeRate: Double = 0.0002
    ): Result<GridBotPlan> = runCatching {
        require(currentPrice > 0.0) { "Giá hiện tại phải > 0" }
        require(lowerPrice > 0.0 && upperPrice > lowerPrice * 1.01) { "Biên độ lưới không hợp lệ (Upper > Lower + 1%)" }
        val safeGrids = gridCount.coerceIn(4, 40)
        require(totalMarginUsdt >= 10.0) { "Vốn lưới tối thiểu 10 USDT" }
        val safeLev = leverage.coerceIn(1, 20)

        val step = (upperPrice - lowerPrice) / safeGrids.toDouble()
        val avgPrice = (upperPrice + lowerPrice) / 2.0
        val stepPct = step / avgPrice
        val netProfitPct = (stepPct - makerFeeRate * 2.0) * 100.0
        val totalNotional = totalMarginUsdt * safeLev
        val notionalPerGrid = totalNotional / safeGrids.toDouble()

        val levels = (0..safeGrids).map { idx ->
            val px = lowerPrice + step * idx
            val side = when (mode) {
                GridMode.LONG -> PositionSide.LONG
                GridMode.SHORT -> PositionSide.SHORT
                GridMode.NEUTRAL -> if (px <= currentPrice) PositionSide.LONG else PositionSide.SHORT
            }
            GridLevel(
                index = idx,
                price = px,
                side = side,
                qty = notionalPerGrid / px,
                filled = abs(px - currentPrice) <= step * 0.15
            )
        }
        val slPx = when (mode) {
            GridMode.SHORT -> upperPrice * 1.02
            GridMode.LONG -> lowerPrice * 0.98
            GridMode.NEUTRAL -> lowerPrice * 0.97
        }
        GridBotPlan(
            symbol = symbol.uppercase(),
            mode = mode,
            lowerPrice = lowerPrice,
            upperPrice = upperPrice,
            gridCount = safeGrids,
            totalMarginUsdt = totalMarginUsdt,
            leverage = safeLev,
            stopLossPrice = slPx,
            stepPct = stepPct * 100.0,
            profitPerGridPct = netProfitPct,
            levels = levels
        )
    }

    fun suggestedRange(currentPrice: Double, atrPct: Double?): Pair<Double, Double> {
        val halfBand = ((atrPct ?: 0.015) * 6.0).coerceIn(0.03, 0.12)
        return (currentPrice * (1.0 - halfBand)) to (currentPrice * (1.0 + halfBand))
    }
}

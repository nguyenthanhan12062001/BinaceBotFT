package com.nexo.binance.core.engine

import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.LiquidationAlert
import com.nexo.binance.core.model.PositionSide
import java.math.BigDecimal
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Institutional risk management:
 * 1) Equity Curve Trading multiplier (scales down during drawdown below equity MA)
 * 2) Real-time Pearson Correlation Matrix across symbols
 * 3) Liquidation Distance Guard against actual exchange liquidationPrice
 */
object InstitutionalRisk {

    fun equityCurveMultiplier(
        recentEquities: List<Double>,
        maPeriod: Int = 10,
        drawdownScale: Double = 0.50
    ): Double {
        if (recentEquities.size < maPeriod.coerceAtLeast(3)) return 1.0
        val window = recentEquities.takeLast(maPeriod)
        val ma = window.average()
        val current = recentEquities.last()
        if (ma <= 0.0) return 1.0
        return when {
            current < ma * 0.985 -> drawdownScale.coerceIn(0.35, 0.75)
            current < ma -> ((drawdownScale + 1.0) / 2.0).coerceIn(0.50, 0.90)
            else -> 1.0
        }
    }

    fun pearsonCorrelation(xs: List<Double>, ys: List<Double>): Double {
        val n = min(xs.size, ys.size)
        if (n < 10) return 0.0
        val a = xs.takeLast(n)
        val b = ys.takeLast(n)
        val meanA = a.average()
        val meanB = b.average()
        var num = 0.0
        var denA = 0.0
        var denB = 0.0
        for (i in 0 until n) {
            val da = a[i] - meanA
            val db = b[i] - meanB
            num += da * db
            denA += da * da
            denB += db * db
        }
        val denom = sqrt(denA * denB)
        return if (denom <= 1e-12) 0.0 else (num / denom).coerceIn(-1.0, 1.0)
    }

    fun computeCorrelationMatrix(candlesBySymbol: Map<String, List<Candle>>, lookbackBars: Int = 96): Map<String, Map<String, Double>> {
        val returnsBySym = candlesBySymbol.mapValues { (_, list) ->
            val tail = list.takeLast(lookbackBars + 1)
            tail.zipWithNext { prev, cur ->
                if (prev.close > 0.0) (cur.close - prev.close) / prev.close else 0.0
            }
        }
        val syms = returnsBySym.keys.toList()
        return syms.associateWith { s1 ->
            syms.associateWith { s2 ->
                if (s1 == s2) 1.0 else pearsonCorrelation(returnsBySym[s1].orEmpty(), returnsBySym[s2].orEmpty())
            }
        }
    }

    fun correlationSizePenalty(
        candidateSymbol: String,
        candidateSide: PositionSide,
        openSymbolSides: List<Pair<String, PositionSide>>,
        matrix: Map<String, Map<String, Double>>
    ): Pair<Double, String?> {
        var worstCorr = 0.0
        var worstSym: String? = null
        for ((openSym, openSide) in openSymbolSides) {
            if (openSide != candidateSide || openSym == candidateSymbol) continue
            val c = matrix[candidateSymbol]?.get(openSym) ?: 0.0
            if (c > worstCorr) {
                worstCorr = c
                worstSym = openSym
            }
        }
        return when {
            worstCorr >= 0.90 -> 0.35 to "giảm mạnh size (0.35x) vì tương quan ${"%.2f".format(worstCorr)} với $worstSym"
            worstCorr >= 0.80 -> 0.50 to "giảm size vì tương quan ${"%.2f".format(worstCorr)} với $worstSym"
            worstCorr >= 0.65 -> 0.75 to null
            else -> 1.0 to null
        }
    }

    fun evaluateLiquidationGuard(
        symbol: String,
        side: PositionSide,
        markPrice: BigDecimal,
        liquidationPrice: BigDecimal?
    ): LiquidationAlert? {
        if (liquidationPrice == null || liquidationPrice <= BigDecimal.ZERO || markPrice <= BigDecimal.ZERO) return null
        val distPct = abs(markPrice.toDouble() - liquidationPrice.toDouble()) / markPrice.toDouble() * 100.0
        val severity = when {
            distPct <= 4.0 -> "CRITICAL"
            distPct <= 8.0 -> "WARN"
            else -> return null
        }
        return LiquidationAlert(
            symbol = symbol,
            side = side,
            markPrice = markPrice,
            liquidationPrice = liquidationPrice,
            distancePct = distPct,
            severity = severity
        )
    }
}

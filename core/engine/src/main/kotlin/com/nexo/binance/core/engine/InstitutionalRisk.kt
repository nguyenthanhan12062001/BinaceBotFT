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

    /** Rolling beta of symbol returns against BTC returns (clamped 0.25..2.5; BTC = 1.0). */
    fun computeBetaVsBtc(
        symbolCandles: List<Candle>,
        btcCandles: List<Candle>,
        lookbackBars: Int = 96
    ): Double {
        if (symbolCandles.size < 12 || btcCandles.size < 12) return 1.0
        val sTail = symbolCandles.takeLast(lookbackBars + 1)
        val bTail = btcCandles.takeLast(lookbackBars + 1)
        val bByTs = bTail.associateBy { it.openTimeMs }
        val symRet = mutableListOf<Double>()
        val btcRet = mutableListOf<Double>()
        for (i in 1 until sTail.size) {
            val prevS = sTail[i - 1]
            val curS = sTail[i]
            val prevB = bByTs[prevS.openTimeMs] ?: continue
            val curB = bByTs[curS.openTimeMs] ?: continue
            if (prevS.close > 0.0 && prevB.close > 0.0) {
                symRet += (curS.close - prevS.close) / prevS.close
                btcRet += (curB.close - prevB.close) / prevB.close
            }
        }
        if (symRet.size < 10) return 1.0
        val meanS = symRet.average()
        val meanB = btcRet.average()
        var cov = 0.0
        var varB = 0.0
        for (i in symRet.indices) {
            val db = btcRet[i] - meanB
            cov += (symRet[i] - meanS) * db
            varB += db * db
        }
        if (varB <= 1e-12) return 1.0
        return (cov / varB).coerceIn(0.25, 2.50)
    }

    fun computeBetaMap(candlesBySymbol: Map<String, List<Candle>>, lookbackBars: Int = 96): Map<String, Double> {
        val btc = candlesBySymbol["BTCUSDT"] ?: return emptyMap()
        return candlesBySymbol.mapValues { (sym, list) ->
            if (sym.equals("BTCUSDT", ignoreCase = true)) 1.0 else computeBetaVsBtc(list, btc, lookbackBars)
        }
    }

    /**
     * Scales position size inversely with BTC beta when btcBetaMode is enabled so high-beta
     * altcoins keep balanced BTC-equivalent volatility risk (clamped 0.45x..1.0x).
     */
    fun betaSizeMultiplier(betaVsBtc: Double, cfg: com.nexo.binance.core.model.BotConfig): BigDecimal {
        if (!cfg.btcBetaMode || betaVsBtc <= 1.0 || betaVsBtc.isNaN()) return BigDecimal.ONE
        return BigDecimal.valueOf((1.0 / betaVsBtc).coerceIn(0.45, 1.0))
    }

    /**
     * Checks net directional BTC-beta-weighted open risk against equity * maxPortfolioBetaRiskPct.
     * Prevents stacking correlated altcoins in the same direction.
     */
    fun checkBetaWeightedRiskCap(
        candidateSymbol: String,
        candidateSide: PositionSide,
        candidateRiskUsdt: BigDecimal,
        openSlots: List<Triple<String, PositionSide, BigDecimal>>,
        betaBySymbol: Map<String, Double>,
        equity: BigDecimal,
        maxPortfolioBetaRiskPct: BigDecimal
    ): String? {
        if (equity <= BigDecimal.ZERO || maxPortfolioBetaRiskPct <= BigDecimal.ZERO) return null
        val sign = if (candidateSide == PositionSide.LONG) 1.0 else -1.0
        var netBetaRisk = candidateRiskUsdt.toDouble() * (betaBySymbol[candidateSymbol] ?: 1.0) * sign
        for ((sym, side, risk) in openSlots) {
            val sSign = if (side == PositionSide.LONG) 1.0 else -1.0
            netBetaRisk += risk.toDouble() * (betaBySymbol[sym] ?: 1.0) * sSign
        }
        val capUsdt = equity.toDouble() * maxPortfolioBetaRiskPct.toDouble()
        return if (abs(netBetaRisk) > capUsdt) {
            "vượt trần rủi ro beta BTC (${"%.2f".format(abs(netBetaRisk))} > ${"%.2f".format(capUsdt)} USDT)"
        } else null
    }

    /** Conservative estimated isolated liquidation distance (1/leverage - maintMarginRate). */
    fun estimatedLiquidationDistancePct(leverage: Int, maintMarginRate: Double = 0.005): Double {
        val lev = leverage.coerceAtLeast(1).toDouble()
        return (1.0 / lev - maintMarginRate).coerceAtLeast(0.0)
    }

    /** Rejects orders where SL sits too close to estimated liquidation price. */
    fun checkLiquidationBuffer(
        slPct: Double,
        leverage: Int,
        minBufferRatio: Double = 2.0,
        maintMarginRate: Double = 0.005
    ): String? {
        if (slPct <= 0.0 || minBufferRatio <= 1.0) return null
        val liqDist = estimatedLiquidationDistancePct(leverage, maintMarginRate)
        val required = slPct * minBufferRatio
        return if (liqDist < required) {
            "SL (${"%.2f".format(slPct * 100)}%) quá sát thanh lý ước tính (${"%.2f".format(liqDist * 100)}% ở ${leverage}x, cần >= ${"%.2f".format(required * 100)}%)"
        } else null
    }
}

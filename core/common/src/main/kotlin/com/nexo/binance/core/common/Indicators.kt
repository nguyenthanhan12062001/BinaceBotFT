package com.nexo.binance.core.common

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.TrendCandle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

object Indicators {
    fun analyzeSignal(
        candles: List<Candle>,
        fastMa: Int = 8,
        slowMa: Int = 21,
        rsiPeriod: Int = 14,
        atrPeriod: Int = 14,
        bbPeriod: Int = 20,
        volPeriod: Int = 20
    ): List<AnalyzedCandle> {
        if (candles.isEmpty()) return emptyList()
        val n = candles.size
        val closes = DoubleArray(n) { candles[it].close }
        val highs = DoubleArray(n) { candles[it].high }
        val lows = DoubleArray(n) { candles[it].low }
        val vols = DoubleArray(n) { candles[it].volume }

        val fast = ewmSpan(closes, fastMa)
        val slow = ewmSpan(closes, slowMa)

        val gain = DoubleArray(n)
        val loss = DoubleArray(n)
        for (i in 1 until n) {
            val d = closes[i] - closes[i - 1]
            gain[i] = if (d > 0) d else 0.0
            loss[i] = if (d < 0) -d else 0.0
        }
        val avgGain = ewmAlpha(gain, 1.0 / rsiPeriod, rsiPeriod)
        val avgLoss = ewmAlpha(loss, 1.0 / rsiPeriod, rsiPeriod)
        val rsi = Array<Double?>(n) { i ->
            val g = avgGain[i]
            val l = avgLoss[i]
            when {
                g == null || l == null -> null
                l == 0.0 && g > 0.0 -> 100.0
                g == 0.0 && l > 0.0 -> 0.0
                l == 0.0 -> null
                else -> 100.0 - 100.0 / (1.0 + g / l)
            }
        }

        val tr = DoubleArray(n)
        val plusDm = DoubleArray(n)
        val minusDm = DoubleArray(n)
        tr[0] = highs[0] - lows[0]
        for (i in 1 until n) {
            val pc = closes[i - 1]
            tr[i] = max(highs[i] - lows[i], max(abs(highs[i] - pc), abs(lows[i] - pc)))
            val upMove = highs[i] - highs[i - 1]
            val downMove = -(lows[i] - lows[i - 1])
            plusDm[i] = if (upMove > downMove && upMove > 0.0) upMove else 0.0
            minusDm[i] = if (downMove > upMove && downMove > 0.0) downMove else 0.0
        }

        val atr = ewmAlpha(tr, 1.0 / atrPeriod, atrPeriod)
        val smoothPlusDm = ewmAlpha(plusDm, 1.0 / atrPeriod, atrPeriod)
        val smoothMinusDm = ewmAlpha(minusDm, 1.0 / atrPeriod, atrPeriod)

        val plusDi = Array<Double?>(n) { i ->
            val a = atr[i]; val p = smoothPlusDm[i]
            if (a != null && p != null && a > 0.0) 100.0 * p / a else null
        }
        val minusDi = Array<Double?>(n) { i ->
            val a = atr[i]; val m = smoothMinusDm[i]
            if (a != null && m != null && a > 0.0) 100.0 * m / a else null
        }
        val dx = DoubleArray(n) { Double.NaN }
        for (i in 0 until n) {
            val p = plusDi[i]; val m = minusDi[i]
            if (p != null && m != null && (p + m) > 0.0) {
                dx[i] = 100.0 * abs(p - m) / (p + m)
            }
        }
        val adx = ewmAlphaSkipNaN(dx, 1.0 / atrPeriod, atrPeriod)
        val volAvg = rollingMean(vols, volPeriod)
        val bbMid = rollingMean(closes, bbPeriod)
        val bbStd = rollingStdDdof0(closes, bbPeriod)
        val (vwapArr, vwapStdArr) = rollingSessionVwap(candles)

        return List(n) { i ->
            val mid = bbMid[i]; val std = bbStd[i]
            AnalyzedCandle(
                candle = candles[i],
                fastEma = fast[i],
                slowEma = slow[i],
                rsi = rsi[i],
                volumeAvg = volAvg[i],
                atr = atr[i],
                atrPct = atr[i]?.let { if (closes[i] > 0.0) it / closes[i] else null },
                plusDi = plusDi[i],
                minusDi = minusDi[i],
                adx = adx[i],
                bbMid = mid,
                bbUpper = if (mid != null && std != null) mid + 2.0 * std else null,
                bbLower = if (mid != null && std != null) mid - 2.0 * std else null,
                vwap = vwapArr[i],
                vwapStd = vwapStdArr[i]
            )
        }
    }

    fun analyzeTrend(candles: List<Candle>, trendEmaPeriod: Int = 50): List<TrendCandle> {
        if (candles.isEmpty()) return emptyList()
        val closes = DoubleArray(candles.size) { candles[it].close }
        val ema = ewmSpan(closes, trendEmaPeriod)
        return List(candles.size) { i ->
            val cur = ema[i]
            val prev = if (i >= 3) ema[i - 3] else null
            TrendCandle(
                candle = candles[i],
                trendEma = cur,
                slope = if (cur != null && prev != null) cur - prev else null
            )
        }
    }

    fun resample(candles1m: List<Candle>, intervalMinutes: Int): List<Candle> {
        if (intervalMinutes <= 1 || candles1m.isEmpty()) return candles1m
        val bucketMs = intervalMinutes * 60_000L
        return candles1m
            .groupBy { it.openTimeMs / bucketMs }
            .toSortedMap()
            .values
            .map { group ->
                Candle(
                    openTimeMs = group.first().openTimeMs,
                    open = group.first().open,
                    high = group.maxOf { it.high },
                    low = group.minOf { it.low },
                    close = group.last().close,
                    volume = group.sumOf { it.volume },
                    closeTimeMs = group.last().closeTimeMs
                )
            }
    }

    private fun ewmSpan(values: DoubleArray, span: Int): Array<Double?> {
        val alpha = 2.0 / (span + 1.0)
        val out = Array<Double?>(values.size) { null }
        var acc = values[0]
        out[0] = acc
        for (i in 1 until values.size) {
            acc = alpha * values[i] + (1.0 - alpha) * acc
            out[i] = acc
        }
        return out
    }

    private fun ewmAlpha(values: DoubleArray, alpha: Double, minPeriods: Int): Array<Double?> {
        val out = Array<Double?>(values.size) { null }
        var acc = values[0]
        if (minPeriods <= 1) out[0] = acc
        for (i in 1 until values.size) {
            acc = alpha * values[i] + (1.0 - alpha) * acc
            if (i + 1 >= minPeriods) out[i] = acc
        }
        return out
    }

    private fun ewmAlphaSkipNaN(values: DoubleArray, alpha: Double, minPeriods: Int): Array<Double?> {
        val out = Array<Double?>(values.size) { null }
        var started = false
        var acc = 0.0
        var count = 0
        for (i in values.indices) {
            val v = values[i]
            if (v.isNaN()) continue
            count++
            acc = if (!started) { started = true; v } else alpha * v + (1.0 - alpha) * acc
            if (count >= minPeriods) out[i] = acc
        }
        return out
    }

    private fun rollingMean(values: DoubleArray, window: Int): Array<Double?> {
        val out = Array<Double?>(values.size) { null }
        var sum = 0.0
        for (i in values.indices) {
            sum += values[i]
            if (i >= window) sum -= values[i - window]
            if (i + 1 >= window) out[i] = sum / window
        }
        return out
    }

    private fun rollingStdDdof0(values: DoubleArray, window: Int): Array<Double?> {
        val out = Array<Double?>(values.size) { null }
        for (i in (window - 1) until values.size) {
            var sum = 0.0
            for (j in (i - window + 1)..i) sum += values[j]
            val mean = sum / window
            var sq = 0.0
            for (j in (i - window + 1)..i) {
                val d = values[j] - mean
                sq += d * d
            }
            out[i] = sqrt(sq / window)
        }
        return out
    }

    private fun rollingSessionVwap(candles: List<Candle>): Pair<Array<Double?>, Array<Double?>> {
        val n = candles.size
        val vwap = Array<Double?>(n) { null }
        val vwapStd = Array<Double?>(n) { null }
        var dayBucket = -1L
        var cumPv = 0.0
        var cumPv2 = 0.0
        var cumVol = 0.0
        for (i in 0 until n) {
            val c = candles[i]
            val day = c.openTimeMs / 86_400_000L
            if (day != dayBucket) {
                dayBucket = day
                cumPv = 0.0
                cumPv2 = 0.0
                cumVol = 0.0
            }
            val typical = (c.high + c.low + c.close) / 3.0
            val v = c.volume.coerceAtLeast(0.0)
            if (v > 0.0) {
                cumPv += typical * v
                cumPv2 += typical * typical * v
                cumVol += v
            }
            if (cumVol > 0.0) {
                val mean = cumPv / cumVol
                val variance = (cumPv2 / cumVol - mean * mean).coerceAtLeast(0.0)
                vwap[i] = mean
                vwapStd[i] = sqrt(variance)
            }
        }
        return vwap to vwapStd
    }
}

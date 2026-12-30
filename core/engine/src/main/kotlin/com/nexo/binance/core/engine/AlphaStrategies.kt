package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TimeframeProfile
import com.nexo.binance.core.model.TrendCandle
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Session Opening Range Breakout & Asia Box Liquidity-Raid strategy:
 * - Builds the Asia session High/Low range (00:00–06:30 UTC).
 * - In London/NY expansion windows (06:30–17:00 UTC): trades high-volume range breakouts
 *   when the box isn't already over-extended and close location confirms acceptance.
 * - Inside Asia / early London open (02:00–10:00 UTC): fades stop-hunt wick sweeps back
 *   inside the Asia box when price rejects back inside range.
 */
class SessionOrbStrategy : TradingStrategy {
    override val id: StrategyId = StrategyId.SESSION_ORB

    override fun generateSignal(
        signal: List<AnalyzedCandle>,
        trend: List<TrendCandle>?,
        profile: TimeframeProfile,
        config: BotConfig
    ): PositionSide? {
        if (profile.intervalMinutes >= 240 || signal.size < 20) return null
        val cur = signal.last()
        val prev = signal[signal.lastIndex - 1]
        val atrPct = cur.atrPct ?: return null
        val curPrice = cur.candle.close
        if (curPrice <= 0.0 || atrPct <= 0.0) return null

        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.timeInMillis = cur.candle.openTimeMs
        val curDay = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
        val curMinUtc = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        if (curMinUtc < 120) return null // Need initial Asia candles first

        val asiaBars = signal.dropLast(1).filter { ac ->
            cal.timeInMillis = ac.candle.openTimeMs
            val day = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
            val minUtc = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            day == curDay && minUtc in 0 until 390
        }
        val minBoxBars = if (profile.intervalMinutes <= 15) 6 else 4
        if (asiaBars.size < minBoxBars) return null

        val boxHigh = asiaBars.maxOf { it.candle.high }
        val boxLow = asiaBars.minOf { it.candle.low }
        if (boxLow <= 0.0 || boxHigh <= boxLow) return null
        val boxWidthPct = (boxHigh - boxLow) / boxLow
        if (boxWidthPct < atrPct * 1.4 || boxWidthPct > 0.045) return null

        val volAvg = cur.volumeAvg ?: signal.takeLast(20).map { it.candle.volume }.average()
        val closeLoc = closeLocationRatio(cur.candle)
        val (trendSide, slopeOk) = hasAlignedSlope(trend)

        // 1) London / NY Opening Range Breakout (06:30 – 17:00 UTC)
        if (curMinUtc in 390..1020) {
            val volOk = volAvg > 0.0 && cur.candle.volume >= volAvg * 1.15
            val longBreak = volOk &&
                cur.candle.close > boxHigh &&
                prev.candle.close <= boxHigh * 1.0015 &&
                closeLoc >= 0.58 &&
                (trendSide == null || !slopeOk || trendSide == PositionSide.LONG)
            if (longBreak) return PositionSide.LONG

            val shortBreak = volOk &&
                cur.candle.close < boxLow &&
                prev.candle.close >= boxLow * 0.9985 &&
                closeLoc <= 0.42 &&
                (trendSide == null || !slopeOk || trendSide == PositionSide.SHORT)
            if (shortBreak) return PositionSide.SHORT
        }

        // 2) Asia / Early-London Liquidity Raid Reversal (02:00 – 10:00 UTC)
        if (curMinUtc in 120..600) {
            val rsi = cur.rsi
            val body = abs(cur.candle.close - cur.candle.open)
            val upperWick = cur.candle.high - maxOf(cur.candle.open, cur.candle.close)
            val lowerWick = minOf(cur.candle.open, cur.candle.close) - cur.candle.low
            val raidHigh = cur.candle.high > boxHigh &&
                cur.candle.close < boxHigh &&
                (upperWick >= body * 0.60 || closeLoc <= 0.40) &&
                (rsi == null || rsi >= 55.0)
            if (raidHigh) return PositionSide.SHORT

            val raidLow = cur.candle.low < boxLow &&
                cur.candle.close > boxLow &&
                (lowerWick >= body * 0.60 || closeLoc >= 0.60) &&
                (rsi == null || rsi <= 45.0)
            if (raidLow) return PositionSide.LONG
        }
        return null
    }

    override fun exitPlan(
        last: AnalyzedCandle,
        profile: TimeframeProfile,
        config: BotConfig
    ): ExitPlan? = SizingUtils.buildExitPlan(
        last.atrPct,
        config.slAtrOverride ?: maxOf(1.6, profile.slAtr * 0.90),
        config.rrOverride ?: maxOf(1.4, profile.rr * 1.10),
        config,
        last.adx,
        strategy = id
    )
}

/**
 * Relative-value residual Pair Spread Mean-Reversion vs BTC:
 * Models cumulative beta-adjusted log-return residuals against BTC over 24–36 aligned candles.
 * When |Z-score| >= 2.0 while BTC isn't ripping/crashing violently against the trade and alt
 * candle shows initial stabilization, enters to capture spread convergence back toward equilibrium.
 */
class PairSpreadStrategy : TradingStrategy {
    override val id: StrategyId = StrategyId.PAIR_SPREAD

    override fun generateSignal(
        signal: List<AnalyzedCandle>,
        trend: List<TrendCandle>?,
        profile: TimeframeProfile,
        config: BotConfig
    ): PositionSide? = null // Requires aligned BTC frame via generateCrossSignal()

    override fun exitPlan(
        last: AnalyzedCandle,
        profile: TimeframeProfile,
        config: BotConfig
    ): ExitPlan? = SizingUtils.buildExitPlan(
        last.atrPct,
        config.slAtrOverride ?: maxOf(1.4, profile.slAtr * 0.85),
        config.rrOverride ?: maxOf(1.25, profile.rr * 0.90),
        config,
        last.adx,
        strategy = id
    )

    companion object {
        fun generateCrossSignal(
            symbol: String,
            signal: List<AnalyzedCandle>,
            btcSignal: List<AnalyzedCandle>?,
            betaVsBtc: Double,
            trend: List<TrendCandle>?,
            profile: TimeframeProfile,
            config: BotConfig
        ): PositionSide? {
            if (symbol.equals("BTCUSDT", ignoreCase = true)) return null
            if (btcSignal == null || signal.size < 28 || btcSignal.size < 28) return null

            val btcByTs = btcSignal.takeLast(64).associateBy { it.candle.openTimeMs }
            val pairs = signal.takeLast(44).mapNotNull { alt ->
                btcByTs[alt.candle.openTimeMs]?.let { btc -> alt to btc }
            }
            if (pairs.size < 26) return null

            val beta = if (betaVsBtc.isNaN() || betaVsBtc <= 0.0) 1.0 else betaVsBtc.coerceIn(0.35, 2.8)
            val residuals = ArrayList<Double>(pairs.size - 1)
            var cum = 0.0
            for (i in 1 until pairs.size) {
                val (altPrev, btcPrev) = pairs[i - 1]
                val (altCur, btcCur) = pairs[i]
                if (altPrev.candle.close <= 0.0 || altCur.candle.close <= 0.0 ||
                    btcPrev.candle.close <= 0.0 || btcCur.candle.close <= 0.0
                ) continue
                val altRet = ln(altCur.candle.close / altPrev.candle.close)
                val btcRet = ln(btcCur.candle.close / btcPrev.candle.close)
                cum += (altRet - beta * btcRet)
                residuals += cum
            }
            if (residuals.size < 22) return null

            val mean = residuals.average()
            val variance = residuals.sumOf { (it - mean) * (it - mean) } / residuals.size
            val sd = sqrt(variance)
            if (sd < 1e-6) return null
            val z = (residuals.last() - mean) / sd
            if (abs(z) < 2.0) return null

            val altLast = pairs.last().first
            val btcLast = pairs.last().second
            val btcThreeBack = pairs.getOrNull(pairs.size - 4)?.second ?: return null
            if (btcThreeBack.candle.close <= 0.0) return null
            val btcMove3 = (btcLast.candle.close - btcThreeBack.candle.close) / btcThreeBack.candle.close
            val btcShockFloor = maxOf(0.008, (btcLast.atrPct ?: 0.004) * 2.2)

            val closeLoc = closeLocationRatio(altLast.candle)
            val volAvg = altLast.volumeAvg ?: pairs.map { it.first.candle.volume }.average()
            if (config.strictEntryFiltersEnabled && volAvg > 0.0 && altLast.candle.volume < volAvg * 0.70) {
                return null
            }

            // Avoid fading high-ADX runaway breakouts unless wick/close shows stabilization
            val adx = altLast.adx ?: 16.0
            if (adx > 34.0 && abs(z) < 2.4) return null

            val (trendSide, slopeOk) = hasAlignedSlope(trend)
            if (z <= -2.0 && btcMove3 > -btcShockFloor && closeLoc >= 0.35) {
                if (config.strictEntryFiltersEnabled && slopeOk && trendSide == PositionSide.SHORT && adx >= 26.0) {
                    return null
                }
                return PositionSide.LONG
            }
            if (z >= 2.0 && btcMove3 < btcShockFloor && closeLoc <= 0.65) {
                if (config.strictEntryFiltersEnabled && slopeOk && trendSide == PositionSide.LONG && adx >= 26.0) {
                    return null
                }
                return PositionSide.SHORT
            }
            return null
        }
    }
}

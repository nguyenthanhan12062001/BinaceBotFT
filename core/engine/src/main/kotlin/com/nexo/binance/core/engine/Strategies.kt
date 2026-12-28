package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TimeframeProfile
import com.nexo.binance.core.model.TrendCandle
import kotlin.math.abs

interface TradingStrategy {
    val id: StrategyId
    fun generateSignal(
        signal: List<AnalyzedCandle>,
        trend: List<TrendCandle>?,
        profile: TimeframeProfile,
        config: BotConfig
    ): PositionSide?

    fun exitPlan(
        last: AnalyzedCandle,
        profile: TimeframeProfile,
        config: BotConfig
    ): ExitPlan?
}

class TrendStrategy : TradingStrategy {
    override val id: StrategyId = StrategyId.TREND

    override fun generateSignal(
        signal: List<AnalyzedCandle>,
        trend: List<TrendCandle>?,
        profile: TimeframeProfile,
        config: BotConfig
    ): PositionSide? {
        if (signal.size < 2) return null
        val prev = signal[signal.lastIndex - 1]
        val cur = signal.last()

        val prevFast = prev.fastEma ?: return null
        val prevSlow = prev.slowEma ?: return null
        val curFast = cur.fastEma ?: return null
        val curSlow = cur.slowEma ?: return null
        val rsi = cur.rsi ?: return null

        val crossUp = prevFast <= prevSlow && curFast > curSlow
        val crossDown = prevFast >= prevSlow && curFast < curSlow
        if (!crossUp && !crossDown) return null

        val volAvg = cur.volumeAvg
        if (volAvg != null && cur.candle.volume < volAvg * profile.volumeMult) return null

        val atrPct = cur.atrPct
        val scale = profile.atrScale
        if (atrPct != null && (atrPct < config.minAtrPctBase * scale || atrPct > config.maxAtrPctBase * scale)) {
            return null
        }

        val adx = cur.adx
        val plusDi = cur.plusDi
        val minusDi = cur.minusDi
        if (adx != null) {
            if (adx < profile.minAdx) return null
            if (plusDi == null || minusDi == null) return null
        }

        var trendSide: PositionSide? = null
        if (!trend.isNullOrEmpty()) {
            val t = trend.last()
            val ema = t.trendEma ?: return null
            trendSide = if (t.candle.close > ema) PositionSide.LONG else PositionSide.SHORT
            val slope = t.slope
            if (slope != null) {
                val slopePct = abs(slope) / t.candle.close
                if (slopePct < 0.00002 || (slope > 0.0) != (trendSide == PositionSide.LONG)) {
                    return null
                }
            }
        }

        val close = cur.candle.close
        val longOk = crossUp && close >= curFast && rsi in 52.0..68.0 &&
            (trendSide == null || trendSide == PositionSide.LONG) &&
            (plusDi == null || minusDi == null || plusDi > minusDi)
        if (longOk) return PositionSide.LONG

        val shortOk = crossDown && close <= curFast && rsi in 32.0..48.0 &&
            (trendSide == null || trendSide == PositionSide.SHORT) &&
            (plusDi == null || minusDi == null || minusDi > plusDi)
        if (shortOk) return PositionSide.SHORT

        return null
    }

    override fun exitPlan(
        last: AnalyzedCandle,
        profile: TimeframeProfile,
        config: BotConfig
    ): ExitPlan? = SizingUtils.buildExitPlan(last.atrPct, profile.slAtr, profile.rr, config)
}

class MeanReversionStrategy : TradingStrategy {
    override val id: StrategyId = StrategyId.MEAN_REVERSION

    override fun generateSignal(
        signal: List<AnalyzedCandle>,
        trend: List<TrendCandle>?,
        profile: TimeframeProfile,
        config: BotConfig
    ): PositionSide? {
        if (signal.size < 25) return null
        val prev = signal[signal.lastIndex - 1]
        val cur = signal.last()
        val lower = cur.bbLower ?: return null
        val upper = cur.bbUpper ?: return null
        val adx = cur.adx
        if (adx != null && adx >= profile.mrMaxAdx) return null

        val prevClose = prev.candle.close
        val curClose = cur.candle.close
        if (prevClose < lower && curClose > lower && curClose > prevClose) return PositionSide.LONG
        if (prevClose > upper && curClose < upper && curClose < prevClose) return PositionSide.SHORT
        return null
    }

    override fun exitPlan(
        last: AnalyzedCandle,
        profile: TimeframeProfile,
        config: BotConfig
    ): ExitPlan? = SizingUtils.buildExitPlan(last.atrPct, 2.0, 1.5, config)
}

class MomentumStrategy : TradingStrategy {
    override val id: StrategyId = StrategyId.MOMENTUM

    override fun generateSignal(
        signal: List<AnalyzedCandle>,
        trend: List<TrendCandle>?,
        profile: TimeframeProfile,
        config: BotConfig
    ): PositionSide? {
        if (signal.size < 22) return null
        val cur = signal.last()
        val prev = signal[signal.lastIndex - 1]
        val window = signal.subList(signal.size - 21, signal.size - 1)
        val high = window.maxOf { it.candle.high }
        val low = window.minOf { it.candle.low }
        val volAvg = window.map { it.candle.volume }.average()
        if (volAvg <= 0.0 || cur.candle.volume < volAvg * 1.2) return null

        var trendSide: PositionSide? = null
        if (!trend.isNullOrEmpty()) {
            val t = trend.last()
            val ema = t.trendEma
            if (ema != null) {
                trendSide = if (t.candle.close > ema) PositionSide.LONG else PositionSide.SHORT
            }
        }

        if (cur.candle.close > high && cur.candle.close > prev.candle.close &&
            (trendSide == null || trendSide == PositionSide.LONG)
        ) return PositionSide.LONG

        if (cur.candle.close < low && cur.candle.close < prev.candle.close &&
            (trendSide == null || trendSide == PositionSide.SHORT)
        ) return PositionSide.SHORT

        return null
    }

    override fun exitPlan(
        last: AnalyzedCandle,
        profile: TimeframeProfile,
        config: BotConfig
    ): ExitPlan? = SizingUtils.buildExitPlan(last.atrPct, 2.5, 2.0, config)
}

object StrategyRegistry {
    private val orderedAll: List<TradingStrategy> = listOf(
        TrendStrategy(),
        MomentumStrategy(),
        MeanReversionStrategy()
    )

    fun all(): List<TradingStrategy> = orderedAll

    fun build(active: Set<StrategyId>): List<TradingStrategy> =
        orderedAll.filter { it.id in active }
}

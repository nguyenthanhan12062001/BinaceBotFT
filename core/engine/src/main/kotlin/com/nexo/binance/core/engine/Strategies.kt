package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TimeframeProfile
import com.nexo.binance.core.model.TrendCandle
import kotlin.math.abs

internal fun closeLocationRatio(candle: Candle): Double {
    val range = candle.high - candle.low
    if (range <= 0.0) return 0.5
    return ((candle.close - candle.low) / range).coerceIn(0.0, 1.0)
}

internal fun bodyRatio(candle: Candle): Double {
    val range = candle.high - candle.low
    if (range <= 0.0) return 0.0
    return (abs(candle.close - candle.open) / range).coerceIn(0.0, 1.0)
}

internal fun bbWidth(ac: AnalyzedCandle): Double? {
    val mid = ac.bbMid ?: return null
    val upper = ac.bbUpper ?: return null
    val lower = ac.bbLower ?: return null
    return if (mid > 0.0) (upper - lower) / mid else null
}

internal fun hasAlignedSlope(trend: List<TrendCandle>?, minSlopePct: Double = 0.00002): Pair<PositionSide?, Boolean> {
    if (trend.isNullOrEmpty()) return null to true
    val t = trend.last()
    val ema = t.trendEma ?: return null to false
    val side = if (t.candle.close > ema) PositionSide.LONG else PositionSide.SHORT
    val slope = t.slope ?: return side to true
    val slopePct = abs(slope) / t.candle.close
    val aligned = slopePct >= minSlopePct && (slope > 0.0) == (side == PositionSide.LONG)
    return side to aligned
}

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

        val isHyperScalp = config.activeScenarioPreset == com.nexo.binance.core.model.BotScenarioPreset.HYPER_SCALP
        val crossUp = prevFast <= prevSlow && curFast > curSlow
        val crossDown = prevFast >= prevSlow && curFast < curSlow
        val pullbackLong = config.trendPullbackEnabled &&
            curFast > curSlow &&
            prev.candle.low <= prevFast &&
            cur.candle.close > curFast &&
            cur.candle.close > prev.candle.close &&
            (!config.antiCrowdMode || closeLocationRatio(cur.candle) >= 0.55)
        val pullbackShort = config.trendPullbackEnabled &&
            curFast < curSlow &&
            prev.candle.high >= prevFast &&
            cur.candle.close < curFast &&
            cur.candle.close < prev.candle.close &&
            (!config.antiCrowdMode || closeLocationRatio(cur.candle) <= 0.45)
        val scalpContLong = isHyperScalp &&
            curFast > curSlow &&
            cur.candle.close > curFast &&
            cur.candle.close > prev.candle.high
        val scalpContShort = isHyperScalp &&
            curFast < curSlow &&
            cur.candle.close < curFast &&
            cur.candle.close < prev.candle.low
        val bosRetestLong = if (signal.size >= 14 && curFast > curSlow) {
            val recentLookback = signal.subList(signal.lastIndex - 3, signal.lastIndex)
            val prePriorHigh = signal.subList(signal.lastIndex - 13, signal.lastIndex - 3).maxOf { it.candle.high }
            val hadBreakout = recentLookback.any { it.candle.close > prePriorHigh }
            val zoneHigh = maxOf(curFast, prePriorHigh)
            val zoneLow = minOf(curFast, prePriorHigh)
            hadBreakout && cur.candle.low <= zoneHigh && cur.candle.close >= zoneLow * 0.998 &&
                cur.candle.close > cur.candle.open && cur.candle.close > prev.candle.close &&
                (!config.antiCrowdMode || closeLocationRatio(cur.candle) >= 0.55)
        } else false
        val bosRetestShort = if (signal.size >= 14 && curFast < curSlow) {
            val recentLookback = signal.subList(signal.lastIndex - 3, signal.lastIndex)
            val prePriorLow = signal.subList(signal.lastIndex - 13, signal.lastIndex - 3).minOf { it.candle.low }
            val hadBreakout = recentLookback.any { it.candle.close < prePriorLow }
            val zoneLow = minOf(curFast, prePriorLow)
            val zoneHigh = maxOf(curFast, prePriorLow)
            hadBreakout && cur.candle.high >= zoneLow && cur.candle.close <= zoneHigh * 1.002 &&
                cur.candle.close < cur.candle.open && cur.candle.close < prev.candle.close &&
                (!config.antiCrowdMode || closeLocationRatio(cur.candle) <= 0.45)
        } else false
        val triggerLong = crossUp || pullbackLong || scalpContLong || bosRetestLong
        val triggerShort = crossDown || pullbackShort || scalpContShort || bosRetestShort
        if (!triggerLong && !triggerShort) return null

        if (config.strictEntryFiltersEnabled && bodyRatio(cur.candle) < 0.35) return null

        val fastNonStrict = !config.strictEntryFiltersEnabled && profile.intervalMinutes <= 5
        val volMult = when {
            isHyperScalp -> profile.volumeMult * 0.55
            fastNonStrict -> profile.volumeMult * 0.80
            else -> profile.volumeMult
        }
        val volAvg = cur.volumeAvg
        if (volAvg != null && cur.candle.volume < volAvg * volMult) return null

        val atrPct = cur.atrPct
        val scale = profile.atrScale
        if (atrPct != null && (atrPct < config.minAtrPctBase * scale || atrPct > config.maxAtrPctBase * scale)) {
            return null
        }

        val minAdxFloor = when {
            isHyperScalp -> profile.minAdx * 0.55
            fastNonStrict -> profile.minAdx * 0.75
            else -> profile.minAdx
        }
        val adx = cur.adx
        val plusDi = cur.plusDi
        val minusDi = cur.minusDi
        if (adx != null) {
            if (adx < minAdxFloor) return null
            if (plusDi == null || minusDi == null) return null
        }

        val (trendSide, slopeOk) = hasAlignedSlope(trend)
        val enforceSlope = config.strictEntryFiltersEnabled || profile.intervalMinutes > 1
        if (enforceSlope && !trend.isNullOrEmpty() && (trendSide == null || !slopeOk)) return null

        val rsiLongRange = when {
            config.strictEntryFiltersEnabled -> 52.0..68.0
            isHyperScalp -> 42.0..78.0
            else -> 46.0..74.0
        }
        val rsiShortRange = when {
            config.strictEntryFiltersEnabled -> 32.0..48.0
            isHyperScalp -> 22.0..58.0
            else -> 26.0..54.0
        }
        val close = cur.candle.close
        val longOk = triggerLong && close >= curFast && rsi in rsiLongRange &&
            (trendSide == null || trendSide == PositionSide.LONG) &&
            (plusDi == null || minusDi == null || plusDi > minusDi)
        if (longOk) return PositionSide.LONG

        val shortOk = triggerShort && close <= curFast && rsi in rsiShortRange &&
            (trendSide == null || trendSide == PositionSide.SHORT) &&
            (plusDi == null || minusDi == null || minusDi > plusDi)
        if (shortOk) return PositionSide.SHORT

        return null
    }

    override fun exitPlan(
        last: AnalyzedCandle,
        profile: TimeframeProfile,
        config: BotConfig
    ): ExitPlan? = SizingUtils.buildExitPlan(
        last.atrPct,
        config.slAtrOverride ?: profile.slAtr,
        config.rrOverride ?: profile.rr,
        config
    )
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
        val isHyperScalp = config.activeScenarioPreset == com.nexo.binance.core.model.BotScenarioPreset.HYPER_SCALP
        val adxLimit = when {
            config.strictEntryFiltersEnabled -> profile.mrMaxAdx
            isHyperScalp -> profile.mrMaxAdx + 6.0
            else -> profile.mrMaxAdx + 3.0
        }
        val adx = cur.adx
        if (adx != null && adx >= adxLimit) return null

        val lowVolQuiet = isLowVolatilityQuiet(signal, cur, profile, config)
        val prevClose = prev.candle.close
        val curClose = cur.candle.close
        val allowWickTouch = !config.strictEntryFiltersEnabled || lowVolQuiet
        val mid = cur.bbMid ?: ((upper + lower) * 0.5)
        val lowerTouchLevel = if (isHyperScalp) lower + (mid - lower) * 0.15 else lower
        val upperTouchLevel = if (isHyperScalp) upper - (upper - mid) * 0.15 else upper
        val wickTouchLong = allowWickTouch &&
            prev.candle.low <= lowerTouchLevel && curClose > lower && curClose > cur.candle.open && curClose > prevClose
        val wickTouchShort = allowWickTouch &&
            prev.candle.high >= upperTouchLevel && curClose < upper && curClose < cur.candle.open && curClose < prevClose
        val rawSide = when {
            (prevClose < lower && curClose > lower && curClose > prevClose) || wickTouchLong -> PositionSide.LONG
            (prevClose > upper && curClose < upper && curClose < prevClose) || wickTouchShort -> PositionSide.SHORT
            else -> return null
        }

        if (config.strictEntryFiltersEnabled) {
            val rsiLongCap = if (lowVolQuiet) 38.0 else 35.0
            val rsiShortFloor = if (lowVolQuiet) 62.0 else 65.0
            val prevRsi = prev.rsi
            val curRsi = cur.rsi
            val rsiOk = if (rawSide == PositionSide.LONG) {
                (prevRsi != null && prevRsi <= rsiLongCap) || (curRsi != null && curRsi <= rsiLongCap)
            } else {
                (prevRsi != null && prevRsi >= rsiShortFloor) || (curRsi != null && curRsi >= rsiShortFloor)
            }
            if ((prevRsi != null || curRsi != null) && !rsiOk) return null

            // Require minimum reversal volume so mean-reversion doesn't catch weak dead-cat bounces.
            val volAvg = cur.volumeAvg
            val minVol = if (lowVolQuiet) 0.80 else 0.90
            if (volAvg != null && volAvg > 0.0 && cur.candle.volume < volAvg * minVol) return null

            // Avoid fading fresh Bollinger Band expansions (early breakout into strong trend).
            val curW = bbWidth(cur)
            val prevW = if (signal.size >= 4) bbWidth(signal[signal.lastIndex - 3]) else null
            if (curW != null && prevW != null && prevW > 0.0 && curW > prevW * 1.15) return null
        }

        if (config.antiCrowdMode && !trend.isNullOrEmpty()) {
            val (trendSide, slopeOk) = hasAlignedSlope(trend)
            if (trendSide != null && slopeOk && rawSide != trendSide) return null
        }

        return rawSide
    }

    private fun isLowVolatilityQuiet(
        signal: List<AnalyzedCandle>,
        cur: AnalyzedCandle,
        profile: TimeframeProfile,
        config: BotConfig
    ): Boolean {
        val atrPct = cur.atrPct ?: return false
        val adx = cur.adx ?: 15.0
        if (adx >= 21.0) return false
        val atrHist = signal.takeLast(80).mapNotNull { it.atrPct }
        val atrRank = if (atrHist.size >= 20) {
            atrHist.count { it <= atrPct }.toDouble() / atrHist.size.toDouble()
        } else 1.0
        return atrRank <= 0.30 || atrPct <= config.minAtrPctBase * profile.atrScale * 2.0
    }

    override fun exitPlan(
        last: AnalyzedCandle,
        profile: TimeframeProfile,
        config: BotConfig
    ): ExitPlan? = SizingUtils.buildExitPlan(
        last.atrPct,
        config.slAtrOverride ?: maxOf(1.4, profile.slAtr * 0.78),
        config.rrOverride ?: maxOf(1.2, profile.rr * 0.85),
        config
    )
}

class MomentumStrategy : TradingStrategy {
    override val id: StrategyId = StrategyId.MOMENTUM

    override fun generateSignal(
        signal: List<AnalyzedCandle>,
        trend: List<TrendCandle>?,
        profile: TimeframeProfile,
        config: BotConfig
    ): PositionSide? {
        val isHyperScalp = config.activeScenarioPreset == com.nexo.binance.core.model.BotScenarioPreset.HYPER_SCALP
        val lookbackBars = when {
            isHyperScalp -> 6
            !config.strictEntryFiltersEnabled && profile.intervalMinutes <= 5 -> 10
            else -> 20
        }
        if (signal.size < lookbackBars + 2) return null
        val cur = signal.last()
        val prev = signal[signal.lastIndex - 1]
        val window = signal.subList(signal.size - lookbackBars - 1, signal.size - 1)
        val high = window.maxOf { it.candle.high }
        val low = window.minOf { it.candle.low }
        val volAvg = window.map { it.candle.volume }.average()
        val minVolMult = when {
            config.strictEntryFiltersEnabled -> 1.2
            isHyperScalp -> 0.80
            else -> 1.05
        }
        if (volAvg <= 0.0 || cur.candle.volume < volAvg * minVolMult) return null

        val (trendSide, slopeOk) = hasAlignedSlope(trend)
        if (config.strictEntryFiltersEnabled) {
            val atrPct = cur.atrPct
            val scale = profile.atrScale
            if (atrPct != null && (atrPct < config.minAtrPctBase * scale || atrPct > config.maxAtrPctBase * scale)) {
                return null
            }
            val adx = cur.adx
            if (adx != null && adx < profile.minAdx) return null
            if (!trend.isNullOrEmpty() && (trendSide == null || !slopeOk)) return null
        }

        val closeRatio = closeLocationRatio(cur.candle)
        val rsi = cur.rsi

        val longBreak = cur.candle.close > high && cur.candle.close > prev.candle.close &&
            (trendSide == null || trendSide == PositionSide.LONG)
        if (longBreak) {
            if (config.strictEntryFiltersEnabled) {
                if (closeRatio < 0.65) return null
                if (rsi != null && rsi > 75.0) return null
            }
            return PositionSide.LONG
        }

        val shortBreak = cur.candle.close < low && cur.candle.close < prev.candle.close &&
            (trendSide == null || trendSide == PositionSide.SHORT)
        if (shortBreak) {
            if (config.strictEntryFiltersEnabled) {
                if (closeRatio > 0.35) return null
                if (rsi != null && rsi < 25.0) return null
            }
            return PositionSide.SHORT
        }

        return null
    }

    override fun exitPlan(
        last: AnalyzedCandle,
        profile: TimeframeProfile,
        config: BotConfig
    ): ExitPlan? = SizingUtils.buildExitPlan(
        last.atrPct,
        config.slAtrOverride ?: maxOf(1.5, profile.slAtr * 0.90),
        config.rrOverride ?: maxOf(1.2, profile.rr * 1.10),
        config
    )
}

object StrategyRegistry {
    private val orderedAll: List<TradingStrategy> = listOf(
        TrendStrategy(),
        MomentumStrategy(),
        MeanReversionStrategy(),
        SqueezeBreakoutStrategy(),
        LiquiditySweepStrategy(),
        VwapReversionStrategy(),
        VolatilitySpikeStrategy()
    )

    fun all(): List<TradingStrategy> = orderedAll

    fun build(active: Set<StrategyId>): List<TradingStrategy> =
        orderedAll.filter { it.id in active }
}

package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TimeframeProfile
import com.nexo.binance.core.model.TrendCandle
import kotlin.math.abs
import kotlin.math.max

/**
 * 1) Bollinger Squeeze Breakout: detects compressed volatility followed by expansion + band breakout.
 */
class SqueezeBreakoutStrategy : TradingStrategy {
    override val id: StrategyId = StrategyId.SQUEEZE

    override fun generateSignal(
        signal: List<AnalyzedCandle>,
        trend: List<TrendCandle>?,
        profile: TimeframeProfile,
        config: BotConfig
    ): PositionSide? {
        if (signal.size < 25) return null
        val cur = signal.last()
        val prev = signal[signal.lastIndex - 1]
        val curW = bbWidth(cur) ?: return null
        val prevW = bbWidth(prev) ?: return null
        val curUpper = cur.bbUpper ?: return null
        val curLower = cur.bbLower ?: return null

        val lookback = signal.subList(max(0, signal.size - 21), signal.size - 1)
        val widths = lookback.mapNotNull(::bbWidth)
        if (widths.size < 10) return null
        val minPriorW = widths.min()
        val avgPriorW = widths.average()
        if (avgPriorW <= 0.0) return null

        // Require prior BB compression and fresh expansion on current candle.
        val hadCompression = minPriorW <= avgPriorW * 0.90 || prevW <= avgPriorW * 0.95
        val expanding = curW > prevW * 1.05
        if (!hadCompression || !expanding) return null

        val volAvg = cur.volumeAvg
        if (volAvg != null && volAvg > 0.0 && cur.candle.volume < volAvg * profile.volumeMult) return null

        val atrPct = cur.atrPct
        val scale = profile.atrScale
        if (config.strictEntryFiltersEnabled && atrPct != null &&
            (atrPct < config.minAtrPctBase * scale * 0.85 || atrPct > config.maxAtrPctBase * scale * 1.25)
        ) return null

        val (trendSide, slopeOk) = hasAlignedSlope(trend)
        if (config.strictEntryFiltersEnabled && !trend.isNullOrEmpty() && (trendSide == null || !slopeOk)) return null

        val close = cur.candle.close
        val closeRatio = closeLocationRatio(cur.candle)
        val rsi = cur.rsi

        if (close > curUpper && close > prev.candle.close && (trendSide == null || trendSide == PositionSide.LONG)) {
            if (config.strictEntryFiltersEnabled) {
                if (closeRatio < 0.60) return null
                if (rsi != null && rsi > 76.0) return null
            }
            return PositionSide.LONG
        }
        if (close < curLower && close < prev.candle.close && (trendSide == null || trendSide == PositionSide.SHORT)) {
            if (config.strictEntryFiltersEnabled) {
                if (closeRatio > 0.40) return null
                if (rsi != null && rsi < 24.0) return null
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
        config.slAtrOverride ?: 2.2,
        config.rrOverride ?: 2.2,
        config
    )
}

/**
 * 2) Liquidity Sweep / Stop-Hunt Reversal: catches fakeouts sweeping recent swing highs/lows
 * with immediate wick rejection back inside the range.
 */
class LiquiditySweepStrategy : TradingStrategy {
    override val id: StrategyId = StrategyId.LIQUIDITY_SWEEP

    override fun generateSignal(
        signal: List<AnalyzedCandle>,
        trend: List<TrendCandle>?,
        profile: TimeframeProfile,
        config: BotConfig
    ): PositionSide? {
        if (signal.size < 18) return null
        val cur = signal.last()
        val window = signal.subList(max(0, signal.size - 16), signal.size - 1)
        val swingLow = window.minOf { it.candle.low }
        val swingHigh = window.maxOf { it.candle.high }
        val c = cur.candle
        val body = abs(c.close - c.open)
        val lowerWick = minOf(c.open, c.close) - c.low
        val upperWick = c.high - maxOf(c.open, c.close)

        val volAvg = cur.volumeAvg
        if (volAvg != null && volAvg > 0.0 && c.volume < volAvg * 1.1) return null

        val rsi = cur.rsi
        val closeRatio = closeLocationRatio(c)
        val adx = cur.adx
        val (trendSide, _) = hasAlignedSlope(trend)

        val bullSweep = c.low < swingLow &&
            c.close > swingLow &&
            c.close > c.open &&
            lowerWick > max(body * 0.8, (c.high - c.low) * 0.35)

        if (bullSweep) {
            if (config.strictEntryFiltersEnabled) {
                if (closeRatio < 0.50) return null
                if (rsi != null && rsi > 48.0) return null
                if (adx != null && adx >= 32.0 && trendSide == PositionSide.SHORT) return null
            }
            return PositionSide.LONG
        }

        val bearSweep = c.high > swingHigh &&
            c.close < swingHigh &&
            c.close < c.open &&
            upperWick > max(body * 0.8, (c.high - c.low) * 0.35)

        if (bearSweep) {
            if (config.strictEntryFiltersEnabled) {
                if (closeRatio > 0.50) return null
                if (rsi != null && rsi < 52.0) return null
                if (adx != null && adx >= 32.0 && trendSide == PositionSide.LONG) return null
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
        config.slAtrOverride ?: 1.8,
        config.rrOverride ?: 2.0,
        config
    )
}

/**
 * 3) Session VWAP Reversion: trades overextended deviations away from daily UTC VWAP
 * as price reclaims back toward fair value.
 */
class VwapReversionStrategy : TradingStrategy {
    override val id: StrategyId = StrategyId.VWAP_REVERSION

    override fun generateSignal(
        signal: List<AnalyzedCandle>,
        trend: List<TrendCandle>?,
        profile: TimeframeProfile,
        config: BotConfig
    ): PositionSide? {
        if (signal.size < 15) return null
        val prev = signal[signal.lastIndex - 1]
        val cur = signal.last()
        val vwap = cur.vwap ?: return null
        val vwapStd = cur.vwapStd ?: return null
        val prevVwap = prev.vwap ?: vwap
        val prevStd = prev.vwapStd ?: vwapStd
        if (vwap <= 0.0) return null

        val adx = cur.adx
        if (adx != null && adx >= profile.mrMaxAdx + 3.0) return null

        val denomPrev = max(prevStd, prevVwap * 0.0005)
        val prevZ = (prev.candle.close - prevVwap) / denomPrev
        val c = cur.candle
        val volAvg = cur.volumeAvg
        if (volAvg != null && volAvg > 0.0 && c.volume < volAvg * 0.9) return null

        val rsi = cur.rsi
        val bull = prevZ <= -1.4 && c.close > prev.candle.close && c.close > c.open && c.close < vwap
        if (bull) {
            if (config.strictEntryFiltersEnabled && rsi != null && rsi > 45.0) return null
            return PositionSide.LONG
        }

        val bear = prevZ >= 1.4 && c.close < prev.candle.close && c.close < c.open && c.close > vwap
        if (bear) {
            if (config.strictEntryFiltersEnabled && rsi != null && rsi < 55.0) return null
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
        config.slAtrOverride ?: 1.9,
        config.rrOverride ?: 1.6,
        config
    )
}

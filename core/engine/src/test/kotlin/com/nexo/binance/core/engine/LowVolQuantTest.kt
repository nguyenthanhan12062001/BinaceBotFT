package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TimeframeProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LowVolQuantTest {

    private fun ac(
        idx: Int,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        rsi: Double = 50.0,
        atrPct: Double = 0.0025,
        adx: Double = 16.0,
        vol: Double = 100.0,
        bbWidthHalf: Double = 0.8
    ) = AnalyzedCandle(
        candle = Candle(idx * 900_000L, open, high, low, close, vol, (idx + 1) * 900_000L - 1),
        fastEma = close,
        slowEma = close,
        rsi = rsi,
        volumeAvg = 100.0,
        atr = close * atrPct,
        atrPct = atrPct,
        plusDi = 17.0,
        minusDi = 17.0,
        adx = adx,
        bbMid = close,
        bbUpper = close + bbWidthHalf,
        bbLower = close - bbWidthHalf
    )

    @Test
    fun expectedWorthCostUsesBlendedMakerTpOnlyForReversalStrategiesWhileKeepingLossCostForSl() {
        val cfg = BotConfig(
            entryOrderType = EntryOrderType.LIMIT_MAKER,
            makerTpEnabled = true
        )
        val expectedMr = SizingUtils.expectedWorthCost(cfg, StrategyId.MEAN_REVERSION)
        val lossMr = SizingUtils.lossRoundTripCost(cfg, StrategyId.MEAN_REVERSION)
        val expectedMom = SizingUtils.expectedWorthCost(cfg, StrategyId.MOMENTUM)
        val lossMom = SizingUtils.lossRoundTripCost(cfg, StrategyId.MOMENTUM)

        // Mean Reversion with Maker Entry + Maker TP is cheaper than worst-case SL taker cost
        assertTrue(expectedMr < lossMr)
        // SL sizing still uses conservative lossRoundTripCost
        assertEquals(0, lossMr.compareTo(SizingUtils.effectiveRoundTripCost(cfg, StrategyId.MEAN_REVERSION)))
        // Momentum always expects taker cost
        assertEquals(0, expectedMom.compareTo(lossMom))

        // Low-vol 0.25% SL passes worthTrading for MeanReversion (cost ~0.07% / 0.25% = 0.28? check 0.35% SL -> 0.20)
        val quietPlan = ExitPlan(slPct = 0.0038, tpPct = 0.0065)
        assertTrue(SizingUtils.worthTrading(quietPlan, cfg.copy(signalInterval = "15m", maxCostROverride = 0.22), StrategyId.MEAN_REVERSION))
        assertFalse(SizingUtils.worthTrading(quietPlan, cfg.copy(signalInterval = "15m", maxCostROverride = 0.22), StrategyId.MOMENTUM))
    }

    @Test
    fun meanReversionQuietRegimeAllowsWickTouchAndRsi37UnderStrictFilters() {
        val profile = TimeframeProfile.forInterval("15m")
        val cfg = BotConfig(signalInterval = "15m", strictEntryFiltersEnabled = true, antiCrowdMode = false)
        val base = (0 until 24).map { i ->
            ac(i, 100.0, 100.4, 99.6, 100.0, rsi = 48.0, atrPct = 0.0018, adx = 15.0, bbWidthHalf = 0.5)
        }
        // Wick below lower BB (~99.05) with RSI=37 (quiet market), then bullish reclaim
        val prev = ac(24, 99.4, 99.5, 98.85, 99.25, rsi = 36.8, atrPct = 0.0016, adx = 15.0, bbWidthHalf = 0.5)
        val cur = ac(25, 99.25, 99.7, 99.2, 99.55, rsi = 37.5, atrPct = 0.0016, adx = 15.0, vol = 85.0, bbWidthHalf = 0.5)
        val sig = MeanReversionStrategy().generateSignal(base + prev + cur, null, profile, cfg)
        assertEquals(PositionSide.LONG, sig)
    }

    @Test
    fun squeezeStrategyWaivesMinAtrFloorWhenDeeplyCompressed() {
        val profile = TimeframeProfile.forInterval("15m")
        val cfg = BotConfig(signalInterval = "15m", strictEntryFiltersEnabled = true, minAtrPctBase = 0.0020)
        val base = (0 until 24).map { i ->
            val w = if (i >= 14) 0.25 else 1.2
            ac(i, 100.0, 100.2, 99.8, 100.0, rsi = 52.0, atrPct = 0.0012, adx = 17.0, bbWidthHalf = w)
        }
        val breakout = ac(24, 100.0, 101.0, 99.95, 100.85, rsi = 63.0, atrPct = 0.0013, adx = 20.0, vol = 160.0, bbWidthHalf = 0.65)
            .copy(bbMid = 100.1, bbUpper = 100.75, bbLower = 99.45)
        val sig = SqueezeBreakoutStrategy().generateSignal(base + breakout, null, profile, cfg)
        assertEquals(PositionSide.LONG, sig)
        assertNotNull(sig)
    }
}

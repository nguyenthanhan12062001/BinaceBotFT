package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.OrderflowSnapshot
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TimeframeProfile
import com.nexo.binance.core.model.TrendCandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AntiCrowdModeTest {

    private fun candle(idx: Int, open: Double, high: Double, low: Double, close: Double, vol: Double = 100.0): Candle =
        Candle(idx * 60_000L, open, high, low, close, vol, (idx + 1) * 60_000L)

    private fun analyzed(
        idx: Int,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        fastEma: Double = close,
        slowEma: Double = close * 0.99,
        rsi: Double = 55.0,
        atr: Double = close * 0.005,
        adx: Double = 24.0,
        vol: Double = 100.0,
        bbLower: Double = close * 0.98,
        bbUpper: Double = close * 1.02
    ): AnalyzedCandle = AnalyzedCandle(
        candle = candle(idx, open, high, low, close, vol),
        fastEma = fastEma,
        slowEma = slowEma,
        rsi = rsi,
        volumeAvg = 100.0,
        atr = atr,
        atrPct = atr / close,
        plusDi = 28.0,
        minusDi = 14.0,
        adx = adx,
        bbMid = (bbLower + bbUpper) / 2.0,
        bbUpper = bbUpper,
        bbLower = bbLower
    )

    @Test
    fun exitPlanAdds18PctAntiHuntBufferWhenAntiCrowdEnabled() {
        val baseCfg = BotConfig(signalInterval = "30m", maxSlPct = 0.05, antiCrowdMode = false)
        val antiCfg = baseCfg.copy(antiCrowdMode = true)
        val basePlan = SizingUtils.buildExitPlan(0.005, 2.0, 2.0, baseCfg)!!
        val antiPlan = SizingUtils.buildExitPlan(0.005, 2.0, 2.0, antiCfg)!!
        assertEquals(basePlan.slPct * 1.18, antiPlan.slPct, 1e-6)
    }

    @Test
    fun regimeRouterUsesChopDeadZoneAndAllowsTrendSweep() {
        val state = RegimeRouter.State()
        val cfg = BotConfig(signalInterval = "30m", antiCrowdMode = true)
        val bar = analyzed(0, 100.0, 100.5, 99.5, 100.0, adx = 19.5)
        val flatTrend = TrendCandle(candle(0, 100.0, 100.5, 99.5, 100.0), trendEma = 100.0, slope = 0.0)
        assertEquals(MarketRegime.WAIT, RegimeRouter.detectRegime(bar, flatTrend, cfg, symbol = "ETHUSDT", state = state))
        assertTrue(RegimeRouter.strategyWeightForRegime(StrategyId.LIQUIDITY_SWEEP, MarketRegime.TRENDING, antiCrowdMode = true) > 1.0)
        assertEquals(0.0, RegimeRouter.strategyWeightForRegime(StrategyId.LIQUIDITY_SWEEP, MarketRegime.TRENDING, antiCrowdMode = false), 1e-9)
    }

    @Test
    fun orderflowGuardNormalizesLiquidationAndChecksTopTraderCrowding() {
        val antiCfg = BotConfig(antiCrowdMode = true, orderflowFilterEnabled = true)
        // High quote vol BTC bar: $20M avg bar -> 1.5% threshold = $300k, so $150k short liq is noise
        val btcNoise = OrderflowSnapshot(symbol = "BTCUSDT", liqShortUsd1m = 150_000.0)
        assertNull(ProfitGuards.checkOrderflowGuard(PositionSide.SHORT, btcNoise, antiCfg, avgBarQuoteVolUsd = 20_000_000.0))
        // Default static mode blocks $150k short liq
        assertNotNull(ProfitGuards.checkOrderflowGuard(PositionSide.SHORT, btcNoise, antiCfg.copy(antiCrowdMode = false)))

        // Crowded longs with topTraderLongRatio >= 0.68 and positive 7d funding
        val crowdedLong = OrderflowSnapshot(symbol = "ETHUSDT", topTraderLongRatio = 0.72, fundingAvg7d = 0.0004)
        assertNotNull(ProfitGuards.checkOrderflowGuard(PositionSide.LONG, crowdedLong, antiCfg))
        assertNull(ProfitGuards.checkOrderflowGuard(PositionSide.SHORT, crowdedLong, antiCfg))
    }

    @Test
    fun btcCascadeVetoBlocksAltLongDuringSharpDrop() {
        val antiCfg = BotConfig(antiCrowdMode = true, rsFundingGuardEnabled = true)
        val altFrame = (0 until 8).map { analyzed(it, 100.0, 100.5, 99.5, 100.0) }
        val btcDrop = listOf(
            TrendCandle(candle(0, 100_000.0, 100_100.0, 99_900.0, 100_000.0), 99_500.0, 10.0),
            TrendCandle(candle(1, 100_000.0, 100_000.0, 98_900.0, 99_000.0), 99_500.0, -50.0),
            TrendCandle(candle(2, 99_000.0, 99_100.0, 98_000.0, 98_200.0), 99_400.0, -100.0)
        )
        assertNotNull(ProfitGuards.checkRelativeStrengthGuard("SOLUSDT", PositionSide.LONG, altFrame, btcDrop, antiCfg))
        assertNull(ProfitGuards.checkRelativeStrengthGuard("BTCUSDT", PositionSide.LONG, altFrame, btcDrop, antiCfg))
    }

    @Test
    fun structureGuardBlocksOverextensionAndTightResistance() {
        val antiCfg = BotConfig(antiCrowdMode = true)
        val plan = ExitPlan(slPct = 0.01, tpPct = 0.02)

        // Overextended > 1.8 ATR from fastEma
        val extended = (0 until 20).map { analyzed(it, 100.0, 101.0, 99.0, 100.0, fastEma = 100.0, atr = 0.5) } +
            analyzed(20, 101.0, 102.0, 100.8, 101.5, fastEma = 100.0, atr = 0.5)
        assertNotNull(ProfitGuards.checkAntiCrowdStructureGuard(PositionSide.LONG, extended, plan, antiCfg))

        // Buying right below 30-bar swing high (101.0) with close 100.7 -> 0.3% room < 0.90% min
        val underWall = (0 until 20).map { analyzed(it, 100.0, 101.0, 99.0, 100.0, fastEma = 100.0, atr = 0.8) } +
            analyzed(20, 100.2, 100.8, 100.1, 100.7, fastEma = 100.3, atr = 0.8)
        assertNotNull(ProfitGuards.checkAntiCrowdStructureGuard(PositionSide.LONG, underWall, plan, antiCfg))

        // Clean room (swing high 105.0, close 100.5 -> 4.48% room)
        val clean = (0 until 20).map { analyzed(it, 100.0, 105.0, 98.0, 100.0, fastEma = 100.0, atr = 0.8) } +
            analyzed(20, 100.0, 100.8, 99.9, 100.5, fastEma = 100.2, atr = 0.8)
        assertNull(ProfitGuards.checkAntiCrowdStructureGuard(PositionSide.LONG, clean, plan, antiCfg))
    }

    @Test
    fun meanReversionRefusesToFadeStrongHtfTrendInAntiCrowdMode() {
        val profile = TimeframeProfile.forInterval("30m")
        val bars = (0 until 24).map { analyzed(it, 100.0, 100.5, 99.5, 100.0, adx = 18.0, bbLower = 99.0, bbUpper = 101.0, rsi = 30.0) } +
            analyzed(24, 98.5, 99.0, 98.2, 98.5, adx = 18.0, bbLower = 99.0, bbUpper = 101.0, rsi = 28.0) +
            analyzed(25, 98.8, 99.6, 98.7, 99.4, adx = 18.0, bbLower = 99.0, bbUpper = 101.0, rsi = 34.0)
        val bearTrend = listOf(TrendCandle(candle(25, 100.0, 100.2, 99.0, 99.2), trendEma = 102.0, slope = -0.5))

        val normalCfg = BotConfig(signalInterval = "30m", strictEntryFiltersEnabled = true, antiCrowdMode = false)
        assertEquals(PositionSide.LONG, MeanReversionStrategy().generateSignal(bars, bearTrend, profile, normalCfg))

        val antiCfg = normalCfg.copy(antiCrowdMode = true)
        assertNull(MeanReversionStrategy().generateSignal(bars, bearTrend, profile, antiCfg))
    }
}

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
    fun regimeRouterKeepsSidewayActiveInChopAndAllowsTrendSweep() {
        val state = RegimeRouter.State()
        val cfg = BotConfig(signalInterval = "30m", antiCrowdMode = true)
        val bar = analyzed(0, 100.0, 100.5, 99.5, 100.0, adx = 19.5)
        val flatTrend = TrendCandle(candle(0, 100.0, 100.5, 99.5, 100.0), trendEma = 100.0, slope = 0.0)
        assertEquals(MarketRegime.SIDEWAY, RegimeRouter.detectRegime(bar, flatTrend, cfg, symbol = "ETHUSDT", state = state))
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

    @Test
    fun passiveAntiCrowdLimitPriceAndDeterministicJitterWorkCorrectly() {
        val bar = candle(10, open = 100.0, high = 102.0, low = 99.0, close = 101.0)
        // LONG: range=3.0, 15%=0.45, capped by 0.25% of 101.0 (=0.2525) -> <= 100.7475 rounded down to 0.01 tick
        val longPx = SmartExecution.passiveAntiCrowdLimitPrice(
            PositionSide.LONG, java.math.BigDecimal("101.00"), bar, java.math.BigDecimal("0.01")
        )
        assertTrue(longPx < java.math.BigDecimal("101.00"))
        assertTrue(longPx >= java.math.BigDecimal("100.70"))

        val shortPx = SmartExecution.passiveAntiCrowdLimitPrice(
            PositionSide.SHORT, java.math.BigDecimal("101.00"), bar, java.math.BigDecimal("0.01")
        )
        assertTrue(shortPx > java.math.BigDecimal("101.00"))

        val j1 = SmartExecution.antiCrowdEntryJitterMs("BTCUSDT", 1_700_000_000_000L)
        val j2 = SmartExecution.antiCrowdEntryJitterMs("BTCUSDT", 1_700_000_000_000L)
        val j3 = SmartExecution.antiCrowdEntryJitterMs("ETHUSDT", 1_700_000_000_000L)
        assertEquals(j1, j2)
        assertTrue(j1 in 1_500L..6_500L)
        assertTrue(j3 in 1_500L..6_500L)
        assertEquals(0L, SmartExecution.antiCrowdEntryJitterMs("BTCUSDT", 0L))
    }

    @Test
    fun liquiditySweepDetectsTwoBarFailedBreakoutInAntiCrowdMode() {
        val profile = TimeframeProfile.forInterval("30m")
        val base = (0 until 21).map { analyzed(it, 100.0, 101.0, 99.0, 100.0, adx = 20.0, vol = 100.0) }
        // Previous bar closed decisively ABOVE prior high (101.0 -> 102.0)
        val breakoutBar = analyzed(21, 100.8, 102.5, 100.7, 102.0, adx = 20.0, vol = 120.0)
        // Current bar closes decisively back BELOW prior high (101.0 -> 100.3) with strong bearish closeRatio
        val failBar = analyzed(22, 102.0, 102.2, 100.1, 100.3, adx = 20.0, vol = 130.0)
        val series = base + breakoutBar + failBar

        assertNull(LiquiditySweepStrategy().generateSignal(series, null, profile, BotConfig(antiCrowdMode = false)))
        assertEquals(
            PositionSide.SHORT,
            LiquiditySweepStrategy().generateSignal(series, null, profile, BotConfig(antiCrowdMode = true, strictEntryFiltersEnabled = true))
        )
    }

    @Test
    fun fiveMinLiquidationAndOiExhaustionFilterFake1mSpikes() {
        val antiCfg = BotConfig(antiCrowdMode = true, orderflowFilterEnabled = true)
        // 5m cascade still accelerating with rising OI -> blocked
        val ongoing5m = OrderflowSnapshot(
            symbol = "ETHUSDT",
            liqLongUsd1m = 40_000.0,
            liqLongUsd5m = 400_000.0,
            oiChangePct = 3.2,
            takerBuySellRatio = 0.80
        )
        assertNotNull(ProfitGuards.checkOrderflowGuard(PositionSide.LONG, ongoing5m, antiCfg))

        // Isolated 1m spike (5m == 1m, OI still expanding) -> NO boost
        val fake1m = OrderflowSnapshot(symbol = "ETHUSDT", liqLongUsd1m = 60_000.0, liqLongUsd5m = 60_000.0, oiChangePct = 2.0)
        assertEquals(0, java.math.BigDecimal.ONE.compareTo(ProfitGuards.liquidationBoost(PositionSide.LONG, StrategyId.LIQUIDITY_SWEEP, fake1m, antiCfg)))

        // Exhausted flush (5m sustained & OI dropped) -> boost allowed
        val exhausted = OrderflowSnapshot(symbol = "ETHUSDT", liqLongUsd1m = 60_000.0, liqLongUsd5m = 120_000.0, oiChangePct = -0.8)
        assertEquals(0, java.math.BigDecimal("1.12").compareTo(ProfitGuards.liquidationBoost(PositionSide.LONG, StrategyId.LIQUIDITY_SWEEP, exhausted, antiCfg)))
    }

    @Test
    fun applyAntiCrowdStopOffsetAvoidsWicksAndRoundNumbers() {
        val antiCfg = BotConfig(signalInterval = "30m", maxSlPct = 0.04, antiCrowdMode = true)
        // Entry = 3030, initial SL = 1% -> stop = 2999.7 (within 0.15% of round 3000!)
        val basePlan = ExitPlan(slPct = 0.01, tpPct = 0.02)
        val candlesNearRound = listOf(analyzed(0, 3025.0, 3035.0, 3015.0, 3030.0, atr = 10.0))
        val nudged = SizingUtils.applyAntiCrowdStopOffset(PositionSide.LONG, 3030.0, basePlan, candlesNearRound, antiCfg)
        assertTrue(nudged.slPct > basePlan.slPct)
        val nudgedStop = 3030.0 * (1.0 - nudged.slPct)
        assertTrue(nudgedStop < 2995.5) // clearly pushed away from 3000

        // Structural wick deeper than SL -> stop anchored outside wick
        val deepWick = listOf(analyzed(1, 3020.0, 3032.0, 2975.0, 3030.0, atr = 12.0))
        val anchored = SizingUtils.applyAntiCrowdStopOffset(PositionSide.LONG, 3030.0, basePlan, deepWick, antiCfg)
        assertTrue(3030.0 * (1.0 - anchored.slPct) <= 2972.0)
    }

    @Test
    fun whipsawGuardDetectsDualWickChopAndBartTrap() {
        val antiCfg = BotConfig(antiCrowdMode = true)
        val chopBars = (0 until 6).map {
            analyzed(it, 100.0, 102.0, 98.0, 100.2, atr = 1.5) // upper~1.8, lower~2.0, range=4.0 -> >40% each wick
        }
        assertNotNull(ProfitGuards.checkWhipsawGuard(chopBars, antiCfg))
        assertNull(ProfitGuards.checkWhipsawGuard(chopBars, antiCfg.copy(antiCrowdMode = false)))

        val range = (0 until 11).map { analyzed(it, 100.0, 101.0, 99.0, 100.0, atr = 0.8) }
        val bartTrap = range +
            analyzed(11, 100.0, 102.5, 99.8, 101.2, atr = 0.8) + // sweeps prior high
            analyzed(12, 101.2, 101.3, 97.5, 100.1, atr = 0.8)   // sweeps prior low & closes inside
        assertNotNull(ProfitGuards.checkWhipsawGuard(bartTrap, antiCfg))
    }
}

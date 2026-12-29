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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class AuditFixesTest {

    private fun bar(close: Double, atrPct: Double, adx: Double): AnalyzedCandle = AnalyzedCandle(
        candle = Candle(0L, close, close * 1.005, close * 0.995, close, 100.0, 60_000L),
        fastEma = close,
        slowEma = close,
        rsi = 50.0,
        volumeAvg = 100.0,
        atr = close * atrPct,
        atrPct = atrPct,
        plusDi = 20.0,
        minusDi = 15.0,
        adx = adx,
        bbMid = close,
        bbUpper = close * 1.01,
        bbLower = close * 0.99
    )

    @Test
    fun regimeRouterIsolatesStatePerSymbolAndStateInstance() {
        val cfg = BotConfig(signalInterval = "15m", maxAtrPctBase = 0.01)
        val liveState = RegimeRouter.State()
        val btState = RegimeRouter.State()

        // BTC strongly trending
        assertEquals(MarketRegime.TRENDING, RegimeRouter.detectRegime(bar(100.0, 0.004, 30.0), null, cfg, symbol = "BTCUSDT", state = liveState))
        // ETH starts fresh with borderline ADX 19 -> must be SIDEWAY, NOT contaminated by BTC TRENDING hysteresis
        assertEquals(MarketRegime.SIDEWAY, RegimeRouter.detectRegime(bar(100.0, 0.004, 19.0), null, cfg, symbol = "ETHUSDT", state = liveState))
        // BTC stays TRENDING via its own hysteresis at ADX 19
        assertEquals(MarketRegime.TRENDING, RegimeRouter.detectRegime(bar(100.0, 0.004, 19.0), null, cfg, symbol = "BTCUSDT", state = liveState))
        // Separate backtest state instance is completely unaffected by live BTCUSDT
        assertEquals(MarketRegime.SIDEWAY, RegimeRouter.detectRegime(bar(100.0, 0.004, 19.0), null, cfg, symbol = "BTCUSDT", state = btState))
    }

    @Test
    fun effectiveMaxSlPctScalesForHigherTimeframes() {
        val cfg15 = BotConfig(signalInterval = "15m", maxSlPct = 0.016)
        val cfg1h = BotConfig(signalInterval = "1h", maxSlPct = 0.018)
        val cfg4h = BotConfig(signalInterval = "4h", maxSlPct = 0.018)

        assertEquals(0.016, SizingUtils.effectiveMaxSlPct(cfg15), 1e-9)
        assertEquals(0.035, SizingUtils.effectiveMaxSlPct(cfg1h), 1e-9)
        assertEquals(0.060, SizingUtils.effectiveMaxSlPct(cfg4h), 1e-9)
    }

    @Test
    fun meanReversionAndMomentumExitPlansScaleWithTimeframeProfile() {
        val cfg = BotConfig(maxSlPct = 0.018)
        val mr = MeanReversionStrategy()
        val mom = MomentumStrategy()
        val ac = bar(100.0, atrPct = 0.005, adx = 22.0)

        val mr1m = mr.exitPlan(ac, TimeframeProfile.forInterval("1m"), cfg)!!
        val mr4h = mr.exitPlan(ac, TimeframeProfile.forInterval("4h"), cfg)!!
        assertTrue("Expected 4h MR SL (${mr4h.slPct}) > 1m MR SL (${mr1m.slPct})", mr4h.slPct > mr1m.slPct)

        val mom1m = mom.exitPlan(ac, TimeframeProfile.forInterval("1m"), cfg)!!
        val mom4h = mom.exitPlan(ac, TimeframeProfile.forInterval("4h"), cfg)!!
        assertTrue("Expected 4h MOM SL (${mom4h.slPct}) > 1m MOM SL (${mom1m.slPct})", mom4h.slPct > mom1m.slPct)
        assertNotEquals(mom1m.tpPct / mom1m.slPct, mom4h.tpPct / mom4h.slPct, 0.05)
    }

    @Test
    fun partialTpTriggersBeforeFullTpForRr15InRunnerMode() {
        val cfg = BotConfig(runnerModeEnabled = true)
        val plan = ExitPlan(slPct = 0.01, tpPct = 0.015)
        // 1.2R (< 1.5R full TP) should already trigger partial TP
        val priceAt12R = BigDecimal("101.2")
        assertTrue(SizingUtils.reachedPartialTp(PositionSide.LONG, BigDecimal("100"), priceAt12R, plan, cfg))
    }

    @Test
    fun momentumLossRoundTripCostAccountsForTakerFallback() {
        val cfg = BotConfig(
            entryOrderType = EntryOrderType.LIMIT_MAKER,
            marketFallbackOnTimeoutEnabled = false,
            makerFeeRate = BigDecimal("0.0002"),
            feeRate = BigDecimal("0.0005"),
            slippageRate = BigDecimal("0.0001")
        )
        val trendCost = SizingUtils.lossRoundTripCost(cfg, StrategyId.TREND)
        val momCost = SizingUtils.lossRoundTripCost(cfg, StrategyId.MOMENTUM)
        assertTrue("Momentum cost ($momCost) must exceed patient maker Trend cost ($trendCost)", momCost > trendCost)
    }

    @Test
    fun botConfigDefaultsMatchAppDefaults() {
        val d = BotConfig()
        assertEquals(3, d.leverage)
        assertFalse(d.strictEntryFiltersEnabled)
        assertTrue(d.trendPullbackEnabled)
        assertEquals(0.018, d.maxSlPct, 1e-9)
        assertEquals(0, d.maxMarginFraction.compareTo(BigDecimal("0.25")))
    }

    @Test
    fun webhookParserRejectsBlankToken() {
        val payload = """{"symbol":"BTCUSDT","side":"LONG","token":"anything"}"""
        val res = TradingViewWebhookParser.parseAndValidate(payload, expectedToken = "")
        assertTrue(res.isFailure)
    }
}

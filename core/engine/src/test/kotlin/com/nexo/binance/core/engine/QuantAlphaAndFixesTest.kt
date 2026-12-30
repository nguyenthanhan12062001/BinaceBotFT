package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.OrderflowSnapshot
import com.nexo.binance.core.model.PaperStoreState
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SlotStatus
import com.nexo.binance.core.model.StrategyId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.util.Calendar
import java.util.TimeZone

class QuantAlphaAndFixesTest {

    private fun utcMs(hour: Int, minute: Int = 0): Long =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(2026, Calendar.JANUARY, 15, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun makeAnalyzed(
        idx: Int,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        volume: Double = 100.0,
        volumeAvg: Double? = 100.0,
        adx: Double? = 20.0,
        rsi: Double? = 50.0,
        atrPct: Double? = 0.004,
        bbUpper: Double? = close * 1.01,
        bbLower: Double? = close * 0.99,
        vwap: Double? = close
    ): AnalyzedCandle {
        val ts = 1_700_000_000_000L + idx * 900_000L
        return AnalyzedCandle(
            candle = Candle(
                openTimeMs = ts,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = volume,
                closeTimeMs = ts + 899_999L
            ),
            fastEma = close,
            slowEma = close,
            rsi = rsi,
            volumeAvg = volumeAvg,
            atr = close * (atrPct ?: 0.004),
            atrPct = atrPct,
            plusDi = 20.0,
            minusDi = 15.0,
            adx = adx,
            bbMid = close,
            bbUpper = bbUpper,
            bbLower = bbLower,
            vwap = vwap
        )
    }

    private fun makeSlot(
        strategy: StrategyId = StrategyId.TREND,
        side: PositionSide = PositionSide.LONG,
        entry: String = "100",
        stop: String? = "98",
        slPct: Double = 0.02,
        tpPct: Double = 0.04,
        beMoved: Boolean = false,
        beConfirmed: Boolean = false,
        pyramidCount: Int = 0,
        openTimeMs: Long = 0L
    ): PositionSlot = PositionSlot(
        key = "BTCUSDT:LONG",
        symbol = "BTCUSDT",
        side = side,
        status = SlotStatus.OPEN,
        strategy = strategy,
        qty = BigDecimal("1.0"),
        entryPrice = BigDecimal(entry),
        riskUsdt = BigDecimal("10.0"),
        plan = ExitPlan(
            slPct = slPct,
            tpPct = tpPct,
            breakevenMoved = beMoved,
            breakevenConfirmed = beConfirmed,
            pyramidCount = pyramidCount
        ),
        clientOrderId = "cid_1",
        openTimeMs = openTimeMs,
        stopPrice = stop?.let { BigDecimal(it) }
    )

    @Test
    fun antiCrowdStopOffsetIncludesFeeBuffer() {
        val cfg = BotConfig(antiCrowdMode = true, entryOrderType = EntryOrderType.LIMIT_MAKER)
        val basePlan = ExitPlan(slPct = 0.01, tpPct = 0.02)
        // Wide wick forces SL wider than 1%
        val candles = listOf(
            makeAnalyzed(0, 100.0, 100.2, 98.2, 100.0),
            makeAnalyzed(1, 100.0, 100.3, 98.1, 100.0),
            makeAnalyzed(2, 100.0, 100.4, 98.0, 100.0)
        )
        val adjusted = SizingUtils.applyAntiCrowdStopOffset(
            side = PositionSide.LONG,
            entryPrice = 100.0,
            plan = basePlan,
            recentCandles = candles,
            config = cfg,
            strategy = StrategyId.MOMENTUM
        )
        assertTrue(adjusted.slPct > basePlan.slPct)
        val rtCost = SizingUtils.effectiveRoundTripCost(cfg, StrategyId.MOMENTUM).toDouble()
        val effRr = minOf(basePlan.tpPct / basePlan.slPct, 2.2)
        assertTrue(adjusted.tpPct + 1e-9 >= adjusted.slPct * effRr + (effRr + 1.0) * rtCost)
    }

    @Test
    fun protectionLevelsUsesStrategySpecificFeeBuffer() {
        val cfg = BotConfig(entryOrderType = EntryOrderType.LIMIT_MAKER)
        val plan = ExitPlan(slPct = 0.01, tpPct = 0.02, breakevenMoved = true)
        val (stopTrend, _) = SizingUtils.protectionLevels(
            PositionSide.LONG, BigDecimal("10000"), BigDecimal("0.1"), plan, cfg, StrategyId.TREND
        )
        val (stopMom, _) = SizingUtils.protectionLevels(
            PositionSide.LONG, BigDecimal("10000"), BigDecimal("0.1"), plan, cfg, StrategyId.MOMENTUM
        )
        // MOMENTUM pays taker exit+entry cost so BE stop sits strictly higher than TREND's maker cost.
        assertTrue("Expected MOMENTUM BE stop ($stopMom) > TREND BE stop ($stopTrend)", stopMom > stopTrend)
    }

    @Test
    fun freeRollRiskExcludesOnlyConfirmedProtectedStop() {
        val cfg = BotConfig(freeRollRiskEnabled = true)
        val unconfirmed = makeSlot(stop = "98", beMoved = true, beConfirmed = false)
        assertEquals(0, BigDecimal("10.0").compareTo(ProfitGuards.computeEffectiveOpenRisk(listOf(unconfirmed), cfg)))

        val confirmedButBelowEntry = makeSlot(stop = "99.5", beMoved = true, beConfirmed = true)
        assertEquals(0, BigDecimal("10.0").compareTo(ProfitGuards.computeEffectiveOpenRisk(listOf(confirmedButBelowEntry), cfg)))

        val confirmedProtected = makeSlot(stop = "100.1", beMoved = true, beConfirmed = true)
        assertEquals(0, BigDecimal.ZERO.compareTo(ProfitGuards.computeEffectiveOpenRisk(listOf(confirmedProtected), cfg)))
    }

    @Test
    fun timeStopGraceAppliesStrictlyToMeanReversion() {
        val cfg = BotConfig(signalInterval = "15m", timeStopBars = 10)
        val after10Bars = 10L * 15L * 60_000L
        val trendSlot = makeSlot(strategy = StrategyId.TREND, entry = "100", slPct = 0.02, openTimeMs = 0L)
        val mrSlot = makeSlot(strategy = StrategyId.MEAN_REVERSION, entry = "100", slPct = 0.02, openTimeMs = 0L)
        // Price is flat at entry (favRet = 0 >= -0.05 * slPct) -> TREND must now exit at 10 bars, MR still gets 15 bars.
        assertTrue(shouldTimeStopSlot(trendSlot, BigDecimal("100.0"), cfg, after10Bars))
        assertFalse(shouldTimeStopSlot(mrSlot, BigDecimal("100.0"), cfg, after10Bars))
        assertTrue(shouldTimeStopSlot(mrSlot, BigDecimal("100.0"), cfg, 15L * 15L * 60_000L))
    }

    @Test
    fun microGridStrictModeBlocksLowVolumeAndLooseRsi() {
        val cfg = BotConfig(regimeRoutingEnabled = true, strictEntryFiltersEnabled = true)
        val frame = (0 until 22).map { i ->
            val close = 100.0 - if (i == 21) 0.45 else 0.0
            makeAnalyzed(
                idx = i, open = 100.0, high = 100.5, low = 99.5, close = close,
                volume = 40.0, volumeAvg = 100.0, rsi = 45.0, atrPct = 0.005,
                bbUpper = 100.6, bbLower = 99.4, vwap = 100.0
            )
        }
        val sig = MicroGridRangeHelper.trySignal(
            symbol = "BTCUSDT",
            signalFrame = frame,
            adaptiveRegime = AdaptiveRegime.QUIET_RANGE,
            strategies = listOf(MeanReversionStrategy()),
            cfg = cfg
        )
        assertNull(sig)
    }

    @Test
    fun quantAlphaSessionPlaybookAndPreFundingPenalty() {
        val cfg = BotConfig(sessionPlaybookEnabled = true)
        assertEquals(MarketSession.ASIA_RANGE, QuantAlphaEngine.detectSession(utcMs(3, 0)))
        assertEquals(MarketSession.LONDON_OPEN, QuantAlphaEngine.detectSession(utcMs(9, 0)))
        assertEquals(MarketSession.NY_TREND, QuantAlphaEngine.detectSession(utcMs(15, 0)))
        assertEquals(MarketSession.FUNDING_WINDOW, QuantAlphaEngine.detectSession(utcMs(7, 40)))
        assertEquals(MarketSession.FUNDING_WINDOW, QuantAlphaEngine.detectSession(utcMs(15, 45)))
        assertEquals(MarketSession.FUNDING_WINDOW, QuantAlphaEngine.detectSession(utcMs(23, 35)))

        val penalty = QuantAlphaEngine.sessionWeightMultiplier(
            MarketSession.FUNDING_WINDOW, StrategyId.TREND, PositionSide.LONG, 0.0006, cfg
        )
        val tailwind = QuantAlphaEngine.sessionWeightMultiplier(
            MarketSession.FUNDING_WINDOW, StrategyId.TREND, PositionSide.SHORT, 0.0006, cfg
        )
        assertTrue(penalty < 0.6)
        assertTrue(tailwind > 1.1)
    }

    @Test
    fun quantAlphaCrowdPainSignalsDetectSqueezeTrapAndPostFlush() {
        val cfg = BotConfig(crowdPainSignalsEnabled = true)
        val base = (0 until 21).map { i ->
            makeAnalyzed(i, 100.0, 101.0, 99.0, 100.0, bbUpper = 101.0, bbLower = 99.0, vwap = 100.0)
        }
        // Rejects above 20-bar high 101.0 and closes back inside with upper wick
        val trapBar = makeAnalyzed(21, 100.8, 102.2, 100.4, 100.6, bbUpper = 101.5, bbLower = 98.5, vwap = 100.0)
        val trapFlow = OrderflowSnapshot(
            symbol = "BTCUSDT",
            oiChangePct = 5.2,
            topTraderLongRatio = 0.72,
            takerBuySellRatio = 0.78,
            fundingAvg7d = 0.0003
        )
        val trap = QuantAlphaEngine.detectSqueezeTrap(base + trapBar, trapFlow, cfg)
        assertNotNull(trap)
        assertEquals(PositionSide.SHORT, trap!!.side)

        val flushBar = makeAnalyzed(21, 99.0, 99.8, 98.4, 99.4, bbUpper = 101.0, bbLower = 98.8, vwap = 100.0)
        val flushFlow = OrderflowSnapshot(
            symbol = "BTCUSDT",
            oiChangePct = -4.0,
            liqLongUsd1m = 80_000.0
        )
        val snap = QuantAlphaEngine.detectPostFlushSnapback(base + flushBar, flushFlow, cfg)
        assertNotNull(snap)
        assertEquals(PositionSide.LONG, snap!!.side)
    }

    @Test
    fun quantAlphaEarlyDecayAndFreeRollPyramidingAndBandit() {
        val cfg = BotConfig(
            signalInterval = "15m",
            earlyThesisDecayEnabled = true,
            pyramidingEnabled = true,
            banditWeightingEnabled = true
        )
        val trendSlot = makeSlot(strategy = StrategyId.TREND, entry = "100", slPct = 0.02, openTimeMs = 0L)
        val weakBar = makeAnalyzed(0, 100.0, 100.2, 99.9, 100.1, volume = 50.0, volumeAvg = 100.0, adx = 14.0)
        assertTrue(QuantAlphaEngine.shouldDecayEarly(trendSlot, BigDecimal("100.1"), weakBar, cfg, 4L * 15L * 60_000L))
        assertFalse(QuantAlphaEngine.shouldDecayEarly(trendSlot, BigDecimal("100.1"), weakBar, cfg, 3L * 15L * 60_000L))

        val unconfirmed = makeSlot(stop = "100.2", beMoved = true, beConfirmed = false, slPct = 0.02)
        val confirmed = makeSlot(stop = "100.2", beMoved = true, beConfirmed = true, slPct = 0.02)
        assertFalse(QuantAlphaEngine.canPyramidAddOn(unconfirmed, BigDecimal("101.8"), null, cfg))
        assertTrue(QuantAlphaEngine.canPyramidAddOn(confirmed, BigDecimal("101.8"), null, cfg))
        assertFalse(QuantAlphaEngine.canPyramidAddOn(confirmed.copy(plan = confirmed.plan.copy(pyramidCount = 1)), BigDecimal("102.0"), null, cfg))

        val bandit = BanditStrategyTracker(decay = 0.92, exploreFloor = 0.35)
        repeat(6) { bandit.recordOutcome("TREND_UP", StrategyId.TREND, 1.5) }
        repeat(6) { bandit.recordOutcome("TREND_UP", StrategyId.MEAN_REVERSION, -1.0) }
        assertTrue(bandit.weightFor("TREND_UP", StrategyId.TREND, true) > 1.1)
        assertTrue(bandit.weightFor("TREND_UP", StrategyId.MEAN_REVERSION, true) >= 0.35)
        assertTrue(bandit.weightFor("TREND_UP", StrategyId.MEAN_REVERSION, true) < 0.8)
        bandit.reset()
        assertEquals(1.0, bandit.weightFor("TREND_UP", StrategyId.TREND, true), 1e-9)
    }

    @Test
    fun quantAlphaBtcLeadLagSignalAndFalseLagGuards() {
        val cfg = BotConfig(btcLeadLagEnabled = true)
        val btcFrames = (0..5).map { i ->
            val close = if (i >= 5) 101.6 else 100.0
            val open = if (i >= 5) 100.2 else 100.0
            makeAnalyzed(i, open, close + 0.1, open - 0.1, close, atrPct = 0.005)
        }
        val altLagging = (0..5).map { i ->
            val close = if (i >= 5) 100.3 else 100.0
            makeAnalyzed(i, 100.0, 100.5, 99.9, close, volume = 120.0, volumeAvg = 100.0, atrPct = 0.005)
        }
        val sig = QuantAlphaEngine.detectBtcLeadLag(
            symbol = "SOLUSDT",
            signalFrame = altLagging,
            btcSignalFrame = btcFrames,
            betaVsBtc = 1.5,
            flow = OrderflowSnapshot(symbol = "SOLUSDT", takerBuySellRatio = 1.12),
            cfg = cfg
        )
        assertNotNull(sig)
        assertEquals(PositionSide.LONG, sig!!.side)
        assertEquals(StrategyId.MOMENTUM, sig.owner)

        // Blocked on BTC itself
        assertNull(QuantAlphaEngine.detectBtcLeadLag("BTCUSDT", altLagging, btcFrames, 1.5, null, cfg))
        // Blocked when beta < 1.30
        assertNull(QuantAlphaEngine.detectBtcLeadLag("SOLUSDT", altLagging, btcFrames, 1.1, null, cfg))
        // Blocked on opposing taker flow (false-lag dump)
        assertNull(
            QuantAlphaEngine.detectBtcLeadLag(
                "SOLUSDT", altLagging, btcFrames, 1.5,
                OrderflowSnapshot(symbol = "SOLUSDT", takerBuySellRatio = 0.72), cfg
            )
        )
        // Blocked when alt decoupled negatively against BTC
        val altDumping = (0..5).map { i ->
            val close = if (i >= 5) 99.2 else 100.0
            makeAnalyzed(i, 100.0, 100.1, 99.1, close, volume = 120.0, volumeAvg = 100.0, atrPct = 0.005)
        }
        assertNull(QuantAlphaEngine.detectBtcLeadLag("SOLUSDT", altDumping, btcFrames, 1.5, null, cfg))
    }

    @Test
    fun webhookParserHandlesEscapesNestedJsonScientificNotationAndRejectsDuplicates() {
        val valid = """{"token":"sec\"ret","symbol":"ETHUSDT.P","side":"buy","price":2500.5,"slPct":1.5e-2,"tpPct":0.03,"meta":{"arr":[1,2,{"k":"v"}]},"source":"TV\nAlert"}"""
        val ok = TradingViewWebhookParser.parseAndValidate(valid, "sec\"ret")
        assertTrue(ok.isSuccess)
        val sig = ok.getOrThrow()
        assertEquals("ETHUSDT", sig.symbol)
        assertEquals(PositionSide.LONG, sig.side)
        assertEquals(0.015, sig.slPct!!, 1e-9)

        val dup = """{"token":"abc","token":"abc","symbol":"BTCUSDT","side":"LONG"}"""
        assertTrue(TradingViewWebhookParser.parseAndValidate(dup, "abc").isFailure)
    }

    @Test
    fun paperExchangeSupportsPyramidingAndExactFillPrice() = runBlocking {
        var mark = BigDecimal("100")
        val ex = PaperExchange(
            priceProvider = { mark },
            initialStore = PaperStoreState(realizedBalance = BigDecimal("1000")),
            feeRate = BigDecimal("0.0005"),
            slippageRate = BigDecimal.ZERO
        )
        ex.market("SOLUSDT", PositionSide.LONG, BigDecimal("2"), "E1", close = false)
        mark = BigDecimal("110")
        ex.market("SOLUSDT", PositionSide.LONG, BigDecimal("1"), "PY1", close = false)
        val pos = ex.positions()["SOLUSDT" to PositionSide.LONG]
        assertNotNull(pos)
        assertEquals(0, pos!!.first.compareTo(BigDecimal("3")))
        // Weighted average entry: (2*100 + 1*110) / 3 = 103.3333333333
        assertEquals(103.3333, pos.second.toDouble(), 0.001)
        // orderStatusInfo returns fill price of E1 (100), not current mark (110)
        val info = ex.orderStatusInfo("SOLUSDT", "E1")
        assertNotNull(info)
        assertEquals(100.0, info!!.avgPrice.toDouble(), 0.001)
    }
}

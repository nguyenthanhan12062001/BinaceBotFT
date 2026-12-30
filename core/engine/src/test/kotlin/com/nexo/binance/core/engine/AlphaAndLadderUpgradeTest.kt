package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.OrderflowSnapshot
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SlotStatus
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TimeframeProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.util.Calendar
import java.util.TimeZone

class AlphaAndLadderUpgradeTest {

    private fun utcTimeMs(hour: Int, minute: Int): Long =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(2026, Calendar.MARCH, 10, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun makeBar(
        ts: Long,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        volume: Double = 100.0,
        volumeAvg: Double? = 100.0,
        fastEma: Double? = close,
        slowEma: Double? = close,
        atrPct: Double = 0.004,
        adx: Double? = 20.0,
        rsi: Double? = 50.0,
        bbMid: Double? = close,
        bbUpper: Double? = close * 1.01,
        bbLower: Double? = close * 0.99,
        vwap: Double? = close
    ): AnalyzedCandle = AnalyzedCandle(
        candle = Candle(ts, open, high, low, close, volume, ts + 899_999L),
        fastEma = fastEma,
        slowEma = slowEma,
        rsi = rsi,
        volumeAvg = volumeAvg,
        atr = close * atrPct,
        atrPct = atrPct,
        plusDi = 22.0,
        minusDi = 16.0,
        adx = adx,
        bbMid = bbMid,
        bbUpper = bbUpper,
        bbLower = bbLower,
        vwap = vwap
    )

    @Test
    fun sessionOrbDetectsLondonBreakoutAndAsiaLiquidityRaid() {
        val strat = SessionOrbStrategy()
        val profile = TimeframeProfile.forInterval("15m")
        val cfg = BotConfig()

        // Asia box 00:00..06:15 UTC: range 99.0..101.0 (2.02% wide >= 1.4*atrPct=0.56%)
        val asiaBars = (0..18).map { i ->
            val ts = utcTimeMs(0, 0) + i * 900_000L
            val high = if (i % 2 == 0) 101.0 else 100.5
            val low = if (i % 2 == 0) 99.0 else 99.5
            makeBar(ts, 100.0, high, low, 100.1, atrPct = 0.004)
        }
        // London Open 07:00 UTC breakout above 101.0 with strong volume & high close location
        val breakBar = makeBar(
            ts = utcTimeMs(7, 0),
            open = 100.8,
            high = 101.65,
            low = 100.7,
            close = 101.55,
            volume = 150.0,
            volumeAvg = 100.0,
            atrPct = 0.004
        )
        assertEquals(PositionSide.LONG, strat.generateSignal(asiaBars + breakBar, null, profile, cfg))

        // Asia sweep at 05:00 UTC: spikes above 101.0 box high then closes back inside with upper wick
        val raidBar = makeBar(
            ts = utcTimeMs(5, 0),
            open = 100.7,
            high = 101.45,
            low = 100.2,
            close = 100.45,
            volume = 120.0,
            volumeAvg = 100.0,
            atrPct = 0.004,
            rsi = 62.0
        )
        assertEquals(PositionSide.SHORT, strat.generateSignal(asiaBars + raidBar, null, profile, cfg))
    }

    @Test
    fun pairSpreadDetectsBetaAdjustedResidualZScore() {
        val profile = TimeframeProfile.forInterval("15m")
        val cfg = BotConfig()
        val baseTs = utcTimeMs(0, 0)
        val btcBars = (0 until 32).map { i ->
            val px = 50_000.0 + (i % 2) * 25.0
            makeBar(baseTs + i * 900_000L, px, px + 30.0, px - 30.0, px, atrPct = 0.003)
        }
        // Alt stays near 100 for 30 bars then drops sharply relative to flat BTC -> deep negative Z-score -> LONG
        val altBars = (0 until 32).map { i ->
            val close = when {
                i < 30 -> 100.0 + (if (i % 2 == 0) 0.12 else -0.12)
                i == 30 -> 99.0
                else -> 97.4
            }
            val open = if (i == 31) 97.6 else close
            val low = if (i == 31) 96.8 else close - 0.1
            val high = if (i == 31) 97.8 else close + 0.1
            makeBar(baseTs + i * 900_000L, open, high, low, close, atrPct = 0.004, adx = 20.0)
        }
        val sig = PairSpreadStrategy.generateCrossSignal(
            symbol = "SOLUSDT",
            signal = altBars,
            btcSignal = btcBars,
            betaVsBtc = 1.2,
            trend = null,
            profile = profile,
            config = cfg
        )
        assertEquals(PositionSide.LONG, sig)
        assertNull(
            PairSpreadStrategy.generateCrossSignal(
                symbol = "BTCUSDT",
                signal = altBars,
                btcSignal = btcBars,
                betaVsBtc = 1.0,
                trend = null,
                profile = profile,
                config = cfg
            )
        )
    }

    @Test
    fun momentumTightCoilTriggersAndRejectsOverstretchedBreakout() {
        val strat = MomentumStrategy()
        val profile = TimeframeProfile.forInterval("5m")
        val cfg = BotConfig(signalInterval = "5m", strictEntryFiltersEnabled = true)
        val baseTs = utcTimeMs(12, 0)

        // Build 23 bars where prior swing high was 101.5 (so not Donchian breakout),
        // then last 6 bars coil tightly between 100.3..100.7 with fastEma > slowEma,
        // and final bar breaks above 100.7 at 101.05 within <= 2.4 ATR of fastEma.
        val coilSeries = (0..22).map { i ->
            val close = when {
                i < 12 -> 100.0 + i * 0.08
                i < 22 -> 100.5 + (i % 2) * 0.1
                else -> 101.05
            }
            val high = when {
                i == 5 -> 101.5 // older high > 101.05 so Donchian 20-bar breakout doesn't fire
                i in 16..21 -> 100.70
                i == 22 -> 101.10
                else -> close + 0.1
            }
            val low = if (i in 16..21) 100.30 else close - 0.1
            val open = if (i == 22) 100.55 else close - 0.02
            makeBar(
                ts = baseTs + i * 300_000L,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = if (i == 22) 150.0 else 100.0,
                volumeAvg = 100.0,
                fastEma = 100.65,
                slowEma = 100.35,
                atrPct = 0.004,
                adx = 22.0,
                rsi = 61.0
            )
        }
        assertEquals(PositionSide.LONG, strat.generateSignal(coilSeries, null, profile, cfg))

        // Overstretched > 2.4 ATR from fastEma must reject
        val stretched = coilSeries.dropLast(1) + coilSeries.last().copy(
            fastEma = 99.5,
            candle = coilSeries.last().candle.copy(close = 101.05) // |101.05 - 99.5| = 1.55 > 2.4 * 0.404 = 0.97
        )
        assertNull(strat.generateSignal(stretched, null, profile, cfg))
    }

    @Test
    fun meanTargetAdjustmentAndTimeDecayRoiTightenTargetsProperly() {
        val cfg = BotConfig(
            signalInterval = "15m",
            timeStopBars = 12,
            meanTargetExitEnabled = true,
            timeDecayRoiEnabled = true
        )
        val candle = makeBar(0L, 99.0, 99.4, 98.8, 99.2, bbMid = 100.9, vwap = 100.8)
        val widePlan = ExitPlan(slPct = 0.010, tpPct = 0.030)
        val adjusted = SizingUtils.applyMeanTargetAdjustment(
            side = PositionSide.LONG,
            entryPrice = 99.2,
            lastCandle = candle,
            plan = widePlan,
            config = cfg,
            strategy = StrategyId.MEAN_REVERSION
        )
        assertTrue("Expected mean-target TP < 0.030, got ${adjusted.tpPct}", adjusted.tpPct < 0.030)
        assertTrue(adjusted.tpPct >= adjusted.slPct * 1.25)

        val slot = PositionSlot(
            key = "ETHUSDT:LONG",
            symbol = "ETHUSDT",
            side = PositionSide.LONG,
            status = SlotStatus.OPEN,
            strategy = StrategyId.TREND,
            clientOrderId = "C1",
            openTimeMs = 0L,
            qty = BigDecimal("1.0"),
            entryPrice = BigDecimal("100.0"),
            plan = ExitPlan(slPct = 0.010, tpPct = 0.025)
        )
        // 75% elapsed -> tightens TP below 0.025, never closes a tiny +0.4R winner early
        val evalHalf = evaluateTimeDecayExit(slot, BigDecimal("100.4"), cfg, nowMs = (12L * 15L * 60_000L * 75) / 100)
        assertNull(evalHalf.closeReason)
        assertNotNull(evalHalf.tightenedPlan)
        assertTrue(evalHalf.tightenedPlan!!.tpPct < slot.plan.tpPct)

        // 88% elapsed with green pnl above 1.05R floor -> closes via time_decay_roi
        val evalLate = evaluateTimeDecayExit(slot, BigDecimal("101.2"), cfg, nowMs = (12L * 15L * 60_000L * 88) / 100)
        assertEquals("time_decay_roi", evalLate.closeReason)
    }

    @Test
    fun obiGuardAndLeaderRotationBehaveCorrectly() {
        val cfg = BotConfig(obiFilterEnabled = true, leaderRotationEnabled = true)
        assertNotNull(ProfitGuards.checkObiGuard(PositionSide.LONG, OrderflowSnapshot("BTCUSDT", orderBookImbalance = -0.68), cfg))
        assertNull(ProfitGuards.checkObiGuard(PositionSide.LONG, OrderflowSnapshot("BTCUSDT", orderBookImbalance = 0.35), cfg))
        assertNotNull(ProfitGuards.checkObiGuard(PositionSide.SHORT, OrderflowSnapshot("BTCUSDT", orderBookImbalance = 0.65), cfg))

        val baseTs = utcTimeMs(0, 0)
        fun flatTo(endPx: Double) = (0 until 24).map { i ->
            val px = 100.0 + (endPx - 100.0) * (i / 23.0)
            makeBar(baseTs + i * 900_000L, px, px + 0.1, px - 0.1, px, atrPct = 0.004)
        }
        val ranks = LeaderRotationHelper.rankWatchlist(
            analyzedBySymbol = mapOf(
                "BTCUSDT" to flatTo(101.0),
                "SOLUSDT" to flatTo(106.0),
                "ETHUSDT" to flatTo(103.0),
                "DOGEUSDT" to flatTo(98.5)
            )
        )
        assertEquals(1, ranks["SOLUSDT"]?.rank)
        assertEquals(4, ranks["DOGEUSDT"]?.rank)
        assertEquals(10, LeaderRotationHelper.convictionAdjustment(PositionSide.LONG, ranks["SOLUSDT"], true).first)
        assertEquals(-12, LeaderRotationHelper.convictionAdjustment(PositionSide.LONG, ranks["DOGEUSDT"], true).first)
        assertEquals(1.15, LeaderRotationHelper.sizeMultiplier(PositionSide.LONG, ranks["SOLUSDT"], true), 1e-9)
        assertEquals(0.70, LeaderRotationHelper.sizeMultiplier(PositionSide.SHORT, ranks["SOLUSDT"], true), 1e-9)
    }

    @Test
    fun smartScalpLadderProbesAddsDcaRespectsGuardsAndTightensTp() {
        val cfg = BotConfig(signalInterval = "5m", smartLadderEnabled = true, obiFilterEnabled = true)
        assertEquals(0.50, SmartScalpLadder.effectiveProbeScale(cfg), 1e-9)
        assertEquals(1.00, SmartScalpLadder.effectiveProbeScale(cfg.copy(smartLadderEnabled = false)), 1e-9)

        val slot0 = PositionSlot(
            key = "SOLUSDT:LONG",
            symbol = "SOLUSDT",
            side = PositionSide.LONG,
            status = SlotStatus.OPEN,
            strategy = StrategyId.MEAN_REVERSION,
            clientOrderId = "LAD-1",
            openTimeMs = 0L,
            qty = BigDecimal("10.0"),
            entryPrice = BigDecimal("100.0"),
            plan = ExitPlan(slPct = 0.010, tpPct = 0.018)
        )
        val afterOneBarMs = 5L * 60_000L
        val fallingKnife = makeBar(afterOneBarMs, 99.6, 99.7, 99.3, 99.45, atrPct = 0.004, adx = 18.0)
        val healthyDip = makeBar(afterOneBarMs, 99.40, 99.55, 99.30, 99.45, atrPct = 0.004, adx = 18.0)

        // Blocked on falling red candle (no bounce stabilization)
        assertNull(SmartScalpLadder.evaluateAddOnFraction(slot0, 99.45, fallingKnife, null, cfg, afterOneBarMs))
        // Blocked before 1 bar cooldown elapses
        assertNull(SmartScalpLadder.evaluateAddOnFraction(slot0, 99.45, healthyDip, null, cfg, 60_000L))
        // Blocked by toxic OBI ask wall (-0.70)
        assertNull(
            SmartScalpLadder.evaluateAddOnFraction(
                slot0, 99.45, healthyDip, OrderflowSnapshot("SOLUSDT", orderBookImbalance = -0.70), cfg, afterOneBarMs
            )
        )
        // Triggers 0.40x add-on on controlled -0.55% stabilized dip
        assertEquals(0.40, SmartScalpLadder.evaluateAddOnFraction(slot0, 99.45, healthyDip, null, cfg, afterOneBarMs)!!, 1e-9)

        val filter = ExchangeFilter("SOLUSDT", BigDecimal("0.1"), BigDecimal("0.1"), BigDecimal("1000"), BigDecimal("0.01"), BigDecimal("5"))
        val addQty = SmartScalpLadder.computeAddOnQty(slot0.qty, 0.40, BigDecimal("99.45"), filter)
        assertEquals(0, BigDecimal("4.0").compareTo(addQty))

        val planAfterDca1 = SmartScalpLadder.recomputePlanAfterDca(slot0.plan, cfg, slot0.strategy)
        assertEquals(1, planAfterDca1.dcaCount)
        assertTrue(planAfterDca1.tpPct < slot0.plan.tpPct)
        assertTrue(planAfterDca1.tpPct >= slot0.plan.slPct * 1.40)

        // DCA #2 triggers at deeper dip [-0.65% .. -0.88%) with 0.25x fraction
        val slot1 = slot0.copy(qty = BigDecimal("14.0"), plan = planAfterDca1, lastDcaTimeMs = afterOneBarMs)
        assertEquals(0.25, SmartScalpLadder.evaluateAddOnFraction(slot1, 99.22, healthyDip, null, cfg, afterOneBarMs * 2)!!, 1e-9)

        // Blocked once max 2 DCA tranches filled
        val slot2 = slot1.copy(plan = planAfterDca1.copy(dcaCount = 2))
        assertNull(SmartScalpLadder.evaluateAddOnFraction(slot2, 99.22, healthyDip, null, cfg, afterOneBarMs * 3))
    }
}

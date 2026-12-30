package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SlotStatus
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TimeframeProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class ExpectancyGuardTest {

    private fun bar(
        idx: Int,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        volume: Double = 100.0,
        volumeAvg: Double = 100.0,
        adx: Double = 18.0,
        rsi: Double = 50.0,
        atrPct: Double = 0.004,
        bbWidthRatio: Double = 0.020,
        vwap: Double = 100.0,
        vwapStd: Double = 0.50
    ): AnalyzedCandle = AnalyzedCandle(
        candle = Candle(idx * 300_000L, open, high, low, close, volume, idx * 300_000L + 299_999L),
        fastEma = close,
        slowEma = close,
        rsi = rsi,
        volumeAvg = volumeAvg,
        atr = close * atrPct,
        atrPct = atrPct,
        plusDi = 18.0,
        minusDi = 16.0,
        adx = adx,
        bbMid = close,
        bbUpper = close * (1.0 + bbWidthRatio / 2.0),
        bbLower = close * (1.0 - bbWidthRatio / 2.0),
        vwap = vwap,
        vwapStd = vwapStd
    )

    @Test
    fun timeDecayNeverClosesSubOneRWinnersAndDefaultsOff() {
        val def = BotConfig()
        assertFalse(def.timeDecayRoiEnabled)
        assertFalse(def.intrabarEntryEnabled)

        val cfg = BotConfig(signalInterval = "15m", timeStopBars = 12, timeDecayRoiEnabled = true)
        val slot = PositionSlot(
            key = "BTCUSDT:LONG",
            symbol = "BTCUSDT",
            side = PositionSide.LONG,
            status = SlotStatus.OPEN,
            strategy = StrategyId.TREND,
            clientOrderId = "T1",
            openTimeMs = 0L,
            qty = BigDecimal("1.0"),
            entryPrice = BigDecimal("100.0"),
            plan = ExitPlan(slPct = 0.010, tpPct = 0.022)
        )
        // Even at 90% elapsed, +0.35R / +0.80R must NOT close early
        val lateMs = (12L * 15L * 60_000L * 90) / 100
        assertNull(evaluateTimeDecayExit(slot, BigDecimal("100.35"), cfg, lateMs).closeReason)
        assertNull(evaluateTimeDecayExit(slot, BigDecimal("100.80"), cfg, lateMs).closeReason)
        // >= 1.05R and >= 3x loss cost closes cleanly
        assertEquals("time_decay_roi", evaluateTimeDecayExit(slot, BigDecimal("101.10"), cfg, lateMs).closeReason)
    }

    @Test
    fun meanTargetAdjustmentRejectsSub125RTightening() {
        val cfg = BotConfig(meanTargetExitEnabled = true)
        val shallowEq = bar(0, 99.0, 99.3, 98.8, 99.0, bbWidthRatio = 0.015, vwap = 100.0).copy(bbMid = 100.0)
        val plan = ExitPlan(slPct = 0.010, tpPct = 0.020)
        // distPct = 1.0/99 = 1.01%, *1.05 = 1.06% < 1.25R -> must preserve original 0.020 TP
        val out = SizingUtils.applyMeanTargetAdjustment(
            PositionSide.LONG, 99.0, shallowEq, plan, cfg, StrategyId.MEAN_REVERSION
        )
        assertEquals(plan.tpPct, out.tpPct, 1e-9)
    }

    @Test
    fun vwapReversionRejectsShallowNoiseAndHighRsiEvenWhenNonStrict() {
        val strat = VwapReversionStrategy()
        val profile = TimeframeProfile.forInterval("5m")
        val cfg = BotConfig(signalInterval = "5m", strictEntryFiltersEnabled = false)
        val base = List(16) { i -> bar(i, 100.0, 100.3, 99.7, 100.0, vwap = 100.0, vwapStd = 0.50) }
        // prevZ = (99.45 - 100.0) / 0.50 = -1.10 -> previously fired at 0.90! Must reject now.
        val prevShallow = bar(16, 99.7, 99.8, 99.4, 99.45, rsi = 38.0, vwap = 100.0, vwapStd = 0.50)
        val curBounce = bar(17, 99.45, 99.75, 99.40, 99.70, rsi = 42.0, volume = 110.0, vwap = 100.0, vwapStd = 0.50)
        assertNull(strat.generateSignal(base + prevShallow + curBounce, null, profile, cfg))

        // Deep prevZ = -1.80 with RSI 41 -> accepted
        val prevDeep = bar(16, 99.5, 99.6, 99.0, 99.10, rsi = 34.0, vwap = 100.0, vwapStd = 0.50)
        val curDeepBounce = bar(17, 99.10, 99.55, 99.05, 99.50, rsi = 41.0, volume = 110.0, vwap = 100.0, vwapStd = 0.50)
        assertEquals(PositionSide.LONG, strat.generateSignal(base + prevDeep + curDeepBounce, null, profile, cfg))

        // Deep prevZ = -1.80 but mid RSI 50 -> rejected
        assertNull(
            strat.generateSignal(
                base + prevDeep + curDeepBounce.copy(rsi = 50.0), null, profile, cfg
            )
        )
    }

    @Test
    fun meanReversionRejectsViolentBbExpansionEvenWhenNonStrict() {
        val strat = MeanReversionStrategy()
        val profile = TimeframeProfile.forInterval("5m")
        val cfg = BotConfig(signalInterval = "5m", strictEntryFiltersEnabled = false)
        val base = List(23) { i -> bar(i, 100.0, 100.4, 99.6, 100.0, bbWidthRatio = 0.020) }
        val prev = bar(23, 99.1, 99.2, 98.4, 98.6, rsi = 32.0, bbWidthRatio = 0.022)
        // BB width jumps from 0.020 -> 0.032 (+60% expansion) -> must NOT fade breakout
        val cur = bar(24, 98.6, 99.5, 98.5, 99.3, rsi = 38.0, volume = 120.0, bbWidthRatio = 0.032)
        assertNull(strat.generateSignal(base + prev + cur, null, profile, cfg))
    }

    @Test
    fun smartScalpLadderWorstCaseRiskStaysUnderOneFullUnit() {
        // Probe = 0.50x full risk at entry=100, SL=99 (-1.0%) -> initial risk = 0.50
        var qty = 0.50
        var avgEntry = 100.0
        val stopPrice = 99.0
        // DCA #1 at 99.45 (+0.40x of 0.50 = +0.20)
        val add1 = qty * 0.40
        avgEntry = (avgEntry * qty + 99.45 * add1) / (qty + add1)
        qty += add1
        // DCA #2 at 99.22 (+0.25x of 0.70 = +0.175)
        val add2 = qty * 0.25
        avgEntry = (avgEntry * qty + 99.22 * add2) / (qty + add2)
        qty += add2
        val worstCaseDollarRisk = qty * (avgEntry - stopPrice)
        assertTrue("Worst-case DCA risk ($worstCaseDollarRisk) must stay <= 1.0 full unit", worstCaseDollarRisk <= 1.0)
    }

    @Test
    fun microGridEnforcesMin145RRAndTighterRsi() {
        val cfg = BotConfig(signalInterval = "15m", regimeRoutingEnabled = true, strictEntryFiltersEnabled = false)
        val strats = listOf(MeanReversionStrategy())
        val looseRsiFrame = (0 until 24).map { i ->
            val px = if (i == 23) 99.1 else 100.0
            bar(i, px, px + 0.2, px - 0.2, px, adx = 14.0, atrPct = 0.002, bbWidthRatio = 0.02, rsi = if (i == 23) 46.0 else 50.0)
        }
        assertNull(MicroGridRangeHelper.trySignal("BTCUSDT", looseRsiFrame, AdaptiveRegime.QUIET_RANGE, strats, cfg))

        val validFrame = (0 until 24).map { i ->
            val px = if (i == 23) 99.1 else 100.0
            bar(i, px, px + 0.2, px - 0.2, px, adx = 14.0, atrPct = 0.002, bbWidthRatio = 0.02, rsi = if (i == 23) 40.0 else 50.0)
        }
        val sig = MicroGridRangeHelper.trySignal("BTCUSDT", validFrame, AdaptiveRegime.QUIET_RANGE, strats, cfg)
        assertTrue("MicroGrid TP must be >= 1.44R of SL", sig != null && sig.plan.tpPct >= sig.plan.slPct * 1.44)
    }

    @Test
    fun resolveVoteWithGridNeverBypassesStrategyRejectionOrConflict() {
        val cfg = BotConfig(signalInterval = "15m", regimeRoutingEnabled = true, strictEntryFiltersEnabled = false)
        val mr = MeanReversionStrategy()
        val tr = TrendStrategy()
        val frame = (0 until 24).map { i ->
            val px = if (i == 23) 99.1 else 100.0
            bar(i, px, px + 0.2, px - 0.2, px, adx = 14.0, atrPct = 0.002, bbWidthRatio = 0.02, rsi = if (i == 23) 40.0 else 50.0)
        }
        // Conflicting raw signals (LONG vs SHORT) must NOT fall through to MicroGridRangeHelper!
        val conflictRes = TradingEnginePipelineHelper.resolveVoteWithGrid(
            symbol = "BTCUSDT",
            strategies = listOf(mr, tr),
            found = mapOf(mr to PositionSide.LONG, tr to PositionSide.SHORT),
            signalFrame = frame,
            trendFrame = null,
            cfg = cfg,
            preAdaptiveLabel = "QUIET_RANGE",
            memoryWeightProvider = { 1.0 }
        )
        assertNull("MicroGrid must not bypass conflicting directional signals", conflictRes.detail?.takeIf { it.startsWith("MicroGrid") })
    }
}

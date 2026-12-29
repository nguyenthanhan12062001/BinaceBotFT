package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.OrderflowSnapshot
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SlotStatus
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TrendCandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class ProfitGuardsTest {

    @Test
    fun orderflowGuardBlocksCrowdingWhenEnabledAndSkipsWhenDisabled() {
        val flow = OrderflowSnapshot(
            symbol = "ETHUSDT",
            oiChangePct = 4.5,
            takerBuySellRatio = 0.82,
            fundingAvg7d = 0.0008
        )
        assertNotNull(ProfitGuards.checkOrderflowGuard(PositionSide.LONG, flow, BotConfig(orderflowFilterEnabled = true)))
        assertNull(ProfitGuards.checkOrderflowGuard(PositionSide.LONG, flow, BotConfig(orderflowFilterEnabled = false)))
        assertNull(ProfitGuards.checkOrderflowGuard(PositionSide.SHORT, flow, BotConfig(orderflowFilterEnabled = true)))
    }

    @Test
    fun fundingWindowGuardBlocksAdverseFundingWithin20Minutes() {
        val tenMinBefore08Utc = 8L * 3_600_000L - 10L * 60_000L
        val twoHoursBefore08Utc = 6L * 3_600_000L
        val cfg = BotConfig(rsFundingGuardEnabled = true)

        assertNotNull(ProfitGuards.checkFundingWindowGuard(PositionSide.LONG, 0.0004, tenMinBefore08Utc, cfg))
        assertNull(ProfitGuards.checkFundingWindowGuard(PositionSide.SHORT, 0.0004, tenMinBefore08Utc, cfg))
        assertNull(ProfitGuards.checkFundingWindowGuard(PositionSide.LONG, 0.0004, twoHoursBefore08Utc, cfg))
        assertNull(ProfitGuards.checkFundingWindowGuard(PositionSide.LONG, 0.0004, tenMinBefore08Utc, cfg.copy(rsFundingGuardEnabled = false)))
    }

    @Test
    fun relativeStrengthGuardBlocksLaggingAltLongOnBtcPump() {
        val btc = listOf(
            TrendCandle(Candle(0, 100.0, 100.0, 100.0, 100.0, 1.0, 1), 99.0, 0.1),
            TrendCandle(Candle(1, 100.0, 101.0, 100.0, 100.8, 1.0, 2), 99.5, 0.1),
            TrendCandle(Candle(2, 100.8, 102.0, 100.8, 101.5, 1.0, 3), 100.0, 0.2)
        )
        val alt = (0 until 6).map { i ->
            AnalyzedCandle(Candle(i.toLong(), 10.0, 10.05, 9.95, 10.0 + i * 0.002, 1.0, i.toLong()), null, null, null, null, null, null, null, null, null, null, null, null)
        }
        val cfg = BotConfig(rsFundingGuardEnabled = true)
        assertNotNull(ProfitGuards.checkRelativeStrengthGuard("ETHUSDT", PositionSide.LONG, alt, btc, cfg))
        assertNull(ProfitGuards.checkRelativeStrengthGuard("BTCUSDT", PositionSide.LONG, alt, btc, cfg))
    }

    @Test
    fun makerTpReducesRoundTripCost() {
        val onCfg = BotConfig(makerTpEnabled = true)
        val offCfg = BotConfig(makerTpEnabled = false)
        assertTrue(SizingUtils.winRoundTripCost(onCfg) < SizingUtils.winRoundTripCost(offCfg))
        assertTrue(SizingUtils.lossRoundTripCost(onCfg) > SizingUtils.winRoundTripCost(onCfg))
        assertEquals(0, SizingUtils.effectiveRoundTripCost(onCfg).compareTo(SizingUtils.lossRoundTripCost(onCfg)))
    }

    @Test
    fun runnerModeDelaysPartialTpTo15RAndExtendsTpAndTrailOnHighAdx() {
        val stdCfg = BotConfig(runnerModeEnabled = false)
        val runCfg = BotConfig(runnerModeEnabled = true)
        val plan = ExitPlan(slPct = 0.01, tpPct = 0.016)
        val entry = BigDecimal("100")

        assertTrue(SizingUtils.reachedPartialTp(PositionSide.LONG, entry, BigDecimal("101.1"), plan, stdCfg))
        assertFalse(SizingUtils.reachedPartialTp(PositionSide.LONG, entry, BigDecimal("101.1"), plan, runCfg))
        assertTrue(SizingUtils.reachedPartialTp(PositionSide.LONG, entry, BigDecimal("101.5"), plan, runCfg))

        assertEquals(0, BigDecimal("0.35").compareTo(ProfitGuards.partialTpQty(BigDecimal("1.00"), BigDecimal("0.01"), runCfg)))
        assertEquals(0, BigDecimal("0.50").compareTo(ProfitGuards.partialTpQty(BigDecimal("1.00"), BigDecimal("0.01"), stdCfg)))

        val extended = ProfitGuards.applyRunnerPlan(plan, adx = 32.0, cfg = runCfg)
        assertTrue(extended.tpPct > plan.tpPct)

        val stdTrail = SizingUtils.computeTrailingStop(PositionSide.LONG, 105.0, BigDecimal("100.0"), 0.005, BigDecimal("0.01"), stdCfg, adx = 32.0)!!
        val runTrail = SizingUtils.computeTrailingStop(PositionSide.LONG, 105.0, BigDecimal("100.0"), 0.005, BigDecimal("0.01"), runCfg, adx = 32.0)!!
        assertTrue(runTrail < stdTrail)
    }

    @Test
    fun freeRollExcludesBreakevenSlotsAndEvBoostClampsProperly() {
        val beSlot = PositionSlot(
            key = "BTCUSDT:LONG", symbol = "BTCUSDT", side = PositionSide.LONG, status = SlotStatus.OPEN,
            strategy = StrategyId.TREND, clientOrderId = "c1", openTimeMs = 0L,
            plan = ExitPlan(0.01, 0.02, breakevenMoved = true), riskUsdt = BigDecimal("10")
        )
        val openSlot = beSlot.copy(key = "ETHUSDT:LONG", symbol = "ETHUSDT", plan = ExitPlan(0.01, 0.02, breakevenMoved = false), riskUsdt = BigDecimal("12"))
        val slots = listOf(beSlot, openSlot)

        assertEquals(0, ProfitGuards.computeEffectiveOpenRisk(slots, BotConfig(freeRollRiskEnabled = false)).compareTo(BigDecimal("22")))
        assertEquals(0, ProfitGuards.computeEffectiveOpenRisk(slots, BotConfig(freeRollRiskEnabled = true)).compareTo(BigDecimal("12")))

        assertEquals(0, ProfitGuards.applyEvBoost(BigDecimal.ONE, 1.20, BotConfig(freeRollRiskEnabled = false)).compareTo(BigDecimal.ONE))
        assertTrue(ProfitGuards.applyEvBoost(BigDecimal.ONE, 1.20, BotConfig(freeRollRiskEnabled = true)) > BigDecimal("1.19"))
        assertTrue(ProfitGuards.applyEvBoost(BigDecimal("1.30"), 1.50, BotConfig(freeRollRiskEnabled = true)) <= BigDecimal("1.45"))
    }

    @Test
    fun mfeMaeAndAnalyticsDiagnosticsComputeCorrectly() {
        val p0 = ExitPlan(0.01, 0.02)
        val p1 = ProfitGuards.updateMfeMae(p0, PositionSide.LONG, BigDecimal("100"), BigDecimal("102"))
        val p2 = ProfitGuards.updateMfeMae(p1, PositionSide.LONG, BigDecimal("100"), BigDecimal("99"))
        assertEquals(2.0, p2.mfePct, 0.01)
        assertEquals(1.0, p2.maePct, 0.01)

        val trades = listOf(
            ClosedTradeRecord("1", BotMode.PAPER, "BTCUSDT", PositionSide.LONG, StrategyId.TREND, 1, 1.0, 100.0, 102.0, 1.8, 0.2, 0L, 1000L, "tp", slPct = 0.01, tpPct = 0.02, mfePct = 2.0, maePct = 0.5),
            ClosedTradeRecord("2", BotMode.PAPER, "ETHUSDT", PositionSide.LONG, StrategyId.MOMENTUM, 1, 1.0, 100.0, 99.0, -1.2, 0.2, 0L, 2000L, "sl", slPct = 0.01, tpPct = 0.02, mfePct = 0.4, maePct = 1.0)
        )
        val a = AnalyticsCalculator.compute(trades, 1000.0)
        assertEquals(1.2, a.avgMfePct, 0.01)
        assertEquals(0.75, a.avgMaePct, 0.01)
        assertEquals((0.4 / 1.8) * 100.0, a.feeDragPct, 0.1)
        assertEquals(0.3, a.expectancyR, 0.01)
    }

    @Test
    fun forceOrderCascadeBlocksExtremeSqueezeAndBoostsReversals() {
        val cfg = BotConfig(orderflowFilterEnabled = true)
        val squeezeShort = OrderflowSnapshot("BTCUSDT", liqShortUsd1m = 120_000.0)
        assertNotNull(ProfitGuards.checkOrderflowGuard(PositionSide.SHORT, squeezeShort, cfg))

        val flushLong = OrderflowSnapshot("ETHUSDT", liqLongUsd1m = 65_000.0)
        assertEquals(0, BigDecimal("1.12").compareTo(ProfitGuards.liquidationBoost(PositionSide.LONG, StrategyId.LIQUIDITY_SWEEP, flushLong, cfg)))
        assertEquals(0, BigDecimal.ONE.compareTo(ProfitGuards.liquidationBoost(PositionSide.LONG, StrategyId.TREND, flushLong, cfg)))
    }

    @Test
    fun hedgeModeLimitTpParamsOmitsReduceOnly() {
        val p = HedgeModeParams.limitTpParams("BTCUSDT", PositionSide.LONG, BigDecimal("0.01"), BigDecimal("100000"), "LT1")
        assertEquals("LIMIT", p["type"])
        assertEquals("SELL", p["side"])
        assertEquals("LONG", p["positionSide"])
        assertEquals("GTC", p["timeInForce"])
        assertNull(p["reduceOnly"])
    }
}

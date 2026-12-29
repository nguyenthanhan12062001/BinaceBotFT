package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.EngineState
import com.nexo.binance.core.model.ExchangeFilter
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

class ConvictionAndAiScaleTest {

    private fun bar(idx: Int, open: Double, high: Double, low: Double, close: Double, atrPct: Double = 0.005): AnalyzedCandle =
        AnalyzedCandle(
            candle = Candle(idx * 900_000L, open, high, low, close, 100.0, (idx + 1) * 900_000L - 1),
            fastEma = close,
            slowEma = close * 0.995,
            rsi = 55.0,
            volumeAvg = 100.0,
            atr = close * atrPct,
            atrPct = atrPct,
            plusDi = 24.0,
            minusDi = 14.0,
            adx = 24.0,
            bbMid = close,
            bbUpper = close * 1.01,
            bbLower = close * 0.99
        )

    @Test
    fun convictionScorerPullsTpInsideObstacleAndScoresHighWithConsensusAndFlow() {
        val cfg = BotConfig(signalInterval = "15m")
        val frame = (0 until 32).map { i ->
            val h = if (i == 15) 101.4 else 100.6
            bar(i, 100.0, h, 99.4, 100.0)
        }
        val btc = listOf(TrendCandle(Candle(0L, 60000.0, 60500.0, 59800.0, 60400.0, 1000.0, 100L), trendEma = 59900.0, slope = 5.0))
        val flow = OrderflowSnapshot(symbol = "ETHUSDT", takerBuySellRatio = 1.15, oiChangePct = 1.4)
        // Base TP 2.0% exceeds 1.4% swing high -> should pull TP inside (1.4% * 0.9 = 1.26%) while still > 1.25R & > 2.5*cost
        val plan = ExitPlan(slPct = 0.007, tpPct = 0.020)
        val out = ConvictionScorer.evaluate(
            side = PositionSide.LONG,
            strategy = StrategyId.TREND,
            regimeWeight = 1.35,
            isQuietRegime = false,
            consensusCount = 2,
            signalFrame = frame,
            plan = plan,
            btcTrend = btc,
            flow = flow,
            cfg = cfg
        )
        assertTrue(out.allowEntry)
        assertTrue(out.score >= 85)
        assertEquals(1.30, out.riskScale, 1e-6)
        assertNotNull(out.adjustedTpPct)
        assertEquals(0.0126, out.adjustedTpPct!!, 0.0005)
        assertEquals(out.adjustedTpPct!!, ConvictionScorer.applyAdjustedTp(plan, out).tpPct, 1e-9)
    }

    @Test
    fun convictionScorerRejectsWeakEntryTooCloseToSwingWallAgainstBtc() {
        val cfg = BotConfig(signalInterval = "15m")
        val frame = (0 until 32).map { i -> bar(i, 100.0, 100.2, 99.5, 100.0) }
        val btc = listOf(TrendCandle(Candle(0L, 60000.0, 60200.0, 59500.0, 59600.0, 1000.0, 100L), trendEma = 60200.0, slope = -5.0))
        val plan = ExitPlan(slPct = 0.008, tpPct = 0.016)
        val out = ConvictionScorer.evaluate(
            side = PositionSide.LONG,
            strategy = StrategyId.MOMENTUM,
            regimeWeight = 0.0,
            isQuietRegime = false,
            consensusCount = 1,
            signalFrame = frame,
            plan = plan,
            btcTrend = btc,
            flow = null,
            cfg = cfg
        )
        assertFalse(out.allowEntry)
        assertTrue(out.score < 50)
    }

    @Test
    fun aiEntrySizingV2AllowsUpTo135BoostWhenWithinMarginAndBetaCaps() {
        val cfg = BotConfig(
            leverage = 5,
            maxMarginFraction = BigDecimal("0.30"),
            maxOpenRiskPct = BigDecimal("0.05"),
            maxPortfolioMarginPct = BigDecimal("0.60"),
            maxPortfolioBetaRiskPct = BigDecimal("0.04")
        )
        val riskMgr = PortfolioRiskManager(cfg.maxOpenRiskPct, cfg.maxPortfolioMarginPct, cfg.maxSameSidePositions, cfg.correlationPenalty)
        val filter = ExchangeFilter("ETHUSDT", BigDecimal("0.001"), BigDecimal("0.001"), BigDecimal("100"), BigDecimal("0.01"), BigDecimal("5"))
        val price = BigDecimal("1000")
        val equity = BigDecimal("2000")
        val baseQty = BigDecimal("0.500")
        val floorQty = BigDecimal("0.010")
        val current = SizedEntryMetrics(
            mult = BigDecimal("1.0"),
            qty = BigDecimal("0.500"),
            notional = BigDecimal("500"),
            risk = BigDecimal("5"),
            margin = BigDecimal("100")
        )
        val boosted = AiEntrySizingHelper.applyAiRiskScaleV2(
            current = current, aiScaleRaw = 1.6, strategy = StrategyId.TREND,
            symbol = "ETHUSDT", side = PositionSide.LONG,
            openSlotsBeta = emptyList(), betaBySymbol = mapOf("ETHUSDT" to 1.2),
            baseQty = baseQty, floorQty = floorQty, price = price, slPct = 0.01,
            equity = equity, currentRisk = BigDecimal.ZERO, currentMargin = BigDecimal.ZERO,
            sameSideCount = 0, filter = filter, cfg = cfg, riskMgr = riskMgr
        )
        assertTrue(boosted.qty > current.qty)
        assertEquals(0, BigDecimal("1.35").compareTo(boosted.mult))

        // Hard beta cap tight -> boost should be rejected and original kept
        val tightBeta = AiEntrySizingHelper.applyAiRiskScaleV2(
            current = current, aiScaleRaw = 1.35, strategy = StrategyId.TREND,
            symbol = "ETHUSDT", side = PositionSide.LONG,
            openSlotsBeta = listOf(Triple("SOLUSDT", PositionSide.LONG, BigDecimal("50"))),
            betaBySymbol = mapOf("ETHUSDT" to 1.5, "SOLUSDT" to 1.5),
            baseQty = baseQty, floorQty = floorQty, price = price, slPct = 0.01,
            equity = equity, currentRisk = BigDecimal("50"), currentMargin = BigDecimal("100"),
            sameSideCount = 1, filter = filter, cfg = cfg, riskMgr = riskMgr
        )
        assertEquals(0, current.qty.compareTo(tightBeta.qty))
    }

    @Test
    fun scopedCooldownLocksOnlyLosingSymbolStrategyPair() {
        val cfg = BotConfig(signalInterval = "15m", cooldownMinutesOverride = 30, antiCrowdMode = false)
        val slot = PositionSlot(
            key = "BTCUSDT:LONG", symbol = "BTCUSDT", side = PositionSide.LONG,
            status = SlotStatus.OPEN, strategy = StrategyId.MEAN_REVERSION,
            clientOrderId = "c1", openTimeMs = 1_000L,
            plan = ExitPlan(0.01, 0.02)
        )
        var st = EngineState()
        st = TradingEnginePipelineHelper.applyScopedCooldownsOnClose(st, slot, BigDecimal("-5"), 1_000_000L, cfg) { _, _, _, _ -> }
        assertFalse(TradingEnginePipelineHelper.isCooldownBlocked(st, "BTCUSDT", StrategyId.MEAN_REVERSION, 1_000_100L, "SIDEWAY", {}, { _, _, _, _ -> }))

        // Second loss locks BTCUSDT:mean_reversion, leaving BTCUSDT:trend & ETHUSDT:mean_reversion unblocked
        st = TradingEnginePipelineHelper.applyScopedCooldownsOnClose(st, slot, BigDecimal("-5"), 2_000_000L, cfg) { _, _, _, _ -> }
        assertTrue(TradingEnginePipelineHelper.isCooldownBlocked(st, "BTCUSDT", StrategyId.MEAN_REVERSION, 2_000_100L, "SIDEWAY", {}, { _, _, _, _ -> }))
        assertFalse(TradingEnginePipelineHelper.isCooldownBlocked(st, "BTCUSDT", StrategyId.TREND, 2_000_100L, "TRENDING", {}, { _, _, _, _ -> }))
        assertFalse(TradingEnginePipelineHelper.isCooldownBlocked(st, "ETHUSDT", StrategyId.MEAN_REVERSION, 2_000_100L, "SIDEWAY", {}, { _, _, _, _ -> }))
    }

    @Test
    fun antiCrowdHardStructureGuardAllowsTightBoxWhileBlockingOverstretch() {
        val cfg = BotConfig(antiCrowdMode = true)
        val tightRange = (0 until 15).map { i -> bar(i, 99.85, 100.3, 99.7, 100.15, atrPct = 0.005) }
        assertNull(ProfitGuards.checkAntiCrowdHardStructureGuard(tightRange, cfg))

        val stretched = tightRange.dropLast(1) + bar(14, 100.0, 101.2, 99.9, 101.1, atrPct = 0.005).copy(fastEma = 100.0, atr = 0.5)
        assertNotNull(ProfitGuards.checkAntiCrowdHardStructureGuard(stretched, cfg))
    }
}

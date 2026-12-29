package com.nexo.binance.core.engine

import com.nexo.binance.core.common.Indicators
import com.nexo.binance.core.model.AiEntryDecision
import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.EngineState
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import kotlin.math.sin

class UnifiedQuantTest {

    private fun makeSeries(count: Int, base: Double, amp: Double, drift: Double = 0.0, altAmp: Double = 1.0): List<Candle> {
        var px = base
        return (0 until count).map { i ->
            val ts = 1_700_000_000_000L + i * 900_000L
            val move = (sin(i * 0.35) * amp * altAmp) + drift
            val open = px
            val close = (px + move).coerceAtLeast(1.0)
            px = close
            Candle(
                openTimeMs = ts,
                open = open,
                high = maxOf(open, close) * 1.003,
                low = minOf(open, close) * 0.997,
                close = close,
                volume = 1_000.0 + (i % 7) * 120.0,
                closeTimeMs = ts + 899_999L
            )
        }
    }

    @Test
    fun betaCalculationAndRiskCapBlockCorrelatedStacking() {
        val btc = makeSeries(40, 60_000.0, 600.0)
        val highBetaAlt = makeSeries(40, 100.0, 1.0, altAmp = 2.0)
        val betaMap = InstitutionalRisk.computeBetaMap(mapOf("BTCUSDT" to btc, "SOLUSDT" to highBetaAlt))

        assertEquals(1.0, betaMap["BTCUSDT"] ?: 0.0, 0.01)
        assertTrue("Expected correlated alt beta >= 1.5, got ${betaMap["SOLUSDT"]}", (betaMap["SOLUSDT"] ?: 0.0) >= 1.5)

        val existing = listOf(Triple("BTCUSDT", PositionSide.LONG, BigDecimal("20")))
        val blockReason = InstitutionalRisk.checkBetaWeightedRiskCap(
            candidateSymbol = "SOLUSDT",
            candidateSide = PositionSide.LONG,
            candidateRiskUsdt = BigDecimal("10"),
            openSlots = existing,
            betaBySymbol = betaMap,
            equity = BigDecimal("1000"),
            maxPortfolioBetaRiskPct = BigDecimal("0.03")
        )
        assertNotNull("Expected high-beta correlated stacking to be blocked", blockReason)

        val hedgeReason = InstitutionalRisk.checkBetaWeightedRiskCap(
            candidateSymbol = "SOLUSDT",
            candidateSide = PositionSide.SHORT,
            candidateRiskUsdt = BigDecimal("10"),
            openSlots = existing,
            betaBySymbol = betaMap,
            equity = BigDecimal("1000"),
            maxPortfolioBetaRiskPct = BigDecimal("0.03")
        )
        assertNull("Expected opposite-side hedge to reduce net beta risk", hedgeReason)
    }

    @Test
    fun liquidationBufferRejectsHighLeverageTightBuffer() {
        // 50x leverage => ~1.5% liq distance; 1% SL => ratio 1.5 < 2.0 (blocked)
        assertNotNull(InstitutionalRisk.checkLiquidationBuffer(slPct = 0.01, leverage = 50, minBufferRatio = 2.0))
        // 10x leverage => ~9.5% liq distance; 1% SL => ratio 9.5 >= 2.0 (allowed)
        assertNull(InstitutionalRisk.checkLiquidationBuffer(slPct = 0.01, leverage = 10, minBufferRatio = 2.0))
    }

    @Test
    fun simulatedExchangeEnforcesCrossThroughMakerAndNoLookahead() = runBlocking {
        var nowMs = 1_000L
        val sim = SimulatedExchange(
            balance = BigDecimal("1000"),
            takerFeeRate = BigDecimal("0.0005"),
            makerFeeRate = BigDecimal("0.0002"),
            slippageRate = BigDecimal("0.0001"),
            clockMs = { nowMs }
        )
        // Bar touches 100.0 exactly (does NOT strictly cross below 100.0) => EXPIRED
        sim.advanceBar("BTCUSDT", Candle(1_000L, 102.0, 103.0, 100.0, 101.0, 100.0, 1_999L))
        val touchStatus = sim.limitMakerEntry("BTCUSDT", PositionSide.LONG, BigDecimal("1"), BigDecimal("100"), "M1")
        assertEquals("EXPIRED", touchStatus)
        assertEquals(1, sim.missedMakerEntries)

        // Bar strictly crosses below 100.0 (low = 99.5) => FILLED
        sim.advanceBar("BTCUSDT", Candle(2_000L, 101.0, 102.0, 99.5, 100.5, 100.0, 2_999L))
        val crossStatus = sim.limitMakerEntry("BTCUSDT", PositionSide.LONG, BigDecimal("1"), BigDecimal("100"), "M2")
        assertEquals("FILLED", crossStatus)

        // Place SL on current bar timestamp => must NOT trigger on the same bar
        nowMs = 2_000L
        sim.protectWithQty("BTCUSDT", PositionSide.LONG, "STOP_MARKET", BigDecimal("99.8"), BigDecimal("1"), "SL1")
        sim.advanceBar("BTCUSDT", Candle(2_000L, 100.5, 101.0, 99.0, 100.0, 100.0, 2_999L))
        assertEquals(1, sim.positions().size)

        // Next bar strictly after placement => SL triggers BEFORE TP
        nowMs = 3_000L
        sim.protectWithQty("BTCUSDT", PositionSide.LONG, "TAKE_PROFIT_MARKET", BigDecimal("101.0"), BigDecimal("1"), "TP1")
        sim.advanceBar("BTCUSDT", Candle(4_000L, 100.0, 105.0, 95.0, 100.0, 100.0, 4_999L))
        assertEquals(0, sim.positions().size)
        val res = sim.tradeResult("BTCUSDT", PositionSide.LONG, "M2", 0L)
        assertNotNull(res)
        assertTrue("SL must resolve before TP on ambiguous bar", res!!.netPnl < BigDecimal.ZERO)
    }

    @Test
    fun unifiedBacktestRunnerDrivesRealEngine() = runBlocking {
        val btc = makeSeries(120, 60_000.0, 700.0)
        val cfg = BacktestConfig(
            symbols = listOf("BTCUSDT"),
            signalInterval = "15m",
            strategies = setOf(StrategyId.TREND, StrategyId.MOMENTUM),
            startBalance = 2_000.0,
            botConfig = BotConfig(mode = BotMode.PAPER, leverage = 5, maxMarginFraction = BigDecimal("0.20"))
        )
        val (result, _) = UnifiedBacktestRunner.run(cfg, mapOf("BTCUSDT" to btc))
        assertTrue("Equity curve should be populated", result.equityCurve.isNotEmpty())
        assertEquals(result.equityCurve.size, result.buyAndHoldCurve.size)
    }

    @Test
    fun performanceScreenerComputesCiAndRecommendations() {
        val fewTrades = (1..5).map { idx ->
            ClosedTradeRecord(
                id = "s_$idx", mode = BotMode.PAPER, symbol = "BTCUSDT", side = PositionSide.LONG, strategy = StrategyId.TREND,
                consensusCount = 1, qty = 0.01, entryPrice = 100.0, exitPrice = 102.0,
                netPnl = 1.0, feeUsdt = 0.1, openTimeMs = idx * 1000L, closeTimeMs = idx * 1000L + 60_000L,
                exitReason = "TP", signalInterval = "15m", slPct = 0.01, regime = "TREND_UP"
            )
        }
        val fewRows = PerformanceScreener.screenTrades(fewTrades)
        assertEquals(1, fewRows.size)
        assertEquals("CHƯA ĐỦ MẪU", fewRows.first().recommendation)

        val winningTrades = (1..25).map { idx ->
            ClosedTradeRecord(
                id = "w_$idx", mode = BotMode.PAPER, symbol = "ETHUSDT", side = PositionSide.LONG, strategy = StrategyId.MOMENTUM,
                consensusCount = 2, qty = 1.0, entryPrice = 100.0, exitPrice = if (idx % 3 == 0) 99.0 else 102.5,
                netPnl = if (idx % 3 == 0) -0.8 else 2.2, feeUsdt = 0.1, openTimeMs = idx * 1000L, closeTimeMs = idx * 1000L + 60_000L,
                exitReason = "TP", signalInterval = "15m", slPct = 0.01, regime = "TREND_UP"
            )
        }
        val winRows = PerformanceScreener.screenTrades(winningTrades)
        assertEquals("GIỮ", winRows.first().recommendation)
        assertTrue(winRows.first().ci95LowR > 0.0)

        val losingTrades = (1..25).map { idx ->
            ClosedTradeRecord(
                id = "l_$idx", mode = BotMode.PAPER, symbol = "SOLUSDT", side = PositionSide.SHORT, strategy = StrategyId.MEAN_REVERSION,
                consensusCount = 1, qty = 1.0, entryPrice = 100.0, exitPrice = 101.0,
                netPnl = if (idx % 5 == 0) 0.5 else -1.5, feeUsdt = 0.1, openTimeMs = idx * 1000L, closeTimeMs = idx * 1000L + 60_000L,
                exitReason = "SL", signalInterval = "15m", slPct = 0.01, regime = "SIDEWAY"
            )
        }
        val loseRows = PerformanceScreener.screenTrades(losingTrades)
        assertEquals("TẮT", loseRows.first().recommendation)
        assertTrue(loseRows.first().ci95HighR < 0.0)
    }

    @Test
    fun onCandleNonBlockingRunsAdvisorOutsideMutex() = runBlocking {
        val mutex = Mutex()
        var advisorSawLockHeld = true
        val sim = SimulatedExchange(
            balance = BigDecimal("2000"),
            takerFeeRate = BigDecimal("0.0005"),
            makerFeeRate = BigDecimal("0.0002"),
            slippageRate = BigDecimal("0.0001"),
            clockMs = { 1_700_000_000_000L }
        )
        val filters = mapOf(
            "BTCUSDT" to ExchangeFilter("BTCUSDT", BigDecimal("0.001"), BigDecimal("0.001"), BigDecimal("1000"), BigDecimal("0.01"), BigDecimal("5"))
        )
        var state = EngineState(
            dayUtc = "2026-12-29",
            dayStartEquity = BigDecimal("2000"),
            weekStartEquity = BigDecimal("2000"),
            peakEquity = BigDecimal("2000"),
            equityBaselineInitialized = true
        )
        val engine = TradingEngine(
            exchange = sim,
            filtersProvider = { filters },
            configProvider = { BotConfig(mode = BotMode.PAPER, leverage = 5) },
            initialState = state,
            onStateChanged = { state = it },
            onTradeClosed = {},
            onLog = { _, _, _, _ -> },
            nowMs = { 1_700_000_000_000L },
            entryAdvisor = { _, _, _, _, _ ->
                advisorSawLockHeld = mutex.isLocked
                AiEntryDecision(allow = false, reasonVi = "test block")
            }
        )
        val candles = Indicators.analyzeSignal(makeSeries(80, 60_000.0, 900.0, drift = 180.0))
        engine.onCandleNonBlocking("BTCUSDT", candles, null, pauseNewEntries = false, stateMutex = mutex)
        assertTrue("Mutex must not remain locked after onCandleNonBlocking", !mutex.isLocked)
        if (!advisorSawLockHeld) {
            assertNull(state.haltReason)
        }
    }
}

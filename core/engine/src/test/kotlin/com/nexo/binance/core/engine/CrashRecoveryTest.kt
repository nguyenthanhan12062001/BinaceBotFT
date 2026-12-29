package com.nexo.binance.core.engine

import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.EngineState
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.ProtectionOrder
import com.nexo.binance.core.model.SlotStatus
import com.nexo.binance.core.model.StrategyId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import kotlin.math.sin

class CrashRecoveryTest {

    private class FaultyExchange : ExchangeClient {
        var marketCalls = 0
        var positionsCalls = 0
        var statusError: Exception? = null
        var positionsError: Exception? = null
        val openMap = mutableMapOf<Pair<String, PositionSide>, Pair<BigDecimal, BigDecimal>>()
        val prots = mutableListOf<ProtectionOrder>()

        override suspend fun setup() = Unit
        override suspend fun price(symbol: String): BigDecimal = BigDecimal("100")
        override suspend fun equityBalance(): BigDecimal = BigDecimal("1000")
        override suspend fun positions(): Map<Pair<String, PositionSide>, Pair<BigDecimal, BigDecimal>> {
            positionsCalls++
            positionsError?.let { throw it }
            return openMap.toMap()
        }
        override suspend fun market(symbol: String, side: PositionSide, qty: BigDecimal, clientOrderId: String, close: Boolean) {
            marketCalls++
        }
        override suspend fun orderStatus(symbol: String, clientOrderId: String): String? {
            statusError?.let { throw it }
            return null
        }
        override suspend fun orderStatusInfo(symbol: String, clientOrderId: String): OrderStatusInfo? {
            statusError?.let { throw it }
            return null
        }
        override suspend fun cancelOrder(symbol: String, clientOrderId: String) = Unit
        override suspend fun protections(symbol: String, side: PositionSide): List<ProtectionOrder> =
            prots.filter { it.symbol == symbol && it.side == side }
        override suspend fun protect(symbol: String, side: PositionSide, orderType: String, triggerPrice: BigDecimal, clientAlgoId: String) {
            prots += ProtectionOrder(clientAlgoId, symbol, side, orderType, triggerPrice, clientAlgoId)
        }
        override suspend fun cancelProtection(symbol: String, orderId: String) {
            prots.removeAll { it.id == orderId }
        }
        override suspend fun tradeResult(symbol: String, side: PositionSide, clientOrderId: String, sinceMs: Long): TradeFillSummary? = null
    }

    @Test
    fun openingSlotWithAmbiguousOrderStatusDoesNotResendDuplicateMarketOrder() = runBlocking {
        val ex = FaultyExchange().apply {
            statusError = ExchangeException.Ambiguous("HTTP 503 unknown error")
        }
        val openingSlot = PositionSlot(
            key = "BTCUSDT_LONG",
            symbol = "BTCUSDT",
            side = PositionSide.LONG,
            status = SlotStatus.OPENING,
            strategy = StrategyId.TREND,
            clientOrderId = "CID-RECOVER-1",
            openTimeMs = 1_000L,
            qty = BigDecimal("0.1"),
            entryPrice = BigDecimal("100"),
            markPrice = BigDecimal("100"),
            plan = ExitPlan(slPct = 0.01, tpPct = 0.02)
        )
        var state = EngineState(
            dayUtc = "2026-12-29",
            dayStartEquity = BigDecimal("1000"),
            peakEquity = BigDecimal("1000"),
            equityBaselineInitialized = true,
            slots = mapOf(openingSlot.key to openingSlot)
        )
        val filter = ExchangeFilter("BTCUSDT", BigDecimal("0.001"), BigDecimal("0.001"), BigDecimal("100"), BigDecimal("0.01"), BigDecimal("5"))
        val engine = TradingEngine(
            exchange = ex,
            filtersProvider = { mapOf("BTCUSDT" to filter) },
            configProvider = { BotConfig(mode = BotMode.TESTNET) },
            initialState = state,
            onStateChanged = { state = it },
            onTradeClosed = {},
            onLog = { _, _, _, _ -> },
            nowMs = { 5_000L }
        )

        // Must NOT throw and must NOT resend any market order
        engine.manage()
        assertEquals(0, ex.marketCalls)
        assertTrue(state.slots.containsKey("BTCUSDT_LONG"))
    }

    @Test
    fun prolongedNetworkOutageHaltsAtThirdStrikeAndRecoversAfterClear() = runBlocking {
        val ex = FaultyExchange().apply {
            positionsError = ExchangeException.Ambiguous("HTTP 408 timeout")
        }
        val alerts = mutableListOf<String>()
        var state = EngineState(
            dayUtc = "2026-12-29",
            dayStartEquity = BigDecimal("1000"),
            peakEquity = BigDecimal("1000"),
            equityBaselineInitialized = true
        )
        val engine = TradingEngine(
            exchange = ex,
            filtersProvider = { emptyMap() },
            configProvider = { BotConfig(mode = BotMode.TESTNET) },
            initialState = state,
            onStateChanged = { state = it },
            onTradeClosed = {},
            onLog = { _, _, _, _ -> },
            onHaltAlert = { alerts += it }
        )

        engine.manage()
        engine.manage()
        assertNull(state.haltReason)
        engine.manage()
        assertNotNull(state.haltReason)
        assertEquals(1, alerts.size)

        // Network returns + user clears halt
        ex.positionsError = null
        engine.clearHalt()
        engine.manage()
        assertNull(state.haltReason)
        assertTrue(state.consecutiveReconcileErrors.isEmpty())
    }

    @Test
    fun resetLossStreakClearsStreakAndCooldownsWithoutTouchingPeakOrHalt() = runBlocking {
        var state = EngineState(
            mode = BotMode.TESTNET,
            peakEquity = BigDecimal("2500"),
            haltReason = "kept",
            consecutiveLosses = 3,
            cooldownUntilMs = 9_999_999L,
            symbolCooldowns = mapOf("BTCUSDT" to 9_999_999L),
            strategyCooldowns = mapOf("trend" to 9_999_999L)
        )
        val engine = TradingEngine(
            exchange = FaultyExchange(),
            filtersProvider = { emptyMap() },
            configProvider = { BotConfig(mode = BotMode.TESTNET) },
            initialState = state,
            onStateChanged = { state = it },
            onTradeClosed = {},
            onLog = { _, _, _, _ -> }
        )

        engine.resetLossStreakAndCooldowns()
        assertEquals(0, state.consecutiveLosses)
        assertEquals(0L, state.cooldownUntilMs)
        assertTrue(state.symbolCooldowns.isEmpty())
        assertTrue(state.strategyCooldowns.isEmpty())
        assertEquals(0, state.peakEquity.compareTo(BigDecimal("2500")))
        assertEquals("kept", state.haltReason)
    }

    @Test
    fun executionFeedbackComputesSlippagePercentilesAndMakerFillRate() {
        val trades = (1..10).map { i ->
            ClosedTradeRecord(
                id = "t_$i",
                mode = BotMode.TESTNET,
                symbol = if (i <= 5) "BTCUSDT" else "ETHUSDT",
                side = PositionSide.LONG,
                strategy = StrategyId.TREND,
                consensusCount = 1,
                qty = 1.0,
                entryPrice = 100.0 + i * 0.01,
                exitPrice = 101.0,
                netPnl = 0.5,
                feeUsdt = 0.1,
                openTimeMs = i * 1000L,
                closeTimeMs = i * 1000L + 60_000L,
                exitReason = "TP",
                expectedPrice = 100.0,
                slippagePct = i * 0.01
            )
        }
        val report = ExecutionFeedback.summarize(trades, makerFills = 7, makerAttempts = 10)
        assertEquals(10, report.sampleCount)
        assertEquals(0.05, report.p50SlippagePct, 0.001)
        assertEquals(0.08, report.p75SlippagePct, 0.001)
        assertEquals(0.09, report.p90SlippagePct, 0.001)
        assertEquals(70.0, report.makerFillRatePct ?: 0.0, 0.01)
        assertEquals(0, BigDecimal("0.00080").compareTo(report.recommendedSlippageRate()))
        assertEquals(0.04, report.bySymbolP75Pct["BTCUSDT"] ?: 0.0, 0.001)
    }

    @Test
    fun unifiedBacktestRunnerFlagsHistoricalFundingWhenProvided() = runBlocking {
        var px = 60_000.0
        val start = 1_700_000_000_000L
        val candles = (0 until 90).map { i ->
            val ts = start + i * 900_000L
            val open = px
            val close = px + sin(i * 0.4) * 500.0
            px = close
            Candle(ts, open, maxOf(open, close) * 1.003, minOf(open, close) * 0.997, close, 1000.0, ts + 899_999L)
        }
        val funding = listOf(
            (start + 50 * 900_000L + 10_000L) to 0.0001,
            (start + 70 * 900_000L + 10_000L) to -0.0002
        )
        val cfg = BacktestConfig(
            symbols = listOf("BTCUSDT"),
            signalInterval = "15m",
            strategies = setOf(StrategyId.TREND),
            startBalance = 2_000.0,
            botConfig = BotConfig(mode = BotMode.PAPER, leverage = 5)
        )
        val (res, _) = UnifiedBacktestRunner.run(cfg, mapOf("BTCUSDT" to candles), mapOf("BTCUSDT" to funding))
        assertTrue(res.quantMetrics.historicalFundingUsed)
    }
}

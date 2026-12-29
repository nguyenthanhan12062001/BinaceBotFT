package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.EngineState
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.ProtectionOrder
import com.nexo.binance.core.model.SlotStatus
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TimeframeProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class ReconcileSyncTest {

    private class FakeSyncExchange : ExchangeClient {
        val fakePositions = linkedMapOf<Pair<String, PositionSide>, Pair<BigDecimal, BigDecimal>>()
        val fakePrices = mutableMapOf<String, BigDecimal>()
        val fakeProtections = mutableListOf<ProtectionOrder>()
        val canceledProtectionIds = mutableListOf<String>()
        var nextTradeResult: TradeFillSummary? = null

        override suspend fun setup() = Unit
        override suspend fun price(symbol: String): BigDecimal = fakePrices[symbol] ?: BigDecimal("100")
        override suspend fun equityBalance(): BigDecimal = BigDecimal("5000")
        override suspend fun positions(): Map<Pair<String, PositionSide>, Pair<BigDecimal, BigDecimal>> = fakePositions.toMap()
        override suspend fun market(symbol: String, side: PositionSide, qty: BigDecimal, clientOrderId: String, close: Boolean) {
            if (close) fakePositions.remove(symbol to side)
        }
        override suspend fun orderStatus(symbol: String, clientOrderId: String): String? = null
        override suspend fun protections(symbol: String, side: PositionSide): List<ProtectionOrder> =
            fakeProtections.filter { it.symbol == symbol && it.side == side }
        override suspend fun protect(symbol: String, side: PositionSide, orderType: String, triggerPrice: BigDecimal, clientAlgoId: String) {
            fakeProtections += ProtectionOrder(
                id = "P-${fakeProtections.size + 1}",
                symbol = symbol,
                side = side,
                type = orderType,
                triggerPrice = triggerPrice,
                clientAlgoId = clientAlgoId
            )
        }
        override suspend fun cancelProtection(symbol: String, orderId: String) {
            canceledProtectionIds += orderId
            fakeProtections.removeAll { it.id == orderId }
        }
        override suspend fun cancelOrder(symbol: String, clientOrderId: String) = Unit
        override suspend fun tradeResult(symbol: String, side: PositionSide, clientOrderId: String, sinceMs: Long): TradeFillSummary? =
            nextTradeResult
    }

    @Test
    fun manage_consolidatesMultipleForeignPositionsIntoSingleHaltReason() = runBlocking {
        val ex = FakeSyncExchange().apply {
            fakePositions["LINKUSDT" to PositionSide.SHORT] = BigDecimal("147.3") to BigDecimal("7.557")
            fakePositions["BTCUSDT" to PositionSide.SHORT] = BigDecimal("0.0925") to BigDecimal("49169.92")
        }
        var state = EngineState(dayUtc = "2026-12-29", dayStartEquity = BigDecimal("5000"), peakEquity = BigDecimal("5000"))
        val engine = TradingEngine(
            exchange = ex,
            filtersProvider = { emptyMap() },
            configProvider = { BotConfig() },
            initialState = state,
            onStateChanged = { state = it },
            onTradeClosed = {},
            onLog = { _, _, _, _ -> }
        )

        engine.manage()
        assertEquals("foreign position BTCUSDT:SHORT,LINKUSDT:SHORT", state.haltReason)
    }

    @Test
    fun finalizeSlot_preservesProtectionsAndSlotWithin60sGraceWhenTradeResultIsNull() = runBlocking {
        val ex = FakeSyncExchange().apply {
            fakeProtections += ProtectionOrder("SL-1", "NEARUSDT", PositionSide.LONG, "STOP_MARKET", BigDecimal("1.40"), "FVB7-SL-1")
            fakeProtections += ProtectionOrder("TP-1", "NEARUSDT", PositionSide.LONG, "TAKE_PROFIT_MARKET", BigDecimal("1.70"), "FVB7-TP-1")
            // fakePositions is empty -> slot appears absent transiently
        }
        var now = 1_000_000L
        val slot = PositionSlot(
            key = "NEARUSDT:LONG",
            symbol = "NEARUSDT",
            side = PositionSide.LONG,
            status = SlotStatus.OPEN,
            strategy = StrategyId.TREND,
            consensusCount = 1,
            totalStrategies = 1,
            clientOrderId = "EN-1",
            openTimeMs = 900_000L,
            qty = BigDecimal("100"),
            entryPrice = BigDecimal("1.50"),
            markPrice = BigDecimal("1.52"),
            plan = ExitPlan(slPct = 0.01, tpPct = 0.02),
            riskUsdt = BigDecimal("5"),
            marginUsdt = BigDecimal("50"),
            riskMult = BigDecimal.ONE,
            stopPrice = BigDecimal("1.40"),
            targetPrice = BigDecimal("1.70")
        )
        var state = EngineState(
            dayUtc = "2026-12-29",
            dayStartEquity = BigDecimal("5000"),
            peakEquity = BigDecimal("5000"),
            slots = mapOf(slot.key to slot)
        )
        val engine = TradingEngine(
            exchange = ex,
            filtersProvider = { emptyMap() },
            configProvider = { BotConfig() },
            initialState = state,
            onStateChanged = { state = it },
            onTradeClosed = {},
            onLog = { _, _, _, _ -> },
            nowMs = { now }
        )

        engine.manage()
        assertTrue("NEARUSDT:LONG" in state.slots)
        assertEquals(1_000_000L, state.slots["NEARUSDT:LONG"]?.goneTimeMs)
        assertTrue(ex.canceledProtectionIds.isEmpty())
        assertEquals(2, ex.fakeProtections.size)

        // Still missing after 30s -> protections MUST still remain untouched.
        now += 30_000L
        engine.manage()
        assertTrue("NEARUSDT:LONG" in state.slots)
        assertTrue(ex.canceledProtectionIds.isEmpty())

        // Past 60s grace period with still-null tradeResult -> cleans up & halts cleanly.
        now += 35_000L
        engine.manage()
        assertFalse("NEARUSDT:LONG" in state.slots)
        assertEquals(listOf("SL-1", "TP-1"), ex.canceledProtectionIds)
        assertEquals("unable to retrieve PnL for NEARUSDT:LONG", state.haltReason)
    }

    @Test
    fun adoptExternalPosition_importsSlotPlacesSlTpAndClearsForeignHalt() = runBlocking {
        val ex = FakeSyncExchange().apply {
            fakePositions["BTCUSDT" to PositionSide.SHORT] = BigDecimal("0.0925") to BigDecimal("49169.92")
            fakePrices["BTCUSDT"] = BigDecimal("49137.20")
        }
        val btcFilter = ExchangeFilter(
            symbol = "BTCUSDT",
            stepSize = BigDecimal("0.0001"),
            minQty = BigDecimal("0.0001"),
            maxQty = BigDecimal("100"),
            tickSize = BigDecimal("0.1"),
            minNotional = BigDecimal("5")
        )
        var state = EngineState(
            dayUtc = "2026-12-29",
            dayStartEquity = BigDecimal("5000"),
            peakEquity = BigDecimal("5000"),
            haltReason = "foreign position BTCUSDT:SHORT"
        )
        val engine = TradingEngine(
            exchange = ex,
            filtersProvider = { mapOf("BTCUSDT" to btcFilter) },
            configProvider = { BotConfig() },
            initialState = state,
            onStateChanged = { state = it },
            onTradeClosed = {},
            onLog = { _, _, _, _ -> }
        )

        val adopted = engine.adoptExternalPosition("BTCUSDT", PositionSide.SHORT, btcFilter)
        assertTrue(adopted)
        assertTrue("BTCUSDT:SHORT" in state.slots)
        assertNull(state.haltReason)
        assertEquals(2, ex.fakeProtections.size)
        assertTrue(ex.fakeProtections.any { it.type == "STOP_MARKET" })
        assertTrue(ex.fakeProtections.any { it.type == "TAKE_PROFIT_MARKET" })
    }

    @Test
    fun manage_fullAutoManageAdoptsAllForeignPositionsAndPlacesSlTp() = runBlocking {
        val ex = FakeSyncExchange().apply {
            fakePositions["BTCUSDT" to PositionSide.SHORT] = BigDecimal("0.09") to BigDecimal("49169.92")
            fakePositions["LINKUSDT" to PositionSide.SHORT] = BigDecimal("147.3") to BigDecimal("7.557")
            fakePrices["BTCUSDT"] = BigDecimal("49137.20")
            fakePrices["LINKUSDT"] = BigDecimal("7.60")
        }
        val btcFilter = ExchangeFilter("BTCUSDT", BigDecimal("0.001"), BigDecimal("0.001"), BigDecimal("100"), BigDecimal("0.1"), BigDecimal("5"))
        val linkFilter = ExchangeFilter("LINKUSDT", BigDecimal("0.1"), BigDecimal("0.1"), BigDecimal("1000"), BigDecimal("0.001"), BigDecimal("5"))
        var state = EngineState(dayUtc = "2026-12-29", dayStartEquity = BigDecimal("5000"), peakEquity = BigDecimal("5000"))
        val engine = TradingEngine(
            exchange = ex,
            filtersProvider = { mapOf("BTCUSDT" to btcFilter, "LINKUSDT" to linkFilter) },
            configProvider = { BotConfig(fullAutoManageEnabled = true) },
            initialState = state,
            onStateChanged = { state = it },
            onTradeClosed = {},
            onLog = { _, _, _, _ -> }
        )

        engine.manage()
        assertNull(state.haltReason)
        assertEquals(2, state.slots.size)
        assertTrue("BTCUSDT:SHORT" in state.slots)
        assertTrue("LINKUSDT:SHORT" in state.slots)
        assertEquals(4, ex.fakeProtections.size)
    }

    @Test
    fun closeAllEmergency_closesBothManagedSlotsAndUnmanagedExchangePositions() = runBlocking {
        val ex = FakeSyncExchange().apply {
            fakePositions["BTCUSDT" to PositionSide.LONG] = BigDecimal("0.01") to BigDecimal("50000")
            fakePositions["SOLUSDT" to PositionSide.SHORT] = BigDecimal("5.0") to BigDecimal("120")
            fakePrices["BTCUSDT"] = BigDecimal("50100")
            fakePrices["SOLUSDT"] = BigDecimal("119")
        }
        val managedSlot = PositionSlot(
            key = "BTCUSDT:LONG",
            symbol = "BTCUSDT",
            side = PositionSide.LONG,
            status = SlotStatus.OPEN,
            strategy = StrategyId.TREND,
            clientOrderId = "EN-1",
            openTimeMs = 1_000L,
            qty = BigDecimal("0.01"),
            entryPrice = BigDecimal("50000"),
            markPrice = BigDecimal("50100"),
            plan = ExitPlan(slPct = 0.01, tpPct = 0.02)
        )
        var state = EngineState(
            dayUtc = "2026-12-29",
            dayStartEquity = BigDecimal("5000"),
            peakEquity = BigDecimal("5000"),
            slots = mapOf(managedSlot.key to managedSlot)
        )
        val engine = TradingEngine(
            exchange = ex,
            filtersProvider = { emptyMap() },
            configProvider = { BotConfig(fullAutoManageEnabled = false) },
            initialState = state,
            onStateChanged = { state = it },
            onTradeClosed = {},
            onLog = { _, _, _, _ -> }
        )

        engine.closeAllEmergency()
        assertTrue(ex.fakePositions.isEmpty())
    }

    @Test
    fun scalp1m_meanReversionWickTouchAndFastRegimeTrigger() {
        val mr = MeanReversionStrategy()
        val profile = TimeframeProfile.forInterval("1m")
        val cfg = BotConfig(signalInterval = "1m", strictEntryFiltersEnabled = false, requireConsensus = false)
        val base = List(23) { i ->
            AnalyzedCandle(
                candle = Candle(i * 60_000L, 100.0, 100.4, 99.6, 100.0, 100.0, (i + 1) * 60_000L - 1),
                fastEma = 100.0, slowEma = 100.0, rsi = 48.0, volumeAvg = 100.0,
                atr = 0.3, atrPct = 0.003, plusDi = 16.0, minusDi = 16.0, adx = 18.0,
                bbMid = 100.0, bbUpper = 101.0, bbLower = 99.0
            )
        }
        val prevWick = base.last().copy(
            candle = Candle(23 * 60_000L, 99.5, 99.6, 98.8, 99.1, 100.0, 24 * 60_000L - 1),
            rsi = 41.0
        )
        val curBounce = base.last().copy(
            candle = Candle(24 * 60_000L, 99.1, 99.7, 99.05, 99.6, 110.0, 25 * 60_000L - 1),
            rsi = 46.0
        )
        val signal = mr.generateSignal(base + prevWick + curBounce, null, profile, cfg)
        assertEquals(PositionSide.LONG, signal)

        val trendOutcome = RegimeRouter.resolveWeightedVote(
            found = mapOf(TrendStrategy() to PositionSide.LONG),
            last = curBounce.copy(adx = 16.0),
            trend = null,
            cfg = cfg
        )
        assertNull(trendOutcome.vote)

        val mrOutcome = RegimeRouter.resolveWeightedVote(
            found = mapOf(MeanReversionStrategy() to PositionSide.LONG),
            last = curBounce.copy(adx = 16.0),
            trend = null,
            cfg = cfg
        )
        assertEquals(PositionSide.LONG, mrOutcome.vote?.side)
    }
}

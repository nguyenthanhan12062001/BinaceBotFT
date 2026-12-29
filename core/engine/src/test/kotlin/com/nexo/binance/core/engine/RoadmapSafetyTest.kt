package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.EngineState
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.PaperStoreState
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.ProtectionOrder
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

class RoadmapSafetyTest {

    private class MockExchange : ExchangeClient {
        val posMap = linkedMapOf<Pair<String, PositionSide>, Pair<BigDecimal, BigDecimal>>()
        val prices = mutableMapOf<String, BigDecimal>()
        val prots = mutableListOf<ProtectionOrder>()
        val canceledIds = mutableListOf<String>()
        val marketQtyLog = mutableListOf<BigDecimal>()
        var failNextProtectWith: Exception? = null
        var failProtectCount = 0
        var failPositionsWith: Exception? = null
        var orderInfoResult: OrderStatusInfo? = null

        override suspend fun setup() = Unit
        override suspend fun price(symbol: String): BigDecimal = prices[symbol] ?: BigDecimal("100")
        override suspend fun equityBalance(): BigDecimal = BigDecimal("100")
        override suspend fun positions(): Map<Pair<String, PositionSide>, Pair<BigDecimal, BigDecimal>> {
            failPositionsWith?.let { throw it }
            return posMap.toMap()
        }
        override suspend fun market(symbol: String, side: PositionSide, qty: BigDecimal, clientOrderId: String, close: Boolean) {
            marketQtyLog += qty
            if (close) posMap.remove(symbol to side)
        }
        override suspend fun bestBidAsk(symbol: String): Pair<BigDecimal, BigDecimal> =
            BigDecimal("99.95") to BigDecimal("100.0")
        override suspend fun limitMakerEntry(symbol: String, side: PositionSide, qty: BigDecimal, price: BigDecimal, clientOrderId: String): String = "PARTIALLY_FILLED"
        override suspend fun orderStatus(symbol: String, clientOrderId: String): String? = orderInfoResult?.status ?: "PARTIALLY_FILLED"
        override suspend fun orderStatusInfo(symbol: String, clientOrderId: String): OrderStatusInfo? = orderInfoResult
        override suspend fun cancelOrder(symbol: String, clientOrderId: String) = Unit
        override suspend fun protections(symbol: String, side: PositionSide): List<ProtectionOrder> =
            prots.filter { it.symbol == symbol && it.side == side }
        override suspend fun protect(symbol: String, side: PositionSide, orderType: String, triggerPrice: BigDecimal, clientAlgoId: String) {
            protectWithQty(symbol, side, orderType, triggerPrice, BigDecimal.ZERO, clientAlgoId)
        }
        override suspend fun protectWithQty(
            symbol: String,
            side: PositionSide,
            orderType: String,
            triggerPrice: BigDecimal,
            qty: BigDecimal,
            clientAlgoId: String
        ) {
            if (failProtectCount > 0) {
                failProtectCount--
                failNextProtectWith?.let { throw it }
            }
            prots += ProtectionOrder(
                id = "P-${prots.size + 1}",
                symbol = symbol,
                side = side,
                type = orderType,
                triggerPrice = triggerPrice,
                clientAlgoId = clientAlgoId,
                qty = qty
            )
        }
        override suspend fun cancelProtection(symbol: String, orderId: String) {
            canceledIds += orderId
            prots.removeAll { it.id == orderId }
        }
        override suspend fun tradeResult(symbol: String, side: PositionSide, clientOrderId: String, sinceMs: Long): TradeFillSummary? = null
    }

    @Test
    fun p0_2_tightenStopPriceIsStrictlyMonotonic() {
        // LONG: never loosen downward
        assertEquals(0, BigDecimal("102.5").compareTo(tightenStopPrice(PositionSide.LONG, BigDecimal("102.5"), BigDecimal("101.0"))))
        assertEquals(0, BigDecimal("103.0").compareTo(tightenStopPrice(PositionSide.LONG, BigDecimal("102.5"), BigDecimal("103.0"))))
        // SHORT: never loosen upward
        assertEquals(0, BigDecimal("97.5").compareTo(tightenStopPrice(PositionSide.SHORT, BigDecimal("97.5"), BigDecimal("99.0"))))
        assertEquals(0, BigDecimal("96.0").compareTo(tightenStopPrice(PositionSide.SHORT, BigDecimal("97.5"), BigDecimal("96.0"))))
    }

    @Test
    fun p0_3_partialFillSendsOnlyRemainingQtyOnMarketFallback() = runBlocking {
        val ex = MockExchange().apply {
            orderInfoResult = OrderStatusInfo(
                status = "PARTIALLY_FILLED",
                executedQty = BigDecimal("0.40"),
                avgPrice = BigDecimal("100.0")
            )
        }
        val filter = ExchangeFilter("ETHUSDT", BigDecimal("0.01"), BigDecimal("0.01"), BigDecimal("100"), BigDecimal("0.1"), BigDecimal("5"))
        val cfg = BotConfig(
            signalInterval = "1m",
            entryOrderType = com.nexo.binance.core.model.EntryOrderType.LIMIT_MAKER,
            postOnlyMakerEnabled = true,
            marketFallbackOnTimeoutEnabled = true
        )
        val outcome = EntryExecutor.execute(
            exchange = ex,
            symbol = "ETHUSDT",
            side = PositionSide.LONG,
            qty = BigDecimal("1.00"),
            fallbackPrice = BigDecimal("100.0"),
            filter = filter,
            clientOrderId = "CID-PART",
            cfg = cfg,
            onLog = { _, _, _, _ -> },
            strategy = StrategyId.MOMENTUM,
            spreadPct = 0.0005,
            chasingEnabled = false
        )
        assertTrue(outcome.placed)
        assertEquals(1, ex.marketQtyLog.size)
        assertEquals(0, BigDecimal("0.60").compareTo(ex.marketQtyLog.first()))
    }

    @Test
    fun p0_9_externalSlotSkipsTimeStop() {
        val externalSlot = PositionSlot(
            key = "BTCUSDT:LONG",
            symbol = "BTCUSDT",
            side = PositionSide.LONG,
            status = SlotStatus.OPEN,
            strategy = StrategyId.EXTERNAL,
            clientOrderId = "EXT-1",
            openTimeMs = 0L,
            qty = BigDecimal("0.01"),
            entryPrice = BigDecimal("50000"),
            markPrice = BigDecimal("49900"),
            plan = ExitPlan(slPct = 0.01, tpPct = 0.02)
        )
        val botSlot = externalSlot.copy(strategy = StrategyId.TREND, clientOrderId = "BOT-1")
        val cfg = BotConfig(signalInterval = "5m", timeStopBars = 2)
        val farLater = 10L * 60_000L * 5L
        assertFalse(shouldTimeStopSlot(externalSlot, BigDecimal("49900"), cfg, farLater))
        assertTrue(shouldTimeStopSlot(botSlot, BigDecimal("49900"), cfg, farLater))
    }

    @Test
    fun p0_10_4130FallbackReplacesProtectionAndRollsBackOnFailure() = runBlocking {
        val filter = ExchangeFilter("BTCUSDT", BigDecimal("0.001"), BigDecimal("0.001"), BigDecimal("100"), BigDecimal("0.1"), BigDecimal("5"))
        val slot = PositionSlot(
            key = "BTCUSDT:LONG",
            symbol = "BTCUSDT",
            side = PositionSide.LONG,
            status = SlotStatus.OPEN,
            strategy = StrategyId.TREND,
            clientOrderId = "C1",
            openTimeMs = 0L,
            qty = BigDecimal("0.01"),
            entryPrice = BigDecimal("100.0"),
            markPrice = BigDecimal("100.0"),
            plan = ExitPlan(slPct = 0.01, tpPct = 0.02),
            stopPrice = BigDecimal("99.5")
        )
        val ex = MockExchange().apply {
            prots += ProtectionOrder("OLD-SL", "BTCUSDT", PositionSide.LONG, "STOP_MARKET", BigDecimal("99.0"), "OLD-C", qty = BigDecimal("0.01"))
            prots += ProtectionOrder("OLD-TP", "BTCUSDT", PositionSide.LONG, "TAKE_PROFIT_MARKET", BigDecimal("102.0"), "OLD-T", qty = BigDecimal("0.01"))
            failNextProtectWith = ExchangeException.Rejected("duplicate stop", -4130)
            failProtectCount = 1
        }
        var haltedReason: String? = null
        verifyAndProtectSlot(
            key = slot.key,
            slot = slot,
            exchange = ex,
            cfg = BotConfig(makerTpEnabled = false),
            filter = filter,
            onLog = { _, _, _, _ -> },
            onHalt = { haltedReason = it },
            onEmergencyClose = { _, _ -> }
        )
        assertNull(haltedReason)
        assertTrue("OLD-SL" in ex.canceledIds)
        assertTrue(ex.prots.any { it.type == "STOP_MARKET" && it.triggerPrice.compareTo(BigDecimal("99.5")) == 0 })
    }

    @Test
    fun p0_10_2021WithExistingStopDoesNotBlindHalt() = runBlocking {
        val filter = ExchangeFilter("BTCUSDT", BigDecimal("0.001"), BigDecimal("0.001"), BigDecimal("100"), BigDecimal("0.1"), BigDecimal("5"))
        val slot = PositionSlot(
            key = "BTCUSDT:LONG",
            symbol = "BTCUSDT",
            side = PositionSide.LONG,
            status = SlotStatus.OPEN,
            strategy = StrategyId.TREND,
            clientOrderId = "C2",
            openTimeMs = 0L,
            qty = BigDecimal("0.01"),
            entryPrice = BigDecimal("100.0"),
            markPrice = BigDecimal("99.4"),
            plan = ExitPlan(slPct = 0.01, tpPct = 0.02),
            stopPrice = BigDecimal("99.5")
        )
        val ex = MockExchange().apply {
            prots += ProtectionOrder("EXIST-SL", "BTCUSDT", PositionSide.LONG, "STOP_MARKET", BigDecimal("99.0"), "EX-C", qty = BigDecimal("0.01"))
            failNextProtectWith = ExchangeException.Rejected("immediately trigger", -2021)
            failProtectCount = 1
        }
        var haltedReason: String? = null
        var emergencyClosed = false
        verifyAndProtectSlot(
            key = slot.key,
            slot = slot,
            exchange = ex,
            cfg = BotConfig(makerTpEnabled = false),
            filter = filter,
            onLog = { _, _, _, _ -> },
            onHalt = { haltedReason = it },
            onEmergencyClose = { _, _ -> emergencyClosed = true }
        )
        assertNull(haltedReason)
        assertFalse(emergencyClosed)
    }

    @Test
    fun p0_11_uninitializedLiveEquityInitializesFromRealBalance() = runBlocking {
        val ex = MockExchange() // equityBalance = 100
        var state = EngineState(
            dayUtc = "2026-12-29",
            dayStartEquity = BigDecimal("2000"),
            peakEquity = BigDecimal("2000"),
            equityBaselineInitialized = false
        )
        val engine = TradingEngine(
            exchange = ex,
            filtersProvider = { emptyMap() },
            configProvider = { BotConfig(mode = BotMode.TESTNET) },
            initialState = state,
            onStateChanged = { state = it },
            onTradeClosed = {},
            onLog = { _, _, _, _ -> }
        )
        engine.account()
        assertTrue(state.equityBaselineInitialized)
        assertEquals(0, BigDecimal("100").compareTo(state.dayStartEquity))
        assertEquals(0, BigDecimal("100").compareTo(state.peakEquity))
        assertNull(state.haltReason)
    }

    @Test
    fun p0_5_transientReconcileErrorsOnlyHaltOnThirdConsecutiveFailure() = runBlocking {
        val ex = MockExchange().apply {
            failPositionsWith = IllegalStateException("timeout")
        }
        var state = EngineState(
            dayUtc = "2026-12-29",
            dayStartEquity = BigDecimal("100"),
            peakEquity = BigDecimal("100"),
            equityBaselineInitialized = true
        )
        val alerts = mutableListOf<String>()
        val engine = TradingEngine(
            exchange = ex,
            filtersProvider = { emptyMap() },
            configProvider = { BotConfig() },
            initialState = state,
            onStateChanged = { state = it },
            onTradeClosed = {},
            onLog = { _, _, _, _ -> },
            onHaltAlert = { alerts += it }
        )
        engine.manage()
        assertNull(state.haltReason)
        assertEquals(1, state.consecutiveReconcileErrors["__positions__"])
        engine.manage()
        assertNull(state.haltReason)
        assertEquals(2, state.consecutiveReconcileErrors["__positions__"])
        engine.manage()
        assertNotNull(state.haltReason)
        assertEquals(1, alerts.size)
    }

    @Test
    fun paperExchange_staleCandleWickDoesNotStopOutNewPosition() = runBlocking {
        val staleCandle = Candle(
            openTimeMs = 1_000L,
            open = 100.0,
            high = 101.0,
            low = 90.0,
            close = 100.0,
            volume = 100.0,
            closeTimeMs = 60_999L
        )
        val paper = PaperExchange(
            priceProvider = { BigDecimal("100.0") },
            latestCandleProvider = { staleCandle },
            initialStore = PaperStoreState(realizedBalance = BigDecimal("2000")),
            feeRate = BigDecimal("0.0005"),
            slippageRate = BigDecimal("0.0001"),
            simulateWicks = { true },
            nowMs = { 30_000L }
        )
        paper.market("BTCUSDT", PositionSide.LONG, BigDecimal("1.0"), "E1", close = false)
        paper.protect("BTCUSDT", PositionSide.LONG, "STOP_MARKET", BigDecimal("95.0"), "SL-1")
        // Same candle openTimeMs=1_000L must NOT trigger stop on wick low=90.0
        val openPositions = paper.positions()
        assertEquals(1, openPositions.size)
    }

    @Test
    fun p2_costsConstraintsAndRegimeHighVolStandAside() {
        val cfg = BotConfig(makerTpEnabled = true)
        assertTrue(SizingUtils.lossRoundTripCost(cfg) > SizingUtils.winRoundTripCost(cfg))

        val badCfg = BotConfig(
            mode = BotMode.LIVE,
            activeScenarioPreset = com.nexo.binance.core.model.BotScenarioPreset.SCALP_HIGH_WR,
            breakevenEnabled = true,
            partialTpEnabled = true,
            breakevenR = 2.0,
            partialTpR = 1.8,
            rrOverride = 1.5
        )
        assertTrue(badCfg.validateConstraints().size >= 3)

        val highVolBar = AnalyzedCandle(
            candle = Candle(0L, 100.0, 105.0, 95.0, 100.0, 500.0, 299_999L),
            fastEma = 100.0, slowEma = 99.0, rsi = 50.0, volumeAvg = 100.0,
            atr = 4.0, atrPct = 0.04, plusDi = 25.0, minusDi = 25.0, adx = 28.0,
            bbMid = 100.0, bbUpper = 106.0, bbLower = 94.0
        )
        val highVolOutcome = RegimeRouter.resolveWeightedVote(
            mapOf(TrendStrategy() to PositionSide.LONG, VolatilitySpikeStrategy() to PositionSide.LONG),
            highVolBar,
            null,
            BotConfig(dangerMarketMode = false)
        )
        assertEquals(MarketRegime.HIGH_VOL, highVolOutcome.regime)
        assertNull(highVolOutcome.vote)
        assertNotNull(highVolOutcome.skipReason)
    }
}

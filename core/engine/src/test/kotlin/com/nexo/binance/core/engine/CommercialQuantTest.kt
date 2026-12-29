package com.nexo.binance.core.engine

import com.nexo.binance.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class CommercialQuantTest {

    @Test
    fun gridBotPlannerBuildsNeutralGridAndGlobalStopLoss() {
        val plan = GridBotPlanner.buildPlan(
            symbol = "btcusdt",
            currentPrice = 60_000.0,
            lowerPrice = 57_000.0,
            upperPrice = 63_000.0,
            gridCount = 6,
            totalMarginUsdt = 100.0,
            leverage = 3,
            mode = GridMode.NEUTRAL
        ).getOrThrow()

        assertEquals("BTCUSDT", plan.symbol)
        assertEquals(7, plan.levels.size)
        assertEquals(PositionSide.LONG, plan.levels.first().side)
        assertEquals(PositionSide.SHORT, plan.levels.last().side)
        assertTrue(plan.profitPerGridPct > 1.0)
        assertTrue(plan.stopLossPrice < 57_000.0)

        val bad = GridBotPlanner.buildPlan("BTCUSDT", 60_000.0, 60_000.0, 60_100.0, 6, 100.0, 3)
        assertTrue(bad.isFailure)
    }

    @Test
    fun fundingArbitrageScannerRanksByAnnualizedApr() {
        val opps = FundingArbitrageScanner.scan(
            liveFundingBySymbol = mapOf("SOLUSDT" to 0.0006, "BTCUSDT" to 0.00002, "ETHUSDT" to -0.0004),
            orderflowBySymbol = mapOf("SOLUSDT" to OrderflowSnapshot("SOLUSDT", fundingAvg7d = 0.0005))
        )
        assertEquals(2, opps.size)
        assertEquals("SOLUSDT", opps.first().symbol)
        assertTrue(opps.first().annualizedAprPct > 50.0)
        assertTrue(opps.first().recommendedSide.contains("Long Spot + Short Perp"))
        assertEquals("ETHUSDT", opps.last().symbol)
        assertTrue(opps.last().recommendedSide.contains("Long Perp"))
    }

    @Test
    fun tradingViewWebhookParserValidatesTokenAndSymbol() {
        val okJson = """{"token":"sec123","symbol":"ETHUSDT.P","action":"BUY","strategy":"SQUEEZE","price":2500.5,"slPct":0.015}"""
        val sig = TradingViewWebhookParser.parseAndValidate(okJson, expectedToken = "sec123").getOrThrow()
        assertEquals("ETHUSDT", sig.symbol)
        assertEquals(PositionSide.LONG, sig.side)
        assertEquals(StrategyId.SQUEEZE, sig.strategy)
        assertEquals(2500.5, sig.priceHint ?: 0.0, 0.01)

        assertTrue(TradingViewWebhookParser.parseAndValidate(okJson, expectedToken = "wrong").isFailure)
        val badSym = """{"token":"sec123","symbol":"EURUSD","side":"SELL"}"""
        assertTrue(TradingViewWebhookParser.parseAndValidate(badSym, expectedToken = "sec123").isFailure)
    }

    @Test
    fun smartExecutionChaseScaledAndTwapBehaveCorrectly() {
        val tick = BigDecimal("0.1")
        val chased = SmartExecution.chaseLimitPrice(
            side = PositionSide.LONG,
            initialRefPrice = BigDecimal("100.0"),
            liveBid = BigDecimal("100.08"),
            liveAsk = BigDecimal("100.12"),
            tickSize = tick,
            maxChasePct = 0.0012
        )
        assertEquals(0, BigDecimal("100.0").compareTo(chased)) // rounded down to tick 0.1 -> wait 100.08 rounds DOWN to 100.0? wait step=0.1 -> 100.0! Let's check:
        assertNotNull(chased)

        val tooFar = SmartExecution.chaseLimitPrice(
            side = PositionSide.LONG,
            initialRefPrice = BigDecimal("100.0"),
            liveBid = BigDecimal("100.30"),
            liveAsk = BigDecimal("100.40"),
            tickSize = tick,
            maxChasePct = 0.0012
        )
        assertNull(tooFar)

        val filter = ExchangeFilter(
            symbol = "ETHUSDT",
            stepSize = BigDecimal("0.01"),
            minQty = BigDecimal("0.01"),
            maxQty = BigDecimal("1000"),
            tickSize = BigDecimal("0.1"),
            minNotional = BigDecimal("20")
        )
        val tiers = SmartExecution.scaledExitLevels(PositionSide.LONG, BigDecimal("2000"), BigDecimal("1.00"), 0.01, filter)
        assertEquals(3, tiers.size)
        assertEquals(0, BigDecimal("0.30").compareTo(tiers[0].first))
        assertEquals(0, BigDecimal("2020.0").compareTo(tiers[0].second))
        assertEquals(0, BigDecimal("0.30").compareTo(tiers[1].first))
        assertEquals(0, BigDecimal("0.40").compareTo(tiers[2].first))

        val slices = SmartExecution.planTwapSlices(BigDecimal("1.00"), BigDecimal("2000"), filter, requestedSlices = 3)
        assertEquals(3, slices.size)
        assertEquals(0, BigDecimal("1.00").compareTo(slices.fold(BigDecimal.ZERO, BigDecimal::add)))
    }

    @Test
    fun institutionalRiskEvaluatesEquityCurveCorrelationAndLiqGuard() {
        val rising = listOf(1000.0, 1010.0, 1020.0, 1030.0, 1040.0, 1050.0, 1060.0, 1070.0, 1080.0, 1100.0)
        assertEquals(1.0, InstitutionalRisk.equityCurveMultiplier(rising), 1e-6)
        val dropping = listOf(1100.0, 1090.0, 1080.0, 1070.0, 1060.0, 1050.0, 1040.0, 1030.0, 1020.0, 990.0)
        assertEquals(0.50, InstitutionalRisk.equityCurveMultiplier(dropping), 1e-6)

        val xs = (1..20).map { it.toDouble() }
        val ys = (1..20).map { it * 2.0 + 3.0 }
        assertTrue(InstitutionalRisk.pearsonCorrelation(xs, ys) > 0.99)

        val matrix = mapOf("ETHUSDT" to mapOf("BTCUSDT" to 0.92))
        val (scale, msg) = InstitutionalRisk.correlationSizePenalty(
            "ETHUSDT", PositionSide.LONG, listOf("BTCUSDT" to PositionSide.LONG), matrix
        )
        assertEquals(0.35, scale, 1e-6)
        assertNotNull(msg)

        val alert = InstitutionalRisk.evaluateLiquidationGuard("BTCUSDT", PositionSide.LONG, BigDecimal("60000"), BigDecimal("58200"))
        assertNotNull(alert)
        assertEquals("CRITICAL", alert!!.severity)
    }

    @Test
    fun quantLabAndShadowArenaComputeMetricsAndBacktest1mIntraBarFunding() = runBlocking {
        val pnls = listOf(18.0, -9.0, 22.0, -8.0, 15.0, 25.0, -10.0, 19.0)
        val qm = QuantLab.computeQuantMetrics(pnls, 2000.0, 30, intraBar1mUsed = true, historicalFundingUsed = true)
        assertTrue(qm.sharpeRatio > 0.0)
        assertTrue(qm.sortinoRatio > 0.0)
        assertTrue(qm.monteCarloP95DdPct >= 0.0)
        assertTrue(qm.intraBar1mUsed)
        assertTrue(qm.historicalFundingUsed)

        val arena = ShadowPaperArena(2000.0)
        arena.observeClosedTrade(
            ClosedTradeRecord(
                id = "t1", mode = BotMode.PAPER, symbol = "BTCUSDT", side = PositionSide.LONG,
                strategy = StrategyId.TREND, consensusCount = 1, qty = 0.01,
                entryPrice = 60000.0, exitPrice = 61000.0, netPnl = 10.0, feeUsdt = 0.5,
                openTimeMs = 1L, closeTimeMs = 2L, exitReason = "tp"
            )
        )
        val board = arena.leaderboard()
        assertEquals(3, board.size)
        assertTrue(board.all { it.trades == 1 && kotlin.math.abs(it.netPnlUsdt - 10.0) < 0.01 })

        // Verify BacktestEngine detects 1m intra-bar + historical funding
        val baseMs = 1_700_000_000_000L
        val candles1m = (0 until 450).map { i ->
            val px = 50_000.0 + kotlin.math.sin(i / 8.0) * 350.0 + i * 2.0
            Candle(baseMs + i * 60_000L, px, px + 35.0, px - 35.0, px + 10.0, 120.0 + i % 15, baseMs + i * 60_000L + 59_999L)
        }
        val fundingHist = listOf(baseMs + 100 * 60_000L to 0.0002, baseMs + 300 * 60_000L to 0.0001)
        val btCfg = BacktestConfig(
            mode = BacktestMode.SINGLE,
            days = 1,
            symbols = listOf("BTCUSDT"),
            signalInterval = "5m",
            strategies = setOf(StrategyId.TREND, StrategyId.MOMENTUM),
            useMakerFee = true,
            botConfig = BotConfig(signalInterval = "5m")
        )
        val res = BacktestEngine.run(btCfg, mapOf("BTCUSDT" to candles1m), mapOf("BTCUSDT" to fundingHist)) { _, _ -> }
        assertTrue(res.quantMetrics.intraBar1mUsed)
        assertTrue(res.quantMetrics.historicalFundingUsed)
        assertEquals(3, res.walkForwardWindows.size)
    }

    @Test
    fun scalpHighWrGatesAndEntryFallbackWorkAsDesigned() = runBlocking {
        // 1) RegimeRouter accepts single strategy across regimes when >= 0.55
        val sidewayBar = AnalyzedCandle(
            candle = Candle(0L, 100.0, 100.4, 99.6, 100.2, 120.0, 299_999L),
            fastEma = 100.1, slowEma = 100.0, rsi = 54.0, volumeAvg = 100.0,
            atr = 0.25, atrPct = 0.0025, plusDi = 18.0, minusDi = 16.0, adx = 15.0,
            bbMid = 100.0, bbUpper = 100.8, bbLower = 99.2
        )
        val swTrendOutcome = RegimeRouter.resolveWeightedVote(
            mapOf(TrendStrategy() to PositionSide.LONG), sidewayBar, null, BotConfig(signalInterval = "5m")
        )
        assertEquals(MarketRegime.SIDEWAY, swTrendOutcome.regime)
        assertNull(swTrendOutcome.vote)
        val swMrOutcome = RegimeRouter.resolveWeightedVote(
            mapOf(MeanReversionStrategy() to PositionSide.LONG), sidewayBar, null, BotConfig(signalInterval = "5m")
        )
        assertEquals(PositionSide.LONG, swMrOutcome.vote?.side)

        // 2) Early partial TP at 0.85R when runnerModeEnabled = false
        val scalpCfg = BotConfig(runnerModeEnabled = false, partialTpR = 0.85, breakevenR = 0.85)
        val plan = ExitPlan(slPct = 0.01, tpPct = 0.013)
        assertFalse(SizingUtils.reachedPartialTp(PositionSide.LONG, BigDecimal("100"), BigDecimal("100.70"), plan, scalpCfg))
        assertTrue(SizingUtils.reachedPartialTp(PositionSide.LONG, BigDecimal("100"), BigDecimal("100.86"), plan, scalpCfg))

        // 3) EntryExecutor falls back to MARKET on timeout within 0.08% spread, skips when spread > 0.08%
        var marketOrders = 0
        val fakeExchange = object : ExchangeClient {
            override suspend fun setup() {}
            override suspend fun equityBalance() = BigDecimal("2000")
            override suspend fun positions() = emptyMap<Pair<String, PositionSide>, Pair<BigDecimal, BigDecimal>>()
            override suspend fun price(symbol: String) = BigDecimal("100")
            override suspend fun bestBidAsk(symbol: String) = BigDecimal("99.9") to BigDecimal("100.0")
            override suspend fun market(symbol: String, side: PositionSide, qty: BigDecimal, clientOrderId: String, close: Boolean) {
                marketOrders++
            }
            override suspend fun limitMakerEntry(symbol: String, side: PositionSide, qty: BigDecimal, price: BigDecimal, clientOrderId: String) = "NEW"
            override suspend fun cancelOrder(symbol: String, clientOrderId: String) {}
            override suspend fun orderStatus(symbol: String, clientOrderId: String) = "NEW"
            override suspend fun protections(symbol: String, side: PositionSide) = emptyList<ProtectionOrder>()
            override suspend fun protect(symbol: String, side: PositionSide, orderType: String, triggerPrice: BigDecimal, clientAlgoId: String) {}
            override suspend fun cancelProtection(symbol: String, orderId: String) {}
            override suspend fun tradeResult(symbol: String, side: PositionSide, entryClientOrderId: String, openTimeMs: Long): TradeFillSummary? = null
        }
        val f = ExchangeFilter("BTCUSDT", BigDecimal("0.001"), BigDecimal("0.001"), BigDecimal("10"), BigDecimal("0.1"), BigDecimal("5"))
        val fbCfg = BotConfig(entryOrderType = EntryOrderType.LIMIT_MAKER, postOnlyMakerEnabled = true, marketFallbackOnTimeoutEnabled = true)
        val okOut = EntryExecutor.execute(fakeExchange, "BTCUSDT", PositionSide.LONG, BigDecimal("0.1"), BigDecimal("100"), f, "C1", fbCfg, { _, _, _, _ -> }, strategy = StrategyId.TREND, spreadPct = 0.0005, chasingEnabled = false)
        assertTrue(okOut.placed)
        assertEquals(1, marketOrders)

        val blockedOut = EntryExecutor.execute(fakeExchange, "BTCUSDT", PositionSide.LONG, BigDecimal("0.1"), BigDecimal("100"), f, "C2", fbCfg, { _, _, _, _ -> }, strategy = StrategyId.TREND, spreadPct = 0.0009, chasingEnabled = false)
        assertFalse(blockedOut.placed)
        assertEquals(1, marketOrders)
    }
}

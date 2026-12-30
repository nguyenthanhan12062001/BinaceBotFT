package com.nexo.binance.core.engine

import com.nexo.binance.core.common.Indicators
import com.nexo.binance.core.model.AiEntryDecision
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.EngineState
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.PaperStoreState
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TimeframeProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class TradingEngineTest {

    @Test
    fun portfolioRisk_failClosedWhenUnset() {
        val mgr = PortfolioRiskManager(maxOpenRiskPct = null, maxMarginPct = BigDecimal("0.20"))
        val (ok, reason) = mgr.authorize(
            equity = BigDecimal("1000"),
            currentRisk = BigDecimal.ZERO,
            proposedRisk = BigDecimal("5"),
            currentMargin = BigDecimal.ZERO,
            proposedMargin = BigDecimal("50"),
            sameSideCount = 0
        )
        assertFalse(ok)
        assertEquals("MAX_OPEN_RISK_PCT_not_configured", reason)
    }

    @Test
    fun adaptiveCooldown_doublesAfterThreeLosses() {
        val cd = AdaptiveCooldown(baseMinutes = 20, maxMinutes = 240)
        assertEquals(20, cd.durationMinutes(3))
        assertEquals(40, cd.durationMinutes(4))
        assertEquals(80, cd.durationMinutes(5))
        assertEquals(240, cd.durationMinutes(10))
    }

    @Test
    fun paperExchange_keysResultsByClientOrderId() = runBlocking {
        val prices = mutableMapOf("BTCUSDT" to BigDecimal("60000"))
        val paper = PaperExchange(
            priceProvider = { prices.getValue(it) },
            initialStore = PaperStoreState(realizedBalance = BigDecimal("2000")),
            feeRate = BigDecimal("0.0005"),
            slippageRate = BigDecimal("0.0001")
        )
        paper.market("BTCUSDT", PositionSide.LONG, BigDecimal("0.01"), "CID-1", close = false)
        prices["BTCUSDT"] = BigDecimal("61000")
        paper.market("BTCUSDT", PositionSide.LONG, BigDecimal("0.01"), "CID-CL-1", close = true)
        val res1 = paper.tradeResult("BTCUSDT", PositionSide.LONG, "CID-1", 0L)
        assertTrue(res1 != null && res1.netPnl > BigDecimal.ZERO)

        // Open and lose a second trade with a different cid; first result stays intact.
        paper.market("BTCUSDT", PositionSide.LONG, BigDecimal("0.01"), "CID-2", close = false)
        prices["BTCUSDT"] = BigDecimal("59000")
        paper.market("BTCUSDT", PositionSide.LONG, BigDecimal("0.01"), "CID-CL-2", close = true)
        val res2 = paper.tradeResult("BTCUSDT", PositionSide.LONG, "CID-2", 0L)
        assertTrue(res2 != null && res2.netPnl < BigDecimal.ZERO)
        assertEquals(res1!!.netPnl, paper.tradeResult("BTCUSDT", PositionSide.LONG, "CID-1", 0L)!!.netPnl)
    }

    @Test
    fun indicators_produceValidRsiAndAdx() {
        val candles = List(60) { i ->
            val p = 100.0 + i * 0.5
            Candle(i * 60_000L, p - 0.3, p + 0.8, p - 0.5, p, 1000.0 + i * 10, (i + 1) * 60_000L - 1)
        }
        val analyzed = Indicators.analyzeSignal(candles)
        assertTrue((analyzed.last().rsi ?: 0.0) > 90.0)
        assertTrue(analyzed.last().atr != null)
        assertTrue(analyzed.last().adx != null)
    }

    @Test
    fun hedgeModeParams_doNotIncludeReduceOnly() {
        val params = HedgeModeParams.reduceParams("BTCUSDT", PositionSide.SHORT, BigDecimal("0.01"), "FVB7-CL-1")
        assertFalse(params.containsKey("reduceOnly"))
        assertEquals("BUY", params["side"])
        assertEquals("SHORT", params["positionSide"])
    }

    @Test
    fun makerCost_isLowerThanTakerCost() {
        val takerCfg = BotConfig(entryOrderType = com.nexo.binance.core.model.EntryOrderType.MARKET)
        val makerCfg = BotConfig(entryOrderType = com.nexo.binance.core.model.EntryOrderType.LIMIT_MAKER)
        assertTrue(SizingUtils.effectiveRoundTripCost(makerCfg) < SizingUtils.effectiveRoundTripCost(takerCfg))
    }

    @Test
    fun trailingStop_onlyTightensInFavorOfPosition() {
        val cfg = BotConfig(trailingStopEnabled = true, trailingAtrMult = 1.5, minSlPct = 0.002, maxSlPct = 0.012)
        val tick = BigDecimal("0.1")
        val longTight = SizingUtils.computeTrailingStop(PositionSide.LONG, 105.0, BigDecimal("100.0"), 0.01, tick, cfg)
        assertTrue(longTight != null && longTight > BigDecimal("100.0"))
        val longNoLoosen = SizingUtils.computeTrailingStop(PositionSide.LONG, 101.0, longTight, 0.01, tick, cfg)
        assertEquals(longTight, longNoLoosen)

        val shortTight = SizingUtils.computeTrailingStop(PositionSide.SHORT, 95.0, BigDecimal("100.0"), 0.01, tick, cfg)
        assertTrue(shortTight != null && shortTight < BigDecimal("100.0"))
        val shortNoLoosen = SizingUtils.computeTrailingStop(PositionSide.SHORT, 99.0, shortTight, 0.01, tick, cfg)
        assertEquals(shortTight, shortNoLoosen)
    }

    @Test
    fun paperExchange_partialCloseKeepsRemainingPosition() = runBlocking {
        val prices = mutableMapOf("BTCUSDT" to BigDecimal("50000"))
        val paper = PaperExchange(
            priceProvider = { prices.getValue(it) },
            initialStore = PaperStoreState(realizedBalance = BigDecimal("2000")),
            feeRate = BigDecimal("0.0005"),
            slippageRate = BigDecimal("0.0001")
        )
        paper.market("BTCUSDT", PositionSide.LONG, BigDecimal("0.02"), "CID-P1", close = false)
        prices["BTCUSDT"] = BigDecimal("51000")
        paper.market("BTCUSDT", PositionSide.LONG, BigDecimal("0.01"), "CID-PT-1", close = true)
        val openAfterPartial = paper.positions()["BTCUSDT" to PositionSide.LONG]
        assertTrue(openAfterPartial != null && openAfterPartial.first.compareTo(BigDecimal("0.01")) == 0)

        prices["BTCUSDT"] = BigDecimal("52000")
        paper.market("BTCUSDT", PositionSide.LONG, BigDecimal("0.01"), "CID-CL-1", close = true)
        assertTrue(paper.positions().isEmpty())
        val summary = paper.tradeResult("BTCUSDT", PositionSide.LONG, "CID-P1", 0L)
        assertTrue(summary != null && summary.netPnl > BigDecimal.ZERO)
    }

    @Test
    fun momentumStrategy_strictFilterRejectsWeakCloseWick() {
        val strat = MomentumStrategy()
        val profile = com.nexo.binance.core.model.TimeframeProfile.forInterval("5m")
        val history = List(21) { i ->
            val base = 100.0 + i * 0.05
            com.nexo.binance.core.model.AnalyzedCandle(
                candle = Candle(i * 300_000L, base, base + 0.4, base - 0.3, base + 0.1, 100.0, (i + 1) * 300_000L - 1),
                fastEma = base, slowEma = base - 0.2, rsi = 55.0, volumeAvg = 100.0,
                atr = 0.4, atrPct = 0.004, plusDi = 25.0, minusDi = 15.0, adx = 24.0,
                bbMid = base, bbUpper = base + 1.0, bbLower = base - 1.0
            )
        }
        // Breaks above 20-bar high with volume, but closes near low (long upper wick fakeout: closeRatio=0.15).
        val fakeoutBar = com.nexo.binance.core.model.AnalyzedCandle(
            candle = Candle(21 * 300_000L, 101.2, 105.0, 101.0, 101.6, 200.0, 22 * 300_000L - 1),
            fastEma = 101.5, slowEma = 100.5, rsi = 62.0, volumeAvg = 100.0,
            atr = 0.4, atrPct = 0.004, plusDi = 28.0, minusDi = 12.0, adx = 26.0,
            bbMid = 100.8, bbUpper = 102.0, bbLower = 99.6
        )
        val series = history + fakeoutBar
        assertEquals(null, strat.generateSignal(series, null, profile, BotConfig(strictEntryFiltersEnabled = true)))
        assertEquals(null, strat.generateSignal(series, null, profile, BotConfig(strictEntryFiltersEnabled = false)))

        // Moderate upper wick (closeRatio=0.60): rejected by strict (>=0.65), accepted by non-strict (>=0.56).
        val moderateBar = fakeoutBar.copy(
            candle = Candle(21 * 300_000L, 101.1, 102.0, 101.0, 101.6, 200.0, 22 * 300_000L - 1)
        )
        val modSeries = history + moderateBar
        assertEquals(null, strat.generateSignal(modSeries, null, profile, BotConfig(strictEntryFiltersEnabled = true)))
        assertEquals(PositionSide.LONG, strat.generateSignal(modSeries, null, profile, BotConfig(strictEntryFiltersEnabled = false)))
    }

    @Test
    fun meanReversionStrategy_strictFilterRejectsMidRsi() {
        val strat = MeanReversionStrategy()
        val profile = com.nexo.binance.core.model.TimeframeProfile.forInterval("5m")
        val base = List(23) { i ->
            com.nexo.binance.core.model.AnalyzedCandle(
                candle = Candle(i * 300_000L, 100.0, 100.5, 99.5, 100.0, 100.0, (i + 1) * 300_000L - 1),
                fastEma = 100.0, slowEma = 100.0, rsi = 50.0, volumeAvg = 100.0,
                atr = 0.3, atrPct = 0.003, plusDi = 15.0, minusDi = 15.0, adx = 18.0,
                bbMid = 100.0, bbUpper = 101.0, bbLower = 99.0
            )
        }
        val prev = base.last().copy(
            candle = Candle(23 * 300_000L, 99.1, 99.2, 98.5, 98.7, 120.0, 24 * 300_000L - 1),
            rsi = 48.0
        )
        val cur = base.last().copy(
            candle = Candle(24 * 300_000L, 98.7, 99.5, 98.6, 99.3, 120.0, 25 * 300_000L - 1),
            rsi = 50.0
        )
        val series = base + prev + cur
        assertEquals(null, strat.generateSignal(series, null, profile, BotConfig(strictEntryFiltersEnabled = true)))
        assertEquals(PositionSide.LONG, strat.generateSignal(series, null, profile, BotConfig(strictEntryFiltersEnabled = false)))
    }

    @Test
    fun trendStrategy_pullbackModeGeneratesAlignedSignal() {
        val strat = TrendStrategy()
        val profile = com.nexo.binance.core.model.TimeframeProfile.forInterval("5m")
        val prev = com.nexo.binance.core.model.AnalyzedCandle(
            candle = Candle(0L, 100.4, 100.5, 99.9, 100.0, 120.0, 299_999L),
            fastEma = 100.2, slowEma = 99.5, rsi = 55.0, volumeAvg = 100.0,
            atr = 0.4, atrPct = 0.004, plusDi = 26.0, minusDi = 14.0, adx = 24.0,
            bbMid = 100.0, bbUpper = 101.0, bbLower = 99.0
        )
        val cur = com.nexo.binance.core.model.AnalyzedCandle(
            candle = Candle(300_000L, 100.0, 100.9, 99.95, 100.7, 160.0, 599_999L),
            fastEma = 100.3, slowEma = 99.6, rsi = 59.0, volumeAvg = 100.0,
            atr = 0.4, atrPct = 0.004, plusDi = 29.0, minusDi = 13.0, adx = 26.0,
            bbMid = 100.1, bbUpper = 101.2, bbLower = 99.0
        )
        val trend = listOf(
            com.nexo.binance.core.model.TrendCandle(
                candle = Candle(0L, 99.0, 101.0, 99.0, 100.8, 500.0, 1_799_999L),
                trendEma = 99.5,
                slope = 0.2
            )
        )
        assertEquals(null, strat.generateSignal(listOf(prev, cur), trend, profile, BotConfig(trendPullbackEnabled = false)))
        assertEquals(PositionSide.LONG, strat.generateSignal(listOf(prev, cur), trend, profile, BotConfig(trendPullbackEnabled = true)))
    }

    @Test
    fun analyticsCalculator_computesPerStrategyMetrics() {
        val trades = listOf(
            com.nexo.binance.core.model.ClosedTradeRecord(
                id = "1", mode = com.nexo.binance.core.model.BotMode.PAPER, symbol = "BTCUSDT",
                side = PositionSide.LONG, strategy = com.nexo.binance.core.model.StrategyId.TREND,
                consensusCount = 1, qty = 0.01, entryPrice = 50000.0, exitPrice = 51000.0,
                netPnl = 10.0, feeUsdt = 0.5, openTimeMs = 1L, closeTimeMs = 2L, exitReason = "tp"
            ),
            com.nexo.binance.core.model.ClosedTradeRecord(
                id = "2", mode = com.nexo.binance.core.model.BotMode.PAPER, symbol = "ETHUSDT",
                side = PositionSide.SHORT, strategy = com.nexo.binance.core.model.StrategyId.TREND,
                consensusCount = 1, qty = 0.1, entryPrice = 3000.0, exitPrice = 3050.0,
                netPnl = -5.0, feeUsdt = 0.2, openTimeMs = 3L, closeTimeMs = 4L, exitReason = "sl"
            ),
            com.nexo.binance.core.model.ClosedTradeRecord(
                id = "3", mode = com.nexo.binance.core.model.BotMode.PAPER, symbol = "BTCUSDT",
                side = PositionSide.LONG, strategy = com.nexo.binance.core.model.StrategyId.MOMENTUM,
                consensusCount = 1, qty = 0.01, entryPrice = 50000.0, exitPrice = 49800.0,
                netPnl = -2.0, feeUsdt = 0.4, openTimeMs = 5L, closeTimeMs = 6L, exitReason = "sl"
            )
        )
        val res = AnalyticsCalculator.compute(trades, 2000.0)
        val tMetrics = res.strategyMetrics[com.nexo.binance.core.model.StrategyId.TREND]!!
        assertEquals(2, tMetrics.trades)
        assertEquals(50.0, tMetrics.winRatePct, 0.01)
        assertEquals(2.0, tMetrics.profitFactor, 0.01)
        assertEquals(5.0, tMetrics.netPnl, 0.01)

        val mMetrics = res.strategyMetrics[com.nexo.binance.core.model.StrategyId.MOMENTUM]!!
        assertEquals(1, mMetrics.trades)
        assertEquals(0.0, mMetrics.winRatePct, 0.01)
    }

    @Test
    fun indicators_computeSessionVwapAndStd() {
        val candles = List(30) { i ->
            val p = 100.0 + (i % 5) * 0.4
            Candle(i * 300_000L, p, p + 0.5, p - 0.5, p + 0.2, 200.0 + i * 5, (i + 1) * 300_000L - 1)
        }
        val analyzed = Indicators.analyzeSignal(candles)
        val last = analyzed.last()
        assertTrue(last.vwap != null && last.vwap!! > 99.0 && last.vwap!! < 103.0)
        assertTrue(last.vwapStd != null && last.vwapStd!! >= 0.0)
    }

    @Test
    fun squeezeStrategy_detectsCompressionThenExpansionBreakout() {
        val strat = SqueezeBreakoutStrategy()
        val profile = TimeframeProfile.forInterval("5m")
        val stable = List(25) { i ->
            val narrow = if (i >= 17) 0.35 else 1.2
            AnalyzedCandle(
                candle = Candle(i * 300_000L, 100.0, 100.2, 99.8, 100.0, 100.0, (i + 1) * 300_000L - 1),
                fastEma = 100.0, slowEma = 100.0, rsi = 52.0, volumeAvg = 100.0,
                atr = 0.25, atrPct = 0.0025, plusDi = 20.0, minusDi = 18.0, adx = 19.0,
                bbMid = 100.0, bbUpper = 100.0 + narrow, bbLower = 100.0 - narrow
            )
        }
        val breakout = AnalyzedCandle(
            candle = Candle(25 * 300_000L, 100.1, 101.4, 100.0, 101.2, 180.0, 26 * 300_000L - 1),
            fastEma = 100.3, slowEma = 100.0, rsi = 64.0, volumeAvg = 100.0,
            atr = 0.35, atrPct = 0.0035, plusDi = 28.0, minusDi = 14.0, adx = 24.0,
            bbMid = 100.2, bbUpper = 100.9, bbLower = 99.5
        )
        val signal = strat.generateSignal(stable + breakout, null, profile, BotConfig(strictEntryFiltersEnabled = true))
        assertEquals(PositionSide.LONG, signal)
    }

    @Test
    fun liquiditySweepStrategy_detectsBullishStopHuntReclaim() {
        val strat = LiquiditySweepStrategy()
        val profile = TimeframeProfile.forInterval("5m")
        val base = List(18) { i ->
            AnalyzedCandle(
                candle = Candle(i * 300_000L, 100.2, 100.8, 100.0, 100.3, 100.0, (i + 1) * 300_000L - 1),
                fastEma = 100.2, slowEma = 100.3, rsi = 44.0, volumeAvg = 100.0,
                atr = 0.4, atrPct = 0.004, plusDi = 18.0, minusDi = 20.0, adx = 20.0,
                bbMid = 100.3, bbUpper = 101.0, bbLower = 99.6
            )
        }
        // Wicks below 100.0 swing low down to 98.8, closes strong bullish at 100.4.
        val sweepBar = AnalyzedCandle(
            candle = Candle(18 * 300_000L, 100.05, 100.5, 98.8, 100.4, 150.0, 19 * 300_000L - 1),
            fastEma = 100.1, slowEma = 100.2, rsi = 38.0, volumeAvg = 100.0,
            atr = 0.45, atrPct = 0.0045, plusDi = 22.0, minusDi = 19.0, adx = 22.0,
            bbMid = 100.2, bbUpper = 101.0, bbLower = 99.4
        )
        val signal = strat.generateSignal(base + sweepBar, null, profile, BotConfig(strictEntryFiltersEnabled = true))
        assertEquals(PositionSide.LONG, signal)
    }

    @Test
    fun vwapReversionStrategy_detectsOverextendedReclaim() {
        val strat = VwapReversionStrategy()
        val profile = TimeframeProfile.forInterval("5m")
        val base = List(15) { i ->
            AnalyzedCandle(
                candle = Candle(i * 300_000L, 100.0, 100.3, 99.7, 100.0, 100.0, (i + 1) * 300_000L - 1),
                fastEma = 100.0, slowEma = 100.0, rsi = 48.0, volumeAvg = 100.0,
                atr = 0.3, atrPct = 0.003, plusDi = 16.0, minusDi = 18.0, adx = 18.0,
                bbMid = 100.0, bbUpper = 101.0, bbLower = 99.0,
                vwap = 100.0, vwapStd = 0.4
            )
        }
        val stretchedPrev = base.last().copy(
            candle = Candle(15 * 300_000L, 99.5, 99.6, 99.0, 99.1, 120.0, 16 * 300_000L - 1),
            rsi = 31.0, vwap = 100.0, vwapStd = 0.4
        )
        val reclaimCur = base.last().copy(
            candle = Candle(16 * 300_000L, 99.1, 99.8, 99.05, 99.7, 130.0, 17 * 300_000L - 1),
            rsi = 40.0, vwap = 100.0, vwapStd = 0.4
        )
        val signal = strat.generateSignal(base + stretchedPrev + reclaimCur, null, profile, BotConfig(strictEntryFiltersEnabled = true))
        assertEquals(PositionSide.LONG, signal)
    }

    @Test
    fun smartSymbolScanner_ranksQualityVolatilityAboveDeadPair() {
        val cfg = BotConfig(signalInterval = "5m")
        fun mkSeries(atrPct: Double, adx: Double, volMult: Double): List<AnalyzedCandle> = listOf(
            AnalyzedCandle(
                candle = Candle(0L, 100.0, 101.0, 99.0, 100.5, 100.0 * volMult, 299_999L),
                fastEma = 100.3, slowEma = 100.0, rsi = 58.0, volumeAvg = 100.0,
                atr = 100.0 * atrPct, atrPct = atrPct, plusDi = 25.0, minusDi = 14.0, adx = adx,
                bbMid = 100.0, bbUpper = 101.0, bbLower = 99.0
            )
        )
        val picks = SmartSymbolScanner.rankWatchlist(
            seriesBySymbol = mapOf(
                "DEADUSDT" to mkSeries(0.0004, 12.0, 0.5),
                "SOLUSDT" to mkSeries(0.0045, 28.0, 1.8),
                "BTCUSDT" to mkSeries(0.0028, 22.0, 1.1)
            ),
            telemetryBySymbol = mapOf("SOLUSDT" to (0.0001 to 0.0002), "DEADUSDT" to (0.0 to 0.0001)),
            config = cfg,
            maxPicks = 2
        )
        assertEquals(2, picks.size)
        assertEquals("SOLUSDT", picks.first().symbol)
    }

    @Test
    fun tradingEngine_aiPreEntryBlocksSkipSignalAndAllowsApprovedEntry() = runBlocking {
        val prices = mutableMapOf("BTCUSDT" to BigDecimal("50000"))
        val paper = PaperExchange(
            priceProvider = { prices.getValue(it) },
            initialStore = PaperStoreState(realizedBalance = BigDecimal("2000")),
            feeRate = BigDecimal("0.0005"),
            slippageRate = BigDecimal("0.0001")
        )
        val filter = ExchangeFilter(
            symbol = "BTCUSDT",
            stepSize = BigDecimal("0.001"),
            minQty = BigDecimal("0.001"),
            maxQty = BigDecimal("10"),
            tickSize = BigDecimal("0.1"),
            minNotional = BigDecimal("5")
        )
        var allowDecision = false
        val cfg = BotConfig(
            signalInterval = "5m",
            activeStrategies = setOf(StrategyId.VWAP_REVERSION),
            strictEntryFiltersEnabled = false,
            aiPreEntryFilterEnabled = true,
            riskPerTrade = BigDecimal("0.005"),
            maxOpenRiskPct = BigDecimal("0.05")
        )
        var state = EngineState(dayUtc = "2026-01-01", dayStartEquity = BigDecimal("2000"), peakEquity = BigDecimal("2000"))
        val engine = TradingEngine(
            exchange = paper,
            filtersProvider = { mapOf("BTCUSDT" to filter) },
            configProvider = { cfg },
            initialState = state,
            onStateChanged = { state = it },
            onTradeClosed = {},
            onLog = { _, _, _, _ -> },
            nowMs = { 1_767_225_600_000L }, // 2026-01-01
            entryAdvisor = { _, _, _, _, _ ->
                AiEntryDecision(allow = allowDecision, riskScale = 0.75, confidence = 85, reasonVi = "test")
            }
        )
        val series = List(15) { i ->
            AnalyzedCandle(
                candle = Candle(i * 300_000L, 50000.0, 50100.0, 49900.0, 50000.0, 100.0, (i + 1) * 300_000L - 1),
                fastEma = 50000.0, slowEma = 50000.0, rsi = 48.0, volumeAvg = 100.0,
                atr = 150.0, atrPct = 0.003, plusDi = 16.0, minusDi = 18.0, adx = 18.0,
                bbMid = 50000.0, bbUpper = 50400.0, bbLower = 49600.0, vwap = 50000.0, vwapStd = 200.0
            )
        } + AnalyzedCandle(
            candle = Candle(15 * 300_000L, 49650.0, 49700.0, 49500.0, 49600.0, 130.0, 16 * 300_000L - 1),
            fastEma = 49800.0, slowEma = 49900.0, rsi = 32.0, volumeAvg = 100.0,
            atr = 150.0, atrPct = 0.003, plusDi = 16.0, minusDi = 18.0, adx = 18.0,
            bbMid = 49900.0, bbUpper = 50300.0, bbLower = 49500.0, vwap = 50000.0, vwapStd = 200.0
        ) + AnalyzedCandle(
            candle = Candle(16 * 300_000L, 49600.0, 49900.0, 49580.0, 49850.0, 140.0, 17 * 300_000L - 1),
            fastEma = 49850.0, slowEma = 49900.0, rsi = 40.0, volumeAvg = 100.0,
            atr = 150.0, atrPct = 0.003, plusDi = 18.0, minusDi = 17.0, adx = 18.0,
            bbMid = 49900.0, bbUpper = 50300.0, bbLower = 49500.0, vwap = 50000.0, vwapStd = 200.0
        )

        engine.onCandle("BTCUSDT", series, null, pauseNewEntries = false)
        assertTrue(state.slots.isEmpty())

        allowDecision = true
        engine.onCandle("BTCUSDT", series, null, pauseNewEntries = false)
        assertEquals(1, state.slots.size)
    }

    @Test
    fun volatilitySpikeStrategy_detectsPanicCapitulationWickSnapback() {
        val strat = VolatilitySpikeStrategy()
        val profile = TimeframeProfile.forInterval("5m")
        val base = List(20) { i ->
            AnalyzedCandle(
                candle = Candle(i * 300_000L, 100.0, 100.4, 99.6, 100.0, 100.0, (i + 1) * 300_000L - 1),
                fastEma = 100.0, slowEma = 100.2, rsi = 42.0, volumeAvg = 100.0,
                atr = 0.5, atrPct = 0.005, plusDi = 15.0, minusDi = 22.0, adx = 24.0,
                bbMid = 100.0, bbUpper = 101.0, bbLower = 99.0
            )
        }
        // Flash crash wicking 2x ATR below fastEma, high volume spike, oversold RSI <= 30, snapping back above mid-candle.
        val panicBar = AnalyzedCandle(
            candle = Candle(20 * 300_000L, 99.5, 99.8, 97.6, 99.3, 220.0, 21 * 300_000L - 1),
            fastEma = 99.6, slowEma = 100.0, rsi = 26.0, volumeAvg = 100.0,
            atr = 0.6, atrPct = 0.006, plusDi = 16.0, minusDi = 28.0, adx = 27.0,
            bbMid = 99.8, bbUpper = 101.0, bbLower = 98.6
        )
        val signal = strat.generateSignal(base + panicBar, null, profile, BotConfig(dangerMarketMode = true))
        assertEquals(PositionSide.LONG, signal)
    }

    @Test
    fun resolveStrategyVote_picksMajorityWhenConsensusOffAndSkipsOnTieOrConsensus() {
        val t = TrendStrategy()
        val m = MomentumStrategy()
        val vs = VolatilitySpikeStrategy()
        val votes = mapOf<TradingStrategy, PositionSide?>(
            t to PositionSide.LONG,
            m to PositionSide.LONG,
            vs to PositionSide.SHORT
        )
        val (majority, err1) = resolveStrategyVote(votes, requireConsensus = false, totalStrategies = 3)
        assertEquals(null, err1)
        assertEquals(PositionSide.LONG, majority?.side)
        assertEquals(2, majority?.consensusCount)

        val (blocked, err2) = resolveStrategyVote(votes, requireConsensus = true, totalStrategies = 3)
        assertEquals(null, blocked)
        assertTrue(err2 != null && err2.contains("conflicting"))

        val tieVotes = mapOf<TradingStrategy, PositionSide?>(t to PositionSide.LONG, vs to PositionSide.SHORT)
        val (tied, err3) = resolveStrategyVote(tieVotes, requireConsensus = false, totalStrategies = 2)
        assertEquals(null, tied)
        assertTrue(err3 != null && err3.contains("tied"))
    }

    @Test
    fun dangerMarketMode_expandsStopLossCapAndWorthTradingFloor() {
        val normalPlan = SizingUtils.buildExitPlan(0.01, 2.8, 1.6, BotConfig(dangerMarketMode = false))!!
        val dangerPlan = SizingUtils.buildExitPlan(0.01, 2.8, 1.6, BotConfig(dangerMarketMode = true))!!
        assertEquals(0.018, normalPlan.slPct, 0.0001)
        assertEquals(0.025, dangerPlan.slPct, 0.0001)
    }

    @Test
    fun regimeRouter_weightsTrendingStrategiesAboveMeanReversion() {
        val trendBar = AnalyzedCandle(
            candle = Candle(0L, 100.0, 101.0, 99.5, 100.8, 150.0, 299_999L),
            fastEma = 100.5, slowEma = 99.8, rsi = 60.0, volumeAvg = 100.0,
            atr = 0.3, atrPct = 0.003, plusDi = 28.0, minusDi = 14.0, adx = 27.0,
            bbMid = 100.0, bbUpper = 101.0, bbLower = 99.0
        )
        val votes = mapOf<TradingStrategy, PositionSide?>(
            TrendStrategy() to PositionSide.LONG,
            MeanReversionStrategy() to PositionSide.SHORT
        )
        val outcome = RegimeRouter.resolveWeightedVote(votes, trendBar, null, BotConfig(signalInterval = "5m"))
        assertEquals(MarketRegime.TRENDING, outcome.regime)
        assertEquals(PositionSide.LONG, outcome.vote?.side)
        assertTrue(outcome.longScore > outcome.shortScore)
    }

    @Test
    fun sizingUtils_clampsQtyToRemainingPortfolioMarginHeadroom() {
        val cfg = BotConfig(leverage = 3, maxPortfolioMarginPct = BigDecimal("0.20"), maxOpenRiskPct = BigDecimal("0.05"))
        val filter = ExchangeFilter("ETHUSDT", BigDecimal("0.001"), BigDecimal("0.001"), BigDecimal("100"), BigDecimal("0.01"), BigDecimal("5"))
        // equity=1000, maxMargin=200, currentMargin=170 -> availMargin=30 -> maxNotional=90 -> at price=3000 maxQty=0.030
        val clamped = SizingUtils.clampQtyToHeadroom(
            desiredQty = BigDecimal("0.100"),
            floorQty = BigDecimal("0.002"),
            price = BigDecimal("3000"),
            slPct = 0.01,
            equity = BigDecimal("1000"),
            currentRisk = BigDecimal.ZERO,
            currentMargin = BigDecimal("170"),
            filter = filter,
            config = cfg
        )
        assertEquals(0, BigDecimal("0.030").compareTo(clamped))
    }

    @Test
    fun smartScanner_filtersZeroVolumeAndAppliesHysteresis() {
        val cfg = BotConfig(signalInterval = "5m")
        fun mkSeries(vol: Double, atrPct: Double): List<AnalyzedCandle> = listOf(
            AnalyzedCandle(
                candle = Candle(0L, 100.0, 101.0, 99.0, 100.5, vol, 299_999L),
                fastEma = 100.2, slowEma = 100.0, rsi = 55.0, volumeAvg = 100.0,
                atr = 100.0 * atrPct, atrPct = atrPct, plusDi = 24.0, minusDi = 14.0, adx = 25.0,
                bbMid = 100.0, bbUpper = 101.0, bbLower = 99.0
            )
        )
        val picks = SmartSymbolScanner.rankWatchlist(
            seriesBySymbol = mapOf("DEAD0USDT" to mkSeries(0.0, 0.005), "SOLUSDT" to mkSeries(150.0, 0.004)),
            telemetryBySymbol = emptyMap(),
            config = cfg,
            maxPicks = 3
        )
        assertEquals(1, picks.size)
        assertEquals("SOLUSDT", picks.first().symbol)

        val noSwap = SmartSymbolScanner.selectWithHysteresis(
            currentSymbols = listOf("BTCUSDT", "ETHUSDT", "AVAXUSDT"),
            picks = listOf(
                com.nexo.binance.core.model.SmartScanPick("SOLUSDT", 10.5, 0.004, 25.0, ""),
                com.nexo.binance.core.model.SmartScanPick("AVAXUSDT", 9.8, 0.004, 24.0, "")
            ),
            targetSize = 3,
            minScoreAdvantage = 2.0
        )
        assertEquals(null, noSwap)
    }
}


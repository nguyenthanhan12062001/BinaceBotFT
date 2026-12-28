package com.nexo.binance.core.engine

import com.nexo.binance.core.common.Indicators
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.PaperStoreState
import com.nexo.binance.core.model.PositionSide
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
}

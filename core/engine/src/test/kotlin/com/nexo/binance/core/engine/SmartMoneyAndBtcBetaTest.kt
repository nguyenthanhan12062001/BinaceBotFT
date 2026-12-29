package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.OrderflowSnapshot
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.TrendCandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class SmartMoneyAndBtcBetaTest {

    private fun bar(
        ts: Long,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        volume: Double = 100.0,
        atrPct: Double = 0.004,
        adx: Double = 26.0
    ): AnalyzedCandle = AnalyzedCandle(
        candle = Candle(ts, open, high, low, close, volume, ts + 1_800_000L),
        fastEma = close,
        slowEma = close * 0.995,
        rsi = 55.0,
        volumeAvg = 100.0,
        atr = close * atrPct,
        atrPct = atrPct,
        plusDi = 25.0,
        minusDi = 15.0,
        adx = adx,
        bbMid = close,
        bbUpper = close * 1.01,
        bbLower = close * 0.99
    )

    private fun trendBar(ts: Long, close: Double, ema: Double, slope: Double): TrendCandle =
        TrendCandle(
            candle = Candle(ts, close * 0.995, close * 1.005, close * 0.99, close, 1000.0, ts + 14_400_000L),
            trendEma = ema,
            slope = slope
        )

    @Test
    fun smartMoneyGuardFiltersLiveFlowTelemetryAccurately() {
        val cfg = BotConfig(smartMoneyMode = true)
        val frame = List(25) { i -> bar(i * 1_800_000L, 100.0, 101.0, 99.0, 100.5) }

        val alignedLong = OrderflowSnapshot(
            symbol = "ETHUSDT",
            topTraderLongRatio = 0.60,
            oiChangePct = 1.4,
            takerBuySellRatio = 1.08
        )
        assertNull(ProfitGuards.checkSmartMoneyGuard(PositionSide.LONG, alignedLong, frame, cfg))

        val crowdedLong = alignedLong.copy(topTraderLongRatio = 0.72)
        assertNotNull(ProfitGuards.checkSmartMoneyGuard(PositionSide.LONG, crowdedLong, frame, cfg))

        val weakOi = alignedLong.copy(oiChangePct = 0.3)
        assertNotNull(ProfitGuards.checkSmartMoneyGuard(PositionSide.LONG, weakOi, frame, cfg))

        val weakTaker = alignedLong.copy(takerBuySellRatio = 0.99)
        assertNotNull(ProfitGuards.checkSmartMoneyGuard(PositionSide.LONG, weakTaker, frame, cfg))

        val alignedShort = OrderflowSnapshot(
            symbol = "ETHUSDT",
            topTraderLongRatio = 0.40,
            oiChangePct = 1.2,
            takerBuySellRatio = 0.94
        )
        assertNull(ProfitGuards.checkSmartMoneyGuard(PositionSide.SHORT, alignedShort, frame, cfg))

        val crowdedShort = alignedShort.copy(topTraderLongRatio = 0.28)
        assertNotNull(ProfitGuards.checkSmartMoneyGuard(PositionSide.SHORT, crowdedShort, frame, cfg))
    }

    @Test
    fun smartMoneyGuardFallsBackToVolumeAndCloseConvictionWithoutLiveFlow() {
        val cfg = BotConfig(smartMoneyMode = true)
        val baseBars = List(20) { i -> bar(i * 1_800_000L, 100.0, 101.0, 99.0, 100.0, volume = 100.0) }

        val strongLong = baseBars + bar(20 * 1_800_000L, 100.0, 102.0, 99.8, 101.6, volume = 140.0)
        assertNull(ProfitGuards.checkSmartMoneyGuard(PositionSide.LONG, null, strongLong, cfg))

        val lowVol = baseBars + bar(20 * 1_800_000L, 100.0, 102.0, 99.8, 101.6, volume = 105.0)
        assertNotNull(ProfitGuards.checkSmartMoneyGuard(PositionSide.LONG, null, lowVol, cfg))

        val weakClose = baseBars + bar(20 * 1_800_000L, 100.0, 102.0, 99.0, 100.0, volume = 150.0)
        assertNotNull(ProfitGuards.checkSmartMoneyGuard(PositionSide.LONG, null, weakClose, cfg))

        val strongShort = baseBars + bar(20 * 1_800_000L, 101.0, 101.5, 99.0, 99.4, volume = 135.0)
        assertNull(ProfitGuards.checkSmartMoneyGuard(PositionSide.SHORT, null, strongShort, cfg))
    }

    @Test
    fun btcBetaGuardChecksTrendBetaAndRelativeStrength() {
        val cfg = BotConfig(btcBetaMode = true)
        val bullBtc = listOf(
            trendBar(0L, 60_000.0, 59_000.0, 120.0),
            trendBar(14_400_000L, 60_600.0, 59_300.0, 150.0) // +1.0% BTC move
        )
        val strongAlt = listOf(
            bar(14_400_000L, 100.0, 101.0, 99.5, 100.0),
            bar(16_200_000L, 100.0, 102.0, 99.9, 101.4) // +1.4% alt move
        )
        val weakAlt = listOf(
            bar(14_400_000L, 100.0, 101.0, 99.5, 100.0),
            bar(16_200_000L, 100.0, 100.6, 99.8, 100.3) // +0.3% alt move
        )

        // BTC itself allowed when aligned
        assertNull(ProfitGuards.checkBtcBetaGuard("BTCUSDT", PositionSide.LONG, strongAlt, bullBtc, 1.0, cfg))
        // Opposite BTC trend blocked
        assertNotNull(ProfitGuards.checkBtcBetaGuard("SOLUSDT", PositionSide.SHORT, strongAlt, bullBtc, 1.6, cfg))
        // Flat BTC slope blocked
        val flatBtc = listOf(
            trendBar(0L, 60_000.0, 59_900.0, 0.2),
            trendBar(14_400_000L, 60_010.0, 59_905.0, 0.2)
        )
        assertNotNull(ProfitGuards.checkBtcBetaGuard("SOLUSDT", PositionSide.LONG, strongAlt, flatBtc, 1.6, cfg))
        // Low beta alt blocked
        assertNotNull(ProfitGuards.checkBtcBetaGuard("BNBUSDT", PositionSide.LONG, strongAlt, bullBtc, 0.95, cfg))
        // Lagging alt RS blocked
        assertNotNull(ProfitGuards.checkBtcBetaGuard("SOLUSDT", PositionSide.LONG, weakAlt, bullBtc, 1.5, cfg))
        // High-beta leader aligned with BTC passes
        assertNull(ProfitGuards.checkBtcBetaGuard("SOLUSDT", PositionSide.LONG, strongAlt, bullBtc, 1.5, cfg))
    }

    @Test
    fun betaSizeMultiplierAndScannerPrioritizeHighBetaPairsSafely() {
        val betaCfg = BotConfig(btcBetaMode = true, signalInterval = "30m")
        val offCfg = BotConfig(btcBetaMode = false, signalInterval = "30m")

        assertEquals(1.0 / 1.8, InstitutionalRisk.betaSizeMultiplier(1.8, betaCfg).toDouble(), 1e-4)
        assertEquals(0.45, InstitutionalRisk.betaSizeMultiplier(3.0, betaCfg).toDouble(), 1e-9)
        assertEquals(1.0, InstitutionalRisk.betaSizeMultiplier(0.8, betaCfg).toDouble(), 1e-9)
        assertEquals(BigDecimal.ONE, InstitutionalRisk.betaSizeMultiplier(1.8, offCfg))

        val identicalSeries = List(40) { i -> bar(i * 1_800_000L, 100.0, 100.6, 99.6, 100.2, volume = 120.0) }
        val picks = SmartSymbolScanner.rankWatchlist(
            seriesBySymbol = mapOf("LOWBETAUSDT" to identicalSeries, "HIGHBETAUSDT" to identicalSeries),
            telemetryBySymbol = mapOf("LOWBETAUSDT" to (0.0001 to 0.0002), "HIGHBETAUSDT" to (0.0001 to 0.0002)),
            config = betaCfg,
            maxPicks = 2,
            betaBySymbol = mapOf("LOWBETAUSDT" to 0.80, "HIGHBETAUSDT" to 1.65)
        )
        assertEquals("HIGHBETAUSDT", picks.first().symbol)
        assertTrue(picks.first().score > picks.last().score)
        assertTrue(picks.first().reason.contains("β=1.65"))
    }
}

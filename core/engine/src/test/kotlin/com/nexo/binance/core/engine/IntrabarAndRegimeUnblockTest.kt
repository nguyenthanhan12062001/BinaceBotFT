package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TimeframeProfile
import com.nexo.binance.core.model.TrendCandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

class IntrabarAndRegimeUnblockTest {

    private fun bar(
        idx: Int,
        openTimeMs: Long = idx * 300_000L,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        volume: Double = 120.0,
        atrPct: Double = 0.004,
        adx: Double = 24.0,
        rsi: Double = 58.0,
        bbWidthRatio: Double = 0.018
    ): AnalyzedCandle = AnalyzedCandle(
        candle = Candle(openTimeMs, open, high, low, close, volume, openTimeMs + 299_999L),
        fastEma = close * 0.998,
        slowEma = close * 0.994,
        rsi = rsi,
        volumeAvg = 100.0,
        atr = close * atrPct,
        atrPct = atrPct,
        plusDi = 28.0,
        minusDi = 14.0,
        adx = adx,
        bbMid = close * 0.997,
        bbUpper = close * (1.0 + bbWidthRatio / 2.0),
        bbLower = close * (1.0 - bbWidthRatio / 2.0),
        vwap = close * 0.995,
        vwapStd = close * 0.002
    )

    @Test
    fun activeTwoSidedVolatileSwingWithShortImpulseOrHighAdxDoesNotFreezeInChoppyWhipsaw() {
        // First 28 bars chop slightly up and down so 20-bar ER stays low,
        // then last 6 bars push cleanly upward with ADX=25 -> must NOT freeze as CHOPPY_WHIPSAW.
        val series = (0 until 36).map { i ->
            val px = when {
                i < 28 -> if (i % 2 == 0) 100.0 else 101.0
                else -> 100.0 + (i - 28) * 0.65
            }
            val atr = if (i < 20) 0.0020 else 0.0042
            bar(
                idx = i,
                open = px - 0.1,
                high = px + 0.25,
                low = px - 0.2,
                close = px,
                atrPct = atr,
                adx = 25.0,
                bbWidthRatio = 0.020
            )
        }
        val cfg = BotConfig(signalInterval = "5m")
        val regime = AdaptiveRegimeDetector.detect(series, null, cfg)
        assertTrue("Expected tradeable regime instead of CHOPPY_WHIPSAW, got $regime", regime != AdaptiveRegime.CHOPPY_WHIPSAW)
        assertTrue(AdaptiveRegimeDetector.sizeScaleFor(regime, cfg) > 0.0)
        assertTrue(AdaptiveRegimeDetector.strategyWeight(StrategyId.TREND, regime, cfg) > 0.0)
        assertEquals(0.0, AdaptiveRegimeDetector.strategyWeight(StrategyId.MOMENTUM, AdaptiveRegime.QUIET_RANGE, cfg), 1e-9)
        assertEquals(0.0, RegimeRouter.strategyWeightForRegime(StrategyId.MOMENTUM, MarketRegime.SIDEWAY), 1e-9)
        assertTrue(AdaptiveRegimeDetector.strategyWeight(StrategyId.MOMENTUM, AdaptiveRegime.SQUEEZE_COIL, cfg) > 0.0)
    }

    @Test
    fun intrabarEntryHelperQualifiesMidCandleImpulseNormalizesVolumeAndRateLimits() {
        val intervalMs = 3_600_000L // 1h
        val closed = (0 until 34).map { i ->
            val px = 100.0 + i * 0.1
            bar(
                idx = i,
                openTimeMs = i * intervalMs,
                open = px - 0.05,
                high = px + 0.15,
                low = px - 0.15,
                close = px,
                volume = 100.0,
                atrPct = 0.004,
                adx = 24.0
            )
        }
        val formingOpen = 34 * intervalMs
        // Forming bar only 2 minutes into a 1h candle, but has strong >1.65x ATR impulse,
        // high close-location conviction (0.94), and 85% raw volume (normalized up to 1.50x cap -> 127.5).
        val forming = bar(
            idx = 34,
            openTimeMs = formingOpen,
            open = 103.4,
            high = 104.9,
            low = 103.3,
            close = 104.8,
            volume = 85.0,
            atrPct = 0.005,
            adx = 26.0
        )
        val display = closed + forming
        val trend = listOf(TrendCandle(forming.candle, trendEma = 101.0, slope = 0.12))

        val stubLongStrategy = object : TradingStrategy {
            override val id: StrategyId = StrategyId.MOMENTUM
            override fun generateSignal(
                signal: List<AnalyzedCandle>,
                trend: List<TrendCandle>?,
                profile: TimeframeProfile,
                config: BotConfig
            ): PositionSide? {
                val cur = signal.last()
                val volOk = cur.volumeAvg != null && cur.candle.volume >= cur.volumeAvg!! * profile.volumeMult
                return if (volOk && cur.candle.close > cur.candle.open) PositionSide.LONG else null
            }
            override fun exitPlan(last: AnalyzedCandle, profile: TimeframeProfile, config: BotConfig) = null
        }

        val cfg = BotConfig(signalInterval = "1h", activeStrategies = setOf(StrategyId.MOMENTUM), intrabarEntryEnabled = true)
        val cache = ConcurrentHashMap<String, Long>()

        // 1. Too early (<45s stabilization) -> blocked
        assertNull(
            IntrabarEntryHelper.evaluateCandidate(
                symbol = "BTCUSDT",
                closedSeries = closed,
                displaySeries = display,
                trendFrame = trend,
                cfg = cfg,
                nowMs = formingOpen + 20_000L,
                attemptCache = cache,
                strategies = listOf(stubLongStrategy)
            )
        )

        // 2. Disabled toggle -> blocked
        assertNull(
            IntrabarEntryHelper.evaluateCandidate(
                symbol = "BTCUSDT",
                closedSeries = closed,
                displaySeries = display,
                trendFrame = trend,
                cfg = cfg.copy(intrabarEntryEnabled = false),
                nowMs = formingOpen + 120_000L,
                attemptCache = cache,
                strategies = listOf(stubLongStrategy)
            )
        )

        // 3. Past 45s with strong impulse (1.6 vs ~0.41 atr) & normalized volume -> triggers LONG
        val candidate = IntrabarEntryHelper.evaluateCandidate(
            symbol = "BTCUSDT",
            closedSeries = closed,
            displaySeries = display,
            trendFrame = trend,
            cfg = cfg,
            nowMs = formingOpen + 120_000L,
            attemptCache = cache,
            strategies = listOf(stubLongStrategy)
        )
        assertNotNull(candidate)
        assertEquals(PositionSide.LONG, candidate?.side)
        assertEquals(StrategyId.MOMENTUM, candidate?.strategy)
        assertTrue(candidate?.strongImpulse == true)
        assertTrue((candidate?.evalSignalFrame?.last()?.candle?.volume ?: 0.0) > 100.0)

        // 4. Duplicate evaluation 60s later on the same (openTime, LONG) -> throttled
        assertNull(
            IntrabarEntryHelper.evaluateCandidate(
                symbol = "BTCUSDT",
                closedSeries = closed,
                displaySeries = display,
                trendFrame = trend,
                cfg = cfg,
                nowMs = formingOpen + 180_000L,
                attemptCache = cache,
                strategies = listOf(stubLongStrategy)
            )
        )
        // 5. Reversal strategy (MEAN_REVERSION) must NEVER trigger mid-candle intrabar
        val mrStub = object : TradingStrategy {
            override val id: StrategyId = StrategyId.MEAN_REVERSION
            override fun generateSignal(signal: List<AnalyzedCandle>, trend: List<TrendCandle>?, profile: TimeframeProfile, config: BotConfig) = PositionSide.LONG
            override fun exitPlan(last: AnalyzedCandle, profile: TimeframeProfile, config: BotConfig) = null
        }
        assertNull(
            IntrabarEntryHelper.evaluateCandidate(
                symbol = "BTCUSDT",
                closedSeries = closed,
                displaySeries = display,
                trendFrame = trend,
                cfg = cfg,
                nowMs = formingOpen + 240_000L,
                attemptCache = ConcurrentHashMap(),
                strategies = listOf(mrStub)
            )
        )

        // 6. Upper-wick fakeout (closeLoc < 0.65) must be blocked
        val wickFakeout = forming.copy(candle = forming.candle.copy(high = 106.0, close = 104.2))
        assertNull(
            IntrabarEntryHelper.evaluateCandidate(
                symbol = "BTCUSDT",
                closedSeries = closed,
                displaySeries = closed + wickFakeout,
                trendFrame = trend,
                cfg = cfg,
                nowMs = formingOpen + 240_000L,
                attemptCache = ConcurrentHashMap(),
                strategies = listOf(stubLongStrategy)
            )
        )
    }
}

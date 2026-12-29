package com.nexo.binance.core.engine

import com.nexo.binance.core.model.*
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class CaitienEnhancementsTest {

    private fun bar(
        idx: Int,
        close: Double,
        atrPct: Double = 0.003,
        adx: Double = 18.0,
        bbWidthRatio: Double = 0.015,
        rsi: Double = 50.0,
        high: Double = close + 0.5,
        low: Double = close - 0.5,
        vol: Double = 100.0
    ): AnalyzedCandle = AnalyzedCandle(
        candle = Candle(idx * 300_000L, close - 0.2, high, low, close, vol, (idx + 1) * 300_000L - 1),
        fastEma = close,
        slowEma = close,
        rsi = rsi,
        volumeAvg = 100.0,
        atr = close * atrPct,
        atrPct = atrPct,
        plusDi = 20.0,
        minusDi = 18.0,
        adx = adx,
        bbMid = close,
        bbUpper = close * (1.0 + bbWidthRatio * 0.5),
        bbLower = close * (1.0 - bbWidthRatio * 0.5)
    )

    @Test
    fun microGridBollingerRejectionAndNarrowBoxWork() {
        val cfg = BotConfig(signalInterval = "15m", activeStrategies = setOf(StrategyId.MEAN_REVERSION))
        val strats = StrategyRegistry.build(cfg.activeStrategies)
        val frame = (0 until 24).map { i ->
            val px = if (i == 23) 99.1 else 100.0
            bar(i, px, atrPct = 0.002, adx = 14.0, bbWidthRatio = 0.02, rsi = if (i == 23) 42.0 else 50.0, low = px - 0.2, high = px + 0.2)
        }
        val sig = MicroGridRangeHelper.trySignal("BTCUSDT", frame, AdaptiveRegime.QUIET_RANGE, strats, cfg)
        assertNotNull(sig)
        assertEquals(PositionSide.LONG, sig?.side)
    }

    @Test
    fun smartSymbolScannerAnchorSubFeeRotation() {
        val cfg = BotConfig(signalInterval = "15m")
        val lowAtrSeries = mapOf(
            "BTCUSDT" to listOf(bar(0, 90000.0, atrPct = 0.00010)),
            "ETHUSDT" to listOf(bar(0, 3000.0, atrPct = 0.00012))
        )
        val (streak1, rot1) = SmartSymbolScanner.evaluateAnchorSubFeeRotation(lowAtrSeries, cfg, previousStreak = 2, thresholdCycles = 3)
        assertEquals(3, streak1)
        assertTrue(rot1)
    }

    @Test
    fun lossStreakRiskHalfTriggerAndReset() {
        var state = EngineState(consecutiveLosses = 2, lossStreakRiskHalf = false)
        val cfg = BotConfig()
        val slot = PositionSlot(
            key = "BTCUSDT:LONG", symbol = "BTCUSDT", side = PositionSide.LONG,
            status = SlotStatus.OPEN, strategy = StrategyId.TREND, clientOrderId = "c1",
            openTimeMs = 1000L, plan = ExitPlan(0.01, 0.02)
        )
        state = TradingEnginePipelineHelper.applyScopedCooldownsOnClose(state, slot, BigDecimal("-10"), 2000L, cfg) { _, _, _, _ -> }
        assertTrue(state.lossStreakRiskHalf)
        assertEquals(3, state.consecutiveLosses)

        // Reset on win
        state = TradingEnginePipelineHelper.applyScopedCooldownsOnClose(state, slot, BigDecimal("20"), 3000L, cfg) { _, _, _, _ -> }
        assertFalse(state.lossStreakRiskHalf)
        assertEquals(0, state.consecutiveLosses)
    }
}

package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AiPositionWatchAdvice
import com.nexo.binance.core.model.AiWatchAction
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.PaperStoreState
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SlotStatus
import com.nexo.binance.core.model.StrategyId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class AdaptiveRegimeAndWatcherTest {

    private fun bar(
        idx: Int,
        close: Double,
        atrPct: Double = 0.002,
        adx: Double = 16.0,
        bbWidthRatio: Double = 0.012,
        rsi: Double = 50.0
    ): AnalyzedCandle = AnalyzedCandle(
        candle = Candle(idx * 900_000L, close - 0.05, close + 0.1, close - 0.1, close, 100.0, (idx + 1) * 900_000L - 1),
        fastEma = close,
        slowEma = close,
        rsi = rsi,
        volumeAvg = 100.0,
        atr = close * atrPct,
        atrPct = atrPct,
        plusDi = 18.0,
        minusDi = 17.0,
        adx = adx,
        bbMid = close,
        bbUpper = close * (1.0 + bbWidthRatio / 2.0),
        bbLower = close * (1.0 - bbWidthRatio / 2.0)
    )

    @Test
    fun uniformFlatSeriesDoesNotTriggerVolatilityShock() {
        val flat = (0 until 45).map { i -> bar(i, 100.0, atrPct = 0.0015, adx = 14.0, bbWidthRatio = 0.008) }
        val reg = AdaptiveRegimeDetector.detect(flat, null, BotConfig(signalInterval = "15m"))
        assertEquals(AdaptiveRegime.QUIET_RANGE, reg)
    }

    @Test
    fun adaptiveDetectorClassifiesSqueezeTrendChoppyAndShockWithSafetyGate() {
        // SQUEEZE_COIL: bbw compressed in bottom 15% & atr <= 40th percentile
        val squeeze = (0 until 40).map { i ->
            val bbw = if (i < 35) 0.025 else 0.004
            val atr = if (i < 35) 0.004 else 0.0012
            bar(i, 100.0 + (i % 2) * 0.1, atrPct = atr, adx = 17.0, bbWidthRatio = bbw)
        }
        assertEquals(AdaptiveRegime.SQUEEZE_COIL, AdaptiveRegimeDetector.detect(squeeze, null, BotConfig()))

        // CLEAN_TREND: monotone climb (ER high) + ADX >= 22
        val trend = (0 until 40).map { i -> bar(i, 100.0 + i * 0.5, atrPct = 0.003, adx = 28.0, bbWidthRatio = 0.02) }
        assertEquals(AdaptiveRegime.CLEAN_TREND, AdaptiveRegimeDetector.detect(trend, null, BotConfig()))

        // CHOPPY_WHIPSAW: alternating up/down (ER near 0) + atr rank > 35%
        val choppy = (0 until 40).map { i ->
            val px = if (i % 2 == 0) 100.0 else 101.2
            val atr = if (i < 20) 0.002 else 0.0035
            bar(i, px, atrPct = atr, adx = 18.0, bbWidthRatio = 0.022)
        }
        val choppyReg = AdaptiveRegimeDetector.detect(choppy, null, BotConfig())
        assertEquals(AdaptiveRegime.CHOPPY_WHIPSAW, choppyReg)
        assertEquals(0.0, AdaptiveRegimeDetector.sizeScaleFor(choppyReg, BotConfig()), 1e-9)
        assertEquals(0.50, AdaptiveRegimeDetector.sizeScaleFor(choppyReg, BotConfig(antiCrowdMode = true)), 1e-9)

        // VOLATILITY_SHOCK: respects dangerMarketMode = false vs true
        val shock = (0 until 40).map { i ->
            val atr = if (i < 38) 0.0025 else 0.030
            bar(i, 100.0, atrPct = atr, adx = 26.0, bbWidthRatio = 0.04)
        }
        val shockReg = AdaptiveRegimeDetector.detect(shock, null, BotConfig(signalInterval = "15m"))
        assertEquals(AdaptiveRegime.VOLATILITY_SHOCK, shockReg)

        val safeCfg = BotConfig(dangerMarketMode = false)
        assertEquals(0.0, AdaptiveRegimeDetector.strategyWeight(StrategyId.VOLATILITY_SPIKE, shockReg, safeCfg), 1e-9)
        assertEquals(0.0, AdaptiveRegimeDetector.sizeScaleFor(shockReg, safeCfg), 1e-9)

        val dangerCfg = BotConfig(dangerMarketMode = true)
        assertTrue(AdaptiveRegimeDetector.strategyWeight(StrategyId.VOLATILITY_SPIKE, shockReg, dangerCfg) > 0.0)
        assertEquals(0.35, AdaptiveRegimeDetector.sizeScaleFor(shockReg, dangerCfg), 1e-9)
    }

    @Test
    fun aiWatchActionExecutorHandlesTakePartialExtendTpAndConfidenceGates() = runBlocking {
        val cfg = BotConfig(makerTpEnabled = true)
        val filter = ExchangeFilter("ETHUSDT", BigDecimal("0.01"), BigDecimal("0.05"), BigDecimal("100"), BigDecimal("0.01"), BigDecimal("10"))
        val price = BigDecimal("1020") // entry 1000, +2% == 2.0R when slPct=0.01
        val paper = PaperExchange(
            priceProvider = { price },
            initialStore = PaperStoreState(realizedBalance = BigDecimal("2000")),
            feeRate = BigDecimal("0.0005"),
            slippageRate = BigDecimal("0.0001")
        )
        paper.setup()
        paper.market("ETHUSDT", PositionSide.LONG, BigDecimal("1.00"), "EN-1", close = false)

        var slot = PositionSlot(
            key = "ETHUSDT:LONG", symbol = "ETHUSDT", side = PositionSide.LONG,
            status = SlotStatus.OPEN, strategy = StrategyId.MEAN_REVERSION,
            clientOrderId = "EN-1", openTimeMs = 1000L, qty = BigDecimal("1.00"),
            entryPrice = BigDecimal("1000"), markPrice = price,
            plan = ExitPlan(slPct = 0.01, tpPct = 0.02),
            stopPrice = BigDecimal("990"), targetPrice = BigDecimal("1020"),
            regime = "QUIET_RANGE"
        )
        var closedKey: String? = null

        // CLOSE_EARLY blocked below 80% confidence
        val blockedEarly = AiWatchActionExecutor.execute(
            AiPositionWatchAdvice("ETHUSDT:LONG", AiWatchAction.CLOSE_EARLY, confidence = 74, reasonVi = "weak"),
            slot, filter, price, 0.004, cfg, paper,
            onCommit = { slot = it }, onCloseEarly = { k, _ -> closedKey = k }, onHalt = {}, onLog = { _, _, _, _ -> }
        )
        assertFalse(blockedEarly)
        assertEquals(null, closedKey)

        // TAKE_PARTIAL_NOW cuts ~50%, tightens SL, keeps remaining qty valid above minAllowed
        val partialApplied = AiWatchActionExecutor.execute(
            AiPositionWatchAdvice("ETHUSDT:LONG", AiWatchAction.TAKE_PARTIAL_NOW, confidence = 85, reasonVi = "hit box top", partialPct = 0.50),
            slot, filter, price, 0.004, cfg, paper,
            onCommit = { slot = it }, onCloseEarly = { k, _ -> closedKey = k }, onHalt = {}, onLog = { _, _, _, _ -> }
        )
        assertTrue(partialApplied)
        assertEquals(0, BigDecimal("0.50").compareTo(slot.qty))
        assertTrue(slot.plan.partialTpTaken)
        assertTrue(slot.plan.breakevenMoved)

        // EXTEND_TP increases TP but never beyond hard cap (min(slPct*3.8 + rtCost, curTp*1.65))
        val extendedApplied = AiWatchActionExecutor.execute(
            AiPositionWatchAdvice("ETHUSDT:LONG", AiWatchAction.EXTEND_TP, confidence = 82, reasonVi = "clean breakout"),
            slot, filter, price, 0.004, cfg, paper,
            onCommit = { slot = it }, onCloseEarly = { k, _ -> closedKey = k }, onHalt = {}, onLog = { _, _, _, _ -> }
        )
        assertTrue(extendedApplied)
        assertTrue(slot.plan.tpPct > 0.02)
        val rtCost = SizingUtils.effectiveRoundTripCost(cfg, slot.strategy).toDouble()
        assertTrue(slot.plan.tpPct <= minOf(slot.plan.slPct * 3.8 + rtCost, 0.02 * 1.65) + 1e-9)

        // ClosedTradeRecord preserves slot.regime
        val rec = buildClosedTradeRecord(
            slot = slot.copy(closeReason = "tp"),
            res = TradeFillSummary(netPnl = BigDecimal("10"), totalFee = BigDecimal("0.2"), exitPrice = price),
            cfg = cfg,
            closeTimeMs = 5000L
        )
        assertEquals("QUIET_RANGE", rec.regime)

        // Thesis-invalidated CLOSE_EARLY activates at confidence >= 75 when slot carries invalidationThesisVi
        val slotWithThesis = slot.copy(invalidationThesisVi = "Đóng dưới 995")
        val thesisClosed = AiWatchActionExecutor.execute(
            AiPositionWatchAdvice("ETHUSDT:LONG", AiWatchAction.CLOSE_EARLY, confidence = 76, reasonVi = "gãy 995", thesisInvalidated = true),
            slotWithThesis, filter, price, 0.004, cfg, paper,
            onCommit = { slot = it }, onCloseEarly = { k, reason -> closedKey = "$k:$reason" }, onHalt = {}, onLog = { _, _, _, _ -> }
        )
        assertTrue(thesisClosed)
        assertEquals("ETHUSDT:LONG:ai_thesis_invalidated", closedKey)
    }

    @Test
    fun microGridRangeHelperTriggersAtBoxEdgesInQuietRangeAndRespectsDefaultStrategies() {
        val def = BotConfig()
        assertTrue(StrategyId.MEAN_REVERSION in def.activeStrategies)
        assertTrue(StrategyId.SQUEEZE in def.activeStrategies)

        val strats = StrategyRegistry.build(def.activeStrategies)
        val rangeSeries = (0 until 24).map { i ->
            val px = when {
                i == 23 -> 99.15 // near bottom of 99.05..100.70 box
                i % 4 == 0 -> 100.60
                i % 4 == 2 -> 99.15
                else -> 99.90
            }
            bar(i, px, atrPct = 0.0022, adx = 14.0, bbWidthRatio = 0.012, rsi = if (i == 23) 40.0 else 50.0)
        }
        val longGrid = MicroGridRangeHelper.trySignal("BTCUSDT", rangeSeries, AdaptiveRegime.QUIET_RANGE, strats, def)
        assertEquals(PositionSide.LONG, longGrid?.side)
        assertTrue((longGrid?.plan?.tpPct ?: 0.0) > (longGrid?.plan?.slPct ?: 1.0))

        // Disabled outside QUIET_RANGE
        assertEquals(null, MicroGridRangeHelper.trySignal("BTCUSDT", rangeSeries, AdaptiveRegime.CLEAN_TREND, strats, def))
    }
}

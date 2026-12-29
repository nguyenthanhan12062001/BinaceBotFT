package com.nexo.binance.core.engine

import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.SignalAuditRecord
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TimeframeProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class ResearchAndGuardTest {

    @Test
    fun timeframeProfileIncludes30mTo4h() {
        val p = TimeframeProfile.forInterval("30m")
        assertEquals("30m", p.signalInterval)
        assertEquals("4h", p.trendInterval)
        assertEquals(30, p.intervalMinutes)
        assertEquals(0.20, p.maxCostR, 1e-6)
        assertEquals(0.028, p.maxSlPctCap, 1e-6)
    }

    @Test
    fun skipIfSlExceedsCapReturnsNullInsteadOfClamping() {
        val cfgClamp = BotConfig(signalInterval = "15m", maxSlPct = 0.015, skipIfSlExceedsCap = false)
        val clamped = SizingUtils.buildExitPlan(atrPct = 0.01, slAtr = 2.5, rr = 1.8, config = cfgClamp)
        assertNotNull(clamped)
        assertEquals(0.015, clamped!!.slPct, 1e-6)

        val cfgSkip = cfgClamp.copy(skipIfSlExceedsCap = true)
        val skipped = SizingUtils.buildExitPlan(atrPct = 0.01, slAtr = 2.5, rr = 1.8, config = cfgSkip)
        assertNull(skipped)
    }

    @Test
    fun maxCostROverrideAppliesInEffectiveMaxCostR() {
        val cfg = BotConfig(signalInterval = "15m", maxCostROverride = 0.15)
        assertEquals(0.15, SizingUtils.effectiveMaxCostR(cfg), 1e-6)
    }

    @Test
    fun applyAiRiskScaleNeverIncreasesAboveOneX() {
        val cfg = BotConfig(leverage = 3, maxOpenRiskPct = BigDecimal("0.05"), maxPortfolioMarginPct = BigDecimal("0.8"))
        val filter = ExchangeFilter("BTCUSDT", BigDecimal("0.001"), BigDecimal("0.001"), BigDecimal("100"), BigDecimal("0.1"), BigDecimal("5"))
        val riskMgr = PortfolioRiskManager(cfg.maxOpenRiskPct, cfg.maxPortfolioMarginPct, 3, BigDecimal("0.6"))
        val base = SizedEntryMetrics(
            mult = BigDecimal.ONE,
            qty = BigDecimal("0.100"),
            notional = BigDecimal("6000"),
            risk = BigDecimal("60"),
            margin = BigDecimal("2000")
        )
        val boosted = applyAiRiskScale(
            current = base, aiScaleRaw = 1.5, baseQty = BigDecimal("0.100"), floorQty = BigDecimal("0.001"),
            price = BigDecimal("60000"), slPct = 0.01, equity = BigDecimal("10000"),
            currentRisk = BigDecimal.ZERO, currentMargin = BigDecimal.ZERO, sameSideCount = 0,
            filter = filter, cfg = cfg, riskMgr = riskMgr
        )
        assertEquals(0, boosted.qty.compareTo(base.qty))
        val reduced = applyAiRiskScale(
            current = base, aiScaleRaw = 0.6, baseQty = BigDecimal("0.100"), floorQty = BigDecimal("0.001"),
            price = BigDecimal("60000"), slPct = 0.01, equity = BigDecimal("10000"),
            currentRisk = BigDecimal.ZERO, currentMargin = BigDecimal.ZERO, sameSideCount = 0,
            filter = filter, cfg = cfg, riskMgr = riskMgr
        )
        assertTrue(reduced.qty < base.qty)
    }

    @Test
    fun webhookParserAcceptsUsdtAndUsdc() {
        val usdcJson = """{"token":"secret123","symbol":"BTCUSDC.P","side":"LONG","strategy":"trend"}"""
        val res = TradingViewWebhookParser.parseAndValidate(usdcJson, "secret123")
        assertTrue(res.isSuccess)
        assertEquals("BTCUSDC", res.getOrThrow().symbol)

        val usdtJson = """{"token":"secret123","symbol":"ETHUSDT","side":"SHORT"}"""
        assertTrue(TradingViewWebhookParser.parseAndValidate(usdtJson, "secret123").isSuccess)

        val badJson = """{"token":"secret123","symbol":"ETHBTC","side":"LONG"}"""
        assertTrue(TradingViewWebhookParser.parseAndValidate(badJson, "secret123").isFailure)
    }

    @Test
    fun researchJournalCsvAndWeeklyDigestSampleGuard() {
        val rec = SignalAuditRecord(
            timestampMs = 1_700_000_000_000L,
            symbol = "BTCUSDC",
            side = PositionSide.LONG,
            strategy = StrategyId.TREND,
            regime = "TREND_UP",
            taken = true,
            reason = "entered",
            atrPct = 0.004,
            adx = 24.5,
            rsi = 56.0,
            costR = 0.12,
            slPct = 0.01,
            tpPct = 0.02,
            aiAllowed = true,
            aiLatencyMs = 420L,
            aiReason = "trend ok"
        )
        val csv = ResearchJournal.exportSignalAuditCsv(listOf(rec))
        assertTrue(csv.contains("atr_pct,adx,rsi,cost_r"))
        assertTrue(csv.contains("BTCUSDC"))
        assertTrue(csv.contains("420"))

        val now = 1_700_000_000_000L
        val trades = (1..10).map { i ->
            ClosedTradeRecord(
                id = "t$i", mode = com.nexo.binance.core.model.BotMode.PAPER, symbol = "BTCUSDT",
                side = PositionSide.LONG, strategy = StrategyId.TREND, consensusCount = 1,
                qty = 0.01, entryPrice = 60000.0, exitPrice = 60600.0, netPnl = 5.0, feeUsdt = 0.5,
                openTimeMs = now - 3_600_000L, closeTimeMs = now - 1_000L, exitReason = "tp", regime = "TREND_UP"
            )
        }
        val digestSmall = ResearchJournal.buildWeeklyDigest(trades, nowMs = now, lookbackDays = 7, minSamples = 30)
        assertFalse(digestSmall.sufficientOverall)
        assertTrue(digestSmall.warningsVi.isNotEmpty())

        val moreTrades = (1..35).map { i ->
            ClosedTradeRecord(
                id = "m$i", mode = com.nexo.binance.core.model.BotMode.PAPER, symbol = "BTCUSDT",
                side = PositionSide.LONG, strategy = StrategyId.TREND, consensusCount = 1,
                qty = 0.01, entryPrice = 60000.0, exitPrice = 60600.0, netPnl = 5.0, feeUsdt = 0.5,
                openTimeMs = now - 3_600_000L, closeTimeMs = now - 1_000L, exitReason = "tp", regime = "TREND_UP"
            )
        }
        val digestLarge = ResearchJournal.buildWeeklyDigest(moreTrades, nowMs = now, lookbackDays = 7, minSamples = 30)
        assertTrue(digestLarge.sufficientOverall)
        assertTrue(digestLarge.buckets.any { it.sufficientSamples })
    }
}

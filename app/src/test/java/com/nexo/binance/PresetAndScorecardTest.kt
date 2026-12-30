package com.nexo.binance

import com.nexo.binance.core.data.runtime.AiScorecardTracker
import com.nexo.binance.core.data.runtime.mergeScenarioPreset
import com.nexo.binance.core.model.AiMarketBias
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotScenarioPreset
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.math.BigDecimal

@RunWith(RobolectricTestRunner::class)
class PresetAndScorecardTest {

    @Test
    fun switchingFromScalpHighWrToConservativeResetsAllLeakedFields() {
        val base = BotConfig()
        val scalp = mergeScenarioPreset(base, BotScenarioPreset.SCALP_HIGH_WR)
        assertEquals(1.80, scalp.slAtrOverride!!, 1e-9)
        assertEquals(1.50, scalp.rrOverride!!, 1e-9)
        assertEquals(1.00, scalp.breakevenR, 1e-9)
        assertEquals(1.10, scalp.partialTpR, 1e-9)
        assertFalse(scalp.marketFallbackOnTimeoutEnabled)
        assertEquals(0, scalp.maxDailyLossPct.compareTo(BigDecimal("0.025")))
        assertEquals(0, scalp.correlationPenalty.compareTo(BigDecimal("0.85")))

        val conservative = mergeScenarioPreset(scalp, BotScenarioPreset.CONSERVATIVE)
        assertNull(conservative.slAtrOverride)
        assertNull(conservative.rrOverride)
        assertEquals(1.25, conservative.breakevenR, 1e-9)
        assertEquals(1.0, conservative.partialTpR, 1e-9)
        assertFalse(conservative.marketFallbackOnTimeoutEnabled)
        assertEquals(0, conservative.maxDailyLossPct.compareTo(BigDecimal("0.01")))
        assertEquals(0, conservative.correlationPenalty.compareTo(BigDecimal("0.6")))
        assertTrue(conservative.strictEntryFiltersEnabled)
        assertTrue(conservative.btcMacroFilterEnabled)
        assertTrue(conservative.rsFundingGuardEnabled)
    }

    @Test
    fun scorecardUsesRealSlTpFeesAndPersistsViaJson() {
        val tracker = AiScorecardTracker()
        tracker.recordEvaluated(allowed = false)
        // entry=100, sl=2%, tp=4%, risk=10 -> notional=500, rtFee=0.0012 -> feeCost=0.60
        tracker.recordBlocked(
            symbol = "BTCUSDT",
            side = PositionSide.LONG,
            strategy = StrategyId.TREND,
            entryPrice = 100.0,
            slPct = 0.02,
            tpPct = 0.04,
            estRiskUsdt = 10.0,
            roundTripFeePct = 0.0012
        )
        // Hits SL at 97.5 -> saved loss = risk (10) + fee (0.60) = 10.60
        tracker.evaluateAgainstPrices(mapOf("BTCUSDT" to 97.5))
        val snap = tracker.snapshot.value
        assertEquals(1, snap.savedCount)
        assertEquals(10.60, snap.savedUsdt, 1e-6)
        assertEquals(10.60, snap.netValueAddedUsdt, 1e-6)

        val restored = AiScorecardTracker()
        restored.importJson(tracker.exportJson())
        assertEquals(1, restored.snapshot.value.savedCount)
        assertEquals(10.60, restored.snapshot.value.savedUsdt, 1e-6)
        assertEquals(1, restored.snapshot.value.totalEvaluated)
    }

    @Test
    fun smallCapitalPresetConfiguresGuardsAndBiasCacheClampsRiskScale() {
        val scalp = mergeScenarioPreset(BotConfig(), BotScenarioPreset.SCALP_HIGH_WR)
        val small = mergeScenarioPreset(scalp, BotScenarioPreset.SMALL_CAPITAL)
        assertEquals("15m", small.signalInterval)
        assertEquals(0.15, small.maxCostROverride!!, 1e-9)
        assertTrue(small.skipIfSlExceedsCap)
        assertEquals(1, small.maxSameSidePositions)
        assertEquals(0, small.maxDailyLossPct.compareTo(BigDecimal("0.03")))
        assertEquals(0, small.maxWeeklyLossPct.compareTo(BigDecimal("0.07")))
        assertEquals(0, small.maxDrawdownPct.compareTo(BigDecimal("0.15")))
        assertEquals(0, small.maxMarginFraction.compareTo(BigDecimal("0.30")))
        assertEquals(0, small.maxPortfolioMarginPct!!.compareTo(BigDecimal("0.60")))
        assertEquals(setOf(StrategyId.TREND, StrategyId.LIQUIDITY_SWEEP), small.activeStrategies)
        assertNull(small.slAtrOverride)
        assertNull(small.rrOverride)
        assertFalse(small.marketFallbackOnTimeoutEnabled)
        assertFalse(small.runnerModeEnabled)
        assertFalse(small.freeRollRiskEnabled)

        val cache = com.nexo.binance.core.data.runtime.AiContextBiasCache(ttlMs = 0L)
        val staleFallback = cache.readInstantDecision("BTCUSDT", PositionSide.LONG, fallbackRiskScaleOnStale = 0.5)
        assertEquals(0.5, staleFallback!!.riskScale, 1e-9)

        val freshCache = com.nexo.binance.core.data.runtime.AiContextBiasCache(ttlMs = 60_000L)
        freshCache.updateFromEntryDecision(
            "BTCUSDT",
            PositionSide.LONG,
            com.nexo.binance.core.model.AiEntryDecision(allow = true, riskScale = 1.8, confidence = 90, reasonVi = "boost")
        )
        val clamped = freshCache.readInstantDecision("BTCUSDT", PositionSide.LONG)
        assertEquals(1.35, clamped!!.riskScale, 1e-9)

        freshCache.updateBriefing(
            com.nexo.binance.core.model.AiMarketBriefing(
                expectedVolatility = "NORMAL",
                preferredRegime = "TREND",
                btcBias = AiMarketBias.BULLISH,
                riskBudgetMultiplier = 0.50,
                summaryVi = "thận trọng"
            )
        )
        val scaledByBriefing = freshCache.readInstantDecision("BTCUSDT", PositionSide.LONG)
        assertEquals(0.675, scaledByBriefing!!.riskScale, 1e-6)
    }

    @Test
    fun antiCrowdPresetConfiguresAntiHuntGuardsAndResetsCleanly() {
        val danger = mergeScenarioPreset(BotConfig(), BotScenarioPreset.DANGER_HUNTER)
        val anti = mergeScenarioPreset(danger, BotScenarioPreset.ANTI_CROWD)
        assertEquals(BotScenarioPreset.ANTI_CROWD, anti.activeScenarioPreset)
        assertEquals("30m", anti.signalInterval)
        assertTrue(anti.antiCrowdMode)
        assertTrue(anti.strictEntryFiltersEnabled)
        assertTrue(anti.btcMacroFilterEnabled)
        assertTrue(anti.skipIfSlExceedsCap)
        assertFalse(anti.dangerMarketMode)
        assertFalse(anti.marketFallbackOnTimeoutEnabled)
        assertFalse(anti.runnerModeEnabled)
        assertEquals(0.15, anti.maxCostROverride!!, 1e-9)
        assertEquals(1, anti.maxSameSidePositions)
        assertEquals(1.15, anti.breakevenR, 1e-9)
        assertEquals(1.40, anti.partialTpR, 1e-9)
        assertEquals(
            setOf(
                StrategyId.LIQUIDITY_SWEEP,
                StrategyId.VWAP_REVERSION,
                StrategyId.TREND,
                StrategyId.MEAN_REVERSION
            ),
            anti.activeStrategies
        )
        assertTrue(anti.validateConstraints().isEmpty())

        val safe = mergeScenarioPreset(anti, BotScenarioPreset.CONSERVATIVE)
        assertFalse(safe.antiCrowdMode)
        assertEquals(BotScenarioPreset.CONSERVATIVE, safe.activeScenarioPreset)
    }

    @Test
    fun smartMoneyAndBtcBetaPresetsConfigureAndResetCleanly() {
        val sm = mergeScenarioPreset(BotConfig(), BotScenarioPreset.SMART_MONEY)
        assertEquals(BotScenarioPreset.SMART_MONEY, sm.activeScenarioPreset)
        assertEquals("30m", sm.signalInterval)
        assertTrue(sm.smartMoneyMode)
        assertFalse(sm.btcBetaMode)
        assertFalse(sm.antiCrowdMode)
        assertTrue(sm.btcMacroFilterEnabled)
        assertTrue(sm.orderflowFilterEnabled)
        assertTrue(sm.runnerModeEnabled)
        assertFalse(sm.marketFallbackOnTimeoutEnabled)
        assertEquals(1.25, sm.breakevenR, 1e-9)
        assertEquals(1.50, sm.partialTpR, 1e-9)
        assertEquals(setOf(StrategyId.TREND, StrategyId.SQUEEZE, StrategyId.MOMENTUM), sm.activeStrategies)
        assertTrue("SMART_MONEY constraints: ${sm.validateConstraints()}", sm.validateConstraints().isEmpty())

        val beta = mergeScenarioPreset(sm, BotScenarioPreset.BTC_BETA)
        assertEquals(BotScenarioPreset.BTC_BETA, beta.activeScenarioPreset)
        assertEquals("30m", beta.signalInterval)
        assertTrue(beta.btcBetaMode)
        assertFalse(beta.smartMoneyMode)
        assertTrue(beta.smartScannerEnabled)
        assertEquals(0, beta.maxPortfolioBetaRiskPct.compareTo(BigDecimal("0.025")))
        assertTrue(beta.btcMacroFilterEnabled)
        assertTrue(beta.runnerModeEnabled)
        assertFalse(beta.marketFallbackOnTimeoutEnabled)
        assertEquals(setOf(StrategyId.TREND, StrategyId.MOMENTUM, StrategyId.SQUEEZE), beta.activeStrategies)
        assertTrue("BTC_BETA constraints: ${beta.validateConstraints()}", beta.validateConstraints().isEmpty())

        val safe = mergeScenarioPreset(beta, BotScenarioPreset.CONSERVATIVE)
        assertFalse(safe.smartMoneyMode)
        assertFalse(safe.btcBetaMode)
        assertEquals(BotScenarioPreset.CONSERVATIVE, safe.activeScenarioPreset)
    }

    @Test
    fun smartScalp5mPresetConfiguresCorrectly() {
        val base = BotConfig()
        val scalp = mergeScenarioPreset(base, BotScenarioPreset.HYPER_SCALP)
        assertEquals("5m", scalp.signalInterval)
        assertTrue(scalp.entryOrderType == EntryOrderType.LIMIT_MAKER)
        assertTrue(scalp.postOnlyMakerEnabled)
        assertFalse(scalp.marketFallbackOnTimeoutEnabled)
        assertEquals(2.1, scalp.slAtrOverride!!, 1e-9)
        assertEquals(1.85, scalp.rrOverride!!, 1e-9)
        assertEquals(1.15, scalp.breakevenR, 1e-9)
        assertEquals(1.30, scalp.partialTpR, 1e-9)
        assertEquals(0.22, scalp.maxCostROverride!!, 1e-9)
        assertTrue(scalp.strictEntryFiltersEnabled)
        assertTrue(scalp.btcMacroFilterEnabled)
        assertTrue(scalp.orderflowFilterEnabled)
        assertTrue(scalp.smartLadderEnabled)
        assertTrue(scalp.obiFilterEnabled)
        assertTrue(scalp.meanTargetExitEnabled)
        assertFalse(scalp.timeDecayRoiEnabled)
    }

    @Test
    fun quantAlphaPresetEnablesAllLayersAndResetsOnSwitchWithoutLeak() {
        val small = mergeScenarioPreset(BotConfig(), BotScenarioPreset.SMALL_CAPITAL)
        val beta = mergeScenarioPreset(small, BotScenarioPreset.BTC_BETA)
        val alpha = mergeScenarioPreset(beta, BotScenarioPreset.QUANT_ALPHA)
        assertEquals(BotScenarioPreset.QUANT_ALPHA, alpha.activeScenarioPreset)
        assertTrue(alpha.sessionPlaybookEnabled)
        assertTrue(alpha.crowdPainSignalsEnabled)
        assertTrue(alpha.earlyThesisDecayEnabled)
        assertTrue(alpha.pyramidingEnabled)
        assertTrue(alpha.banditWeightingEnabled)
        assertTrue(alpha.btcLeadLagEnabled)
        assertTrue(alpha.freeRollRiskEnabled)
        assertTrue(alpha.runnerModeEnabled)
        assertTrue(alpha.leaderRotationEnabled)
        assertFalse(alpha.smartLadderEnabled)
        assertTrue(StrategyId.SESSION_ORB in alpha.activeStrategies)
        assertTrue(StrategyId.PAIR_SPREAD in alpha.activeStrategies)
        assertEquals(0, alpha.maxPortfolioBetaRiskPct.compareTo(BigDecimal("0.03")))
        assertTrue("QUANT_ALPHA constraints: ${alpha.validateConstraints()}", alpha.validateConstraints().isEmpty())

        val safe = mergeScenarioPreset(alpha, BotScenarioPreset.CONSERVATIVE)
        assertFalse(safe.sessionPlaybookEnabled)
        assertFalse(safe.crowdPainSignalsEnabled)
        assertFalse(safe.earlyThesisDecayEnabled)
        assertFalse(safe.pyramidingEnabled)
        assertFalse(safe.banditWeightingEnabled)
        assertFalse(safe.btcLeadLagEnabled)
        assertFalse(safe.leaderRotationEnabled)
        assertFalse(safe.smartLadderEnabled)
        assertEquals(0, safe.maxWeeklyLossPct.compareTo(BigDecimal("0.03")))
        assertEquals(0, safe.maxPortfolioBetaRiskPct.compareTo(BigDecimal("0.03")))
    }

    @Test
    fun clearAiLearnedDataWipesScorecardAndBiasCache() {
        val tracker = AiScorecardTracker()
        tracker.recordEvaluated(allowed = false)
        tracker.recordBlocked("BTCUSDT", PositionSide.LONG, StrategyId.TREND, 100.0, 0.02, 0.04)
        assertEquals(1, tracker.snapshot.value.blockedCount)
        tracker.reset()
        assertEquals(0, tracker.snapshot.value.blockedCount)
        assertEquals(0, tracker.snapshot.value.totalEvaluated)

        val bias = com.nexo.binance.core.data.runtime.AiContextBiasCache(ttlMs = 60_000L)
        bias.updateFromEntryDecision(
            "BTCUSDT",
            PositionSide.LONG,
            com.nexo.binance.core.model.AiEntryDecision(allow = true, riskScale = 1.2, confidence = 85, reasonVi = "ok")
        )
        bias.updateBriefing(
            com.nexo.binance.core.model.AiMarketBriefing(
                expectedVolatility = "NORMAL",
                preferredRegime = "TREND",
                btcBias = AiMarketBias.BULLISH,
                riskBudgetMultiplier = 1.1,
                summaryVi = "bull"
            )
        )
        assertTrue(bias.snapshot().isNotEmpty())
        bias.clear()
        assertTrue(bias.snapshot().isEmpty())
        assertNull(bias.currentBriefing())
    }

    @Test
    fun longShortRatioConvertsCorrectlyToFraction() {
        val lsr = 3.0
        val fraction = lsr / (1.0 + lsr)
        assertEquals(0.75, fraction, 1e-9)
    }
}

package com.nexo.binance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nexo.binance.core.data.local.BotDatabase
import com.nexo.binance.core.data.local.LocalBotStore
import com.nexo.binance.core.data.network.AiAutopilotCodec
import com.nexo.binance.core.data.runtime.AiBriefingAccuracyTracker
import com.nexo.binance.core.data.runtime.AiConfidenceCalibrator
import com.nexo.binance.core.data.runtime.AiContextBiasCache
import com.nexo.binance.core.data.runtime.AiLearningEngine
import com.nexo.binance.core.data.runtime.AiMemoryManager
import com.nexo.binance.core.data.runtime.AiScorecardTracker
import com.nexo.binance.core.data.runtime.EntryContextSnapshot
import com.nexo.binance.core.data.runtime.TradeLessonTag
import com.nexo.binance.core.model.AiEntryDecision
import com.nexo.binance.core.model.AiMarketBias
import com.nexo.binance.core.model.AiMarketBriefing
import com.nexo.binance.core.model.AiMemoryLesson
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AiRiskLevel
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AiLearningEngineTest {

    private fun sampleTrade(
        id: String = "t1",
        symbol: String = "BTCUSDT",
        side: PositionSide = PositionSide.LONG,
        strategy: StrategyId = StrategyId.TREND,
        netPnl: Double = -10.0,
        feeUsdt: Double = 0.5,
        slPct: Double = 0.01,
        mfePct: Double = 0.1,
        maePct: Double = 1.0,
        exitReason: String = "sl",
        durationMs: Long = 20 * 60_000L,
        regime: String = "CLEAN_TREND",
        nowMs: Long = 10_000_000L
    ) = ClosedTradeRecord(
        id = id,
        mode = BotMode.PAPER,
        symbol = symbol,
        side = side,
        strategy = strategy,
        consensusCount = 1,
        qty = 0.05,
        entryPrice = 60000.0,
        exitPrice = if (netPnl > 0) 60600.0 else 59400.0,
        netPnl = netPnl,
        feeUsdt = feeUsdt,
        openTimeMs = nowMs - durationMs,
        closeTimeMs = nowMs,
        exitReason = exitReason,
        slPct = slPct,
        mfePct = mfePct,
        maePct = maePct,
        regime = regime
    )

    @Test
    fun classifyOutcomeIdentifiesCausalTags() {
        assertEquals(
            TradeLessonTag.FEE_DRAG,
            AiLearningEngine.classifyOutcome(sampleTrade(netPnl = -2.0, feeUsdt = 1.5), null)
        )
        assertEquals(
            TradeLessonTag.FUNDING_SQUEEZE,
            AiLearningEngine.classifyOutcome(
                sampleTrade(side = PositionSide.LONG, netPnl = -10.0),
                EntryContextSnapshot("BTCUSDT", PositionSide.LONG, StrategyId.TREND, fundingRate = 0.0005)
            )
        )
        assertEquals(
            TradeLessonTag.COUNTER_BTC,
            AiLearningEngine.classifyOutcome(
                sampleTrade(netPnl = -10.0),
                EntryContextSnapshot("ETHUSDT", PositionSide.LONG, StrategyId.TREND, btcTrendAligned = false)
            )
        )
        assertEquals(
            TradeLessonTag.LATE_CHASE,
            AiLearningEngine.classifyOutcome(
                sampleTrade(side = PositionSide.LONG, netPnl = -10.0),
                EntryContextSnapshot("BTCUSDT", PositionSide.LONG, StrategyId.TREND, rsi = 74.0)
            )
        )
        assertEquals(
            TradeLessonTag.SL_TOO_TIGHT_NOISE,
            AiLearningEngine.classifyOutcome(
                sampleTrade(netPnl = -10.0, slPct = 0.01, mfePct = 0.85, exitReason = "sl"),
                null
            )
        )
        assertEquals(
            TradeLessonTag.FALSE_BREAKOUT,
            AiLearningEngine.classifyOutcome(
                sampleTrade(strategy = StrategyId.SQUEEZE, netPnl = -10.0, exitReason = "sl", durationMs = 10 * 60_000L),
                null
            )
        )
        assertEquals(
            TradeLessonTag.WIN_TRAIL_RUNNER,
            AiLearningEngine.classifyOutcome(
                sampleTrade(netPnl = 25.0, exitReason = "trailing_stop"),
                null
            )
        )
        assertEquals(
            TradeLessonTag.WIN_RANGE_FADE,
            AiLearningEngine.classifyOutcome(
                sampleTrade(strategy = StrategyId.MEAN_REVERSION, netPnl = 15.0, exitReason = "tp"),
                null
            )
        )
    }

    @Test
    fun timeDecayHalvesDistanceToNeutralEvery14DaysUnlessPinned() {
        val now = 2_000_000_000L
        val fourteenDaysAgo = now - 14L * 86_400_000L
        val decayed = AiLearningEngine.decayedConfidence(90, fourteenDaysAgo, now, isPinned = false)
        assertEquals(70, decayed)
        assertEquals(90, AiLearningEngine.decayedConfidence(90, fourteenDaysAgo, now, isPinned = true))
    }

    @Test
    fun confidenceCalibratorDetectsOverconfidenceAndPersists() {
        val cal = AiConfidenceCalibrator()
        repeat(6) { cal.record(82, isWin = false) }
        repeat(2) { cal.record(88, isWin = true) }
        assertTrue(cal.isOverconfident())
        assertTrue(cal.maxAllowedBoostScale() <= 1.0)
        assertTrue(cal.buildPromptSummary().contains("OVERCONFIDENT"))

        val copy = AiConfidenceCalibrator()
        copy.importJson(cal.exportJson())
        assertTrue(copy.isOverconfident())
        assertEquals(cal.maxAllowedBoostScale(), copy.maxAllowedBoostScale(), 1e-9)
    }

    @Test
    fun briefingAccuracyTrackerShrinksWeightOnPoorAccuracy() {
        val tracker = AiBriefingAccuracyTracker()
        val t0 = 1_000_000L
        repeat(6) { i ->
            tracker.record(
                AiMarketBriefing(expectedVolatility = "NORMAL", btcBias = AiMarketBias.BULLISH),
                btcPx = 60000.0,
                avgAtrPct = 0.005,
                nowMs = t0 + i * 1000L
            )
        }
        // BTC dropped -1% after 61m -> all 6 BULLISH briefings missed
        val msg = tracker.verifyDue(59400.0, 0.005, nowMs = t0 + 61L * 60_000L)
        assertNotNull(msg)
        assertEquals(6, tracker.sampleCount())
        assertEquals(0.0, tracker.accuracyPct(), 1e-9)
        assertEquals(0.20, tracker.effectiveWeight(), 1e-9)
    }

    @Test
    fun biasCacheDoesNotFlipSymbolBearishOnBlockedLongOrOverwriteWithNews() {
        val cache = AiContextBiasCache(ttlMs = 60_000L)
        val now = 5_000_000L
        cache.updateFromEntryDecision(
            "BTCUSDT", PositionSide.LONG,
            AiEntryDecision(allow = false, riskScale = 0.0, confidence = 80, reasonVi = "Spread rộng"),
            blockCooldownMs = 30_000L, nowMs = now
        )
        // LONG is temporarily blocked...
        assertFalse(cache.readInstantDecision("BTCUSDT", PositionSide.LONG, nowMs = now + 1000L)!!.allow)
        // ...while SHORT is NOT falsely boosted as BEARISH!
        val shortDec = cache.readInstantDecision("BTCUSDT", PositionSide.SHORT, nowMs = now + 1000L)
        assertTrue(shortDec!!.allow)
        assertEquals(AiMarketBias.NEUTRAL, cache.snapshot()["BTCUSDT"]!!.bias)

        // Fresh per-symbol bias survives news gate update
        cache.updateFromEntryDecision(
            "ETHUSDT", PositionSide.LONG,
            AiEntryDecision(allow = true, riskScale = 1.25, confidence = 85, reasonVi = "Clean trend"),
            nowMs = now
        )
        cache.updateFromNewsGate(
            AiNewsGateStatus(riskLevel = AiRiskLevel.NORMAL, sentiment = AiMarketBias.NEUTRAL, summaryVi = "Calm"),
            listOf("ETHUSDT", "SOLUSDT"),
            nowMs = now
        )
        assertEquals(AiMarketBias.BULLISH, cache.snapshot()["ETHUSDT"]!!.bias)
        assertEquals(AiMarketBias.NEUTRAL, cache.snapshot()["SOLUSDT"]!!.bias)

        // briefingWeightOverride = 0.0 neutralizes briefing multiplier completely
        cache.updateBriefing(AiMarketBriefing(btcBias = AiMarketBias.BULLISH, riskBudgetMultiplier = 0.50, updatedAtMs = now))
        val unscaled = cache.readInstantDecision("ETHUSDT", PositionSide.LONG, nowMs = now + 1000L, briefingWeightOverride = 0.0)
        assertEquals(1.25, unscaled!!.riskScale, 1e-6)
    }

    @Test
    fun scorecardEvaluatesCandleWicksConservativelySlFirst() {
        val tracker = AiScorecardTracker()
        val before = System.currentTimeMillis() - 10_000L
        tracker.recordBlocked("BTCUSDT", PositionSide.LONG, StrategyId.TREND, 100.0, 0.02, 0.04)
        val created = System.currentTimeMillis()
        // Old candle before signal creation must be ignored
        val oldCandle = Candle(before - 60_000L, 100.0, 120.0, 80.0, 100.0, 10.0, before)
        // New candle hitting both SL (98) and TP (104) resolves conservatively as SL (saved)
        val tieCandle = Candle(created + 100L, 100.0, 105.0, 97.0, 102.0, 10.0, created + 60_000L)
        tracker.evaluateAgainstCandles(mapOf("BTCUSDT" to listOf(oldCandle, tieCandle)), nowMs = created + 61_000L)
        assertEquals(1, tracker.snapshot.value.savedCount)
        assertEquals(0, tracker.snapshot.value.missedCount)
    }

    @Test
    fun memoryManagerUsesCausalCreditAssignmentAndVerifiesAllPendingMacroTheses() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = LocalBotStore(BotDatabase.get(ctx))
        store.clearAiMemories()
        val manager = AiMemoryManager(store)
        val now = System.currentTimeMillis()

        // Insert two unrelated lessons matching BTCUSDT/TREND
        store.upsertAiMemory(
            AiMemoryLesson(
                category = "WIN_PATTERN", symbol = "BTCUSDT", strategyTag = "TREND",
                lessonVi = "Applied lesson", confidence = 65, hitCount = 1, status = "SHADOW",
                updatedAtMs = now, metaJson = """{"regime":"CLEAN_TREND","tag":"WIN_CLEAN_MOMENTUM"}"""
            )
        )
        store.upsertAiMemory(
            AiMemoryLesson(
                category = "MISTAKE", symbol = "BTCUSDT", strategyTag = "TREND",
                lessonVi = "Unapplied lesson", confidence = 70, hitCount = 1, status = "SHADOW",
                updatedAtMs = now, metaJson = """{"regime":"CLEAN_TREND","tag":"FEE_DRAG"}"""
            )
        )
        val allBefore = store.loadTopAiMemories(10)
        val applied = allBefore.first { it.lessonVi == "Applied lesson" }
        val unapplied = allBefore.first { it.lessonVi == "Unapplied lesson" }

        val closed = sampleTrade(netPnl = 30.0, feeUsdt = 0.4, nowMs = now)
        manager.learnFromClosedTrade(
            closed = closed,
            recentTrades = listOf(closed),
            entrySnapshot = EntryContextSnapshot(
                symbol = "BTCUSDT", side = PositionSide.LONG, strategy = StrategyId.TREND,
                regime = "CLEAN_TREND", appliedLessonIds = listOf(applied.id)
            )
        )

        val allAfter = store.loadTopAiMemories(20)
        assertEquals(1, allAfter.first { it.id == applied.id }.usedCount)
        assertEquals(0, allAfter.first { it.id == unapplied.id }.usedCount)

        // Verify ALL pending macro theses get checked (not just firstOrNull)
        val pastHorizon = now - 1000L
        store.upsertAiMemory(
            AiMemoryLesson(
                category = "MACRO_THESIS", symbol = "ALL", strategyTag = "ALL",
                lessonVi = "Thesis 1", confidence = 70, updatedAtMs = now - 90_000_000L,
                metaJson = """{"refPrice":60000.0,"horizonMs":$pastHorizon,"expectedBias":"BULLISH","verifiedOutcome":"PENDING"}"""
            )
        )
        store.upsertAiMemory(
            AiMemoryLesson(
                category = "MACRO_THESIS", symbol = "ALL", strategyTag = "ALL",
                lessonVi = "Thesis 2", confidence = 70, updatedAtMs = now - 90_000_000L,
                metaJson = """{"refPrice":60000.0,"horizonMs":$pastHorizon,"expectedBias":"BEARISH","verifiedOutcome":"PENDING"}"""
            )
        )
        manager.verifyMacroIfDue(61000.0, nowMs = now)
        val macros = store.observeAiMemories().first().filter { it.category == "MACRO_THESIS" }
        assertTrue(macros.all { !it.metaJson.contains("\"PENDING\"") })
        assertTrue(macros.any { it.metaJson.contains("\"HIT\"") })
        assertTrue(macros.any { it.metaJson.contains("\"MISS\"") })
    }

    @Test
    fun postTradeCodecIncludesRealEquityQuantDiagAndParsesFailureTag() {
        val prompt = AiAutopilotCodec.buildPostTradeAuditPrompt(
            trades = listOf(sampleTrade(netPnl = -12.0, mfePct = 0.85, slPct = 0.01)),
            cfg = BotConfig(),
            equityUsdt = 555.0,
            extraFeedback = "AI_SCORECARD: blocked=10"
        )
        assertTrue(prompt.contains("eq=555.00$"))
        assertTrue(prompt.contains("QUANT_DIAG"))
        assertTrue(prompt.contains("AI_SCORECARD"))
        assertTrue(prompt.contains("btcLeadLag="))

        val parsed = AiAutopilotCodec.parsePostTradeAudit(
            JSONObject("""{"summary_vi":"ok","failure_tag":"SL_TOO_TIGHT_NOISE","learned_rule_vi":"nới SL"}""")
        )
        assertEquals("SL_TOO_TIGHT_NOISE", parsed.failureTag)
    }
}

package com.nexo.binance

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.nexo.binance.core.data.local.AtomicStateStore
import com.nexo.binance.core.data.local.BotDatabase
import com.nexo.binance.core.data.local.LocalBotStore
import com.nexo.binance.core.data.network.AiAutopilotCodec
import com.nexo.binance.core.data.runtime.AiMemoryManager
import com.nexo.binance.core.model.AiWatchAction
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.EngineState
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SlotStatus
import com.nexo.binance.core.model.StrategyId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AiMemory3DAndBriefingTest {

    private fun closedTrade(
        idx: Int,
        symbol: String = "BTCUSDT",
        strategy: StrategyId = StrategyId.MEAN_REVERSION,
        regime: String,
        netPnl: Double,
        nowMs: Long
    ) = ClosedTradeRecord(
        id = "t-$symbol-${strategy.id}-$regime-$idx",
        mode = BotMode.PAPER,
        symbol = symbol,
        side = PositionSide.LONG,
        strategy = strategy,
        consensusCount = 1,
        qty = 0.05,
        entryPrice = 60000.0,
        exitPrice = if (netPnl > 0) 60500.0 else 59500.0,
        netPnl = netPnl,
        feeUsdt = 0.5,
        openTimeMs = nowMs - 600_000L,
        closeTimeMs = nowMs - idx * 60_000L,
        exitReason = if (netPnl > 0) "tp" else "sl",
        regime = regime
    )

    @Test
    fun aiMemory3DFallsBackHierarchicallyFrom3DTo2DToDefault() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = BotDatabase.get(ctx)
        val memory = AiMemoryManager(LocalBotStore(db))
        val now = System.currentTimeMillis()

        val quietWins = (1..14).map { i ->
            closedTrade(i, "BTCUSDT", StrategyId.MEAN_REVERSION, "QUIET_RANGE", +25.0, now)
        }
        val trendLosses = (15..28).map { i ->
            closedTrade(i, "BTCUSDT", StrategyId.MEAN_REVERSION, "CLEAN_TREND", -20.0, now)
        }
        memory.refreshWeightsCache(quietWins + trendLosses)

        val quietWeight = memory.weightFor("BTCUSDT", StrategyId.MEAN_REVERSION, "QUIET_RANGE")
        val trendWeight = memory.weightFor("BTCUSDT", StrategyId.MEAN_REVERSION, "CLEAN_TREND")
        assertTrue("Expected boosted weight in QUIET_RANGE, got $quietWeight", quietWeight > 1.05)
        assertTrue("Expected penalized weight in CLEAN_TREND, got $trendWeight", trendWeight < 0.90)

        val fallback2d = memory.weightFor("BTCUSDT", StrategyId.MEAN_REVERSION, "SQUEEZE_COIL")
        assertTrue("Expected 2D fallback weight != QUIET_RANGE 3D", fallback2d != quietWeight)
        assertEquals(1.0, memory.weightFor("SOLUSDT", StrategyId.TREND, "CLEAN_TREND"), 1e-9)
    }

    @Test
    fun watcherAndPostTradeCodecsCarryThesisAndRegime() {
        val json = JSONObject(
            """
            {
              "advices": [
                {"slotKey": "BTCUSDT:LONG", "action": "TAKE_PARTIAL_NOW", "partialPct": 0.90, "thesisInvalidated": false, "confidence": 86, "reason_vi": "Chốt 1 phần"},
                {"slotKey": "ETHUSDT:SHORT", "action": "CLOSE_EARLY", "partialPct": null, "thesisInvalidated": true, "confidence": 77, "reason_vi": "Phá vỡ hỗ trợ thesis"}
              ]
            }
            """.trimIndent()
        )
        val advices = AiAutopilotCodec.parsePositionWatchList(json)
        assertEquals(2, advices.size)
        assertEquals(AiWatchAction.TAKE_PARTIAL_NOW, advices[0].action)
        assertEquals(0.75, advices[0].partialPct!!, 1e-9)
        assertEquals(AiWatchAction.CLOSE_EARLY, advices[1].action)
        assertTrue(advices[1].thesisInvalidated)
        assertNull(advices[1].partialPct)

        val slot = PositionSlot(
            key = "BTCUSDT:LONG", symbol = "BTCUSDT", side = PositionSide.LONG, status = SlotStatus.OPEN,
            strategy = StrategyId.MEAN_REVERSION, clientOrderId = "c1", openTimeMs = 1L,
            qty = BigDecimal("0.2"), entryPrice = BigDecimal("60000"), markPrice = BigDecimal("60400"),
            plan = ExitPlan(0.01, 0.02), regime = "QUIET_RANGE", invalidationThesisVi = "Đóng dưới 59500"
        )
        val prompt = AiAutopilotCodec.buildPositionWatcherPrompt(mapOf(slot.key to slot), emptyMap(), null)
        assertTrue(prompt.contains("QUIET_RANGE"))
        assertTrue(prompt.contains("Thesis=\"Đóng dưới 59500\""))
        assertTrue(prompt.contains("TAKE_PARTIAL_NOW"))
        assertTrue(prompt.contains("EXTEND_TP"))

        val postPrompt = AiAutopilotCodec.buildPostTradeAuditPrompt(
            listOf(closedTrade(1, "BTCUSDT", StrategyId.MEAN_REVERSION, "QUIET_RANGE", 15.0, 9_000_000L)),
            BotConfig()
        )
        assertTrue(postPrompt.contains("regime=QUIET_RANGE"))
    }

    @Test
    fun roomMigration5To6AndAtomicStatePreserveRegimeAndThesis() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()

        // 1. Verify SQLite schema v5 -> v6 migration adds `regime` without losing existing v5 rows
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx)
                .name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(5) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE `closed_trades` (`id` TEXT NOT NULL PRIMARY KEY, `mode` TEXT NOT NULL, `symbol` TEXT NOT NULL, `side` TEXT NOT NULL, `strategy` TEXT NOT NULL, `consensusCount` INTEGER NOT NULL, `qty` REAL NOT NULL, `entryPrice` REAL NOT NULL, `exitPrice` REAL NOT NULL, `netPnl` REAL NOT NULL, `feeUsdt` REAL NOT NULL, `openTimeMs` INTEGER NOT NULL, `closeTimeMs` INTEGER NOT NULL, `exitReason` TEXT NOT NULL, `signalInterval` TEXT NOT NULL, `slPct` REAL NOT NULL, `tpPct` REAL NOT NULL, `feeTier` TEXT NOT NULL, `mfePct` REAL NOT NULL, `maePct` REAL NOT NULL)"
                        )
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        val sqlite = helper.writableDatabase
        sqlite.execSQL(
            "INSERT INTO `closed_trades` VALUES ('legacy-1','paper','BTCUSDT','LONG','trend',1,0.01,60000.0,60500.0,5.0,0.2,1000,2000,'tp','15m',0.01,0.02,'MAKER',0.8,0.1)"
        )
        BotDatabase.MIGRATION_5_6.migrate(sqlite)
        sqlite.query("SELECT id, regime FROM closed_trades WHERE id = 'legacy-1'").use { cur ->
            assertTrue(cur.moveToFirst())
            assertEquals("legacy-1", cur.getString(0))
            assertEquals("", cur.getString(1))
        }
        helper.close()

        // 2. Verify LocalBotStore DAO save/read preserves regime in v6
        val db = BotDatabase.get(ctx)
        val store = LocalBotStore(db)
        val saved = closedTrade(99, "ETHUSDT", StrategyId.VWAP_REVERSION, "QUIET_RANGE", 18.5, System.currentTimeMillis())
        store.saveTrade(saved)
        val reloaded = store.observeTrades().first().firstOrNull { it.id == saved.id }
        assertEquals("QUIET_RANGE", reloaded?.regime)

        // 3. Verify AtomicStateStore persists & restores PositionSlot.invalidationThesisVi
        val stateStore = AtomicStateStore(ctx)
        val slot = PositionSlot(
            key = "BTCUSDT:LONG", symbol = "BTCUSDT", side = PositionSide.LONG, status = SlotStatus.OPEN,
            strategy = StrategyId.MEAN_REVERSION, clientOrderId = "c-thesis", openTimeMs = 10L,
            qty = BigDecimal("0.05"), entryPrice = BigDecimal("60000"), markPrice = BigDecimal("60100"),
            plan = ExitPlan(0.01, 0.02), regime = "QUIET_RANGE", invalidationThesisVi = "Mất mốc 59400 trên volume lớn"
        )
        stateStore.save(EngineState(mode = BotMode.PAPER, slots = mapOf(slot.key to slot)))
        val loadedSlot = stateStore.load(BotMode.PAPER, BigDecimal("2000")).slots[slot.key]
        assertEquals("Mất mốc 59400 trên volume lớn", loadedSlot?.invalidationThesisVi)
        assertEquals("QUIET_RANGE", loadedSlot?.regime)
    }
}

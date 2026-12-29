package com.nexo.binance.core.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.nexo.binance.core.model.AiMemoryLesson
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.EquityPoint
import com.nexo.binance.core.model.LogEvent
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.NewsHeadline
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Entity(tableName = "closed_trades")
data class ClosedTradeEntity(
    @PrimaryKey val id: String,
    val mode: String,
    val symbol: String,
    val side: String,
    val strategy: String,
    val consensusCount: Int,
    val qty: Double,
    val entryPrice: Double,
    val exitPrice: Double,
    val netPnl: Double,
    val feeUsdt: Double,
    val openTimeMs: Long,
    val closeTimeMs: Long,
    val exitReason: String,
    val signalInterval: String = "",
    val slPct: Double = 0.0,
    val tpPct: Double = 0.0,
    val feeTier: String = "TAKER",
    val mfePct: Double = 0.0,
    val maePct: Double = 0.0,
    val regime: String = ""
)

@Entity(tableName = "bot_logs")
data class BotLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestampMs: Long,
    val level: String,
    val tag: String,
    val message: String,
    val isTradeEvent: Boolean
)

@Entity(tableName = "equity_snapshots")
data class EquitySnapshotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val mode: String,
    val timestampMs: Long,
    val equity: Double,
    val drawdownPct: Double
)

@Entity(
    tableName = "cached_candles",
    primaryKeys = ["symbol", "interval", "openTimeMs"]
)
data class CachedCandleEntity(
    val symbol: String,
    val interval: String,
    val openTimeMs: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
    val closeTimeMs: Long
)

@Entity(tableName = "cached_news")
data class CachedNewsEntity(
    @PrimaryKey val dedupKey: String,
    val title: String,
    val source: String,
    val summary: String,
    val publishedAt: String,
    val publishedAtMs: Long,
    val fetchedAtMs: Long
)

@Entity(tableName = "ai_memory")
data class AiMemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val category: String,
    val symbol: String,
    val strategyTag: String,
    val lessonVi: String,
    val confidence: Int,
    val hitCount: Int,
    val updatedAtMs: Long,
    val usedCount: Int = 0,
    val winAfterApplied: Int = 0,
    val status: String = "ACTIVE",
    val metaJson: String = ""
)

@Dao
interface TradeDao {
    @Query("SELECT * FROM closed_trades ORDER BY closeTimeMs DESC")
    fun observeAll(): Flow<List<ClosedTradeEntity>>

    @Query("SELECT * FROM closed_trades ORDER BY closeTimeMs DESC LIMIT :limit")
    suspend fun loadRecent(limit: Int): List<ClosedTradeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: ClosedTradeEntity)

    @Query("DELETE FROM closed_trades WHERE mode = :mode")
    suspend fun clearMode(mode: String)
}

@Dao
interface LogDao {
    @Query("SELECT * FROM bot_logs ORDER BY id DESC LIMIT 400")
    fun observeRecent(): Flow<List<BotLogEntity>>

    @Insert
    suspend fun insert(entity: BotLogEntity)

    @Query("DELETE FROM bot_logs")
    suspend fun clearAll()

    @Query("DELETE FROM bot_logs WHERE id NOT IN (SELECT id FROM bot_logs ORDER BY id DESC LIMIT 800)")
    suspend fun trimOld()
}

@Dao
interface EquityDao {
    @Query("SELECT * FROM equity_snapshots WHERE mode = :mode ORDER BY timestampMs ASC")
    fun observeForMode(mode: String): Flow<List<EquitySnapshotEntity>>

    @Insert
    suspend fun insert(entity: EquitySnapshotEntity)

    @Query("DELETE FROM equity_snapshots WHERE mode = :mode")
    suspend fun clearMode(mode: String)
}

@Dao
interface CandleCacheDao {
    @Query("SELECT * FROM cached_candles WHERE symbol = :symbol AND interval = :interval AND openTimeMs >= :sinceMs ORDER BY openTimeMs ASC")
    suspend fun loadSince(symbol: String, interval: String, sinceMs: Long): List<CachedCandleEntity>

    @Query("SELECT MAX(openTimeMs) FROM cached_candles WHERE symbol = :symbol AND interval = :interval")
    suspend fun latestOpenTime(symbol: String, interval: String): Long?

    @Query("SELECT COUNT(*) FROM cached_candles WHERE symbol = :symbol AND interval = :interval")
    suspend fun countFor(symbol: String, interval: String): Int

    @Query("SELECT * FROM cached_candles WHERE symbol = :symbol AND interval = :interval ORDER BY openTimeMs DESC LIMIT :limit")
    suspend fun loadLatest(symbol: String, interval: String, limit: Int): List<CachedCandleEntity>

    @Query("SELECT * FROM cached_candles WHERE symbol = :symbol AND interval = :interval AND openTimeMs < :beforeMs ORDER BY openTimeMs DESC LIMIT :limit")
    suspend fun loadBefore(symbol: String, interval: String, beforeMs: Long, limit: Int): List<CachedCandleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<CachedCandleEntity>)
}

@Dao
interface NewsDao {
    @Query("SELECT * FROM cached_news WHERE publishedAtMs >= :sinceMs ORDER BY publishedAtMs DESC LIMIT :limit")
    suspend fun loadRecent(sinceMs: Long, limit: Int): List<CachedNewsEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<CachedNewsEntity>)

    @Query("DELETE FROM cached_news WHERE publishedAtMs < :olderThanMs")
    suspend fun pruneOlderThan(olderThanMs: Long)
}

@Dao
interface AiMemoryDao {
    @Query("SELECT * FROM ai_memory ORDER BY CASE WHEN status = 'PINNED' THEN 0 ELSE 1 END, confidence DESC, updatedAtMs DESC")
    fun observeAll(): Flow<List<AiMemoryEntity>>

    @Query("SELECT * FROM ai_memory ORDER BY CASE WHEN status = 'PINNED' THEN 0 ELSE 1 END, confidence DESC, updatedAtMs DESC LIMIT :limit")
    suspend fun loadTop(limit: Int): List<AiMemoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: AiMemoryEntity): Long

    @Query("UPDATE ai_memory SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String)

    @Query("DELETE FROM ai_memory WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM ai_memory")
    suspend fun clearAll()

    @Query("DELETE FROM ai_memory WHERE status != 'PINNED' AND id NOT IN (SELECT id FROM ai_memory WHERE status != 'PINNED' ORDER BY confidence DESC, updatedAtMs DESC LIMIT :keep)")
    suspend fun trimToTop(keep: Int)
}

@Database(
    entities = [
        ClosedTradeEntity::class,
        BotLogEntity::class,
        EquitySnapshotEntity::class,
        CachedCandleEntity::class,
        CachedNewsEntity::class,
        AiMemoryEntity::class
    ],
    version = 6,
    exportSchema = false
)
abstract class BotDatabase : RoomDatabase() {
    abstract fun tradeDao(): TradeDao
    abstract fun logDao(): LogDao
    abstract fun equityDao(): EquityDao
    abstract fun candleCacheDao(): CandleCacheDao
    abstract fun newsDao(): NewsDao
    abstract fun aiMemoryDao(): AiMemoryDao

    companion object {
        @Volatile private var instance: BotDatabase? = null

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `cached_news` (`dedupKey` TEXT NOT NULL PRIMARY KEY, `title` TEXT NOT NULL, `source` TEXT NOT NULL, `summary` TEXT NOT NULL, `publishedAt` TEXT NOT NULL, `publishedAtMs` INTEGER NOT NULL, `fetchedAtMs` INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `ai_memory` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `category` TEXT NOT NULL, `symbol` TEXT NOT NULL, `strategyTag` TEXT NOT NULL, `lessonVi` TEXT NOT NULL, `confidence` INTEGER NOT NULL, `hitCount` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL)")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `ai_memory` ADD COLUMN `usedCount` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `ai_memory` ADD COLUMN `winAfterApplied` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `ai_memory` ADD COLUMN `status` TEXT NOT NULL DEFAULT 'ACTIVE'")
                db.execSQL("ALTER TABLE `ai_memory` ADD COLUMN `metaJson` TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `closed_trades` ADD COLUMN `mfePct` REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE `closed_trades` ADD COLUMN `maePct` REAL NOT NULL DEFAULT 0.0")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `closed_trades` ADD COLUMN `regime` TEXT NOT NULL DEFAULT ''")
            }
        }

        fun get(context: Context): BotDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    BotDatabase::class.java,
                    "botft_local.db"
                ).addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                    .fallbackToDestructiveMigration(true)
                    .build().also { instance = it }
            }
    }
}

class LocalBotStore(private val db: BotDatabase) {
    fun observeTrades(): Flow<List<ClosedTradeRecord>> =
        db.tradeDao().observeAll().map { list ->
            list.map { e ->
                ClosedTradeRecord(
                    id = e.id,
                    mode = BotMode.fromId(e.mode),
                    symbol = e.symbol,
                    side = PositionSide.valueOf(e.side),
                    strategy = StrategyId.fromId(e.strategy),
                    consensusCount = e.consensusCount,
                    qty = e.qty,
                    entryPrice = e.entryPrice,
                    exitPrice = e.exitPrice,
                    netPnl = e.netPnl,
                    feeUsdt = e.feeUsdt,
                    openTimeMs = e.openTimeMs,
                    closeTimeMs = e.closeTimeMs,
                    exitReason = e.exitReason,
                    signalInterval = e.signalInterval,
                    slPct = e.slPct,
                    tpPct = e.tpPct,
                    feeTier = e.feeTier,
                    mfePct = e.mfePct,
                    maePct = e.maePct,
                    regime = e.regime
                )
            }
        }

    suspend fun loadClosedTrades(limit: Int = 200): List<ClosedTradeRecord> =
        db.tradeDao().loadRecent(limit).map { e ->
            ClosedTradeRecord(
                id = e.id, mode = BotMode.fromId(e.mode), symbol = e.symbol,
                side = PositionSide.valueOf(e.side), strategy = StrategyId.fromId(e.strategy),
                consensusCount = e.consensusCount, qty = e.qty, entryPrice = e.entryPrice,
                exitPrice = e.exitPrice, netPnl = e.netPnl, feeUsdt = e.feeUsdt,
                openTimeMs = e.openTimeMs, closeTimeMs = e.closeTimeMs, exitReason = e.exitReason,
                signalInterval = e.signalInterval, slPct = e.slPct, tpPct = e.tpPct, feeTier = e.feeTier,
                mfePct = e.mfePct, maePct = e.maePct, regime = e.regime
            )
        }

    suspend fun saveTrade(record: ClosedTradeRecord) {
        db.tradeDao().insert(
            ClosedTradeEntity(
                id = record.id,
                mode = record.mode.id,
                symbol = record.symbol,
                side = record.side.id,
                strategy = record.strategy.id,
                consensusCount = record.consensusCount,
                qty = record.qty,
                entryPrice = record.entryPrice,
                exitPrice = record.exitPrice,
                netPnl = record.netPnl,
                feeUsdt = record.feeUsdt,
                openTimeMs = record.openTimeMs,
                closeTimeMs = record.closeTimeMs,
                exitReason = record.exitReason,
                signalInterval = record.signalInterval,
                slPct = record.slPct,
                tpPct = record.tpPct,
                feeTier = record.feeTier,
                mfePct = record.mfePct,
                maePct = record.maePct,
                regime = record.regime
            )
        )
    }

    suspend fun clearModeData(mode: BotMode) {
        db.tradeDao().clearMode(mode.id)
        db.equityDao().clearMode(mode.id)
    }

    fun observeLogs(): Flow<List<LogEvent>> =
        db.logDao().observeRecent().map { list ->
            list.map { e ->
                LogEvent(
                    id = e.id,
                    timestampMs = e.timestampMs,
                    level = runCatching { LogLevel.valueOf(e.level) }.getOrDefault(LogLevel.INFO),
                    tag = e.tag,
                    message = e.message,
                    isTradeEvent = e.isTradeEvent
                )
            }
        }

    suspend fun appendLog(event: LogEvent) {
        db.logDao().insert(
            BotLogEntity(
                timestampMs = event.timestampMs,
                level = event.level.name,
                tag = event.tag,
                message = event.message,
                isTradeEvent = event.isTradeEvent
            )
        )
        db.logDao().trimOld()
    }

    suspend fun clearLogs() = db.logDao().clearAll()

    fun observeEquity(mode: BotMode): Flow<List<EquityPoint>> =
        db.equityDao().observeForMode(mode.id).map { list ->
            list.map { EquityPoint(it.timestampMs, it.equity, it.drawdownPct) }
        }

    suspend fun recordEquity(mode: BotMode, timestampMs: Long, equity: Double, drawdownPct: Double) {
        db.equityDao().insert(
            EquitySnapshotEntity(mode = mode.id, timestampMs = timestampMs, equity = equity, drawdownPct = drawdownPct)
        )
    }

    suspend fun loadCachedCandles(symbol: String, interval: String, sinceMs: Long): List<Candle> =
        db.candleCacheDao().loadSince(symbol, interval, sinceMs).map {
            Candle(it.openTimeMs, it.open, it.high, it.low, it.close, it.volume, it.closeTimeMs)
        }

    suspend fun latestCachedCandleTime(symbol: String, interval: String): Long? =
        db.candleCacheDao().latestOpenTime(symbol, interval)

    suspend fun cachedCandleCount(symbol: String, interval: String): Int =
        db.candleCacheDao().countFor(symbol, interval)

    suspend fun loadLatestCachedCandles(symbol: String, interval: String, limit: Int = 1000): List<Candle> =
        db.candleCacheDao().loadLatest(symbol, interval, limit).asReversed().map {
            Candle(it.openTimeMs, it.open, it.high, it.low, it.close, it.volume, it.closeTimeMs)
        }

    suspend fun loadCachedCandlesBefore(symbol: String, interval: String, beforeMs: Long, limit: Int = 500): List<Candle> =
        db.candleCacheDao().loadBefore(symbol, interval, beforeMs, limit).asReversed().map {
            Candle(it.openTimeMs, it.open, it.high, it.low, it.close, it.volume, it.closeTimeMs)
        }

    suspend fun cacheCandles(symbol: String, interval: String, candles: List<Candle>) {
        if (candles.isEmpty()) return
        db.candleCacheDao().insertAll(
            candles.map {
                CachedCandleEntity(
                    symbol = symbol,
                    interval = interval,
                    openTimeMs = it.openTimeMs,
                    open = it.open,
                    high = it.high,
                    low = it.low,
                    close = it.close,
                    volume = it.volume,
                    closeTimeMs = it.closeTimeMs
                )
            }
        )
    }

    suspend fun saveNewsHeadlines(items: List<NewsHeadline>, nowMs: Long = System.currentTimeMillis()) {
        val storable = items.filter { it.title.isNotBlank() && it.source != "Fear&Greed" }
        if (storable.isNotEmpty()) {
            db.newsDao().upsertAll(
                storable.map { h ->
                    val ts = h.publishedAtMs.takeIf { it > 0L } ?: nowMs
                    CachedNewsEntity(
                        dedupKey = h.title.lowercase().replace(Regex("[^a-z0-9]"), "").take(64).ifBlank { h.title.take(64) },
                        title = h.title,
                        source = h.source,
                        summary = h.summary,
                        publishedAt = h.publishedAt,
                        publishedAtMs = ts,
                        fetchedAtMs = nowMs
                    )
                }
            )
        }
        db.newsDao().pruneOlderThan(nowMs - 30L * 86_400_000L)
    }

    suspend fun loadArchivedNews(daysBack: Int = 30, limit: Int = 80): List<NewsHeadline> {
        val sinceMs = System.currentTimeMillis() - daysBack.toLong() * 86_400_000L
        return db.newsDao().loadRecent(sinceMs, limit).map { e ->
            NewsHeadline(
                title = e.title,
                source = e.source,
                summary = e.summary,
                publishedAt = e.publishedAt,
                publishedAtMs = e.publishedAtMs
            )
        }
    }

    fun observeAiMemories(): Flow<List<AiMemoryLesson>> =
        db.aiMemoryDao().observeAll().map { list ->
            list.map { AiMemoryLesson(it.id, it.category, it.symbol, it.strategyTag, it.lessonVi, it.confidence, it.hitCount, it.updatedAtMs, it.usedCount, it.winAfterApplied, it.status, it.metaJson) }
        }

    suspend fun loadTopAiMemories(limit: Int = 30): List<AiMemoryLesson> =
        db.aiMemoryDao().loadTop(limit).map {
            AiMemoryLesson(it.id, it.category, it.symbol, it.strategyTag, it.lessonVi, it.confidence, it.hitCount, it.updatedAtMs, it.usedCount, it.winAfterApplied, it.status, it.metaJson)
        }

    suspend fun upsertAiMemory(lesson: AiMemoryLesson, maxKeep: Int = 30) {
        db.aiMemoryDao().upsert(
            AiMemoryEntity(
                id = lesson.id,
                category = lesson.category,
                symbol = lesson.symbol,
                strategyTag = lesson.strategyTag,
                lessonVi = lesson.lessonVi,
                confidence = lesson.confidence.coerceIn(10, 99),
                hitCount = lesson.hitCount.coerceAtLeast(1),
                updatedAtMs = lesson.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                usedCount = lesson.usedCount.coerceAtLeast(0),
                winAfterApplied = lesson.winAfterApplied.coerceAtLeast(0),
                status = lesson.status.ifBlank { "ACTIVE" },
                metaJson = lesson.metaJson
            )
        )
        db.aiMemoryDao().trimToTop(maxKeep)
    }

    suspend fun pinAiMemory(id: Long, pinned: Boolean) =
        db.aiMemoryDao().updateStatus(id, if (pinned) "PINNED" else "ACTIVE")

    suspend fun deleteAiMemory(id: Long) = db.aiMemoryDao().deleteById(id)

    suspend fun clearAiMemories() = db.aiMemoryDao().clearAll()
}

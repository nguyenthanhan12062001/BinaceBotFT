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
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.EquityPoint
import com.nexo.binance.core.model.LogEvent
import com.nexo.binance.core.model.LogLevel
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
    val feeTier: String = "TAKER"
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

@Dao
interface TradeDao {
    @Query("SELECT * FROM closed_trades ORDER BY closeTimeMs DESC")
    fun observeAll(): Flow<List<ClosedTradeEntity>>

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

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<CachedCandleEntity>)
}

@Database(
    entities = [
        ClosedTradeEntity::class,
        BotLogEntity::class,
        EquitySnapshotEntity::class,
        CachedCandleEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class BotDatabase : RoomDatabase() {
    abstract fun tradeDao(): TradeDao
    abstract fun logDao(): LogDao
    abstract fun equityDao(): EquityDao
    abstract fun candleCacheDao(): CandleCacheDao

    companion object {
        @Volatile private var instance: BotDatabase? = null

        fun get(context: Context): BotDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    BotDatabase::class.java,
                    "botft_local.db"
                ).fallbackToDestructiveMigration(true).build().also { instance = it }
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
                    feeTier = e.feeTier
                )
            }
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
                feeTier = record.feeTier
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
}

package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.data.network.BinanceFuturesClient
import com.nexo.binance.core.data.network.TelegramNotifier
import com.nexo.binance.core.engine.TradingEngine
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.TradeAnalytics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Handles 24/7 operational resilience separated from the candle/AI loop:
 * - Fast Position Guard loop (3.5s open / 30s idle) woken instantly by BinanceUserDataStream
 * - Periodic ExchangeFilterCache refresh (6h) + error-code triggered refresh (-1013/-1111/-4164)
 * - Network recovery time re-sync, REST candle gap backfill, and immediate slot reconcile
 * - Telegram Heartbeat (6h) and Daily UTC Summary (00:00 UTC)
 */
internal class RuntimeMaintenanceHelper(
    private val scope: CoroutineScope,
    private val telegram: TelegramNotifier,
    private val onLog: (LogLevel, String, String, Boolean) -> Unit
) {
    private val guardWake = Channel<Unit>(Channel.CONFLATED)
    private var guardJob: Job? = null
    @Volatile private var lastFilterRefreshMs = 0L
    @Volatile private var lastNetworkEventMs = System.currentTimeMillis()
    @Volatile private var lastHeartbeatMs = 0L
    @Volatile private var lastSummaryDayUtc = ""
    @Volatile private var startedAtMs = 0L
    private val skipCounts = ConcurrentHashMap<String, AtomicInteger>()

    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    private fun utcDay(ms: Long): String = synchronized(dayFmt) { dayFmt.format(Date(ms)) }

    fun markStarted(nowMs: Long = System.currentTimeMillis()) {
        startedAtMs = nowMs
        lastFilterRefreshMs = nowMs
        lastHeartbeatMs = nowMs
        lastNetworkEventMs = nowMs
        lastSummaryDayUtc = utcDay(nowMs)
        skipCounts.clear()
    }

    fun recordSkip(hint: String) {
        if (hint.isBlank()) return
        val bucket = hint.substringBefore(':').substringBefore('(').trim().take(24)
        if (bucket.isNotEmpty()) skipCounts.computeIfAbsent(bucket) { AtomicInteger(0) }.incrementAndGet()
    }

    fun wakeGuard() {
        guardWake.trySend(Unit)
    }

    fun stopGuard() {
        guardJob?.cancel()
        guardJob = null
    }

    fun startPositionGuardLoop(
        eng: TradingEngine,
        engineMutex: Mutex,
        onStateSync: (com.nexo.binance.core.model.EngineState) -> Unit
    ) {
        stopGuard()
        guardJob = scope.launch {
            while (isActive) {
                val hasSlots = eng.currentState().slots.isNotEmpty()
                val waitMs = if (hasSlots) 3_500L else 30_000L
                withTimeoutOrNull(waitMs) { guardWake.receive() }
                try {
                    engineMutex.withLock {
                        eng.account()
                        eng.manage()
                    }
                    onStateSync(eng.currentState())
                } catch (ce: CancellationException) {
                    throw ce
                } catch (exc: Exception) {
                    onLog(LogLevel.WARN, "GUARD", "Position guard lỗi tạm thời: ${exc.message}", false)
                }
            }
        }
    }

    suspend fun refreshFiltersIfDue(
        restClient: BinanceFuturesClient,
        cfg: BotConfig,
        force: Boolean = false,
        onFilters: (Map<String, ExchangeFilter>) -> Unit
    ) {
        val now = System.currentTimeMillis()
        if (!force && now - lastFilterRefreshMs < FILTER_REFRESH_MS) return
        runCatching {
            val next = restClient.fetchExchangeFilters(cfg.symbols)
            if (next.isNotEmpty()) {
                lastFilterRefreshMs = now
                onFilters(next)
                onLog(LogLevel.INFO, "NET", "Tự động làm mới bộ lọc sàn (${next.size} cặp)", false)
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
            onLog(LogLevel.WARN, "NET", "Không thể làm mới exchange filters: ${err.message}", false)
        }
    }

    fun isPrecisionOrNotionalError(message: String?): Boolean {
        if (message.isNullOrBlank()) return false
        return "-1013" in message || "-1111" in message || "-4164" in message
    }

    suspend fun reconcileAfterNetworkRecovery(
        restClient: BinanceFuturesClient,
        marketFeed: MarketDataFeed,
        eng: TradingEngine,
        engineMutex: Mutex,
        cfg: BotConfig,
        onTimeSynced: (Long, Long) -> Unit
    ) {
        val now = System.currentTimeMillis()
        val gapMs = now - lastNetworkEventMs
        lastNetworkEventMs = now
        if (gapMs < NETWORK_RESYNC_GAP_MS) {
            wakeGuard()
            return
        }
        runCatching {
            val sync = restClient.syncServerTime()
            onTimeSynced(sync.latencyMs, sync.offsetMs)
            marketFeed.loadMarketSnapshots(restClient, cfg, forceRest = true)
            engineMutex.withLock {
                eng.account()
                eng.manage()
            }
            onLog(LogLevel.INFO, "NET", "Phục hồi sau mất mạng (${gapMs / 1000}s): đã đồng bộ giờ (${sync.offsetMs}ms), tải bù nến REST & đối soát vị thế", false)
        }.onFailure { err ->
            if (err is CancellationException) throw err
            onLog(LogLevel.WARN, "NET", "Đồng bộ sau mất mạng lỗi: ${err.message}", false)
        }
    }

    fun markLoopAlive() {
        lastNetworkEventMs = System.currentTimeMillis()
    }

    suspend fun sendReportsIfDue(
        statusLabel: String,
        equity: Double,
        openSlots: Int,
        wsConnected: Boolean,
        analyticsProvider: suspend () -> TradeAnalytics
    ) {
        val now = System.currentTimeMillis()
        if (now - lastHeartbeatMs >= HEARTBEAT_MS) {
            lastHeartbeatMs = now
            val uptimeH = ((now - startedAtMs) / 3_600_000.0).coerceAtLeast(0.0)
            val msg = "💓 BotFT Heartbeat | $statusLabel\n" +
                "Equity: ${fmt2(equity)} USDT | Vị thế mở: $openSlots\n" +
                "WS: ${if (wsConnected) "OK" else "Fallback"} | Uptime: ${fmt1(uptimeH)}h"
            telegram.sendStatusReport(msg)
        }

        val today = utcDay(now)
        if (lastSummaryDayUtc.isNotBlank() && today != lastSummaryDayUtc) {
            val prevDay = lastSummaryDayUtc
            lastSummaryDayUtc = today
            val a = runCatching { analyticsProvider() }.getOrNull()
            val topSkips = skipCounts.entries
                .sortedByDescending { it.value.get() }
                .take(3)
                .joinToString(", ") { "${it.key}(${it.value.get()})" }
                .ifBlank { "Không có" }
            skipCounts.clear()
            val summary = buildString {
                appendLine("📊 Tổng kết ngày $prevDay (UTC)")
                appendLine("Equity: ${fmt2(equity)} USDT | Vị thế mở: $openSlots")
                if (a != null) {
                    appendLine("Lệnh: ${a.totalTrades} | Win: ${fmt1(a.winRatePct)}% | PF: ${fmt2(a.profitFactor)}")
                    appendLine("PnL ròng: ${String.format(Locale.US, "%+.2f", a.netPnl)} USDT | DD: -${fmt1(a.maxDrawdownPct)}%")
                }
                append("Bỏ qua nhiều nhất: $topSkips")
            }
            telegram.sendStatusReport(summary)
        }
    }

    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
    private fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)

    companion object {
        private const val FILTER_REFRESH_MS = 6L * 3_600_000L
        private const val HEARTBEAT_MS = 6L * 3_600_000L
        private const val NETWORK_RESYNC_GAP_MS = 15_000L

        fun buildExchangeClient(
            cfg: BotConfig,
            initialPaper: com.nexo.binance.core.model.PaperStoreState,
            restClient: BinanceFuturesClient,
            marketFeed: MarketDataFeed,
            liveConfigProvider: () -> BotConfig
        ): com.nexo.binance.core.engine.ExchangeClient = if (cfg.mode == com.nexo.binance.core.model.BotMode.PAPER) {
            com.nexo.binance.core.engine.PaperExchange(
                priceProvider = { sym -> marketFeed.liveMarkPrice(sym)?.let { java.math.BigDecimal.valueOf(it) } ?: restClient.price(sym) },
                latestCandleProvider = { sym -> marketFeed.latestCandle(sym) },
                initialStore = initialPaper,
                feeRate = com.nexo.binance.core.engine.SizingUtils.effectiveFeeRate(cfg),
                slippageRate = cfg.slippageRate,
                simulateWicks = { liveConfigProvider().paperWickSimulation },
                makerFeeRate = cfg.makerFeeRate,
                makerTpEnabled = { liveConfigProvider().makerTpEnabled }
            )
        } else {
            restClient
        }

        suspend fun resolveApprovalCard(
            card: com.nexo.binance.core.model.AiPendingApproval,
            engine: TradingEngine?,
            engineMutex: Mutex,
            prefs: com.nexo.binance.core.data.local.BotPreferencesStore,
            onPauseNeeded: () -> Unit,
            onLog: (LogLevel, String, String, Boolean) -> Unit
        ) {
            card.watchAdvice?.let { adv -> engineMutex.withLock { engine?.applyAiWatchAdvice(adv) } }
            card.regimeProposal?.let { prop ->
                val cfg = prefs.getConfig()
                prefs.saveConfig(
                    cfg.copy(
                        signalInterval = prop.targetInterval,
                        activeStrategies = prop.targetStrategies,
                        entryOrderType = if (prop.useMakerFee) com.nexo.binance.core.model.EntryOrderType.LIMIT_MAKER else com.nexo.binance.core.model.EntryOrderType.MARKET
                    )
                )
            }
            if (card.pauseTrading) onPauseNeeded()
            onLog(LogLevel.INFO, "AI-GUARD", "Đã duyệt thẻ ${card.source.tag}: ${card.actionLabelVi}", false)
        }
    }
}


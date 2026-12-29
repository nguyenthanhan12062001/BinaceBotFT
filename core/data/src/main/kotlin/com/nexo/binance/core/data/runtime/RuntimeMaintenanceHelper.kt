package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.data.network.BinanceFuturesClient
import com.nexo.binance.core.data.network.TelegramCardFormatter
import com.nexo.binance.core.data.network.TelegramNotifier
import com.nexo.binance.core.engine.AnalyticsCalculator
import com.nexo.binance.core.engine.TradingEngine
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SymbolMarketSnapshot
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
    @Volatile private var lastSkipStatsLogMs = 0L
    @Volatile private var lastSummaryDayUtc = ""
    @Volatile private var startedAtMs = 0L
    @Volatile private var latestSkipSummary = ""
    private val skipCounts = ConcurrentHashMap<String, AtomicInteger>()
    private val rolling30mSkips = ConcurrentHashMap<String, AtomicInteger>()

    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    private val localDateTimeFmt = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault())
    private val localDateFmt = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
    private val localDayKeyFmt = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
    private val localTimeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val localDateTimeShortFmt = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())

    private fun utcDay(ms: Long): String = synchronized(dayFmt) { dayFmt.format(Date(ms)) }
    private fun localDateTime(ms: Long): String = synchronized(localDateTimeFmt) { localDateTimeFmt.format(Date(ms)) }
    private fun localDate(ms: Long): String = synchronized(localDateFmt) { localDateFmt.format(Date(ms)) }
    private fun localDayKey(ms: Long): String = synchronized(localDayKeyFmt) { localDayKeyFmt.format(Date(ms)) }
    private fun localTime(ms: Long): String = synchronized(localTimeFmt) { localTimeFmt.format(Date(ms)) }
    private fun localShortDateTime(ms: Long): String = synchronized(localDateTimeShortFmt) { localDateTimeShortFmt.format(Date(ms)) }

    fun markStarted(nowMs: Long = System.currentTimeMillis()) {
        startedAtMs = nowMs
        lastFilterRefreshMs = nowMs
        lastHeartbeatMs = nowMs
        lastSkipStatsLogMs = nowMs
        lastNetworkEventMs = nowMs
        lastSummaryDayUtc = utcDay(nowMs)
        skipCounts.clear()
        rolling30mSkips.clear()
        latestSkipSummary = ""
    }

    fun recordSkip(hint: String) {
        if (hint.isBlank() || hint == "SIGNAL READY") return
        val bucket = hint.substringBefore(':').substringBefore('(').trim().take(28)
        if (bucket.isNotEmpty()) {
            skipCounts.computeIfAbsent(bucket) { AtomicInteger(0) }.incrementAndGet()
            rolling30mSkips.computeIfAbsent(bucket) { AtomicInteger(0) }.incrementAndGet()
            latestSkipSummary = formatSkipMap(rolling30mSkips)
        }
    }

    fun currentSkipSummary(): String = latestSkipSummary.ifBlank { formatSkipMap(skipCounts) }

    fun flush30mSkipStatsIfDue(nowMs: Long = System.currentTimeMillis()): String {
        if (nowMs - lastSkipStatsLogMs < SKIP_STATS_INTERVAL_MS) return currentSkipSummary()
        lastSkipStatsLogMs = nowMs
        val summary = formatSkipMap(rolling30mSkips)
        rolling30mSkips.clear()
        if (summary.isNotBlank()) {
            latestSkipSummary = summary
            onLog(LogLevel.INFO, "STATS", "Thống kê lý do skip 30 phút qua: $summary", false)
        }
        return currentSkipSummary()
    }

    private fun formatSkipMap(map: ConcurrentHashMap<String, AtomicInteger>): String {
        val entries = map.entries.map { it.key to it.value.get() }.filter { it.second > 0 }
        val total = entries.sumOf { it.second }
        if (total <= 0) return ""
        return entries.sortedByDescending { it.second }.take(3).joinToString(", ") { (k, c) ->
            val pct = (c * 100.0 / total).toInt()
            "$pct% $k"
        }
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
        realizedBalance: Double,
        unrealizedPnl: Double,
        openSlots: List<PositionSlot>,
        wsConnected: Boolean,
        snapshots: List<SymbolMarketSnapshot>,
        cfg: BotConfig,
        tradesProvider: suspend () -> List<ClosedTradeRecord>,
        startBalance: Double
    ) {
        val now = System.currentTimeMillis()
        flush30mSkipStatsIfDue(now)
        val reportIntervalMs = if (openSlots.isNotEmpty()) REPORT_ACTIVE_MS else REPORT_IDLE_MS
        val reportDue = now - lastHeartbeatMs >= reportIntervalMs
        val todayUtc = utcDay(now)
        val dailyRolloverDue = lastSummaryDayUtc.isNotBlank() && todayUtc != lastSummaryDayUtc
        if (!reportDue && !dailyRolloverDue) return

        val trades = runCatching { tradesProvider() }.getOrDefault(emptyList())

        if (reportDue) {
            lastHeartbeatMs = now
            val todayKey = localDayKey(now)
            val todayTrades = trades.filter { localDayKey(it.closeTimeMs) == todayKey }
            val windowLabel = if (openSlots.isNotEmpty()) "15 PHÚT QUA" else "30 PHÚT QUA"
            val silent = openSlots.isEmpty() && todayTrades.isEmpty()
            val html = TelegramCardFormatter.formatSilentDigest(
                nowMs = now,
                windowLabel = windowLabel,
                statusLabel = statusLabel,
                wsConnected = wsConnected,
                equity = equity,
                openSlots = openSlots,
                snapshots = snapshots,
                cfg = cfg,
                skipSummary = currentSkipSummary(),
                todayTrades = todayTrades
            )
            telegram.sendHtml(html, silent = silent)
        }

        if (dailyRolloverDue) {
            val prevDay = lastSummaryDayUtc
            lastSummaryDayUtc = todayUtc
            val prevDayTrades = trades.filter { utcDay(it.closeTimeMs) == prevDay }
            val prevNet = prevDayTrades.sumOf { it.netPnl }
            val prevWins = prevDayTrades.count { it.netPnl > 0.0 }
            val prevLosses = prevDayTrades.count { it.netPnl <= 0.0 }
            val a = AnalyticsCalculator.compute(trades, startBalance)
            val topSkips = skipCounts.entries
                .sortedByDescending { it.value.get() }
                .take(3)
                .joinToString(", ") { "${it.key}(${it.value.get()})" }
                .ifBlank { "Không có" }
            skipCounts.clear()
            val summary = buildString {
                appendLine("📊 Tổng kết ngày $prevDay (UTC)")
                appendLine("🕒 ${localDateTime(now)}")
                appendLine("Equity: ${fmt2(equity)} USDT | Vị thế mở: ${openSlots.size}")
                appendLine("Trong ngày: ${prevDayTrades.size} lệnh (${prevWins}T/${prevLosses}B) | Lãi/lỗ: ${DecimalMath.formatUsdt(prevNet, signed = true)} USDT")
                appendLine("Tổng tích lũy: ${a.totalTrades} lệnh | Win: ${fmt1(a.winRatePct)}% | PF: ${fmt2(a.profitFactor)}")
                appendLine("PnL ròng: ${DecimalMath.formatUsdt(a.netPnl, signed = true)} USDT | DD: -${fmt1(a.maxDrawdownPct)}%")
                append("Bỏ qua nhiều nhất: $topSkips")
            }
            telegram.sendStatusReport(summary)
        }
    }

    fun formatStatusReport(
        header: String,
        nowMs: Long,
        statusLabel: String,
        equity: Double,
        realizedBalance: Double,
        unrealizedPnl: Double,
        openSlots: List<PositionSlot>,
        wsConnected: Boolean,
        trades: List<ClosedTradeRecord>,
        startBalance: Double
    ): String {
        val uptimeH = if (startedAtMs > 0L) ((nowMs - startedAtMs) / 3_600_000.0).coerceAtLeast(0.0) else 0.0
        val todayKey = localDayKey(nowMs)
        val todayTrades = trades.filter { localDayKey(it.closeTimeMs) == todayKey }
        val todayNet = todayTrades.sumOf { it.netPnl }
        val todayWins = todayTrades.count { it.netPnl > 0.0 }
        val todayLosses = todayTrades.count { it.netPnl <= 0.0 }
        val analytics = AnalyticsCalculator.compute(trades, startBalance)

        return buildString {
            appendLine("$header | $statusLabel")
            appendLine("🕒 ${localDateTime(nowMs)} | Uptime: ${fmt1(uptimeH)}h | WS: ${if (wsConnected) "OK" else "Fallback"}")
            appendLine("💼 Equity: ${DecimalMath.formatUsdt(equity)} USDT | Số dư: ${DecimalMath.formatUsdt(realizedBalance)} | uPnL: ${DecimalMath.formatUsdt(unrealizedPnl, signed = true)} USDT")
            if (openSlots.isEmpty()) {
                appendLine("📌 Đang giữ: Không có vị thế mở")
            } else {
                appendLine("📌 Đang giữ (${openSlots.size}):")
                openSlots.take(6).forEach { slot ->
                    val entry = slot.entryPrice.toDouble()
                    val mark = slot.markPrice.toDouble()
                    val upnl = slot.unrealizedPnl.toDouble()
                    val slStr = slot.stopPrice?.toDouble()?.let { DecimalMath.formatPrice(it) } ?: "-"
                    val tpStr = slot.targetPrice?.toDouble()?.let { DecimalMath.formatPrice(it) } ?: "-"
                    appendLine("• ${slot.symbol} ${slot.side.id} [${slot.strategy.shortCode}] KL:${DecimalMath.formatQty(slot.qty)} | ${DecimalMath.formatPrice(entry)} → ${DecimalMath.formatPrice(mark)} | ${DecimalMath.formatUsdt(upnl, signed = true)} USDT (${DecimalMath.formatPct(slot.unrealizedPnlPct, signed = true)}) | SL:$slStr TP:$tpStr")
                }
                if (openSlots.size > 6) appendLine("  ...và ${openSlots.size - 6} vị thế khác")
            }
            appendLine("📅 Hôm nay (${localDate(nowMs)}): ${todayTrades.size} lệnh (${todayWins}T/${todayLosses}B) | Lãi/lỗ: ${DecimalMath.formatUsdt(todayNet, signed = true)} USDT")
            append("📊 Tổng: ${analytics.totalTrades} lệnh | WR: ${fmt1(analytics.winRatePct)}% | PF: ${fmt2(analytics.profitFactor)} | PnL ròng: ${DecimalMath.formatUsdt(analytics.netPnl, signed = true)} USDT")
            val recent = (if (todayTrades.isNotEmpty()) todayTrades else trades)
                .sortedByDescending { it.closeTimeMs }
                .take(4)
            if (recent.isNotEmpty()) {
                appendLine()
                appendLine(if (todayTrades.isNotEmpty()) "🧾 Ra lệnh hôm nay:" else "🧾 Ra lệnh gần nhất:")
                recent.forEach { t ->
                    val icon = if (t.netPnl > 0.005) "✅" else if (t.netPnl < -0.005) "❌" else "⚪"
                    val timeStr = if (todayTrades.isNotEmpty()) localTime(t.closeTimeMs) else localShortDateTime(t.closeTimeMs)
                    val exitStr = if (t.exitPrice > 0.0) DecimalMath.formatPrice(t.exitPrice) else "-"
                    appendLine("$icon ${t.symbol} ${t.side.id} [${t.strategy.shortCode}] ${DecimalMath.formatPrice(t.entryPrice)} → $exitStr | ${DecimalMath.formatUsdt(t.netPnl, signed = true)} USDT ($timeStr)")
                }
            }
        }.trimEnd()
    }

    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
    private fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)

    companion object {
        private const val FILTER_REFRESH_MS = 6L * 3_600_000L
        private const val REPORT_ACTIVE_MS = 15L * 60_000L
        private const val REPORT_IDLE_MS = 30L * 60_000L
        private const val SKIP_STATS_INTERVAL_MS = 30L * 60_000L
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
                feeRate = cfg.feeRate,
                slippageRate = cfg.slippageRate,
                simulateWicks = { liveConfigProvider().paperWickSimulation },
                makerFeeRate = cfg.makerFeeRate,
                makerTpEnabled = { liveConfigProvider().makerTpEnabled },
                effectiveFeeRateProvider = { com.nexo.binance.core.engine.SizingUtils.effectiveFeeRate(liveConfigProvider()) }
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
                prefs.saveConfig(AiTunerHelper.applyProposalToConfig(cfg, prop))
            }
            if (card.pauseTrading) onPauseNeeded()
            onLog(LogLevel.INFO, "AI-GUARD", "Đã duyệt thẻ ${card.source.tag}: ${card.actionLabelVi}", false)
        }
    }
}


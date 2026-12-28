package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.common.Indicators
import com.nexo.binance.core.data.local.AtomicStateStore
import com.nexo.binance.core.data.local.BotPreferencesStore
import com.nexo.binance.core.data.local.LocalBotStore
import com.nexo.binance.core.data.network.BinanceFuturesClient
import com.nexo.binance.core.data.network.TelegramNotifier
import com.nexo.binance.core.data.security.SecureCredentialVault
import com.nexo.binance.core.engine.AnalyticsCalculator
import com.nexo.binance.core.engine.BacktestEngine
import com.nexo.binance.core.engine.ExchangeClient
import com.nexo.binance.core.engine.PaperExchange
import com.nexo.binance.core.engine.StrategyRegistry
import com.nexo.binance.core.engine.TradingEngine
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.AppLanguage
import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BacktestResult
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.BotRuntimeStatus
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.EngineState
import com.nexo.binance.core.model.EquityPoint
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.LogEvent
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.ProtectionOrder
import com.nexo.binance.core.model.SymbolMarketSnapshot
import com.nexo.binance.core.model.TradeAnalytics
import com.nexo.binance.core.model.TrendCandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.math.BigDecimal

data class LiveRuntimeSnapshot(
    val isServiceRunning: Boolean = false,
    val pauseNewEntries: Boolean = false,
    val status: BotRuntimeStatus = BotRuntimeStatus.STOPPED,
    val equity: Double = 2000.0,
    val realizedBalance: Double = 2000.0,
    val unrealizedPnl: Double = 0.0,
    val latencyMs: Long = 0L,
    val timeOffsetMs: Long = 0L,
    val timeSynced: Boolean = false,
    val lastSyncError: String? = null,
    val engineState: EngineState = EngineState(),
    val marketSnapshots: List<SymbolMarketSnapshot> = emptyList(),
    val analyzedBySymbol: Map<String, List<AnalyzedCandle>> = emptyMap(),
    val trendBySymbol: Map<String, List<TrendCandle>> = emptyMap(),
    val protections: List<ProtectionOrder> = emptyList(),
    val cachedFiltersCount: Int = 0
)

/**
 * Singleton runtime coordinator shared between BotForegroundService and all feature ViewModels.
 * Keeps trading loop strictly off the UI thread and exposes immutable StateFlows.
 */
class BotRuntimeManager(
    val prefs: BotPreferencesStore,
    val localStore: LocalBotStore,
    val stateStore: AtomicStateStore,
    val vault: SecureCredentialVault,
    val telegram: TelegramNotifier
) {
    private val exceptionHandler: CoroutineExceptionHandler = CoroutineExceptionHandler { _, err ->
        val friendly = formatNetworkError(err)
        _snapshot.value = _snapshot.value.copy(
            isServiceRunning = false,
            pauseNewEntries = false,
            lastSyncError = friendly,
            status = computeStatus(
                engine?.currentState() ?: _snapshot.value.engineState,
                false,
                false
            )
        )
        runCatching {
            CoroutineScope(Dispatchers.IO).launch {
                localStore.appendLog(
                    LogEvent(
                        timestampMs = System.currentTimeMillis(),
                        level = LogLevel.CRITICAL,
                        tag = "NET",
                        message = friendly,
                        isTradeEvent = false
                    )
                )
            }
        }
    }
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private val engineMutex = Mutex()

    private val _snapshot = MutableStateFlow(LiveRuntimeSnapshot())
    val snapshot: StateFlow<LiveRuntimeSnapshot> = _snapshot.asStateFlow()

    val configFlow: Flow<BotConfig> = prefs.configFlow
    val languageFlow: Flow<AppLanguage> = prefs.languageFlow
    val onboardingDoneFlow: Flow<Boolean> = prefs.onboardingCompletedFlow
    val tradesFlow: Flow<List<ClosedTradeRecord>> = localStore.observeTrades()
    val logsFlow: Flow<List<LogEvent>> = localStore.observeLogs()

    private val _configState = MutableStateFlow(BotConfig())
    val configState: StateFlow<BotConfig> = _configState.asStateFlow()

    private var loopJob: Job? = null
    private var engine: TradingEngine? = null
    private var activeExchange: ExchangeClient? = null
    private var filters: Map<String, ExchangeFilter> = emptyMap()
    private val lastCandleBySymbol = mutableMapOf<String, Long>()
    private val latestCandleBySymbol = mutableMapOf<String, Candle>()

    init {
        scope.launch {
            prefs.configFlow.collect { cfg ->
                _configState.value = cfg
                if (!_snapshot.value.isServiceRunning) {
                    val loaded = stateStore.load(cfg.mode, cfg.paperBalance)
                    _snapshot.value = _snapshot.value.copy(
                        equity = loaded.paperState.realizedBalance.toDouble(),
                        realizedBalance = loaded.paperState.realizedBalance.toDouble(),
                        engineState = loaded,
                        status = if (!loaded.haltReason.isNullOrBlank()) BotRuntimeStatus.HALT else BotRuntimeStatus.STOPPED
                    )
                }
            }
        }
        // Perform initial read-only time sync & public market preview so charts/matrix aren't empty.
        scope.launch { refreshMarketReadOnly() }
    }

    fun observeEquityForCurrentMode(): Flow<List<EquityPoint>> =
        combine(configState, localStore.observeEquity(BotMode.PAPER), localStore.observeEquity(BotMode.TESTNET), localStore.observeEquity(BotMode.LIVE)) { cfg, p, t, l ->
            when (cfg.mode) {
                BotMode.PAPER -> p
                BotMode.TESTNET -> t
                BotMode.LIVE -> l
            }
        }.stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun logEvent(level: LogLevel, tag: String, message: String, isTradeEvent: Boolean = false) {
        val event = LogEvent(
            timestampMs = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = message,
            isTradeEvent = isTradeEvent
        )
        scope.launch {
            localStore.appendLog(event)
            telegram.notifyEvent(level, "[$tag] $message", isTradeEvent)
        }
    }

    suspend fun syncTimeAndCheckNetwork(): Result<Pair<Long, Long>> = runCatching {
        val cfg = prefs.getConfig()
        val pub = BinanceFuturesClient(mode = cfg.mode, symbols = cfg.symbols, leverage = cfg.leverage)
        val sync = pub.syncServerTime()
        _snapshot.value = _snapshot.value.copy(
            latencyMs = sync.latencyMs,
            timeOffsetMs = sync.offsetMs,
            timeSynced = true,
            lastSyncError = null
        )
        logEvent(LogLevel.INFO, "NET", "Binance server time synced (offset ${sync.offsetMs}ms, ${sync.latencyMs}ms)")
        sync.latencyMs to sync.offsetMs
    }.onFailure { err ->
        val friendly = formatNetworkError(err)
        _snapshot.value = _snapshot.value.copy(timeSynced = false, lastSyncError = friendly)
        logEvent(LogLevel.WARN, "NET", "Time sync failed: $friendly")
    }

    suspend fun refreshMarketReadOnly() {
        val cfg = prefs.getConfig()
        val client = buildClient(cfg)
        runCatching {
            val sync = client.syncServerTime()
            if (filters.isEmpty()) {
                filters = client.fetchExchangeFilters(cfg.symbols)
            }
            val (analyzedMap, trendMap, snaps) = loadMarketSnapshots(client, cfg)
            _snapshot.value = _snapshot.value.copy(
                latencyMs = sync.latencyMs,
                timeOffsetMs = sync.offsetMs,
                timeSynced = true,
                lastSyncError = null,
                analyzedBySymbol = analyzedMap,
                trendBySymbol = trendMap,
                marketSnapshots = snaps,
                cachedFiltersCount = filters.size
            )
        }.onFailure { err ->
            if (err is CancellationException) throw err
            _snapshot.value = _snapshot.value.copy(lastSyncError = formatNetworkError(err))
        }
    }

    fun startBot() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch {
            val cfg = prefs.getConfig()
            val restClient = buildClient(cfg)
            try {
                if (cfg.mode != BotMode.PAPER && (vault.binanceApiKey.isBlank() || vault.binanceApiSecret.isBlank())) {
                    logEvent(LogLevel.CRITICAL, "BOOT", "Missing API key/secret for ${cfg.mode.id} mode")
                    return@launch
                }
                if (cfg.mode == BotMode.LIVE && !cfg.liveConfirmed) {
                    logEvent(LogLevel.CRITICAL, "BOOT", "Live mode blocked until YES confirmation is completed")
                    return@launch
                }

                val sync = restClient.syncServerTime()
                filters = restClient.fetchExchangeFilters(cfg.symbols)
                val initialState = stateStore.load(cfg.mode, cfg.paperBalance)

                val exchange: ExchangeClient = if (cfg.mode == BotMode.PAPER) {
                    PaperExchange(
                        priceProvider = { sym -> restClient.price(sym) },
                        latestCandleProvider = { sym -> latestCandleBySymbol[sym] },
                        initialStore = initialState.paperState,
                        feeRate = cfg.feeRate,
                        slippageRate = cfg.slippageRate,
                        simulateWicks = { _configState.value.paperWickSimulation }
                    )
                } else {
                    restClient
                }
                exchange.setup()
                activeExchange = exchange

                val eng = TradingEngine(
                    exchange = exchange,
                    filtersProvider = { filters },
                    configProvider = { _configState.value },
                    initialState = initialState,
                    onStateChanged = { s -> stateStore.save(s) },
                    onTradeClosed = { rec -> localStore.saveTrade(rec) },
                    onLog = { lvl, tag, msg, isTrade -> logEvent(lvl, tag, msg, isTrade) }
                )
                engine = eng
                lastCandleBySymbol.clear()

                _snapshot.value = _snapshot.value.copy(
                    isServiceRunning = true,
                    pauseNewEntries = false,
                    latencyMs = sync.latencyMs,
                    timeOffsetMs = sync.offsetMs,
                    timeSynced = true,
                    cachedFiltersCount = filters.size,
                    status = computeStatus(eng.currentState(), false, true)
                )
                logEvent(
                    LogLevel.INFO,
                    "BOOT",
                    "BotFT started [${cfg.mode.id.uppercase()} | ${cfg.signalInterval}->${cfg.activeProfile.trendInterval} | ${cfg.leverage}x ISOLATED HEDGE]"
                )

                var lastEquityRecordMs = 0L
                while (isActive) {
                    try {
                        val liveCfg = _configState.value
                        val equity = engineMutex.withLock {
                            val eq = eng.account()
                            eng.manage()
                            eq
                        }
                        val (analyzedMap, trendMap, snaps) = loadMarketSnapshots(restClient, liveCfg)
                        for (sym in liveCfg.symbols) {
                            val sigList = analyzedMap[sym].orEmpty()
                            val trList = trendMap[sym].orEmpty()
                            if (sigList.isNotEmpty()) {
                                val openTime = sigList.last().candle.openTimeMs
                                val prevOpen = lastCandleBySymbol[sym]
                                if (prevOpen != null && openTime != prevOpen) {
                                    engineMutex.withLock {
                                        eng.onCandle(sym, sigList, trList, _snapshot.value.pauseNewEntries)
                                    }
                                    snaps.firstOrNull { it.symbol == sym }?.let { snap ->
                                        val sigSummary = snap.strategySignals.entries.joinToString(" ") { (id, side) ->
                                            val arrow = when (side) {
                                                PositionSide.LONG -> "↑"
                                                PositionSide.SHORT -> "↓"
                                                null -> "-"
                                            }
                                            "${id.shortCode}:$arrow"
                                        }
                                        val stateTag = if (_snapshot.value.pauseNewEntries) " [PAUSED]" else ""
                                        logEvent(
                                            LogLevel.INFO,
                                            "SCAN",
                                            "Scan $sym [${liveCfg.signalInterval}]$stateTag • ${snap.atrRegimeLabel} • $sigSummary"
                                        )
                                    }
                                }
                                lastCandleBySymbol[sym] = openTime
                            }
                        }

                        val st = eng.currentState()
                        val allProts = mutableListOf<ProtectionOrder>()
                        for (slot in st.slots.values) {
                            runCatching { allProts += exchange.protections(slot.symbol, slot.side) }
                        }
                        val realized = if (exchange is PaperExchange) {
                            exchange.snapshot().realizedBalance.toDouble()
                        } else {
                            (equity - st.slots.values.fold(BigDecimal.ZERO) { acc, s -> acc + s.unrealizedPnl }).toDouble()
                        }
                        val uPnl = st.slots.values.sumOf { it.unrealizedPnl.toDouble() }
                        val eqDouble = equity.toDouble()
                        val peak = st.peakEquity.toDouble()
                        val ddPct = if (peak > 0.0) -((peak - eqDouble) / peak) * 100.0 else 0.0

                        val now = System.currentTimeMillis()
                        if (now - lastEquityRecordMs >= 60_000L) {
                            lastEquityRecordMs = now
                            localStore.recordEquity(liveCfg.mode, now, eqDouble, ddPct)
                        }

                        _snapshot.value = _snapshot.value.copy(
                            isServiceRunning = true,
                            status = computeStatus(st, _snapshot.value.pauseNewEntries, true),
                            equity = eqDouble,
                            realizedBalance = realized,
                            unrealizedPnl = uPnl,
                            latencyMs = restClient.lastLatencyMs,
                            timeOffsetMs = restClient.currentOffsetMs(),
                            engineState = st,
                            marketSnapshots = snaps,
                            analyzedBySymbol = analyzedMap,
                            trendBySymbol = trendMap,
                            protections = allProts,
                            lastSyncError = null
                        )
                        delay((liveCfg.loopSeconds * 1000.0).toLong().coerceAtLeast(3_000L))
                    } catch (err: Exception) {
                        logEvent(LogLevel.WARN, "LOOP", "Loop error; retry in 20s: ${err.message}")
                        _snapshot.value = _snapshot.value.copy(lastSyncError = err.message)
                        delay(20_000L)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                val friendly = formatNetworkError(err)
                _snapshot.value = _snapshot.value.copy(lastSyncError = friendly)
                logEvent(LogLevel.CRITICAL, "BOOT", "Start failed: $friendly")
            } finally {
                _snapshot.value = _snapshot.value.copy(
                    isServiceRunning = false,
                    pauseNewEntries = false,
                    status = computeStatus(
                        engine?.currentState() ?: _snapshot.value.engineState,
                        false,
                        false
                    )
                )
            }
        }
    }

    fun stopBot() {
        loopJob?.cancel()
        loopJob = null
        logEvent(LogLevel.INFO, "BOOT", "BotFT stopped by operator")
        val st = engine?.currentState() ?: _snapshot.value.engineState
        _snapshot.value = _snapshot.value.copy(
            isServiceRunning = false,
            pauseNewEntries = false,
            status = computeStatus(st, false, false)
        )
    }

    fun togglePauseNewEntries() {
        if (!_snapshot.value.isServiceRunning) return
        val next = !_snapshot.value.pauseNewEntries
        logEvent(
            if (next) LogLevel.WARN else LogLevel.INFO,
            "ENGINE",
            if (next) "New entries PAUSED (keeping open positions protected)" else "New entries RESUMED (allowing new trades)"
        )
        _snapshot.value = _snapshot.value.copy(
            pauseNewEntries = next,
            status = computeStatus(
                engine?.currentState() ?: _snapshot.value.engineState,
                next,
                _snapshot.value.isServiceRunning
            )
        )
    }

    suspend fun closePosition(key: String) = engineMutex.withLock {
        engine?.closeSlot(key, "manual_close")
        engine?.currentState()?.let { st ->
            _snapshot.value = _snapshot.value.copy(engineState = st)
        }
    }

    suspend fun emergencyCloseAll() = engineMutex.withLock {
        engine?.closeAllEmergency()
        engine?.currentState()?.let { st ->
            _snapshot.value = _snapshot.value.copy(engineState = st)
        }
    }

    suspend fun clearSafetyHalt() = engineMutex.withLock {
        val eng = engine
        if (eng != null) {
            eng.clearHalt()
            val st = eng.currentState()
            _snapshot.value = _snapshot.value.copy(
                engineState = st,
                status = computeStatus(st, _snapshot.value.pauseNewEntries, _snapshot.value.isServiceRunning)
            )
        } else {
            val cfg = prefs.getConfig()
            val loaded = stateStore.load(cfg.mode, cfg.paperBalance).copy(haltReason = null)
            stateStore.save(loaded)
            _snapshot.value = _snapshot.value.copy(
                engineState = loaded,
                status = BotRuntimeStatus.STOPPED
            )
            logEvent(LogLevel.WARN, "ENGINE", "Safety Halt cleared")
        }
    }

    suspend fun resetDailyBaseline() = engineMutex.withLock {
        val eng = engine
        if (eng != null) {
            eng.resetDailyBaseline()
            _snapshot.value = _snapshot.value.copy(engineState = eng.currentState())
        } else {
            val cfg = prefs.getConfig()
            val loaded = stateStore.load(cfg.mode, cfg.paperBalance)
            val eq = loaded.paperState.realizedBalance
            val reset = loaded.copy(dayStartEquity = eq, peakEquity = eq, tradesToday = 0)
            stateStore.save(reset)
            _snapshot.value = _snapshot.value.copy(engineState = reset)
            logEvent(LogLevel.WARN, "ENGINE", "Day/Peak baseline reset")
        }
    }

    suspend fun refreshFilters(): Result<Int> = runCatching {
        val cfg = prefs.getConfig()
        val client = buildClient(cfg)
        filters = client.fetchExchangeFilters(cfg.symbols)
        _snapshot.value = _snapshot.value.copy(cachedFiltersCount = filters.size)
        logEvent(LogLevel.INFO, "NET", "Exchange filters refreshed (${filters.size} symbols)")
        filters.size
    }

    suspend fun testBinanceApi(): Result<String> = buildClient(prefs.getConfig()).testConnection()

    suspend fun runBacktest(
        btConfig: BacktestConfig,
        onProgress: (Float, String) -> Unit
    ): BacktestResult {
        val client = BinanceFuturesClient(mode = BotMode.PAPER, symbols = btConfig.symbols)
        val endMs = (System.currentTimeMillis() / 60_000L) * 60_000L
        val startMs = endMs - btConfig.days * 86_400_000L
        val map = mutableMapOf<String, List<Candle>>()

        btConfig.symbols.forEachIndexed { idx, sym ->
            val cached = localStore.loadCachedCandles(sym, "1m", startMs)
            val expectedMin = (btConfig.days * 1440 * 0.90).toInt()
            if (cached.size >= expectedMin) {
                onProgress(0.05f + 0.08f * (idx + 1) / btConfig.symbols.size, "Loaded $sym from local cache")
                map[sym] = cached
            } else {
                var cursor = cached.lastOrNull()?.let { it.openTimeMs + 60_000L } ?: startMs
                val downloaded = mutableListOf<Candle>()
                while (cursor < endMs) {
                    val batch = client.fetchKlines(
                        symbol = sym,
                        interval = "1m",
                        limit = 1500,
                        startTimeMs = cursor,
                        endTimeMs = endMs - 1L,
                        dropForming = false
                    )
                    if (batch.isEmpty()) break
                    downloaded += batch
                    cursor = batch.last().openTimeMs + 60_000L
                    val frac = ((cursor - startMs).toFloat() / (endMs - startMs)).coerceIn(0f, 1f)
                    onProgress(0.02f + 0.12f * frac, "Downloading $sym 1m candles (${(frac * 100).toInt()}%)…")
                    delay(120L)
                }
                localStore.cacheCandles(sym, "1m", downloaded)
                map[sym] = localStore.loadCachedCandles(sym, "1m", startMs)
            }
        }
        return BacktestEngine.run(btConfig, map, onProgress)
    }

    suspend fun getCachedCandleSummary(symbols: List<String>): Int =
        symbols.sumOf { localStore.cachedCandleCount(it, "1m") }

    fun computeAnalytics(trades: List<ClosedTradeRecord>, startEquity: Double): TradeAnalytics =
        AnalyticsCalculator.compute(trades, startEquity)

    fun buildTradesCsv(trades: List<ClosedTradeRecord>): String = buildString {
        appendLine("id,mode,symbol,side,strategy,consensus,qty,entry_price,exit_price,net_pnl,fee_usdt,open_ms,close_ms,exit_reason")
        for (t in trades) {
            appendLine("${t.id},${t.mode.id},${t.symbol},${t.side.id},${t.strategy.id},${t.consensusCount},${t.qty},${t.entryPrice},${t.exitPrice},${t.netPnl},${t.feeUsdt},${t.openTimeMs},${t.closeTimeMs},${t.exitReason}")
        }
    }

    fun buildLogsText(logs: List<LogEvent>): String = logs.joinToString("\n") {
        "[${it.timestampMs}] [${it.level.name}] [${it.tag}] ${it.message}"
    }

    private fun buildClient(cfg: BotConfig): BinanceFuturesClient = BinanceFuturesClient(
        mode = cfg.mode,
        apiKey = vault.binanceApiKey,
        apiSecret = vault.binanceApiSecret,
        symbols = cfg.symbols,
        leverage = cfg.leverage
    )

    private suspend fun loadMarketSnapshots(
        client: BinanceFuturesClient,
        cfg: BotConfig
    ): Triple<Map<String, List<AnalyzedCandle>>, Map<String, List<TrendCandle>>, List<SymbolMarketSnapshot>> {
        val profile = cfg.activeProfile
        val analyzedMap = mutableMapOf<String, List<AnalyzedCandle>>()
        val trendMap = mutableMapOf<String, List<TrendCandle>>()
        val snaps = mutableListOf<SymbolMarketSnapshot>()
        val allStrats = StrategyRegistry.all()

        for (sym in cfg.symbols) {
            val sigRaw = client.fetchKlines(sym, profile.signalInterval, limit = 180, dropForming = true)
            val trRaw = client.fetchKlines(sym, profile.trendInterval, limit = 120, dropForming = true)
            if (sigRaw.isNotEmpty()) latestCandleBySymbol[sym] = sigRaw.last()

            val analyzed = Indicators.analyzeSignal(sigRaw)
            val trend = Indicators.analyzeTrend(trRaw)
            analyzedMap[sym] = analyzed
            trendMap[sym] = trend

            val last = analyzed.lastOrNull() ?: continue
            val first = analyzed.takeLast(48).firstOrNull() ?: last
            val change = if (first.candle.close > 0.0) ((last.candle.close - first.candle.close) / first.candle.close) * 100.0 else 0.0
            val trLast = trend.lastOrNull()
            val trSide = trLast?.trendEma?.let { if (trLast.candle.close > it) PositionSide.LONG else PositionSide.SHORT }
            val slopeOk = trLast?.slope?.let { s ->
                val pct = kotlin.math.abs(s) / trLast.candle.close
                pct >= 0.00002 && (s > 0) == (trSide == PositionSide.LONG)
            } ?: false

            val scale = profile.atrScale
            val atrRegime = when (val a = last.atrPct) {
                null -> "WAIT"
                else -> when {
                    a < cfg.minAtrPctBase * scale -> "LOW VOL"
                    a > cfg.maxAtrPctBase * scale -> "HIGH VOL"
                    (last.adx ?: 0.0) < profile.minAdx -> "SIDEWAY"
                    else -> "OK"
                }
            }

            val signals = allStrats.associate { it.id to it.generateSignal(analyzed, trend, profile, cfg) }
            val nonNull = signals.values.filterNotNull()
            val consensus = if (nonNull.isNotEmpty() && nonNull.toSet().size == 1) nonNull.size else 0
            val intervalMs = profile.intervalMinutes * 60_000L
            val nextClose = ((System.currentTimeMillis() / intervalMs) + 1) * intervalMs

            snaps += SymbolMarketSnapshot(
                symbol = sym,
                price = last.candle.close,
                changePct = change,
                nextCandleCloseMs = nextClose,
                trendDirection = trSide,
                trendSlopeOk = slopeOk,
                adx = last.adx,
                rsi = last.rsi,
                atrPct = last.atrPct,
                atrRegimeLabel = atrRegime,
                sparkline = analyzed.takeLast(28).map { it.candle.close },
                strategySignals = signals,
                consensusCount = consensus
            )
        }
        return Triple(analyzedMap, trendMap, snaps)
    }

    private fun formatNetworkError(err: Throwable): String {
        val raw = err.message ?: err::class.simpleName ?: "Network error"
        return if (raw.contains("HTTP 451")) {
            "Binance HTTP 451: Geo-restricted IP/region. Switch network/region or try on a supported device."
        } else {
            raw
        }
    }

    private fun computeStatus(state: EngineState, paused: Boolean, running: Boolean): BotRuntimeStatus = when {
        !state.haltReason.isNullOrBlank() -> BotRuntimeStatus.HALT
        !running -> BotRuntimeStatus.STOPPED
        paused -> BotRuntimeStatus.PAUSED
        System.currentTimeMillis() < state.cooldownUntilMs -> BotRuntimeStatus.COOLDOWN
        else -> BotRuntimeStatus.RUNNING
    }
}

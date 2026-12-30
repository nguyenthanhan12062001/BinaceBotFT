package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.data.local.AtomicStateStore
import com.nexo.binance.core.data.local.BotPreferencesStore
import com.nexo.binance.core.data.local.LocalBotStore
import com.nexo.binance.core.data.network.BinanceFuturesClient
import com.nexo.binance.core.data.network.CryptoNewsAggregator
import com.nexo.binance.core.data.network.GeminiRestClient
import com.nexo.binance.core.data.network.TelegramCardFormatter
import com.nexo.binance.core.data.network.TelegramNotifier
import com.nexo.binance.core.data.security.SecureCredentialVault
import com.nexo.binance.core.data.network.BinanceTelemetryClient
import com.nexo.binance.core.engine.*
import com.nexo.binance.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.math.BigDecimal

/**
 * Singleton runtime coordinator shared between BotForegroundService and all feature ViewModels.
 * Keeps trading loop strictly off the UI thread and exposes immutable StateFlows.
 */
class BotRuntimeManager(
    val prefs: BotPreferencesStore,
    val localStore: LocalBotStore,
    val stateStore: AtomicStateStore,
    val vault: SecureCredentialVault,
    val telegram: TelegramNotifier,
    geminiClient: GeminiRestClient = GeminiRestClient(apiKeyProvider = { vault.geminiApiKey }),
    newsAggregator: CryptoNewsAggregator = CryptoNewsAggregator(localStore = localStore)
) {
    private val exceptionHandler: CoroutineExceptionHandler = CoroutineExceptionHandler { _, err ->
        val friendly = formatNetworkError(err)
        _snapshot.value = _snapshot.value.copy(
            isServiceRunning = false, pauseNewEntries = false, lastSyncError = friendly,
            status = computeRuntimeStatus(engine?.currentState() ?: _snapshot.value.engineState, false, false)
        )
        runCatching {
            CoroutineScope(Dispatchers.IO).launch {
                localStore.appendLog(LogEvent(timestampMs = System.currentTimeMillis(), level = LogLevel.CRITICAL, tag = "NET", message = friendly, isTradeEvent = false))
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

    private val marketFeed = MarketDataFeed(scope) { lvl, tag, msg, isTrade -> logEvent(lvl, tag, msg, isTrade) }
    private val maintenance = RuntimeMaintenanceHelper(scope, telegram, ::logEvent)
    private val guardrails = ExchangeGuardrailsHelper(
        scope = scope, prefs = prefs, onLog = ::logEvent,
        onUpdate = { ufr, fills, att ->
            _snapshot.value = _snapshot.value.copy(ufrWarning = ufr, makerFills = fills, makerAttempts = att)
        },
        onRealtimeEvent = { _ ->
            maintenance.wakeGuard()
            if (_snapshot.value.isServiceRunning) networkWakeChannel.trySend(Unit)
        }
    )
    val ai = AiRuntimeCoordinator(scope, geminiClient, newsAggregator, localStore, ::handleAiNewsGate) { lvl, tag, msg ->
        logEvent(lvl, tag, msg)
    }
    val control = AiControlFacade(scope, prefs, vault, ::logEvent)
    val aiMemoriesFlow = localStore.observeAiMemories()
    private var recentEquityValues: List<Double> = emptyList()
    private var correlationMatrix: Map<String, Map<String, Double>> = emptyMap()
    @Volatile private var betaBySymbol: Map<String, Double> = emptyMap()
    @Volatile private var leaderRankBySymbol: Map<String, com.nexo.binance.core.engine.LeaderRankInfo> = emptyMap()
    private val recentAudits = java.util.Collections.synchronizedList(mutableListOf<com.nexo.binance.core.model.SignalAuditRecord>())
    private val previousConfigBeforePreset = java.util.concurrent.atomic.AtomicReference<BotConfig?>(null)
    private val _hasPreviousPresetConfig = MutableStateFlow(false)
    val hasPreviousPresetConfig: StateFlow<Boolean> = _hasPreviousPresetConfig.asStateFlow()
    private var loopJob: Job? = null
    private var tgPollJob: Job? = null
    private var uiMarketActive: Boolean = false
    private val pendingLivePrices = java.util.concurrent.ConcurrentHashMap<String, Double>()
    private val pendingLiveTimes = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile private var lastLivePushMs: Long = 0L
    @Volatile private var lastTradeActivityMs: Long = 0L
    @Volatile private var anchorSubFeeStreak: Int = 0
    @Volatile private var rotatePastAnchors: Boolean = false
    private val networkWakeChannel = Channel<Unit>(Channel.CONFLATED)
    private var engine: TradingEngine? = null
    private var activeClient: BinanceFuturesClient? = null
    private var filters: Map<String, ExchangeFilter> = emptyMap()

    init {
        ai.gemini.personaRulesProvider = { control.buildPersonaRulesPrompt() }
        ai.gemini.fallbackJsonProvider = { s, p, m -> control.runFallbackJson(s, p, m) }
        control.biasCache.setBriefingWeightProvider { ai.briefingWeight() }
        control.learningContextProvider = { sym, sc, arena -> ai.buildCopilotLearningContext(sym, sc, arena) }
        ai.setLearningPersistenceCallback { json -> scope.launch { prefs.saveAiLearningJson(json) } }
        scope.launch { ai.importLearningJson(prefs.loadAiLearningJson()) }
        marketFeed.onLivePriceTick = { sym, price, ts ->
            pendingLivePrices[sym] = price
            pendingLiveTimes[sym] = ts
            if (ts - lastLivePushMs >= 350L) {
                lastLivePushMs = ts
                val cur = _snapshot.value
                _snapshot.value = cur.copy(
                    livePrices = cur.livePrices + pendingLivePrices.toMap(),
                    livePricesUpdatedMs = cur.livePricesUpdatedMs + pendingLiveTimes.toMap()
                )
            }
        }
        marketFeed.onClosedCandle = { _, _, _ ->
            if (_snapshot.value.isServiceRunning) networkWakeChannel.trySend(Unit)
        }
        scope.launch { marketFeed.connected.collect { ok -> _snapshot.value = _snapshot.value.copy(wsConnected = ok) } }
        scope.launch {
            prefs.configFlow.collect { cfg ->
                _configState.value = cfg
                ai.gemini.preferredModel = cfg.geminiModel
                control.activeGeminiModel = cfg.geminiModel
                if (uiMarketActive && !_snapshot.value.isServiceRunning) {
                    marketFeed.ensureWebSocketFor(cfg)
                }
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
        scope.launch { refreshMarketReadOnly() }
    }

    fun setUiVisible(visible: Boolean) {
        uiMarketActive = visible
        if (visible && !_snapshot.value.isServiceRunning) {
            marketFeed.ensureWebSocketFor(_configState.value)
        } else if (!visible && !_snapshot.value.isServiceRunning) {
            marketFeed.disconnect()
        }
    }

    suspend fun loadChartCandles(symbol: String, interval: String, limit: Int = 500): List<Candle> {
        val sym = symbol.uppercase()
        val cached = runCatching { localStore.loadLatestCachedCandles(sym, interval, limit) }.getOrDefault(emptyList())
        val fetched = runCatching {
            buildClient(_configState.value).fetchKlines(sym, interval, limit = limit.coerceAtMost(1000), dropForming = false)
        }.getOrNull()
        if (!fetched.isNullOrEmpty()) {
            runCatching { localStore.cacheCandles(sym, interval, fetched) }
            return (cached + fetched).associateBy { it.openTimeMs }.values.sortedBy { it.openTimeMs }.takeLast(limit.coerceAtLeast(1000))
        }
        return cached
    }

    suspend fun loadOlderChartCandles(symbol: String, interval: String, beforeMs: Long, limit: Int = 500): List<Candle> {
        val sym = symbol.uppercase()
        val cached = runCatching { localStore.loadCachedCandlesBefore(sym, interval, beforeMs, limit) }.getOrDefault(emptyList())
        if (cached.size >= limit / 2) return cached
        val fetched = runCatching {
            buildClient(_configState.value).fetchKlines(
                symbol = sym,
                interval = interval,
                limit = limit.coerceAtMost(1000),
                endTimeMs = beforeMs - 1L,
                dropForming = false
            )
        }.getOrNull().orEmpty()
        if (fetched.isNotEmpty()) {
            runCatching { localStore.cacheCandles(sym, interval, fetched) }
        }
        return (cached + fetched).associateBy { it.openTimeMs }.values.sortedBy { it.openTimeMs }
    }

    fun observeEquityForCurrentMode(): Flow<List<EquityPoint>> = combine(
        configState, localStore.observeEquity(BotMode.PAPER), localStore.observeEquity(BotMode.TESTNET), localStore.observeEquity(BotMode.LIVE)
    ) { cfg, p, t, l -> when (cfg.mode) { BotMode.PAPER -> p; BotMode.TESTNET -> t; BotMode.LIVE -> l } }
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun logEvent(level: LogLevel, tag: String, message: String, isTradeEvent: Boolean = false) {
        val event = LogEvent(timestampMs = System.currentTimeMillis(), level = level, tag = tag, message = message, isTradeEvent = isTradeEvent)
        scope.launch {
            localStore.appendLog(event)
            telegram.notifyEvent(level, "[$tag] $message", isTradeEvent)
        }
    }

    suspend fun syncTimeAndCheckNetwork(): Result<Pair<Long, Long>> = runCatching {
        val cfg = prefs.getConfig()
        val sync = BinanceFuturesClient(mode = cfg.mode, symbols = cfg.symbols, leverage = cfg.leverage).syncServerTime()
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
        runCatching {
            val (nextSnap, nextFilters) = refreshMarketReadOnlySnapshot(_snapshot.value, buildClient(cfg), cfg, marketFeed, filters)
            filters = nextFilters
            _snapshot.value = nextSnap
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
                val initialState = stateStore.load(cfg.mode, cfg.paperBalance)
                if (initialState.corruptedStateBackup != null) {
                    val msg = "Phát hiện file trạng thái hỏng (đã sao lưu: ${initialState.corruptedStateBackup}). Bot khởi động ở trạng thái HALT để bảo vệ vốn."
                    logEvent(LogLevel.CRITICAL, "BOOT", msg, true)
                    telegram.notifyEvent(LogLevel.CRITICAL, "[STATE] $msg", true)
                }
                val warnings = cfg.validateConstraints()
                warnings.forEach { logEvent(LogLevel.WARN, "CFG", it) }

                val (initOverview, initExPos) = fetchExchangeSyncData(restClient, cfg)
                val bootSyms = (cfg.symbols + initialState.slots.values.map { it.symbol } + initExPos.map { it.symbol }).distinct()
                filters = restClient.fetchExchangeFilters(bootSyms)

                val exchange = RuntimeMaintenanceHelper.buildExchangeClient(cfg, initialState.paperState, restClient, marketFeed) { _configState.value }
                exchange.setup()

                ai.refreshMemoryWeights()
                val eng = TradingEngine(
                    exchange = exchange,
                    filtersProvider = { filters },
                    configProvider = { _configState.value },
                    initialState = initialState,
                    onStateChanged = { s -> stateStore.save(s) },
                    onTradeClosed = { rec ->
                        lastTradeActivityMs = System.currentTimeMillis()
                        _snapshot.value = _snapshot.value.copy(diagnosticAlertVi = null, diagnosticFixLabelVi = null, diagnosticFixToken = null)
                        localStore.saveTrade(rec)
                        ai.onTradeClosed(rec)
                        control.recordClosedTradeForArena(rec)
                        if (telegram.isConfigured()) {
                            val liveCfgNow = _configState.value
                            val tradesForMode = runCatching {
                                localStore.loadClosedTrades(150).filter { it.mode == liveCfgNow.mode }
                            }.getOrDefault(emptyList())
                            val eqNow = runCatching { exchange.equityBalance().toDouble() }.getOrDefault(_snapshot.value.equity)
                            telegram.sendHtml(
                                TelegramCardFormatter.formatCloseCard(
                                    rec = rec,
                                    todayTrades = tradesForMode,
                                    equity = eqNow,
                                    leverage = liveCfgNow.leverage
                                )
                            )
                        }
                    },
                    onLog = { lvl, tag, msg, isTrade -> logEvent(lvl, tag, msg, isTrade) },
                    telemetryProvider = { sym -> marketFeed.telemetryFor(sym) },
                    atrPctProvider = { sym -> marketFeed.atrPctFor(sym) },
                    btcTrendProvider = { _snapshot.value.trendBySymbol["BTCUSDT"] },
                    entryAdvisor = { sym, side, strat, sigFrame, trFrame ->
                        RuntimeLoopHelper.routeEntryAdvisor(sym, side, strat, sigFrame, trFrame, _configState.value, ai, marketFeed, _snapshot.value.aiNewsGate, control)
                    },
                    strategyWeightProvider = { sym, strat -> ai.strategyWeightFor(sym, strat) },
                    orderflowProvider = { sym -> marketFeed.orderflowFor(sym) },
                    adxProvider = { sym -> _snapshot.value.analyzedBySymbol[sym]?.lastOrNull()?.adx },
                    ufrWarningProvider = { !_snapshot.value.ufrWarning.isNullOrBlank() },
                    equityHistoryProvider = { if (control.overlayPrefs.value.equityCurveTradingEnabled) recentEquityValues else emptyList() },
                    correlationMatrixProvider = { if (control.overlayPrefs.value.realCorrelationEnabled) correlationMatrix else emptyMap() },
                    chasingLimitProvider = { control.overlayPrefs.value.chasingLimitEnabled },
                    twapSlicesProvider = { control.overlayPrefs.value.twapSlices },
                    scaledExitProvider = { control.overlayPrefs.value.scaledExitEnabled },
                    onHaltAlert = { reason ->
                        scope.launch { telegram.notifyEvent(LogLevel.CRITICAL, "[HALT] $reason", true) }
                    },
                    onSignalAudit = { audit ->
                        synchronized(recentAudits) {
                            recentAudits.add(audit)
                            if (recentAudits.size > 500) recentAudits.removeAt(0)
                        }
                        if (!audit.taken) maintenance.recordSkip(audit.reason)
                        val tag = if (audit.taken) "SIGNAL_OK" else "SIGNAL_SKIP"
                        logEvent(LogLevel.INFO, tag, "${audit.symbol} ${audit.side?.id ?: "-"} [${audit.strategy?.shortCode ?: "-"}] (${audit.regime}): ${audit.reason}")
                    },
                    nextFundingTimeProvider = { sym -> marketFeed.nextFundingTimeMs(sym) },
                    betaMapProvider = { betaBySymbol },
                    regimeMemoryWeightProvider = { sym, strat, reg -> ai.strategyWeightFor(sym, strat, reg) },
                    onSlotOpened = { slot ->
                        lastTradeActivityMs = System.currentTimeMillis()
                        _snapshot.value = _snapshot.value.copy(diagnosticAlertVi = null, diagnosticFixLabelVi = null, diagnosticFixToken = null)
                        if (telegram.isConfigured()) {
                            telegram.sendHtml(
                                htmlText = TelegramCardFormatter.formatEntryCard(slot, _configState.value, System.currentTimeMillis()),
                                inlineButtons = TelegramCardFormatter.positionActionButtons(slot.key)
                            )
                        }
                    },
                    lastCandleProvider = { sym -> _snapshot.value.analyzedBySymbol[sym]?.lastOrNull() },
                    btcSignalFrameProvider = { _snapshot.value.analyzedBySymbol["BTCUSDT"] },
                    leaderRankProvider = { leaderRankBySymbol }
                )
                engine = eng
                activeClient = restClient
                lastTradeActivityMs = System.currentTimeMillis()
                anchorSubFeeStreak = 0
                rotatePastAnchors = false
                maintenance.markStarted()
                guardrails.start(restClient, cfg)
                marketFeed.resetBuffers()
                val (initAnalyzed, initTrend, initSnaps) = marketFeed.loadMarketSnapshots(restClient, cfg, forceRest = true)
                marketFeed.refreshTelemetryIfDue(restClient, cfg, force = true)
                marketFeed.ensureWebSocketFor(cfg)
                _snapshot.value = buildStartBootSnapshot(
                    _snapshot.value, eng.currentState(), sync.latencyMs, sync.offsetMs,
                    filters.size, initAnalyzed, initTrend, initSnaps, initOverview, initExPos
                ).copy(serviceStartedAtMs = System.currentTimeMillis(), fgsTimeoutWarned = false)
                maintenance.startPositionGuardLoop(eng, engineMutex) { st ->
                    val prev = _snapshot.value
                    _snapshot.value = prev.copy(engineState = st, status = computeRuntimeStatus(st, prev.pauseNewEntries, prev.isServiceRunning))
                }
                startTelegramCommandLoop()
                logEvent(
                    LogLevel.INFO,
                    "BOOT",
                    "${RuntimeLoopHelper.formatBootMessage(cfg)} | Equity: ${"%.2f".format(java.util.Locale.US, _snapshot.value.equity)} USDT | Cặp: ${cfg.symbols.joinToString(",")}",
                    isTradeEvent = true
                )
                runLoop(eng, exchange, restClient)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                val friendly = formatNetworkError(err)
                _snapshot.value = _snapshot.value.copy(lastSyncError = friendly)
                logEvent(LogLevel.CRITICAL, "BOOT", "Khởi động thất bại: $friendly")
            } finally {
                tgPollJob?.cancel()
                tgPollJob = null
                maintenance.stopGuard()
                activeClient = null
                if (!uiMarketActive) marketFeed.disconnect()
                _snapshot.value = _snapshot.value.copy(
                    isServiceRunning = false, pauseNewEntries = false, aiAutoPaused = false, wsConnected = if (uiMarketActive) marketFeed.connected.value else false,
                    serviceStartedAtMs = 0L, fgsTimeoutWarned = false,
                    status = computeRuntimeStatus(engine?.currentState() ?: _snapshot.value.engineState, false, false)
                )
            }
        }
    }

    private fun startTelegramCommandLoop() {
        tgPollJob?.cancel()
        tgPollJob = scope.launch {
            if (telegram.isConfigured()) telegram.registerBotCommands()
            while (isActive) {
                if (telegram.isConfigured()) {
                    telegram.pollCommands(
                        onCallback = { cbData -> handleTelegramCallback(cbData) },
                        onCommand = { cmd -> handleTelegramCommand(cmd) }
                    )
                }
                delay(12_000L)
            }
        }
    }

    private suspend fun handleTelegramCallback(cbData: String): String = when {
        cbData.startsWith("be:") -> {
            val key = cbData.removePrefix("be:")
            if (movePositionToBreakeven(key)) "🛡 Đã dời Stop Loss về hòa vốn cho <code>${TelegramCardFormatter.escapeHtml(key)}</code>."
            else "⚠️ Không thể dời BE cho <code>${TelegramCardFormatter.escapeHtml(key)}</code>."
        }
        cbData.startsWith("pt:") -> {
            val key = cbData.removePrefix("pt:")
            if (takePartialPosition(key, 0.5)) "✂️ Đã chốt 50% vị thế <code>${TelegramCardFormatter.escapeHtml(key)}</code>."
            else "⚠️ Không thể chốt 50% cho <code>${TelegramCardFormatter.escapeHtml(key)}</code>."
        }
        cbData.startsWith("cl:") -> {
            val key = cbData.removePrefix("cl:")
            val res = closePosition(key)
            if (res.isSuccess) "🚨 Đã gửi lệnh đóng <code>${TelegramCardFormatter.escapeHtml(key)}</code>."
            else "⚠️ Đóng <code>${TelegramCardFormatter.escapeHtml(key)}</code> lỗi: ${res.exceptionOrNull()?.message}"
        }
        cbData.startsWith("ta:") -> {
            val id = cbData.removePrefix("ta:")
            val existed = control.approvals.items.value.any { it.id == id }
            if (existed) {
                approvePendingCard(id)
                "✅ Đã duyệt và áp dụng đề xuất AI Auto-Tuner."
            } else {
                "ℹ️ Đề xuất đã hết hạn hoặc đã được xử lý trước đó."
            }
        }
        cbData.startsWith("tr:") -> {
            val id = cbData.removePrefix("tr:")
            control.approvals.dismiss(id)
            "❌ Đã giữ nguyên cấu hình hiện tại."
        }
        cbData.startsWith("df:") -> applyDiagnosticFix(cbData)
        else -> "Không nhận diện được thao tác."
    }

    private suspend fun handleTelegramCommand(cmd: String): String {
        val snap = _snapshot.value
        val cfg = _configState.value
        return when {
            cmd == "/status" -> {
                val trades = runCatching { localStore.observeTrades().first().filter { it.mode == cfg.mode } }.getOrDefault(emptyList())
                maintenance.formatStatusReport(
                    header = "📊 BotFT Trạng thái",
                    nowMs = System.currentTimeMillis(),
                    statusLabel = snap.status.name,
                    equity = snap.equity,
                    realizedBalance = snap.realizedBalance,
                    unrealizedPnl = snap.unrealizedPnl,
                    openSlots = snap.engineState.slots.values.toList(),
                    wsConnected = snap.wsConnected,
                    trades = trades,
                    startBalance = cfg.paperBalance.toDouble()
                )
            }
            cmd == "/positions" -> {
                val open = snap.engineState.slots.values.toList()
                if (open.isNotEmpty() && telegram.isConfigured()) {
                    val buttons = if (open.size == 1) {
                        TelegramCardFormatter.positionActionButtons(open.first().key)
                    } else {
                        TelegramCardFormatter.multiPositionActionButtons(open)
                    }
                    telegram.sendHtml(
                        TelegramCardFormatter.formatPositionsHtml(open),
                        inlineButtons = buttons
                    )
                    ""
                } else {
                    TelegramCardFormatter.formatPositionsHtml(open)
                }
            }
            cmd == "/pnl" -> {
                val trades = runCatching { localStore.observeTrades().first().filter { it.mode == cfg.mode } }.getOrDefault(emptyList())
                TelegramCardFormatter.formatPnlHtml(trades, cfg.paperBalance.toDouble())
            }
            cmd == "/skip" -> TelegramCardFormatter.formatSkipHtml(maintenance.currentSkipSummary())
            cmd == "/help" || cmd == "/start" -> TelegramCardFormatter.formatHelpHtml()
            cmd.startsWith("/preset") -> {
                val rawArg = cmd.removePrefix("/preset").trim().lowercase()
                val preset = resolvePresetAlias(rawArg)
                if (preset == null) {
                    "⚙️ Preset hỗ trợ: <code>smart_scalp_5m</code>, <code>smart_overnight</code>, <code>growth_runner</code>, <code>conservative</code>, <code>small_capital</code>, <code>anti_crowd</code>, <code>smart_money</code>, <code>btc_beta</code>"
                } else {
                    applyScenarioPreset(preset)
                    "✅ Đã chuyển sang preset <code>${preset.name}</code> (<code>${preset.id}</code>)"
                }
            }
            cmd == "/pause" -> {
                if (!snap.pauseNewEntries && snap.isServiceRunning) togglePauseNewEntries()
                "⏸ Đã tạm dừng mở lệnh mới (vẫn giữ SL/TP)."
            }
            cmd == "/resume" -> {
                if (snap.pauseNewEntries && snap.isServiceRunning) togglePauseNewEntries()
                "▶️ Đã mở lại tín hiệu vào lệnh."
            }
            cmd == "/closeall" -> emergencyCloseAll()
            else -> TelegramCardFormatter.formatHelpHtml()
        }
    }

    private fun resolvePresetAlias(rawArg: String): BotScenarioPreset? = when (rawArg) {
        "smart_scalp_5m", "smart_scalp", "scalp_5m", "hyper_scalp" -> BotScenarioPreset.HYPER_SCALP
        "smart_overnight", "overnight", "range_maker", "active_overnight" -> BotScenarioPreset.ACTIVE_OVERNIGHT
        "growth_runner", "growth", "runner" -> BotScenarioPreset.GROWTH_RUNNER
        "conservative", "safe" -> BotScenarioPreset.CONSERVATIVE
        "small_capital", "small" -> BotScenarioPreset.SMALL_CAPITAL
        "anti_crowd" -> BotScenarioPreset.ANTI_CROWD
        "smart_money" -> BotScenarioPreset.SMART_MONEY
        "btc_beta" -> BotScenarioPreset.BTC_BETA
        "quant_alpha", "alpha" -> BotScenarioPreset.QUANT_ALPHA
        else -> BotScenarioPreset.entries.firstOrNull {
            it.id.equals(rawArg, true) || it.name.equals(rawArg, true)
        }
    }

    suspend fun applyDiagnosticFix(fixToken: String): String = when (fixToken) {
        "df:sideway" -> {
            val cur = prefs.getConfig()
            val fullStrats = cur.activeStrategies + setOf(
                StrategyId.MEAN_REVERSION,
                StrategyId.VWAP_REVERSION,
                StrategyId.LIQUIDITY_SWEEP,
                StrategyId.SQUEEZE
            )
            prefs.saveConfig(cur.copy(activeStrategies = fullStrats, entryOrderType = EntryOrderType.LIMIT_MAKER, postOnlyMakerEnabled = true))
            _snapshot.value = _snapshot.value.copy(diagnosticAlertVi = null, diagnosticFixLabelVi = null, diagnosticFixToken = null)
            networkWakeChannel.trySend(Unit)
            "✅ Đã bật đầy đủ chiến lược Sideway + Maker Limit."
        }
        "df:overnight" -> {
            applyScenarioPreset(BotScenarioPreset.ACTIVE_OVERNIGHT)
            _snapshot.value = _snapshot.value.copy(diagnosticAlertVi = null, diagnosticFixLabelVi = null, diagnosticFixToken = null)
            "✅ Đã chuyển sang chế độ Đêm / Sideway (Maker)."
        }
        "df:scalp5m" -> {
            applyScenarioPreset(BotScenarioPreset.HYPER_SCALP)
            _snapshot.value = _snapshot.value.copy(diagnosticAlertVi = null, diagnosticFixLabelVi = null, diagnosticFixToken = null)
            "✅ Đã chuyển sang Smart Scalp 5m (Maker)."
        }
        "df:ignore" -> {
            _snapshot.value = _snapshot.value.copy(diagnosticAlertVi = null, diagnosticFixLabelVi = null, diagnosticFixToken = null)
            "Đã bỏ qua gợi ý."
        }
        else -> "Thao tác không hợp lệ."
    }

    private suspend fun runLoop(eng: TradingEngine, exchange: ExchangeClient, restClient: BinanceFuturesClient) {
        var lastEquityRecordMs = 0L
        while (scope.isActive && loopJob?.isActive == true) {
            try {
                val liveCfg = _configState.value
                marketFeed.ensureWebSocketFor(liveCfg)
                maintenance.refreshFiltersIfDue(restClient, liveCfg) { filters = filters + it }
                val equity = engineMutex.withLock { eng.account() }
                marketFeed.refreshTelemetryIfDue(restClient, liveCfg, force = false)
                guardrails.checkUfrIfDue(restClient, liveCfg)
                val brNow = ai.breakerStatus()
                if (liveCfg.aiAutoNewsGateEnabled && RuntimeLoopHelper.isAiAllowed(liveCfg, brNow.tripped)) {
                    ai.triggerAutoGateCheckIfDue(_snapshot.value.marketSnapshots)
                }
                val wsSilent = marketFeed.isWsSilent(System.currentTimeMillis())
                val (analyzedMap, trendMap, snaps) = marketFeed.loadMarketSnapshots(restClient, liveCfg, forceRest = wsSilent)
                leaderRankBySymbol = marketFeed.leaderRankBySymbol
                val displayAnalyzed = marketFeed.buildChartDisplayMap(analyzedMap, liveCfg.symbols)
                ai.recordSkipHints(snaps)
                snaps.forEach { maintenance.recordSkip(it.skipHint) }
                maintenance.markLoopAlive()
                RuntimeLoopHelper.processClosedCandles(liveCfg, analyzedMap, trendMap, snaps, marketFeed, _snapshot.value.pauseNewEntries, ::logEvent) { sym, sig, tr ->
                    eng.onCandleNonBlocking(sym, sig, tr, _snapshot.value.pauseNewEntries, engineMutex)
                }
                RuntimeLoopHelper.processIntrabarEntries(
                    liveCfg = liveCfg,
                    closedAnalyzedMap = analyzedMap,
                    displayAnalyzedMap = displayAnalyzed,
                    trendMap = trendMap,
                    marketFeed = marketFeed,
                    paused = _snapshot.value.pauseNewEntries,
                    nowMs = System.currentTimeMillis() + restClient.currentOffsetMs(),
                    onLog = ::logEvent
                ) { sym, sig, tr ->
                    eng.onCandleNonBlocking(sym, sig, tr, _snapshot.value.pauseNewEntries, engineMutex)
                }
                val (nextStreak, shouldRotate) = SmartSymbolScanner.evaluateAnchorSubFeeRotation(analyzedMap, liveCfg, anchorSubFeeStreak)
                if (shouldRotate && !rotatePastAnchors) {
                    logEvent(LogLevel.INFO, "SCAN", "BTC/ETH ATR < sàn phí 3 chu kỳ liên tiếp -> SmartScanner mở rộng sang Top 3 cặp ATR/Cost cao nhất", false)
                }
                anchorSubFeeStreak = nextStreak
                rotatePastAnchors = shouldRotate
                val st = eng.currentState()
                val (nextEqHist, nextCorr) = RuntimeLoopHelper.updateQuantTelemetry(
                    liveCfg, st, equity.toDouble(), snaps, analyzedMap, marketFeed, restClient, control, recentEquityValues
                )
                recentEquityValues = nextEqHist
                correlationMatrix = nextCorr
                betaBySymbol = com.nexo.binance.core.engine.InstitutionalRisk.computeBetaMap(
                    analyzedMap.mapValues { (_, series) -> series.map { it.candle } }
                )
                ai.runAutopilotCycle(
                    cfg = liveCfg, slots = st.slots, consecutiveLosses = st.consecutiveLosses,
                    analyzedMap = analyzedMap, snaps = snaps, newsGate = _snapshot.value.aiNewsGate,
                    restClient = restClient, localStore = localStore, marketFeed = marketFeed,
                    applyWatchAdvice = { adv ->
                        if (control.overlayPrefs.value.coPilotMode && adv.action != AiWatchAction.HOLD) {
                            control.approvals.enqueue(AiPendingApproval("w_${adv.slotKey}", AiApprovalSource.WATCH, "AI Đề xuất vị thế", adv.slotKey, adv.action.name, adv.reasonVi, adv.confidence, System.currentTimeMillis(), watchAdvice = adv))
                            false
                        } else engineMutex.withLock { eng.applyAiWatchAdvice(adv) }
                    },
                    onVerifiedTunerApply = { prop, nextCfg ->
                        if (control.overlayPrefs.value.coPilotMode) {
                            val cardId = "t_${prop.regimeLabel}_${System.currentTimeMillis() % 10000}"
                            control.approvals.enqueue(AiPendingApproval(cardId, AiApprovalSource.TUNER, "Đổi cấu hình ${prop.regimeLabel}", prop.targetInterval, prop.targetStrategies.joinToString { it.shortCode }, prop.reasonVi, 78, System.currentTimeMillis(), regimeProposal = prop))
                            if (telegram.isConfigured()) {
                                telegram.sendHtml(
                                    TelegramCardFormatter.formatTunerProposalCard(prop),
                                    inlineButtons = TelegramCardFormatter.tunerActionButtons(cardId)
                                )
                            }
                        } else {
                            prefs.saveConfig(nextCfg)
                            if (telegram.isConfigured()) {
                                telegram.sendHtml(TelegramCardFormatter.formatTunerProposalCard(prop) + "\n✅ Đã tự động áp dụng.")
                            }
                        }
                        _snapshot.value = _snapshot.value.copy(aiRegimeProposal = prop)
                    },
                    onTunerProposalOnly = { prop -> _snapshot.value = _snapshot.value.copy(aiRegimeProposal = prop) },
                    onSmartPicks = { picks ->
                        _snapshot.value = _snapshot.value.copy(smartScannerPicks = picks)
                        RuntimeLoopHelper.handleSmartScannerPicks(
                            picks = picks,
                            liveCfg = liveCfg,
                            lockedSymbols = st.slots.values.map { it.symbol }.toSet(),
                            restClient = restClient,
                            prefs = prefs,
                            onFiltersUpdated = { filters = filters + it },
                            onLog = ::logEvent,
                            pinnedSymbols = if (rotatePastAnchors) emptySet() else SmartSymbolScanner.PINNED_ANCHORS
                        )
                    },
                    loadRecentTrades = { localStore.observeTrades().first() },
                    onAutoAudit = { audit -> _snapshot.value = _snapshot.value.copy(aiPostTradeAudit = audit) },
                    biasCache = control.biasCache,
                    equityUsdt = equity.toDouble(),
                    extraFeedback = listOf(control.scorecard.buildPromptFeedbackSummary(), control.buildArenaSummary())
                        .filter { it.isNotBlank() }.joinToString("\n")
                )
                ai.checkTradeStarvationIfDue(
                    cfg = liveCfg,
                    snaps = snaps,
                    lastTradeActivityMs = lastTradeActivityMs,
                    openSlotsCount = st.slots.size,
                    skipSummary = maintenance.currentSkipSummary()
                )?.let { finding ->
                    _snapshot.value = _snapshot.value.copy(
                        diagnosticAlertVi = finding.diagnosisVi,
                        diagnosticFixLabelVi = finding.fixLabelVi,
                        diagnosticFixToken = finding.fixToken
                    )
                    if (telegram.isConfigured()) {
                        telegram.sendHtml(
                            TelegramCardFormatter.formatDiagnosticCard(finding.diagnosisVi, finding.skipBreakdown),
                            inlineButtons = TelegramCardFormatter.diagnosticActionButtons(finding.fixLabelVi, finding.fixToken)
                        )
                    }
                }

                val (overview, exPos) = fetchExchangeSyncData(restClient, liveCfg)
                val missingSyms = exPos.map { it.symbol }.filter { it !in filters }
                if (missingSyms.isNotEmpty()) filters = filters + restClient.fetchExchangeFilters(missingSyms)
                val (nextSnap, nextRecMs) = computeLoopSnapshotAndRecord(
                    _snapshot.value, st, exchange, equity, liveCfg, localStore, lastEquityRecordMs,
                    restClient, snaps, displayAnalyzed, trendMap, ai.quotaSummary(), overview, exPos
                )
                lastEquityRecordMs = nextRecMs
                val missingSlSyms = nextSnap.exchangePositions.filter { ex ->
                    nextSnap.protections.none { p -> p.symbol == ex.symbol && p.side == ex.side && p.type == "STOP_MARKET" }
                }.map { it.symbol }.distinct() + st.slots.values.filter { sl ->
                    nextSnap.protections.none { p -> p.symbol == sl.symbol && p.side == sl.side && p.type == "STOP_MARKET" }
                }.map { it.symbol }.distinct()
                val sampleSlPct = st.slots.values.firstOrNull()?.plan?.slPct?.takeIf { it > 0.0 }
                    ?: (liveCfg.activeProfile.slAtr * (snaps.firstOrNull()?.atrPct ?: 0.004)).coerceIn(liveCfg.minSlPct, liveCfg.maxSlPct)
                val effRisk = SizingUtils.effectiveRiskAfterCapsPct(equity, sampleSlPct, liveCfg)
                _snapshot.value = nextSnap.copy(
                    aiEffectiveModeLabel = RuntimeLoopHelper.effectiveModeLabel(liveCfg, brNow.tripped),
                    aiBreakerTripped = brNow.tripped,
                    aiBreakerReason = brNow.reason,
                    aiBreakerRemainingSec = if (brNow.authLocked) -1L else brNow.remainingSec,
                    aiDailyQuotaText = ai.dailyQuotaText(),
                    shadowStatsText = ai.shadowStatsText(),
                    effectiveRiskPct = effRisk,
                    missingSlSymbols = missingSlSyms.distinct(),
                    topSkipSummary = maintenance.currentSkipSummary(),
                    lossStreakRiskHalf = st.lossStreakRiskHalf
                )
                maintenance.sendReportsIfDue(
                    statusLabel = _snapshot.value.status.name,
                    equity = equity.toDouble(),
                    realizedBalance = _snapshot.value.realizedBalance,
                    unrealizedPnl = _snapshot.value.unrealizedPnl,
                    openSlots = st.slots.values.toList(),
                    wsConnected = _snapshot.value.wsConnected,
                    snapshots = snaps,
                    cfg = liveCfg,
                    tradesProvider = { localStore.observeTrades().first().filter { it.mode == liveCfg.mode } },
                    startBalance = liveCfg.paperBalance.toDouble()
                )
                val waitMs = (liveCfg.loopSeconds * 1000.0).toLong().coerceAtLeast(3_000L)
                do { /* drain stale wakes */ } while (networkWakeChannel.tryReceive().isSuccess)
                withTimeoutOrNull(waitMs) { networkWakeChannel.receive() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                if (!scope.isActive || loopJob?.isActive != true || err.cause is CancellationException) break
                val msg = formatNetworkError(err)
                if (maintenance.isPrecisionOrNotionalError(err.message)) {
                    maintenance.refreshFiltersIfDue(restClient, _configState.value, force = true) { filters = it }
                }
                logEvent(LogLevel.WARN, "LOOP", "Loop error; retry in 8s: $msg")
                _snapshot.value = _snapshot.value.copy(lastSyncError = msg)
                do { /* drain stale wakes */ } while (networkWakeChannel.tryReceive().isSuccess)
                withTimeoutOrNull(8_000L) { networkWakeChannel.receive() }
            }
        }
    }

    fun stopBot() {
        tgPollJob?.cancel()
        tgPollJob = null
        maintenance.stopGuard()
        control.stop()
        guardrails.stop()
        if (!uiMarketActive) marketFeed.disconnect()
        loopJob?.cancel()
        loopJob = null
        activeClient = null
        val st = engine?.currentState() ?: _snapshot.value.engineState
        logEvent(
            LogLevel.INFO,
            "BOOT",
            "BotFT đã dừng bởi người dùng | Equity: ${"%.2f".format(java.util.Locale.US, _snapshot.value.equity)} USDT | Vị thế mở: ${st.slots.size}",
            isTradeEvent = true
        )
        _snapshot.value = _snapshot.value.copy(
            isServiceRunning = false, pauseNewEntries = false, aiAutoPaused = false, wsConnected = false,
            status = computeRuntimeStatus(st, false, false)
        )
    }

    fun triggerNewsScanNow() { scope.launch { ai.refreshNewsGate(_snapshot.value.marketSnapshots, forceNewsRefresh = true, isAuto = false) } }
    fun triggerPositionWatchNow() {
        val eng = engine ?: return
        scope.launch { ai.watchPositionsIfDue(eng.currentState().slots, _snapshot.value.analyzedBySymbol, _snapshot.value.aiNewsGate) { adv -> engineMutex.withLock { eng.applyAiWatchAdvice(adv) } } }
    }
    fun approvePendingCard(id: String) {
        val card = control.approvals.pop(id) ?: return
        scope.launch {
            RuntimeMaintenanceHelper.resolveApprovalCard(card, engine, engineMutex, prefs, { if (!_snapshot.value.pauseNewEntries) togglePauseNewEntries() }, ::logEvent)
        }
    }

    fun resetAiBreaker() {
        ai.resetBreaker()
        _snapshot.value = _snapshot.value.copy(aiBreakerTripped = false, aiBreakerReason = "", aiBreakerRemainingSec = 0L)
    }

    suspend fun setIntelligenceMode(mode: BotIntelligenceMode) {
        prefs.saveConfig(prefs.getConfig().copy(intelligenceMode = mode))
        logEvent(LogLevel.INFO, "AI-GUARD", "Chuyển chế độ vận hành sang ${mode.labelVi}")
    }
    fun setAiOverlayMode(mode: AiOverlayMode) { scope.launch { prefs.saveAiOverlayMode(mode) } }
    fun setAiOverlayPosition(x: Float, y: Float) { scope.launch { prefs.saveAiOverlayPosition(x, y) } }

    fun onNetworkAvailable() {
        networkWakeChannel.trySend(Unit)
        scope.launch {
            val eng = engine; val client = activeClient
            if (_snapshot.value.isServiceRunning && eng != null && client != null) {
                marketFeed.triggerReconnectNow()
                maintenance.reconcileAfterNetworkRecovery(client, marketFeed, eng, engineMutex, _configState.value) { lat, off ->
                    _snapshot.value = _snapshot.value.copy(latencyMs = lat, timeOffsetMs = off, timeSynced = true)
                }
            } else if (_snapshot.value.lastSyncError != null) {
                refreshMarketReadOnly()
            }
        }
    }

    suspend fun resetPaperAccount(): Result<Unit> = runCatching {
        val cfg = prefs.getConfig()
        require(cfg.mode == BotMode.PAPER) { "Reset Paper is only available in PAPER mode" }
        engineMutex.withLock {
            if (_snapshot.value.isServiceRunning) stopBot()
            val fresh = resetPaperOffline(cfg, stateStore, localStore)
            engine = null
            _snapshot.value = _snapshot.value.copy(
                equity = cfg.paperBalance.toDouble(), realizedBalance = cfg.paperBalance.toDouble(), unrealizedPnl = 0.0,
                engineState = fresh, protections = emptyList(), status = BotRuntimeStatus.STOPPED
            )
            logEvent(LogLevel.WARN, "PAPER", "Paper account reset to ${cfg.paperBalance.toPlainString()} USDT")
        }
    }

    fun togglePauseNewEntries() {
        if (!_snapshot.value.isServiceRunning) return
        val next = !_snapshot.value.pauseNewEntries
        logEvent(if (next) LogLevel.WARN else LogLevel.INFO, "ENGINE", if (next) "New entries PAUSED (keeping open positions protected)" else "New entries RESUMED (allowing new trades)")
        _snapshot.value = _snapshot.value.copy(
            pauseNewEntries = next, aiAutoPaused = false,
            status = computeRuntimeStatus(engine?.currentState() ?: _snapshot.value.engineState, next, _snapshot.value.isServiceRunning)
        )
    }

    suspend fun closePosition(key: String): Result<Unit> = runCatching {
        engineMutex.withLock {
            engine?.closeSlot(key, "manual_close")
            engine?.currentState()?.let { _snapshot.value = _snapshot.value.copy(engineState = it) }
        }
        Unit
    }.onFailure { err ->
        if (err is CancellationException) throw err
        val friendly = formatNetworkError(err)
        _snapshot.value = _snapshot.value.copy(lastSyncError = friendly)
        logEvent(LogLevel.WARN, "TRADE", "Đóng vị thế $key thất bại: $friendly")
    }

    suspend fun movePositionToBreakeven(key: String): Boolean = runCatching {
        engineMutex.withLock {
            val ok = engine?.moveSlotToBreakeven(key) ?: false
            engine?.currentState()?.let { _snapshot.value = _snapshot.value.copy(engineState = it) }
            ok
        }
    }.getOrElse { err ->
        if (err is CancellationException) throw err
        logEvent(LogLevel.WARN, "TRADE", "Dời BE $key thất bại: ${formatNetworkError(err)}")
        false
    }

    suspend fun takePartialPosition(key: String, fraction: Double = 0.5): Boolean = runCatching {
        engineMutex.withLock {
            val ok = engine?.takePartialSlot(key, fraction) ?: false
            engine?.currentState()?.let { _snapshot.value = _snapshot.value.copy(engineState = it) }
            ok
        }
    }.getOrElse { err ->
        if (err is CancellationException) throw err
        logEvent(LogLevel.WARN, "TRADE", "Chốt 50% $key thất bại: ${formatNetworkError(err)}")
        false
    }

    suspend fun adoptExchangePosition(symbol: String, side: PositionSide): Result<Boolean> = runCatching {
        engineMutex.withLock {
            val eng = engine ?: return@runCatching false
            val client = activeClient ?: buildClient(prefs.getConfig())
            if (symbol !in filters) filters = filters + client.fetchExchangeFilters(listOf(symbol))
            val filter = filters[symbol] ?: return@runCatching false
            val adopted = eng.adoptExternalPosition(symbol, side, filter)
            if (adopted) {
                val st = eng.currentState()
                _snapshot.value = _snapshot.value.copy(engineState = st, status = computeRuntimeStatus(st, _snapshot.value.pauseNewEntries, _snapshot.value.isServiceRunning))
            }
            adopted
        }
    }.onFailure { err ->
        if (err is CancellationException) throw err
        val friendly = formatNetworkError(err)
        _snapshot.value = _snapshot.value.copy(lastSyncError = friendly)
        logEvent(LogLevel.WARN, "TRADE", "Nhận quản lý $symbol ${side.id} thất bại: $friendly")
    }

    suspend fun closeExchangePosition(symbol: String, side: PositionSide, qty: Double): Result<String> {
        val qtyBd = if (qty.isFinite() && qty > 0.0) BigDecimal.valueOf(qty) else BigDecimal.ZERO
        return try {
            engineMutex.withLock {
                val cfg = prefs.getConfig()
                val eng = engine
                val res = if (eng != null) {
                    val client = activeClient ?: buildClient(cfg)
                    if (symbol !in filters && cfg.mode != BotMode.PAPER) {
                        runCatching { client.fetchExchangeFilters(listOf(symbol)) }.getOrNull()?.let { fetched ->
                            if (fetched.isNotEmpty()) filters = filters + fetched
                        }
                    }
                    eng.closeExternalPosition(symbol, side, qtyBd).also {
                        val st = eng.currentState()
                        val updatedExPos = if (cfg.mode != BotMode.PAPER) {
                            runCatching {
                                com.nexo.binance.core.data.network.BinanceAccountReader.fetchExchangePositionSnapshots(client)
                            }.getOrNull() ?: _snapshot.value.exchangePositions
                        } else emptyList()
                        _snapshot.value = _snapshot.value.copy(
                            engineState = st,
                            exchangePositions = updatedExPos,
                            status = computeRuntimeStatus(st, _snapshot.value.pauseNewEntries, _snapshot.value.isServiceRunning)
                        )
                    }
                } else {
                    if (cfg.mode == BotMode.PAPER) {
                        Result.success("Chế độ Paper không có vị thế ngoài sàn để đóng.")
                    } else {
                        val client = buildClient(cfg)
                        closeExternalOffline(client, symbol, side, qtyBd, filters[symbol]).also { result ->
                            if (result.isSuccess) {
                                logEvent(LogLevel.WARN, "TRADE", result.getOrNull().orEmpty(), true)
                            }
                            refreshMarketReadOnly()
                        }
                    }
                }
                res.onFailure { err ->
                    val friendly = formatNetworkError(err)
                    _snapshot.value = _snapshot.value.copy(lastSyncError = friendly)
                    logEvent(LogLevel.WARN, "TRADE", "Đóng trên sàn $symbol ${side.id} thất bại: $friendly")
                }
                res
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            val friendly = formatNetworkError(err)
            _snapshot.value = _snapshot.value.copy(lastSyncError = friendly)
            logEvent(LogLevel.WARN, "TRADE", "Đóng trên sàn $symbol ${side.id} lỗi: $friendly")
            Result.failure(err)
        }
    }

    suspend fun emergencyCloseAll(): String = engineMutex.withLock {
        val eng = engine
        if (eng != null) {
            val summary = eng.closeAllEmergency()
            val st = eng.currentState()
            _snapshot.value = _snapshot.value.copy(
                engineState = st,
                status = computeRuntimeStatus(st, _snapshot.value.pauseNewEntries, _snapshot.value.isServiceRunning)
            )
            logEvent(LogLevel.CRITICAL, "EMERGENCY", summary, true)
            summary
        } else {
            val cfg = prefs.getConfig()
            val client = buildClient(cfg)
            runCatching { client.refreshPositionMode() }
            val livePos = com.nexo.binance.core.data.network.BinanceAccountReader.fetchExchangePositionSnapshots(client)
            val errors = mutableListOf<String>()
            var closed = 0
            for (pos in livePos) {
                runCatching {
                    closeExternalOffline(client, pos.symbol, pos.side, BigDecimal.valueOf(pos.qty), filters[pos.symbol]).getOrThrow()
                    closed++
                }.onFailure { err -> errors += "${pos.symbol} ${pos.side.id}: ${err.message}" }
            }
            val remaining = runCatching {
                com.nexo.binance.core.data.network.BinanceAccountReader.fetchExchangePositionSnapshots(client)
            }.getOrDefault(emptyList())
            refreshMarketReadOnly()
            val summary = when {
                livePos.isEmpty() -> "Không có vị thế mở để đóng."
                remaining.isEmpty() && errors.isEmpty() -> "Đã đóng sạch $closed vị thế (đã xác nhận flat)."
                else -> "Đóng $closed/${livePos.size} vị thế. Còn mở: ${remaining.size}. Lỗi: ${errors.joinToString("; ")}"
            }
            logEvent(if (remaining.isEmpty()) LogLevel.WARN else LogLevel.CRITICAL, "EMERGENCY", summary, true)
            summary
        }
    }
    suspend fun clearSafetyHalt() = engineMutex.withLock {
        val eng = engine
        if (eng != null) {
            eng.clearHalt(); val st = eng.currentState()
            _snapshot.value = _snapshot.value.copy(engineState = st, status = computeRuntimeStatus(st, _snapshot.value.pauseNewEntries, _snapshot.value.isServiceRunning))
        } else {
            val loaded = clearHaltOffline(prefs.getConfig(), stateStore)
            _snapshot.value = _snapshot.value.copy(engineState = loaded, status = BotRuntimeStatus.STOPPED)
            logEvent(LogLevel.WARN, "ENGINE", "Safety Halt cleared")
        }
    }
    suspend fun resetDailyBaseline() = engineMutex.withLock {
        val eng = engine
        if (eng != null) { eng.resetDailyBaseline(); _snapshot.value = _snapshot.value.copy(engineState = eng.currentState()) }
        else { _snapshot.value = _snapshot.value.copy(engineState = resetBaselineOffline(prefs.getConfig(), stateStore)); logEvent(LogLevel.WARN, "ENGINE", "Day/Peak baseline reset") }
    }

    suspend fun resetLossStreak(): Result<Unit> = runCatching {
        val cfg = prefs.getConfig()
        require(cfg.mode != BotMode.LIVE) { "Reset chuỗi thua chỉ hỗ trợ trên PAPER và TESTNET" }
        engineMutex.withLock {
            val eng = engine
            if (eng != null) {
                eng.resetLossStreakAndCooldowns()
                _snapshot.value = _snapshot.value.copy(engineState = eng.currentState())
            } else {
                _snapshot.value = _snapshot.value.copy(engineState = resetLossStreakOffline(cfg, stateStore))
                logEvent(LogLevel.WARN, "ENGINE", "Loss streak and cooldowns reset")
            }
        }
    }

    suspend fun refreshFilters(): Result<Int> = runCatching {
        val cfg = prefs.getConfig()
        filters = buildClient(cfg).fetchExchangeFilters(cfg.symbols)
        _snapshot.value = _snapshot.value.copy(cachedFiltersCount = filters.size)
        logEvent(LogLevel.INFO, "NET", "Exchange filters refreshed (${filters.size} symbols)")
        filters.size
    }
    suspend fun testBinanceApi(): Result<String> = buildClient(prefs.getConfig()).testConnection()

    suspend fun runBacktest(btConfig: BacktestConfig, onProgress: (Float, String) -> Unit): BacktestResult =
        runBacktestWithFunding(localStore, buildClient(prefs.getConfig()), btConfig, onProgress)
    suspend fun runUnifiedBacktest(btConfig: BacktestConfig, onProgress: (Float, String) -> Unit): Pair<BacktestResult, List<com.nexo.binance.core.model.SignalAuditRecord>> =
        runUnifiedBacktestWithFunding(localStore, buildClient(prefs.getConfig()), btConfig, onProgress)
    suspend fun runBacktestGridSearch(btConfig: BacktestConfig, onProgress: (Float, String) -> Unit): List<BacktestGridCandidate> =
        runGridSearchWithCache(localStore, btConfig, onProgress)
    suspend fun runBacktestBenchmark(
        type: com.nexo.binance.core.model.BacktestBenchmarkType,
        btConfig: BacktestConfig,
        onProgress: (Float, String) -> Unit
    ): List<com.nexo.binance.core.model.BacktestBenchmarkEntry> =
        runBatchBenchmarkWithFunding(localStore, buildClient(prefs.getConfig()), type, btConfig, onProgress)
    suspend fun applyCalibratedSlippage(rate: java.math.BigDecimal) {
        val cur = prefs.getConfig()
        prefs.saveConfig(cur.copy(slippageRate = rate))
        logEvent(LogLevel.INFO, "BT", "Cập nhật giả định trượt giá từ dữ liệu khớp thật: ${rate.multiply(java.math.BigDecimal(100)).stripTrailingZeros().toPlainString()}%")
    }
    suspend fun disableStrategy(strategy: StrategyId): Boolean {
        val cur = prefs.getConfig()
        if (strategy !in cur.activeStrategies || cur.activeStrategies.size <= 1) return false
        prefs.saveConfig(cur.copy(activeStrategies = cur.activeStrategies - strategy, activeScenarioPreset = null))
        logEvent(LogLevel.WARN, "RISK", "Đã tắt chiến lược ${strategy.displayLabel} theo báo cáo sàng lọc 95% CI")
        return true
    }
    fun summarizeExecutionFeedback(trades: List<ClosedTradeRecord>): com.nexo.binance.core.engine.ExecutionSlippageReport {
        val snap = _snapshot.value
        return com.nexo.binance.core.engine.ExecutionFeedback.summarize(trades, snap.makerFills, snap.makerAttempts)
    }
    private fun handleAiNewsGate(status: AiNewsGateStatus) {
        val snap = _snapshot.value
        control.biasCache.updateFromNewsGate(status, _configState.value.symbols)
        _snapshot.value = applyNewsGateTransition(snap, _configState.value, engine?.currentState() ?: snap.engineState, status) { l, t, m -> logEvent(l, t, m) }
    }
    suspend fun applyBacktestPreset(
        symbols: List<String>, interval: String, strategies: Set<StrategyId>, useMakerFee: Boolean,
        strictFilters: Boolean? = null, trendPullback: Boolean? = null, slAtrOverride: Double? = null, rrOverride: Double? = null,
        leverage: Int? = null, riskPerTrade: java.math.BigDecimal? = null, regimeRoutingEnabled: Boolean? = null
    ) {
        prefs.saveConfig(
            mergeBacktestPreset(
                prefs.getConfig(), symbols, interval, strategies, useMakerFee,
                strictFilters, trendPullback, slAtrOverride, rrOverride,
                leverage, riskPerTrade, regimeRoutingEnabled
            )
        )
        networkWakeChannel.trySend(Unit)
        logEvent(LogLevel.INFO, "BT", "Applied config [$interval | ${if (useMakerFee) "MAKER" else "TAKER"}]")
    }
    suspend fun auditTradesWithAi(trades: List<ClosedTradeRecord>): Result<AiPostTradeAudit> {
        val extra = listOf(control.scorecard.buildPromptFeedbackSummary(), control.buildArenaSummary())
            .filter { it.isNotBlank() }.joinToString("\n")
        return ai.auditTradesManual(
            trades = trades,
            cfg = prefs.getConfig(),
            equityUsdt = _snapshot.value.equity.takeIf { it > 0.0 },
            extraFeedback = extra
        ).onSuccess { audit ->
            _snapshot.value = _snapshot.value.copy(aiPostTradeAudit = audit, aiQuotaStatus = ai.quotaSummary())
        }
    }
    suspend fun applyPostTradeAuditAdvice(audit: AiPostTradeAudit) {
        prefs.saveConfig(mergePostTradeAuditConfig(prefs.getConfig(), audit))
        logEvent(LogLevel.INFO, "AI", "Applied Post-Trade Coach config [${audit.suggestedInterval ?: "same"}]")
    }
    suspend fun applyScenarioPreset(preset: BotScenarioPreset) {
        val current = prefs.getConfig()
        previousConfigBeforePreset.set(current)
        _hasPreviousPresetConfig.value = true
        prefs.saveConfig(mergeScenarioPreset(current, preset))
        networkWakeChannel.trySend(Unit)
        logEvent(LogLevel.INFO, "CFG", "Applied scenario preset: ${preset.name}")
    }
    suspend fun restorePreviousPresetConfig(): Boolean {
        val prev = previousConfigBeforePreset.getAndSet(null) ?: return false
        _hasPreviousPresetConfig.value = false
        prefs.saveConfig(prev)
        networkWakeChannel.trySend(Unit)
        logEvent(LogLevel.INFO, "CFG", "Restored configuration before preset")
        return true
    }
    suspend fun pinAiMemory(id: Long, pinned: Boolean) = ai.pinMemory(id, pinned)
    suspend fun deleteAiMemory(id: Long) = ai.deleteMemory(id)
    suspend fun consolidateAiMemories(): Int = ai.consolidateMemories()
    suspend fun clearAiMemories() {
        ai.clearMemories()
        control.biasCache.clear()
        control.scorecard.reset()
        prefs.saveScorecardJson("")
        prefs.saveAiLearningJson("")
        logEvent(LogLevel.INFO, "AI", "Đã xóa toàn bộ dữ liệu học của AI")
    }
    suspend fun getCachedCandleSummary(symbols: List<String>): Int = symbols.sumOf { localStore.cachedCandleCount(it, "1m") }
    fun estimatedRoundTripCost(cfg: BotConfig, strategy: StrategyId): Double =
        SizingUtils.effectiveRoundTripCost(cfg, strategy).toDouble()
    fun computeAnalytics(trades: List<ClosedTradeRecord>, startEquity: Double): TradeAnalytics = AnalyticsCalculator.compute(trades, startEquity)
    fun buildTradesCsv(trades: List<ClosedTradeRecord>): String = formatTradesCsv(trades)
    fun buildSignalAuditsCsv(): String {
        val copy = synchronized(recentAudits) { recentAudits.toList() }
        return com.nexo.binance.core.engine.ResearchJournal.exportSignalAuditCsv(copy)
    }
    fun buildLogsText(logs: List<LogEvent>): String = formatLogsText(logs)
    private fun buildClient(cfg: BotConfig) = BinanceFuturesClient(
        mode = cfg.mode,
        apiKey = vault.binanceApiKey,
        apiSecret = vault.binanceApiSecret,
        symbols = cfg.symbols,
        leverage = cfg.leverage,
        leverageProvider = { _configState.value.leverage },
        useDemoTestnet = cfg.useDemoTestnetEndpoint,
        onWarning = { msg -> logEvent(LogLevel.WARN, "EXCH", msg, isTradeEvent = true) }
    )
}

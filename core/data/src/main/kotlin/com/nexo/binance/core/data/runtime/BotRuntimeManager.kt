package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.data.local.AtomicStateStore
import com.nexo.binance.core.data.local.BotPreferencesStore
import com.nexo.binance.core.data.local.LocalBotStore
import com.nexo.binance.core.data.network.BinanceFuturesClient
import com.nexo.binance.core.data.network.CryptoNewsAggregator
import com.nexo.binance.core.data.network.GeminiRestClient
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
        onRealtimeEvent = { maintenance.wakeGuard() }
    )
    val ai = AiRuntimeCoordinator(scope, geminiClient, newsAggregator, localStore, ::handleAiNewsGate) { lvl, tag, msg ->
        logEvent(lvl, tag, msg)
    }
    val control = AiControlFacade(scope, prefs, vault, ::logEvent)
    val aiMemoriesFlow = localStore.observeAiMemories()
    private var recentEquityValues: List<Double> = emptyList()
    private var correlationMatrix: Map<String, Map<String, Double>> = emptyMap()
    private var loopJob: Job? = null
    private val networkWakeChannel = Channel<Unit>(Channel.CONFLATED)
    private var engine: TradingEngine? = null
    private var activeClient: BinanceFuturesClient? = null
    private var filters: Map<String, ExchangeFilter> = emptyMap()

    init {
        ai.gemini.personaRulesProvider = { control.buildPersonaRulesPrompt() }
        ai.gemini.fallbackJsonProvider = { s, p, m -> control.runFallbackJson(s, p, m) }
        scope.launch { marketFeed.connected.collect { ok -> _snapshot.value = _snapshot.value.copy(wsConnected = ok) } }
        scope.launch {
            prefs.configFlow.collect { cfg ->
                _configState.value = cfg
                ai.gemini.preferredModel = cfg.geminiModel
                control.activeGeminiModel = cfg.geminiModel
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
                    onTradeClosed = { rec -> localStore.saveTrade(rec); ai.onTradeClosed(rec); control.recordClosedTradeForArena(rec) },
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
                    scaledExitProvider = { control.overlayPrefs.value.scaledExitEnabled }
                )
                engine = eng
                activeClient = restClient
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
                logEvent(LogLevel.INFO, "BOOT", RuntimeLoopHelper.formatBootMessage(cfg))
                runLoop(eng, exchange, restClient)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                val friendly = formatNetworkError(err)
                _snapshot.value = _snapshot.value.copy(lastSyncError = friendly)
                logEvent(LogLevel.CRITICAL, "BOOT", "Khởi động thất bại: $friendly")
            } finally {
                maintenance.stopGuard()
                activeClient = null
                marketFeed.disconnect()
                _snapshot.value = _snapshot.value.copy(
                    isServiceRunning = false, pauseNewEntries = false, aiAutoPaused = false, wsConnected = false,
                    serviceStartedAtMs = 0L, fgsTimeoutWarned = false,
                    status = computeRuntimeStatus(engine?.currentState() ?: _snapshot.value.engineState, false, false)
                )
            }
        }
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
                val displayAnalyzed = marketFeed.buildChartDisplayMap(analyzedMap, liveCfg.symbols)
                ai.recordSkipHints(snaps)
                snaps.forEach { maintenance.recordSkip(it.skipHint) }
                maintenance.markLoopAlive()
                RuntimeLoopHelper.processClosedCandles(liveCfg, analyzedMap, trendMap, snaps, marketFeed, _snapshot.value.pauseNewEntries, ::logEvent) { sym, sig, tr ->
                    engineMutex.withLock { eng.onCandle(sym, sig, tr, _snapshot.value.pauseNewEntries) }
                }
                val st = eng.currentState()
                val (nextEqHist, nextCorr) = RuntimeLoopHelper.updateQuantTelemetry(
                    liveCfg, st, equity.toDouble(), snaps, analyzedMap, marketFeed, restClient, control, recentEquityValues
                )
                recentEquityValues = nextEqHist
                correlationMatrix = nextCorr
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
                            control.approvals.enqueue(AiPendingApproval("t_${prop.regimeLabel}", AiApprovalSource.TUNER, "Đổi cấu hình ${prop.regimeLabel}", prop.targetInterval, prop.targetStrategies.joinToString { it.shortCode }, prop.reasonVi, 78, System.currentTimeMillis(), regimeProposal = prop))
                        } else prefs.saveConfig(nextCfg)
                        _snapshot.value = _snapshot.value.copy(aiRegimeProposal = prop)
                    },
                    onTunerProposalOnly = { prop -> _snapshot.value = _snapshot.value.copy(aiRegimeProposal = prop) },
                    onSmartPicks = { picks ->
                        _snapshot.value = _snapshot.value.copy(smartScannerPicks = picks)
                        RuntimeLoopHelper.handleSmartScannerPicks(
                            picks, liveCfg, st.slots.isNotEmpty(), restClient, prefs,
                            onFiltersUpdated = { filters = filters + it }, onLog = ::logEvent
                        )
                    },
                    loadRecentTrades = { localStore.observeTrades().first() },
                    onAutoAudit = { audit -> _snapshot.value = _snapshot.value.copy(aiPostTradeAudit = audit) }
                )

                val (overview, exPos) = fetchExchangeSyncData(restClient, liveCfg)
                val missingSyms = exPos.map { it.symbol }.filter { it !in filters }
                if (missingSyms.isNotEmpty()) filters = filters + restClient.fetchExchangeFilters(missingSyms)
                val (nextSnap, nextRecMs) = computeLoopSnapshotAndRecord(
                    _snapshot.value, st, exchange, equity, liveCfg, localStore, lastEquityRecordMs,
                    restClient, snaps, displayAnalyzed, trendMap, ai.quotaSummary(), overview, exPos
                )
                lastEquityRecordMs = nextRecMs
                _snapshot.value = nextSnap.copy(
                    aiEffectiveModeLabel = RuntimeLoopHelper.effectiveModeLabel(liveCfg, brNow.tripped),
                    aiBreakerTripped = brNow.tripped,
                    aiBreakerReason = brNow.reason,
                    aiBreakerRemainingSec = if (brNow.authLocked) -1L else brNow.remainingSec,
                    aiDailyQuotaText = ai.dailyQuotaText(),
                    shadowStatsText = ai.shadowStatsText()
                )
                maintenance.sendReportsIfDue(_snapshot.value.status.name, equity.toDouble(), st.slots.size, _snapshot.value.wsConnected) {
                    computeAnalytics(localStore.observeTrades().first().filter { it.mode == liveCfg.mode }, liveCfg.paperBalance.toDouble())
                }
                delay((liveCfg.loopSeconds * 1000.0).toLong().coerceAtLeast(3_000L))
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
        maintenance.stopGuard()
        control.stop()
        guardrails.stop()
        marketFeed.disconnect()
        loopJob?.cancel()
        loopJob = null
        activeClient = null
        logEvent(LogLevel.INFO, "BOOT", "BotFT stopped by operator")
        val st = engine?.currentState() ?: _snapshot.value.engineState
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

    suspend fun closePosition(key: String) = engineMutex.withLock {
        engine?.closeSlot(key, "manual_close"); engine?.currentState()?.let { _snapshot.value = _snapshot.value.copy(engineState = it) }
    }
    suspend fun adoptExchangePosition(symbol: String, side: PositionSide) = engineMutex.withLock {
        val eng = engine ?: return@withLock
        val client = activeClient ?: buildClient(prefs.getConfig())
        if (symbol !in filters) filters = filters + client.fetchExchangeFilters(listOf(symbol))
        val filter = filters[symbol] ?: return@withLock
        if (eng.adoptExternalPosition(symbol, side, filter)) {
            val st = eng.currentState()
            _snapshot.value = _snapshot.value.copy(engineState = st, status = computeRuntimeStatus(st, _snapshot.value.pauseNewEntries, _snapshot.value.isServiceRunning))
        }
    }
    suspend fun closeExchangePosition(symbol: String, side: PositionSide, qty: Double) = engineMutex.withLock {
        val qtyBd = BigDecimal.valueOf(qty)
        val eng = engine
        if (eng != null) {
            eng.closeExternalPosition(symbol, side, qtyBd)
            val st = eng.currentState()
            _snapshot.value = _snapshot.value.copy(engineState = st, status = computeRuntimeStatus(st, _snapshot.value.pauseNewEntries, _snapshot.value.isServiceRunning))
        } else {
            closeExternalOffline(buildClient(prefs.getConfig()), symbol, side, qtyBd)
            refreshMarketReadOnly()
        }
    }
    suspend fun emergencyCloseAll() = engineMutex.withLock {
        val eng = engine
        if (eng != null) {
            eng.closeAllEmergency()
            val st = eng.currentState()
            _snapshot.value = _snapshot.value.copy(
                engineState = st,
                status = computeRuntimeStatus(st, _snapshot.value.pauseNewEntries, _snapshot.value.isServiceRunning)
            )
        } else {
            val cfg = prefs.getConfig()
            val client = buildClient(cfg)
            val livePos = com.nexo.binance.core.data.network.BinanceAccountReader.fetchExchangePositionSnapshots(client)
            for (pos in livePos) {
                runCatching { closeExternalOffline(client, pos.symbol, pos.side, BigDecimal.valueOf(pos.qty)) }
            }
            refreshMarketReadOnly()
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
    suspend fun runBacktestGridSearch(btConfig: BacktestConfig, onProgress: (Float, String) -> Unit): List<BacktestGridCandidate> =
        runGridSearchWithCache(localStore, btConfig, onProgress)
    private fun handleAiNewsGate(status: AiNewsGateStatus) {
        val snap = _snapshot.value
        control.biasCache.updateFromNewsGate(status, _configState.value.symbols)
        _snapshot.value = applyNewsGateTransition(snap, _configState.value, engine?.currentState() ?: snap.engineState, status) { l, t, m -> logEvent(l, t, m) }
    }
    suspend fun applyBacktestPreset(
        symbols: List<String>, interval: String, strategies: Set<StrategyId>, useMakerFee: Boolean,
        strictFilters: Boolean? = null, trendPullback: Boolean? = null, slAtrOverride: Double? = null, rrOverride: Double? = null
    ) {
        prefs.saveConfig(mergeBacktestPreset(prefs.getConfig(), symbols, interval, strategies, useMakerFee, strictFilters, trendPullback, slAtrOverride, rrOverride))
        logEvent(LogLevel.INFO, "BT", "Applied config [$interval | ${if (useMakerFee) "MAKER" else "TAKER"}]")
    }
    suspend fun auditTradesWithAi(trades: List<ClosedTradeRecord>): Result<AiPostTradeAudit> =
        ai.auditTradesManual(trades, prefs.getConfig()).onSuccess { audit ->
            _snapshot.value = _snapshot.value.copy(aiPostTradeAudit = audit, aiQuotaStatus = ai.quotaSummary())
        }
    suspend fun applyPostTradeAuditAdvice(audit: AiPostTradeAudit) {
        prefs.saveConfig(mergePostTradeAuditConfig(prefs.getConfig(), audit))
        logEvent(LogLevel.INFO, "AI", "Applied Post-Trade Coach config [${audit.suggestedInterval ?: "same"}]")
    }
    suspend fun applyScenarioPreset(preset: BotScenarioPreset) {
        prefs.saveConfig(mergeScenarioPreset(prefs.getConfig(), preset))
        logEvent(LogLevel.INFO, "CFG", "Applied scenario preset: ${preset.name}")
    }
    suspend fun pinAiMemory(id: Long, pinned: Boolean) = ai.pinMemory(id, pinned)
    suspend fun deleteAiMemory(id: Long) = ai.deleteMemory(id)
    suspend fun clearAiMemories() = ai.clearMemories()
    suspend fun getCachedCandleSummary(symbols: List<String>): Int = symbols.sumOf { localStore.cachedCandleCount(it, "1m") }
    fun computeAnalytics(trades: List<ClosedTradeRecord>, startEquity: Double): TradeAnalytics = AnalyticsCalculator.compute(trades, startEquity)
    fun buildTradesCsv(trades: List<ClosedTradeRecord>): String = formatTradesCsv(trades)
    fun buildLogsText(logs: List<LogEvent>): String = formatLogsText(logs)
    private fun buildClient(cfg: BotConfig) = BinanceFuturesClient(
        mode = cfg.mode,
        apiKey = vault.binanceApiKey,
        apiSecret = vault.binanceApiSecret,
        symbols = cfg.symbols,
        leverage = cfg.leverage,
        leverageProvider = { _configState.value.leverage }
    )
}

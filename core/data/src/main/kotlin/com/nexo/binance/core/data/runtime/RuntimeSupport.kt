package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.data.local.LocalBotStore
import com.nexo.binance.core.data.network.BinanceFuturesClient
import com.nexo.binance.core.engine.SizingUtils
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AiPostTradeAudit
import com.nexo.binance.core.model.AiRegimeProposal
import com.nexo.binance.core.model.AiRiskLevel
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.BotRuntimeStatus
import com.nexo.binance.core.model.BotScenarioPreset
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.EngineState
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.LogEvent
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.ProtectionOrder
import com.nexo.binance.core.model.SmartScanPick
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.SymbolMarketSnapshot
import com.nexo.binance.core.model.TrendCandle
import kotlinx.coroutines.delay
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

data class LiveRuntimeSnapshot(
    val isServiceRunning: Boolean = false,
    val pauseNewEntries: Boolean = false,
    val aiAutoPaused: Boolean = false,
    val aiNewsGate: AiNewsGateStatus? = null,
    val status: BotRuntimeStatus = BotRuntimeStatus.STOPPED,
    val equity: Double = 2000.0,
    val realizedBalance: Double = 2000.0,
    val unrealizedPnl: Double = 0.0,
    val latencyMs: Long = 0L,
    val timeOffsetMs: Long = 0L,
    val timeSynced: Boolean = false,
    val wsConnected: Boolean = false,
    val lastSyncError: String? = null,
    val engineState: EngineState = EngineState(),
    val marketSnapshots: List<SymbolMarketSnapshot> = emptyList(),
    val analyzedBySymbol: Map<String, List<AnalyzedCandle>> = emptyMap(),
    val trendBySymbol: Map<String, List<TrendCandle>> = emptyMap(),
    val protections: List<ProtectionOrder> = emptyList(),
    val cachedFiltersCount: Int = 0,
    val aiQuotaStatus: String = "",
    val aiRegimeProposal: AiRegimeProposal? = null,
    val aiPostTradeAudit: AiPostTradeAudit? = null,
    val smartScannerPicks: List<SmartScanPick> = emptyList(),
    val serviceStartedAtMs: Long = 0L,
    val fgsTimeoutWarned: Boolean = false,
    val aiEffectiveModeLabel: String = "BOT AI",
    val aiBreakerTripped: Boolean = false,
    val aiBreakerReason: String = "",
    val aiBreakerRemainingSec: Long = 0L,
    val aiDailyQuotaText: String = "",
    val makerFills: Int = 0,
    val makerAttempts: Int = 0,
    val ufrWarning: String? = null,
    val shadowStatsText: String = ""
)

internal fun formatNetworkError(err: Throwable): String {
    val raw = err.message ?: err::class.simpleName ?: "Network error"
    return if (raw.contains("HTTP 451")) {
        "Binance HTTP 451: Geo-restricted IP/region. Switch network/region or try on a supported device."
    } else {
        raw
    }
}

internal fun computeRuntimeStatus(state: EngineState, paused: Boolean, running: Boolean): BotRuntimeStatus = when {
    !state.haltReason.isNullOrBlank() -> BotRuntimeStatus.HALT
    !running -> BotRuntimeStatus.STOPPED
    paused -> BotRuntimeStatus.PAUSED
    System.currentTimeMillis() < state.cooldownUntilMs -> BotRuntimeStatus.COOLDOWN
    else -> BotRuntimeStatus.RUNNING
}

internal fun formatTradesCsv(trades: List<ClosedTradeRecord>): String = buildString {
    appendLine("id,mode,symbol,side,strategy,consensus,interval,fee_tier,sl_pct,tp_pct,qty,entry_price,exit_price,net_pnl,fee_usdt,open_ms,close_ms,exit_reason")
    for (t in trades) {
        appendLine("${t.id},${t.mode.id},${t.symbol},${t.side.id},${t.strategy.id},${t.consensusCount},${t.signalInterval},${t.feeTier},${t.slPct},${t.tpPct},${t.qty},${t.entryPrice},${t.exitPrice},${t.netPnl},${t.feeUsdt},${t.openTimeMs},${t.closeTimeMs},${t.exitReason}")
    }
}

internal fun formatLogsText(logs: List<LogEvent>): String = logs.joinToString("\n") {
    "[${it.timestampMs}] [${it.level.name}] [${it.tag}] ${it.message}"
}

internal fun formatScanSummary(snap: SymbolMarketSnapshot): String =
    snap.strategySignals.entries.joinToString(" ") { (id, side) ->
        val arrow = when (side) {
            com.nexo.binance.core.model.PositionSide.LONG -> "↑"
            com.nexo.binance.core.model.PositionSide.SHORT -> "↓"
            null -> "-"
        }
        "${id.shortCode}:$arrow"
    }

internal fun buildSkipHint(
    last: AnalyzedCandle,
    funding: Double?,
    spread: Double?,
    consensus: Int,
    cfg: BotConfig
): String {
    val profile = cfg.activeProfile
    if (cfg.requireConsensus && cfg.activeStrategies.size >= 2 && consensus == 1) {
        return "WAIT CONSENSUS"
    }
    if (consensus >= 1) return "SIGNAL READY"
    if (cfg.sessionFilterEnabled) {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        if (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) {
            return "WEEKEND SKIP"
        }
    }
    val minAtrForFee = SizingUtils.minAtrForFee(cfg)
    val minAtr = maxOf(cfg.minAtrPctBase * profile.atrScale, minAtrForFee)
    val atr = last.atrPct
    val adx = last.adx
    return when {
        atr != null && atr < minAtr ->
            "ATR ${String.format(Locale.US, "%.2f%%", atr * 100)} < ${String.format(Locale.US, "%.2f%%", minAtr * 100)}"
        adx != null && adx < profile.minAdx ->
            "ADX ${String.format(Locale.US, "%.1f", adx)} < ${String.format(Locale.US, "%.0f", profile.minAdx)}"
        spread != null && spread > cfg.maxSpreadPct ->
            "SPREAD ${String.format(Locale.US, "%.3f%%", spread * 100)}"
        funding != null && abs(funding) > cfg.maxFundingRateAbs ->
            "FUND ${String.format(Locale.US, "%.3f%%", funding * 100)}"
        else -> "WAIT CROSS"
    }
}

internal suspend fun loadCandlesForBacktest(
    localStore: LocalBotStore,
    btConfig: BacktestConfig,
    onProgress: (Float, String) -> Unit
): Map<String, List<Candle>> {
    val symbolsToLoad = if (btConfig.botConfig.btcMacroFilterEnabled && "BTCUSDT" !in btConfig.symbols) {
        btConfig.symbols + "BTCUSDT"
    } else {
        btConfig.symbols
    }
    val client = BinanceFuturesClient(mode = BotMode.PAPER, symbols = symbolsToLoad)
    val endMs = (System.currentTimeMillis() / 60_000L) * 60_000L
    val startMs = endMs - btConfig.days * 86_400_000L
    val map = mutableMapOf<String, List<Candle>>()

    symbolsToLoad.forEachIndexed { idx, sym ->
        val cached = localStore.loadCachedCandles(sym, "1m", startMs)
        val expectedMin = (btConfig.days * 1440 * 0.90).toInt()
        if (cached.size >= expectedMin) {
            onProgress(0.05f + 0.08f * (idx + 1) / symbolsToLoad.size, "Loaded $sym from local cache")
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
    return map
}

internal fun applyNewsGateTransition(
    snap: LiveRuntimeSnapshot,
    cfg: BotConfig,
    engineState: EngineState,
    status: AiNewsGateStatus,
    onLog: (LogLevel, String, String) -> Unit
): LiveRuntimeSnapshot {
    var pause = snap.pauseNewEntries
    var aiPaused = snap.aiAutoPaused
    if (cfg.aiAutoNewsGateEnabled && snap.isServiceRunning) {
        if (cfg.dangerMarketMode) {
            if (aiPaused) {
                pause = false
                aiPaused = false
            }
            val lvl = if (status.riskLevel == AiRiskLevel.HIGH) LogLevel.WARN else LogLevel.INFO
            onLog(lvl, "AI", "Danger Mode active: News Gate [${status.riskLevel.name}] stays open (${status.summaryVi})")
        } else if (status.riskLevel == AiRiskLevel.HIGH && status.pauseRecommended && !pause) {
            pause = true
            aiPaused = true
            onLog(LogLevel.WARN, "AI", "Auto-Paused new entries [HIGH]: ${status.summaryVi}")
        } else if (status.riskLevel == AiRiskLevel.NORMAL && !status.pauseRecommended && aiPaused) {
            pause = false
            aiPaused = false
            onLog(LogLevel.INFO, "AI", "Auto-Resumed entries [NORMAL]: ${status.summaryVi}")
        } else {
            val lvl = if (status.riskLevel == AiRiskLevel.ELEVATED) LogLevel.WARN else LogLevel.INFO
            onLog(lvl, "AI", "News Gate [${status.riskLevel.name} | ${status.sentiment.name} | ${status.sourceCount} src]: ${status.summaryVi}")
        }
    }
    return snap.copy(
        aiNewsGate = status,
        pauseNewEntries = pause,
        aiAutoPaused = aiPaused,
        status = computeRuntimeStatus(engineState, pause, snap.isServiceRunning)
    )
}

internal fun mergeBacktestPreset(
    cur: BotConfig,
    symbols: List<String>,
    interval: String,
    strategies: Set<StrategyId>,
    useMakerFee: Boolean,
    strictFilters: Boolean?,
    trendPullback: Boolean?,
    slAtrOverride: Double?,
    rrOverride: Double?
): BotConfig = cur.copy(
    symbols = symbols.ifEmpty { cur.symbols },
    signalInterval = interval,
    activeStrategies = strategies.ifEmpty { cur.activeStrategies },
    entryOrderType = if (useMakerFee) EntryOrderType.LIMIT_MAKER else EntryOrderType.MARKET,
    strictEntryFiltersEnabled = strictFilters ?: cur.strictEntryFiltersEnabled,
    trendPullbackEnabled = trendPullback ?: cur.trendPullbackEnabled,
    slAtrOverride = slAtrOverride ?: cur.slAtrOverride,
    rrOverride = rrOverride ?: cur.rrOverride
)

internal fun mergePostTradeAuditConfig(cur: BotConfig, audit: AiPostTradeAudit): BotConfig = cur.copy(
    signalInterval = audit.suggestedInterval ?: cur.signalInterval,
    activeStrategies = audit.suggestedStrategies?.takeIf { it.isNotEmpty() } ?: cur.activeStrategies,
    entryOrderType = audit.suggestedMaker?.let { if (it) EntryOrderType.LIMIT_MAKER else EntryOrderType.MARKET } ?: cur.entryOrderType
)

internal fun mergeScenarioPreset(cur: BotConfig, preset: BotScenarioPreset): BotConfig = when (preset) {
    BotScenarioPreset.CONSERVATIVE -> cur.copy(
        dangerMarketMode = false, signalInterval = "15m", leverage = 3,
        riskPerTrade = java.math.BigDecimal("0.0025"), maxOpenRiskPct = java.math.BigDecimal("0.015"),
        maxPortfolioMarginPct = java.math.BigDecimal("0.20"), maxMarginFraction = java.math.BigDecimal("0.20"),
        maxSameSidePositions = 2,
        activeStrategies = setOf(StrategyId.TREND, StrategyId.MOMENTUM, StrategyId.SQUEEZE, StrategyId.VWAP_REVERSION),
        entryOrderType = EntryOrderType.LIMIT_MAKER, postOnlyMakerEnabled = true, regimeRoutingEnabled = true,
        strictEntryFiltersEnabled = true, trendPullbackEnabled = true, requireConsensus = false,
        btcMacroFilterEnabled = true, sessionFilterEnabled = false, timeStopBars = 14,
        breakevenEnabled = true, partialTpEnabled = true, trailingStopEnabled = true, smartScannerEnabled = false,
        makerTpEnabled = true, orderflowFilterEnabled = true, rsFundingGuardEnabled = true,
        runnerModeEnabled = false, freeRollRiskEnabled = false,
        minAtrPctBase = 0.0005, maxAtrPctBase = 0.005, maxSlPct = 0.016, maxSpreadPct = 0.0008, maxFundingRateAbs = 0.0005
    )
    BotScenarioPreset.ACTIVE_OVERNIGHT -> cur.copy(
        dangerMarketMode = false, signalInterval = "15m", leverage = 3,
        riskPerTrade = java.math.BigDecimal("0.0035"), maxOpenRiskPct = java.math.BigDecimal("0.020"),
        maxPortfolioMarginPct = java.math.BigDecimal("0.30"), maxMarginFraction = java.math.BigDecimal("0.30"),
        maxSameSidePositions = 2,
        activeStrategies = setOf(
            StrategyId.TREND, StrategyId.MOMENTUM, StrategyId.MEAN_REVERSION,
            StrategyId.SQUEEZE, StrategyId.LIQUIDITY_SWEEP, StrategyId.VWAP_REVERSION
        ),
        entryOrderType = EntryOrderType.LIMIT_MAKER, postOnlyMakerEnabled = true, regimeRoutingEnabled = true,
        strictEntryFiltersEnabled = false, trendPullbackEnabled = true, requireConsensus = false,
        btcMacroFilterEnabled = false, sessionFilterEnabled = false, timeStopBars = 14,
        breakevenEnabled = true, partialTpEnabled = true, trailingStopEnabled = true, smartScannerEnabled = true,
        makerTpEnabled = true, orderflowFilterEnabled = true, rsFundingGuardEnabled = true,
        runnerModeEnabled = false, freeRollRiskEnabled = false,
        minAtrPctBase = 0.0005, maxAtrPctBase = 0.007, maxSlPct = 0.018, maxSpreadPct = 0.0012, maxFundingRateAbs = 0.0008
    )
    BotScenarioPreset.GROWTH_RUNNER -> cur.copy(
        dangerMarketMode = false, signalInterval = "15m", leverage = 3,
        riskPerTrade = java.math.BigDecimal("0.0035"), maxOpenRiskPct = java.math.BigDecimal("0.025"),
        maxPortfolioMarginPct = java.math.BigDecimal("0.30"), maxMarginFraction = java.math.BigDecimal("0.30"),
        maxSameSidePositions = 3,
        activeStrategies = setOf(StrategyId.TREND, StrategyId.MOMENTUM, StrategyId.SQUEEZE, StrategyId.LIQUIDITY_SWEEP),
        entryOrderType = EntryOrderType.LIMIT_MAKER, postOnlyMakerEnabled = true, regimeRoutingEnabled = true,
        strictEntryFiltersEnabled = true, trendPullbackEnabled = true, requireConsensus = false,
        btcMacroFilterEnabled = true, sessionFilterEnabled = false, timeStopBars = 16,
        breakevenEnabled = true, partialTpEnabled = true, trailingStopEnabled = true, smartScannerEnabled = true,
        makerTpEnabled = true, orderflowFilterEnabled = true, rsFundingGuardEnabled = true,
        runnerModeEnabled = true, freeRollRiskEnabled = true,
        minAtrPctBase = 0.0005, maxAtrPctBase = 0.008, maxSlPct = 0.018, maxSpreadPct = 0.0010, maxFundingRateAbs = 0.0006
    )
    BotScenarioPreset.DANGER_HUNTER -> cur.copy(
        dangerMarketMode = true, signalInterval = "5m", leverage = 3,
        riskPerTrade = java.math.BigDecimal("0.0030"), maxOpenRiskPct = java.math.BigDecimal("0.020"),
        maxPortfolioMarginPct = java.math.BigDecimal("0.25"), maxMarginFraction = java.math.BigDecimal("0.25"),
        maxSameSidePositions = 2,
        activeStrategies = setOf(
            StrategyId.VOLATILITY_SPIKE, StrategyId.LIQUIDITY_SWEEP,
            StrategyId.SQUEEZE, StrategyId.MOMENTUM, StrategyId.VWAP_REVERSION
        ),
        entryOrderType = EntryOrderType.LIMIT_MAKER, postOnlyMakerEnabled = true, regimeRoutingEnabled = true,
        strictEntryFiltersEnabled = false, trendPullbackEnabled = true, requireConsensus = false,
        btcMacroFilterEnabled = false, sessionFilterEnabled = false, timeStopBars = 12,
        breakevenEnabled = true, partialTpEnabled = true, trailingStopEnabled = true, smartScannerEnabled = true,
        makerTpEnabled = true, orderflowFilterEnabled = true, rsFundingGuardEnabled = true,
        runnerModeEnabled = false, freeRollRiskEnabled = false,
        minAtrPctBase = 0.0006, maxAtrPctBase = 0.018, maxSlPct = 0.025, maxSpreadPct = 0.0018, maxFundingRateAbs = 0.0012
    )
    BotScenarioPreset.SCALP_HIGH_WR -> cur.copy(
        dangerMarketMode = false, signalInterval = "5m", leverage = 3,
        riskPerTrade = java.math.BigDecimal("0.0045"), maxOpenRiskPct = java.math.BigDecimal("0.025"),
        maxPortfolioMarginPct = java.math.BigDecimal("0.30"), maxMarginFraction = java.math.BigDecimal("0.30"),
        maxDailyLossPct = java.math.BigDecimal("0.020"), maxDrawdownPct = java.math.BigDecimal("0.06"),
        maxSameSidePositions = 3, correlationPenalty = java.math.BigDecimal("0.7"),
        activeStrategies = setOf(
            StrategyId.TREND, StrategyId.MOMENTUM, StrategyId.SQUEEZE,
            StrategyId.MEAN_REVERSION, StrategyId.VWAP_REVERSION, StrategyId.LIQUIDITY_SWEEP
        ),
        entryOrderType = EntryOrderType.LIMIT_MAKER, postOnlyMakerEnabled = true, marketFallbackOnTimeoutEnabled = true,
        regimeRoutingEnabled = true, strictEntryFiltersEnabled = false, trendPullbackEnabled = true,
        requireConsensus = false, btcMacroFilterEnabled = false, sessionFilterEnabled = false, timeStopBars = 12,
        breakevenEnabled = true, breakevenR = 0.85, partialTpEnabled = true, partialTpR = 0.85,
        trailingStopEnabled = true, smartScannerEnabled = true, makerTpEnabled = true,
        orderflowFilterEnabled = true, rsFundingGuardEnabled = true, runnerModeEnabled = false, freeRollRiskEnabled = false,
        slAtrOverride = 1.9, rrOverride = 1.25,
        minAtrPctBase = 0.0004, maxAtrPctBase = 0.009, maxSlPct = 0.018, maxSpreadPct = 0.0010, maxFundingRateAbs = 0.0008
    )
}

internal fun buildLiveLoopSnapshot(
    prev: LiveRuntimeSnapshot,
    st: EngineState,
    eqDouble: Double,
    realized: Double,
    uPnl: Double,
    latencyMs: Long,
    offsetMs: Long,
    snaps: List<SymbolMarketSnapshot>,
    displayAnalyzed: Map<String, List<AnalyzedCandle>>,
    trendMap: Map<String, List<TrendCandle>>,
    allProts: List<ProtectionOrder>,
    quotaSummary: String
): LiveRuntimeSnapshot = prev.copy(
    isServiceRunning = true,
    status = computeRuntimeStatus(st, prev.pauseNewEntries, true),
    equity = eqDouble,
    realizedBalance = realized,
    unrealizedPnl = uPnl,
    latencyMs = latencyMs,
    timeOffsetMs = offsetMs,
    engineState = st,
    marketSnapshots = snaps,
    analyzedBySymbol = displayAnalyzed,
    trendBySymbol = trendMap,
    protections = allProts,
    aiQuotaStatus = quotaSummary,
    lastSyncError = null
)

internal suspend fun computeLoopSnapshotAndRecord(
    prev: LiveRuntimeSnapshot,
    st: EngineState,
    exchange: com.nexo.binance.core.engine.ExchangeClient,
    equity: java.math.BigDecimal,
    liveCfg: BotConfig,
    localStore: LocalBotStore,
    lastEquityRecordMs: Long,
    restClient: BinanceFuturesClient,
    snaps: List<SymbolMarketSnapshot>,
    displayAnalyzed: Map<String, List<AnalyzedCandle>>,
    trendMap: Map<String, List<TrendCandle>>,
    quotaSummary: String
): Pair<LiveRuntimeSnapshot, Long> {
    val allProts = st.slots.values.flatMap { s -> runCatching { exchange.protections(s.symbol, s.side) }.getOrDefault(emptyList()) }
    val realized = if (exchange is com.nexo.binance.core.engine.PaperExchange) {
        exchange.snapshot().realizedBalance.toDouble()
    } else {
        (equity - st.slots.values.fold(java.math.BigDecimal.ZERO) { acc, s -> acc + s.unrealizedPnl }).toDouble()
    }
    val uPnl = st.slots.values.sumOf { it.unrealizedPnl.toDouble() }
    val eqDouble = equity.toDouble()
    val peak = st.peakEquity.toDouble()
    val ddPct = if (peak > 0.0) -((peak - eqDouble) / peak) * 100.0 else 0.0
    val now = System.currentTimeMillis()
    val nextRecMs = if (now - lastEquityRecordMs >= 60_000L) {
        localStore.recordEquity(liveCfg.mode, now, eqDouble, ddPct)
        now
    } else {
        lastEquityRecordMs
    }
    val snap = buildLiveLoopSnapshot(
        prev, st, eqDouble, realized, uPnl, restClient.lastLatencyMs,
        restClient.currentOffsetMs(), snaps, displayAnalyzed, trendMap, allProts, quotaSummary
    )
    return snap to nextRecMs
}

internal fun buildStartBootSnapshot(
    prev: LiveRuntimeSnapshot,
    st: EngineState,
    latencyMs: Long,
    offsetMs: Long,
    filtersCount: Int,
    initAnalyzed: Map<String, List<AnalyzedCandle>>,
    initTrend: Map<String, List<TrendCandle>>,
    initSnaps: List<SymbolMarketSnapshot>
): LiveRuntimeSnapshot = prev.copy(
    isServiceRunning = true,
    pauseNewEntries = false,
    latencyMs = latencyMs,
    timeOffsetMs = offsetMs,
    timeSynced = true,
    cachedFiltersCount = filtersCount,
    analyzedBySymbol = initAnalyzed,
    trendBySymbol = initTrend,
    marketSnapshots = initSnaps,
    status = computeRuntimeStatus(st, false, true)
)

internal suspend fun clearHaltOffline(
    cfg: BotConfig,
    stateStore: com.nexo.binance.core.data.local.AtomicStateStore
): EngineState = stateStore.load(cfg.mode, cfg.paperBalance).copy(haltReason = null).also { stateStore.save(it) }

internal suspend fun resetBaselineOffline(
    cfg: BotConfig,
    stateStore: com.nexo.binance.core.data.local.AtomicStateStore
): EngineState {
    val loaded = stateStore.load(cfg.mode, cfg.paperBalance)
    val eq = loaded.paperState.realizedBalance
    return loaded.copy(dayStartEquity = eq, peakEquity = eq, tradesToday = 0).also { stateStore.save(it) }
}

internal suspend fun resetPaperOffline(
    cfg: BotConfig,
    stateStore: com.nexo.binance.core.data.local.AtomicStateStore,
    localStore: LocalBotStore
): EngineState {
    val fresh = EngineState(
        mode = BotMode.PAPER,
        dayStartEquity = cfg.paperBalance,
        peakEquity = cfg.paperBalance,
        paperState = com.nexo.binance.core.model.PaperStoreState(realizedBalance = cfg.paperBalance)
    )
    stateStore.save(fresh)
    localStore.clearModeData(BotMode.PAPER)
    return fresh
}

internal suspend fun runBacktestWithFunding(
    localStore: LocalBotStore,
    client: BinanceFuturesClient,
    btConfig: BacktestConfig,
    onProgress: (Float, String) -> Unit
): com.nexo.binance.core.model.BacktestResult {
    val candles = loadCandlesForBacktest(localStore, btConfig, onProgress)
    val endMs = System.currentTimeMillis()
    val startMs = endMs - btConfig.days * 86_400_000L
    val tel = com.nexo.binance.core.data.network.BinanceTelemetryClient(client)
    val fundingMap = btConfig.symbols.associateWith { sym -> tel.fetchFundingHistory(sym, startMs, endMs) }
    return com.nexo.binance.core.engine.BacktestEngine.run(btConfig, candles, fundingMap, onProgress)
}

internal suspend fun runGridSearchWithCache(
    localStore: LocalBotStore,
    btConfig: BacktestConfig,
    onProgress: (Float, String) -> Unit
): List<com.nexo.binance.core.model.BacktestGridCandidate> =
    com.nexo.binance.core.engine.BacktestEngine.runGridSearch(btConfig, loadCandlesForBacktest(localStore, btConfig, onProgress), onProgress)

internal fun buildPersonaRulesInstruction(
    persona: com.nexo.binance.core.model.AiPersona,
    customRules: List<com.nexo.binance.core.model.AiCustomRule>
): String {
    val enabled = customRules.filter { it.enabled && it.textVi.isNotBlank() }
    return buildString {
        append("[AI_PERSONA] ${persona.labelVi}: ${persona.instructionVi}")
        if (enabled.isNotEmpty()) {
            append("\n[USER_CUSTOM_RULES]")
            enabled.forEachIndexed { idx, r -> append("\n${idx + 1}. ${r.textVi}") }
        }
    }
}

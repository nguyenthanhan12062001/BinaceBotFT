package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.data.local.AtomicStateStore
import com.nexo.binance.core.data.local.LocalBotStore
import com.nexo.binance.core.data.network.BinanceFuturesClient
import com.nexo.binance.core.engine.ExchangeClient
import com.nexo.binance.core.engine.PaperExchange
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AiPostTradeAudit
import com.nexo.binance.core.model.AiRegimeProposal
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.BotRuntimeStatus
import com.nexo.binance.core.model.EngineState
import com.nexo.binance.core.model.ExchangeAccountOverview
import com.nexo.binance.core.model.ExchangePositionSnapshot
import com.nexo.binance.core.model.PaperStoreState
import com.nexo.binance.core.model.ProtectionOrder
import com.nexo.binance.core.model.SmartScanPick
import com.nexo.binance.core.model.SymbolMarketSnapshot
import com.nexo.binance.core.model.TrendCandle
import java.math.BigDecimal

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
    val exchangePositions: List<ExchangePositionSnapshot> = emptyList(),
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
    val shadowStatsText: String = "",
    val livePrices: Map<String, Double> = emptyMap(),
    val livePricesUpdatedMs: Map<String, Long> = emptyMap(),
    val effectiveRiskPct: Double = 0.0,
    val missingSlSymbols: List<String> = emptyList(),
    val topSkipSummary: String = "",
    val lossStreakRiskHalf: Boolean = false,
    val diagnosticAlertVi: String? = null,
    val diagnosticFixLabelVi: String? = null,
    val diagnosticFixToken: String? = null
)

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
    quotaSummary: String,
    exchangePositions: List<ExchangePositionSnapshot>
): LiveRuntimeSnapshot = prev.copy(
    isServiceRunning = true,
    status = computeRuntimeStatus(st, prev.pauseNewEntries, true),
    equity = eqDouble,
    realizedBalance = realized,
    unrealizedPnl = uPnl,
    latencyMs = latencyMs,
    timeOffsetMs = offsetMs,
    engineState = st,
    exchangePositions = exchangePositions,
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
    exchange: ExchangeClient,
    equity: BigDecimal,
    liveCfg: BotConfig,
    localStore: LocalBotStore,
    lastEquityRecordMs: Long,
    restClient: BinanceFuturesClient,
    snaps: List<SymbolMarketSnapshot>,
    displayAnalyzed: Map<String, List<AnalyzedCandle>>,
    trendMap: Map<String, List<TrendCandle>>,
    quotaSummary: String,
    accountOverview: ExchangeAccountOverview?,
    exchangePositions: List<ExchangePositionSnapshot>
): Pair<LiveRuntimeSnapshot, Long> {
    val allProts = (st.slots.values.map { it.symbol to it.side } + exchangePositions.map { it.symbol to it.side })
        .distinct()
        .flatMap { (sym, side) -> runCatching { exchange.protections(sym, side) }.getOrDefault(emptyList()) }
    val slotUpnl = st.slots.values.sumOf { it.unrealizedPnl.toDouble() }
    val eqDouble = accountOverview?.totalEquityUsdt ?: equity.toDouble()
    val uPnl: Double
    val realized: Double
    if (exchange is PaperExchange) {
        uPnl = slotUpnl
        realized = exchange.snapshot().realizedBalance.toDouble()
    } else {
        uPnl = accountOverview?.unrealizedPnlUsdt
            ?: exchangePositions.takeIf { it.isNotEmpty() }?.sumOf { it.unrealizedPnl }
            ?: slotUpnl
        realized = accountOverview?.walletBalanceUsdt ?: (eqDouble - uPnl)
    }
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
        restClient.currentOffsetMs(), snaps, displayAnalyzed, trendMap, allProts, quotaSummary, exchangePositions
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
    initSnaps: List<SymbolMarketSnapshot>,
    accountOverview: ExchangeAccountOverview? = null,
    exchangePositions: List<ExchangePositionSnapshot> = emptyList()
): LiveRuntimeSnapshot = prev.copy(
    isServiceRunning = true,
    pauseNewEntries = false,
    equity = accountOverview?.totalEquityUsdt ?: prev.equity,
    realizedBalance = accountOverview?.walletBalanceUsdt ?: prev.realizedBalance,
    unrealizedPnl = accountOverview?.unrealizedPnlUsdt ?: prev.unrealizedPnl,
    exchangePositions = exchangePositions,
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
    stateStore: AtomicStateStore
): EngineState = stateStore.load(cfg.mode, cfg.paperBalance).copy(haltReason = null).also { stateStore.save(it) }

internal suspend fun resetBaselineOffline(
    cfg: BotConfig,
    stateStore: AtomicStateStore
): EngineState {
    val loaded = stateStore.load(cfg.mode, cfg.paperBalance)
    return if (cfg.mode == BotMode.PAPER) {
        val eq = loaded.paperState.realizedBalance
        loaded.copy(
            dayStartEquity = eq,
            weekStartEquity = eq,
            peakEquity = eq,
            equityBaselineInitialized = true,
            tradesToday = 0
        ).also { stateStore.save(it) }
    } else {
        // P0-11: Never overwrite Testnet/Live baseline with default paperBalance (2000).
        // Marking uninitialized lets the first real exchange equity read set the true baseline.
        loaded.copy(
            equityBaselineInitialized = false,
            tradesToday = 0
        ).also { stateStore.save(it) }
    }
}

internal suspend fun resetLossStreakOffline(
    cfg: BotConfig,
    stateStore: AtomicStateStore
): EngineState = stateStore.load(cfg.mode, cfg.paperBalance).copy(
    consecutiveLosses = 0,
    cooldownUntilMs = 0L,
    symbolCooldowns = emptyMap(),
    strategyCooldowns = emptyMap(),
    lossStreakRiskHalf = false
).also { stateStore.save(it) }

internal suspend fun resetPaperOffline(
    cfg: BotConfig,
    stateStore: AtomicStateStore,
    localStore: LocalBotStore
): EngineState {
    val fresh = EngineState(
        mode = BotMode.PAPER,
        dayStartEquity = cfg.paperBalance,
        peakEquity = cfg.paperBalance,
        paperState = PaperStoreState(realizedBalance = cfg.paperBalance)
    )
    stateStore.save(fresh)
    localStore.clearModeData(BotMode.PAPER)
    return fresh
}

internal suspend fun fetchExchangeSyncData(
    client: BinanceFuturesClient,
    cfg: BotConfig
): Pair<ExchangeAccountOverview?, List<ExchangePositionSnapshot>> {
    if (cfg.mode == BotMode.PAPER || !client.hasCredentials()) return null to emptyList()
    val overview = com.nexo.binance.core.data.network.BinanceAccountReader.fetchAccountOverview(client)
    val exPos = com.nexo.binance.core.data.network.BinanceAccountReader.fetchExchangePositionSnapshots(client)
    return overview to exPos
}

internal suspend fun closeExternalOffline(
    client: BinanceFuturesClient,
    symbol: String,
    side: com.nexo.binance.core.model.PositionSide,
    qty: BigDecimal,
    cachedFilter: com.nexo.binance.core.model.ExchangeFilter? = null
): Result<String> {
    return try {
        if (!client.hasCredentials()) {
            return Result.failure(IllegalStateException("Chưa cấu hình API Key/Secret Binance"))
        }
        client.syncServerTime()
        runCatching { client.refreshPositionMode() }
        val liveMap = runCatching { client.positions() }.getOrNull()
        val liveQty = if (liveMap != null) liveMap[symbol to side]?.first else null
        if (liveMap != null && (liveQty == null || liveQty <= BigDecimal.ZERO)) {
            for (o in runCatching { client.protections(symbol, side) }.getOrDefault(emptyList())) {
                runCatching { client.cancelProtection(symbol, o.id) }
            }
            return Result.success("Vị thế $symbol ${side.id} đã đóng trên sàn.")
        }
        val filter = cachedFilter ?: runCatching { client.fetchExchangeFilters(listOf(symbol))[symbol] }.getOrNull()
        val rawQty = liveQty ?: qty
        val orderQty = if (filter != null && filter.stepSize > BigDecimal.ZERO) {
            com.nexo.binance.core.common.DecimalMath.roundStep(rawQty, filter.stepSize, java.math.RoundingMode.DOWN)
                .takeIf { it > BigDecimal.ZERO } ?: rawQty
        } else {
            rawQty
        }
        if (orderQty <= BigDecimal.ZERO) {
            return Result.failure(IllegalArgumentException("Khối lượng đóng $symbol ${side.id} không hợp lệ"))
        }
        val cid = "FVB7-EX-${System.currentTimeMillis() % 1000000}"
        try {
            client.market(symbol, side, orderQty, cid, close = true)
        } catch (rej: com.nexo.binance.core.engine.ExchangeException.Rejected) {
            if (rej.code == -4061) {
                runCatching { client.refreshPositionMode() }
                client.market(symbol, side, orderQty, "FVB7-EX-${(System.currentTimeMillis() + 1) % 1000000}", close = true)
            } else if (rej.code == -2022) {
                val stillOpen = runCatching { client.positions()[symbol to side] }.getOrNull()
                if (stillOpen != null) throw rej
            } else {
                throw rej
            }
        }
        for (o in runCatching { client.protections(symbol, side) }.getOrDefault(emptyList())) {
            runCatching { client.cancelProtection(symbol, o.id) }
        }
        Result.success("Đã đóng vị thế $symbol ${side.id} (${com.nexo.binance.core.common.DecimalMath.formatQty(orderQty)}) trên sàn.")
    } catch (ce: kotlinx.coroutines.CancellationException) {
        throw ce
    } catch (err: Exception) {
        Result.failure(err)
    }
}

internal suspend fun refreshMarketReadOnlySnapshot(
    prev: LiveRuntimeSnapshot,
    client: BinanceFuturesClient,
    cfg: BotConfig,
    marketFeed: MarketDataFeed,
    currentFilters: Map<String, com.nexo.binance.core.model.ExchangeFilter>
): Pair<LiveRuntimeSnapshot, Map<String, com.nexo.binance.core.model.ExchangeFilter>> {
    val sync = client.syncServerTime()
    val nextFilters = if (currentFilters.isEmpty()) client.fetchExchangeFilters(cfg.symbols) else currentFilters
    val (analyzedMap, trendMap, snaps) = marketFeed.loadMarketSnapshots(client, cfg)
    val (overview, exPos) = fetchExchangeSyncData(client, cfg)
    val nextSnap = prev.copy(
        equity = overview?.totalEquityUsdt ?: prev.equity,
        realizedBalance = overview?.walletBalanceUsdt ?: prev.realizedBalance,
        unrealizedPnl = overview?.unrealizedPnlUsdt ?: prev.unrealizedPnl,
        exchangePositions = exPos,
        latencyMs = sync.latencyMs,
        timeOffsetMs = sync.offsetMs,
        timeSynced = true,
        lastSyncError = null,
        analyzedBySymbol = analyzedMap,
        trendBySymbol = trendMap,
        marketSnapshots = snaps,
        cachedFiltersCount = nextFilters.size
    )
    return nextSnap to nextFilters
}


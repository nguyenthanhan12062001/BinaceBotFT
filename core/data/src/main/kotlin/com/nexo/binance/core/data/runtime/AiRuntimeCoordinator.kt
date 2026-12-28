package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.data.local.LocalBotStore
import com.nexo.binance.core.data.network.BinanceFuturesClient
import com.nexo.binance.core.data.network.CryptoNewsAggregator
import com.nexo.binance.core.data.network.GeminiRestClient
import com.nexo.binance.core.model.AiBacktestAdvice
import com.nexo.binance.core.model.AiChartAnalysis
import com.nexo.binance.core.model.AiEntryDecision
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AiPositionWatchAdvice
import com.nexo.binance.core.model.AiPostTradeAudit
import com.nexo.binance.core.model.AiRegimeProposal
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BacktestGridCandidate
import com.nexo.binance.core.model.BacktestResult
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.GeminiModelOption
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SmartScanPick
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.SymbolMarketSnapshot
import com.nexo.binance.core.model.TrendCandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates Gemini Free-Tier REST calls, multi-source news aggregation,
 * and automated 15-minute news risk polling off the core trading loop thread.
 */
class AiRuntimeCoordinator(
    private val scope: CoroutineScope,
    val gemini: GeminiRestClient,
    val newsAggregator: CryptoNewsAggregator,
    private val localStore: LocalBotStore,
    private val onNewsGateEvaluated: (AiNewsGateStatus) -> Unit,
    private val onLog: (LogLevel, String, String) -> Unit
) {
    private val lastGateCheckMs = AtomicLong(0L)
    private var gateJob: Job? = null
    private val memory = AiMemoryManager(localStore)
    private val autopilot = AiAutopilotCoordinator(gemini, localStore, memory, onLog)

    fun isGeminiConfigured(): Boolean = gemini.isConfigured()

    fun quotaSummary(): String = gemini.quota.statusSummary()

    suspend fun testGemini(): Result<String> = gemini.testConnection()

    suspend fun loadSupportedModels(): Result<List<GeminiModelOption>> = gemini.listSupportedModels()

    fun availableModels(): List<GeminiModelOption> = gemini.currentAvailableModels()

    fun hasLoadedLiveModels(): Boolean = gemini.hasLoadedLiveModels()

    fun triggerAutoGateCheckIfDue(snapshots: List<SymbolMarketSnapshot>) {
        if (!gemini.isConfigured()) return
        if (gateJob?.isActive == true) return
        val now = System.currentTimeMillis()
        val prev = lastGateCheckMs.get()
        if (now - prev < AUTO_POLL_INTERVAL_MS) return
        if (!lastGateCheckMs.compareAndSet(prev, now)) return

        gateJob = scope.launch {
            refreshNewsGate(snapshots, forceNewsRefresh = true)
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    onLog(LogLevel.WARN, "AI", "News Gate check skipped: ${err.message}")
                }
        }
    }

    suspend fun refreshNewsGate(
        snapshots: List<SymbolMarketSnapshot>,
        forceNewsRefresh: Boolean = true
    ): Result<AiNewsGateStatus> {
        val news = newsAggregator.fetchMultiSourceNews(forceRefresh = forceNewsRefresh)
        val memCtx = memory.buildMemoryContext()
        return gemini.evaluateNewsGate(news.headlines, news.activeSourceCount, snapshots, news.macroCount, memCtx)
            .onSuccess { status ->
                memory.recordMacroThesis(status)
                onNewsGateEvaluated(status)
            }
    }

    suspend fun analyzeChartWithNews(
        symbol: String,
        interval: String,
        candles: List<AnalyzedCandle>,
        slot: PositionSlot?,
        snapshot: SymbolMarketSnapshot?,
        forceNewsRefresh: Boolean = true
    ): Result<AiChartAnalysis> {
        val news = newsAggregator.fetchMultiSourceNews(forceRefresh = forceNewsRefresh)
        val trades = runCatching { localStore.loadClosedTrades(100) }.getOrDefault(emptyList())
        val memCtx = memory.buildMemoryContext(symbol = symbol, recentTrades = trades)
        return gemini.analyzeChartWithNews(
            symbol = symbol,
            interval = interval,
            candles = candles,
            slot = slot,
            snapshot = snapshot,
            headlines = news.headlines,
            sourceCount = news.activeSourceCount,
            macroCount = news.macroCount,
            memoryContext = memCtx
        )
    }

    suspend fun onTradeClosed(closed: ClosedTradeRecord) = autopilot.onTradeClosed(closed)
    suspend fun deleteMemory(id: Long) = localStore.deleteAiMemory(id)
    suspend fun clearMemories() = localStore.clearAiMemories()

    suspend fun buildBacktestFromPrompt(
        promptText: String,
        currentConfig: BotConfig,
        availableSymbols: List<String>
    ): Result<BacktestConfig> = gemini.parseBacktestGoal(promptText, currentConfig, availableSymbols)

    suspend fun reviewBacktest(
        result: BacktestResult?,
        gridCandidates: List<BacktestGridCandidate>
    ): Result<AiBacktestAdvice> = gemini.reviewBacktestAndGrid(result, gridCandidates)

    fun recordSkipHints(snaps: List<SymbolMarketSnapshot>) = autopilot.recordSkipHints(snaps)

    suspend fun evaluatePreEntry(
        symbol: String,
        side: PositionSide,
        strategy: StrategyId,
        signalFrame: List<AnalyzedCandle>,
        trendFrame: List<TrendCandle>?,
        newsStatus: AiNewsGateStatus?,
        fundingRate: Double?,
        spreadPct: Double?
    ): AiEntryDecision = autopilot.evaluatePreEntry(
        symbol, side, strategy, signalFrame, trendFrame, newsStatus, fundingRate, spreadPct
    )

    internal suspend fun watchPositionsIfDue(
        slots: Map<String, PositionSlot>,
        analyzedBySymbol: Map<String, List<AnalyzedCandle>>,
        newsStatus: AiNewsGateStatus?,
        applyAdvice: suspend (AiPositionWatchAdvice) -> Boolean
    ) = autopilot.watchPositionsIfDue(slots, analyzedBySymbol, newsStatus, applyAdvice)

    internal suspend fun runVerifiedAutoTunerIfDue(
        cfg: BotConfig,
        restClient: BinanceFuturesClient,
        localStore: LocalBotStore,
        newsStatus: AiNewsGateStatus?,
        snapshots: List<SymbolMarketSnapshot>,
        onVerifiedApply: suspend (AiRegimeProposal, BotConfig) -> Unit,
        onProposedOnly: (AiRegimeProposal) -> Unit
    ) = autopilot.runVerifiedAutoTunerIfDue(
        cfg, restClient, localStore, newsStatus, snapshots, onVerifiedApply, onProposedOnly
    )

    internal suspend fun maybeAutoAuditOnLossStreak(
        consecutiveLosses: Int,
        trades: List<ClosedTradeRecord>,
        cfg: BotConfig,
        onAudit: (AiPostTradeAudit) -> Unit
    ) = autopilot.maybeAutoAuditOnLossStreak(consecutiveLosses, trades, cfg, onAudit)

    suspend fun auditTradesManual(trades: List<ClosedTradeRecord>, cfg: BotConfig): Result<AiPostTradeAudit> =
        autopilot.auditTradesManual(trades, cfg)

    internal suspend fun scanSmartWatchlistIfDue(
        cfg: BotConfig,
        restClient: BinanceFuturesClient,
        marketFeed: MarketDataFeed,
        force: Boolean = false
    ): List<SmartScanPick>? = autopilot.scanSmartWatchlistIfDue(cfg, restClient, marketFeed, force)

    internal suspend fun runAutopilotCycle(
        cfg: BotConfig,
        slots: Map<String, PositionSlot>,
        consecutiveLosses: Int,
        analyzedMap: Map<String, List<AnalyzedCandle>>,
        snaps: List<SymbolMarketSnapshot>,
        newsGate: AiNewsGateStatus?,
        restClient: BinanceFuturesClient,
        localStore: LocalBotStore,
        marketFeed: MarketDataFeed,
        applyWatchAdvice: suspend (AiPositionWatchAdvice) -> Boolean,
        onVerifiedTunerApply: suspend (AiRegimeProposal, BotConfig) -> Unit,
        onTunerProposalOnly: (AiRegimeProposal) -> Unit,
        onSmartPicks: suspend (List<SmartScanPick>) -> Unit,
        loadRecentTrades: suspend () -> List<ClosedTradeRecord>,
        onAutoAudit: (AiPostTradeAudit) -> Unit
    ) = autopilot.runCycle(
        cfg, slots, consecutiveLosses, analyzedMap, snaps, newsGate, restClient, localStore,
        marketFeed, applyWatchAdvice, onVerifiedTunerApply, onTunerProposalOnly, onSmartPicks, loadRecentTrades, onAutoAudit
    )

    companion object {
        private const val AUTO_POLL_INTERVAL_MS = 15 * 60_000L
    }
}

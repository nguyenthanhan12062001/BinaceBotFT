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
import com.nexo.binance.core.data.network.AiBreakerStatus
import com.nexo.binance.core.model.AiActiveThought
import com.nexo.binance.core.model.AiThoughtTone
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.OrderflowSnapshot
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SmartScanPick
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.SymbolMarketSnapshot
import com.nexo.binance.core.model.TrendCandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    private val _activeThought = MutableStateFlow(AiActiveThought())
    val activeThought: StateFlow<AiActiveThought> = _activeThought.asStateFlow()
    private val _learningHealth = MutableStateFlow(AiLearningHealthSnapshot())
    val learningHealth: StateFlow<AiLearningHealthSnapshot> = _learningHealth.asStateFlow()
    private val memory = AiMemoryManager(localStore)
    private val autopilot = AiAutopilotCoordinator(gemini, localStore, memory, onLog, ::updateThought)

    fun setLearningPersistenceCallback(cb: (String) -> Unit) = autopilot.setLearningPersistenceCallback(cb)
    fun importLearningJson(raw: String) {
        autopilot.importLearningJson(raw)
        scope.launch { refreshLearningHealth() }
    }
    fun briefingWeight(): Double = autopilot.briefingWeight()
    suspend fun refreshLearningHealth() {
        _learningHealth.value = autopilot.buildHealthSnapshot()
    }
    suspend fun consolidateMemories(): Int {
        val count = autopilot.consolidateMemories()
        refreshLearningHealth()
        return count
    }
    suspend fun buildCopilotLearningContext(
        activeSymbol: String,
        scorecardFeedback: String,
        arenaSummary: String
    ): String = autopilot.buildCopilotLearningContext(activeSymbol, scorecardFeedback, arenaSummary)

    fun updateThought(isThinking: Boolean, tag: String, labelVi: String, tone: AiThoughtTone) {
        _activeThought.value = AiActiveThought(
            isThinking = isThinking,
            labelVi = labelVi,
            tag = tag,
            tone = tone,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    fun isGeminiConfigured(): Boolean = gemini.isConfigured()

    private val shadowTotal = java.util.concurrent.atomic.AtomicInteger(0)
    private val shadowBlocked = java.util.concurrent.atomic.AtomicInteger(0)

    fun quotaSummary(): String = gemini.quota.statusSummary()
    fun dailyQuotaText(): String = gemini.quota.dailySummary()
    fun breakerStatus(): AiBreakerStatus = gemini.quota.breakerStatus()
    fun resetBreaker() {
        gemini.quota.resetBreaker()
        onLog(LogLevel.INFO, "AI-GUARD", "Đã mở khóa Circuit Breaker AI thủ công")
    }
    fun shadowStatsText(): String {
        val tot = shadowTotal.get()
        return if (tot == 0) "" else "Shadow: $tot tín hiệu (${shadowBlocked.get()} bị AI chê)"
    }

    suspend fun testGemini(): Result<String> = gemini.testConnection()

    suspend fun loadSupportedModels(): Result<List<GeminiModelOption>> = gemini.listSupportedModels()

    fun availableModels(): List<GeminiModelOption> = gemini.currentAvailableModels()

    fun hasLoadedLiveModels(): Boolean = gemini.hasLoadedLiveModels()

    fun triggerAutoGateCheckIfDue(snapshots: List<SymbolMarketSnapshot>) {
        if (!gemini.isConfigured() || gemini.quota.isBreakerTripped()) return
        if (gateJob?.isActive == true) return
        val now = System.currentTimeMillis()
        val prev = lastGateCheckMs.get()
        if (now - prev < AUTO_POLL_INTERVAL_MS) return
        if (!lastGateCheckMs.compareAndSet(prev, now)) return

        gateJob = scope.launch {
            updateThought(true, "AI-NEWS", "Đang đọc tin tức & vĩ mô…", AiThoughtTone.THINKING)
            onLog(LogLevel.INFO, "AI-NEWS", "Đang kiểm tra tin tức & rủi ro vĩ mô (chu kỳ 4h)…")
            refreshNewsGate(snapshots, forceNewsRefresh = true, isAuto = true)
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    updateThought(false, "AI-NEWS", "Bỏ qua kiểm tra tin tức", AiThoughtTone.WARNING)
                    onLog(LogLevel.WARN, "AI-NEWS", "Bỏ qua kiểm tra tin tức: ${err.message}")
                }
        }
    }

    suspend fun refreshNewsGate(
        snapshots: List<SymbolMarketSnapshot>,
        forceNewsRefresh: Boolean = true,
        isAuto: Boolean = false
    ): Result<AiNewsGateStatus> {
        val news = newsAggregator.fetchMultiSourceNews(forceRefresh = forceNewsRefresh)
        val btcPx = snapshots.firstOrNull { it.symbol == "BTCUSDT" }?.price ?: 0.0
        memory.verifyMacroIfDue(btcPx)?.let { onLog(LogLevel.INFO, "AI-NEWS", "Kiểm chứng: $it") }
        val memCtx = memory.buildMemoryContext()
        return gemini.evaluateNewsGate(news.headlines, news.activeSourceCount, snapshots, news.macroCount, memCtx, isAuto = isAuto)
            .onSuccess { status ->
                memory.recordMacroThesis(status, btcPx)
                refreshLearningHealth()
                val tone = when {
                    status.pauseRecommended || status.riskLevel.name == "HIGH" -> AiThoughtTone.WARNING
                    else -> AiThoughtTone.POSITIVE
                }
                updateThought(false, "AI-NEWS", "Vĩ mô: ${status.sentiment.name} (${status.riskLevel.name})", tone)
                onLog(LogLevel.INFO, "AI-NEWS", "Đánh giá [${status.riskLevel.name} | ${status.sentiment.name} | ${status.sourceCount} nguồn]: ${status.summaryVi}")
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

    fun strategyWeightFor(symbol: String, strategy: StrategyId, regime: String = ""): Double =
        autopilot.strategyWeightFor(symbol, strategy, regime)
    suspend fun refreshMemoryWeights() {
        autopilot.refreshMemoryWeights()
        refreshLearningHealth()
    }
    suspend fun onTradeClosed(closed: ClosedTradeRecord) {
        autopilot.onTradeClosed(closed)
        refreshLearningHealth()
    }
    suspend fun pinMemory(id: Long, pinned: Boolean) {
        localStore.pinAiMemory(id, pinned)
        refreshLearningHealth()
    }
    suspend fun deleteMemory(id: Long) {
        localStore.deleteAiMemory(id)
        refreshLearningHealth()
    }
    suspend fun clearMemories() {
        localStore.clearAiMemories()
        autopilot.clearCaches()
        com.nexo.binance.core.engine.QuantAlphaEngine.globalBandit.reset()
        refreshLearningHealth()
    }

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
        spreadPct: Double?,
        orderflow: OrderflowSnapshot? = null,
        failOpen: Boolean = true,
        cfg: BotConfig = BotConfig(),
        scorecardFeedback: String = "",
        briefingBias: com.nexo.binance.core.model.AiMarketBias = com.nexo.binance.core.model.AiMarketBias.NEUTRAL,
        briefingRiskMult: Double = 1.0
    ): AiEntryDecision = autopilot.evaluatePreEntry(
        symbol, side, strategy, signalFrame, trendFrame, newsStatus, fundingRate, spreadPct, orderflow, failOpen, cfg, scorecardFeedback, briefingBias, briefingRiskMult
    ).also { scope.launch { refreshLearningHealth() } }

    fun evaluateShadowEntryAsync(
        symbol: String,
        side: PositionSide,
        strategy: StrategyId,
        signalFrame: List<AnalyzedCandle>,
        trendFrame: List<TrendCandle>?,
        newsStatus: AiNewsGateStatus?,
        fundingRate: Double?,
        spreadPct: Double?,
        orderflow: OrderflowSnapshot?
    ) {
        if (!gemini.isConfigured() || gemini.quota.isBreakerTripped()) return
        scope.launch {
            val dec = autopilot.evaluatePreEntry(
                symbol, side, strategy, signalFrame, trendFrame, newsStatus, fundingRate, spreadPct, orderflow
            )
            shadowTotal.incrementAndGet()
            if (!dec.allow) shadowBlocked.incrementAndGet()
            updateThought(false, "AI-SHADOW", "Shadow ${symbol}: ${if (dec.allow) "DUYỆT" else "CHẶN"} (${dec.confidence}%)", AiThoughtTone.SHADOW)
            onLog(
                LogLevel.INFO,
                "AI-SHADOW",
                "Chấm ngầm $symbol ${side.id} [${strategy.shortCode}]: nếu AI cầm sẽ ${if (dec.allow) "CHO PHÉP (${dec.riskScale}x)" else "CHẶN"} (${dec.confidence}%) — ${dec.reasonVi}"
            )
        }
    }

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
    ) = autopilot.maybeAutoAuditOnLossStreakOrPeriodic(consecutiveLosses, trades, cfg, onAudit)

    suspend fun auditTradesManual(
        trades: List<ClosedTradeRecord>,
        cfg: BotConfig,
        equityUsdt: Double? = null,
        extraFeedback: String = ""
    ): Result<AiPostTradeAudit> = autopilot.auditTradesManual(trades, cfg, equityUsdt, extraFeedback).also {
        refreshLearningHealth()
    }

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
        onAutoAudit: (AiPostTradeAudit) -> Unit,
        biasCache: AiContextBiasCache? = null,
        equityUsdt: Double? = null,
        extraFeedback: String = ""
    ) = autopilot.runCycle(
        cfg, slots, consecutiveLosses, analyzedMap, snaps, newsGate, restClient, localStore,
        marketFeed, applyWatchAdvice, onVerifiedTunerApply, onTunerProposalOnly, onSmartPicks,
        loadRecentTrades, onAutoAudit, biasCache, equityUsdt, extraFeedback
    ).also { refreshLearningHealth() }

    internal suspend fun checkTradeStarvationIfDue(
        cfg: BotConfig,
        snaps: List<SymbolMarketSnapshot>,
        lastTradeActivityMs: Long,
        openSlotsCount: Int,
        skipSummary: String
    ): AiDiagnosticFinding? = autopilot.checkTradeStarvationIfDue(cfg, snaps, lastTradeActivityMs, openSlotsCount, skipSummary)

    companion object {
        // News/macro is checked a few times per day (every 4h ≈ 6 calls/day) to preserve Gemini Free-Tier quota.
        private const val AUTO_POLL_INTERVAL_MS = 4L * 60 * 60_000L
    }
}

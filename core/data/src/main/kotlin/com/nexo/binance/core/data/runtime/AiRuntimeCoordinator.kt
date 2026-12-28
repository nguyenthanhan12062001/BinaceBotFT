package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.data.network.CryptoNewsAggregator
import com.nexo.binance.core.data.network.GeminiRestClient
import com.nexo.binance.core.model.AiBacktestAdvice
import com.nexo.binance.core.model.AiChartAnalysis
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BacktestGridCandidate
import com.nexo.binance.core.model.BacktestResult
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.GeminiModelOption
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SymbolMarketSnapshot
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
    private val onNewsGateEvaluated: (AiNewsGateStatus) -> Unit,
    private val onLog: (LogLevel, String, String) -> Unit
) {
    private val lastGateCheckMs = AtomicLong(0L)
    private var gateJob: Job? = null

    fun isGeminiConfigured(): Boolean = gemini.isConfigured()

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
        return gemini.evaluateNewsGate(news.headlines, news.activeSourceCount, snapshots)
            .onSuccess { status -> onNewsGateEvaluated(status) }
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
        return gemini.analyzeChartWithNews(
            symbol = symbol,
            interval = interval,
            candles = candles,
            slot = slot,
            snapshot = snapshot,
            headlines = news.headlines,
            sourceCount = news.activeSourceCount
        )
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

    companion object {
        private const val AUTO_POLL_INTERVAL_MS = 15 * 60_000L
    }
}

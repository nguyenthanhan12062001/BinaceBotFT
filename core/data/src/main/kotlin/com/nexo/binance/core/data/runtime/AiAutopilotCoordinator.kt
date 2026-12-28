package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.common.Indicators
import com.nexo.binance.core.data.local.LocalBotStore
import com.nexo.binance.core.data.network.BinanceFuturesClient
import com.nexo.binance.core.data.network.GeminiRestClient
import com.nexo.binance.core.engine.BacktestEngine
import com.nexo.binance.core.engine.SmartSymbolScanner
import com.nexo.binance.core.model.AiEntryDecision
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AiPositionWatchAdvice
import com.nexo.binance.core.model.AiPostTradeAudit
import com.nexo.binance.core.model.AiRegimeProposal
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BacktestMode
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SmartScanPick
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.SymbolMarketSnapshot
import com.nexo.binance.core.model.TrendCandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates the 4 autonomous AI loops (Pre-Entry Filter, Position Watcher,
 * Verified Regime Auto-Tuner, Post-Trade Coach) and Smart Symbol Scanner.
 */
internal class AiAutopilotCoordinator(
    private val gemini: GeminiRestClient,
    private val onLog: (LogLevel, String, String) -> Unit
) {
    private val lastWatchMs = AtomicLong(0L)
    private val lastTunerMs = AtomicLong(0L)
    private val lastSmartScanMs = AtomicLong(0L)
    private var lastAutoAuditTradeId: String? = null
    private val recentSkipHints = ArrayDeque<String>()

    fun recordSkipHints(snaps: List<SymbolMarketSnapshot>) {
        for (s in snaps) {
            if (s.skipHint.isNotBlank() && s.skipHint != "SIGNAL READY") {
                recentSkipHints.addLast("${s.symbol}:${s.skipHint}")
                while (recentSkipHints.size > 20) recentSkipHints.removeFirst()
            }
        }
    }

    suspend fun evaluatePreEntry(
        symbol: String,
        side: PositionSide,
        strategy: StrategyId,
        signalFrame: List<AnalyzedCandle>,
        trendFrame: List<TrendCandle>?,
        newsStatus: AiNewsGateStatus?,
        fundingRate: Double?,
        spreadPct: Double?
    ): AiEntryDecision {
        if (!gemini.isConfigured()) {
            return AiEntryDecision(allow = true, riskScale = 1.0, confidence = 50, reasonVi = "No Gemini key")
        }
        val res = withTimeoutOrNull(3_500L) {
            gemini.evaluatePreEntry(symbol, side, strategy, signalFrame, trendFrame, newsStatus, fundingRate, spreadPct)
        }
        return res?.getOrNull() ?: AiEntryDecision(allow = true, riskScale = 1.0, confidence = 50, reasonVi = "Fail-open")
    }

    suspend fun watchPositionsIfDue(
        slots: Map<String, PositionSlot>,
        analyzedBySymbol: Map<String, List<AnalyzedCandle>>,
        newsStatus: AiNewsGateStatus?,
        applyAdvice: suspend (AiPositionWatchAdvice) -> Boolean
    ) {
        if (!gemini.isConfigured() || slots.isEmpty()) return
        val now = System.currentTimeMillis()
        val prev = lastWatchMs.get()
        if (now - prev < WATCHER_INTERVAL_MS) return
        if (!lastWatchMs.compareAndSet(prev, now)) return

        gemini.watchOpenPositions(slots, analyzedBySymbol, newsStatus)
            .onSuccess { advices ->
                for (adv in advices) {
                    applyAdvice(adv)
                }
            }
            .onFailure { err ->
                if (err is CancellationException) throw err
                onLog(LogLevel.WARN, "AI", "Watcher skipped: ${err.message}")
            }
    }

    suspend fun runVerifiedAutoTunerIfDue(
        cfg: BotConfig,
        restClient: BinanceFuturesClient,
        localStore: LocalBotStore,
        newsStatus: AiNewsGateStatus?,
        snapshots: List<SymbolMarketSnapshot>,
        onVerifiedApply: suspend (AiRegimeProposal, BotConfig) -> Unit,
        onProposedOnly: (AiRegimeProposal) -> Unit
    ) {
        if (!gemini.isConfigured() || snapshots.isEmpty()) return
        val now = System.currentTimeMillis()
        val prev = lastTunerMs.get()
        if (now - prev < TUNER_INTERVAL_MS) return
        if (!lastTunerMs.compareAndSet(prev, now)) return

        val proposalRes = gemini.proposeRegimeAdaptation(cfg, snapshots, newsStatus, recentSkipHints.toList())
        val rawProposal = proposalRes.getOrElse { err ->
            if (err is CancellationException) throw err
            onLog(LogLevel.WARN, "AI", "Auto-Tuner skipped: ${err.message}")
            return
        }

        val unchanged = rawProposal.targetInterval == cfg.signalInterval &&
            rawProposal.targetStrategies == cfg.activeStrategies &&
            rawProposal.useMakerFee == (cfg.entryOrderType == EntryOrderType.LIMIT_MAKER)
        if (unchanged) {
            onProposedOnly(rawProposal.copy(applied = true, reasonVi = "${rawProposal.reasonVi} (Giữ nguyên cấu hình hiện tại)"))
            return
        }

        val candidateBotCfg = cfg.copy(
            signalInterval = rawProposal.targetInterval,
            activeStrategies = rawProposal.targetStrategies,
            entryOrderType = if (rawProposal.useMakerFee) EntryOrderType.LIMIT_MAKER else EntryOrderType.MARKET
        )
        val btConfig = BacktestConfig(
            mode = BacktestMode.PORTFOLIO,
            days = 3,
            symbols = cfg.symbols,
            signalInterval = rawProposal.targetInterval,
            strategies = rawProposal.targetStrategies,
            startBalance = cfg.paperBalance.toDouble(),
            useMakerFee = rawProposal.useMakerFee,
            botConfig = candidateBotCfg
        )
        val candlesBySym = runCatching {
            val endMs = (System.currentTimeMillis() / 60_000L) * 60_000L
            val startMs = endMs - 3 * 86_400_000L
            cfg.symbols.associateWith { sym ->
                val cached = localStore.loadCachedCandles(sym, "1m", startMs)
                if (cached.size >= 1500) cached
                else {
                    val fetched = restClient.fetchKlines(sym, "1m", limit = 1500, dropForming = true)
                    localStore.cacheCandles(sym, "1m", fetched)
                    fetched
                }
            }
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            emptyMap()
        }

        val btResult = runCatching { BacktestEngine.run(btConfig, candlesBySym) { _, _ -> } }.getOrNull()
        val oos = btResult?.outOfSample
        if (oos != null && oos.trades >= 3 && oos.profitFactor >= 1.10) {
            val verified = rawProposal.copy(
                verifiedPf = oos.profitFactor,
                verifiedTrades = oos.trades,
                applied = true
            )
            onLog(
                LogLevel.INFO,
                "AI",
                "Verified Auto-Tuner APPLIED [${verified.regimeLabel}]: ${verified.targetInterval} | ${verified.targetStrategies.joinToString { it.shortCode }} | OOS PF=${String.format(Locale.US, "%.2f", oos.profitFactor)} (${oos.trades} trades)"
            )
            onVerifiedApply(verified, candidateBotCfg)
        } else {
            val rejected = rawProposal.copy(
                verifiedPf = oos?.profitFactor,
                verifiedTrades = oos?.trades ?: 0,
                applied = false
            )
            onLog(
                LogLevel.INFO,
                "AI",
                "Auto-Tuner đề xuất ${rejected.targetInterval} chưa đạt ngưỡng OOS (PF=${oos?.profitFactor?.let { String.format(Locale.US, "%.2f", it) } ?: "-"}, ${oos?.trades ?: 0} trades) — giữ cấu hình cũ"
            )
            onProposedOnly(rejected)
        }
    }

    suspend fun maybeAutoAuditOnLossStreak(
        consecutiveLosses: Int,
        trades: List<ClosedTradeRecord>,
        cfg: BotConfig,
        onAudit: (AiPostTradeAudit) -> Unit
    ) {
        if (!cfg.aiPostTradeCoachEnabled || !gemini.isConfigured()) return
        if (consecutiveLosses < 2 || trades.isEmpty()) return
        val latestId = trades.first().id
        if (latestId == lastAutoAuditTradeId) return
        lastAutoAuditTradeId = latestId
        gemini.auditClosedTrades(trades, cfg, manual = false)
            .onSuccess { audit ->
                onLog(LogLevel.WARN, "AI", "Post-Trade Coach (Loss streak $consecutiveLosses): ${audit.summaryVi}")
                onAudit(audit)
            }
    }

    suspend fun auditTradesManual(trades: List<ClosedTradeRecord>, cfg: BotConfig): Result<AiPostTradeAudit> =
        gemini.auditClosedTrades(trades, cfg, manual = true)

    suspend fun scanSmartWatchlistIfDue(
        cfg: BotConfig,
        restClient: BinanceFuturesClient,
        marketFeed: MarketDataFeed,
        force: Boolean = false
    ): List<SmartScanPick>? {
        val now = System.currentTimeMillis()
        if (!force) {
            val prev = lastSmartScanMs.get()
            if (now - prev < SCANNER_INTERVAL_MS) return null
            if (!lastSmartScanMs.compareAndSet(prev, now)) return null
        } else {
            lastSmartScanMs.set(now)
        }
        val universe = (cfg.symbols + SmartSymbolScanner.DEFAULT_WATCHLIST).distinct()
        val seriesBySym = mutableMapOf<String, List<AnalyzedCandle>>()
        val telemetryBySym = mutableMapOf<String, Pair<Double?, Double?>>()

        for (sym in universe) {
            runCatching {
                val raw = restClient.fetchKlines(sym, cfg.signalInterval, limit = 120, dropForming = true)
                if (raw.size >= 40) {
                    seriesBySym[sym] = Indicators.analyzeSignal(raw)
                    val feedTel = marketFeed.telemetryFor(sym)
                    val spread = feedTel.second ?: restClient.fetchBookSpread(sym)
                    telemetryBySym[sym] = feedTel.first to spread
                }
            }.onFailure { err -> if (err is CancellationException) throw err }
        }
        return SmartSymbolScanner.rankWatchlist(seriesBySym, telemetryBySym, cfg, maxPicks = 3)
    }

    suspend fun runCycle(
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
    ) {
        if (cfg.aiPositionWatcherEnabled && slots.isNotEmpty()) {
            watchPositionsIfDue(slots, analyzedMap, newsGate, applyWatchAdvice)
        }
        if (cfg.aiAutoTunerEnabled && slots.isEmpty()) {
            runVerifiedAutoTunerIfDue(cfg, restClient, localStore, newsGate, snaps, onVerifiedTunerApply, onTunerProposalOnly)
        }
        if (cfg.smartScannerEnabled) {
            scanSmartWatchlistIfDue(cfg, restClient, marketFeed, force = false)?.let { onSmartPicks(it) }
        }
        if (cfg.aiPostTradeCoachEnabled && consecutiveLosses >= 2) {
            maybeAutoAuditOnLossStreak(consecutiveLosses, loadRecentTrades(), cfg, onAutoAudit)
        }
    }

    companion object {
        private const val WATCHER_INTERVAL_MS = 5 * 60_000L
        private const val TUNER_INTERVAL_MS = 45 * 60_000L
        private const val SCANNER_INTERVAL_MS = 15 * 60_000L
    }
}

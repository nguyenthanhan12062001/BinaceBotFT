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
import com.nexo.binance.core.model.AiThoughtTone
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BacktestMode
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotIntelligenceMode
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.OrderflowSnapshot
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
internal data class AiDiagnosticFinding(
    val diagnosisVi: String,
    val fixLabelVi: String,
    val fixToken: String,
    val skipBreakdown: String
)

internal class AiAutopilotCoordinator(
    private val gemini: GeminiRestClient,
    private val localStore: LocalBotStore,
    private val memory: AiMemoryManager,
    private val onLog: (LogLevel, String, String) -> Unit,
    private val onThought: (Boolean, String, String, AiThoughtTone) -> Unit = { _, _, _, _ -> }
) {
    private val lastWatchMs = AtomicLong(0L)
    private val lastTunerMs = AtomicLong(0L)
    private val lastSmartScanMs = AtomicLong(0L)
    private val lastDiagnosticMs = AtomicLong(0L)
    private var lastAutoAuditTradeId: String? = null
    private val recentSkipHints = ArrayDeque<String>()
    private val aiScaledEntries = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var cachedRecentTrades: List<ClosedTradeRecord> = emptyList()
    @Volatile private var cachedTradesLoadedMs: Long = 0L

    fun recordSkipHints(snaps: List<SymbolMarketSnapshot>) {
        for (s in snaps) {
            if (s.skipHint.isNotBlank() && s.skipHint != "SIGNAL READY") {
                recentSkipHints.addLast("${s.symbol}:${s.skipHint}")
                while (recentSkipHints.size > 20) recentSkipHints.removeFirst()
            }
        }
    }

    fun strategyWeightFor(symbol: String, strategy: StrategyId, regime: String = ""): Double =
        memory.weightFor(symbol, strategy, regime)

    suspend fun refreshMemoryWeights() {
        memory.refreshWeightsCache(recentTradesSnapshot())
    }

    fun clearCaches() {
        cachedRecentTrades = emptyList()
        cachedTradesLoadedMs = 0L
        lastAutoAuditTradeId = null
        aiScaledEntries.clear()
        memory.clearCache()
    }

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
        failOpen: Boolean = true
    ): AiEntryDecision {
        if (!gemini.isConfigured()) {
            onLog(LogLevel.INFO, "AI-ENTRY", "Bỏ qua lọc AI cho $symbol ${side.id} (chưa có Gemini key) → cho phép")
            return AiEntryDecision(allow = true, riskScale = 1.0, confidence = 50, reasonVi = "Chưa có Gemini key")
        }
        val br = gemini.quota.breakerStatus()
        if (br.tripped) {
            val modeTxt = if (failOpen) "cho qua (fail-open)" else "bỏ lệnh (fail-closed)"
            onLog(LogLevel.WARN, "AI-GUARD", "AI đang tạm ngắt (${br.reason}) → $modeTxt cho $symbol ${side.id}")
            return AiEntryDecision(allow = failOpen, riskScale = 1.0, confidence = 50, reasonVi = "Circuit Breaker → $modeTxt")
        }
        val t0 = System.currentTimeMillis()
        onThought(true, "AI-ENTRY", "Đang thẩm định $symbol ${side.id}…", AiThoughtTone.THINKING)
        onLog(LogLevel.INFO, "AI-ENTRY", "Đang hỏi AI thẩm định $symbol ${side.id} [${strategy.shortCode}]…")
        val curRegime = if (signalFrame.size >= 30) {
            com.nexo.binance.core.engine.AdaptiveRegimeDetector.detect(signalFrame, trendFrame?.lastOrNull(), BotConfig()).name
        } else ""
        val memCtx = memory.buildMemoryContext(symbol, strategy, recentTradesSnapshot(), regime = curRegime)
        val res = withTimeoutOrNull(3_500L) {
            gemini.evaluatePreEntry(symbol, side, strategy, signalFrame, trendFrame, newsStatus, fundingRate, spreadPct, memCtx, orderflow)
        }
        val ms = System.currentTimeMillis() - t0
        val decision = res?.getOrNull() ?: run {
            val tag = if (failOpen) "fail-open" else "fail-closed (bỏ lệnh)"
            onThought(false, "AI-ENTRY", "AI timeout (${ms}ms) → $tag", AiThoughtTone.WARNING)
            onLog(LogLevel.WARN, "AI-ENTRY", "AI timeout/lỗi sau ${ms}ms cho $symbol ${side.id} → $tag")
            AiEntryDecision(allow = failOpen, riskScale = 1.0, confidence = 50, reasonVi = "$tag (${ms}ms)")
        }
        val tone = if (decision.allow) AiThoughtTone.POSITIVE else AiThoughtTone.WARNING
        onThought(false, "AI-ENTRY", "${if (decision.allow) "Duyệt" else "Chặn"} $symbol ${side.id} (${decision.confidence}%)", tone)
        if (decision.invalidationThesisVi.isNotBlank()) {
            onLog(LogLevel.INFO, "AI-ENTRY", "Thesis $symbol ${side.id}: vô hiệu nếu ${decision.invalidationThesisVi}")
        }
        if (decision.allow && decision.riskScale > 1.05) {
            aiScaledEntries.add("$symbol:${side.id}:${strategy.name}")
        }
        return decision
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

        onThought(true, "AI-WATCH", "Đang rà soát ${slots.size} vị thế mở…", AiThoughtTone.THINKING)
        onLog(LogLevel.INFO, "AI-WATCH", "Đang rà soát ${slots.size} vị thế đang mở…")
        val memCtx = memory.buildMemoryContext(recentTrades = recentTradesSnapshot())
        gemini.watchOpenPositions(slots, analyzedBySymbol, newsStatus, memCtx)
            .onSuccess { advices ->
                onThought(false, "AI-WATCH", if (advices.isEmpty()) "Giữ nguyên vị thế" else "Đã rà soát ${advices.size} vị thế", AiThoughtTone.IDLE)
                if (advices.isEmpty()) {
                    onLog(LogLevel.INFO, "AI-WATCH", "AI giữ nguyên tất cả vị thế (không có hành động cần thiết)")
                } else {
                    for (adv in advices) {
                        val applied = applyAdvice(adv)
                        if (!applied) {
                            onLog(LogLevel.INFO, "AI-WATCH", "Nhận xét ${adv.slotKey}: ${adv.action.name} (${adv.confidence}%) — ${adv.reasonVi}")
                        }
                    }
                }
            }
            .onFailure { err ->
                if (err is CancellationException) throw err
                onThought(false, "AI-WATCH", "Bỏ qua rà soát vị thế", AiThoughtTone.WARNING)
                onLog(LogLevel.WARN, "AI-WATCH", "Bỏ qua rà soát vị thế: ${err.message}")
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

        onThought(true, "AI-TUNE", "Đang kiểm định chế độ thị trường…", AiThoughtTone.THINKING)
        onLog(LogLevel.INFO, "AI-TUNE", "Bắt đầu kiểm định thích nghi chế độ thị trường…")
        val memCtx = memory.buildMemoryContext(recentTrades = recentTradesSnapshot())
        val proposalRes = gemini.proposeRegimeAdaptation(cfg, snapshots, newsStatus, recentSkipHints.toList(), memCtx)
        val rawProposal = proposalRes.getOrElse { err ->
            if (err is CancellationException) throw err
            onThought(false, "AI-TUNE", "Bỏ qua Auto-Tuner", AiThoughtTone.WARNING)
            onLog(LogLevel.WARN, "AI-TUNE", "Bỏ qua Auto-Tuner: ${err.message}")
            return
        }

        if (AiTunerHelper.isProposalUnchanged(cfg, rawProposal)) {
            onLog(LogLevel.INFO, "AI-TUNE", "AI khuyến nghị GIỮ NGUYÊN cấu hình [${rawProposal.regimeLabel}]: ${rawProposal.reasonVi}")
            onProposedOnly(rawProposal.copy(applied = true, reasonVi = "${rawProposal.reasonVi} (Giữ nguyên cấu hình hiện tại)"))
            return
        }

        val candidateBotCfg = AiTunerHelper.applyProposalToConfig(cfg, rawProposal)
        val btDays = AiTunerHelper.lookbackDaysForInterval(rawProposal.targetInterval)
        val minOosTrades = AiTunerHelper.minOosTradesForInterval(rawProposal.targetInterval)
        val btConfig = BacktestConfig(
            mode = BacktestMode.PORTFOLIO,
            days = btDays,
            symbols = cfg.symbols,
            signalInterval = rawProposal.targetInterval,
            strategies = rawProposal.targetStrategies,
            startBalance = cfg.paperBalance.toDouble(),
            useMakerFee = rawProposal.useMakerFee,
            botConfig = candidateBotCfg
        )
        val symbolsWithBtc = if (candidateBotCfg.btcMacroFilterEnabled && "BTCUSDT" !in cfg.symbols) {
            cfg.symbols + "BTCUSDT"
        } else cfg.symbols
        val candlesBySym = runCatching {
            AiTunerHelper.loadTunerCandles(symbolsWithBtc, rawProposal.targetInterval, btDays, restClient, localStore)
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            emptyMap()
        }

        val btResult = runCatching { BacktestEngine.run(btConfig, candlesBySym) { _, _ -> } }.getOrNull()
        val oos = btResult?.lockedTestStats ?: btResult?.outOfSample
        if (oos != null && oos.trades >= minOosTrades && oos.profitFactor >= 1.15) {
            val verified = rawProposal.copy(
                verifiedPf = oos.profitFactor,
                verifiedTrades = oos.trades,
                applied = false
            )
            onLog(
                LogLevel.INFO,
                "AI-TUNE",
                "ĐỀ XUẤT ĐẠT CHUẨN [${verified.regimeLabel}]: ${verified.targetPreset?.name ?: verified.targetInterval} | ${verified.targetStrategies.joinToString { it.shortCode }} | ${btDays}d OOS PF=${String.format(Locale.US, "%.2f", oos.profitFactor)} (${oos.trades}/${minOosTrades} lệnh)"
            )
            memory.recordRegimeOutcome(verified)
            onVerifiedApply(verified, candidateBotCfg)
        } else {
            val rejected = rawProposal.copy(
                verifiedPf = oos?.profitFactor,
                verifiedTrades = oos?.trades ?: 0,
                applied = false
            )
            onLog(
                LogLevel.INFO,
                "AI-TUNE",
                "TỪ CHỐI đề xuất ${rejected.targetInterval} (${btDays}d, cần ≥$minOosTrades lệnh OOS, hiện ${oos?.trades ?: 0} lệnh, PF=${oos?.profitFactor?.let { String.format(Locale.US, "%.2f", it) } ?: "-"}) — giữ cấu hình cũ"
            )
            memory.recordRegimeOutcome(rejected)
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
        onThought(true, "AI-COACH", "Đang mổ xẻ chuỗi $consecutiveLosses lệnh thua…", AiThoughtTone.THINKING)
        onLog(LogLevel.INFO, "AI-COACH", "Đang phân tích chuỗi thua ($consecutiveLosses lệnh liên tiếp)…")
        val memCtx = memory.buildMemoryContext(recentTrades = trades)
        gemini.auditClosedTrades(trades, cfg, manual = false, memoryContext = memCtx)
            .onSuccess { audit ->
                memory.recordCoachAuditLesson(audit, trades)
                onThought(false, "AI-COACH", "Đã rút bài học từ chuỗi thua", AiThoughtTone.WARNING)
                onLog(LogLevel.WARN, "AI-COACH", "Kết luận sau thua $consecutiveLosses lệnh: ${audit.summaryVi}${audit.learnedRuleVi?.let { " | Bài học: $it" } ?: ""}")
                onAudit(audit)
            }
            .onFailure { err ->
                if (err is CancellationException) throw err
                onThought(false, "AI-COACH", "Phân tích chuỗi thua lỗi", AiThoughtTone.ERROR)
                onLog(LogLevel.WARN, "AI-COACH", "Phân tích lỗi thất bại: ${err.message}")
            }
    }

    suspend fun auditTradesManual(trades: List<ClosedTradeRecord>, cfg: BotConfig): Result<AiPostTradeAudit> {
        onLog(LogLevel.INFO, "AI-COACH", "Đang kiểm toán thủ công ${trades.size} lệnh đã đóng…")
        val memCtx = memory.buildMemoryContext(recentTrades = trades)
        return gemini.auditClosedTrades(trades, cfg, manual = true, memoryContext = memCtx)
            .onSuccess { audit ->
                memory.recordCoachAuditLesson(audit, trades)
                onLog(LogLevel.INFO, "AI-COACH", "Hoàn tất kiểm toán: ${audit.summaryVi}")
            }
    }

    suspend fun onTradeClosed(closed: ClosedTradeRecord) {
        val key = "${closed.symbol}:${closed.side.id}:${closed.strategy.name}"
        val wasScaled = aiScaledEntries.remove(key)
        val trades = localStore.loadClosedTrades(200)
        cachedRecentTrades = trades
        cachedTradesLoadedMs = System.currentTimeMillis()
        memory.learnFromClosedTrade(closed, trades, wasScaled)
        val newW = memory.weightFor(closed.symbol, closed.strategy, closed.regime)
        val regTag = closed.regime.takeIf { it.isNotBlank() }?.let { " [$it]" } ?: ""
        val isWin = closed.netPnl > 0
        val tag = if (isWin) "AI-WIN" else "AI-MEM"
        val outcomeLabel = if (isWin) "lãi" else "lỗ"
        onThought(false, tag, "Đã học lệnh $outcomeLabel ${closed.symbol} (${String.format(Locale.US, "%+.2f", closed.netPnl)})", if (isWin) AiThoughtTone.POSITIVE else AiThoughtTone.WARNING)
        onLog(
            LogLevel.INFO,
            tag,
            "Học từ lệnh $outcomeLabel ${closed.symbol} ${closed.strategy.shortCode}$regTag (${String.format(Locale.US, "%+.2f", closed.netPnl)} USDT) • trọng số=${String.format(Locale.US, "%.2f", newW)}x"
        )
    }

    private suspend fun recentTradesSnapshot(): List<ClosedTradeRecord> {
        val now = System.currentTimeMillis()
        if (now - cachedTradesLoadedMs > 60_000L) {
            cachedRecentTrades = runCatching { localStore.loadClosedTrades(200) }.getOrDefault(emptyList())
            cachedTradesLoadedMs = now
        }
        return cachedRecentTrades
    }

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

        var zeroVolFiltered = 0
        for (sym in universe) {
            runCatching {
                val raw = restClient.fetchKlines(sym, cfg.signalInterval, limit = 120, dropForming = true)
                if (raw.size >= 40) {
                    val analyzed = Indicators.analyzeSignal(raw)
                    val last = analyzed.lastOrNull()
                    val volRatio = last?.volumeAvg?.takeIf { it > 0.0 }?.let { last.candle.volume / it } ?: 0.0
                    if (last == null || last.candle.volume <= 0.0 || volRatio <= 0.10) {
                        zeroVolFiltered++
                    } else {
                        seriesBySym[sym] = analyzed
                        val feedTel = marketFeed.telemetryFor(sym)
                        val spread = feedTel.second ?: restClient.fetchBookSpread(sym)
                        telemetryBySym[sym] = feedTel.first to spread
                    }
                }
            }.onFailure { err -> if (err is CancellationException) throw err }
        }
        val betaBySymbol = if (cfg.btcBetaMode) {
            val candleMap = seriesBySym.mapValues { (_, list) -> list.map { it.candle } }.toMutableMap()
            if ("BTCUSDT" !in candleMap) {
                runCatching {
                    val btcRaw = restClient.fetchKlines("BTCUSDT", cfg.signalInterval, limit = 120, dropForming = true)
                    if (btcRaw.size >= 40) candleMap["BTCUSDT"] = btcRaw
                }.onFailure { err -> if (err is CancellationException) throw err }
            }
            com.nexo.binance.core.engine.InstitutionalRisk.computeBetaMap(candleMap)
        } else emptyMap()
        val ranked = SmartSymbolScanner.rankWatchlist(
            seriesBySym, telemetryBySym, cfg, maxPicks = 5, betaBySymbol = betaBySymbol
        )
        onLog(
            LogLevel.INFO,
            "SCAN",
            "SmartScanner hoàn tất ${universe.size} cặp (loại $zeroVolFiltered cặp volume≈0): ${ranked.take(3).joinToString { "${it.symbol}(${String.format(Locale.US, "%.1f", it.score)})" }.ifBlank { "không có cặp đạt chuẩn" }}"
        )
        return ranked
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
        onAutoAudit: (AiPostTradeAudit) -> Unit,
        biasCache: AiContextBiasCache? = null
    ) {
        // SmartScanner is pure quant — always runs independently of AI mode/quota.
        if (cfg.smartScannerEnabled) {
            scanSmartWatchlistIfDue(cfg, restClient, marketFeed, force = false)?.let { onSmartPicks(it) }
        }
        val aiActive = cfg.intelligenceMode == BotIntelligenceMode.AI_HYBRID &&
            (!cfg.autoFallbackToPureOnLimit || !gemini.quota.isBreakerTripped())
        if (!aiActive) return

        if (biasCache != null) {
            val ofMap = cfg.symbols.mapNotNull { sym -> marketFeed.orderflowFor(sym)?.let { sym to it } }.toMap()
            AiBriefingHelper.refreshIfDue(gemini, biasCache, snaps, ofMap, newsGate, onLog)
        }

        if (cfg.aiPositionWatcherEnabled && slots.isNotEmpty()) {
            watchPositionsIfDue(slots, analyzedMap, newsGate, applyWatchAdvice)
        }
        if (cfg.aiAutoTunerEnabled && slots.isEmpty()) {
            runVerifiedAutoTunerIfDue(cfg, restClient, localStore, newsGate, snaps, onVerifiedTunerApply, onTunerProposalOnly)
        }
        if (cfg.aiPostTradeCoachEnabled && consecutiveLosses >= 2) {
            maybeAutoAuditOnLossStreak(consecutiveLosses, loadRecentTrades(), cfg, onAutoAudit)
        }
    }

    suspend fun checkTradeStarvationIfDue(
        cfg: BotConfig,
        snaps: List<SymbolMarketSnapshot>,
        lastTradeActivityMs: Long,
        openSlotsCount: Int,
        skipSummary: String
    ): AiDiagnosticFinding? {
        if (openSlotsCount > 0 || lastTradeActivityMs <= 0L) return null
        val now = System.currentTimeMillis()
        if (now - lastTradeActivityMs < STARVATION_THRESHOLD_MS) return null
        val prevDiag = lastDiagnosticMs.get()
        if (now - prevDiag < STARVATION_COOLDOWN_MS) return null
        if (!lastDiagnosticMs.compareAndSet(prevDiag, now)) return null

        val hintsSnapshot = synchronized(recentSkipHints) { recentSkipHints.toList() }
        val avgAtrPct = snaps.mapNotNull { it.atrPct }.takeIf { it.isNotEmpty() }?.average() ?: 0.0
        val breakdown = skipSummary.ifBlank {
            hintsSnapshot.groupingBy { it.substringAfter(':').trim().take(22) }
                .eachCount().entries.sortedByDescending { it.value }.take(3)
                .joinToString(", ") { "${it.key} (${it.value})" }
                .ifBlank { "Thiếu xung lực đạt ngưỡng" }
        }
        val missingSideway = StrategyId.MEAN_REVERSION !in cfg.activeStrategies ||
            StrategyId.VWAP_REVERSION !in cfg.activeStrategies
        val isLowVol = avgAtrPct in 0.0001..0.0022
        val (fixLabel, fixToken, defaultDiag) = when {
            missingSideway -> Triple(
                "Bật full chiến lược Sideway",
                "df:sideway",
                "Bot >4h chưa có lệnh do thiếu chiến lược đánh Sideway. Lý do skip: $breakdown"
            )
            isLowVol && cfg.activeScenarioPreset != com.nexo.binance.core.model.BotScenarioPreset.ACTIVE_OVERNIGHT -> Triple(
                "Bật Đêm/Sideway (Maker Range)",
                "df:overnight",
                "Thị trường đang siêu êm (ATR ${String.format(Locale.US, "%.2f%%", avgAtrPct * 100)}). Đề xuất bật chế độ Đêm/Sideway Maker Range. Skip: $breakdown"
            )
            else -> Triple(
                "Bật Smart Scalp 5m (Maker)",
                "df:scalp5m",
                "Bot >4h chưa có kèo đạt ngưỡng ($breakdown). Có thể chuyển Smart Scalp 5m Maker để bắt nhịp sóng ngắn."
            )
        }

        val finalDiag = if (gemini.isConfigured() && !gemini.quota.isBreakerTripped()) {
            val prompt = """
You are BotFT Trade Doctor. Bot ran >4h with 0 trades.
ATR_avg=${String.format(Locale.US, "%.2f%%", avgAtrPct * 100)}, preset=${cfg.activeScenarioPreset?.name ?: "CUSTOM"}, tf=${cfg.signalInterval}, skips=$breakdown.
Return STRICT JSON: {"diagnosis_vi": "1-2 câu tiếng Việt súc tích giải thích nguyên nhân và gợi ý '$fixLabel'"}
            """.trimIndent()
            gemini.runBriefingPrompt(prompt).getOrNull()?.optString("diagnosis_vi")?.takeIf { it.isNotBlank() } ?: defaultDiag
        } else {
            defaultDiag
        }

        onThought(false, "AI-DIAG", finalDiag.take(80), AiThoughtTone.WARNING)
        onLog(LogLevel.WARN, "AI-DIAG", "Bác sĩ Kèo (>4h 0 lệnh): $finalDiag | $fixLabel")
        return AiDiagnosticFinding(
            diagnosisVi = finalDiag,
            fixLabelVi = fixLabel,
            fixToken = fixToken,
            skipBreakdown = breakdown
        )
    }

    companion object {
        private const val WATCHER_INTERVAL_MS = 10 * 60_000L
        private const val TUNER_INTERVAL_MS = 60 * 60_000L
        private const val SCANNER_INTERVAL_MS = 45 * 60_000L
        private const val STARVATION_THRESHOLD_MS = 4L * 3_600_000L
        private const val STARVATION_COOLDOWN_MS = 4L * 3_600_000L
    }
}

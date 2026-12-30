package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.data.local.BotPreferencesStore
import com.nexo.binance.core.data.network.BinanceFuturesClient
import com.nexo.binance.core.data.network.BinanceTelemetryClient
import com.nexo.binance.core.engine.SizingUtils
import com.nexo.binance.core.engine.SmartSymbolScanner
import com.nexo.binance.core.model.AiEntryDecision
import com.nexo.binance.core.model.AiNewsGateStatus
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotIntelligenceMode
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.SmartScanPick
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.SymbolMarketSnapshot
import com.nexo.binance.core.model.TrendCandle
import java.math.BigDecimal
import java.util.Locale

internal object RuntimeLoopHelper {
    const val FGS_WARN_ELAPSED_MS: Long = 5L * 3_600_000L + 30L * 60_000L

    fun shouldWarnFgsTimeout(alreadyWarned: Boolean, startedAtMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean =
        !alreadyWarned && startedAtMs > 0L && nowMs - startedAtMs >= FGS_WARN_ELAPSED_MS

    fun isAiAllowed(cfg: BotConfig, breakerTripped: Boolean): Boolean =
        cfg.intelligenceMode == BotIntelligenceMode.AI_HYBRID &&
            (!cfg.autoFallbackToPureOnLimit || !breakerTripped)

    fun effectiveModeLabel(cfg: BotConfig, breakerTripped: Boolean): String = when {
        cfg.intelligenceMode == BotIntelligenceMode.PURE_BOT && cfg.shadowAiEnabled -> "BOT THUẦN + Shadow"
        cfg.intelligenceMode == BotIntelligenceMode.PURE_BOT -> "BOT THUẦN"
        breakerTripped -> "BOT AI → TẠM VỀ THUẦN"
        else -> "BOT AI"
    }

    fun formatBootMessage(cfg: BotConfig): String {
        val marginPct = cfg.maxPortfolioMarginPct?.multiply(BigDecimal(100))?.stripTrailingZeros()?.toPlainString() ?: "-"
        val riskPct = cfg.riskPerTrade.multiply(BigDecimal(100)).stripTrailingZeros().toPlainString()
        val entryTag = if (cfg.entryOrderType.name == "LIMIT_MAKER") "MAKER-GTX" else "MARKET"
        val autoTag = if (cfg.fullAutoManageEnabled) "AUTO-FULL" else "HALT-GUARD"
        return "Khởi động BotFT [${cfg.mode.id.uppercase()} | ${cfg.signalInterval}→${cfg.activeProfile.trendInterval} | ${cfg.leverage}x | Margin≤${marginPct}% | Risk/lệnh=${riskPct}% | $entryTag | $autoTag | ${cfg.intelligenceMode.labelVi}]"
    }

    suspend fun routeEntryAdvisor(
        sym: String,
        side: PositionSide,
        strat: StrategyId,
        sigFrame: List<AnalyzedCandle>,
        trFrame: List<TrendCandle>?,
        liveCfg: BotConfig,
        ai: AiRuntimeCoordinator,
        marketFeed: MarketDataFeed,
        newsGate: AiNewsGateStatus?,
        control: AiControlFacade? = null
    ): AiEntryDecision {
        val (fund, sp) = marketFeed.telemetryFor(sym)
        val flow = marketFeed.orderflowFor(sym)
        val lastAc = sigFrame.lastOrNull()
        val markPx = lastAc?.candle?.close ?: 0.0
        val realPlan = lastAc?.let { ac ->
            com.nexo.binance.core.engine.StrategyRegistry.build(setOf(strat)).firstOrNull()
                ?.exitPlan(ac, liveCfg.activeProfile, liveCfg)
                ?.let { com.nexo.binance.core.engine.ProfitGuards.applyRunnerPlan(it, ac.adx, liveCfg) }
        }
        val slPct = realPlan?.slPct ?: liveCfg.minSlPct
        val tpPct = realPlan?.tpPct ?: (slPct * liveCfg.activeProfile.rr)
        val rtFeePct = com.nexo.binance.core.engine.SizingUtils.effectiveRoundTripCost(liveCfg, strat).toDouble()
        val estRiskUsdt = (liveCfg.paperBalance.toDouble() * liveCfg.riskPerTrade.toDouble()).coerceAtLeast(1.0)
        val aiAllowed = isAiAllowed(liveCfg, ai.breakerStatus().tripped)
        val btcTrend = marketFeed.trendSnapshotFor("BTCUSDT")
        val adaptive = if (sigFrame.size >= 30) {
            com.nexo.binance.core.engine.AdaptiveRegimeDetector.detect(sigFrame, btcTrend.lastOrNull(), liveCfg)
        } else null
        val regime = adaptive?.let { com.nexo.binance.core.engine.AdaptiveRegimeDetector.toMarketRegime(it) }
            ?: lastAc?.let {
                com.nexo.binance.core.engine.RegimeRouter.detectRegime(it, btcTrend.lastOrNull(), liveCfg, symbol = sym)
            }
            ?: com.nexo.binance.core.engine.MarketRegime.SIDEWAY
        val regimeW = com.nexo.binance.core.engine.RegimeRouter.resolveVoteWeight(strat, regime, adaptive, liveCfg)
        val isQuiet = adaptive == com.nexo.binance.core.engine.AdaptiveRegime.QUIET_RANGE ||
            adaptive == com.nexo.binance.core.engine.AdaptiveRegime.SQUEEZE_COIL ||
            regime == com.nexo.binance.core.engine.MarketRegime.SIDEWAY
        val conviction = if (realPlan != null && sigFrame.size >= 12) {
            com.nexo.binance.core.engine.ConvictionScorer.evaluate(
                side = side, strategy = strat, regimeWeight = regimeW,
                isQuietRegime = isQuiet,
                consensusCount = 1, signalFrame = sigFrame, plan = realPlan,
                btcTrend = btcTrend, flow = flow, cfg = liveCfg
            )
        } else null
        val forceAiTiebreak = conviction?.needsAiTiebreak == true
        if (aiAllowed && control != null && control.overlayPrefs.value.asyncBiasEnabled &&
            liveCfg.activeProfile.intervalMinutes < 15 && !forceAiTiebreak
        ) {
            control.biasCache.readInstantDecision(sym, side, fallbackRiskScaleOnStale = 0.65)?.let { cached ->
                control.scorecard.recordEvaluated(cached.allow)
                if (!cached.allow) control.scorecard.recordBlocked(sym, side, strat, markPx, slPct, tpPct, estRiskUsdt, rtFeePct)
                return cached
            }
        }
        return when {
            aiAllowed -> {
                val curBrief = control?.biasCache?.currentBriefing()
                val dec = ai.evaluatePreEntry(
                    sym, side, strat, sigFrame, trFrame, newsGate, fund, sp, flow,
                    failOpen = liveCfg.aiFailOpenOnError,
                    cfg = liveCfg,
                    scorecardFeedback = control?.scorecard?.buildPromptFeedbackSummary().orEmpty(),
                    briefingBias = curBrief?.btcBias ?: com.nexo.binance.core.model.AiMarketBias.NEUTRAL,
                    briefingRiskMult = curBrief?.riskBudgetMultiplier ?: 1.0
                )
                control?.biasCache?.updateFromEntryDecision(sym, side, dec)
                control?.scorecard?.recordEvaluated(dec.allow)
                if (!dec.allow) control?.scorecard?.recordBlocked(sym, side, strat, markPx, slPct, tpPct, estRiskUsdt, rtFeePct)
                dec
            }
            liveCfg.shadowAiEnabled -> {
                ai.evaluateShadowEntryAsync(sym, side, strat, sigFrame, trFrame, newsGate, fund, sp, flow)
                AiEntryDecision(allow = true, riskScale = 1.0, confidence = 50, reasonVi = "BOT THUẦN (Shadow AI)")
            }
            else -> AiEntryDecision(allow = true, riskScale = 1.0, confidence = 50, reasonVi = "BOT THUẦN")
        }
    }

    suspend fun processClosedCandles(
        liveCfg: BotConfig,
        analyzedMap: Map<String, List<AnalyzedCandle>>,
        trendMap: Map<String, List<TrendCandle>>,
        snaps: List<SymbolMarketSnapshot>,
        marketFeed: MarketDataFeed,
        paused: Boolean,
        onLog: (LogLevel, String, String, Boolean) -> Unit,
        onCandleClosed: suspend (String, List<AnalyzedCandle>, List<TrendCandle>) -> Unit
    ) {
        for (sym in liveCfg.symbols) {
            val sigList = analyzedMap[sym].orEmpty()
            val trList = trendMap[sym].orEmpty()
            if (sigList.isNotEmpty()) {
                val openTime = sigList.last().candle.openTimeMs
                val prevOpen = marketFeed.lastCandleOpenTime(sym)
                if (prevOpen != null && openTime != prevOpen) {
                    snaps.firstOrNull { it.symbol == sym }?.let { snap ->
                        onLog(LogLevel.INFO, "SCAN", formatCandleScanLog(snap, liveCfg, paused), false)
                    }
                    onCandleClosed(sym, sigList, trList)
                }
                marketFeed.setLastCandleOpenTime(sym, openTime)
            }
        }
    }

    suspend fun processIntrabarEntries(
        liveCfg: BotConfig,
        closedAnalyzedMap: Map<String, List<AnalyzedCandle>>,
        displayAnalyzedMap: Map<String, List<AnalyzedCandle>>,
        trendMap: Map<String, List<TrendCandle>>,
        marketFeed: MarketDataFeed,
        paused: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        onLog: (LogLevel, String, String, Boolean) -> Unit,
        onIntrabarTrigger: suspend (String, List<AnalyzedCandle>, List<TrendCandle>) -> Unit
    ) {
        if (!liveCfg.intrabarEntryEnabled || paused) return
        val strategies = com.nexo.binance.core.engine.StrategyRegistry.build(liveCfg.activeStrategies)
        if (strategies.isEmpty()) return
        val btcDisplay = displayAnalyzedMap["BTCUSDT"] ?: closedAnalyzedMap["BTCUSDT"]
        val betaMap = if (liveCfg.btcLeadLagEnabled || StrategyId.PAIR_SPREAD in liveCfg.activeStrategies) {
            com.nexo.binance.core.engine.InstitutionalRisk.computeBetaMap(
                closedAnalyzedMap.mapValues { (_, list) -> list.map { it.candle } }
            )
        } else emptyMap()
        for (sym in liveCfg.symbols) {
            val closedSig = closedAnalyzedMap[sym].orEmpty()
            val displaySig = displayAnalyzedMap[sym].orEmpty()
            val trList = trendMap[sym].orEmpty()
            val (funding, _) = marketFeed.telemetryFor(sym)
            val candidate = com.nexo.binance.core.engine.IntrabarEntryHelper.evaluateCandidate(
                symbol = sym,
                closedSeries = closedSig,
                displaySeries = displaySig,
                trendFrame = trList,
                cfg = liveCfg,
                nowMs = nowMs,
                attemptCache = marketFeed.intrabarAttemptCache,
                strategies = strategies,
                flow = marketFeed.orderflowFor(sym),
                fundingRate = funding,
                btcSignalFrame = btcDisplay,
                betaVsBtc = betaMap[sym] ?: 1.0
            ) ?: continue
            val pctStr = String.format(Locale.US, "%.0f%%", candidate.progress * 100.0)
            val impulseTag = if (candidate.strongImpulse) " | IMPULSE" else ""
            onLog(
                LogLevel.INFO,
                "INTRABAR",
                "Quét giữa nến ${liveCfg.signalInterval} ($pctStr$impulseTag) | ${candidate.symbol} ${candidate.side.id} [${candidate.strategy.shortCode}] | ${candidate.detail}",
                false
            )
            onIntrabarTrigger(sym, candidate.evalSignalFrame, trList)
        }
    }

    fun formatCandleScanLog(snap: SymbolMarketSnapshot, cfg: BotConfig, paused: Boolean): String {
        val stateTag = if (paused) " [ĐÃ TẠM DỪNG]" else ""
        val feeFloorPct = SizingUtils.minAtrForFee(cfg) * 100.0
        val atrPct = (snap.atrPct ?: 0.0) * 100.0
        val adxStr = snap.adx?.let { String.format(Locale.US, "%.0f", it) } ?: "-"
        return "Nến ${cfg.signalInterval} đóng $stateTag | ${snap.symbol} | ${snap.atrRegimeLabel} | ATR ${
            String.format(Locale.US, "%.2f%%", atrPct)
        } (sàn phí ${String.format(Locale.US, "%.2f%%", feeFloorPct)}) | ADX $adxStr | ${formatScanSummary(snap)} | ${snap.skipHint}"
    }

    suspend fun handleSmartScannerPicks(
        picks: List<SmartScanPick>,
        liveCfg: BotConfig,
        lockedSymbols: Set<String>,
        restClient: BinanceFuturesClient,
        prefs: BotPreferencesStore,
        onFiltersUpdated: (Map<String, ExchangeFilter>) -> Unit,
        onLog: (LogLevel, String, String, Boolean) -> Unit,
        pinnedSymbols: Set<String> = SmartSymbolScanner.PINNED_ANCHORS
    ) {
        if (picks.isEmpty()) return
        val nextSyms = SmartSymbolScanner.selectWithHysteresis(
            currentSymbols = liveCfg.symbols,
            picks = picks,
            targetSize = maxOf(3, liveCfg.symbols.size.coerceAtMost(4)),
            minScoreAdvantage = 2.0,
            pinnedSymbols = pinnedSymbols,
            lockedSymbols = lockedSymbols
        )
        if (nextSyms == null) {
            onLog(
                LogLevel.INFO,
                "SCAN",
                "SmartScanner giữ nguyên watchlist ${liveCfg.symbols.joinToString()} (chưa có cặp vượt ngưỡng +2.0 điểm)",
                false
            )
            return
        }
        val telemetry = BinanceTelemetryClient(restClient)
        val validSyms = nextSyms.filter { sym ->
            val bracket = telemetry.fetchLeverageBrackets(sym)
            if (bracket != null && bracket.maxLeverage < liveCfg.leverage) {
                onLog(LogLevel.WARN, "SCAN", "Loại $sym: trần đòn bẩy ${bracket.maxLeverage}x < cấu hình ${liveCfg.leverage}x", false)
                false
            } else {
                true
            }
        }
        if (validSyms.isEmpty()) return

        val fetched = runCatching { restClient.fetchExchangeFilters(validSyms) }.getOrNull()
        if (fetched.isNullOrEmpty()) {
            onLog(LogLevel.WARN, "SCAN", "SmartScanner không tải được filter cho ${validSyms.joinToString()} — giữ watchlist cũ", false)
            return
        }
        restClient.setupSymbols(validSyms)
        onFiltersUpdated(fetched)
        prefs.saveConfig(liveCfg.copy(symbols = validSyms))
        onLog(
            LogLevel.INFO,
            "SCAN",
            "SmartScanner cập nhật watchlist: ${liveCfg.symbols.joinToString()} → ${validSyms.joinToString()} | giữ cố định ${SmartSymbolScanner.PINNED_ANCHORS.intersect(validSyms.toSet()).joinToString()}",
            false
        )
    }

    suspend fun updateQuantTelemetry(
        liveCfg: BotConfig,
        st: com.nexo.binance.core.model.EngineState,
        equity: Double,
        snaps: List<SymbolMarketSnapshot>,
        analyzedMap: Map<String, List<AnalyzedCandle>>,
        marketFeed: MarketDataFeed,
        restClient: BinanceFuturesClient,
        control: AiControlFacade,
        prevEquityHistory: List<Double>
    ): Pair<List<Double>, Map<String, Map<String, Double>>> {
        control.scorecard.evaluateAgainstCandles(analyzedMap.mapValues { (_, list) -> list.map { it.candle } })
        control.scorecard.evaluateAgainstPrices(snaps.associate { it.symbol to it.price })
        control.approvals.pruneExpired()
        val nextEq = (prevEquityHistory + equity).takeLast(30)
        val corr = com.nexo.binance.core.engine.InstitutionalRisk.computeCorrelationMatrix(
            analyzedMap.mapValues { (_, list) -> list.map { it.candle } }
        )
        val ofMap = liveCfg.symbols.mapNotNull { sym -> marketFeed.orderflowFor(sym)?.let { sym to it } }.toMap()
        control.refreshFundingArb(snaps, ofMap)
        if (liveCfg.mode != com.nexo.binance.core.model.BotMode.PAPER && st.slots.isNotEmpty() && control.overlayPrefs.value.liqGuardEnabled) {
            val liqPrices = BinanceTelemetryClient(restClient).fetchLiquidationPrices()
            val alerts = st.slots.values.mapNotNull {
                com.nexo.binance.core.engine.InstitutionalRisk.evaluateLiquidationGuard(it.symbol, it.side, it.markPrice, liqPrices[it.symbol])
            }
            control.updateLiquidationAlerts(alerts)
        }
        return nextEq to corr
    }
}


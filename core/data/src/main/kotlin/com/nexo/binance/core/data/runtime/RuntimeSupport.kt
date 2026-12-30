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
import com.nexo.binance.core.model.BotIntelligenceMode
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
    appendLine("id,mode,symbol,side,strategy,consensus,interval,fee_tier,sl_pct,tp_pct,qty,entry_price,exit_price,net_pnl,fee_usdt,funding_usdt,expected_price,slippage_pct,regime,open_ms,close_ms,exit_reason")
    for (t in trades) {
        appendLine("${t.id},${t.mode.id},${t.symbol},${t.side.id},${t.strategy.id},${t.consensusCount},${t.signalInterval},${t.feeTier},${t.slPct},${t.tpPct},${t.qty},${t.entryPrice},${t.exitPrice},${t.netPnl},${t.feeUsdt},${t.fundingUsdt},${t.expectedPrice},${t.slippagePct},${t.regime},${t.openTimeMs},${t.closeTimeMs},${t.exitReason}")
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
        if (cached.size >= expectedMin && (cached.first().openTimeMs <= startMs + 60_000L * 5)) {
            onProgress(0.05f + 0.08f * (idx + 1) / symbolsToLoad.size, "Loaded $sym from local cache")
            map[sym] = cached
        } else {
            val downloaded = mutableListOf<Candle>()
            // 2.2: Backfill OLDER gap before the earliest cached candle if cache started after startMs.
            val firstCachedOpen = cached.firstOrNull()?.openTimeMs
            if (firstCachedOpen != null && firstCachedOpen > startMs + 60_000L * 5) {
                var headCursor = startMs
                while (headCursor < firstCachedOpen) {
                    val batchEnd = minOf(firstCachedOpen - 1L, headCursor + 1500L * 60_000L - 1L)
                    val batch = client.fetchKlines(
                        symbol = sym,
                        interval = "1m",
                        limit = 1500,
                        startTimeMs = headCursor,
                        endTimeMs = batchEnd,
                        dropForming = false
                    )
                    if (batch.isEmpty()) break
                    downloaded += batch
                    val nextCursor = batch.last().openTimeMs + 60_000L
                    if (nextCursor <= headCursor) break
                    headCursor = nextCursor
                    val frac = ((headCursor - startMs).toFloat() / (endMs - startMs)).coerceIn(0f, 1f)
                    onProgress(0.01f + 0.06f * frac, "Backfilling older $sym 1m candles (${(frac * 100).toInt()}%)…")
                    delay(120L)
                }
            }
            // Fill NEWER tail after latest cached candle up to endMs.
            var cursor = cached.lastOrNull()?.let { it.openTimeMs + 60_000L } ?: startMs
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
                val nextCursor = batch.last().openTimeMs + 60_000L
                if (nextCursor <= cursor) break
                cursor = nextCursor
                val frac = ((cursor - startMs).toFloat() / (endMs - startMs)).coerceIn(0f, 1f)
                onProgress(0.07f + 0.08f * frac, "Downloading $sym 1m candles (${(frac * 100).toInt()}%)…")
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
    rrOverride: Double?,
    leverage: Int? = null,
    riskPerTrade: java.math.BigDecimal? = null,
    regimeRoutingEnabled: Boolean? = null
): BotConfig = cur.copy(
    symbols = symbols.ifEmpty { cur.symbols },
    signalInterval = interval,
    activeStrategies = strategies.ifEmpty { cur.activeStrategies },
    entryOrderType = if (useMakerFee) EntryOrderType.LIMIT_MAKER else EntryOrderType.MARKET,
    strictEntryFiltersEnabled = strictFilters ?: cur.strictEntryFiltersEnabled,
    trendPullbackEnabled = trendPullback ?: cur.trendPullbackEnabled,
    slAtrOverride = slAtrOverride,
    rrOverride = rrOverride,
    leverage = leverage ?: cur.leverage,
    riskPerTrade = riskPerTrade ?: cur.riskPerTrade,
    regimeRoutingEnabled = regimeRoutingEnabled ?: cur.regimeRoutingEnabled
)

internal fun mergePostTradeAuditConfig(cur: BotConfig, audit: AiPostTradeAudit): BotConfig = cur.copy(
    signalInterval = audit.suggestedInterval ?: cur.signalInterval,
    activeStrategies = audit.suggestedStrategies?.takeIf { it.isNotEmpty() } ?: cur.activeStrategies,
    entryOrderType = audit.suggestedMaker?.let { if (it) EntryOrderType.LIMIT_MAKER else EntryOrderType.MARKET } ?: cur.entryOrderType
)

private fun resetPresetBaseline(cur: BotConfig, preset: BotScenarioPreset): BotConfig = cur.copy(
    activeScenarioPreset = preset,
    fullAutoManageEnabled = false,
    dangerMarketMode = false,
    signalInterval = "15m",
    leverage = 3,
    riskPerTrade = java.math.BigDecimal("0.005"),
    maxOpenRiskPct = java.math.BigDecimal("0.020"),
    maxPortfolioMarginPct = java.math.BigDecimal("0.25"),
    maxMarginFraction = java.math.BigDecimal("0.25"),
    maxDailyLossPct = java.math.BigDecimal("0.01"),
    maxWeeklyLossPct = java.math.BigDecimal("0.03"),
    maxPortfolioBetaRiskPct = java.math.BigDecimal("0.03"),
    maxDrawdownPct = java.math.BigDecimal("0.06"),
    maxDailyTradesOverride = null,
    cooldownMinutesOverride = null,
    maxConsecutiveLosses = 3,
    maxSameSidePositions = 2,
    correlationPenalty = java.math.BigDecimal("0.6"),
    entryOrderType = EntryOrderType.LIMIT_MAKER,
    postOnlyMakerEnabled = true,
    marketFallbackOnTimeoutEnabled = false,
    regimeRoutingEnabled = true,
    strictEntryFiltersEnabled = false,
    trendPullbackEnabled = true,
    requireConsensus = false,
    btcMacroFilterEnabled = false,
    sessionFilterEnabled = false,
    timeStopBars = 14,
    breakevenEnabled = true,
    breakevenR = 1.25,
    partialTpEnabled = true,
    partialTpR = 1.0,
    trailingStopEnabled = true,
    smartScannerEnabled = true,
    makerTpEnabled = true,
    orderflowFilterEnabled = true,
    rsFundingGuardEnabled = true,
    runnerModeEnabled = false,
    freeRollRiskEnabled = false,
    slAtrOverride = null,
    rrOverride = null,
    maxCostROverride = null,
    skipIfSlExceedsCap = false,
    antiCrowdMode = false,
    smartMoneyMode = false,
    btcBetaMode = false,
    minAtrPctBase = 0.0004,
    maxAtrPctBase = 0.007,
    maxSlPct = 0.018,
    maxSpreadPct = 0.0010,
    maxFundingRateAbs = 0.0008,
    sessionPlaybookEnabled = false,
    crowdPainSignalsEnabled = false,
    earlyThesisDecayEnabled = false,
    pyramidingEnabled = false,
    banditWeightingEnabled = false,
    btcLeadLagEnabled = false,
    obiFilterEnabled = true,
    meanTargetExitEnabled = true,
    timeDecayRoiEnabled = false,
    leaderRotationEnabled = false,
    smartLadderEnabled = false,
    intrabarEntryEnabled = false
)

fun mergeScenarioPreset(cur: BotConfig, preset: BotScenarioPreset): BotConfig {
    val base = resetPresetBaseline(cur, preset)
    return when (preset) {
        BotScenarioPreset.AI_AUTO -> base.copy(
            intelligenceMode = BotIntelligenceMode.AI_HYBRID,
            aiAutoNewsGateEnabled = true,
            aiPreEntryFilterEnabled = true,
            aiPositionWatcherEnabled = true,
            aiAutoTunerEnabled = true,
            aiPostTradeCoachEnabled = true,
            aiFailOpenOnError = true,
            autoFallbackToPureOnLimit = true,
            regimeRoutingEnabled = true,
            smartScannerEnabled = true,
            riskPerTrade = java.math.BigDecimal("0.0040"),
            maxDailyLossPct = java.math.BigDecimal("0.02"),
            maxDrawdownPct = java.math.BigDecimal("0.06"),
            activeStrategies = setOf(
                StrategyId.TREND, StrategyId.MOMENTUM,
                StrategyId.MEAN_REVERSION, StrategyId.SQUEEZE
            )
        )
        BotScenarioPreset.CONSERVATIVE -> base.copy(
            riskPerTrade = java.math.BigDecimal("0.0025"),
            maxOpenRiskPct = java.math.BigDecimal("0.015"),
            maxPortfolioMarginPct = java.math.BigDecimal("0.20"),
            maxMarginFraction = java.math.BigDecimal("0.20"),
            activeStrategies = setOf(StrategyId.TREND, StrategyId.MOMENTUM, StrategyId.SQUEEZE, StrategyId.VWAP_REVERSION),
            strictEntryFiltersEnabled = true,
            btcMacroFilterEnabled = true,
            smartScannerEnabled = false,
            minAtrPctBase = 0.0005,
            maxAtrPctBase = 0.005,
            maxSlPct = 0.016,
            maxSpreadPct = 0.0008,
            maxFundingRateAbs = 0.0005
        )
        BotScenarioPreset.ACTIVE_OVERNIGHT -> base.copy(
            signalInterval = "15m",
            leverage = 3,
            riskPerTrade = java.math.BigDecimal("0.0035"),
            maxPortfolioMarginPct = java.math.BigDecimal("0.30"),
            maxMarginFraction = java.math.BigDecimal("0.30"),
            activeStrategies = setOf(
                StrategyId.TREND, StrategyId.MOMENTUM, StrategyId.MEAN_REVERSION,
                StrategyId.VWAP_REVERSION, StrategyId.LIQUIDITY_SWEEP, StrategyId.SQUEEZE
            ),
            entryOrderType = EntryOrderType.LIMIT_MAKER,
            postOnlyMakerEnabled = true,
            makerTpEnabled = true,
            marketFallbackOnTimeoutEnabled = false,
            orderflowFilterEnabled = true,
            smartScannerEnabled = true,
            slAtrOverride = 2.2,
            rrOverride = 1.75,
            breakevenR = 1.15,
            partialTpR = 1.25,
            maxCostROverride = 0.22,
            minAtrPctBase = 0.00025,
            maxSpreadPct = 0.0012
        )
        BotScenarioPreset.GROWTH_RUNNER -> base.copy(
            riskPerTrade = java.math.BigDecimal("0.0035"),
            maxOpenRiskPct = java.math.BigDecimal("0.025"),
            maxPortfolioMarginPct = java.math.BigDecimal("0.30"),
            maxMarginFraction = java.math.BigDecimal("0.30"),
            maxSameSidePositions = 3,
            activeStrategies = setOf(StrategyId.TREND, StrategyId.MOMENTUM, StrategyId.SQUEEZE, StrategyId.LIQUIDITY_SWEEP),
            strictEntryFiltersEnabled = true,
            btcMacroFilterEnabled = true,
            timeStopBars = 16,
            runnerModeEnabled = true,
            freeRollRiskEnabled = true,
            minAtrPctBase = 0.0005,
            maxAtrPctBase = 0.008,
            maxFundingRateAbs = 0.0006
        )
        BotScenarioPreset.DANGER_HUNTER -> base.copy(
            dangerMarketMode = true,
            signalInterval = "5m",
            riskPerTrade = java.math.BigDecimal("0.0030"),
            activeStrategies = setOf(
                StrategyId.VOLATILITY_SPIKE, StrategyId.LIQUIDITY_SWEEP,
                StrategyId.SQUEEZE, StrategyId.MOMENTUM, StrategyId.VWAP_REVERSION
            ),
            timeStopBars = 12,
            minAtrPctBase = 0.0006,
            maxAtrPctBase = 0.018,
            maxSlPct = 0.025,
            maxSpreadPct = 0.0018,
            maxFundingRateAbs = 0.0012
        )
        BotScenarioPreset.SCALP_HIGH_WR -> base.copy(
            signalInterval = "1m",
            riskPerTrade = java.math.BigDecimal("0.0045"),
            maxOpenRiskPct = java.math.BigDecimal("0.030"),
            maxPortfolioMarginPct = java.math.BigDecimal("0.35"),
            maxMarginFraction = java.math.BigDecimal("0.20"),
            maxDailyLossPct = java.math.BigDecimal("0.025"),
            maxSameSidePositions = 3,
            correlationPenalty = java.math.BigDecimal("0.85"),
            activeStrategies = setOf(
                StrategyId.TREND, StrategyId.MOMENTUM, StrategyId.SQUEEZE,
                StrategyId.MEAN_REVERSION, StrategyId.VWAP_REVERSION, StrategyId.LIQUIDITY_SWEEP
            ),
            marketFallbackOnTimeoutEnabled = false,
            timeStopBars = 15,
            breakevenR = 1.00,
            partialTpR = 1.10,
            rsFundingGuardEnabled = false,
            slAtrOverride = 1.80,
            rrOverride = 1.50,
            minAtrPctBase = 0.00025,
            maxAtrPctBase = 0.010,
            maxSpreadPct = 0.0012,
            maxFundingRateAbs = 0.0010
        )
        BotScenarioPreset.HYPER_SCALP -> base.copy(
            signalInterval = "5m",
            leverage = 4,
            riskPerTrade = java.math.BigDecimal("0.0035"),
            maxOpenRiskPct = java.math.BigDecimal("0.020"),
            maxPortfolioMarginPct = java.math.BigDecimal("0.30"),
            maxMarginFraction = java.math.BigDecimal("0.20"),
            maxDailyLossPct = java.math.BigDecimal("0.02"),
            maxDrawdownPct = java.math.BigDecimal("0.06"),
            maxDailyTradesOverride = 24,
            cooldownMinutesOverride = 15,
            maxConsecutiveLosses = 3,
            maxSameSidePositions = 2,
            correlationPenalty = java.math.BigDecimal("0.65"),
            activeStrategies = setOf(
                StrategyId.MEAN_REVERSION, StrategyId.VWAP_REVERSION,
                StrategyId.LIQUIDITY_SWEEP, StrategyId.SQUEEZE, StrategyId.TREND, StrategyId.MOMENTUM
            ),
            entryOrderType = EntryOrderType.LIMIT_MAKER,
            postOnlyMakerEnabled = true,
            makerTpEnabled = true,
            marketFallbackOnTimeoutEnabled = false,
            strictEntryFiltersEnabled = true,
            trendPullbackEnabled = true,
            requireConsensus = false,
            btcMacroFilterEnabled = true,
            sessionFilterEnabled = false,
            orderflowFilterEnabled = true,
            rsFundingGuardEnabled = true,
            runnerModeEnabled = false,
            freeRollRiskEnabled = false,
            timeStopBars = 18,
            breakevenR = 1.15,
            partialTpR = 1.30,
            slAtrOverride = 2.1,
            rrOverride = 1.85,
            maxCostROverride = 0.22,
            minAtrPctBase = 0.0003,
            maxAtrPctBase = 0.010,
            maxSpreadPct = 0.0010,
            maxFundingRateAbs = 0.0008,
            smartLadderEnabled = true,
            obiFilterEnabled = true,
            meanTargetExitEnabled = true,
            timeDecayRoiEnabled = false
        )
        BotScenarioPreset.SMALL_CAPITAL -> base.copy(
            signalInterval = "15m",
            riskPerTrade = java.math.BigDecimal("0.005"),
            maxOpenRiskPct = java.math.BigDecimal("0.01"),
            leverage = 3,
            maxMarginFraction = java.math.BigDecimal("0.30"),
            maxPortfolioMarginPct = java.math.BigDecimal("0.60"),
            maxSameSidePositions = 1,
            maxDailyLossPct = java.math.BigDecimal("0.03"),
            maxWeeklyLossPct = java.math.BigDecimal("0.07"),
            maxDrawdownPct = java.math.BigDecimal("0.15"),
            activeStrategies = setOf(StrategyId.TREND, StrategyId.LIQUIDITY_SWEEP),
            trendPullbackEnabled = true,
            strictEntryFiltersEnabled = true,
            regimeRoutingEnabled = true,
            entryOrderType = EntryOrderType.LIMIT_MAKER,
            marketFallbackOnTimeoutEnabled = false,
            maxCostROverride = 0.15,
            skipIfSlExceedsCap = true,
            slAtrOverride = null,
            rrOverride = null,
            breakevenR = 1.25,
            timeStopBars = 14,
            dangerMarketMode = false,
            runnerModeEnabled = false,
            freeRollRiskEnabled = false
        )
        BotScenarioPreset.ANTI_CROWD -> base.copy(
            signalInterval = "30m",
            leverage = 3,
            riskPerTrade = java.math.BigDecimal("0.0040"),
            maxOpenRiskPct = java.math.BigDecimal("0.015"),
            maxPortfolioMarginPct = java.math.BigDecimal("0.25"),
            maxMarginFraction = java.math.BigDecimal("0.25"),
            maxSameSidePositions = 1,
            maxDailyLossPct = java.math.BigDecimal("0.015"),
            maxWeeklyLossPct = java.math.BigDecimal("0.04"),
            maxDrawdownPct = java.math.BigDecimal("0.08"),
            activeStrategies = setOf(
                StrategyId.LIQUIDITY_SWEEP,
                StrategyId.VWAP_REVERSION,
                StrategyId.TREND,
                StrategyId.MEAN_REVERSION
            ),
            antiCrowdMode = true,
            strictEntryFiltersEnabled = true,
            trendPullbackEnabled = true,
            btcMacroFilterEnabled = true,
            regimeRoutingEnabled = true,
            entryOrderType = EntryOrderType.LIMIT_MAKER,
            postOnlyMakerEnabled = true,
            marketFallbackOnTimeoutEnabled = false,
            makerTpEnabled = true,
            orderflowFilterEnabled = true,
            rsFundingGuardEnabled = true,
            maxCostROverride = 0.15,
            skipIfSlExceedsCap = true,
            breakevenEnabled = true,
            breakevenR = 1.15,
            partialTpEnabled = true,
            partialTpR = 1.40,
            runnerModeEnabled = false,
            freeRollRiskEnabled = false,
            timeStopBars = 12,
            minAtrPctBase = 0.0005,
            maxAtrPctBase = 0.0075,
            maxSlPct = 0.028,
            maxSpreadPct = 0.0008,
            maxFundingRateAbs = 0.0005,
            dangerMarketMode = false
        )
        BotScenarioPreset.SMART_MONEY -> base.copy(
            signalInterval = "30m",
            leverage = 3,
            riskPerTrade = java.math.BigDecimal("0.0045"),
            maxOpenRiskPct = java.math.BigDecimal("0.018"),
            maxPortfolioMarginPct = java.math.BigDecimal("0.25"),
            maxMarginFraction = java.math.BigDecimal("0.25"),
            maxSameSidePositions = 2,
            maxDailyLossPct = java.math.BigDecimal("0.015"),
            maxWeeklyLossPct = java.math.BigDecimal("0.04"),
            maxDrawdownPct = java.math.BigDecimal("0.08"),
            activeStrategies = setOf(
                StrategyId.TREND,
                StrategyId.SQUEEZE,
                StrategyId.MOMENTUM
            ),
            smartMoneyMode = true,
            strictEntryFiltersEnabled = true,
            btcMacroFilterEnabled = true,
            regimeRoutingEnabled = true,
            entryOrderType = EntryOrderType.LIMIT_MAKER,
            postOnlyMakerEnabled = true,
            marketFallbackOnTimeoutEnabled = false,
            makerTpEnabled = true,
            orderflowFilterEnabled = true,
            rsFundingGuardEnabled = true,
            maxCostROverride = 0.15,
            skipIfSlExceedsCap = true,
            breakevenEnabled = true,
            breakevenR = 1.25,
            partialTpEnabled = true,
            partialTpR = 1.50,
            runnerModeEnabled = true,
            timeStopBars = 14,
            maxSlPct = 0.028,
            minAtrPctBase = 0.0005,
            maxAtrPctBase = 0.0080,
            maxSpreadPct = 0.0009,
            maxFundingRateAbs = 0.0006,
            dangerMarketMode = false
        )
        BotScenarioPreset.BTC_BETA -> base.copy(
            signalInterval = "30m",
            leverage = 3,
            riskPerTrade = java.math.BigDecimal("0.0045"),
            maxOpenRiskPct = java.math.BigDecimal("0.018"),
            maxPortfolioMarginPct = java.math.BigDecimal("0.25"),
            maxMarginFraction = java.math.BigDecimal("0.25"),
            maxPortfolioBetaRiskPct = java.math.BigDecimal("0.025"),
            maxSameSidePositions = 2,
            maxDailyLossPct = java.math.BigDecimal("0.015"),
            maxWeeklyLossPct = java.math.BigDecimal("0.04"),
            maxDrawdownPct = java.math.BigDecimal("0.08"),
            activeStrategies = setOf(
                StrategyId.TREND,
                StrategyId.MOMENTUM,
                StrategyId.SQUEEZE
            ),
            btcBetaMode = true,
            smartScannerEnabled = true,
            strictEntryFiltersEnabled = true,
            btcMacroFilterEnabled = true,
            regimeRoutingEnabled = true,
            entryOrderType = EntryOrderType.LIMIT_MAKER,
            postOnlyMakerEnabled = true,
            marketFallbackOnTimeoutEnabled = false,
            makerTpEnabled = true,
            orderflowFilterEnabled = true,
            rsFundingGuardEnabled = true,
            maxCostROverride = 0.15,
            skipIfSlExceedsCap = true,
            breakevenEnabled = true,
            breakevenR = 1.25,
            partialTpEnabled = true,
            partialTpR = 1.50,
            runnerModeEnabled = true,
            timeStopBars = 14,
            maxSlPct = 0.028,
            minAtrPctBase = 0.0005,
            maxAtrPctBase = 0.0080,
            maxSpreadPct = 0.0009,
            maxFundingRateAbs = 0.0006,
            dangerMarketMode = false
        )
        BotScenarioPreset.QUANT_ALPHA -> base.copy(
            signalInterval = "15m",
            leverage = 3,
            riskPerTrade = java.math.BigDecimal("0.0040"),
            maxOpenRiskPct = java.math.BigDecimal("0.018"),
            maxPortfolioMarginPct = java.math.BigDecimal("0.25"),
            maxMarginFraction = java.math.BigDecimal("0.20"),
            maxSameSidePositions = 2,
            maxDailyLossPct = java.math.BigDecimal("0.015"),
            maxWeeklyLossPct = java.math.BigDecimal("0.04"),
            maxDrawdownPct = java.math.BigDecimal("0.08"),
            activeStrategies = setOf(
                StrategyId.TREND, StrategyId.MOMENTUM, StrategyId.MEAN_REVERSION,
                StrategyId.VWAP_REVERSION, StrategyId.LIQUIDITY_SWEEP, StrategyId.SQUEEZE,
                StrategyId.SESSION_ORB, StrategyId.PAIR_SPREAD
            ),
            entryOrderType = EntryOrderType.LIMIT_MAKER,
            postOnlyMakerEnabled = true,
            makerTpEnabled = true,
            marketFallbackOnTimeoutEnabled = false,
            orderflowFilterEnabled = true,
            rsFundingGuardEnabled = true,
            regimeRoutingEnabled = true,
            strictEntryFiltersEnabled = true,
            trendPullbackEnabled = true,
            runnerModeEnabled = true,
            freeRollRiskEnabled = true,
            breakevenEnabled = true,
            breakevenR = 1.0,
            partialTpEnabled = true,
            partialTpR = 1.25,
            maxCostROverride = 0.20,
            timeStopBars = 12,
            sessionPlaybookEnabled = true,
            crowdPainSignalsEnabled = true,
            earlyThesisDecayEnabled = true,
            pyramidingEnabled = true,
            banditWeightingEnabled = true,
            btcLeadLagEnabled = true,
            obiFilterEnabled = true,
            meanTargetExitEnabled = true,
            timeDecayRoiEnabled = true,
            leaderRotationEnabled = true,
            smartLadderEnabled = false
        )
    }
}



internal suspend fun runBacktestWithFunding(
    localStore: LocalBotStore,
    client: BinanceFuturesClient,
    btConfig: BacktestConfig,
    onProgress: (Float, String) -> Unit
): com.nexo.binance.core.model.BacktestResult {
    val (candles, fundingMap) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val loaded = loadCandlesForBacktest(localStore, btConfig, onProgress)
        val endMs = System.currentTimeMillis()
        val startMs = endMs - btConfig.days * 86_400_000L
        val tel = com.nexo.binance.core.data.network.BinanceTelemetryClient(client)
        val funding = btConfig.symbols.associateWith { sym -> tel.fetchFundingHistory(sym, startMs, endMs) }
        loaded to funding
    }
    return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        com.nexo.binance.core.engine.BacktestEngine.run(btConfig, candles, fundingMap, onProgress)
    }
}

internal suspend fun runUnifiedBacktestWithFunding(
    localStore: LocalBotStore,
    client: BinanceFuturesClient,
    btConfig: BacktestConfig,
    onProgress: (Float, String) -> Unit
): Pair<com.nexo.binance.core.model.BacktestResult, List<com.nexo.binance.core.model.SignalAuditRecord>> {
    val (candles, fundingMap) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val loaded = loadCandlesForBacktest(localStore, btConfig, onProgress)
        val endMs = System.currentTimeMillis()
        val startMs = endMs - btConfig.days * 86_400_000L
        val tel = com.nexo.binance.core.data.network.BinanceTelemetryClient(client)
        val funding = btConfig.symbols.associateWith { sym -> tel.fetchFundingHistory(sym, startMs, endMs) }
        loaded to funding
    }
    return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        com.nexo.binance.core.engine.UnifiedBacktestRunner.run(btConfig, candles, fundingMap, onProgress)
    }
}

internal suspend fun runGridSearchWithCache(
    localStore: LocalBotStore,
    btConfig: BacktestConfig,
    onProgress: (Float, String) -> Unit
): List<com.nexo.binance.core.model.BacktestGridCandidate> {
    val candles = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        loadCandlesForBacktest(localStore, btConfig, onProgress)
    }
    return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        com.nexo.binance.core.engine.BacktestEngine.runGridSearch(btConfig, candles, onProgress)
    }
}

internal suspend fun runBatchBenchmarkWithFunding(
    localStore: LocalBotStore,
    client: BinanceFuturesClient,
    type: com.nexo.binance.core.model.BacktestBenchmarkType,
    btConfig: BacktestConfig,
    onProgress: (Float, String) -> Unit
): List<com.nexo.binance.core.model.BacktestBenchmarkEntry> {
    val (candles, fundingMap) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val loaded = loadCandlesForBacktest(localStore, btConfig) { p, msg -> onProgress(p * 0.25f, msg) }
        val endMs = System.currentTimeMillis()
        val startMs = endMs - btConfig.days * 86_400_000L
        val tel = com.nexo.binance.core.data.network.BinanceTelemetryClient(client)
        val funding = btConfig.symbols.associateWith { sym -> tel.fetchFundingHistory(sym, startMs, endMs) }
        loaded to funding
    }
    return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        com.nexo.binance.core.engine.BacktestEngine.runBatchBenchmark(
            type = type,
            baseConfig = btConfig,
            candlesBySymbol = candles,
            fundingRatesBySymbol = fundingMap,
            presetMerger = ::mergeScenarioPreset,
            onProgress = { p, msg -> onProgress(0.25f + p * 0.75f, msg) }
        )
    }
}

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

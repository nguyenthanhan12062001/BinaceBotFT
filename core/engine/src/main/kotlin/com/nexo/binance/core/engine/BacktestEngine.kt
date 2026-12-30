package com.nexo.binance.core.engine

import com.nexo.binance.core.common.Indicators
import com.nexo.binance.core.model.BacktestBenchmarkEntry
import com.nexo.binance.core.model.BacktestBenchmarkType
import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BacktestExitMode
import com.nexo.binance.core.model.BacktestGridCandidate
import com.nexo.binance.core.model.BacktestMode
import com.nexo.binance.core.model.BacktestPeriodStats
import com.nexo.binance.core.model.BacktestResult
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotScenarioPreset
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.EquityPoint
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Aligned backtest simulator sharing RegimeRouter, conservative loss/win fee split,
 * margin-capped sizing, daily/weekly/drawdown risk limits, timestamp-aligned multi-symbol
 * bars, SL-before-time-stop, no same-bar trailing lookahead, 3-way Train/Validation/LockedTest
 * split, +50% cost stress check, exit mode comparisons, and filter ablation.
 */
object BacktestEngine {

    private val shortDateFmt = SimpleDateFormat("dd/MM/yyyy", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    private fun fmtDate(ms: Long): String = synchronized(shortDateFmt) { shortDateFmt.format(Date(ms)) }

    private data class SimTrade(
        val side: PositionSide,
        val strategyId: StrategyId,
        var entry: Double,
        var stop: Double,
        var target: Double,
        val slPct: Double,
        val riskFraction: Double,
        var notionalUsdt: Double,
        var breakevenMoved: Boolean,
        var partialTaken: Boolean,
        var sizeFraction: Double,
        var anchorPrice: Double,
        val openTimeMs: Long,
        val openBarMs: Long,
        var barsHeld: Int = 0,
        var partialRealizedPnl: Double = 0.0,
        val regime: String = "",
        var pyramidCount: Int = 0,
        var dcaCount: Int = 0,
        var lastDcaIdx: Int = -1
    )

    private data class PendingLimitOrder(
        val side: PositionSide,
        val strategyId: StrategyId,
        val limitPrice: Double,
        val slPct: Double,
        val tpPct: Double,
        val riskFraction: Double,
        val notionalUsdt: Double,
        val placedAtIdx: Int,
        val expiresAtIdx: Int,
        val regime: String = ""
    )

    suspend fun run(
        config: BacktestConfig,
        candlesBySymbol: Map<String, List<Candle>>,
        fundingRatesBySymbol: Map<String, List<Pair<Long, Double>>> = emptyMap(),
        onProgress: (Float, String) -> Unit
    ): BacktestResult = withContext(Dispatchers.Default) {
        val primaryBotCfg = config.botConfig.copy(
            signalInterval = config.signalInterval,
            entryOrderType = if (config.useMakerFee) EntryOrderType.LIMIT_MAKER else EntryOrderType.MARKET
        )
        val altBotCfg = primaryBotCfg.copy(
            entryOrderType = if (config.useMakerFee) EntryOrderType.MARKET else EntryOrderType.LIMIT_MAKER
        )
        val stressBotCfg = primaryBotCfg.copy(
            feeRate = primaryBotCfg.feeRate.multiply(java.math.BigDecimal("1.5")),
            makerFeeRate = primaryBotCfg.makerFeeRate.multiply(java.math.BigDecimal("1.5")),
            slippageRate = primaryBotCfg.slippageRate.multiply(java.math.BigDecimal("1.5"))
        )

        val sharedBeta = InstitutionalRisk.computeBetaMap(candlesBySymbol)
        val primary = runSingle(config.copy(botConfig = primaryBotCfg), candlesBySymbol, fundingRatesBySymbol = fundingRatesBySymbol, precomputedBetaMap = sharedBeta) { p, msg ->
            onProgress(p * 0.72f, msg)
        }
        onProgress(0.76f, if (config.useMakerFee) "Comparing Taker fee…" else "Comparing Maker fee…")
        val alt = runSingle(config.copy(botConfig = altBotCfg), candlesBySymbol, fundingRatesBySymbol = fundingRatesBySymbol, precomputedBetaMap = sharedBeta) { _, _ -> }
        onProgress(0.90f, "Stress test (+50% fees & slippage)…")
        val stress = runSingle(config.copy(botConfig = stressBotCfg), candlesBySymbol, fundingRatesBySymbol = fundingRatesBySymbol, precomputedBetaMap = sharedBeta) { _, _ -> }
        val stressPos = (stress.lockedTestStats?.totalReturnPct ?: stress.outOfSample.totalReturnPct) > 0.0
        onProgress(1.0f, "Backtest complete")
        primary.copy(
            altFeeInSample = alt.inSample,
            altFeeOutOfSample = alt.outOfSample,
            stressTestPositive = stressPos
        )
    }

    suspend fun runGridSearch(
        config: BacktestConfig,
        candlesBySymbol: Map<String, List<Candle>>,
        onProgress: (Float, String) -> Unit
    ): List<BacktestGridCandidate> = withContext(Dispatchers.Default) {
        val baseProfile = config.botConfig.activeProfile
        val sharedBeta = InstitutionalRisk.computeBetaMap(candlesBySymbol)
        val combos = listOf(
            GridSpec(baseProfile.slAtr, baseProfile.rr, strict = true, pullback = false, maker = config.useMakerFee),
            GridSpec(baseProfile.slAtr, baseProfile.rr, strict = false, pullback = false, maker = config.useMakerFee),
            GridSpec(baseProfile.slAtr, baseProfile.rr + 0.4, strict = true, pullback = true, maker = config.useMakerFee),
            GridSpec(baseProfile.slAtr + 0.5, baseProfile.rr, strict = true, pullback = false, maker = true),
            GridSpec(baseProfile.slAtr + 0.5, baseProfile.rr + 0.4, strict = true, pullback = true, maker = true),
            GridSpec(max(1.8, baseProfile.slAtr - 0.4), baseProfile.rr, strict = true, pullback = false, maker = true)
        )
        val out = mutableListOf<BacktestGridCandidate>()
        combos.forEachIndexed { idx, spec ->
            coroutineContext.ensureActive()
            onProgress((idx.toFloat() / combos.size).coerceIn(0f, 0.99f), "Grid ${idx + 1}/${combos.size}…")
            val botCfg = config.botConfig.copy(
                signalInterval = config.signalInterval,
                strictEntryFiltersEnabled = spec.strict,
                trendPullbackEnabled = spec.pullback,
                entryOrderType = if (spec.maker) EntryOrderType.LIMIT_MAKER else EntryOrderType.MARKET
            )
            val res = runSingle(
                config = config.copy(useMakerFee = spec.maker, botConfig = botCfg),
                candlesBySymbol = candlesBySymbol,
                slAtrOverride = spec.slAtr,
                rrOverride = spec.rr,
                precomputedBetaMap = sharedBeta
            ) { _, _ -> }
            // 2.2: Rank by VALIDATION window, NOT locked out-of-sample test set!
            val valStats = res.validationStats ?: res.outOfSample
            val score = if (valStats.trades < 5) {
                -999.0
            } else {
                val trialPenalty = kotlin.math.ln(combos.size.toDouble().coerceAtLeast(2.0)) * 0.2
                valStats.profitFactor * 2.0 + valStats.totalReturnPct - valStats.maxDrawdownPct * 0.5 - trialPenalty
            }
            val label = buildString {
                append("SL ${String.format(Locale.US, "%.1f", spec.slAtr)}×")
                append(" • RR ${String.format(Locale.US, "%.1f", spec.rr)}")
                if (spec.strict) append(" • Strict") else append(" • Raw")
                if (spec.pullback) append(" • PB")
                append(if (spec.maker) " • MKR" else " • TKR")
            }
            out += BacktestGridCandidate(
                label = label,
                slAtr = spec.slAtr,
                rr = spec.rr,
                strictFilters = spec.strict,
                pullback = spec.pullback,
                useMakerFee = spec.maker,
                outOfSample = res.lockedTestStats ?: res.outOfSample,
                score = score
            )
        }
        onProgress(1f, "Grid complete (${combos.size} combos tested)")
        out.sortedByDescending { it.score }.take(3)
    }

    private data class GridSpec(
        val slAtr: Double,
        val rr: Double,
        val strict: Boolean,
        val pullback: Boolean,
        val maker: Boolean
    )

    private data class BenchmarkSpec(
        val id: String,
        val title: String,
        val subtitle: String,
        val preset: BotScenarioPreset?,
        val btConfig: BacktestConfig
    )

    suspend fun runBatchBenchmark(
        type: BacktestBenchmarkType,
        baseConfig: BacktestConfig,
        candlesBySymbol: Map<String, List<Candle>>,
        fundingRatesBySymbol: Map<String, List<Pair<Long, Double>>> = emptyMap(),
        presetMerger: (BotConfig, BotScenarioPreset) -> BotConfig,
        onProgress: (Float, String) -> Unit
    ): List<BacktestBenchmarkEntry> = withContext(Dispatchers.Default) {
        val specs = buildBenchmarkSpecs(type, baseConfig, presetMerger)
        val entries = mutableListOf<BacktestBenchmarkEntry>()
        val sharedBeta = InstitutionalRisk.computeBetaMap(candlesBySymbol)
        val seriesCache = mutableMapOf<String, PreparedSeries>()
        specs.forEachIndexed { idx, spec ->
            coroutineContext.ensureActive()
            val baseProg = idx.toFloat() / specs.size.coerceAtLeast(1)
            onProgress(baseProg.coerceIn(0f, 0.99f), "Benchmark ${idx + 1}/${specs.size}: ${spec.title}…")
            val primaryBotCfg = spec.btConfig.botConfig.copy(
                signalInterval = spec.btConfig.signalInterval,
                entryOrderType = if (spec.btConfig.useMakerFee) EntryOrderType.LIMIT_MAKER else EntryOrderType.MARKET
            )
            val runCfg = spec.btConfig.copy(botConfig = primaryBotCfg)
            val res = runSingle(
                runCfg, candlesBySymbol, fundingRatesBySymbol = fundingRatesBySymbol,
                precomputedBetaMap = sharedBeta, seriesCache = seriesCache
            ) { _, _ -> }
            yield()
            val stressCfg = primaryBotCfg.copy(
                feeRate = primaryBotCfg.feeRate.multiply(java.math.BigDecimal("1.5")),
                makerFeeRate = primaryBotCfg.makerFeeRate.multiply(java.math.BigDecimal("1.5")),
                slippageRate = primaryBotCfg.slippageRate.multiply(java.math.BigDecimal("1.5"))
            )
            val stressRes = runSingle(
                runCfg.copy(botConfig = stressCfg), candlesBySymbol, fundingRatesBySymbol = fundingRatesBySymbol,
                precomputedBetaMap = sharedBeta, seriesCache = seriesCache
            ) { _, _ -> }
            val stressPos = (stressRes.lockedTestStats?.totalReturnPct ?: stressRes.outOfSample.totalReturnPct) > 0.0
            val oos = res.lockedTestStats ?: res.outOfSample
            val fullRes = res.copy(stressTestPositive = stressPos)
            val tradeBonus = if (oos.trades >= 10) 0.5 else if (oos.trades >= 5) 0.0 else -50.0
            val stressBonus = if (stressPos) 1.5 else -1.0
            val score = if (oos.trades == 0) {
                -999.0
            } else {
                oos.profitFactor * 2.0 + oos.totalReturnPct - oos.maxDrawdownPct * 0.6 +
                    res.quantMetrics.sharpeRatio * 0.4 + tradeBonus + stressBonus
            }
            entries += BacktestBenchmarkEntry(
                id = spec.id,
                title = spec.title,
                subtitle = spec.subtitle,
                preset = spec.preset,
                btConfig = runCfg,
                outOfSample = oos,
                sharpeRatio = res.quantMetrics.sharpeRatio,
                stressPositive = stressPos,
                score = score,
                result = fullRes
            )
        }
        onProgress(1f, "Benchmark complete (${specs.size} scenarios)")
        entries.sortedByDescending { it.score }
    }

    private data class PreparedSeries(
        val bucketMs: Long,
        val subBarsBySymBucket: Map<String, Map<Long, List<Candle>>>,
        val signalSeriesBySym: Map<String, List<com.nexo.binance.core.model.AnalyzedCandle>>,
        val signalIndexBySymTime: Map<String, Map<Long, Int>>,
        val trendSeriesBySym: Map<String, List<com.nexo.binance.core.model.TrendCandle>>,
        val btcSignalSeries: List<com.nexo.binance.core.model.AnalyzedCandle>?,
        val btcSignalIndexByTime: Map<Long, Int>?,
        val btcTrendSeries: List<com.nexo.binance.core.model.TrendCandle>?
    )

    private fun latestTrendWindow(
        list: List<com.nexo.binance.core.model.TrendCandle>?,
        maxCloseTimeMs: Long,
        limit: Int
    ): List<com.nexo.binance.core.model.TrendCandle>? {
        if (list.isNullOrEmpty()) return null
        var lo = 0
        var hi = list.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (list[mid].candle.closeTimeMs <= maxCloseTimeMs) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (ans < 0) return emptyList()
        val from = max(0, ans - limit + 1)
        return list.subList(from, ans + 1)
    }

    private fun buildBenchmarkSpecs(
        type: BacktestBenchmarkType,
        base: BacktestConfig,
        presetMerger: (BotConfig, BotScenarioPreset) -> BotConfig
    ): List<BenchmarkSpec> = when (type) {
        BacktestBenchmarkType.PRESETS -> listOf(
            BotScenarioPreset.CONSERVATIVE to "An toàn",
            BotScenarioPreset.ACTIVE_OVERNIGHT to "Đêm / Sideway",
            BotScenarioPreset.GROWTH_RUNNER to "Gồng sóng",
            BotScenarioPreset.HYPER_SCALP to "Siêu lướt 5m",
            BotScenarioPreset.DANGER_HUNTER to "Săn biến động",
            BotScenarioPreset.ANTI_CROWD to "Anti-Crowd",
            BotScenarioPreset.SMART_MONEY to "Smart Money",
            BotScenarioPreset.QUANT_ALPHA to "Alpha Thích Ứng"
        ).map { (preset, label) ->
            val merged = presetMerger(base.botConfig, preset)
            val isMaker = merged.entryOrderType == EntryOrderType.LIMIT_MAKER
            val cfg = base.copy(
                mode = BacktestMode.PORTFOLIO,
                signalInterval = merged.signalInterval,
                strategies = merged.activeStrategies,
                useMakerFee = isMaker,
                botConfig = merged
            )
            BenchmarkSpec(
                id = "preset_${preset.id}",
                title = label,
                subtitle = "${merged.signalInterval} • ${merged.leverage}x • ${if (isMaker) "Maker" else "Taker"} • ${merged.activeStrategies.size} strat",
                preset = preset,
                btConfig = cfg
            )
        }
        BacktestBenchmarkType.TIMEFRAMES -> listOf("1m", "5m", "15m", "30m", "1h").map { iv ->
            val nextBot = base.botConfig.copy(signalInterval = iv)
            val prof = nextBot.activeProfile
            BenchmarkSpec(
                id = "tf_$iv",
                title = "Khung $iv",
                subtitle = "Trend ${prof.trendInterval} • SL ${prof.slAtr}× • RR ${prof.rr} • ${if (base.useMakerFee) "Maker" else "Taker"}",
                preset = null,
                btConfig = base.copy(signalInterval = iv, botConfig = nextBot)
            )
        }
        BacktestBenchmarkType.STRATEGIES -> {
            val allReal = StrategyId.entries.filter { it != StrategyId.EXTERNAL }
            val singles = allReal.map { sid ->
                val cfg = base.copy(
                    mode = BacktestMode.PORTFOLIO,
                    strategies = setOf(sid),
                    botConfig = base.botConfig.copy(
                        activeStrategies = setOf(sid),
                        regimeRoutingEnabled = false
                    )
                )
                BenchmarkSpec(
                    id = "strat_${sid.id}",
                    title = sid.displayLabel,
                    subtitle = "${base.signalInterval} • Đơn lẻ (${sid.shortCode}) • ${if (base.useMakerFee) "Maker" else "Taker"}",
                    preset = null,
                    btConfig = cfg
                )
            }
            val portfolioSpec = BenchmarkSpec(
                id = "strat_all",
                title = "Hợp nhất (Regime)",
                subtitle = "${base.signalInterval} • ${base.strategies.size} chiến lược • Regime ON",
                preset = null,
                btConfig = base.copy(botConfig = base.botConfig.copy(regimeRoutingEnabled = true))
            )
            singles + portfolioSpec
        }
        BacktestBenchmarkType.MODES -> listOf(
            BenchmarkSpec(
                id = "mode_def_maker",
                title = "Default + Maker",
                subtitle = "BE + Partial + Trail • Maker 0.02%",
                preset = null,
                btConfig = base.copy(useMakerFee = true, exitMode = BacktestExitMode.DEFAULT)
            ),
            BenchmarkSpec(
                id = "mode_def_taker",
                title = "Default + Taker",
                subtitle = "BE + Partial + Trail • Taker 0.05%",
                preset = null,
                btConfig = base.copy(useMakerFee = false, exitMode = BacktestExitMode.DEFAULT)
            ),
            BenchmarkSpec(
                id = "mode_fixed_tp",
                title = "Fixed TP (Không dời BE)",
                subtitle = "Giữ nguyên SL/TP gốc • Maker",
                preset = null,
                btConfig = base.copy(useMakerFee = true, exitMode = BacktestExitMode.FIXED_TP)
            ),
            BenchmarkSpec(
                id = "mode_trail",
                title = "Trailing Only",
                subtitle = "Chốt theo ATR bám xu hướng • Maker",
                preset = null,
                btConfig = base.copy(useMakerFee = true, exitMode = BacktestExitMode.TRAILING_ONLY)
            ),
            BenchmarkSpec(
                id = "mode_no_partial",
                title = "No Partial (Gồng hết)",
                subtitle = "BE + Trail, không cắt nửa • Maker",
                preset = null,
                btConfig = base.copy(useMakerFee = true, exitMode = BacktestExitMode.NO_PARTIAL)
            ),
            BenchmarkSpec(
                id = "mode_no_regime",
                title = "Tắt lọc Regime (Ablation)",
                subtitle = "Bỏ RegimeRouter để đo hiệu quả lọc",
                preset = null,
                btConfig = base.copy(ablationSkipFilters = setOf("regime"))
            )
        )
    }

    private suspend fun runSingle(
        config: BacktestConfig,
        candlesBySymbol: Map<String, List<Candle>>,
        slAtrOverride: Double? = null,
        rrOverride: Double? = null,
        fundingRatesBySymbol: Map<String, List<Pair<Long, Double>>> = emptyMap(),
        precomputedBetaMap: Map<String, Double>? = null,
        seriesCache: MutableMap<String, PreparedSeries>? = null,
        onProgress: (Float, String) -> Unit
    ): BacktestResult {
        val profile = config.botConfig.activeProfile
        val strategies = StrategyRegistry.build(config.strategies)
        val winCost = SizingUtils.winRoundTripCost(config.botConfig).toDouble()
        val lossCost = SizingUtils.lossRoundTripCost(config.botConfig).toDouble()

        val primarySymbol = config.symbols.firstOrNull() ?: "BTCUSDT"
        val raw1mMap = candlesBySymbol.filterKeys { it in config.symbols }
        val totalCandles = raw1mMap.values.sumOf { it.size }

        onProgress(0.15f, "Computing indicators (${profile.signalInterval} → ${profile.trendInterval})")
        val trendMinutes = when (profile.trendInterval) {
            "5m" -> 5
            "30m" -> 30
            "1h" -> 60
            "4h" -> 240
            "1d" -> 1440
            else -> 60
        }

        val cacheKey = "${config.symbols.sorted().joinToString(",")}|${profile.intervalMinutes}|$trendMinutes"
        val prepared = seriesCache?.get(cacheKey) ?: run {
            val bMs = profile.intervalMinutes.coerceAtLeast(1) * 60_000L
            val subBuckets = raw1mMap.mapValues { (_, list) ->
                list.groupBy { it.openTimeMs / bMs }
            }
            val sigSeries = raw1mMap.mapValues { (_, list) ->
                Indicators.analyzeSignal(Indicators.resample(list, profile.intervalMinutes))
            }
            val sigIndex = sigSeries.mapValues { (_, list) ->
                list.withIndex().associate { (idx, ac) -> ac.candle.openTimeMs to idx }
            }
            val trSeries = raw1mMap.mapValues { (_, list) ->
                Indicators.analyzeTrend(Indicators.resample(list, trendMinutes))
            }
            val btcAll = candlesBySymbol["BTCUSDT"]
            val btcSig = sigSeries["BTCUSDT"]
                ?: btcAll?.let { Indicators.analyzeSignal(Indicators.resample(it, profile.intervalMinutes)) }
            val btcSigIdx = sigIndex["BTCUSDT"]
                ?: btcSig?.withIndex()?.associate { (idx, ac) -> ac.candle.openTimeMs to idx }
            val btcTr = trSeries["BTCUSDT"]
                ?: btcAll?.let { Indicators.analyzeTrend(Indicators.resample(it, trendMinutes)) }
            PreparedSeries(bMs, subBuckets, sigSeries, sigIndex, trSeries, btcSig, btcSigIdx, btcTr).also {
                seriesCache?.put(cacheKey, it)
            }
        }
        val bucketMs = prepared.bucketMs
        val subBarsBySymBucket = prepared.subBarsBySymBucket
        val signalSeriesBySym = prepared.signalSeriesBySym
        val signalIndexBySymTime = prepared.signalIndexBySymTime
        val trendSeriesBySym = prepared.trendSeriesBySym
        val btcSignalSeries = prepared.btcSignalSeries
        val btcSignalIndexByTime = prepared.btcSignalIndexByTime
        val btcTrendSeries = prepared.btcTrendSeries
        val betaMapAll = precomputedBetaMap ?: InstitutionalRisk.computeBetaMap(candlesBySymbol)

        coroutineContext.ensureActive()
        val primarySignal = signalSeriesBySym[primarySymbol].orEmpty()
        val n = primarySignal.size
        if (n < 60 || strategies.isEmpty()) {
            val empty = BacktestPeriodStats(0, 0.0, 0.0, 0.0, 0.0)
            return BacktestResult(config, empty, empty, emptyList(), emptyList(), totalCandles, dataRangeLabel = "Insufficient candles")
        }

        val rangeLabel = "${fmtDate(primarySignal.first().candle.openTimeMs)} → ${fmtDate(primarySignal.last().candle.closeTimeMs)}"
        val activeSymbols = if (config.mode == BacktestMode.SINGLE) listOf(primarySymbol) else signalSeriesBySym.keys.toList()
        val activeStrats = if (config.mode == BacktestMode.SINGLE) listOf(strategies.first()) else strategies
        val cooldownBars = max(1, config.botConfig.cooldownMinutes / profile.intervalMinutes)
        val maxSameSide = config.botConfig.maxSameSidePositions
        val maxDailyTrades = config.botConfig.maxDailyTrades
        val maxOpenRiskPct = config.botConfig.maxOpenRiskPct?.toDouble() ?: 0.02
        val maxDailyLossPct = config.botConfig.maxDailyLossPct.toDouble()
        val maxDrawdownPct = config.botConfig.maxDrawdownPct.toDouble()

        val skipFilters = config.ablationSkipFilters
        val useRegime = config.botConfig.regimeRoutingEnabled && "regime" !in skipFilters
        val useSession = config.botConfig.sessionFilterEnabled && "session" !in skipFilters
        val useBtcMacro = config.botConfig.btcMacroFilterEnabled && "btc_macro" !in skipFilters
        val useCostR = "cost_r" !in skipFilters

        val allowBreakeven = config.botConfig.breakevenEnabled && config.exitMode != BacktestExitMode.FIXED_TP
        val allowPartial = config.botConfig.partialTpEnabled && config.exitMode == BacktestExitMode.DEFAULT
        val allowTrailing = config.botConfig.trailingStopEnabled && (config.exitMode == BacktestExitMode.DEFAULT || config.exitMode == BacktestExitMode.TRAILING_ONLY || config.exitMode == BacktestExitMode.NO_PARTIAL)

        var equity = config.startBalance
        var peak = equity
        var dayStartEquity = equity
        val regimeState = RegimeRouter.State()
        val banditTracker = BanditStrategyTracker()
        val openPositions = mutableMapOf<String, SimTrade>()
        val pendingLimits = mutableMapOf<String, PendingLimitOrder>()
        val allPnls = mutableListOf<Pair<Int, Double>>()
        val equityCurve = ArrayList<EquityPoint>(n / 2 + 4)
        val buyAndHoldCurve = ArrayList<EquityPoint>(n / 2 + 4)
        val firstClose = primarySignal.first().candle.close
        var consecutiveLosses = 0
        var cooldownUntilIdx = -1
        val symStratLossStreak = mutableMapOf<String, Int>()
        val symStratCooldownUntil = mutableMapOf<String, Int>()
        var currentDay = -1L
        var tradesToday = 0
        var skippedCount = 0

        val startIdx = 40
        for (i in startIdx until n) {
            if (i % 50 == 0) {
                yield()
                val pct = 0.2f + 0.7f * ((i - startIdx).toFloat() / max(1, n - startIdx))
                onProgress(pct, if (config.mode == BacktestMode.PORTFOLIO) "Simulating aligned engine…" else "Simulating strategy…")
            }

            val barTime = primarySignal[i].candle.openTimeMs
            val day = barTime / 86_400_000L
            if (day != currentDay) {
                currentDay = day
                dayStartEquity = equity
                tradesToday = 0
            }

            // 0. Process pending post-only maker limit orders: fill strictly if price trades THROUGH limit
            val justFilledCutoffs = mutableMapOf<String, Long?>()
            for (sym in pendingLimits.keys.toList()) {
                val pending = pendingLimits[sym] ?: continue
                if (i > pending.expiresAtIdx || sym in openPositions) {
                    pendingLimits.remove(sym)
                    continue
                }
                val series = signalSeriesBySym[sym] ?: continue
                val symIdx = signalIndexBySymTime[sym]?.get(barTime) ?: continue
                val bar = series[symIdx].candle
                val filled = if (pending.side == PositionSide.LONG) bar.low < pending.limitPrice else bar.high > pending.limitPrice
                if (filled) {
                    val subBars1m = subBarsBySymBucket[sym]?.get(bar.openTimeMs / bucketMs).orEmpty()
                    val fillSub = if (subBars1m.size >= 2) {
                        subBars1m.firstOrNull { mb ->
                            if (pending.side == PositionSide.LONG) mb.low < pending.limitPrice else mb.high > pending.limitPrice
                        }
                    } else null
                    val dir = if (pending.side == PositionSide.LONG) 1.0 else -1.0
                    val stop = pending.limitPrice * (1.0 - pending.slPct * dir)
                    val target = if (config.exitMode == BacktestExitMode.TRAILING_ONLY) {
                        pending.limitPrice * (1.0 + pending.slPct * 10.0 * dir)
                    } else {
                        pending.limitPrice * (1.0 + pending.tpPct * dir)
                    }
                    openPositions[sym] = SimTrade(
                        side = pending.side, strategyId = pending.strategyId, entry = pending.limitPrice, stop = stop, target = target,
                        slPct = pending.slPct, riskFraction = pending.riskFraction, notionalUsdt = pending.notionalUsdt,
                        breakevenMoved = false, partialTaken = false, sizeFraction = 1.0,
                        anchorPrice = pending.limitPrice, openTimeMs = fillSub?.closeTimeMs ?: bar.closeTimeMs, openBarMs = barTime,
                        regime = pending.regime
                    )
                    justFilledCutoffs[sym] = fillSub?.openTimeMs
                    tradesToday++
                    pendingLimits.remove(sym)
                }
            }

            // 1. Check exits on all open positions using timestamp-aligned bars (2.4)
            for (sym in openPositions.keys.toList()) {
                val series = signalSeriesBySym[sym] ?: continue
                val symIdx = signalIndexBySymTime[sym]?.get(barTime) ?: continue
                val ac = series[symIdx]
                val bar = ac.candle
                val t = openPositions[sym] ?: continue
                val justFilled = sym in justFilledCutoffs
                if (!justFilled && bar.openTimeMs <= t.openBarMs) continue
                if (!justFilled) t.barsHeld++
                val dir = if (t.side == PositionSide.LONG) 1.0 else -1.0

                // 2.4: Check SL/TP FIRST against bar extremes BEFORE updating trailing stop or time-stop!
                val subBars1m = subBarsBySymBucket[sym]?.get(bar.openTimeMs / bucketMs).orEmpty()
                val barHit = if (justFilled) {
                    val fillCutoff = justFilledCutoffs[sym]
                    if (fillCutoff != null && subBars1m.size >= 2) {
                        subBars1m.filter { it.openTimeMs >= fillCutoff }.firstNotNullOfOrNull { mb ->
                            val lo = if (mb.openTimeMs == fillCutoff) t.entry.coerceAtMost(mb.open) else mb.open
                            SizingUtils.resolveCandleExit(t.side, lo, mb.high, mb.low, t.stop, t.target)
                        }
                    } else {
                        val slTriggered = if (t.side == PositionSide.LONG) bar.low <= t.stop else bar.high >= t.stop
                        if (slTriggered) "stop_loss" to t.stop else null
                    }
                } else {
                    val intraHit = if (subBars1m.size >= 2) {
                        subBars1m.firstNotNullOfOrNull { mb -> SizingUtils.resolveCandleExit(t.side, mb.open, mb.high, mb.low, t.stop, t.target) }
                    } else null
                    intraHit ?: SizingUtils.resolveCandleExit(t.side, bar.open, bar.high, bar.low, t.stop, t.target)
                }

                val favPct = ((bar.close / t.entry) - 1.0) * dir
                val curRForDecay = if (t.slPct > 0.0) favPct / t.slPct else 0.0
                val isDecayEligible = t.strategyId.exitGroup == com.nexo.binance.core.model.StrategyExitGroup.TREND_FOLLOWING
                val weakVol = ac.volumeAvg?.let { it > 0.0 && bar.volume < it * 0.80 } ?: false
                val weakAdx = ac.adx?.let { it < 16.0 } ?: false
                val earlyDecayHit = !justFilled && barHit == null && config.botConfig.earlyThesisDecayEnabled &&
                    isDecayEligible && t.barsHeld >= 6 && curRForDecay < -0.10 && weakVol && weakAdx
                val effTimeStopBars = effectiveTimeStopBars(t.strategyId, config.botConfig)
                val timeStopHit = !justFilled && barHit == null && !earlyDecayHit && config.botConfig.timeStopBars > 0 &&
                    t.barsHeld >= effTimeStopBars && favPct < t.slPct * 0.5
                val effBarsSafe = max(2, effTimeStopBars)
                val decayRatio = t.barsHeld.toDouble() / effBarsSafe.toDouble()
                val decayFeeFloor = maxOf(lossCost * 3.0, t.slPct * 1.05)
                val timeDecayClose = !justFilled && barHit == null && !earlyDecayHit && !timeStopHit &&
                    config.botConfig.timeDecayRoiEnabled && config.botConfig.timeStopBars > 0 &&
                    decayRatio >= 0.85 && favPct >= decayFeeFloor
                val hit = barHit ?: when {
                    earlyDecayHit -> "thesis_decay" to bar.close
                    timeStopHit -> "time_stop" to bar.close
                    timeDecayClose -> "time_decay_roi" to bar.close
                    else -> null
                }

                if (hit != null) {
                    val exitReason = hit.first
                    val exitPx = hit.second
                    val rawRet = ((exitPx / t.entry) - 1.0) * dir
                    val histRates = fundingRatesBySymbol[sym].orEmpty()
                    val fundingDrag = if (histRates.isNotEmpty()) {
                        histRates.filter { (ts, _) -> ts in t.openTimeMs..bar.closeTimeMs }.sumOf { (_, r) -> r * dir }
                    } else {
                        ((bar.closeTimeMs - t.openTimeMs).coerceAtLeast(0L) / (8L * 3_600_000L)).toInt() * 0.0001
                    }
                    val exitCost = if (exitReason == "take_profit" && config.botConfig.makerTpEnabled) winCost else lossCost
                    val netRet = rawRet - exitCost - fundingDrag
                    val pnl = t.notionalUsdt * netRet * t.sizeFraction
                    equity = max(1.0, equity + pnl)
                    peak = max(peak, equity)
                    val combinedPnl = t.partialRealizedPnl + pnl
                    allPnls += i to combinedPnl
                    if (config.botConfig.banditWeightingEnabled && t.slPct > 0.0 && t.notionalUsdt > 0.0) {
                        val rMult = combinedPnl / (t.notionalUsdt * t.slPct)
                        banditTracker.recordOutcome(t.regime, t.strategyId, rMult)
                    }
                    openPositions.remove(sym)
                    val scopedKey = "$sym:${t.strategyId.id}"
                    if (combinedPnl < 0.0) {
                        consecutiveLosses++
                        if (consecutiveLosses >= config.botConfig.maxConsecutiveLosses) {
                            cooldownUntilIdx = i + cooldownBars
                        }
                        val nextStreak = (symStratLossStreak[scopedKey] ?: 0) + 1
                        symStratLossStreak[scopedKey] = nextStreak
                        if (nextStreak == 2) symStratCooldownUntil[scopedKey] = i + cooldownBars
                        else if (nextStreak >= 3) symStratCooldownUntil[scopedKey] = i + cooldownBars * 2
                    } else {
                        consecutiveLosses = 0
                        symStratLossStreak[scopedKey] = 0
                    }
                    continue
                }
                if (justFilled) continue

                // Update BE, Partial TP, and Trailing AFTER bar exit checks (no same-bar lookahead!)
                val effBeR = SizingUtils.effectiveBreakevenR(config.botConfig, t.strategyId)
                val minBeCushion = maxOf(0.0010, t.slPct * 0.25)
                val favCloseReached = favPct + 1e-12 >= maxOf(t.slPct * effBeR.coerceAtLeast(0.5), lossCost + minBeCushion)
                val basePartialR = if (config.botConfig.runnerModeEnabled) 1.5 else config.botConfig.partialTpR.coerceIn(0.6, 1.5)
                val partialR = if (t.strategyId.exitGroup == com.nexo.binance.core.model.StrategyExitGroup.MEAN_REVERSION) {
                    min(basePartialR, 1.20)
                } else {
                    basePartialR
                }
                val partialFrac = if (config.botConfig.runnerModeEnabled) 0.35 else 0.50
                if (allowBreakeven && !t.breakevenMoved && favCloseReached) {
                    val beStop = t.entry * (1.0 + lossCost * dir)
                    t.stop = if (t.side == PositionSide.LONG) max(t.stop, beStop) else min(t.stop, beStop)
                    t.breakevenMoved = true
                }
                if (allowPartial && !t.partialTaken && favPct + 1e-12 >= t.slPct * partialR) {
                    val exitPx = t.entry * (1.0 + t.slPct * partialR * dir)
                    val netRet = ((exitPx / t.entry) - 1.0) * dir - lossCost // Live partial TP is market taker
                    val pnlPart = t.notionalUsdt * netRet * partialFrac
                    equity = max(1.0, equity + pnlPart)
                    peak = max(peak, equity)
                    t.partialRealizedPnl += pnlPart
                    t.partialTaken = true
                    t.sizeFraction = 1.0 - partialFrac
                    t.breakevenMoved = true
                    val beStop = t.entry * (1.0 + lossCost * dir)
                    t.stop = if (t.side == PositionSide.LONG) max(t.stop, beStop) else min(t.stop, beStop)
                }
                if (config.botConfig.pyramidingEnabled && t.breakevenMoved && t.pyramidCount == 0 &&
                    t.sizeFraction > 0.0 && favPct + 1e-12 >= t.slPct * 0.80
                ) {
                    val prevNotional = t.notionalUsdt * t.sizeFraction
                    val addNotional = prevNotional * 0.50
                    val totalNotional = prevNotional + addNotional
                    if (totalNotional > 0.0) {
                        val pyramidFee = addNotional * config.botConfig.feeRate.toDouble()
                        equity = max(1.0, equity - pyramidFee)
                        peak = max(peak, equity)
                        t.partialRealizedPnl -= pyramidFee
                        t.entry = (t.entry * prevNotional + bar.close * addNotional) / totalNotional
                        t.notionalUsdt = totalNotional / t.sizeFraction
                        // Blended entry shifted; only keep breakevenMoved if stop still covers new entry + fees.
                        val newBeStop = t.entry * (1.0 + lossCost * dir)
                        val stillProtected = if (t.side == PositionSide.LONG) t.stop >= newBeStop else t.stop <= newBeStop
                        if (!stillProtected) t.breakevenMoved = false
                        t.pyramidCount = 1
                    }
                }
                if (allowTrailing && (t.breakevenMoved || t.partialTaken || config.exitMode == BacktestExitMode.TRAILING_ONLY)) {
                    t.anchorPrice = if (t.side == PositionSide.LONG) max(t.anchorPrice, bar.high) else min(t.anchorPrice, bar.low)
                    val atr = ac.atrPct
                    if (atr != null && atr > 0.0) {
                        val anchorR = if (t.slPct > 0.0) (((t.anchorPrice / t.entry) - 1.0) * dir) / t.slPct else 0.0
                        val mult = SizingUtils.effectiveTrailingMult(config.botConfig, ac.adx, anchorR, t.strategyId)
                        val trailDist = (atr * mult).coerceIn(config.botConfig.minSlPct, SizingUtils.effectiveMaxSlPct(config.botConfig))
                        val cand = t.anchorPrice * (1.0 - trailDist * dir)
                        t.stop = if (t.side == PositionSide.LONG) max(t.stop, cand) else min(t.stop, cand)
                    }
                }
                // Smart Order Laddering ("Rải lệnh thông minh") inside backtest
                if (config.botConfig.smartLadderEnabled && t.dcaCount < SmartScalpLadder.MAX_DCA_TRANCHES &&
                    !t.breakevenMoved && !t.partialTaken && i > max(t.lastDcaIdx, 0) && t.sizeFraction > 0.0
                ) {
                    val advPct = -favPct
                    val atrPct = ac.atrPct ?: (t.slPct / 2.0)
                    val (minAdv, maxAdv, addFrac) = if (t.dcaCount == 0) {
                        Triple(maxOf(atrPct * 0.85, t.slPct * 0.42), t.slPct * 0.80, 0.40)
                    } else {
                        Triple(maxOf(atrPct * 1.50, t.slPct * 0.65), t.slPct * 0.88, 0.25)
                    }
                    val adxVal = ac.adx ?: 18.0
                    val barRange = bar.high - bar.low
                    val closeLoc = if (barRange > 0.0) (bar.close - bar.low) / barRange else 0.5
                    val stabilized = if (t.side == PositionSide.LONG) {
                        bar.close >= bar.open && closeLoc >= 0.45
                    } else {
                        bar.close <= bar.open && closeLoc <= 0.55
                    }
                    val runawayKnife = adxVal >= 32.0 && (
                        (t.side == PositionSide.LONG && closeLoc < 0.35) ||
                            (t.side == PositionSide.SHORT && closeLoc > 0.65)
                        )
                    if (advPct >= minAdv && advPct < maxAdv && stabilized && !runawayKnife) {
                        val prevNotional = t.notionalUsdt * t.sizeFraction
                        val addNotional = prevNotional * addFrac
                        val lev = config.botConfig.leverage.coerceAtLeast(1)
                        val hardCap = config.botConfig.hardMarginCapUsdt.toDouble()
                        val slotMarginCap = min(
                            equity * config.botConfig.maxMarginFraction.toDouble(),
                            if (hardCap > 0.0) hardCap else Double.MAX_VALUE
                        )
                        val curOpenRisk = openPositions.values.sumOf { it.notionalUsdt * it.riskFraction * it.sizeFraction }
                        if ((prevNotional + addNotional) / lev <= slotMarginCap &&
                            curOpenRisk + addNotional * t.riskFraction <= equity * maxOpenRiskPct
                        ) {
                            val dcaFeeRate = if (config.botConfig.entryOrderType == EntryOrderType.LIMIT_MAKER) {
                                config.botConfig.makerFeeRate.toDouble()
                            } else {
                                config.botConfig.feeRate.toDouble() + config.botConfig.slippageRate.toDouble()
                            }
                            val dcaFee = addNotional * dcaFeeRate
                            equity = max(1.0, equity - dcaFee)
                            t.partialRealizedPnl -= dcaFee
                            val totalNotional = prevNotional + addNotional
                            t.entry = (t.entry * prevNotional + bar.close * addNotional) / totalNotional
                            t.notionalUsdt = totalNotional / t.sizeFraction
                            t.dcaCount++
                            t.lastDcaIdx = i
                            val rtCost = SizingUtils.effectiveRoundTripCost(config.botConfig, t.strategyId).toDouble()
                            val quickRr = if (t.dcaCount >= 2) 1.25 else 1.40
                            val dcaTpPct = maxOf(rtCost * 3.5, t.slPct * quickRr + (quickRr + 1.0) * rtCost)
                            val curTpPct = abs(t.target / t.entry - 1.0)
                            t.target = t.entry * (1.0 + min(curTpPct, dcaTpPct) * dir)
                        }
                    }
                }
                // Time-Decay ROI dynamic TP tightening after 65% of hold budget
                if (config.botConfig.timeDecayRoiEnabled && config.botConfig.timeStopBars > 0 && decayRatio >= 0.65 && config.exitMode != BacktestExitMode.TRAILING_ONLY) {
                    val curTpPct = abs(t.target / t.entry - 1.0)
                    val nextTpPct = computeDecayedTpPct(decayRatio, curTpPct, t.slPct, decayFeeFloor)
                    if (nextTpPct < curTpPct - 0.0006) {
                        t.target = t.entry * (1.0 + nextTpPct * dir)
                    }
                }
            }

            // 2. Risk limits aligned with live engine (daily loss, drawdown, max trades, cooldown)
            val dailyLossHit = dayStartEquity > 0.0 && (dayStartEquity - equity) >= dayStartEquity * maxDailyLossPct
            val ddHit = peak > 0.0 && (peak - equity) >= peak * maxDrawdownPct
            val canEnter = i >= cooldownUntilIdx && tradesToday < maxDailyTrades && !dailyLossHit && !ddHit
            val leaderRankMap = if (canEnter && config.botConfig.leaderRotationEnabled && activeSymbols.size >= 3) {
                val slices = activeSymbols.mapNotNull { s ->
                    val sSeries = signalSeriesBySym[s] ?: return@mapNotNull null
                    val sIdx = signalIndexBySymTime[s]?.get(barTime) ?: return@mapNotNull null
                    if (sIdx < 12) return@mapNotNull null
                    s to sSeries.subList(max(0, sIdx - 30), sIdx + 1)
                }.toMap()
                LeaderRotationHelper.rankWatchlist(slices, betaMapAll)
            } else emptyMap()
            if (canEnter) {
                for (sym in activeSymbols) {
                    if (sym in openPositions || sym in pendingLimits) continue
                    val sigList = signalSeriesBySym[sym] ?: continue
                    val symIdx = signalIndexBySymTime[sym]?.get(barTime) ?: continue
                    if (symIdx < 30) continue
                    val slice = sigList.subList(max(0, symIdx - 119), symIdx + 1)
                    val trList = trendSeriesBySym[sym]
                    val trendSlice = latestTrendWindow(trList, sigList[symIdx].candle.closeTimeMs, 60)

                    val btcIdxForBar = btcSignalIndexByTime?.get(barTime)
                    val btcSliceForBar = if (btcSignalSeries != null && btcIdxForBar != null && btcIdxForBar >= 12) {
                        btcSignalSeries.subList(max(0, btcIdxForBar - 96), btcIdxForBar + 1)
                    } else null
                    var symBeta = betaMapAll[sym] ?: 1.0
                    if (symBeta == 1.0 && !sym.equals("BTCUSDT", ignoreCase = true) && btcSliceForBar != null) {
                        symBeta = InstitutionalRisk.computeBetaVsBtc(slice.takeLast(97).map { it.candle }, btcSliceForBar.map { it.candle })
                    }

                    val rawFound = activeStrats.associateWith {
                        it.generateSignal(slice, trendSlice, profile, config.botConfig)
                    }
                    val pairStrat = activeStrats.firstOrNull { it.id == StrategyId.PAIR_SPREAD }
                    val found = if (pairStrat != null && rawFound[pairStrat] == null && btcSliceForBar != null) {
                        val crossSig = PairSpreadStrategy.generateCrossSignal(
                            symbol = sym, signal = slice, btcSignal = btcSliceForBar,
                            betaVsBtc = symBeta, trend = trendSlice, profile = profile, config = config.botConfig
                        )
                        if (crossSig != null) rawFound + (pairStrat to crossSig) else rawFound
                    } else rawFound
                    val weighted = if (useRegime) {
                        RegimeRouter.resolveWeightedVote(
                            found, slice.last(), trendSlice?.lastOrNull(), config.botConfig,
                            symbol = sym, state = regimeState, signalFrame = slice,
                            nowMs = barTime, banditTracker = banditTracker
                        )
                    } else null
                    val rawVote = if (useRegime) weighted?.vote else resolveStrategyVote(found, config.botConfig.requireConsensus, activeStrats.size).first
                    val hasAnyStrategySignal = found.values.any { it != null }
                    val hasConflict = weighted?.skipReason?.contains("conflict", ignoreCase = true) == true ||
                        weighted?.skipReason?.contains("xung đột", ignoreCase = true) == true
                    val leadLagSig = if (rawVote == null && !hasConflict && config.botConfig.btcLeadLagEnabled && !sym.equals("BTCUSDT", ignoreCase = true) && btcSliceForBar != null) {
                        QuantAlphaEngine.detectBtcLeadLag(sym, slice, btcSliceForBar, symBeta, flow = null, cfg = config.botConfig)
                    } else null
                    val gridSig = if (rawVote == null && !hasAnyStrategySignal && leadLagSig == null && useRegime && config.mode == BacktestMode.PORTFOLIO) {
                        MicroGridRangeHelper.trySignal(sym, slice, weighted?.adaptiveRegime, activeStrats, config.botConfig, trend = trendSlice)
                    } else null
                    val vote = rawVote ?: leadLagSig?.let { lg ->
                        val lgOwner = activeStrats.firstOrNull { it.id == lg.owner } ?: activeStrats.first()
                        StrategyVoteResult(lg.side, listOf(lgOwner), 1, false)
                    } ?: gridSig?.let {
                        StrategyVoteResult(it.side, listOf(it.owner), 1, false)
                    }
                    if (vote == null) {
                        if (found.values.any { it != null }) skippedCount++
                        continue
                    }
                    val side = vote.side
                    val owner = vote.agreeing.first()
                    val scopedKey = "$sym:${owner.id.id}"
                    if ((symStratCooldownUntil[scopedKey] ?: -1) > i) {
                        skippedCount++
                        continue
                    }

                    if (useSession) {
                        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = barTime }
                        val dow = cal.get(Calendar.DAY_OF_WEEK)
                        if (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) {
                            skippedCount++
                            continue
                        }
                    }

                    val btcTrendList = latestTrendWindow(btcTrendSeries, sigList[symIdx].candle.closeTimeMs, 10)
                    if (useBtcMacro && !sym.equals("BTCUSDT", ignoreCase = true)) {
                        val btcTrend = btcTrendList?.lastOrNull()
                        val btcEma = btcTrend?.trendEma
                        val btcSlope = btcTrend?.slope
                        if (btcTrend != null && btcEma != null && btcTrend.candle.close > 0.0) {
                            val btcSide = if (btcTrend.candle.close > btcEma) PositionSide.LONG else PositionSide.SHORT
                            val clearSlope = btcSlope == null || (
                                abs(btcSlope) / btcTrend.candle.close >= 0.00002 &&
                                    (btcSlope > 0.0) == (btcSide == PositionSide.LONG)
                                )
                            if (clearSlope && side != btcSide) {
                                skippedCount++
                                continue
                            }
                        }
                    }

                    if (config.mode == BacktestMode.PORTFOLIO) {
                        val sameCount = openPositions.values.count { it.side == side }
                        if (sameCount >= maxSameSide) {
                            skippedCount++
                            continue
                        }
                    }

                    val basePlan = if (slAtrOverride != null && rrOverride != null) {
                        SizingUtils.buildExitPlan(slice.last().atrPct, slAtrOverride, rrOverride, config.botConfig, slice.last().adx, strategy = owner.id)
                    } else {
                        gridSig?.plan ?: owner.exitPlan(slice.last(), profile, config.botConfig)
                    } ?: continue
                    val prePlan = ProfitGuards.applyRunnerPlan(basePlan, slice.last().adx, config.botConfig, strategy = owner.id).let {
                        SizingUtils.applyAntiCrowdStopOffset(side, slice.last().candle.close, it, slice, config.botConfig, strategy = owner.id)
                    }.let {
                        SizingUtils.applyMeanTargetAdjustment(side, slice.last().candle.close, slice.last(), it, config.botConfig, strategy = owner.id)
                    }
                    if (useCostR && !SizingUtils.worthTrading(prePlan, config.botConfig, owner.id, slice)) {
                        skippedCount++
                        continue
                    }
                    val btRegime = weighted?.regime ?: MarketRegime.SIDEWAY
                    val detectedAdaptive = weighted?.adaptiveRegime
                    val regimeW = RegimeRouter.resolveVoteWeight(owner.id, btRegime, detectedAdaptive, config.botConfig)
                    val isQuiet = detectedAdaptive == AdaptiveRegime.QUIET_RANGE || detectedAdaptive == AdaptiveRegime.SQUEEZE_COIL || btRegime == MarketRegime.SIDEWAY
                    val leaderRank = leaderRankMap[sym]
                    val conviction = ConvictionScorer.evaluate(
                        side = side, strategy = owner.id, regimeWeight = regimeW,
                        isQuietRegime = isQuiet, consensusCount = vote.consensusCount,
                        signalFrame = slice, plan = prePlan, btcTrend = btcTrendList, flow = null, cfg = config.botConfig,
                        leaderRank = leaderRank
                    )
                    if (!conviction.allowEntry) {
                        skippedCount++
                        continue
                    }
                    val plan = ConvictionScorer.applyAdjustedTp(prePlan, conviction)
                    if (config.botConfig.antiCrowdMode) {
                        if (ProfitGuards.checkAntiCrowdHardStructureGuard(slice, config.botConfig) != null) {
                            skippedCount++
                            continue
                        }
                        if (ProfitGuards.checkRelativeStrengthGuard(sym, side, slice, btcTrendList, config.botConfig) != null) {
                            skippedCount++
                            continue
                        }
                    }
                    if (config.botConfig.smartMoneyMode) {
                        if (ProfitGuards.checkSmartMoneyGuard(side, null, slice, config.botConfig) != null) {
                            skippedCount++
                            continue
                        }
                    }
                    if (config.botConfig.btcBetaMode) {
                        if (ProfitGuards.checkBtcBetaGuard(sym, side, slice, btcTrendList, symBeta, config.botConfig) != null) {
                            skippedCount++
                            continue
                        }
                    }
                    if (InstitutionalRisk.checkLiquidationBuffer(plan.slPct, config.botConfig.leverage, config.botConfig.minLiquidationBufferRatio) != null) {
                        skippedCount++
                        continue
                    }

                    // 2.1: Match live margin cap sizing (riskPerTrade capped by maxMarginFraction * leverage).
                    val marginCap = equity * config.botConfig.maxMarginFraction.toDouble()
                    val hardCap = config.botConfig.hardMarginCapUsdt.toDouble()
                    val effMarginCap = if (hardCap > 0.0) min(marginCap, hardCap) else marginCap
                    val maxNotionalByMargin = effMarginCap * config.botConfig.leverage.coerceAtLeast(1)
                    val unitRisk = plan.slPct + lossCost
                    val betaMult = InstitutionalRisk.betaSizeMultiplier(symBeta, config.botConfig).toDouble()
                    val adaptiveSizeScale = detectedAdaptive?.let { AdaptiveRegimeDetector.sizeScaleFor(it, config.botConfig) } ?: 1.0
                    val probeScale = QuantAlphaEngine.probeEntryScale(config.botConfig)
                    val leaderScale = LeaderRotationHelper.sizeMultiplier(side, leaderRank, config.botConfig.leaderRotationEnabled)
                    val riskNotional = ((equity * config.botConfig.riskPerTrade.toDouble()) / max(0.0005, unitRisk)) * betaMult * conviction.riskScale * adaptiveSizeScale * probeScale * leaderScale
                    val notional = min(maxNotionalByMargin, riskNotional)
                    val currentOpenRisk = openPositions.values.sumOf { it.notionalUsdt * it.riskFraction * it.sizeFraction }
                    if (currentOpenRisk + notional * unitRisk > equity * maxOpenRiskPct) {
                        skippedCount++
                        continue
                    }

                    val tradeRegime = detectedAdaptive?.name ?: btRegime.name
                    val entryPx = slice.last().candle.close
                    val useMakerPending = config.useMakerFee && config.botConfig.entryOrderType == EntryOrderType.LIMIT_MAKER
                    if (useMakerPending) {
                        val limitPx = if (config.botConfig.antiCrowdMode) {
                            SmartExecution.passiveAntiCrowdLimitPrice(
                                side = side,
                                bookRefPrice = java.math.BigDecimal.valueOf(entryPx),
                                signalCandle = slice.last().candle,
                                tickSize = java.math.BigDecimal.valueOf(max(1e-8, entryPx * 0.0001))
                            ).toDouble()
                        } else {
                            entryPx
                        }
                        pendingLimits[sym] = PendingLimitOrder(
                            side = side,
                            strategyId = owner.id,
                            limitPrice = limitPx,
                            slPct = plan.slPct,
                            tpPct = plan.tpPct,
                            riskFraction = unitRisk,
                            notionalUsdt = notional,
                            placedAtIdx = i,
                            expiresAtIdx = i + 2,
                            regime = tradeRegime
                        )
                    } else {
                        val dir = if (side == PositionSide.LONG) 1.0 else -1.0
                        val slipPx = entryPx * (1.0 + config.botConfig.slippageRate.toDouble() * dir)
                        val stop = slipPx * (1.0 - plan.slPct * dir)
                        val target = if (config.exitMode == BacktestExitMode.TRAILING_ONLY) {
                            slipPx * (1.0 + plan.slPct * 10.0 * dir)
                        } else {
                            slipPx * (1.0 + plan.tpPct * dir)
                        }
                        openPositions[sym] = SimTrade(
                            side = side, strategyId = owner.id, entry = slipPx, stop = stop, target = target, slPct = plan.slPct,
                            riskFraction = unitRisk, notionalUsdt = notional, breakevenMoved = false, partialTaken = false,
                            sizeFraction = 1.0, anchorPrice = slipPx, openTimeMs = slice.last().candle.closeTimeMs,
                            openBarMs = barTime, regime = tradeRegime
                        )
                        tradesToday++
                    }
                }
            }

            val dd = if (peak > 0.0) ((peak - equity) / peak) * 100.0 else 0.0
            if (i % max(1, (n - startIdx) / 140) == 0 || i == n - 1) {
                equityCurve += EquityPoint(barTime, equity, -dd)
                val bnh = config.startBalance * (primarySignal[i].candle.close / firstClose)
                buyAndHoldCurve += EquityPoint(barTime, bnh, 0.0)
            }
        }
        openPositions.values.filter { it.partialRealizedPnl != 0.0 }.forEach { openTrade ->
            allPnls += (n - 1) to openTrade.partialRealizedPnl
        }

        // 2.2: 3-way split: 60% Train / 20% Validation / 20% Locked Test
        val span = (n - startIdx).coerceAtLeast(1)
        val trainEnd = startIdx + (span * 0.60).toInt()
        val valEnd = startIdx + (span * 0.80).toInt()
        val trainStats = computeStats(allPnls.filter { it.first < trainEnd }.map { it.second }, config.startBalance)
        val valStats = computeStats(allPnls.filter { it.first in trainEnd until valEnd }.map { it.second }, config.startBalance)
        val testStats = computeStats(allPnls.filter { it.first >= valEnd }.map { it.second }, config.startBalance)
        val wfWindows = QuantLab.computeWalkForwardWindows(allPnls, startIdx, n - 1, config.startBalance, windowCount = 3, ::computeStats)
        val used1m = profile.intervalMinutes > 1 && raw1mMap.values.any { it.size > n }
        val usedHistFund = fundingRatesBySymbol.values.any { it.isNotEmpty() }
        val qMetrics = QuantLab.computeQuantMetrics(allPnls.map { it.second }, config.startBalance, config.days, used1m, usedHistFund)

        return BacktestResult(
            config = config,
            inSample = trainStats,
            outOfSample = valStats,
            equityCurve = equityCurve,
            buyAndHoldCurve = buyAndHoldCurve,
            cachedCandleCount = totalCandles,
            walkForwardWindows = wfWindows,
            quantMetrics = qMetrics,
            validationStats = valStats,
            lockedTestStats = testStats,
            dataRangeLabel = rangeLabel,
            combosTested = 1,
            skippedSignalsCount = skippedCount
        )
    }

    private fun computeStats(pnls: List<Double>, startBal: Double): BacktestPeriodStats {
        if (pnls.isEmpty()) return BacktestPeriodStats(0, 0.0, 0.0, 0.0, 0.0)
        val wins = pnls.filter { it > 0.0 }
        val grossProfit = wins.sum()
        val grossLoss = -pnls.filter { it < 0.0 }.sum()
        val pf = when {
            grossLoss > 0.0 -> grossProfit / grossLoss
            grossProfit > 0.0 -> 9.99
            else -> 0.0
        }
        var eq = startBal
        var peak = startBal
        var maxDd = 0.0
        for (p in pnls) {
            eq += p
            peak = max(peak, eq)
            val dd = if (peak > 0.0) ((peak - eq) / peak) * 100.0 else 0.0
            maxDd = max(maxDd, dd)
        }
        val retPct = ((eq - startBal) / startBal) * 100.0
        return BacktestPeriodStats(
            trades = pnls.size,
            winRatePct = (wins.size.toDouble() / pnls.size) * 100.0,
            profitFactor = min(pf, 99.99),
            totalReturnPct = retPct,
            maxDrawdownPct = maxDd
        )
    }
}

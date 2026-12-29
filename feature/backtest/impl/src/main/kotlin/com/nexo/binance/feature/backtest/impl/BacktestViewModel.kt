package com.nexo.binance.feature.backtest.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.data.runtime.mergeScenarioPreset
import com.nexo.binance.core.model.BacktestBenchmarkEntry
import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BacktestGridCandidate
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotScenarioPreset
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.feature.backtest.api.BacktestUiEvent
import com.nexo.binance.feature.backtest.api.BacktestUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.util.Locale

class BacktestViewModel(
    private val runtime: BotRuntimeManager
) : ViewModel() {
    private val _state = MutableStateFlow(BacktestUiState())
    val state: StateFlow<BacktestUiState> = _state.asStateFlow()
    private var btJob: Job? = null

    init {
        viewModelScope.launch {
            runtime.configState.collect { cfg ->
                val symbolPool = (cfg.symbols + DEFAULT_BACKTEST_SYMBOLS).distinct()
                val count = runCatching { runtime.getCachedCandleSummary(symbolPool) }.getOrDefault(0)
                _state.update {
                    it.copy(
                        availableSymbols = symbolPool,
                        selectedSymbols = it.selectedSymbols.intersect(symbolPool.toSet()).ifEmpty { cfg.symbols.toSet() },
                        interval = cfg.signalInterval,
                        selectedPreset = cfg.activeScenarioPreset ?: it.selectedPreset,
                        selectedStrategies = cfg.activeStrategies.filter { st -> st != StrategyId.EXTERNAL }.toSet()
                            .ifEmpty { it.selectedStrategies },
                        useMakerFee = cfg.entryOrderType == EntryOrderType.LIMIT_MAKER,
                        leverage = cfg.leverage,
                        riskPerTradePct = (cfg.riskPerTrade.toDouble() * 100.0).coerceIn(0.1, 5.0),
                        slAtrOverride = cfg.slAtrOverride,
                        rrOverride = cfg.rrOverride,
                        strictFilters = cfg.strictEntryFiltersEnabled,
                        trendPullback = cfg.trendPullbackEnabled,
                        regimeRoutingEnabled = cfg.regimeRoutingEnabled,
                        runnerModeEnabled = cfg.runnerModeEnabled,
                        cachedCandleCount = count
                    )
                }
            }
        }
        viewModelScope.launch {
            runtime.tradesFlow.collect { trades ->
                val report = runtime.summarizeExecutionFeedback(trades)
                _state.update {
                    it.copy(
                        slippageSampleCount = report.sampleCount,
                        slippageP50Pct = report.p50SlippagePct,
                        slippageP75Pct = report.p75SlippagePct,
                        slippageP90Pct = report.p90SlippagePct,
                        makerFillRatePct = report.makerFillRatePct,
                        recommendedSlippageRate = report.recommendedSlippageRate()
                    )
                }
            }
        }
    }

    fun onEvent(event: BacktestUiEvent) {
        when (event) {
            is BacktestUiEvent.SelectMode -> _state.update { it.copy(mode = event.mode) }
            is BacktestUiEvent.SelectDays -> _state.update { it.copy(days = event.days) }
            is BacktestUiEvent.SelectInterval -> _state.update { it.copy(interval = event.interval, selectedPreset = null, aiBotConfigOverride = null) }
            is BacktestUiEvent.LoadPreset -> loadPresetIntoBacktest(event.preset)
            is BacktestUiEvent.ToggleStrategy -> _state.update { cur ->
                val next = cur.selectedStrategies.toMutableSet()
                if (!next.add(event.strategy) && next.size > 1) next.remove(event.strategy)
                cur.copy(selectedStrategies = next, selectedPreset = null, aiBotConfigOverride = null)
            }
            is BacktestUiEvent.ToggleSymbol -> _state.update { cur ->
                val next = cur.selectedSymbols.toMutableSet()
                if (!next.add(event.symbol) && next.size > 1) next.remove(event.symbol)
                cur.copy(selectedSymbols = next)
            }
            is BacktestUiEvent.SetUseMakerFee -> _state.update { it.copy(useMakerFee = event.useMaker, aiBotConfigOverride = null) }
            is BacktestUiEvent.SelectLeverage -> _state.update { it.copy(leverage = event.leverage, aiBotConfigOverride = null) }
            is BacktestUiEvent.SelectRiskPct -> _state.update { it.copy(riskPerTradePct = event.riskPct, aiBotConfigOverride = null) }
            is BacktestUiEvent.SelectSlAtr -> _state.update { it.copy(slAtrOverride = event.slAtr, aiBotConfigOverride = null) }
            is BacktestUiEvent.SelectRr -> _state.update { it.copy(rrOverride = event.rr, aiBotConfigOverride = null) }
            BacktestUiEvent.ToggleStrictFilters -> _state.update { it.copy(strictFilters = !it.strictFilters, selectedPreset = null, aiBotConfigOverride = null) }
            BacktestUiEvent.ToggleTrendPullback -> _state.update { it.copy(trendPullback = !it.trendPullback, selectedPreset = null, aiBotConfigOverride = null) }
            BacktestUiEvent.ToggleRegimeRouting -> _state.update { it.copy(regimeRoutingEnabled = !it.regimeRoutingEnabled, selectedPreset = null, aiBotConfigOverride = null) }
            BacktestUiEvent.ToggleRunnerMode -> _state.update { it.copy(runnerModeEnabled = !it.runnerModeEnabled, selectedPreset = null, aiBotConfigOverride = null) }
            is BacktestUiEvent.SelectBenchmarkType -> _state.update { it.copy(benchmarkType = event.type) }
            is BacktestUiEvent.SelectExitMode -> _state.update { it.copy(exitMode = event.exitMode) }
            BacktestUiEvent.Run -> startBacktest()
            BacktestUiEvent.RunGridSearch -> startGridSearch()
            BacktestUiEvent.RunBenchmark -> startBenchmark()
            is BacktestUiEvent.InspectBenchmarkEntry -> inspectBenchmarkEntry(event.entry)
            is BacktestUiEvent.ApplyBenchmarkEntry -> applyBenchmarkEntry(event.entry)
            BacktestUiEvent.Cancel -> {
                btJob?.cancel()
                btJob = null
                _state.update { it.copy(isRunning = false, statusText = "Canceled") }
            }
            is BacktestUiEvent.UpdateAiPrompt -> _state.update { it.copy(aiPrompt = event.text, aiErrorText = null) }
            BacktestUiEvent.RunAiConfiguredBacktest -> runAiConfiguredBacktest()
            BacktestUiEvent.ReviewBacktestWithAi -> reviewWithAi()
            BacktestUiEvent.ApplyCurrentToBot -> applyCurrentToBot()
            is BacktestUiEvent.ApplyGridCandidateToBot -> applyGridCandidateToBot(event.candidate)
            is BacktestUiEvent.SetUseUnifiedEngine -> _state.update { it.copy(useUnifiedEngine = event.enabled) }
            BacktestUiEvent.ApplyCalibratedSlippage -> applyCalibratedSlippage()
        }
    }

    private fun loadPresetIntoBacktest(preset: BotScenarioPreset) {
        val merged = mergeScenarioPreset(runtime.configState.value, preset)
        _state.update {
            it.copy(
                selectedPreset = preset,
                interval = merged.signalInterval,
                selectedStrategies = merged.activeStrategies,
                useMakerFee = merged.entryOrderType == EntryOrderType.LIMIT_MAKER,
                leverage = merged.leverage,
                riskPerTradePct = merged.riskPerTrade.toDouble() * 100.0,
                slAtrOverride = merged.slAtrOverride,
                rrOverride = merged.rrOverride,
                strictFilters = merged.strictEntryFiltersEnabled,
                trendPullback = merged.trendPullbackEnabled,
                regimeRoutingEnabled = merged.regimeRoutingEnabled,
                runnerModeEnabled = merged.runnerModeEnabled,
                aiBotConfigOverride = merged,
                appliedBanner = null
            )
        }
    }

    private fun buildEffectiveBotConfig(cur: BacktestUiState, overrideConfig: BotConfig?): BotConfig {
        val seed = overrideConfig ?: cur.selectedPreset?.let { mergeScenarioPreset(runtime.configState.value, it) } ?: runtime.configState.value
        val riskDec = BigDecimal.valueOf((cur.riskPerTradePct / 100.0).coerceIn(0.001, 0.05))
        return seed.copy(
            symbols = cur.selectedSymbols.toList(),
            signalInterval = cur.interval,
            activeStrategies = cur.selectedStrategies,
            entryOrderType = if (cur.useMakerFee) EntryOrderType.LIMIT_MAKER else EntryOrderType.MARKET,
            leverage = cur.leverage,
            riskPerTrade = riskDec,
            slAtrOverride = cur.slAtrOverride,
            rrOverride = cur.rrOverride,
            strictEntryFiltersEnabled = cur.strictFilters,
            trendPullbackEnabled = cur.trendPullback,
            regimeRoutingEnabled = cur.regimeRoutingEnabled,
            runnerModeEnabled = cur.runnerModeEnabled
        )
    }

    private fun startBacktest(overrideConfig: BotConfig? = _state.value.aiBotConfigOverride) {
        if (btJob?.isActive == true) return
        val cur = _state.value
        btJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    isRunning = true,
                    progress = 0.02f,
                    errorText = null,
                    appliedBanner = null,
                    selectedBenchmarkId = null,
                    statusText = "Preparing candles…"
                )
            }
            try {
                val baseCfg = buildEffectiveBotConfig(cur, overrideConfig)
                val btCfg = BacktestConfig(
                    mode = cur.mode,
                    days = cur.days,
                    symbols = cur.selectedSymbols.toList(),
                    signalInterval = cur.interval,
                    strategies = cur.selectedStrategies,
                    startBalance = baseCfg.paperBalance.toDouble(),
                    useMakerFee = cur.useMakerFee,
                    botConfig = baseCfg,
                    exitMode = cur.exitMode
                )
                if (cur.useUnifiedEngine) {
                    val (res, audits) = runtime.runUnifiedBacktest(btCfg) { pct, msg ->
                        _state.update { it.copy(progress = pct, statusText = msg) }
                    }
                    val breakdown = audits.asSequence()
                        .filter { !it.taken && it.reason.isNotBlank() }
                        .groupingBy { it.reason.substringBefore(':').trim() }
                        .eachCount()
                        .entries
                        .sortedByDescending { it.value }
                        .take(6)
                        .map { it.key to it.value }
                    _state.update {
                        it.copy(
                            isRunning = false,
                            progress = 1f,
                            result = res,
                            cachedCandleCount = res.cachedCandleCount,
                            skipReasonBreakdown = breakdown
                        )
                    }
                } else {
                    val res = runtime.runBacktest(btCfg) { pct, msg ->
                        _state.update { it.copy(progress = pct, statusText = msg) }
                    }
                    _state.update {
                        it.copy(
                            isRunning = false,
                            progress = 1f,
                            result = res,
                            cachedCandleCount = res.cachedCandleCount,
                            skipReasonBreakdown = emptyList()
                        )
                    }
                }
            } catch (_: CancellationException) {
                _state.update { it.copy(isRunning = false, statusText = "Canceled") }
            } catch (err: Exception) {
                _state.update { it.copy(isRunning = false, errorText = err.message ?: "Backtest error") }
            }
        }
    }

    private fun startBenchmark() {
        if (btJob?.isActive == true) return
        val cur = _state.value
        btJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    isRunning = true,
                    progress = 0.02f,
                    errorText = null,
                    appliedBanner = null,
                    statusText = "Loading candles for benchmark…"
                )
            }
            try {
                val baseCfg = buildEffectiveBotConfig(cur, cur.aiBotConfigOverride)
                val btCfg = BacktestConfig(
                    mode = cur.mode,
                    days = cur.days,
                    symbols = cur.selectedSymbols.toList(),
                    signalInterval = cur.interval,
                    strategies = cur.selectedStrategies,
                    startBalance = baseCfg.paperBalance.toDouble(),
                    useMakerFee = cur.useMakerFee,
                    botConfig = baseCfg,
                    exitMode = cur.exitMode
                )
                val entries = runtime.runBacktestBenchmark(cur.benchmarkType, btCfg) { pct, msg ->
                    _state.update { it.copy(progress = pct, statusText = msg) }
                }
                val top = entries.firstOrNull()
                _state.update {
                    it.copy(
                        isRunning = false,
                        progress = 1f,
                        benchmarkEntries = entries,
                        selectedBenchmarkId = top?.id,
                        result = top?.result ?: it.result,
                        cachedCandleCount = top?.result?.cachedCandleCount ?: it.cachedCandleCount,
                        skipReasonBreakdown = emptyList(),
                        statusText = "Benchmark complete"
                    )
                }
            } catch (_: CancellationException) {
                _state.update { it.copy(isRunning = false, statusText = "Canceled") }
            } catch (err: Exception) {
                _state.update { it.copy(isRunning = false, errorText = err.message ?: "Benchmark error") }
            }
        }
    }

    private fun inspectBenchmarkEntry(entry: BacktestBenchmarkEntry) {
        _state.update {
            it.copy(
                selectedBenchmarkId = entry.id,
                result = entry.result,
                skipReasonBreakdown = emptyList()
            )
        }
    }

    private fun applyBenchmarkEntry(entry: BacktestBenchmarkEntry) {
        val cur = _state.value
        viewModelScope.launch {
            val preset = entry.preset
            if (preset != null) {
                runtime.applyScenarioPreset(preset)
                _state.update { it.copy(appliedBanner = "Preset: ${entry.title}") }
            } else {
                val b = entry.btConfig.botConfig
                runtime.applyBacktestPreset(
                    symbols = cur.selectedSymbols.toList(),
                    interval = entry.btConfig.signalInterval,
                    strategies = entry.btConfig.strategies,
                    useMakerFee = entry.btConfig.useMakerFee,
                    strictFilters = b.strictEntryFiltersEnabled,
                    trendPullback = b.trendPullbackEnabled,
                    slAtrOverride = b.slAtrOverride,
                    rrOverride = b.rrOverride,
                    leverage = b.leverage,
                    riskPerTrade = b.riskPerTrade,
                    regimeRoutingEnabled = b.regimeRoutingEnabled
                )
                _state.update { it.copy(appliedBanner = "Applied: ${entry.title}") }
            }
        }
    }

    private fun applyCalibratedSlippage() {
        val rate = _state.value.recommendedSlippageRate ?: return
        viewModelScope.launch {
            runtime.applyCalibratedSlippage(rate)
            val pctTxt = rate.multiply(BigDecimal(100)).stripTrailingZeros().toPlainString()
            _state.update { it.copy(appliedBanner = "Slippage p75 → $pctTxt%") }
        }
    }

    private fun startGridSearch() {
        if (btJob?.isActive == true) return
        val cur = _state.value
        btJob = viewModelScope.launch {
            _state.update { it.copy(isRunning = true, progress = 0.02f, errorText = null, appliedBanner = null, statusText = "Preparing grid search…") }
            try {
                val baseCfg = buildEffectiveBotConfig(cur, cur.aiBotConfigOverride)
                val top = runtime.runBacktestGridSearch(
                    BacktestConfig(
                        mode = cur.mode,
                        days = cur.days,
                        symbols = cur.selectedSymbols.toList(),
                        signalInterval = cur.interval,
                        strategies = cur.selectedStrategies,
                        startBalance = baseCfg.paperBalance.toDouble(),
                        useMakerFee = cur.useMakerFee,
                        botConfig = baseCfg,
                        exitMode = cur.exitMode
                    )
                ) { pct, msg ->
                    _state.update { it.copy(progress = pct, statusText = msg) }
                }
                _state.update { it.copy(isRunning = false, progress = 1f, gridCandidates = top, statusText = "Grid complete") }
            } catch (_: CancellationException) {
                _state.update { it.copy(isRunning = false, statusText = "Canceled") }
            } catch (err: Exception) {
                _state.update { it.copy(isRunning = false, errorText = err.message ?: "Grid search error") }
            }
        }
    }

    private fun runAiConfiguredBacktest() {
        val prompt = _state.value.aiPrompt.trim()
        if (prompt.isEmpty() || _state.value.isAiWorking || _state.value.isRunning) return
        viewModelScope.launch {
            _state.update { it.copy(isAiWorking = true, aiErrorText = null, aiAdvice = null, appliedBanner = null) }
            val curBotCfg = runtime.configState.value
            val res = runtime.ai.buildBacktestFromPrompt(prompt, curBotCfg, _state.value.availableSymbols)
            res.onSuccess { btCfg ->
                _state.update {
                    it.copy(
                        isAiWorking = false,
                        mode = btCfg.mode,
                        days = btCfg.days,
                        selectedSymbols = btCfg.symbols.toSet(),
                        interval = btCfg.signalInterval,
                        selectedStrategies = btCfg.strategies,
                        useMakerFee = btCfg.useMakerFee,
                        aiBotConfigOverride = btCfg.botConfig
                    )
                }
                startBacktest(btCfg.botConfig)
            }.onFailure { err ->
                _state.update { it.copy(isAiWorking = false, aiErrorText = err.message) }
            }
        }
    }

    private fun reviewWithAi() {
        val cur = _state.value
        if (cur.isAiWorking || (cur.result == null && cur.gridCandidates.isEmpty())) return
        viewModelScope.launch {
            _state.update { it.copy(isAiWorking = true, aiErrorText = null) }
            val res = runtime.ai.reviewBacktest(cur.result, cur.gridCandidates)
            _state.update {
                it.copy(
                    isAiWorking = false,
                    aiAdvice = res.getOrNull() ?: it.aiAdvice,
                    aiErrorText = res.exceptionOrNull()?.message
                )
            }
        }
    }

    private fun applyCurrentToBot() {
        val cur = _state.value
        val srcCfg = cur.result?.config
        viewModelScope.launch {
            val preset = cur.selectedPreset
            if (preset != null && srcCfg == null) {
                runtime.applyScenarioPreset(preset)
                _state.update { it.copy(appliedBanner = "Preset: ${preset.id}") }
            } else {
                val botOverrides = cur.aiBotConfigOverride ?: srcCfg?.botConfig
                val riskDec = botOverrides?.riskPerTrade ?: BigDecimal.valueOf((cur.riskPerTradePct / 100.0).coerceIn(0.001, 0.05))
                runtime.applyBacktestPreset(
                    symbols = (srcCfg?.symbols ?: cur.selectedSymbols.toList()),
                    interval = srcCfg?.signalInterval ?: cur.interval,
                    strategies = srcCfg?.strategies ?: cur.selectedStrategies,
                    useMakerFee = srcCfg?.useMakerFee ?: cur.useMakerFee,
                    strictFilters = botOverrides?.strictEntryFiltersEnabled ?: cur.strictFilters,
                    trendPullback = botOverrides?.trendPullbackEnabled ?: cur.trendPullback,
                    slAtrOverride = botOverrides?.slAtrOverride ?: cur.slAtrOverride,
                    rrOverride = botOverrides?.rrOverride ?: cur.rrOverride,
                    leverage = botOverrides?.leverage ?: cur.leverage,
                    riskPerTrade = riskDec,
                    regimeRoutingEnabled = botOverrides?.regimeRoutingEnabled ?: cur.regimeRoutingEnabled
                )
                val iv = srcCfg?.signalInterval ?: cur.interval
                val feeTag = if (srcCfg?.useMakerFee ?: cur.useMakerFee) "MAKER" else "TAKER"
                _state.update { it.copy(appliedBanner = String.format(Locale.US, "Applied [%s | %s]", iv, feeTag)) }
            }
        }
    }

    private fun applyGridCandidateToBot(candidate: BacktestGridCandidate) {
        val cur = _state.value
        viewModelScope.launch {
            runtime.applyBacktestPreset(
                symbols = cur.selectedSymbols.toList(),
                interval = cur.interval,
                strategies = cur.selectedStrategies,
                useMakerFee = candidate.useMakerFee,
                strictFilters = candidate.strictFilters,
                trendPullback = candidate.pullback,
                slAtrOverride = candidate.slAtr,
                rrOverride = candidate.rr,
                leverage = cur.leverage,
                riskPerTrade = BigDecimal.valueOf((cur.riskPerTradePct / 100.0).coerceIn(0.001, 0.05)),
                regimeRoutingEnabled = cur.regimeRoutingEnabled
            )
            _state.update { it.copy(appliedBanner = "Applied ${candidate.label}") }
        }
    }

    companion object {
        private val DEFAULT_BACKTEST_SYMBOLS = listOf(
            "BTCUSDT", "ETHUSDT", "SOLUSDT", "BNBUSDT", "XRPUSDT", "DOGEUSDT"
        )
    }
}

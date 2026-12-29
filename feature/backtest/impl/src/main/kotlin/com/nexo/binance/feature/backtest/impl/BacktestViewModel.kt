package com.nexo.binance.feature.backtest.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.model.BacktestConfig
import com.nexo.binance.core.model.BacktestGridCandidate
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.feature.backtest.api.BacktestUiEvent
import com.nexo.binance.feature.backtest.api.BacktestUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class BacktestViewModel(
    private val runtime: BotRuntimeManager
) : ViewModel() {
    private val _state = MutableStateFlow(BacktestUiState())
    val state: StateFlow<BacktestUiState> = _state.asStateFlow()
    private var btJob: Job? = null

    init {
        viewModelScope.launch {
            runtime.configState.collect { cfg ->
                val count = runCatching { runtime.getCachedCandleSummary(cfg.symbols) }.getOrDefault(0)
                _state.update {
                    it.copy(
                        availableSymbols = cfg.symbols,
                        selectedSymbols = it.selectedSymbols.intersect(cfg.symbols.toSet()).ifEmpty { cfg.symbols.toSet() },
                        interval = cfg.signalInterval,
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
            is BacktestUiEvent.SelectInterval -> _state.update { it.copy(interval = event.interval) }
            is BacktestUiEvent.ToggleStrategy -> _state.update { cur ->
                val next = cur.selectedStrategies.toMutableSet()
                if (!next.add(event.strategy) && next.size > 1) next.remove(event.strategy)
                cur.copy(selectedStrategies = next)
            }
            is BacktestUiEvent.ToggleSymbol -> _state.update { cur ->
                val next = cur.selectedSymbols.toMutableSet()
                if (!next.add(event.symbol) && next.size > 1) next.remove(event.symbol)
                cur.copy(selectedSymbols = next)
            }
            is BacktestUiEvent.SetUseMakerFee -> _state.update { it.copy(useMakerFee = event.useMaker) }
            is BacktestUiEvent.SelectExitMode -> _state.update { it.copy(exitMode = event.exitMode) }
            BacktestUiEvent.Run -> startBacktest()
            BacktestUiEvent.RunGridSearch -> startGridSearch()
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
                    statusText = "Preparing candles…"
                )
            }
            try {
                val baseCfg = (overrideConfig ?: runtime.configState.value).copy(
                    signalInterval = cur.interval,
                    activeStrategies = cur.selectedStrategies
                )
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

    private fun applyCalibratedSlippage() {
        val rate = _state.value.recommendedSlippageRate ?: return
        viewModelScope.launch {
            runtime.applyCalibratedSlippage(rate)
            val pctTxt = rate.multiply(java.math.BigDecimal(100)).stripTrailingZeros().toPlainString()
            _state.update { it.copy(appliedBanner = "Slippage p75 → $pctTxt%") }
        }
    }

    private fun startGridSearch() {
        if (btJob?.isActive == true) return
        val cur = _state.value
        btJob = viewModelScope.launch {
            _state.update { it.copy(isRunning = true, progress = 0.02f, errorText = null, appliedBanner = null, statusText = "Preparing grid search…") }
            try {
                val baseCfg = (cur.aiBotConfigOverride ?: runtime.configState.value).copy(signalInterval = cur.interval)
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
            val botOverrides = cur.aiBotConfigOverride ?: srcCfg?.botConfig
            runtime.applyBacktestPreset(
                symbols = (srcCfg?.symbols ?: cur.selectedSymbols.toList()),
                interval = srcCfg?.signalInterval ?: cur.interval,
                strategies = srcCfg?.strategies ?: cur.selectedStrategies,
                useMakerFee = srcCfg?.useMakerFee ?: cur.useMakerFee,
                strictFilters = botOverrides?.strictEntryFiltersEnabled,
                trendPullback = botOverrides?.trendPullbackEnabled
            )
            _state.update { it.copy(appliedBanner = "Applied [${srcCfg?.signalInterval ?: cur.interval} | ${if (srcCfg?.useMakerFee ?: cur.useMakerFee) "MAKER" else "TAKER"}]") }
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
                rrOverride = candidate.rr
            )
            _state.update { it.copy(appliedBanner = "Applied ${candidate.label}") }
        }
    }
}

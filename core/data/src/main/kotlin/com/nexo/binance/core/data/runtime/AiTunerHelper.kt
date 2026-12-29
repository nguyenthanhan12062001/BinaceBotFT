package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.data.local.LocalBotStore
import com.nexo.binance.core.data.network.BinanceFuturesClient
import com.nexo.binance.core.model.AiRegimeProposal
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.Candle
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.TimeframeProfile
import kotlinx.coroutines.delay

/**
 * Interval-aware OOS sample thresholds, multi-page historical loading, and safe BotConfig merging
 * for Verified Auto-Tuner (replaces the old 1500-candle 1m ceiling & hardcoded 100-trade OOS rule).
 */
internal object AiTunerHelper {

    fun minOosTradesForInterval(interval: String): Int = when (interval) {
        "1m" -> 35
        "5m" -> 18
        "15m" -> 10
        "30m" -> 6
        "1h" -> 5
        else -> 4
    }

    fun lookbackDaysForInterval(interval: String): Int = when (interval) {
        "1m" -> 2
        "5m" -> 4
        "15m" -> 10
        "30m", "1h" -> 21
        else -> 30
    }

    fun isProposalUnchanged(cfg: BotConfig, raw: AiRegimeProposal): Boolean =
        (raw.targetPreset == null || raw.targetPreset == cfg.activeScenarioPreset) &&
            raw.targetInterval == cfg.signalInterval &&
            raw.targetStrategies == cfg.activeStrategies &&
            raw.useMakerFee == (cfg.entryOrderType == EntryOrderType.LIMIT_MAKER) &&
            (raw.strictEntryFilters == null || raw.strictEntryFilters == cfg.strictEntryFiltersEnabled) &&
            (raw.runnerModeEnabled == null || raw.runnerModeEnabled == cfg.runnerModeEnabled) &&
            (raw.partialTpR == null || kotlin.math.abs(raw.partialTpR!! - cfg.partialTpR) < 0.02) &&
            (raw.slAtrOverride == null || cfg.slAtrOverride == raw.slAtrOverride)

    fun applyProposalToConfig(cur: BotConfig, proposal: AiRegimeProposal): BotConfig {
        val base = proposal.targetPreset?.let { mergeScenarioPreset(cur, it) } ?: cur
        return base.copy(
            signalInterval = proposal.targetInterval,
            activeStrategies = proposal.targetStrategies.ifEmpty { base.activeStrategies },
            entryOrderType = if (proposal.useMakerFee) EntryOrderType.LIMIT_MAKER else EntryOrderType.MARKET,
            strictEntryFiltersEnabled = proposal.strictEntryFilters ?: base.strictEntryFiltersEnabled,
            runnerModeEnabled = proposal.runnerModeEnabled ?: base.runnerModeEnabled,
            partialTpR = proposal.partialTpR?.coerceIn(0.6, 1.5) ?: base.partialTpR,
            slAtrOverride = proposal.slAtrOverride?.coerceIn(1.2, 3.5) ?: base.slAtrOverride
        )
    }

    suspend fun loadTunerCandles(
        symbols: List<String>,
        targetInterval: String,
        days: Int,
        restClient: BinanceFuturesClient,
        localStore: LocalBotStore
    ): Map<String, List<Candle>> {
        val profile = TimeframeProfile.forInterval(targetInterval)
        val stepMs = profile.intervalMinutes.coerceAtLeast(1) * 60_000L
        val endMs = (System.currentTimeMillis() / stepMs) * stepMs
        val startMs = endMs - days.toLong() * 86_400_000L
        val expectedBars = ((endMs - startMs) / stepMs).toInt().coerceAtLeast(100)

        return symbols.associateWith { sym ->
            val cached = localStore.loadCachedCandles(sym, targetInterval, startMs)
            if (cached.size >= (expectedBars * 0.85).toInt()) {
                cached
            } else {
                val downloaded = mutableListOf<Candle>()
                var cursor = cached.lastOrNull()?.let { it.openTimeMs + stepMs } ?: startMs
                var pages = 0
                while (cursor < endMs && pages < 4) {
                    val batch = restClient.fetchKlines(
                        symbol = sym,
                        interval = targetInterval,
                        limit = 1500,
                        startTimeMs = cursor,
                        endTimeMs = endMs - 1L,
                        dropForming = true
                    )
                    if (batch.isEmpty()) break
                    downloaded += batch
                    val next = batch.last().openTimeMs + stepMs
                    if (next <= cursor) break
                    cursor = next
                    pages++
                    delay(80L)
                }
                if (downloaded.isNotEmpty()) {
                    localStore.cacheCandles(sym, targetInterval, downloaded)
                }
                val merged = (cached + downloaded)
                    .distinctBy { it.openTimeMs }
                    .sortedBy { it.openTimeMs }
                    .filter { it.openTimeMs >= startMs }
                if (merged.size >= 80) merged
                else restClient.fetchKlines(sym, targetInterval, limit = 1500, dropForming = true)
            }
        }
    }
}

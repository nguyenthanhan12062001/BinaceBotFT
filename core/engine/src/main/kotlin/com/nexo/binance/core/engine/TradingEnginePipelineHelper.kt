package com.nexo.binance.core.engine

import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.EngineState
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.OrderflowSnapshot
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SignalAuditRecord
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TrendCandle
import java.math.BigDecimal

/**
 * Shared cooldown & conviction helpers for TradingEngine's blocking and non-blocking paths,
 * keeping TradingEngine.kt concise and preventing divergence between entry flows.
 */
internal object TradingEnginePipelineHelper {

    fun applyScopedCooldownsOnClose(
        state: EngineState,
        slot: PositionSlot,
        net: BigDecimal,
        now: Long,
        cfg: BotConfig,
        onLog: (LogLevel, String, String, Boolean) -> Unit
    ): EngineState {
        val isLoss = net < BigDecimal.ZERO
        val losses = if (isLoss) state.consecutiveLosses + 1 else 0
        val cooldown = AdaptiveCooldown(cfg.cooldownMinutes, cfg.maxCooldownMinutes)
        val cooldownUntil = if (losses >= cfg.maxConsecutiveLosses) {
            val mins = cooldown.durationMinutes(losses)
            onLog(LogLevel.WARN, "RISK", "Cooldown active (${mins}m00s) after $losses consecutive losses", false)
            now + mins * 60_000L
        } else {
            state.cooldownUntilMs
        }

        val symLoss = if (isLoss) (state.symbolLossStreaks[slot.symbol] ?: 0) + 1 else 0
        val scopedKey = "${slot.symbol}:${slot.strategy.id}"
        val symStratLoss = if (isLoss) (state.strategyLossStreaks[scopedKey] ?: 0) + 1 else 0

        val fastStopOut = cfg.antiCrowdMode && isLoss &&
            (now - slot.openTimeMs) < 2L * cfg.activeProfile.intervalMinutes * 60_000L
        val symCooldowns = if (fastStopOut) {
            onLog(LogLevel.WARN, "RISK", "Anti-Crowd: khóa ${slot.symbol} ${cfg.cooldownMinutes * 2}m sau SL nhanh (<2 nến)", false)
            state.symbolCooldowns + (slot.symbol to now + cfg.cooldownMinutes * 2L * 60_000L)
        } else state.symbolCooldowns

        val stratCooldowns = when {
            symStratLoss >= 3 -> {
                onLog(LogLevel.WARN, "RISK", "Khóa ${slot.symbol}:${slot.strategy.shortCode} ${cfg.cooldownMinutes * 2}m sau $symStratLoss lệnh lỗ liên tiếp", false)
                state.strategyCooldowns + (scopedKey to now + cfg.cooldownMinutes * 2L * 60_000L)
            }
            symStratLoss == 2 -> {
                onLog(LogLevel.WARN, "RISK", "Khóa ${slot.symbol}:${slot.strategy.shortCode} ${cfg.cooldownMinutes}m sau 2 lệnh lỗ liên tiếp", false)
                state.strategyCooldowns + (scopedKey to now + cfg.cooldownMinutes * 60_000L)
            }
            else -> state.strategyCooldowns
        }

        val lossStreakRiskHalf = if (isLoss) (losses >= 3 || state.lossStreakRiskHalf) else false
        if (!state.lossStreakRiskHalf && lossStreakRiskHalf) {
            onLog(LogLevel.WARN, "RISK", "Chuỗi $losses lệnh lỗ liên tiếp -> Tự động hạ Risk còn 0.5x cho tới khi thắng lại 1 lệnh", true)
        } else if (state.lossStreakRiskHalf && !lossStreakRiskHalf) {
            onLog(LogLevel.INFO, "RISK", "Đã thắng lại -> Khôi phục hệ số Risk 1.0x bình thường", false)
        }

        return state.copy(
            consecutiveLosses = losses,
            cooldownUntilMs = cooldownUntil,
            symbolLossStreaks = state.symbolLossStreaks + (slot.symbol to symLoss),
            strategyLossStreaks = state.strategyLossStreaks + (scopedKey to symStratLoss),
            symbolCooldowns = symCooldowns,
            strategyCooldowns = stratCooldowns,
            lossStreakRiskHalf = lossStreakRiskHalf
        )
    }

    fun isCooldownBlocked(
        state: EngineState,
        symbol: String,
        strategy: StrategyId,
        now: Long,
        regimeLabel: String,
        onSignalAudit: (SignalAuditRecord) -> Unit,
        onLog: (LogLevel, String, String, Boolean) -> Unit
    ): Boolean {
        if ((state.symbolCooldowns[symbol] ?: 0L) > now) {
            onSignalAudit(SignalAuditRecord(now, symbol, null, strategy, regimeLabel, false, "symbol_cooldown"))
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol: cặp đang tạm khóa sau SL nhanh", false)
            return true
        }
        val scopedKey = "$symbol:${strategy.id}"
        if ((state.strategyCooldowns[scopedKey] ?: state.strategyCooldowns[strategy.id] ?: 0L) > now) {
            onSignalAudit(SignalAuditRecord(now, symbol, null, strategy, regimeLabel, false, "strategy_cooldown"))
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol [${strategy.shortCode}]: cặp×chiến lược đang tạm khóa", false)
            return true
        }
        return false
    }

    fun evaluateConviction(
        side: PositionSide,
        strategy: StrategyId,
        regimeWeight: Double,
        isQuietRegime: Boolean,
        consensusCount: Int,
        signalFrame: List<AnalyzedCandle>,
        basePlan: ExitPlan,
        btcTrend: List<TrendCandle>?,
        flow: OrderflowSnapshot?,
        cfg: BotConfig,
        leaderRank: LeaderRankInfo? = null
    ): Pair<ConvictionOutcome, ExitPlan> {
        val outcome = ConvictionScorer.evaluate(
            side = side,
            strategy = strategy,
            regimeWeight = regimeWeight,
            isQuietRegime = isQuietRegime,
            consensusCount = consensusCount,
            signalFrame = signalFrame,
            plan = basePlan,
            btcTrend = btcTrend,
            flow = flow,
            cfg = cfg,
            leaderRank = leaderRank
        )
        return outcome to ConvictionScorer.applyAdjustedTp(basePlan, outcome)
    }

    internal data class ResolvedVoteWithGrid(
        val vote: StrategyVoteResult?,
        val regime: MarketRegime,
        val adaptiveRegime: AdaptiveRegime?,
        val skipReason: String?,
        val detail: String?,
        val gridBasePlan: ExitPlan?
    )

    fun resolveVoteWithGrid(
        symbol: String,
        strategies: List<TradingStrategy>,
        found: Map<TradingStrategy, PositionSide?>,
        signalFrame: List<AnalyzedCandle>,
        trendFrame: List<TrendCandle>?,
        cfg: BotConfig,
        preAdaptiveLabel: String,
        nowMs: Long = 0L,
        flow: OrderflowSnapshot? = null,
        fundingRate: Double? = null,
        btcSignalFrame: List<AnalyzedCandle>? = null,
        betaVsBtc: Double = 1.0,
        memoryWeightProvider: (StrategyId) -> Double
    ): ResolvedVoteWithGrid {
        val pairStrat = strategies.firstOrNull { it.id == StrategyId.PAIR_SPREAD }
        val enrichedFound = if (pairStrat != null && found[pairStrat] == null && btcSignalFrame != null) {
            val crossSig = PairSpreadStrategy.generateCrossSignal(
                symbol = symbol,
                signal = signalFrame,
                btcSignal = btcSignalFrame,
                betaVsBtc = betaVsBtc,
                trend = trendFrame,
                profile = cfg.activeProfile,
                config = cfg
            )
            if (crossSig != null) found + (pairStrat to crossSig) else found
        } else found

        if (!cfg.regimeRoutingEnabled) {
            val reg = RegimeRouter.detectRegime(signalFrame.last(), trendFrame?.lastOrNull(), cfg, symbol = symbol)
            val (v, skip) = resolveStrategyVote(enrichedFound, cfg.requireConsensus, strategies.size)
            return ResolvedVoteWithGrid(v, reg, null, skip, null, null)
        }
        val weighted = RegimeRouter.resolveWeightedVote(
            enrichedFound, signalFrame.last(), trendFrame?.lastOrNull(), cfg, symbol = symbol, signalFrame = signalFrame,
            memoryWeightProvider = memoryWeightProvider, nowMs = nowMs, fundingRate = fundingRate
        )
        if (weighted.vote != null) {
            return ResolvedVoteWithGrid(weighted.vote, weighted.regime, weighted.adaptiveRegime, weighted.skipReason, weighted.detail, null)
        }
        val hasAnyStrategySignal = enrichedFound.values.any { it != null }
        val hasConflict = weighted.skipReason?.contains("conflict", ignoreCase = true) == true ||
            weighted.skipReason?.contains("xung đột", ignoreCase = true) == true
        if (!hasConflict && cfg.crowdPainSignalsEnabled) {
            val pain = QuantAlphaEngine.detectSqueezeTrap(signalFrame, flow, cfg)
                ?: QuantAlphaEngine.detectPostFlushSnapback(signalFrame, flow, cfg)
            if (pain != null) {
                val owner = strategies.firstOrNull { it.id == pain.owner } ?: strategies.first()
                val painVote = StrategyVoteResult(
                    side = pain.side,
                    agreeing = listOf(owner),
                    consensusCount = 1,
                    hadConflict = false
                )
                return ResolvedVoteWithGrid(painVote, weighted.regime, weighted.adaptiveRegime, null, pain.reason, null)
            }
        }
        if (!hasConflict && cfg.btcLeadLagEnabled) {
            val lagSig = QuantAlphaEngine.detectBtcLeadLag(
                symbol = symbol,
                signalFrame = signalFrame,
                btcSignalFrame = btcSignalFrame,
                betaVsBtc = betaVsBtc,
                flow = flow,
                cfg = cfg
            )
            if (lagSig != null) {
                val owner = strategies.firstOrNull { it.id == lagSig.owner } ?: strategies.first()
                val lagVote = StrategyVoteResult(
                    side = lagSig.side,
                    agreeing = listOf(owner),
                    consensusCount = 1,
                    hadConflict = false
                )
                return ResolvedVoteWithGrid(lagVote, weighted.regime, weighted.adaptiveRegime, null, lagSig.reason, null)
            }
        }
        if (!hasAnyStrategySignal) {
            val gridSig = MicroGridRangeHelper.trySignal(symbol, signalFrame, weighted.adaptiveRegime, strategies, cfg, trend = trendFrame)
            if (gridSig != null) {
                val gridVote = StrategyVoteResult(
                    side = gridSig.side,
                    agreeing = listOf(gridSig.owner),
                    consensusCount = 1,
                    hadConflict = false
                )
                return ResolvedVoteWithGrid(gridVote, weighted.regime, weighted.adaptiveRegime, null, gridSig.detail, gridSig.plan)
            }
        }
        return ResolvedVoteWithGrid(null, weighted.regime, weighted.adaptiveRegime, weighted.skipReason, weighted.detail, null)
    }
}

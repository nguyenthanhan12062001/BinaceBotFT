package com.nexo.binance.core.engine

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.model.AiPositionWatchAdvice
import com.nexo.binance.core.model.AiWatchAction
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.TrendCandle
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.math.abs

import com.nexo.binance.core.model.StrategyId

internal fun newEngineOrderId(tag: String): String =
    "FVB7-$tag-${UUID.randomUUID().toString().replace("-", "").take(16)}"

/**
 * Monotonic stop-loss invariant (P0-2): stop can ONLY move in the favorable direction
 * (never loosen): max for LONG, min for SHORT.
 */
internal fun tightenStopPrice(
    side: PositionSide,
    currentStop: BigDecimal?,
    candidateStop: BigDecimal?
): BigDecimal? {
    if (candidateStop == null) return currentStop
    if (currentStop == null) return candidateStop
    return if (side == PositionSide.LONG) currentStop.max(candidateStop) else currentStop.min(candidateStop)
}

internal fun syncSlotPosition(
    slot: PositionSlot,
    pos: Pair<BigDecimal, BigDecimal>,
    markPrice: BigDecimal,
    cfg: BotConfig,
    filter: ExchangeFilter?
): PositionSlot {
    val qty = pos.first
    val entry = pos.second
    val notional = qty * entry
    val cost = SizingUtils.lossRoundTripCost(cfg, slot.strategy)
    val risk = notional * (BigDecimal.valueOf(slot.plan.slPct) + cost)
    val margin = notional.divide(BigDecimal.valueOf(cfg.leverage.coerceAtLeast(1).toLong()), 8, RoundingMode.HALF_UP)
    val levels = filter?.let { SizingUtils.protectionLevels(slot.side, entry, it.tickSize, slot.plan, cfg, slot.strategy) }
    val safeStop = tightenStopPrice(slot.side, slot.stopPrice, levels?.first)
    return slot.copy(
        qty = qty,
        entryPrice = entry,
        markPrice = markPrice,
        riskUsdt = risk,
        marginUsdt = margin,
        stopPrice = safeStop,
        targetPrice = levels?.second ?: slot.targetPrice
    )
}

internal fun isWeekendUtc(ms: Long): Boolean {
    val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = ms }
    val dow = cal.get(Calendar.DAY_OF_WEEK)
    return dow == Calendar.SATURDAY || dow == Calendar.SUNDAY
}

/**
 * Returns the opposing BTC macro trend side if the entry goes against BTC's clear trend,
 * or null if the entry is permitted.
 */
internal fun checkBtcMacroConflict(
    symbol: String,
    side: PositionSide,
    btcTrend: List<TrendCandle>?
): PositionSide? {
    if (symbol.equals("BTCUSDT", ignoreCase = true)) return null
    val btcLast = btcTrend?.lastOrNull() ?: return null
    val btcEma = btcLast.trendEma ?: return null
    if (btcLast.candle.close <= 0.0) return null
    val btcSlope = btcLast.slope
    val btcSide = if (btcLast.candle.close > btcEma) PositionSide.LONG else PositionSide.SHORT
    val clearSlope = btcSlope == null || (
        abs(btcSlope) / btcLast.candle.close >= 0.00002 &&
            (btcSlope > 0.0) == (btcSide == PositionSide.LONG)
        )
    return if (clearSlope && side != btcSide) btcSide else null
}

/**
 * Checks live funding rate and book spread guards. Returns a human-readable skip reason or null.
 */
internal fun checkTelemetryGuard(
    side: PositionSide,
    fundingRate: Double?,
    spreadPct: Double?,
    cfg: BotConfig
): String? {
    if (fundingRate != null) {
        val adverse = (side == PositionSide.LONG && fundingRate > cfg.maxFundingRateAbs) ||
            (side == PositionSide.SHORT && fundingRate < -cfg.maxFundingRateAbs)
        if (adverse) {
            return "funding=${String.format(Locale.US, "%.4f%%", fundingRate * 100.0)} exceeds limit"
        }
    }
    if (spreadPct != null && spreadPct > cfg.maxSpreadPct) {
        return "spread=${String.format(Locale.US, "%.4f%%", spreadPct * 100.0)} too wide"
    }
    return null
}

internal fun effectiveTimeStopBars(strategy: StrategyId, cfg: BotConfig): Int {
    val isMeanRev = strategy.exitGroup == com.nexo.binance.core.model.StrategyExitGroup.MEAN_REVERSION
    return if (isMeanRev) kotlin.math.ceil(cfg.timeStopBars * 1.5).toInt() else cfg.timeStopBars
}

internal fun computeDecayedTpPct(
    elapsedRatio: Double,
    currentTpPct: Double,
    slPct: Double,
    feeFloor: Double
): Double {
    if (elapsedRatio < 0.65 || currentTpPct <= feeFloor) return currentTpPct
    val reduction = (elapsedRatio - 0.65).coerceIn(0.0, 0.20)
    return maxOf(feeFloor, currentTpPct * (1.0 - reduction))
}

internal data class TimeDecayEvaluation(
    val closeReason: String? = null,
    val tightenedPlan: com.nexo.binance.core.model.ExitPlan? = null
)

internal fun evaluateTimeDecayExit(
    slot: PositionSlot,
    currentMark: BigDecimal,
    cfg: BotConfig,
    nowMs: Long
): TimeDecayEvaluation {
    if (!cfg.timeDecayRoiEnabled || slot.strategy == StrategyId.EXTERNAL) return TimeDecayEvaluation()
    if (cfg.timeStopBars <= 0 || slot.entryPrice <= BigDecimal.ZERO || slot.plan.slPct <= 0.0) return TimeDecayEvaluation()
    val effBars = effectiveTimeStopBars(slot.strategy, cfg).coerceAtLeast(2)
    val maxOpenMs = effBars.toLong() * cfg.activeProfile.intervalMinutes * 60_000L
    if (maxOpenMs <= 0L) return TimeDecayEvaluation()
    val elapsedMs = (nowMs - slot.openTimeMs).coerceAtLeast(0L)
    val ratio = elapsedMs.toDouble() / maxOpenMs.toDouble()
    if (ratio < 0.65) return TimeDecayEvaluation()

    val dir = if (slot.side == PositionSide.LONG) 1.0 else -1.0
    val favRet = (currentMark.toDouble() / slot.entryPrice.toDouble() - 1.0) * dir
    val lossCost = SizingUtils.lossRoundTripCost(cfg, slot.strategy).toDouble()
    val feeFloor = maxOf(lossCost * 3.0, slot.plan.slPct * 1.05)
    if (ratio >= 0.85 && favRet >= feeFloor) {
        return TimeDecayEvaluation(closeReason = "time_decay_roi")
    }
    val nextTp = computeDecayedTpPct(ratio, slot.plan.tpPct, slot.plan.slPct, feeFloor)
    return if (nextTp < slot.plan.tpPct - 0.0006) {
        TimeDecayEvaluation(tightenedPlan = slot.plan.copy(tpPct = nextTp))
    } else TimeDecayEvaluation()
}

internal fun shouldTimeStopSlot(
    slot: PositionSlot,
    currentMark: BigDecimal,
    cfg: BotConfig,
    nowMs: Long
): Boolean {
    // P0-9: Never auto time-stop adopted manual/external positions.
    if (slot.strategy == StrategyId.EXTERNAL) return false
    if (cfg.timeStopBars <= 0 || slot.entryPrice <= BigDecimal.ZERO) return false
    val dir = if (slot.side == PositionSide.LONG) 1.0 else -1.0
    val favRet = (currentMark.toDouble() / slot.entryPrice.toDouble() - 1.0) * dir
    val effBars = effectiveTimeStopBars(slot.strategy, cfg).toLong()
    val maxOpenMs = effBars * cfg.activeProfile.intervalMinutes * 60_000L
    if (nowMs - slot.openTimeMs < maxOpenMs) return false
    return favRet < slot.plan.slPct * 0.5
}

internal fun buildClosedTradeRecord(
    slot: PositionSlot,
    res: TradeFillSummary,
    cfg: BotConfig,
    closeTimeMs: Long
): ClosedTradeRecord = ClosedTradeRecord(
    id = slot.clientOrderId,
    mode = cfg.mode,
    symbol = slot.symbol,
    side = slot.side,
    strategy = slot.strategy,
    consensusCount = slot.consensusCount,
    qty = slot.qty.toDouble(),
    entryPrice = slot.entryPrice.toDouble(),
    exitPrice = res.exitPrice.toDouble(),
    netPnl = res.netPnl.toDouble(),
    feeUsdt = res.totalFee.toDouble(),
    openTimeMs = slot.openTimeMs,
    closeTimeMs = closeTimeMs,
    exitReason = slot.closeReason ?: "sl_tp",
    signalInterval = cfg.signalInterval,
    slPct = slot.plan.slPct,
    tpPct = slot.plan.tpPct,
    feeTier = if (cfg.entryOrderType == EntryOrderType.LIMIT_MAKER) "MAKER" else "TAKER",
    mfePct = slot.plan.mfePct,
    maePct = slot.plan.maePct,
    fundingUsdt = res.fundingFee.toDouble(),
    regime = slot.regime
)

internal suspend fun verifyAndProtectSlot(
    key: String,
    slot: PositionSlot,
    exchange: ExchangeClient,
    cfg: BotConfig,
    filter: ExchangeFilter,
    onLog: (LogLevel, String, String, Boolean) -> Unit,
    onHalt: suspend (String) -> Unit,
    onEmergencyClose: suspend (String, String) -> Unit
): Boolean {
    val (baseStop, target) = SizingUtils.protectionLevels(slot.side, slot.entryPrice, filter.tickSize, slot.plan, cfg, slot.strategy)
    val stop = tightenStopPrice(slot.side, slot.stopPrice, baseStop) ?: baseStop
    val markCrossedTp = slot.markPrice > BigDecimal.ZERO &&
        if (slot.side == PositionSide.LONG) slot.markPrice >= target else slot.markPrice <= target
    val tpKind = if (cfg.makerTpEnabled && exchange.supportsMakerLimitTp && !markCrossedTp) "LIMIT" else "TAKE_PROFIT_MARKET"
    val want = setOf("STOP_MARKET" to stop, tpKind to target)

    fun matchesOrder(o: com.nexo.binance.core.model.ProtectionOrder, kind: String, trigger: BigDecimal): Boolean {
        if (o.type != kind || o.triggerPrice.compareTo(trigger) != 0) return false
        // 3.6: After partial TP, verify quantity matches when exchange reports qty.
        if (o.qty > BigDecimal.ZERO && slot.qty > BigDecimal.ZERO && o.qty.compareTo(slot.qty) != 0) return false
        return true
    }

    val have = exchange.protections(slot.symbol, slot.side)
    val allWantMatched = want.all { (kind, trigger) -> have.any { matchesOrder(it, kind, trigger) } }
    if (have.size == want.size && allWantMatched) return true

    suspend fun placeSingle(kind: String, trigger: BigDecimal) {
        if (kind == "LIMIT") {
            exchange.placeLimitTp(slot.symbol, slot.side, slot.qty, trigger, newEngineOrderId("LT"))
        } else {
            exchange.protectWithQty(slot.symbol, slot.side, kind, trigger, slot.qty, newEngineOrderId(kind.take(2)))
        }
    }

    try {
        // Install & verify replacement orders BEFORE canceling currently active ones.
        val missing = want.filter { (kind, trigger) -> have.none { matchesOrder(it, kind, trigger) } }
        for ((kind, trigger) in missing) {
            try {
                placeSingle(kind, trigger)
            } catch (exc: ExchangeException.Rejected) {
                if (exc.code == -4130) {
                    // P0-10 fallback: cancel existing same-type order, place new one, rollback old if fail.
                    val oldSame = have.filter { it.type == kind }
                    for (old in oldSame) runCatching { exchange.cancelProtection(slot.symbol, old.id) }
                    try {
                        placeSingle(kind, trigger)
                    } catch (inner: Exception) {
                        val rollback = oldSame.firstOrNull()
                        if (rollback != null) {
                            runCatching { placeSingle(kind, rollback.triggerPrice) }
                        }
                        throw inner
                    }
                } else if (exc.code == -2021) {
                    // Price already crossed new stop/tp trigger: close gracefully if SL crossed, else keep existing.
                    val alreadyHasSameType = have.any { it.type == kind }
                    if (kind == "STOP_MARKET" && !alreadyHasSameType) {
                        onLog(LogLevel.CRITICAL, "RISK", "Stop -2021 would immediately trigger for $key; closing position", true)
                        onEmergencyClose(key, "stop_crossed_2021")
                        return false
                    }
                    onLog(LogLevel.WARN, "RISK", "Bỏ qua cập nhật $kind cho $key (-2021 giá đã vượt mốc ${DecimalMath.formatQty(trigger)})", false)
                    return false
                } else {
                    throw exc
                }
            }
        }
        val current = exchange.protections(slot.symbol, slot.side)
        val verifiedAll = want.all { (kind, trigger) -> current.any { matchesOrder(it, kind, trigger) } }
        if (!verifiedAll) {
            throw IllegalStateException("could not verify newly placed SL/TP orders")
        }
        for (o in current) {
            val isWanted = want.any { (kind, trigger) -> matchesOrder(o, kind, trigger) }
            if (!isWanted) {
                exchange.cancelProtection(slot.symbol, o.id)
            }
        }
        onLog(
            LogLevel.INFO,
            "RISK",
            "SL/TP verified $key (SL=${DecimalMath.formatQty(stop)} | $tpKind=${DecimalMath.formatQty(target)} | qty=${DecimalMath.formatQty(slot.qty)})",
            false
        )
        return true
    } catch (exc: Exception) {
        val stillOpen = (slot.symbol to slot.side) in exchange.positions()
        if (!stillOpen) return false
        val remaining = exchange.protections(slot.symbol, slot.side)
        val remainingTypes = remaining.map { it.type }.toSet()
        val hasTp = "TAKE_PROFIT_MARKET" in remainingTypes || "LIMIT" in remainingTypes
        val hasSl = "STOP_MARKET" in remainingTypes
        // P0-5: Only halt immediately if position lacks protection; otherwise warn and retry next cycle.
        if (!hasSl) {
            onHalt("SL/TP missing on exchange $key: ${exc.message}")
            if (!hasTp) onEmergencyClose(key, "emergency")
        } else {
            onLog(LogLevel.WARN, "RISK", "SL/TP update warning for $key (existing SL still active): ${exc.message}", false)
        }
        return false
    }
}

internal suspend fun evaluateTrailingStopUpdate(
    key: String,
    slot: PositionSlot,
    currentMark: BigDecimal,
    atrPct: Double?,
    filter: ExchangeFilter,
    cfg: BotConfig,
    onLog: (LogLevel, String, String, Boolean) -> Unit,
    adx: Double? = null
): PositionSlot? {
    val markD = currentMark.toDouble()
    val prevAnchor = slot.plan.trailingAnchorPrice
    val nextAnchor = if (prevAnchor <= 0.0) {
        markD
    } else if (slot.side == PositionSide.LONG) {
        maxOf(prevAnchor, markD)
    } else {
        minOf(prevAnchor, markD)
    }
    val trailed = SizingUtils.computeTrailingStop(
        side = slot.side,
        anchorPrice = nextAnchor,
        currentStop = slot.stopPrice,
        atrPct = atrPct,
        tickSize = filter.tickSize,
        config = cfg,
        adx = adx,
        entryPrice = slot.entryPrice,
        slPct = slot.plan.slPct,
        strategy = slot.strategy
    )
    val safeTrailed = tightenStopPrice(slot.side, slot.stopPrice, trailed)
    val tightened = safeTrailed != null && (slot.stopPrice == null || safeTrailed.compareTo(slot.stopPrice) != 0)
    if (!tightened && nextAnchor == prevAnchor) return null
    if (tightened) {
        onLog(LogLevel.INFO, "RISK", "Trailing stop tightened $key -> ${DecimalMath.formatQty(safeTrailed)}", false)
    }
    return slot.copy(
        plan = slot.plan.copy(trailingAnchorPrice = nextAnchor),
        stopPrice = if (tightened) safeTrailed else slot.stopPrice
    )
}

internal fun computeAiSlotUpdate(
    slot: PositionSlot,
    advice: AiPositionWatchAdvice,
    currentMark: BigDecimal,
    atrPct: Double?,
    filter: ExchangeFilter,
    cfg: BotConfig
): PositionSlot? {
    if (slot.entryPrice <= BigDecimal.ZERO || currentMark <= BigDecimal.ZERO) return null
    val inProfit = if (slot.side == PositionSide.LONG) {
        currentMark > slot.entryPrice
    } else {
        currentMark < slot.entryPrice
    }
    return when (advice.action) {
        AiWatchAction.MOVE_BE -> {
            if (!inProfit || slot.plan.breakevenMoved) return null
            val updatedPlan = slot.plan.copy(breakevenMoved = true)
            val (newStop, newTarget) = SizingUtils.protectionLevels(slot.side, slot.entryPrice, filter.tickSize, updatedPlan, cfg)
            val safeStop = tightenStopPrice(slot.side, slot.stopPrice, newStop)
            slot.copy(plan = updatedPlan, stopPrice = safeStop, targetPrice = newTarget)
        }
        AiWatchAction.TIGHTEN_TRAIL -> {
            val trailCandidate = SizingUtils.computeTrailingStop(
                side = slot.side,
                anchorPrice = currentMark.toDouble(),
                currentStop = slot.stopPrice,
                atrPct = atrPct,
                tickSize = filter.tickSize,
                config = cfg
            )
            val curStop = slot.stopPrice
            val better = when {
                trailCandidate == null -> null
                curStop == null -> trailCandidate
                slot.side == PositionSide.LONG && trailCandidate > curStop && trailCandidate < currentMark -> trailCandidate
                slot.side == PositionSide.SHORT && trailCandidate < curStop && trailCandidate > currentMark -> trailCandidate
                else -> null
            } ?: return null
            slot.copy(
                plan = slot.plan.copy(trailingAnchorPrice = currentMark.toDouble()),
                stopPrice = better
            )
        }
        AiWatchAction.HOLD, AiWatchAction.CLOSE_EARLY, AiWatchAction.TAKE_PARTIAL_NOW, AiWatchAction.EXTEND_TP -> null
    }
}

internal data class SizedEntryMetrics(
    val mult: BigDecimal,
    val qty: BigDecimal,
    val notional: BigDecimal,
    val risk: BigDecimal,
    val margin: BigDecimal
)

internal fun applyAiRiskScale(
    current: SizedEntryMetrics,
    aiScaleRaw: Double,
    baseQty: BigDecimal,
    floorQty: BigDecimal,
    price: BigDecimal,
    slPct: Double,
    equity: BigDecimal,
    currentRisk: BigDecimal,
    currentMargin: BigDecimal,
    sameSideCount: Int,
    filter: ExchangeFilter,
    cfg: BotConfig,
    riskMgr: PortfolioRiskManager
): SizedEntryMetrics {
    val aiScale = aiScaleRaw.coerceIn(0.5, 1.0)
    if (abs(aiScale - 1.0) < 0.05) return current
    val candMult = current.mult.multiply(BigDecimal.valueOf(aiScale)).coerceIn(BigDecimal("0.25"), current.mult)
    val candQty = DecimalMath.roundStep(baseQty.multiply(candMult), filter.stepSize, RoundingMode.DOWN)
    if (candQty < floorQty || candQty > filter.maxQty) return current
    val candNotional = candQty * price
    val candRisk = candNotional * (BigDecimal.valueOf(slPct) + SizingUtils.effectiveRoundTripCost(cfg))
    val candMargin = candNotional.divide(BigDecimal.valueOf(cfg.leverage.toLong()), 8, RoundingMode.HALF_UP)
    val (candOk, _) = riskMgr.authorize(equity, currentRisk, candRisk, currentMargin, candMargin, sameSideCount)
    return if (candOk) SizedEntryMetrics(candMult, candQty, candNotional, candRisk, candMargin) else current
}

internal data class StrategyVoteResult(
    val side: PositionSide,
    val agreeing: List<TradingStrategy>,
    val consensusCount: Int,
    val hadConflict: Boolean
)

internal fun resolveStrategyVote(
    found: Map<TradingStrategy, PositionSide?>,
    requireConsensus: Boolean,
    totalStrategies: Int
): Pair<StrategyVoteResult?, String?> {
    val longAgree = found.filterValues { it == PositionSide.LONG }.keys.toList()
    val shortAgree = found.filterValues { it == PositionSide.SHORT }.keys.toList()
    if (longAgree.isEmpty() && shortAgree.isEmpty()) return null to null

    if (longAgree.isNotEmpty() && shortAgree.isNotEmpty()) {
        if (requireConsensus) {
            return null to "conflicting strategy signals (L=${longAgree.size} vs S=${shortAgree.size})"
        }
        if (longAgree.size == shortAgree.size) {
            return null to "tied conflicting signals (${longAgree.size} vs ${shortAgree.size})"
        }
        val winSide = if (longAgree.size > shortAgree.size) PositionSide.LONG else PositionSide.SHORT
        val winners = if (winSide == PositionSide.LONG) longAgree else shortAgree
        return StrategyVoteResult(winSide, winners, winners.size, hadConflict = true) to null
    }

    val winSide = if (longAgree.isNotEmpty()) PositionSide.LONG else PositionSide.SHORT
    val winners = if (winSide == PositionSide.LONG) longAgree else shortAgree
    if (requireConsensus && totalStrategies >= 2 && winners.size < 2) {
        return null to "consensus ${winners.size}/$totalStrategies < 2"
    }
    return StrategyVoteResult(winSide, winners, winners.size, hadConflict = false) to null
}

internal suspend fun executePartialOrScaledExit(
    key: String,
    initial: PositionSlot,
    currentMark: BigDecimal,
    filter: ExchangeFilter,
    cfg: BotConfig,
    exchange: ExchangeClient,
    scaledEnabled: Boolean,
    onCommitSlot: suspend (PositionSlot) -> Unit,
    onLog: (LogLevel, String, String, Boolean) -> Unit
): PositionSlot {
    var slot = initial
    val scaledStepDone = slot.plan.scaledStep
    val minNotionalQty = DecimalMath.roundStep(filter.minNotional.divide(currentMark, 10, RoundingMode.UP), filter.stepSize, RoundingMode.UP)
    val minAllowed = filter.minQty.max(minNotionalQty)

    if (scaledEnabled && scaledStepDone < 2 && slot.plan.slPct > 0.0 && slot.entryPrice > BigDecimal.ZERO) {
        val dir = if (slot.side == PositionSide.LONG) 1.0 else -1.0
        val favR = ((currentMark.toDouble() / slot.entryPrice.toDouble() - 1.0) * dir) / slot.plan.slPct
        val targetR = if (scaledStepDone == 0) 1.0 else 2.0
        if (favR < targetR) return slot
        val frac = if (scaledStepDone == 0) 0.30 else 0.43
        val partQty = DecimalMath.roundStep(slot.qty.multiply(BigDecimal.valueOf(frac)), filter.stepSize, RoundingMode.DOWN)
        val remaining = slot.qty - partQty
        if (partQty >= minAllowed && remaining >= minAllowed) {
            runCatching {
                exchange.partialTakeProfit(slot.symbol, slot.side, partQty, currentMark, newEngineOrderId("ST"), cfg.makerTpEnabled)
                val nextStep = scaledStepDone + 1
                val updatedPlan = slot.plan.copy(breakevenMoved = true, partialTpTaken = nextStep >= 2, scaledStep = nextStep)
                val (newStop, newTarget) = SizingUtils.protectionLevels(slot.side, slot.entryPrice, filter.tickSize, updatedPlan, cfg)
                val safeStop = tightenStopPrice(slot.side, slot.stopPrice, newStop)
                slot = slot.copy(qty = remaining, plan = updatedPlan, stopPrice = safeStop, targetPrice = newTarget)
                onCommitSlot(slot)
                onLog(LogLevel.INFO, "TRADE", "Scaled Exit T$nextStep (@${targetR}R) closed $key qty=${DecimalMath.formatQty(partQty)}", true)
            }.onFailure { err -> onLog(LogLevel.WARN, "ENGINE", "Scaled Exit skipped $key: ${err.message}", false) }
            return slot
        } else if (scaledStepDone >= 1) {
            slot = slot.copy(plan = slot.plan.copy(partialTpTaken = true, breakevenMoved = true, scaledStep = 2))
            onCommitSlot(slot)
            return slot
        }
    }

    if (!cfg.partialTpEnabled || slot.plan.partialTpTaken || slot.plan.scaledStep > 0 ||
        !SizingUtils.reachedPartialTp(slot.side, slot.entryPrice, currentMark, slot.plan, cfg, slot.strategy)
    ) {
        return slot
    }
    val partQty = ProfitGuards.partialTpQty(slot.qty, filter.stepSize, cfg)
    val remaining = slot.qty - partQty
    if (partQty >= minAllowed && remaining >= minAllowed) {
        runCatching {
            exchange.partialTakeProfit(slot.symbol, slot.side, partQty, currentMark, newEngineOrderId("PT"), cfg.makerTpEnabled)
            val updatedPlan = slot.plan.copy(partialTpTaken = true, breakevenMoved = true)
            val (newStop, newTarget) = SizingUtils.protectionLevels(slot.side, slot.entryPrice, filter.tickSize, updatedPlan, cfg)
            val safeStop = tightenStopPrice(slot.side, slot.stopPrice, newStop)
            slot = slot.copy(qty = remaining, plan = updatedPlan, stopPrice = safeStop, targetPrice = newTarget)
            onCommitSlot(slot)
            onLog(LogLevel.INFO, "TRADE", "Partial TP ${ProfitGuards.partialTpPctLabel(cfg)} closed $key qty=${DecimalMath.formatQty(partQty)}", true)
        }.onFailure { err -> onLog(LogLevel.WARN, "ENGINE", "Partial TP skipped $key: ${err.message}", false) }
    } else {
        slot = slot.copy(plan = slot.plan.copy(partialTpTaken = true))
        onCommitSlot(slot)
    }
    return slot
}

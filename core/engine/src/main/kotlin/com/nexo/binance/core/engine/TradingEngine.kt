package com.nexo.binance.core.engine

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.EngineState
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SlotStatus
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TrendCandle
import com.nexo.binance.core.model.BotConfig
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Pure Kotlin port of runtime/engine.py.
 * Preserves slot state machine (opening -> open -> closing), fail-closed risk gates,
 * verify-before-cancel SL/TP replacement, Safety Halt, and real ClosedTradeRecord callbacks.
 */
class TradingEngine(
    private val exchange: ExchangeClient,
    private val filtersProvider: () -> Map<String, ExchangeFilter>,
    private val configProvider: () -> BotConfig,
    initialState: EngineState,
    private val onStateChanged: suspend (EngineState) -> Unit,
    private val onTradeClosed: suspend (ClosedTradeRecord) -> Unit,
    private val onLog: (LogLevel, String, String, Boolean) -> Unit,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val telemetryProvider: (String) -> Pair<Double?, Double?> = { null to null },
    private val atrPctProvider: (String) -> Double? = { null },
    private val btcTrendProvider: () -> List<TrendCandle>? = { null }
) {
    private var state: EngineState = initialState
    private val dateFormatter = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    private fun utcDay(ms: Long): String = synchronized(dateFormatter) {
        dateFormatter.format(Date(ms))
    }

    fun currentState(): EngineState = state

    private fun newId(tag: String): String =
        "FVB7-$tag-${UUID.randomUUID().toString().replace("-", "").take(16)}"

    private suspend fun commit(next: EngineState) {
        state = if (exchange is PaperExchange) {
            next.copy(paperState = exchange.snapshot())
        } else {
            next
        }
        onStateChanged(state)
    }

    suspend fun halt(reason: String) {
        onLog(LogLevel.CRITICAL, "ENGINE", "SAFETY HALT: $reason", false)
        commit(state.copy(haltReason = reason))
    }

    suspend fun clearHalt() {
        onLog(LogLevel.WARN, "ENGINE", "Safety Halt cleared by operator", false)
        commit(state.copy(haltReason = null))
    }

    suspend fun resetDailyBaseline() {
        val equity = exchange.equityBalance()
        val day = utcDay(nowMs())
        onLog(LogLevel.WARN, "ENGINE", "Baseline reset: day_start=peak=${DecimalMath.formatPlain(equity)}", false)
        commit(
            state.copy(
                dayUtc = day,
                dayStartEquity = equity,
                peakEquity = equity,
                tradesToday = 0
            )
        )
    }

    suspend fun account(): BigDecimal {
        val equity = exchange.equityBalance()
        val day = utcDay(nowMs())
        var next = state
        if (next.dayUtc != day) {
            next = next.copy(dayUtc = day, dayStartEquity = equity, tradesToday = 0)
        }
        if (equity > next.peakEquity) {
            next = next.copy(peakEquity = equity)
        }
        if (next != state) {
            commit(next)
        }
        return equity
    }

    fun blockReason(equity: BigDecimal, pauseNewEntries: Boolean): String? {
        val cfg = configProvider()
        val halt = state.haltReason
        if (!halt.isNullOrBlank()) return "halt: $halt"
        if (pauseNewEntries) return "paused by operator"
        if (nowMs() < state.cooldownUntilMs) return "cooldown active"
        val dayStart = state.dayStartEquity
        if (dayStart > BigDecimal.ZERO && dayStart - equity >= dayStart * cfg.maxDailyLossPct) {
            return "daily loss limit reached"
        }
        val peak = state.peakEquity
        if (peak > BigDecimal.ZERO && peak - equity >= peak * cfg.maxDrawdownPct) {
            return "max drawdown limit reached"
        }
        if (state.tradesToday >= cfg.maxDailyTrades) {
            return "max daily trades reached"
        }
        return null
    }

    suspend fun manage() {
        val livePositions = exchange.positions()
        val liveKeys = livePositions.keys.map { "${it.first}:${it.second.id}" }.toSet()
        for (foreignKey in liveKeys - state.slots.keys) {
            val expected = "foreign position $foreignKey"
            if (state.haltReason != expected) {
                halt(expected)
            }
        }
        for (key in state.slots.keys.toList()) {
            val slot = state.slots[key] ?: continue
            val parts = key.split(":")
            val posPair = livePositions[parts[0] to PositionSide.valueOf(parts[1])]
            try {
                manageSlot(key, slot, posPair)
            } catch (exc: Exception) {
                halt("position reconcile error $key: ${exc::class.simpleName}")
            }
        }
    }

    private fun syncSlotPosition(slot: PositionSlot, pos: Pair<BigDecimal, BigDecimal>, markPrice: BigDecimal): PositionSlot {
        val cfg = configProvider()
        val qty = pos.first
        val entry = pos.second
        val notional = qty * entry
        val cost = DecimalMath.TWO * (cfg.feeRate + cfg.slippageRate)
        val risk = notional * (BigDecimal.valueOf(slot.plan.slPct) + cost)
        val margin = notional.divide(BigDecimal.valueOf(cfg.leverage.toLong()), 8, RoundingMode.HALF_UP)
        val filter = filtersProvider()[slot.symbol]
        val levels = filter?.let { SizingUtils.protectionLevels(slot.side, entry, it.tickSize, slot.plan, cfg) }
        return slot.copy(
            qty = qty,
            entryPrice = entry,
            markPrice = markPrice,
            riskUsdt = risk,
            marginUsdt = margin,
            stopPrice = levels?.first ?: slot.stopPrice,
            targetPrice = levels?.second ?: slot.targetPrice
        )
    }

    private suspend fun manageSlot(key: String, initialSlot: PositionSlot, pos: Pair<BigDecimal, BigDecimal>?) {
        val cfg = configProvider()
        var slot = initialSlot
        val symbol = slot.symbol
        val side = slot.side

        if (slot.status == SlotStatus.OPENING) {
            if (pos != null) {
                val mark = runCatching { exchange.price(symbol) }.getOrDefault(pos.second)
                slot = syncSlotPosition(slot, pos, mark).copy(status = SlotStatus.OPEN)
                commit(
                    state.copy(
                        slots = state.slots + (key to slot),
                        tradesToday = state.tradesToday + 1
                    )
                )
                onLog(
                    LogLevel.INFO,
                    "TRADE",
                    "OPEN $symbol ${side.id} qty=${DecimalMath.formatQty(pos.first)} entry=${DecimalMath.formatPlain(pos.second)} [${slot.strategy.id}] [${slot.consensusCount}/${slot.totalStrategies}]",
                    true
                )
            } else {
                val status = exchange.orderStatus(symbol, slot.clientOrderId)
                val old = nowMs() - slot.openTimeMs > 60_000L
                when {
                    status in setOf("CANCELED", "REJECTED", "EXPIRED") -> dropSlot(key)
                    old && status == null -> {
                        dropSlot(key)
                        halt("opening order $key not found on exchange; please inspect")
                    }
                    old && status == "FILLED" -> finalizeSlot(key, slot)
                }
                return
            }
        }

        if (pos == null) {
            finalizeSlot(key, slot)
            return
        }

        val currentMark = runCatching { exchange.price(symbol) }.getOrDefault(pos.second)
        if (pos.first.compareTo(slot.qty) != 0 || pos.second.compareTo(slot.entryPrice) != 0 || currentMark.compareTo(slot.markPrice) != 0) {
            slot = syncSlotPosition(slot, pos, currentMark)
            commit(state.copy(slots = state.slots + (key to slot)))
        }

        if (slot.status == SlotStatus.CLOSING) {
            val closeCid = slot.closeClientOrderId ?: return
            val status = exchange.orderStatus(symbol, closeCid)
            val timedOut = nowMs() - (slot.closeTimeMs ?: 0L) > 60_000L
            if (status in setOf("CANCELED", "REJECTED", "EXPIRED") || (status == null && timedOut)) {
                commit(state.copy(slots = state.slots + (key to slot.copy(status = SlotStatus.OPEN))))
            } else if (status == "PARTIALLY_FILLED" || (status == "NEW" && timedOut)) {
                try {
                    exchange.cancelOrder(symbol, closeCid)
                    val verified = exchange.orderStatus(symbol, closeCid)
                    if (verified in setOf("CANCELED", "EXPIRED", null)) {
                        commit(state.copy(slots = state.slots + (key to slot.copy(status = SlotStatus.OPEN))))
                    }
                } catch (exc: Exception) {
                    onLog(LogLevel.WARN, "ENGINE", "Cannot cancel hanging close order $closeCid: ${exc.message}", false)
                }
            }
            return
        }

        if (cfg.breakevenEnabled && !slot.plan.breakevenMoved &&
            SizingUtils.reachedBreakeven(side, slot.entryPrice, currentMark, slot.plan)
        ) {
            slot = slot.copy(plan = slot.plan.copy(breakevenMoved = true))
            val filter = filtersProvider()[symbol]
            if (filter != null) {
                val (newStop, newTarget) = SizingUtils.protectionLevels(side, slot.entryPrice, filter.tickSize, slot.plan, cfg)
                slot = slot.copy(stopPrice = newStop, targetPrice = newTarget)
            }
            onLog(LogLevel.INFO, "ENGINE", "Breakeven activated for $key", false)
            commit(state.copy(slots = state.slots + (key to slot)))
        }

        // Partial TP: close 50% once at +1R when enabled and exchange minQty/minNotional allow split.
        if (cfg.partialTpEnabled && !slot.plan.partialTpTaken &&
            SizingUtils.reachedPartialTp(side, slot.entryPrice, currentMark, slot.plan)
        ) {
            val filter = filtersProvider()[symbol]
            if (filter != null) {
                val halfQty = DecimalMath.roundStep(
                    slot.qty.divide(DecimalMath.TWO, 10, RoundingMode.DOWN),
                    filter.stepSize,
                    RoundingMode.DOWN
                )
                val remaining = slot.qty - halfQty
                val minNotionalQty = DecimalMath.roundStep(
                    filter.minNotional.divide(currentMark, 10, RoundingMode.UP),
                    filter.stepSize,
                    RoundingMode.UP
                )
                val minAllowed = filter.minQty.max(minNotionalQty)
                if (halfQty >= minAllowed && remaining >= minAllowed) {
                    runCatching {
                        exchange.market(symbol, side, halfQty, newId("PT"), close = true)
                        val updatedPlan = slot.plan.copy(partialTpTaken = true, breakevenMoved = true)
                        val (newStop, newTarget) = SizingUtils.protectionLevels(side, slot.entryPrice, filter.tickSize, updatedPlan, cfg)
                        slot = slot.copy(qty = remaining, plan = updatedPlan, stopPrice = newStop, targetPrice = newTarget)
                        commit(state.copy(slots = state.slots + (key to slot)))
                        onLog(LogLevel.INFO, "TRADE", "Partial TP 50% closed $key qty=${DecimalMath.formatQty(halfQty)}", true)
                    }.onFailure { err ->
                        onLog(LogLevel.WARN, "ENGINE", "Partial TP skipped $key: ${err.message}", false)
                    }
                } else {
                    slot = slot.copy(plan = slot.plan.copy(partialTpTaken = true))
                    commit(state.copy(slots = state.slots + (key to slot)))
                }
            }
        }

        // ATR Trailing Stop: activates once BE or Partial TP is triggered, only tightens stop.
        if (cfg.trailingStopEnabled && (slot.plan.breakevenMoved || slot.plan.partialTpTaken)) {
            val filter = filtersProvider()[symbol]
            val markD = currentMark.toDouble()
            val prevAnchor = slot.plan.trailingAnchorPrice
            val nextAnchor = if (prevAnchor <= 0.0) {
                markD
            } else if (side == PositionSide.LONG) {
                maxOf(prevAnchor, markD)
            } else {
                minOf(prevAnchor, markD)
            }
            if (filter != null) {
                val trailed = SizingUtils.computeTrailingStop(
                    side = side,
                    anchorPrice = nextAnchor,
                    currentStop = slot.stopPrice,
                    atrPct = atrPctProvider(symbol),
                    tickSize = filter.tickSize,
                    config = cfg
                )
                val tightened = trailed != null && (slot.stopPrice == null || trailed.compareTo(slot.stopPrice) != 0)
                if (tightened || nextAnchor != prevAnchor) {
                    slot = slot.copy(
                        plan = slot.plan.copy(trailingAnchorPrice = nextAnchor),
                        stopPrice = if (tightened) trailed else slot.stopPrice
                    )
                    commit(state.copy(slots = state.slots + (key to slot)))
                    if (tightened) {
                        onLog(LogLevel.INFO, "RISK", "Trailing stop tightened $key -> ${DecimalMath.formatQty(trailed)}", false)
                    }
                }
            }
        }

        // Time-Stop: close stale positions stuck below +0.5R after configured bars.
        if (cfg.timeStopBars > 0 && slot.entryPrice > BigDecimal.ZERO) {
            val maxOpenMs = cfg.timeStopBars.toLong() * cfg.activeProfile.intervalMinutes * 60_000L
            val ageMs = nowMs() - slot.openTimeMs
            if (ageMs >= maxOpenMs) {
                val dir = if (side == PositionSide.LONG) 1.0 else -1.0
                val favRet = (currentMark.toDouble() / slot.entryPrice.toDouble() - 1.0) * dir
                if (favRet < slot.plan.slPct * 0.5) {
                    onLog(LogLevel.INFO, "RISK", "Time-stop closing stale slot $key after ${cfg.timeStopBars} bars", false)
                    closeSlot(key, "time_stop")
                    return
                }
            }
        }

        protectSlot(key, slot)
    }

    private suspend fun protectSlot(key: String, slot: PositionSlot) {
        val cfg = configProvider()
        val filter = filtersProvider()[slot.symbol] ?: return
        val (baseStop, target) = SizingUtils.protectionLevels(slot.side, slot.entryPrice, filter.tickSize, slot.plan, cfg)
        val stop = slot.stopPrice?.let { cur ->
            if (slot.side == PositionSide.LONG) cur.max(baseStop) else cur.min(baseStop)
        } ?: baseStop
        val want = setOf("STOP_MARKET" to stop, "TAKE_PROFIT_MARKET" to target)
        val have = exchange.protections(slot.symbol, slot.side)
        val haveSet = have.map { it.type to it.triggerPrice }.toSet()
        if (have.size == 2 && haveSet == want) return

        try {
            // Install & verify replacement orders BEFORE canceling currently active ones.
            for ((kind, trigger) in want - haveSet) {
                exchange.protect(slot.symbol, slot.side, kind, trigger, newId(kind.take(2)))
            }
            val current = exchange.protections(slot.symbol, slot.side)
            val currentSet = current.map { it.type to it.triggerPrice }.toSet()
            if (!currentSet.containsAll(want)) {
                throw IllegalStateException("could not verify newly placed SL/TP orders")
            }
            for (o in current) {
                if ((o.type to o.triggerPrice) !in want) {
                    exchange.cancelProtection(slot.symbol, o.id)
                }
            }
            onLog(LogLevel.INFO, "RISK", "SL/TP algo verified $key (SL=${DecimalMath.formatQty(stop)} TP=${DecimalMath.formatQty(target)})", false)
        } catch (exc: Exception) {
            val stillOpen = (slot.symbol to slot.side) in exchange.positions()
            if (!stillOpen) return
            halt("SL/TP error $key: ${exc.message}")
            val remainingTypes = exchange.protections(slot.symbol, slot.side).map { it.type }.toSet()
            if (!remainingTypes.containsAll(setOf("STOP_MARKET", "TAKE_PROFIT_MARKET"))) {
                closeSlot(key, "emergency")
            }
        }
    }

    suspend fun closeSlot(key: String, reason: String) {
        val slot = state.slots[key] ?: return
        val closeCid = newId("CL")
        val updated = slot.copy(
            status = SlotStatus.CLOSING,
            closeClientOrderId = closeCid,
            closeTimeMs = nowMs(),
            closeReason = reason
        )
        commit(state.copy(slots = state.slots + (key to updated)))
        try {
            exchange.market(slot.symbol, slot.side, slot.qty, closeCid, close = true)
            manage()
        } catch (exc: ExchangeException.Rejected) {
            commit(state.copy(slots = state.slots + (key to slot.copy(status = SlotStatus.OPEN))))
            halt("exchange rejected close $key: ${exc.message}")
        } catch (exc: Exception) {
            onLog(LogLevel.WARN, "ENGINE", "Ambiguous close result $key; will reconcile: ${exc.message}", false)
        }
    }

    suspend fun closeAllEmergency() {
        onLog(LogLevel.CRITICAL, "RISK", "Emergency close requested for ${state.slots.size} positions", true)
        for (key in state.slots.keys.toList()) {
            closeSlot(key, "emergency_manual")
        }
    }

    private suspend fun dropSlot(key: String) {
        commit(state.copy(slots = state.slots - key))
    }

    private suspend fun finalizeSlot(key: String, slot: PositionSlot) {
        val cfg = configProvider()
        for (o in exchange.protections(slot.symbol, slot.side)) {
            runCatching { exchange.cancelProtection(slot.symbol, o.id) }
        }
        val res = exchange.tradeResult(slot.symbol, slot.side, slot.clientOrderId, slot.openTimeMs)
        var nextState = state
        if (res == null) {
            val goneSince = slot.goneTimeMs ?: nowMs()
            if (nowMs() - goneSince < 60_000L) {
                commit(state.copy(slots = state.slots + (key to slot.copy(goneTimeMs = goneSince))))
                return
            }
            halt("unable to retrieve PnL for $key")
        } else {
            val net = res.netPnl
            val losses = if (net < BigDecimal.ZERO) state.consecutiveLosses + 1 else 0
            val cooldown = AdaptiveCooldown(cfg.cooldownMinutes, cfg.maxCooldownMinutes)
            val cooldownUntil = if (losses >= cfg.maxConsecutiveLosses) {
                val mins = cooldown.durationMinutes(losses)
                onLog(LogLevel.WARN, "RISK", "Cooldown active (${mins}m00s) after $losses consecutive losses", false)
                nowMs() + mins * 60_000L
            } else {
                state.cooldownUntilMs
            }
            nextState = nextState.copy(consecutiveLosses = losses, cooldownUntilMs = cooldownUntil)

            onTradeClosed(
                ClosedTradeRecord(
                    id = slot.clientOrderId,
                    mode = cfg.mode,
                    symbol = slot.symbol,
                    side = slot.side,
                    strategy = slot.strategy,
                    consensusCount = slot.consensusCount,
                    qty = slot.qty.toDouble(),
                    entryPrice = slot.entryPrice.toDouble(),
                    exitPrice = res.exitPrice.toDouble(),
                    netPnl = net.toDouble(),
                    feeUsdt = res.totalFee.toDouble(),
                    openTimeMs = slot.openTimeMs,
                    closeTimeMs = nowMs(),
                    exitReason = slot.closeReason ?: "sl_tp",
                    signalInterval = cfg.signalInterval,
                    slPct = slot.plan.slPct,
                    tpPct = slot.plan.tpPct,
                    feeTier = if (cfg.entryOrderType == com.nexo.binance.core.model.EntryOrderType.LIMIT_MAKER) "MAKER" else "TAKER"
                )
            )
            onLog(
                LogLevel.INFO,
                "TRADE",
                "CLOSE ${slot.symbol} ${slot.side.id} [${slot.strategy.id}] net=${DecimalMath.formatPlain(net)} USDT",
                true
            )
        }
        commit(nextState.copy(slots = nextState.slots - key))
    }

    suspend fun onCandle(
        symbol: String,
        signalFrame: List<AnalyzedCandle>,
        trendFrame: List<TrendCandle>?,
        pauseNewEntries: Boolean
    ) {
        val cfg = configProvider()
        val profile = cfg.activeProfile
        val strategies = StrategyRegistry.build(cfg.activeStrategies)
        if (strategies.isEmpty() || signalFrame.isEmpty()) return

        val found = strategies.associateWith { it.generateSignal(signalFrame, trendFrame, profile, cfg) }
        val nonNullSides = found.values.filterNotNull().toSet()
        if (nonNullSides.size > 1) {
            onLog(LogLevel.INFO, "ENGINE", "Skip $symbol: conflicting strategy signals", false)
            return
        }
        if (nonNullSides.isEmpty()) return

        val side = nonNullSides.first()
        val agreeing = found.filterValues { it == side }.keys.toList()
        val owner = agreeing.first()
        val consensus = agreeing.size

        if (cfg.requireConsensus && strategies.size >= 2 && consensus < 2) {
            onLog(LogLevel.INFO, "ENGINE", "Skip $symbol ${side.id}: consensus $consensus/${strategies.size} < 2", false)
            return
        }

        if (cfg.sessionFilterEnabled) {
            val cal = java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = nowMs() }
            val dow = cal.get(java.util.Calendar.DAY_OF_WEEK)
            if (dow == java.util.Calendar.SATURDAY || dow == java.util.Calendar.SUNDAY) {
                onLog(LogLevel.INFO, "RISK", "Skip $symbol ${side.id}: weekend session filter active", false)
                return
            }
        }

        if (cfg.btcMacroFilterEnabled && !symbol.equals("BTCUSDT", ignoreCase = true)) {
            val btcLast = btcTrendProvider()?.lastOrNull()
            val btcEma = btcLast?.trendEma
            val btcSlope = btcLast?.slope
            if (btcLast != null && btcEma != null && btcLast.candle.close > 0.0) {
                val btcSide = if (btcLast.candle.close > btcEma) PositionSide.LONG else PositionSide.SHORT
                val clearSlope = btcSlope == null || (
                    kotlin.math.abs(btcSlope) / btcLast.candle.close >= 0.00002 &&
                        (btcSlope > 0.0) == (btcSide == PositionSide.LONG)
                    )
                if (clearSlope && side != btcSide) {
                    onLog(LogLevel.INFO, "RISK", "Skip $symbol ${side.id}: against BTC macro trend (${btcSide.id})", false)
                    return
                }
            }
        }

        val otherKey = "$symbol:${side.opposite().id}"
        val key = "$symbol:${side.id}"

        state.slots[otherKey]?.let { opp ->
            if (opp.status == SlotStatus.OPEN && opp.strategy == owner.id) {
                closeSlot(otherKey, "reversal")
            }
            return
        }
        if (key in state.slots) return

        val plan = owner.exitPlan(signalFrame.last(), profile, cfg)
        if (plan == null || !SizingUtils.worthTrading(plan, cfg)) {
            val cost = SizingUtils.effectiveRoundTripCost(cfg).toDouble()
            val reason = if (plan == null || plan.slPct <= 0.0) {
                "missing ATR/SL plan"
            } else {
                val costR = cost / plan.slPct
                "cost/SL too high (costR=${String.format(Locale.US, "%.2f", costR)} > max ${String.format(Locale.US, "%.2f", profile.maxCostR)})"
            }
            onLog(LogLevel.INFO, "ENGINE", "Skip $symbol ${side.id}: $reason", false)
            return
        }

        // Funding rate & spread guard (only enforced when live telemetry is available).
        val (fundingRate, spreadPct) = telemetryProvider(symbol)
        if (fundingRate != null) {
            val adverse = (side == PositionSide.LONG && fundingRate > cfg.maxFundingRateAbs) ||
                (side == PositionSide.SHORT && fundingRate < -cfg.maxFundingRateAbs)
            if (adverse) {
                onLog(
                    LogLevel.INFO,
                    "RISK",
                    "Skip $symbol ${side.id}: funding=${String.format(Locale.US, "%.4f%%", fundingRate * 100.0)} exceeds limit",
                    false
                )
                return
            }
        }
        if (spreadPct != null && spreadPct > cfg.maxSpreadPct) {
            onLog(
                LogLevel.INFO,
                "RISK",
                "Skip $symbol ${side.id}: spread=${String.format(Locale.US, "%.4f%%", spreadPct * 100.0)} too wide",
                false
            )
            return
        }

        val equity = account()
        val block = blockReason(equity, pauseNewEntries)
        if (block != null) {
            onLog(LogLevel.INFO, "ENGINE", "Skip $symbol ${side.id}: $block", false)
            return
        }

        val filter = filtersProvider()[symbol]
        if (filter == null) {
            onLog(LogLevel.WARN, "ENGINE", "Skip $symbol ${side.id}: exchange filter missing", false)
            return
        }
        val price = exchange.price(symbol)
        val baseQtyResult = SizingUtils.calcBaseQty(price, filter, equity, plan.slPct, cfg)
        val baseQty = baseQtyResult.getOrElse {
            onLog(LogLevel.INFO, "ENGINE", "Skip $symbol ${side.id}: ${it.message}", false)
            return
        }

        val riskMgr = PortfolioRiskManager(
            maxOpenRiskPct = cfg.maxOpenRiskPct,
            maxMarginPct = cfg.maxPortfolioMarginPct,
            maxSameSidePositions = cfg.maxSameSidePositions,
            correlationPenalty = cfg.correlationPenalty
        )
        val sameSideCount = state.slots.keys.count { it.endsWith(":${side.id}") }
        val adxVal = signalFrame.last().adx
        val mult = riskMgr.riskMultiplier(sameSideCount, adxVal)
        val qty = DecimalMath.roundStep(baseQty.multiply(mult), filter.stepSize, RoundingMode.DOWN)
        val floorQty = filter.minQty.max(
            DecimalMath.roundStep(filter.minNotional.divide(price, 10, RoundingMode.UP), filter.stepSize, RoundingMode.UP)
        )
        if (qty < floorQty) {
            onLog(LogLevel.INFO, "ENGINE", "Skip $symbol ${side.id}: qty after riskMult=${DecimalMath.formatPlain(mult)} below minQty", false)
            return
        }

        val notional = qty * price
        val cost = SizingUtils.effectiveRoundTripCost(cfg)
        val risk = notional * (BigDecimal.valueOf(plan.slPct) + cost)
        val margin = notional.divide(BigDecimal.valueOf(cfg.leverage.toLong()), 8, RoundingMode.HALF_UP)

        val currentRisk = state.slots.values.fold(BigDecimal.ZERO) { acc, s -> acc + s.riskUsdt }
        val currentMargin = state.slots.values.fold(BigDecimal.ZERO) { acc, s -> acc + s.marginUsdt }
        val (ok, why) = riskMgr.authorize(equity, currentRisk, risk, currentMargin, margin, sameSideCount)
        if (!ok) {
            onLog(LogLevel.INFO, "RISK", "Skip $symbol ${side.id}: $why", false)
            return
        }

        val cid = newId("EN")
        val levels = SizingUtils.protectionLevels(side, price, filter.tickSize, plan, cfg)
        val openingSlot = PositionSlot(
            key = key,
            symbol = symbol,
            side = side,
            status = SlotStatus.OPENING,
            strategy = owner.id,
            consensusCount = consensus,
            totalStrategies = strategies.size,
            clientOrderId = cid,
            openTimeMs = nowMs(),
            qty = qty,
            entryPrice = price,
            markPrice = price,
            plan = plan,
            riskUsdt = risk,
            marginUsdt = margin,
            riskMult = mult,
            stopPrice = levels.first,
            targetPrice = levels.second
        )
        // Persist slot intent BEFORE calling exchange.market (fail-safe invariant).
        commit(state.copy(slots = state.slots + (key to openingSlot)))

        try {
            exchange.market(symbol, side, qty, cid, close = false)
        } catch (exc: ExchangeException.Rejected) {
            dropSlot(key)
            onLog(LogLevel.WARN, "ENGINE", "Exchange rejected $key: ${exc.message}", false)
            return
        } catch (exc: Exception) {
            onLog(LogLevel.CRITICAL, "ENGINE", "Ambiguous entry result for $key; NOT retrying: ${exc.message}", false)
        }
        manage()
    }
}

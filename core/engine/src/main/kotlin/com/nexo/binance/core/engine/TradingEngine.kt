package com.nexo.binance.core.engine

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.model.*
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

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
    private val btcTrendProvider: () -> List<TrendCandle>? = { null },
    private val entryAdvisor: (suspend (String, PositionSide, StrategyId, List<AnalyzedCandle>, List<TrendCandle>?) -> AiEntryDecision)? = null,
    private val strategyWeightProvider: (String, StrategyId) -> Double = { _, _ -> 1.0 },
    private val orderflowProvider: (String) -> OrderflowSnapshot? = { null },
    private val adxProvider: (String) -> Double? = { null },
    private val ufrWarningProvider: () -> Boolean = { false },
    private val equityHistoryProvider: () -> List<Double> = { emptyList() },
    private val correlationMatrixProvider: () -> Map<String, Map<String, Double>> = { emptyMap() },
    private val chasingLimitProvider: () -> Boolean = { true },
    private val twapSlicesProvider: () -> Int = { 1 },
    private val scaledExitProvider: () -> Boolean = { false }
) {
    private var state: EngineState = initialState
    private val scaledTierProgress = mutableMapOf<String, Int>()
    private val dateFormatter = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    private fun utcDay(ms: Long): String = synchronized(dateFormatter) { dateFormatter.format(Date(ms)) }

    fun currentState(): EngineState = state

    private suspend fun commit(next: EngineState) {
        state = if (exchange is PaperExchange) next.copy(paperState = exchange.snapshot()) else next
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
        commit(state.copy(dayUtc = day, dayStartEquity = equity, peakEquity = equity, tradesToday = 0))
    }

    suspend fun account(): BigDecimal {
        val equity = exchange.equityBalance()
        val day = utcDay(nowMs())
        var next = state
        if (next.dayUtc != day) next = next.copy(dayUtc = day, dayStartEquity = equity, tradesToday = 0)
        if (equity > next.peakEquity) next = next.copy(peakEquity = equity)
        if (next != state) commit(next)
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
        if (state.tradesToday >= cfg.maxDailyTrades) return "max daily trades reached"
        return null
    }

    suspend fun manage() {
        val cfg = configProvider()
        val livePositions = exchange.positions()
        ExternalSlotHelper.reconcileForeignPositions(
            exchange = exchange,
            livePositions = livePositions,
            stateProvider = { state },
            filters = filtersProvider(),
            cfg = cfg,
            atrPctProvider = atrPctProvider,
            nowMs = nowMs(),
            onCommit = ::commit,
            onHalt = ::halt,
            onLog = onLog
        ) { key, adopted ->
            filtersProvider()[adopted.symbol]?.let { f ->
                verifyAndProtectSlot(key, adopted, exchange, cfg, f, onLog, ::halt, ::closeSlot)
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

    private suspend fun manageSlot(key: String, initialSlot: PositionSlot, pos: Pair<BigDecimal, BigDecimal>?) {
        val cfg = configProvider()
        var slot = initialSlot
        val symbol = slot.symbol
        val side = slot.side

        if (slot.status == SlotStatus.OPENING) {
            if (pos != null) {
                val mark = runCatching { exchange.price(symbol) }.getOrDefault(pos.second)
                slot = syncSlotPosition(slot, pos, mark, cfg, filtersProvider()[symbol]).copy(status = SlotStatus.OPEN)
                commit(state.copy(slots = state.slots + (key to slot), tradesToday = state.tradesToday + 1))
                onLog(
                    LogLevel.INFO,
                    "TRADE",
                    "MỞ LỆNH $symbol ${side.id} qty=${DecimalMath.formatQty(pos.first)} @ ${DecimalMath.formatPlain(pos.second)} [${slot.strategy.shortCode}] (${slot.consensusCount}/${slot.totalStrategies})",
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
        val trackedPlan = ProfitGuards.updateMfeMae(slot.plan, side, pos.second, currentMark)
        if (pos.first.compareTo(slot.qty) != 0 || pos.second.compareTo(slot.entryPrice) != 0 || currentMark.compareTo(slot.markPrice) != 0 || trackedPlan !== slot.plan) {
            slot = syncSlotPosition(slot.copy(plan = trackedPlan), pos, currentMark, cfg, filtersProvider()[symbol])
            commit(state.copy(slots = state.slots + (key to slot)))
        }

        if (slot.status == SlotStatus.CLOSING) {
            ExternalSlotHelper.reconcileClosing(
                exchange, key, slot, nowMs(),
                onReopen = { commit(state.copy(slots = state.slots + (key to it))) },
                onLog = onLog
            )
            return
        }

        if (cfg.breakevenEnabled && !slot.plan.breakevenMoved &&
            SizingUtils.reachedBreakeven(side, slot.entryPrice, currentMark, slot.plan, cfg.breakevenR)
        ) {
            slot = slot.copy(plan = slot.plan.copy(breakevenMoved = true))
            filtersProvider()[symbol]?.let { filter ->
                val (newStop, newTarget) = SizingUtils.protectionLevels(side, slot.entryPrice, filter.tickSize, slot.plan, cfg)
                slot = slot.copy(stopPrice = newStop, targetPrice = newTarget)
            }
            onLog(LogLevel.INFO, "ENGINE", "Breakeven activated for $key", false)
            commit(state.copy(slots = state.slots + (key to slot)))
        }

        val scaledOn = scaledExitProvider()
        if ((cfg.partialTpEnabled || scaledOn) && !slot.plan.partialTpTaken) {
            filtersProvider()[symbol]?.let { f ->
                slot = executePartialOrScaledExit(
                    key = key, initial = slot, currentMark = currentMark, filter = f, cfg = cfg,
                    exchange = exchange, scaledEnabled = scaledOn, scaledStepDone = scaledTierProgress[key] ?: 0,
                    onStepAdvance = { scaledTierProgress[key] = it },
                    onCommitSlot = { s -> commit(state.copy(slots = state.slots + (key to s))) },
                    onLog = onLog
                )
            }
        }

        if (cfg.trailingStopEnabled && (slot.plan.breakevenMoved || slot.plan.partialTpTaken)) {
            filtersProvider()[symbol]?.let { filter ->
                evaluateTrailingStopUpdate(key, slot, currentMark, atrPctProvider(symbol), filter, cfg, onLog, adxProvider(symbol))?.let { updated ->
                    slot = updated
                    commit(state.copy(slots = state.slots + (key to slot)))
                }
            }
        }

        // Time-Stop: close stale positions stuck below +0.5R after configured bars.
        if (shouldTimeStopSlot(slot, currentMark, cfg, nowMs())) {
            onLog(LogLevel.INFO, "RISK", "Time-stop closing stale slot $key after ${cfg.timeStopBars} bars", false)
            closeSlot(key, "time_stop")
            return
        }

        val filter = filtersProvider()[slot.symbol] ?: return
        verifyAndProtectSlot(key, slot, exchange, cfg, filter, onLog, ::halt, ::closeSlot)
    }

    suspend fun applyAiWatchAdvice(advice: AiPositionWatchAdvice): Boolean {
        val slot = state.slots[advice.slotKey] ?: return false
        if (slot.status != SlotStatus.OPEN) return false
        val cfg = configProvider()
        if (advice.action == AiWatchAction.CLOSE_EARLY) {
            if (advice.confidence < 80) {
                onLog(LogLevel.INFO, "AI-WATCH", "Giữ ${advice.slotKey} (CLOSE_EARLY bị chặn vì conf=${advice.confidence}% < 80%): ${advice.reasonVi}", false)
                return false
            }
            onLog(LogLevel.WARN, "AI-WATCH", "Đóng sớm ${advice.slotKey} (${advice.confidence}%): ${advice.reasonVi}", true)
            closeSlot(advice.slotKey, "ai_watcher")
            return true
        }
        val filter = filtersProvider()[slot.symbol] ?: return false
        val currentMark = runCatching { exchange.price(slot.symbol) }.getOrDefault(slot.markPrice)
        val updated = computeAiSlotUpdate(slot, advice, currentMark, atrPctProvider(slot.symbol), filter, cfg) ?: run {
            onLog(LogLevel.INFO, "AI-WATCH", "${advice.action.name} ${advice.slotKey} không đủ điều kiện áp dụng: ${advice.reasonVi}", false)
            return false
        }
        commit(state.copy(slots = state.slots + (advice.slotKey to updated)))
        onLog(LogLevel.INFO, "AI-WATCH", "${advice.action.name} ${advice.slotKey} (${advice.confidence}%): ${advice.reasonVi}", false)
        verifyAndProtectSlot(advice.slotKey, updated, exchange, cfg, filter, onLog, ::halt, ::closeSlot)
        return true
    }

    suspend fun closeSlot(key: String, reason: String) {
        val slot = state.slots[key] ?: return
        val closeCid = newEngineOrderId("CL")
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
        val live = runCatching { exchange.positions() }.getOrDefault(emptyMap())
        val unmanaged = live.filterKeys { (sym, side) -> "$sym:${side.id}" !in state.slots }
        onLog(LogLevel.CRITICAL, "RISK", "Emergency close requested for ${state.slots.size + unmanaged.size} positions", true)
        for (key in state.slots.keys.toList()) closeSlot(key, "emergency_manual")
        for ((keyPair, posPair) in unmanaged) {
            runCatching { closeExternalPosition(keyPair.first, keyPair.second, posPair.first) }
                .onFailure { err -> onLog(LogLevel.WARN, "RISK", "Emergency close ${keyPair.first} failed: ${err.message}", false) }
        }
    }

    suspend fun adoptExternalPosition(symbol: String, side: PositionSide, filter: ExchangeFilter): Boolean {
        val cfg = configProvider()
        return ExternalSlotHelper.adoptExternal(
            exchange, state, symbol, side, atrPctProvider(symbol), filter, cfg, nowMs(),
            onCommit = { commit(it) }, onLog = onLog
        ) { key, adopted -> verifyAndProtectSlot(key, adopted, exchange, cfg, filter, onLog, ::halt, ::closeSlot) }
    }

    suspend fun closeExternalPosition(symbol: String, side: PositionSide, qty: BigDecimal) =
        ExternalSlotHelper.closeExternal(exchange, symbol, side, qty, onLog) { manage() }

    private suspend fun dropSlot(key: String) {
        scaledTierProgress.remove(key)
        commit(state.copy(slots = state.slots - key))
    }

    private suspend fun finalizeSlot(key: String, slot: PositionSlot) {
        val cfg = configProvider()
        val res = exchange.tradeResult(slot.symbol, slot.side, slot.clientOrderId, slot.openTimeMs)
        var nextState = state
        if (res == null) {
            val goneSince = slot.goneTimeMs ?: nowMs()
            if (nowMs() - goneSince < 60_000L) {
                commit(state.copy(slots = state.slots + (key to slot.copy(goneTimeMs = goneSince))))
                return
            }
            for (o in exchange.protections(slot.symbol, slot.side)) {
                runCatching { exchange.cancelProtection(slot.symbol, o.id) }
            }
            scaledTierProgress.remove(key)
            halt("unable to retrieve PnL for $key")
            nextState = state
        } else {
            scaledTierProgress.remove(key)
            for (o in exchange.protections(slot.symbol, slot.side)) {
                runCatching { exchange.cancelProtection(slot.symbol, o.id) }
            }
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
            onTradeClosed(buildClosedTradeRecord(slot, res, cfg, nowMs()))
            onLog(LogLevel.INFO, "TRADE", "ĐÓNG LỆNH ${slot.symbol} ${slot.side.id} [${slot.strategy.shortCode}] net=${DecimalMath.formatPlain(net)} USDT | phí=${DecimalMath.formatPlain(res.totalFee)} | lý do=${slot.closeReason ?: "sl_tp"}", true)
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
        val (vote, skipReason) = if (cfg.regimeRoutingEnabled) {
            val weighted = RegimeRouter.resolveWeightedVote(found, signalFrame.last(), trendFrame?.lastOrNull(), cfg) { stratId ->
                strategyWeightProvider(symbol, stratId)
            }
            if (weighted.vote != null) {
                onLog(LogLevel.INFO, "SIGNAL", "$symbol ${weighted.vote.side.id} đạt ngưỡng | ${weighted.detail}", false)
            }
            weighted.vote to weighted.skipReason
        } else {
            resolveStrategyVote(found, cfg.requireConsensus, strategies.size)
        }
        if (vote == null) {
            if (skipReason != null) onLog(LogLevel.INFO, "SIGNAL", "Bỏ qua $symbol: $skipReason", false)
            return
        }
        val side = vote.side
        val owner = vote.agreeing.first()
        val consensus = vote.consensusCount
        if (cfg.sessionFilterEnabled && isWeekendUtc(nowMs())) {
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: lọc phiên cuối tuần (UTC)", false)
            return
        }
        if (cfg.btcMacroFilterEnabled) {
            checkBtcMacroConflict(symbol, side, btcTrendProvider())?.let { btcSide ->
                onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: ngược xu hướng vĩ mô BTC (${btcSide.id})", false)
                return
            }
        }

        val otherKey = "$symbol:${side.opposite().id}"
        val key = "$symbol:${side.id}"
        state.slots[otherKey]?.let { opp ->
            if (opp.status == SlotStatus.OPEN && opp.strategy == owner.id) closeSlot(otherKey, "reversal")
            return
        }
        if (key in state.slots) return

        val plan = owner.exitPlan(signalFrame.last(), profile, cfg)?.let {
            ProfitGuards.applyRunnerPlan(it, signalFrame.last().adx, cfg)
        }
        if (plan == null || !SizingUtils.worthTrading(plan, cfg)) {
            val cost = SizingUtils.effectiveRoundTripCost(cfg).toDouble()
            val maxCostR = SizingUtils.effectiveMaxCostR(cfg)
            val reason = if (plan == null || plan.slPct <= 0.0) {
                "thiếu ATR/kế hoạch SL"
            } else {
                val costR = cost / plan.slPct
                "phí/SL quá cao (costR=${String.format(Locale.US, "%.2f", costR)} > max ${String.format(Locale.US, "%.2f", maxCostR)} | phí=${String.format(Locale.US, "%.3f%%", cost * 100)} | SL=${String.format(Locale.US, "%.2f%%", plan.slPct * 100)})"
            }
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $reason", false)
            return
        }

        val (fundingRate, spreadPct) = telemetryProvider(symbol)
        val flow = orderflowProvider(symbol)
        ProfitGuards.checkPreEntryGuards(symbol, side, fundingRate, spreadPct, flow, signalFrame, btcTrendProvider(), nowMs(), cfg)?.let { reason ->
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $reason", false)
            return
        }

        val equity = account()
        blockReason(equity, pauseNewEntries)?.let { block ->
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $block", false)
            return
        }
        val filter = filtersProvider()[symbol] ?: run {
            onLog(LogLevel.WARN, "ENGINE", "Bỏ qua $symbol ${side.id}: thiếu exchange filter", false)
            return
        }
        val currentRisk = ProfitGuards.computeEffectiveOpenRisk(state.slots.values, cfg)
        val currentMargin = state.slots.values.fold(BigDecimal.ZERO) { acc, s -> acc + s.marginUsdt }
        val price = exchange.price(symbol)
        val baseQty = SizingUtils.calcBaseQty(price, filter, equity, plan.slPct, cfg, currentMargin).getOrElse {
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: ${it.message}", false)
            return
        }

        val riskMgr = PortfolioRiskManager(cfg.maxOpenRiskPct, cfg.maxPortfolioMarginPct, cfg.maxSameSidePositions, cfg.correlationPenalty)
        val sameSideCount = state.slots.keys.count { it.endsWith(":${side.id}") }
        val openSymSides = state.slots.values.map { it.symbol to it.side }
        val (corrScale, corrBlock) = InstitutionalRisk.correlationSizePenalty(symbol, side, openSymSides, correlationMatrixProvider())
        if (corrScale <= 0.0) {
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: ${corrBlock ?: "correlation block"}", false)
            return
        }
        val eqCurveMult = InstitutionalRisk.equityCurveMultiplier(equityHistoryProvider())
        val liqMult = ProfitGuards.liquidationBoost(side, owner.id, flow, cfg)
        var mult = ProfitGuards.applyEvBoost(
            riskMgr.riskMultiplier(sameSideCount, signalFrame.last().adx)
                .multiply(liqMult)
                .multiply(BigDecimal.valueOf(corrScale * eqCurveMult)),
            strategyWeightProvider(symbol, owner.id), cfg
        )
        var qty = DecimalMath.roundStep(baseQty.multiply(mult), filter.stepSize, RoundingMode.DOWN)
        val floorQty = filter.minQty.max(DecimalMath.roundStep(filter.minNotional.divide(price, 10, RoundingMode.UP), filter.stepSize, RoundingMode.UP))
        qty = SizingUtils.clampQtyToHeadroom(qty, floorQty, price, plan.slPct, equity, currentRisk, currentMargin, filter, cfg) ?: run {
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: qty sau kẹp trần/riskMult=${DecimalMath.formatPlain(mult)} < floorQty=${DecimalMath.formatQty(floorQty)}", false)
            return
        }
        var notional = qty * price
        var risk = notional * (BigDecimal.valueOf(plan.slPct) + SizingUtils.effectiveRoundTripCost(cfg))
        var margin = notional.divide(BigDecimal.valueOf(cfg.leverage.toLong()), 8, RoundingMode.HALF_UP)
        val (ok, why) = riskMgr.authorize(equity, currentRisk, risk, currentMargin, margin, sameSideCount)
        if (!ok) {
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $why", false)
            return
        }

        var sizing = SizedEntryMetrics(mult, qty, notional, risk, margin)
        val advisor = entryAdvisor
        if (cfg.aiPreEntryFilterEnabled && advisor != null) {
            val aiDecision = runCatching { advisor.invoke(symbol, side, owner.id, signalFrame, trendFrame) }.getOrNull()
            if (aiDecision != null) {
                if (!aiDecision.allow) {
                    onLog(LogLevel.INFO, "AI-ENTRY", "CHẶN $symbol ${side.id} [${owner.id.shortCode}] (conf=${aiDecision.confidence}%): ${aiDecision.reasonVi}", false)
                    return
                }
                sizing = applyAiRiskScale(
                    current = sizing, aiScaleRaw = aiDecision.riskScale, baseQty = baseQty, floorQty = floorQty,
                    price = price, slPct = plan.slPct, equity = equity, currentRisk = currentRisk,
                    currentMargin = currentMargin, sameSideCount = sameSideCount, filter = filter, cfg = cfg, riskMgr = riskMgr
                )
                onLog(LogLevel.INFO, "AI-ENTRY", "DUYỆT $symbol ${side.id} (scale=${aiDecision.riskScale}x, qty=${DecimalMath.formatQty(sizing.qty)}, conf=${aiDecision.confidence}%): ${aiDecision.reasonVi}", false)
            }
        }

        val cid = newEngineOrderId("EN")
        val levels = SizingUtils.protectionLevels(side, price, filter.tickSize, plan, cfg)
        val openingSlot = PositionSlot(
            key = key, symbol = symbol, side = side, status = SlotStatus.OPENING,
            strategy = owner.id, consensusCount = consensus, totalStrategies = strategies.size,
            clientOrderId = cid, openTimeMs = nowMs(), qty = sizing.qty, entryPrice = price, markPrice = price,
            plan = plan, riskUsdt = sizing.risk, marginUsdt = sizing.margin, riskMult = sizing.mult,
            stopPrice = levels.first, targetPrice = levels.second
        )
        commit(state.copy(slots = state.slots + (key to openingSlot)))
        val execOutcome = EntryExecutor.execute(
            exchange, symbol, side, sizing.qty, price, filter, cid, cfg, onLog,
            strategy = owner.id, ufrWarning = ufrWarningProvider(), spreadPct = spreadPct,
            chasingEnabled = chasingLimitProvider(), twapSlices = twapSlicesProvider()
        )
        if (execOutcome.dropSlot) {
            dropSlot(key)
            return
        }
        if (execOutcome.shouldManage) manage()
    }
}

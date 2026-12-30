package com.nexo.binance.core.engine

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.model.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Calendar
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
    private val scaledExitProvider: () -> Boolean = { false },
    private val onHaltAlert: (String) -> Unit = {},
    private val onSignalAudit: (SignalAuditRecord) -> Unit = {},
    private val nextFundingTimeProvider: (String) -> Long? = { null },
    private val betaMapProvider: () -> Map<String, Double> = { emptyMap() },
    private val regimeMemoryWeightProvider: ((String, StrategyId, String) -> Double)? = null,
    private val onSlotOpened: (suspend (PositionSlot) -> Unit)? = null,
    private val lastCandleProvider: (String) -> AnalyzedCandle? = { null },
    private val btcSignalFrameProvider: () -> List<AnalyzedCandle>? = { null },
    private val leaderRankProvider: () -> Map<String, LeaderRankInfo> = { emptyMap() }
) {
    private fun memoryWeightFor(symbol: String, strategy: StrategyId, regime: String): Double =
        regimeMemoryWeightProvider?.invoke(symbol, strategy, regime) ?: strategyWeightProvider(symbol, strategy)
    private var state: EngineState = initialState
    private val dateFormatter = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    private val weekFormatter = SimpleDateFormat("YYYY-'W'ww", Locale.US).apply {
        calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
            firstDayOfWeek = Calendar.MONDAY
            minimalDaysInFirstWeek = 4
        }
        timeZone = TimeZone.getTimeZone("UTC")
    }

    private fun utcDay(ms: Long): String = synchronized(dateFormatter) { dateFormatter.format(Date(ms)) }
    private fun utcWeek(ms: Long): String = synchronized(weekFormatter) { weekFormatter.format(Date(ms)) }

    fun currentState(): EngineState = state

    private suspend fun commit(next: EngineState) {
        state = if (exchange is PaperExchange) next.copy(paperState = exchange.snapshot()) else next
        onStateChanged(state)
    }

    suspend fun halt(reason: String) {
        onLog(LogLevel.CRITICAL, "ENGINE", "SAFETY HALT: $reason", false)
        commit(state.copy(haltReason = reason))
        onHaltAlert(reason)
    }

    suspend fun clearHalt() {
        onLog(LogLevel.WARN, "ENGINE", "Safety Halt cleared by operator", false)
        commit(state.copy(haltReason = null, corruptedStateBackup = null, consecutiveReconcileErrors = emptyMap()))
    }

    suspend fun resetDailyBaseline() {
        val equity = exchange.equityBalance()
        val now = nowMs()
        val day = utcDay(now)
        val week = utcWeek(now)
        onLog(LogLevel.WARN, "ENGINE", "Baseline reset: day_start=week_start=peak=${DecimalMath.formatPlain(equity)}", false)
        commit(
            state.copy(
                dayUtc = day,
                weekUtc = week,
                dayStartEquity = equity,
                weekStartEquity = equity,
                peakEquity = equity,
                equityBaselineInitialized = true,
                tradesToday = 0
            )
        )
    }

    suspend fun resetLossStreakAndCooldowns() {
        onLog(LogLevel.WARN, "ENGINE", "Loss streak and cooldowns reset by operator", false)
        commit(
            state.copy(
                consecutiveLosses = 0,
                cooldownUntilMs = 0L,
                symbolCooldowns = emptyMap(),
                strategyCooldowns = emptyMap(),
                lossStreakRiskHalf = false
            )
        )
    }

    /** Re-baselines peak/day equity after user deposit or withdrawal without clearing halt (P0-11). */
    suspend fun adjustBaselineForCashflow() {
        val equity = exchange.equityBalance()
        val now = nowMs()
        commit(
            state.copy(
                dayUtc = utcDay(now),
                weekUtc = utcWeek(now),
                dayStartEquity = equity,
                weekStartEquity = equity,
                peakEquity = equity,
                equityBaselineInitialized = true
            )
        )
    }

    suspend fun account(): BigDecimal {
        val equity = exchange.equityBalance()
        val now = nowMs()
        val day = utcDay(now)
        val week = utcWeek(now)
        var next = state
        // P0-11: Initialize baseline from real account equity on first read (fixes 2000 USDT default blocking small accounts).
        if (!next.equityBaselineInitialized && equity > BigDecimal.ZERO) {
            next = next.copy(
                dayUtc = day,
                weekUtc = week,
                dayStartEquity = equity,
                weekStartEquity = equity,
                peakEquity = equity,
                equityBaselineInitialized = true,
                lastHeartbeatMs = now
            )
        } else {
            if (next.dayUtc != day) next = next.copy(dayUtc = day, dayStartEquity = equity, tradesToday = 0)
            if (next.weekUtc != week || next.weekStartEquity <= BigDecimal.ZERO) {
                next = next.copy(weekUtc = week, weekStartEquity = equity)
            }
            if (equity > next.peakEquity) next = next.copy(peakEquity = equity)
            if (now - next.lastHeartbeatMs >= 30_000L) next = next.copy(lastHeartbeatMs = now)
        }
        if (next != state) commit(next)
        return equity
    }

    /** 3-tier daily/weekly drawdown risk multiplier: 1.0 normal, 0.5 half-size at 50% of limit. */
    fun drawdownSizeMultiplier(equity: BigDecimal): BigDecimal {
        val cfg = configProvider()
        val dayLoss = if (state.dayStartEquity > BigDecimal.ZERO) {
            ((state.dayStartEquity - equity).divide(state.dayStartEquity, 6, RoundingMode.HALF_UP)).max(BigDecimal.ZERO)
        } else BigDecimal.ZERO
        val weekLoss = if (state.weekStartEquity > BigDecimal.ZERO) {
            ((state.weekStartEquity - equity).divide(state.weekStartEquity, 6, RoundingMode.HALF_UP)).max(BigDecimal.ZERO)
        } else BigDecimal.ZERO
        return if (dayLoss >= cfg.maxDailyLossPct * BigDecimal("0.5") || weekLoss >= cfg.maxWeeklyLossPct * BigDecimal("0.5")) {
            BigDecimal("0.5")
        } else BigDecimal.ONE
    }

    fun blockReason(equity: BigDecimal, pauseNewEntries: Boolean): String? {
        val cfg = configProvider()
        val now = nowMs()
        val halt = state.haltReason
        if (!halt.isNullOrBlank()) return "halt: $halt"
        if (pauseNewEntries) return "paused by operator"
        if (now < state.cooldownUntilMs) return "cooldown active"
        val dayStart = state.dayStartEquity
        if (state.equityBaselineInitialized && dayStart > BigDecimal.ZERO && dayStart - equity >= dayStart * cfg.maxDailyLossPct) {
            return "daily loss limit reached"
        }
        val weekStart = state.weekStartEquity
        if (state.equityBaselineInitialized && weekStart > BigDecimal.ZERO && weekStart - equity >= weekStart * cfg.maxWeeklyLossPct) {
            return "weekly loss limit reached"
        }
        val peak = state.peakEquity
        if (state.equityBaselineInitialized && peak > BigDecimal.ZERO && peak - equity >= peak * cfg.maxDrawdownPct) {
            return "max drawdown limit reached"
        }
        if (state.tradesToday >= cfg.maxDailyTrades) return "max daily trades reached"
        return null
    }

    suspend fun manage() {
        val cfg = configProvider()
        val livePositions = try {
            val pos = exchange.positions()
            if ("__positions__" in state.consecutiveReconcileErrors) {
                commit(state.copy(consecutiveReconcileErrors = state.consecutiveReconcileErrors - "__positions__"))
            }
            pos
        } catch (exc: Exception) {
            val count = (state.consecutiveReconcileErrors["__positions__"] ?: 0) + 1
            commit(state.copy(consecutiveReconcileErrors = state.consecutiveReconcileErrors + ("__positions__" to count)))
            if (count >= 3) {
                halt("positions reconcile error ($count/3): ${exc::class.simpleName} ${exc.message ?: ""}".trim())
            } else {
                onLog(LogLevel.WARN, "ENGINE", "Lỗi đọc vị thế tạm thời ($count/3), sẽ thử lại: ${exc::class.simpleName}", false)
            }
            return
        }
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
            val posPair = livePositions[slot.symbol to slot.side]
            try {
                manageSlot(key, slot, posPair)
                if (key in state.consecutiveReconcileErrors) {
                    commit(state.copy(consecutiveReconcileErrors = state.consecutiveReconcileErrors - key))
                }
            } catch (exc: Exception) {
                // P0-5: Retry transient network/API errors with backoff; halt only after 3 consecutive failures.
                val count = (state.consecutiveReconcileErrors[key] ?: 0) + 1
                commit(state.copy(consecutiveReconcileErrors = state.consecutiveReconcileErrors + (key to count)))
                if (count >= 3) {
                    halt("position reconcile error $key ($count/3): ${exc::class.simpleName} ${exc.message ?: ""}".trim())
                } else {
                    onLog(LogLevel.WARN, "ENGINE", "Lỗi đồng bộ tạm thời $key ($count/3), sẽ thử lại: ${exc::class.simpleName}", false)
                }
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
                val sideIcon = if (side == PositionSide.LONG) "🟢" else "🔴"
                val entryStr = DecimalMath.formatPrice(slot.entryPrice.toDouble())
                val slStr = slot.stopPrice?.toDouble()?.let { DecimalMath.formatPrice(it) } ?: "-"
                val tpStr = slot.targetPrice?.toDouble()?.let { DecimalMath.formatPrice(it) } ?: "-"
                onLog(
                    LogLevel.INFO,
                    "TRADE",
                    "$sideIcon VÀO LỆNH $symbol ${side.id} [${slot.strategy.shortCode}] (${slot.consensusCount}/${slot.totalStrategies})\n" +
                        "Giá vào: $entryStr | SL: $slStr | TP: $tpStr\n" +
                        "KL: ${DecimalMath.formatQty(slot.qty)} | Ký quỹ: ${DecimalMath.formatPlain(slot.marginUsdt)} USDT | Rủi ro: ${DecimalMath.formatPlain(slot.riskUsdt)} USDT",
                    false
                )
                onSlotOpened?.invoke(slot)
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
            SizingUtils.reachedBreakevenSafe(side, slot.entryPrice, currentMark, slot.plan, cfg, slot.strategy)
        ) {
            slot = slot.copy(plan = slot.plan.copy(breakevenMoved = true, breakevenConfirmed = false))
            filtersProvider()[symbol]?.let { filter ->
                val (newStop, newTarget) = SizingUtils.protectionLevels(side, slot.entryPrice, filter.tickSize, slot.plan, cfg, slot.strategy)
                val safeStop = tightenStopPrice(side, slot.stopPrice, newStop)
                slot = slot.copy(stopPrice = safeStop, targetPrice = newTarget)
            }
            onLog(LogLevel.INFO, "ENGINE", "Breakeven activated for $key (awaiting exchange confirmation)", false)
            commit(state.copy(slots = state.slots + (key to slot)))
        }

        val scaledOn = scaledExitProvider()
        if ((cfg.partialTpEnabled || scaledOn) && !slot.plan.partialTpTaken) {
            filtersProvider()[symbol]?.let { f ->
                slot = executePartialOrScaledExit(
                    key = key, initial = slot, currentMark = currentMark, filter = f, cfg = cfg,
                    exchange = exchange, scaledEnabled = scaledOn,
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

        val filter = filtersProvider()[slot.symbol] ?: return

        // Smart Order Laddering ("Rải lệnh thông minh"): bounded ATR-spaced DCA tranches up to 2x.
        val dcaFrac = SmartScalpLadder.evaluateAddOnFraction(
            slot = slot,
            currentPrice = currentMark.toDouble(),
            ac = lastCandleProvider(symbol),
            flow = orderflowProvider(symbol),
            cfg = cfg,
            nowMs = nowMs()
        )
        if (dcaFrac != null) {
            val addQty = SmartScalpLadder.computeAddOnQty(slot.qty, dcaFrac, currentMark, filter)
            if (addQty != null) {
                val blockWhy = checkAddOnPortfolioCaps(symbol, side, slot, addQty, currentMark, cfg)
                if (blockWhy != null) {
                    onLog(LogLevel.INFO, "RISK", "SmartLadder bỏ qua $key: $blockWhy", false)
                } else {
                    val addCid = newEngineOrderId("DL")
                    var addAmbiguous = false
                    val added = if (cfg.entryOrderType == EntryOrderType.LIMIT_MAKER && cfg.postOnlyMakerEnabled) {
                        try {
                            val book = runCatching { exchange.bestBidAsk(symbol) }.getOrNull()
                            val rawPx = if (side == PositionSide.LONG) book?.first ?: currentMark else book?.second ?: currentMark
                            val makerPx = DecimalMath.roundStep(
                                rawPx,
                                filter.tickSize,
                                if (side == PositionSide.LONG) java.math.RoundingMode.DOWN else java.math.RoundingMode.UP
                            )
                            val st = exchange.limitMakerEntry(symbol, side, addQty, makerPx, addCid)
                            if (st == "FILLED") {
                                true
                            } else {
                                kotlinx.coroutines.delay(1_500L)
                                val info = runCatching { exchange.orderStatusInfo(symbol, addCid) }.getOrNull()
                                if (info?.status == "FILLED") {
                                    true
                                } else {
                                    runCatching { exchange.cancelOrder(symbol, addCid) }
                                    val afterCancel = runCatching { exchange.orderStatusInfo(symbol, addCid) }.getOrNull()
                                    (afterCancel?.executedQty ?: BigDecimal.ZERO) > BigDecimal.ZERO || afterCancel?.status == "FILLED"
                                }
                            }
                        } catch (exc: ExchangeException.Rejected) {
                            onLog(LogLevel.WARN, "RISK", "SmartLadder Maker DCA bị từ chối $key: ${exc.message}", false)
                            false
                        } catch (exc: Exception) {
                            addAmbiguous = true
                            onLog(LogLevel.WARN, "RISK", "SmartLadder DCA không rõ kết quả $key (${exc.message}) — đối soát lại vị thế", false)
                            false
                        }
                    } else {
                        try {
                            exchange.market(symbol, side, addQty, addCid, close = false)
                            true
                        } catch (exc: ExchangeException.Rejected) {
                            onLog(LogLevel.WARN, "RISK", "SmartLadder DCA bị từ chối $key: ${exc.message}", false)
                            false
                        } catch (exc: Exception) {
                            addAmbiguous = true
                            onLog(LogLevel.WARN, "RISK", "SmartLadder DCA không rõ kết quả $key (${exc.message}) — đối soát lại vị thế", false)
                            false
                        }
                    }
                    if (added || addAmbiguous) {
                        val refreshedPos = runCatching { exchange.positions()[symbol to side] }.getOrNull()
                        val filledLikely = added || (refreshedPos != null && refreshedPos.first > slot.qty)
                        if (filledLikely) {
                            val nextQty = refreshedPos?.first ?: (slot.qty + addQty)
                            val nextEntry = refreshedPos?.second ?: slot.entryPrice
                            val updatedPlan = SmartScalpLadder.recomputePlanAfterDca(slot.plan, cfg, slot.strategy)
                            val (_, nextTarget) = SizingUtils.protectionLevels(side, nextEntry, filter.tickSize, updatedPlan, cfg, slot.strategy)
                            slot = syncSlotPosition(
                                slot.copy(plan = updatedPlan, lastDcaTimeMs = nowMs(), targetPrice = nextTarget),
                                nextQty to nextEntry,
                                currentMark,
                                cfg,
                                filter
                            )
                            commit(state.copy(slots = state.slots + (key to slot)))
                            onLog(
                                LogLevel.INFO,
                                "TRADE",
                                "SmartLadder DCA #${updatedPlan.dcaCount} $key (+${DecimalMath.formatQty(addQty)} @ ${DecimalMath.formatPrice(currentMark.toDouble())} -> TB ${DecimalMath.formatPrice(slot.entryPrice.toDouble())})",
                                false
                            )
                        }
                    }
                }
            }
        }

        // Layer 3 Early Thesis Decay: cut stale breakout/sweep trades pinned near 0R after 4 bars.
        if (QuantAlphaEngine.shouldDecayEarly(slot, currentMark, lastCandleProvider(symbol), cfg, nowMs())) {
            onLog(LogLevel.INFO, "RISK", "Early thesis decay closing stale slot $key after >=4 bars", false)
            closeSlot(key, "thesis_decay")
            return
        }

        // Time-Stop: close stale positions stuck below +0.5R after configured bars.
        if (shouldTimeStopSlot(slot, currentMark, cfg, nowMs())) {
            onLog(LogLevel.INFO, "RISK", "Time-stop closing stale slot $key after ${cfg.timeStopBars} bars", false)
            closeSlot(key, "time_stop")
            return
        }

        // Time-Decay ROI: progressively lock green exits or close stalled winners past 75% hold time.
        val timeDecay = evaluateTimeDecayExit(slot, currentMark, cfg, nowMs())
        if (timeDecay.closeReason != null) {
            onLog(LogLevel.INFO, "TRADE", "Time-Decay ROI chốt lãi $key trước mốc time-stop", false)
            closeSlot(key, timeDecay.closeReason)
            return
        }
        if (timeDecay.tightenedPlan != null) {
            val nextTarget = SizingUtils.protectionLevels(side, slot.entryPrice, filter.tickSize, timeDecay.tightenedPlan, cfg, slot.strategy).second
            slot = slot.copy(plan = timeDecay.tightenedPlan, targetPrice = nextTarget)
            commit(state.copy(slots = state.slots + (key to slot)))
        }

        val verified = verifyAndProtectSlot(key, slot, exchange, cfg, filter, onLog, ::halt, ::closeSlot)
        if (verified && slot.plan.breakevenMoved && !slot.plan.breakevenConfirmed) {
            slot = slot.copy(plan = slot.plan.copy(breakevenConfirmed = true))
            commit(state.copy(slots = state.slots + (key to slot)))
            onLog(LogLevel.INFO, "RISK", "Breakeven confirmed on exchange for $key (free-roll active)", false)
        }

        // Layer 3 Free-Roll Pyramiding: add +0.5x once per slot only after exchange confirms BE & orderflow supports.
        if (verified && QuantAlphaEngine.canPyramidAddOn(slot, currentMark, orderflowProvider(symbol), cfg)) {
            val addQty = QuantAlphaEngine.computeAddOnQty(slot, currentMark, filter)
            if (addQty != null) {
                val blockWhy = checkAddOnPortfolioCaps(symbol, side, slot, addQty, currentMark, cfg)
                if (blockWhy != null) {
                    onLog(LogLevel.INFO, "RISK", "Pyramid blocked for $key: $blockWhy", false)
                } else {
                    val addCid = newEngineOrderId("PY")
                    var addAmbiguous = false
                    val added = try {
                        exchange.market(symbol, side, addQty, addCid, close = false)
                        true
                    } catch (exc: ExchangeException.Rejected) {
                        onLog(LogLevel.WARN, "RISK", "Pyramid add-on rejected for $key: ${exc.message}", false)
                        false
                    } catch (exc: Exception) {
                        addAmbiguous = true
                        onLog(LogLevel.WARN, "RISK", "Pyramid add-on ambiguous for $key (${exc.message}) — locking pyramidCount and reconciling", false)
                        false
                    }
                    if (added || addAmbiguous) {
                        val refreshedPos = runCatching { exchange.positions()[symbol to side] }.getOrNull()
                        val filledLikely = added || (refreshedPos != null && refreshedPos.first > slot.qty)
                        val nextQty = if (filledLikely) (refreshedPos?.first ?: (slot.qty + addQty)) else slot.qty
                        val nextEntry = if (filledLikely) (refreshedPos?.second ?: slot.entryPrice) else slot.entryPrice
                        val updatedPlan = slot.plan.copy(
                            pyramidCount = slot.plan.pyramidCount + 1,
                            breakevenConfirmed = if (filledLikely) false else slot.plan.breakevenConfirmed
                        )
                        slot = if (filledLikely) {
                            syncSlotPosition(
                                slot.copy(plan = updatedPlan),
                                nextQty to nextEntry,
                                currentMark,
                                cfg,
                                filter
                            )
                        } else {
                            slot.copy(plan = updatedPlan)
                        }
                        commit(state.copy(slots = state.slots + (key to slot)))
                        if (filledLikely) {
                            onLog(LogLevel.INFO, "TRADE", "Pyramid +0.5x filled for $key (add=${DecimalMath.formatQty(addQty)}, total=${DecimalMath.formatQty(slot.qty)})", false)
                            val reProtected = verifyAndProtectSlot(key, slot, exchange, cfg, filter, onLog, ::halt, ::closeSlot)
                            if (reProtected && ProfitGuards.isStopProtectingEntry(slot)) {
                                slot = slot.copy(plan = slot.plan.copy(breakevenConfirmed = true))
                                commit(state.copy(slots = state.slots + (key to slot)))
                            } else {
                                onLog(LogLevel.WARN, "RISK", "Pyramid add-on filled for $key nhưng SL mới chưa xác nhận phủ trên giá vốn trung bình", true)
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun checkAddOnPortfolioCaps(
        symbol: String,
        side: PositionSide,
        slot: PositionSlot,
        addQty: BigDecimal,
        currentMark: BigDecimal,
        cfg: BotConfig
    ): String? {
        val equity = runCatching { exchange.equityBalance() }.getOrNull() ?: BigDecimal.ZERO
        if (equity <= BigDecimal.ZERO) return "Equity không hợp lệ"
        val addNotional = addQty * currentMark
        val lev = BigDecimal.valueOf(cfg.leverage.coerceAtLeast(1).toLong())
        val addMargin = addNotional.divide(lev, 8, RoundingMode.HALF_UP)
        val roundTripCost = SizingUtils.effectiveRoundTripCost(cfg, slot.strategy)
        val addRisk = addNotional * (BigDecimal.valueOf(slot.plan.slPct) + roundTripCost)
        val currentMargin = state.slots.values.fold(BigDecimal.ZERO) { acc, s -> acc + s.marginUsdt }
        val newTotalMargin = currentMargin + addMargin
        val newSlotMargin = slot.marginUsdt + addMargin
        val currentRisk = ProfitGuards.computeEffectiveOpenRisk(state.slots.values, cfg)
        val hardCapHit = cfg.hardMarginCapUsdt > BigDecimal.ZERO && newTotalMargin > cfg.hardMarginCapUsdt
        val perSlotCapHit = newSlotMargin > equity * cfg.maxMarginFraction
        val portfolioMarginHit = cfg.maxPortfolioMarginPct != null && newTotalMargin > equity * cfg.maxPortfolioMarginPct!!
        val openRiskHit = cfg.maxOpenRiskPct != null && (currentRisk + addRisk) > equity * cfg.maxOpenRiskPct!!
        val betaRiskBlock = InstitutionalRisk.checkBetaWeightedRiskCap(
            candidateSymbol = symbol,
            candidateSide = side,
            candidateRiskUsdt = addRisk,
            openSlots = state.slots.values.map { Triple(it.symbol, it.side, it.riskUsdt) },
            betaBySymbol = betaMapProvider(),
            equity = equity,
            maxPortfolioBetaRiskPct = cfg.maxPortfolioBetaRiskPct
        )
        return when {
            hardCapHit -> "Vượt trần margin cứng (${DecimalMath.formatPlain(cfg.hardMarginCapUsdt)} USDT)"
            perSlotCapHit -> "Vượt trần margin mỗi slot"
            portfolioMarginHit -> "Vượt trần tổng margin danh mục"
            openRiskHit -> "Vượt trần rủi ro mở tối đa"
            betaRiskBlock != null -> betaRiskBlock
            else -> null
        }
    }

    suspend fun applyAiWatchAdvice(advice: AiPositionWatchAdvice): Boolean {
        val slot = state.slots[advice.slotKey] ?: return false
        if (slot.status != SlotStatus.OPEN) return false
        val cfg = configProvider()
        val filter = filtersProvider()[slot.symbol] ?: return false
        val currentMark = runCatching { exchange.price(slot.symbol) }.getOrDefault(slot.markPrice)
        return AiWatchActionExecutor.execute(
            advice = advice,
            slot = slot,
            filter = filter,
            currentMark = currentMark,
            atrPct = atrPctProvider(slot.symbol),
            cfg = cfg,
            exchange = exchange,
            onCommit = { updated -> commit(state.copy(slots = state.slots + (advice.slotKey to updated))) },
            onCloseEarly = ::closeSlot,
            onHalt = ::halt,
            onLog = onLog
        )
    }

    suspend fun moveSlotToBreakeven(key: String): Boolean {
        val slot = state.slots[key] ?: return false
        val cfg = configProvider()
        val filter = filtersProvider()[slot.symbol] ?: return false
        return TradingEngineQuickActions.moveToBreakeven(
            key = key,
            slot = slot,
            filter = filter,
            cfg = cfg,
            exchange = exchange,
            onCommit = { updated -> commit(state.copy(slots = state.slots + (key to updated))) },
            onCloseEarly = ::closeSlot,
            onHalt = ::halt,
            onLog = onLog
        )
    }

    suspend fun takePartialSlot(key: String, fraction: Double = 0.5): Boolean {
        val slot = state.slots[key] ?: return false
        val cfg = configProvider()
        val filter = filtersProvider()[slot.symbol] ?: return false
        return TradingEngineQuickActions.takePartial(
            key = key,
            slot = slot,
            fraction = fraction,
            filter = filter,
            cfg = cfg,
            exchange = exchange,
            onCommit = { updated -> commit(state.copy(slots = state.slots + (key to updated))) },
            onCloseEarly = ::closeSlot,
            onHalt = ::halt,
            onLog = onLog
        )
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

    suspend fun closeAllEmergency(): String {
        // P0-13: Refresh position mode before closing and verify positions are flat afterward.
        runCatching { exchange.refreshPositionMode() }
        val live = runCatching { exchange.positions() }.getOrElse { err ->
            val msg = "Không đọc được vị thế trước khi đóng khẩn cấp: ${err.message}"
            onLog(LogLevel.CRITICAL, "RISK", msg, true)
            return msg
        }
        val unmanaged = live.filterKeys { (sym, side) -> "$sym:${side.id}" !in state.slots }
        onLog(LogLevel.CRITICAL, "RISK", "Emergency close requested for ${state.slots.size + unmanaged.size} positions", true)
        val errors = mutableListOf<String>()
        for (key in state.slots.keys.toList()) {
            runCatching { closeSlot(key, "emergency_manual") }
                .onFailure { err -> errors += "$key: ${err.message}" }
        }
        for ((keyPair, posPair) in unmanaged) {
            runCatching { closeExternalPosition(keyPair.first, keyPair.second, posPair.first).getOrThrow() }
                .onFailure { err -> errors += "${keyPair.first}:${keyPair.second.id}: ${err.message}" }
        }
        val remaining = runCatching { exchange.positions() }.getOrNull()
        val summary = when {
            errors.isNotEmpty() -> "Đóng khẩn cấp có lỗi: ${errors.joinToString("; ")}"
            remaining != null && remaining.isNotEmpty() -> "Còn ${remaining.size} vị thế chưa phẳng sau khi gửi lệnh đóng"
            else -> "Đã xác nhận đóng toàn bộ ${state.slots.size + unmanaged.size} vị thế"
        }
        onLog(if (errors.isEmpty()) LogLevel.INFO else LogLevel.CRITICAL, "RISK", summary, true)
        return summary
    }

    suspend fun adoptExternalPosition(symbol: String, side: PositionSide, filter: ExchangeFilter): Boolean {
        val cfg = configProvider()
        return ExternalSlotHelper.adoptExternal(
            exchange, state, symbol, side, atrPctProvider(symbol), filter, cfg, nowMs(),
            onCommit = { commit(it) }, onLog = onLog
        ) { key, adopted -> verifyAndProtectSlot(key, adopted, exchange, cfg, filter, onLog, ::halt, ::closeSlot) }
    }

    suspend fun closeExternalPosition(symbol: String, side: PositionSide, qty: BigDecimal): Result<String> =
        ExternalSlotHelper.closeExternal(exchange, symbol, side, qty, filtersProvider()[symbol], onLog) { manage() }

    private suspend fun dropSlot(key: String) {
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
            halt("unable to retrieve PnL for $key")
            nextState = state
        } else {
            for (o in exchange.protections(slot.symbol, slot.side)) {
                runCatching { exchange.cancelProtection(slot.symbol, o.id) }
            }
            val closedEquity = runCatching { exchange.equityBalance().toDouble() }.getOrNull()
            val updatedEquities = if (closedEquity != null && closedEquity > 0.0) {
                (state.closedTradeEquities + closedEquity).takeLast(120)
            } else state.closedTradeEquities

            val net = res.netPnl
            nextState = TradingEnginePipelineHelper.applyScopedCooldownsOnClose(
                state = nextState,
                slot = slot,
                net = net,
                now = nowMs(),
                cfg = cfg,
                onLog = onLog
            ).copy(closedTradeEquities = updatedEquities)
            if (cfg.banditWeightingEnabled || cfg.activeScenarioPreset == BotScenarioPreset.QUANT_ALPHA) {
                val rMult = if (slot.riskUsdt > BigDecimal.ZERO) net.toDouble() / slot.riskUsdt.toDouble() else 0.0
                QuantAlphaEngine.globalBandit.recordOutcome(slot.regime, slot.strategy, rMult)
            }
            onTradeClosed(buildClosedTradeRecord(slot, res, cfg, nowMs()))
            val netD = net.toDouble()
            val entryD = slot.entryPrice.toDouble()
            val exitD = res.exitPrice.toDouble()
            val dir = if (slot.side == PositionSide.LONG) 1.0 else -1.0
            val movePct = if (entryD > 0.0 && exitD > 0.0) ((exitD / entryD - 1.0) * dir * 100.0) else 0.0
            val roePct = if (slot.marginUsdt > BigDecimal.ZERO) (netD / slot.marginUsdt.toDouble()) * 100.0 else 0.0
            val resultTag = when {
                netD > 0.005 -> "✅ RA LỆNH (LÃI)"
                netD < -0.005 -> "❌ RA LỆNH (LỖ)"
                else -> "⚪ RA LỆNH (HÒA)"
            }
            val exitLabel = if (exitD > 0.0) DecimalMath.formatPrice(exitD) else "-"
            val reason = slot.closeReason ?: "sl_tp"
            onLog(
                LogLevel.INFO,
                "TRADE",
                "$resultTag ${slot.symbol} ${slot.side.id} [${slot.strategy.shortCode}]\n" +
                    "Vào: ${DecimalMath.formatPrice(entryD)} → Ra: $exitLabel (${DecimalMath.formatPct(movePct, signed = true)})\n" +
                    "Lãi/lỗ ròng: ${DecimalMath.formatUsdt(netD, signed = true)} USDT (ROE ${DecimalMath.formatPct(roePct, signed = true)})\n" +
                    "KL: ${DecimalMath.formatQty(slot.qty)} | Phí: ${DecimalMath.formatPlain(res.totalFee)} | Funding: ${DecimalMath.formatPlain(res.fundingFee)} | Lý do: $reason",
                false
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
        val preAdaptive = if (signalFrame.size >= 30) {
            AdaptiveRegimeDetector.detect(signalFrame, trendFrame?.lastOrNull(), cfg).name
        } else currentRegimeLabel(symbol, signalFrame, trendFrame, cfg)
        val (preFunding, _) = telemetryProvider(symbol)
        val preFlow = orderflowProvider(symbol)
        val needBtcFrame = cfg.btcLeadLagEnabled || StrategyId.PAIR_SPREAD in cfg.activeStrategies
        val preBtcFrame = if (needBtcFrame) btcSignalFrameProvider() else null
        val preBeta = if (needBtcFrame) {
            betaMapProvider()[symbol] ?: preBtcFrame?.let { bf ->
                InstitutionalRisk.computeBetaVsBtc(signalFrame.map { it.candle }, bf.map { it.candle })
            } ?: 1.0
        } else 1.0
        val resolved = TradingEnginePipelineHelper.resolveVoteWithGrid(
            symbol, strategies, found, signalFrame, trendFrame, cfg, preAdaptive,
            nowMs = nowMs(), flow = preFlow, fundingRate = preFunding,
            btcSignalFrame = preBtcFrame, betaVsBtc = preBeta
        ) { stratId -> memoryWeightFor(symbol, stratId, preAdaptive) }
        val detectedRegime = resolved.regime
        val detectedAdaptive = resolved.adaptiveRegime
        val vote = resolved.vote
        if (vote == null) {
            if (resolved.skipReason != null) onLog(LogLevel.INFO, "SIGNAL", "Bỏ qua $symbol: ${resolved.skipReason}", false)
            return
        }
        resolved.detail?.let { d -> onLog(LogLevel.INFO, "SIGNAL", "$symbol ${vote.side.id} đạt ngưỡng | $d", false) }
        val side = vote.side
        val owner = vote.agreeing.first()
        val consensus = vote.consensusCount
        val regimeLabel = detectedAdaptive?.name ?: detectedRegime.name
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
            if (opp.status == SlotStatus.OPEN && opp.strategy == owner.id) {
                closeSlot(otherKey, "reversal")
            }
            if (otherKey in state.slots || runCatching { exchange.positions()[symbol to side.opposite()] != null }.getOrDefault(true)) {
                return
            }
        }
        if (key in state.slots) return

        val basePlan = (resolved.gridBasePlan ?: owner.exitPlan(signalFrame.last(), profile, cfg))?.let {
            ProfitGuards.applyRunnerPlan(it, signalFrame.last().adx, cfg, owner.id)
        }?.let {
            SizingUtils.applyAntiCrowdStopOffset(side, signalFrame.last().candle.close, it, signalFrame, cfg, owner.id)
        }?.let {
            SizingUtils.applyMeanTargetAdjustment(side, signalFrame.last().candle.close, signalFrame.last(), it, cfg, owner.id)
        }
        if (basePlan == null || !SizingUtils.worthTrading(basePlan, cfg, owner.id, signalFrame)) {
            logWorthTradingSkip(symbol, side, owner.id, basePlan, cfg, signalFrame, trendFrame)
            return
        }

        val now = nowMs()
        if (TradingEnginePipelineHelper.isCooldownBlocked(state, symbol, owner.id, now, regimeLabel, onSignalAudit, onLog)) {
            return
        }
        val (fundingRate, spreadPct) = telemetryProvider(symbol)
        val flow = orderflowProvider(symbol)
        ProfitGuards.checkAntiCrowdHardStructureGuard(signalFrame, cfg)?.let { reason ->
            emitSignalAudit(now, symbol, side, owner.id, regimeLabel, false, reason, signalFrame, basePlan, fundingRate, spreadPct, flow, cfg)
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $reason", false)
            return
        }
        val regimeW = RegimeRouter.resolveVoteWeight(owner.id, detectedRegime, detectedAdaptive, cfg)
        val isQuiet = detectedAdaptive == AdaptiveRegime.QUIET_RANGE || detectedAdaptive == AdaptiveRegime.SQUEEZE_COIL || detectedRegime == MarketRegime.SIDEWAY
        val leaderRank = leaderRankProvider()[symbol]
        val (conviction, plan) = TradingEnginePipelineHelper.evaluateConviction(
            side = side, strategy = owner.id, regimeWeight = regimeW,
            isQuietRegime = isQuiet, consensusCount = consensus,
            signalFrame = signalFrame, basePlan = basePlan, btcTrend = btcTrendProvider(), flow = flow, cfg = cfg,
            leaderRank = leaderRank
        )
        if (!conviction.allowEntry) {
            val reason = "conviction thấp (${conviction.score}/100): ${conviction.notes.joinToString("; ")}"
            emitSignalAudit(now, symbol, side, owner.id, regimeLabel, false, "conviction_low", signalFrame, basePlan, fundingRate, spreadPct, flow, cfg)
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $reason", false)
            return
        }
        ProfitGuards.checkSmartMoneyGuard(side, flow, signalFrame, cfg)?.let { reason ->
            emitSignalAudit(now, symbol, side, owner.id, regimeLabel, false, reason, signalFrame, plan, fundingRate, spreadPct, flow, cfg)
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $reason", false)
            return
        }
        val betaMap = betaMapProvider()
        val symBeta = betaMap[symbol] ?: 1.0
        ProfitGuards.checkBtcBetaGuard(symbol, side, signalFrame, btcTrendProvider(), symBeta, cfg)?.let { reason ->
            emitSignalAudit(now, symbol, side, owner.id, regimeLabel, false, reason, signalFrame, plan, fundingRate, spreadPct, flow, cfg)
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $reason", false)
            return
        }
        ProfitGuards.checkPreEntryGuards(symbol, side, fundingRate, spreadPct, flow, signalFrame, btcTrendProvider(), now, cfg, nextFundingTimeProvider(symbol))?.let { reason ->
            onSignalAudit(SignalAuditRecord(now, symbol, side, owner.id, regimeLabel, false, reason))
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $reason", false)
            return
        }
        // P3: Reject entries where SL is dangerously close to estimated liquidation price.
        InstitutionalRisk.checkLiquidationBuffer(plan.slPct, cfg.leverage, cfg.minLiquidationBufferRatio)?.let { liqReason ->
            onSignalAudit(SignalAuditRecord(now, symbol, side, owner.id, regimeLabel, false, liqReason))
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $liqReason", false)
            return
        }

        val equity = account()
        blockReason(equity, pauseNewEntries)?.let { block ->
            onSignalAudit(SignalAuditRecord(now, symbol, side, owner.id, regimeLabel, false, block))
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
        val baseQty = SizingUtils.calcBaseQty(price, filter, equity, plan.slPct, cfg, currentMargin, owner.id).getOrElse {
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
        // 2.2: Prefer post-closed-trade equity series instead of per-loop ticks.
        val eqHist = if (state.closedTradeEquities.size >= 10) state.closedTradeEquities else equityHistoryProvider()
        val eqCurveMult = InstitutionalRisk.equityCurveMultiplier(eqHist)
        val ddTierMult = drawdownSizeMultiplier(equity)
        val liqMult = ProfitGuards.liquidationBoost(side, owner.id, flow, cfg, if (cfg.antiCrowdMode) ProfitGuards.avgBarQuoteVolume(signalFrame) else null)
        val betaMult = InstitutionalRisk.betaSizeMultiplier(symBeta, cfg)
        val adaptiveSizeScale = detectedAdaptive?.let { AdaptiveRegimeDetector.sizeScaleFor(it, cfg) } ?: 1.0
        val lossStreakScale = if (state.lossStreakRiskHalf) 0.5 else 1.0
        val probeScale = QuantAlphaEngine.probeEntryScale(cfg)
        val leaderScale = LeaderRotationHelper.sizeMultiplier(side, leaderRank, cfg.leaderRotationEnabled)
        var mult = ProfitGuards.applyEvBoost(
            riskMgr.riskMultiplier(sameSideCount, signalFrame.last().adx)
                .multiply(liqMult)
                .multiply(ddTierMult)
                .multiply(betaMult)
                .multiply(BigDecimal.valueOf(corrScale * eqCurveMult * conviction.riskScale * adaptiveSizeScale * lossStreakScale * probeScale * leaderScale)),
            memoryWeightFor(symbol, owner.id, regimeLabel), cfg
        )
        var qty = DecimalMath.roundStep(baseQty.multiply(mult), filter.stepSize, RoundingMode.DOWN)
        val floorQty = filter.minQty.max(DecimalMath.roundStep(filter.minNotional.divide(price, 10, RoundingMode.UP), filter.stepSize, RoundingMode.UP))
        qty = SizingUtils.clampQtyToHeadroom(qty, floorQty, price, plan.slPct, equity, currentRisk, currentMargin, filter, cfg, owner.id) ?: run {
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: qty sau kẹp trần/riskMult=${DecimalMath.formatPlain(mult)} < floorQty=${DecimalMath.formatQty(floorQty)}", false)
            return
        }
        var notional = qty * price
        var risk = notional * (BigDecimal.valueOf(plan.slPct) + SizingUtils.effectiveRoundTripCost(cfg, owner.id))
        var margin = notional.divide(BigDecimal.valueOf(cfg.leverage.toLong()), 8, RoundingMode.HALF_UP)
        val (ok, why) = riskMgr.authorize(equity, currentRisk, risk, currentMargin, margin, sameSideCount)
        if (!ok) {
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $why", false)
            return
        }
        val openSlotsBeta = state.slots.values.map { Triple(it.symbol, it.side, it.riskUsdt) }
        // P3: BTC-beta weighted portfolio risk cap.
        InstitutionalRisk.checkBetaWeightedRiskCap(
            candidateSymbol = symbol,
            candidateSide = side,
            candidateRiskUsdt = risk,
            openSlots = openSlotsBeta,
            betaBySymbol = betaMap,
            equity = equity,
            maxPortfolioBetaRiskPct = cfg.maxPortfolioBetaRiskPct
        )?.let { betaWhy ->
            onSignalAudit(SignalAuditRecord(now, symbol, side, owner.id, regimeLabel, false, betaWhy))
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $betaWhy", false)
            return
        }

        var sizing = SizedEntryMetrics(mult, qty, notional, risk, margin)
        val advisor = entryAdvisor
        var aiAllowedVal: Boolean? = null
        var aiLatencyVal: Long? = null
        var aiReasonVal = ""
        var aiThesisVal = ""
        if (cfg.aiPreEntryFilterEnabled && advisor != null) {
            val aiStartMs = nowMs()
            val aiDecision = runCatching { advisor.invoke(symbol, side, owner.id, signalFrame, trendFrame) }.getOrNull()
            aiLatencyVal = (nowMs() - aiStartMs).coerceAtLeast(0L)
            if (aiDecision != null) {
                aiAllowedVal = aiDecision.allow
                aiReasonVal = aiDecision.reasonVi
                aiThesisVal = aiDecision.invalidationThesisVi
                if (!aiDecision.allow) {
                    emitSignalAudit(now, symbol, side, owner.id, regimeLabel, false, "ai_blocked", signalFrame, plan, fundingRate, spreadPct, flow, cfg, aiAllowed = false, aiLatencyMs = aiLatencyVal, aiReason = aiReasonVal)
                    onLog(LogLevel.INFO, "AI-ENTRY", "CHẶN $symbol ${side.id} [${owner.id.shortCode}] (conf=${aiDecision.confidence}%): ${aiDecision.reasonVi}", false)
                    return
                }
                sizing = AiEntrySizingHelper.applyAiRiskScaleV2(
                    current = sizing, aiScaleRaw = aiDecision.riskScale, strategy = owner.id,
                    symbol = symbol, side = side, openSlotsBeta = openSlotsBeta, betaBySymbol = betaMap,
                    baseQty = baseQty, floorQty = floorQty, price = price, slPct = plan.slPct,
                    equity = equity, currentRisk = currentRisk, currentMargin = currentMargin,
                    sameSideCount = sameSideCount, filter = filter, cfg = cfg, riskMgr = riskMgr
                )
                onLog(LogLevel.INFO, "AI-ENTRY", "DUYỆT $symbol ${side.id} (scale=${aiDecision.riskScale.coerceIn(0.40, 1.35)}x, conv=${conviction.score}, qty=${DecimalMath.formatQty(sizing.qty)}, conf=${aiDecision.confidence}%): ${aiDecision.reasonVi}", false)
            }
        }

        val cid = newEngineOrderId("EN")
        val levels = SizingUtils.protectionLevels(side, price, filter.tickSize, plan, cfg, owner.id)
        val openingSlot = PositionSlot(
            key = key, symbol = symbol, side = side, status = SlotStatus.OPENING,
            strategy = owner.id, consensusCount = consensus, totalStrategies = strategies.size,
            clientOrderId = cid, openTimeMs = nowMs(), qty = sizing.qty, entryPrice = price, markPrice = price,
            plan = plan, riskUsdt = sizing.risk, marginUsdt = sizing.margin, riskMult = sizing.mult,
            stopPrice = levels.first, targetPrice = levels.second, regime = regimeLabel,
            invalidationThesisVi = aiThesisVal,
            convictionScore = conviction.score,
            aiEntryNote = aiReasonVal.ifBlank { conviction.notes.take(2).joinToString("; ") }
        )
        commit(state.copy(slots = state.slots + (key to openingSlot)))
        emitSignalAudit(
            now, symbol, side, owner.id, regimeLabel, true, "entered",
            signalFrame, plan, fundingRate, spreadPct, flow, cfg,
            expectedPrice = price.toDouble(), aiAllowed = aiAllowedVal, aiLatencyMs = aiLatencyVal, aiReason = aiReasonVal
        )
        val execOutcome = EntryExecutor.execute(
            exchange, symbol, side, sizing.qty, price, filter, cid, cfg, onLog,
            strategy = owner.id, ufrWarning = ufrWarningProvider(), spreadPct = spreadPct,
            chasingEnabled = chasingLimitProvider(), twapSlices = twapSlicesProvider(),
            signalCandle = signalFrame.last().candle,
            flowProvider = { orderflowProvider(symbol) }
        )
        if (execOutcome.dropSlot) {
            dropSlot(key)
            return
        }
        if (execOutcome.placed && !execOutcome.actualClientOrderId.isNullOrBlank() && execOutcome.actualClientOrderId != cid) {
            state.slots[key]?.let { commit(state.copy(slots = state.slots + (key to it.copy(clientOrderId = execOutcome.actualClientOrderId)))) }
        }
        if (execOutcome.shouldManage) manage()
    }

    /**
     * P0-12: Non-blocking entry flow keeping AI advisor calls and EntryExecutor fill waits
     * strictly OUTSIDE [stateMutex] so PositionGuardLoop (trailing/SL/time-stop) is never blocked.
     */
    suspend fun onCandleNonBlocking(
        symbol: String,
        signalFrame: List<AnalyzedCandle>,
        trendFrame: List<TrendCandle>?,
        pauseNewEntries: Boolean,
        stateMutex: Mutex
    ) {
        val cfg = configProvider()
        val profile = cfg.activeProfile
        val strategies = StrategyRegistry.build(cfg.activeStrategies)
        if (strategies.isEmpty() || signalFrame.isEmpty()) return

        val found = strategies.associateWith { it.generateSignal(signalFrame, trendFrame, profile, cfg) }
        val preAdaptive = if (signalFrame.size >= 30) {
            AdaptiveRegimeDetector.detect(signalFrame, trendFrame?.lastOrNull(), cfg).name
        } else currentRegimeLabel(symbol, signalFrame, trendFrame, cfg)
        val (preFunding, _) = telemetryProvider(symbol)
        val preFlow = orderflowProvider(symbol)
        val needBtcFrame = cfg.btcLeadLagEnabled || StrategyId.PAIR_SPREAD in cfg.activeStrategies
        val preBtcFrame = if (needBtcFrame) btcSignalFrameProvider() else null
        val preBeta = if (needBtcFrame) {
            betaMapProvider()[symbol] ?: preBtcFrame?.let { bf ->
                InstitutionalRisk.computeBetaVsBtc(signalFrame.map { it.candle }, bf.map { it.candle })
            } ?: 1.0
        } else 1.0
        val resolved = TradingEnginePipelineHelper.resolveVoteWithGrid(
            symbol, strategies, found, signalFrame, trendFrame, cfg, preAdaptive,
            nowMs = nowMs(), flow = preFlow, fundingRate = preFunding,
            btcSignalFrame = preBtcFrame, betaVsBtc = preBeta
        ) { stratId -> memoryWeightFor(symbol, stratId, preAdaptive) }
        val detectedRegime = resolved.regime
        val detectedAdaptive = resolved.adaptiveRegime
        val vote = resolved.vote
        if (vote == null) {
            if (resolved.skipReason != null) onLog(LogLevel.INFO, "SIGNAL", "Bỏ qua $symbol: ${resolved.skipReason}", false)
            return
        }
        resolved.detail?.let { d -> onLog(LogLevel.INFO, "SIGNAL", "$symbol ${vote.side.id} đạt ngưỡng | $d", false) }
        val side = vote.side
        val owner = vote.agreeing.first()
        val consensus = vote.consensusCount
        val now = nowMs()
        val regimeLabel = detectedAdaptive?.name ?: detectedRegime.name
        if (checkSessionAndMacroSkip(symbol, side, owner.id, now, regimeLabel, cfg)) return

        val otherKey = "$symbol:${side.opposite().id}"
        val key = "$symbol:${side.id}"
        val blockedBySlot = stateMutex.withLock {
            val opp = state.slots[otherKey]
            if (opp != null) {
                if (opp.status == SlotStatus.OPEN && opp.strategy == owner.id) {
                    closeSlot(otherKey, "reversal")
                    otherKey in state.slots || key in state.slots
                } else {
                    true
                }
            } else key in state.slots
        }
        if (blockedBySlot) {
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: đang giữ vị thế cùng cặp", false)
            return
        }

        val basePlan = (resolved.gridBasePlan ?: owner.exitPlan(signalFrame.last(), profile, cfg))?.let {
            ProfitGuards.applyRunnerPlan(it, signalFrame.last().adx, cfg, owner.id)
        }?.let {
            SizingUtils.applyAntiCrowdStopOffset(side, signalFrame.last().candle.close, it, signalFrame, cfg, owner.id)
        }?.let {
            SizingUtils.applyMeanTargetAdjustment(side, signalFrame.last().candle.close, signalFrame.last(), it, cfg, owner.id)
        }
        if (basePlan == null || !SizingUtils.worthTrading(basePlan, cfg, owner.id, signalFrame)) {
            logWorthTradingSkip(symbol, side, owner.id, basePlan, cfg, signalFrame, trendFrame)
            return
        }
        val preBlocked = stateMutex.withLock {
            TradingEnginePipelineHelper.isCooldownBlocked(state, symbol, owner.id, now, regimeLabel, onSignalAudit, onLog)
        }
        if (preBlocked) return

        val (fundingRate, spreadPct) = telemetryProvider(symbol)
        val flow = orderflowProvider(symbol)
        ProfitGuards.checkAntiCrowdHardStructureGuard(signalFrame, cfg)?.let { reason ->
            emitSignalAudit(now, symbol, side, owner.id, regimeLabel, false, reason, signalFrame, basePlan, fundingRate, spreadPct, flow, cfg)
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $reason", false)
            return
        }
        val regimeW = RegimeRouter.resolveVoteWeight(owner.id, detectedRegime, detectedAdaptive, cfg)
        val isQuiet = detectedAdaptive == AdaptiveRegime.QUIET_RANGE || detectedAdaptive == AdaptiveRegime.SQUEEZE_COIL || detectedRegime == MarketRegime.SIDEWAY
        val leaderRank = leaderRankProvider()[symbol]
        val (conviction, plan) = TradingEnginePipelineHelper.evaluateConviction(
            side = side, strategy = owner.id, regimeWeight = regimeW,
            isQuietRegime = isQuiet, consensusCount = consensus,
            signalFrame = signalFrame, basePlan = basePlan, btcTrend = btcTrendProvider(), flow = flow, cfg = cfg,
            leaderRank = leaderRank
        )
        if (!conviction.allowEntry) {
            val reason = "conviction thấp (${conviction.score}/100): ${conviction.notes.joinToString("; ")}"
            emitSignalAudit(now, symbol, side, owner.id, regimeLabel, false, "conviction_low", signalFrame, basePlan, fundingRate, spreadPct, flow, cfg)
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $reason", false)
            return
        }
        ProfitGuards.checkSmartMoneyGuard(side, flow, signalFrame, cfg)?.let { reason ->
            emitSignalAudit(now, symbol, side, owner.id, regimeLabel, false, reason, signalFrame, plan, fundingRate, spreadPct, flow, cfg)
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $reason", false)
            return
        }
        val betaMap = betaMapProvider()
        val symBeta = betaMap[symbol] ?: 1.0
        ProfitGuards.checkBtcBetaGuard(symbol, side, signalFrame, btcTrendProvider(), symBeta, cfg)?.let { reason ->
            emitSignalAudit(now, symbol, side, owner.id, regimeLabel, false, reason, signalFrame, plan, fundingRate, spreadPct, flow, cfg)
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $reason", false)
            return
        }
        ProfitGuards.checkPreEntryGuards(symbol, side, fundingRate, spreadPct, flow, signalFrame, btcTrendProvider(), now, cfg, nextFundingTimeProvider(symbol))?.let { reason ->
            onSignalAudit(SignalAuditRecord(now, symbol, side, owner.id, regimeLabel, false, reason))
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $reason", false)
            return
        }
        InstitutionalRisk.checkLiquidationBuffer(plan.slPct, cfg.leverage, cfg.minLiquidationBufferRatio)?.let { liqReason ->
            onSignalAudit(SignalAuditRecord(now, symbol, side, owner.id, regimeLabel, false, liqReason))
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $liqReason", false)
            return
        }

        // Phase 1: AI advisor runs OUTSIDE stateMutex (no blocking Position Guard!)
        val advisor = entryAdvisor
        val aiStartMs = nowMs()
        val aiDecision = if (cfg.aiPreEntryFilterEnabled && advisor != null) {
            runCatching { advisor(symbol, side, owner.id, signalFrame, trendFrame) }.getOrNull()
        } else null
        val aiLatencyVal = if (cfg.aiPreEntryFilterEnabled && advisor != null) (nowMs() - aiStartMs).coerceAtLeast(0L) else null
        if (aiDecision != null && !aiDecision.allow) {
            emitSignalAudit(now, symbol, side, owner.id, regimeLabel, false, "ai_blocked", signalFrame, plan, fundingRate, spreadPct, flow, cfg, aiAllowed = false, aiLatencyMs = aiLatencyVal, aiReason = aiDecision.reasonVi)
            onLog(LogLevel.INFO, "AI-ENTRY", "CHẶN $symbol ${side.id} [${owner.id.shortCode}]: ${aiDecision.reasonVi}", false)
            return
        }

        // Phase 2: Re-check fresh price, risk caps, beta cap & reserve OPENING slot under short lock.
        val reserved = stateMutex.withLock {
            if (key in state.slots) return@withLock null
            if (TradingEnginePipelineHelper.isCooldownBlocked(state, symbol, owner.id, nowMs(), regimeLabel, onSignalAudit, onLog)) return@withLock null
            val equity = account()
            val blk = blockReason(equity, pauseNewEntries)
            if (blk != null) {
                onSignalAudit(SignalAuditRecord(now, symbol, side, owner.id, regimeLabel, false, blk))
                onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $blk", false)
                return@withLock null
            }
            val filter = filtersProvider()[symbol] ?: run {
                onLog(LogLevel.WARN, "RISK", "Bỏ qua $symbol ${side.id}: thiếu exchange filter", false)
                return@withLock null
            }
            val currentRisk = ProfitGuards.computeEffectiveOpenRisk(state.slots.values, cfg)
            val currentMargin = state.slots.values.fold(BigDecimal.ZERO) { acc, s -> acc + s.marginUsdt }
            val freshPrice = exchange.price(symbol)
            val baseQtyRes = SizingUtils.calcBaseQty(freshPrice, filter, equity, plan.slPct, cfg, currentMargin, owner.id)
            val baseQty = baseQtyRes.getOrElse { err ->
                onSignalAudit(SignalAuditRecord(now, symbol, side, owner.id, regimeLabel, false, "qty_floor_or_margin"))
                onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: ${err.message ?: "không tính được qty"}", false)
                return@withLock null
            }
            val riskMgr = PortfolioRiskManager(cfg.maxOpenRiskPct, cfg.maxPortfolioMarginPct, cfg.maxSameSidePositions, cfg.correlationPenalty)
            val sameSideCount = state.slots.keys.count { it.endsWith(":${side.id}") }
            val (corrScale, corrNote) = InstitutionalRisk.correlationSizePenalty(symbol, side, state.slots.values.map { it.symbol to it.side }, correlationMatrixProvider())
            if (corrScale <= 0.0) {
                onSignalAudit(SignalAuditRecord(now, symbol, side, owner.id, regimeLabel, false, "correlation_blocked"))
                onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: tương quan danh mục ($corrNote)", false)
                return@withLock null
            }
            val eqHist = if (state.closedTradeEquities.size >= 10) state.closedTradeEquities else equityHistoryProvider()
            val eqCurveMult = InstitutionalRisk.equityCurveMultiplier(eqHist)
            val ddTierMult = drawdownSizeMultiplier(equity)
            val liqMult = ProfitGuards.liquidationBoost(side, owner.id, flow, cfg, if (cfg.antiCrowdMode) ProfitGuards.avgBarQuoteVolume(signalFrame) else null)
            val betaMult = InstitutionalRisk.betaSizeMultiplier(symBeta, cfg)
            val adaptiveSizeScale = detectedAdaptive?.let { AdaptiveRegimeDetector.sizeScaleFor(it, cfg) } ?: 1.0
            val lossStreakScale = if (state.lossStreakRiskHalf) 0.5 else 1.0
            val probeScale = QuantAlphaEngine.probeEntryScale(cfg)
            val leaderScale = LeaderRotationHelper.sizeMultiplier(side, leaderRank, cfg.leaderRotationEnabled)
            val mult = ProfitGuards.applyEvBoost(
                riskMgr.riskMultiplier(sameSideCount, signalFrame.last().adx)
                    .multiply(liqMult)
                    .multiply(ddTierMult)
                    .multiply(betaMult)
                    .multiply(BigDecimal.valueOf(corrScale * eqCurveMult * conviction.riskScale * adaptiveSizeScale * lossStreakScale * probeScale * leaderScale)),
                memoryWeightFor(symbol, owner.id, regimeLabel), cfg
            )
            var qty = DecimalMath.roundStep(baseQty.multiply(mult), filter.stepSize, RoundingMode.DOWN)
            val floorQty = filter.minQty.max(DecimalMath.roundStep(filter.minNotional.divide(freshPrice, 10, RoundingMode.UP), filter.stepSize, RoundingMode.UP))
            qty = SizingUtils.clampQtyToHeadroom(qty, floorQty, freshPrice, plan.slPct, equity, currentRisk, currentMargin, filter, cfg, owner.id) ?: run {
                onSignalAudit(SignalAuditRecord(now, symbol, side, owner.id, regimeLabel, false, "headroom_clamp"))
                onLog(
                    LogLevel.INFO,
                    "RISK",
                    "Bỏ qua $symbol ${side.id}: qty sau hệ số (${mult.setScale(2, RoundingMode.HALF_UP)}x) < floorQty=${DecimalMath.formatQty(floorQty)} hoặc hết dư địa risk/margin",
                    false
                )
                return@withLock null
            }
            var sizing = SizedEntryMetrics(
                mult, qty, qty * freshPrice,
                qty * freshPrice * (BigDecimal.valueOf(plan.slPct) + SizingUtils.effectiveRoundTripCost(cfg, owner.id)),
                (qty * freshPrice).divide(BigDecimal.valueOf(cfg.leverage.toLong()), 8, RoundingMode.HALF_UP)
            )
            val openSlotsBeta = state.slots.values.map { Triple(it.symbol, it.side, it.riskUsdt) }
            if (aiDecision != null) {
                sizing = AiEntrySizingHelper.applyAiRiskScaleV2(
                    sizing, aiDecision.riskScale, owner.id, symbol, side, openSlotsBeta, betaMap,
                    baseQty, floorQty, freshPrice, plan.slPct, equity, currentRisk, currentMargin, sameSideCount, filter, cfg, riskMgr
                )
                onLog(LogLevel.INFO, "AI-ENTRY", "DUYỆT $symbol ${side.id} (scale=${aiDecision.riskScale.coerceIn(0.40, 1.35)}x, conv=${conviction.score}, qty=${DecimalMath.formatQty(sizing.qty)}): ${aiDecision.reasonVi}", false)
            }
            val (ok, why) = riskMgr.authorize(equity, currentRisk, sizing.risk, currentMargin, sizing.margin, sameSideCount)
            if (!ok) {
                onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $why", false)
                return@withLock null
            }
            val betaWhy = InstitutionalRisk.checkBetaWeightedRiskCap(
                symbol, side, sizing.risk, openSlotsBeta,
                betaMap, equity, cfg.maxPortfolioBetaRiskPct
            )
            if (betaWhy != null) {
                onSignalAudit(SignalAuditRecord(now, symbol, side, owner.id, regimeLabel, false, betaWhy))
                onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $betaWhy", false)
                return@withLock null
            }
            val cid = newEngineOrderId("EN")
            val levels = SizingUtils.protectionLevels(side, freshPrice, filter.tickSize, plan, cfg, owner.id)
            val openingSlot = PositionSlot(
                key = key, symbol = symbol, side = side, status = SlotStatus.OPENING,
                strategy = owner.id, consensusCount = consensus, totalStrategies = strategies.size,
                clientOrderId = cid, openTimeMs = nowMs(), qty = sizing.qty, entryPrice = freshPrice, markPrice = freshPrice,
                plan = plan, riskUsdt = sizing.risk, marginUsdt = sizing.margin, riskMult = sizing.mult,
                stopPrice = levels.first, targetPrice = levels.second, regime = regimeLabel,
                invalidationThesisVi = aiDecision?.invalidationThesisVi.orEmpty(),
                convictionScore = conviction.score,
                aiEntryNote = aiDecision?.reasonVi.orEmpty().ifBlank { conviction.notes.take(2).joinToString("; ") }
            )
            commit(state.copy(slots = state.slots + (key to openingSlot)))
            emitSignalAudit(
                now, symbol, side, owner.id, regimeLabel, true, "entered",
                signalFrame, plan, fundingRate, spreadPct, flow, cfg,
                expectedPrice = freshPrice.toDouble(), aiAllowed = aiDecision?.allow, aiLatencyMs = aiLatencyVal, aiReason = aiDecision?.reasonVi.orEmpty()
            )
            Triple(cid, sizing.qty, freshPrice to filter)
        } ?: return

        // Phase 3: Network order execution & maker fill wait happen OUTSIDE stateMutex!
        val (cid, qty, priceAndFilter) = reserved
        val execOutcome = EntryExecutor.execute(
            exchange, symbol, side, qty, priceAndFilter.first, priceAndFilter.second, cid, cfg, onLog,
            strategy = owner.id, ufrWarning = ufrWarningProvider(), spreadPct = spreadPct,
            chasingEnabled = chasingLimitProvider(), twapSlices = twapSlicesProvider(),
            signalCandle = signalFrame.last().candle,
            flowProvider = { orderflowProvider(symbol) }
        )
        stateMutex.withLock {
            if (execOutcome.dropSlot) dropSlot(key)
            else {
                if (execOutcome.placed && !execOutcome.actualClientOrderId.isNullOrBlank() && execOutcome.actualClientOrderId != cid) {
                    state.slots[key]?.let { commit(state.copy(slots = state.slots + (key to it.copy(clientOrderId = execOutcome.actualClientOrderId)))) }
                }
                if (execOutcome.shouldManage) manage()
            }
        }
    }

    private fun checkSessionAndMacroSkip(
        symbol: String,
        side: PositionSide,
        strategy: StrategyId,
        now: Long,
        regimeLabel: String,
        cfg: BotConfig
    ): Boolean {
        if (cfg.sessionFilterEnabled && isWeekendUtc(now)) {
            onSignalAudit(SignalAuditRecord(now, symbol, side, strategy, regimeLabel, false, "weekend_session"))
            onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: lọc phiên cuối tuần (UTC)", false)
            return true
        }
        if (cfg.btcMacroFilterEnabled) {
            checkBtcMacroConflict(symbol, side, btcTrendProvider())?.let { btcSide ->
                onSignalAudit(SignalAuditRecord(now, symbol, side, strategy, regimeLabel, false, "btc_macro_conflict"))
                onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: ngược xu hướng vĩ mô BTC (${btcSide.id})", false)
                return true
            }
        }
        return false
    }

    private fun logWorthTradingSkip(
        symbol: String,
        side: PositionSide,
        strategy: StrategyId,
        plan: ExitPlan?,
        cfg: BotConfig,
        signalFrame: List<AnalyzedCandle>,
        trendFrame: List<TrendCandle>?
    ) {
        val cost = SizingUtils.effectiveRoundTripCost(cfg, strategy).toDouble()
        val maxCostR = SizingUtils.effectiveMaxCostR(cfg)
        val reason = if (plan == null || plan.slPct <= 0.0) {
            "thiếu ATR/kế hoạch SL"
        } else {
            val costR = cost / plan.slPct
            "phí/SL quá cao (costR=${String.format(Locale.US, "%.2f", costR)} > max ${String.format(Locale.US, "%.2f", maxCostR)} | phí=${String.format(Locale.US, "%.3f%%", cost * 100)} | SL=${String.format(Locale.US, "%.2f%%", plan.slPct * 100)})"
        }
        emitSignalAudit(nowMs(), symbol, side, strategy, currentRegimeLabel(symbol, signalFrame, trendFrame, cfg), false, if (plan == null) "no_sl_plan" else "cost_r", signalFrame, plan, null, null, null, cfg)
        onLog(LogLevel.INFO, "RISK", "Bỏ qua $symbol ${side.id}: $reason", false)
    }

    private fun emitSignalAudit(
        timestampMs: Long,
        symbol: String,
        side: PositionSide?,
        strategy: StrategyId?,
        regime: String,
        taken: Boolean,
        reason: String,
        signalFrame: List<AnalyzedCandle>,
        plan: ExitPlan?,
        fundingRate: Double?,
        spreadPct: Double?,
        flow: OrderflowSnapshot?,
        cfg: BotConfig,
        expectedPrice: Double = 0.0,
        aiAllowed: Boolean? = null,
        aiLatencyMs: Long? = null,
        aiReason: String = ""
    ) {
        val last = signalFrame.lastOrNull()
        val rtCost = SizingUtils.effectiveRoundTripCost(cfg, strategy).toDouble()
        val costR = plan?.slPct?.takeIf { it > 0.0 }?.let { rtCost / it }
        onSignalAudit(
            SignalAuditRecord(
                timestampMs = timestampMs,
                symbol = symbol,
                side = side,
                strategy = strategy,
                regime = regime,
                taken = taken,
                reason = reason,
                expectedPrice = expectedPrice,
                atrPct = last?.atrPct,
                adx = last?.adx,
                rsi = last?.rsi,
                costR = costR,
                slPct = plan?.slPct,
                tpPct = plan?.tpPct,
                fundingRate = fundingRate,
                spreadPct = spreadPct,
                oiChangePct = flow?.oiChangePct,
                takerRatio = flow?.takerBuySellRatio,
                aiAllowed = aiAllowed,
                aiLatencyMs = aiLatencyMs,
                aiReason = aiReason
            )
        )
    }

    private fun currentRegimeLabel(
        symbol: String,
        signalFrame: List<AnalyzedCandle>,
        trendFrame: List<TrendCandle>?,
        cfg: BotConfig
    ): String = RegimeRouter.detectRegime(signalFrame.lastOrNull(), trendFrame?.lastOrNull(), cfg, symbol = symbol).name

    private fun currentRegimeLabel(
        signalFrame: List<AnalyzedCandle>,
        trendFrame: List<TrendCandle>?,
        cfg: BotConfig
    ): String = RegimeRouter.detectRegime(signalFrame.lastOrNull(), trendFrame?.lastOrNull(), cfg).name
}

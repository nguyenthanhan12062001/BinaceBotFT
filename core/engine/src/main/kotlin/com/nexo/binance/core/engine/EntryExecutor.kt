package com.nexo.binance.core.engine

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import kotlinx.coroutines.delay
import java.math.BigDecimal
import java.math.RoundingMode

internal data class EntryExecutionOutcome(
    val placed: Boolean,
    val shouldManage: Boolean,
    val dropSlot: Boolean,
    val actualClientOrderId: String? = null
)

/**
 * Strategy-aware & UFR-aware entry executor:
 * - Mean-rev/sweep strategies: patient Post-Only LIMIT_MAKER (GTX) to capture 0.02% fee
 * - Momentum/breakout strategies: brief GTX attempt then MARKET fallback if spread is safe
 * - UFR warning active: skips GTX cancel churn and sends MARKET directly
 */
internal object EntryExecutor {
    private val REVERSAL_STRATEGIES = setOf(
        StrategyId.MEAN_REVERSION,
        StrategyId.VWAP_REVERSION,
        StrategyId.LIQUIDITY_SWEEP,
        StrategyId.PAIR_SPREAD
    )
    private val MOMENTUM_STRATEGIES = setOf(
        StrategyId.MOMENTUM,
        StrategyId.VOLATILITY_SPIKE,
        StrategyId.SQUEEZE,
        StrategyId.SESSION_ORB
    )

    suspend fun execute(
        exchange: ExchangeClient,
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        fallbackPrice: BigDecimal,
        filter: ExchangeFilter,
        clientOrderId: String,
        cfg: BotConfig,
        onLog: (LogLevel, String, String, Boolean) -> Unit,
        strategy: StrategyId? = null,
        ufrWarning: Boolean = false,
        spreadPct: Double? = null,
        chasingEnabled: Boolean = true,
        twapSlices: Int = 1,
        signalCandle: com.nexo.binance.core.model.Candle? = null,
        flowProvider: (() -> com.nexo.binance.core.model.OrderflowSnapshot?)? = null
    ): EntryExecutionOutcome {
        val antiCrowd = cfg.antiCrowdMode
        val isReversal = strategy in REVERSAL_STRATEGIES
        val isBreakout = strategy in MOMENTUM_STRATEGIES
        val tightSpreadSafe = spreadPct == null || spreadPct <= minOf(cfg.maxSpreadPct, 0.0008)
        val allowMarketFallback = !antiCrowd && !isReversal && cfg.marketFallbackOnTimeoutEnabled && tightSpreadSafe
        val usePostOnly = cfg.entryOrderType == EntryOrderType.LIMIT_MAKER && cfg.postOnlyMakerEnabled && !ufrWarning
        if (!usePostOnly) {
            val tag = if (ufrWarning) "UFR guard -> MARKET" else "MARKET"
            onLog(LogLevel.INFO, "EXEC", "Gửi $tag $symbol ${side.id} qty=${DecimalMath.formatQty(qty)} cid=$clientOrderId", false)
            return executeMarketSlices(exchange, symbol, side, qty, fallbackPrice, filter, clientOrderId, twapSlices, onLog)
        }

        if (antiCrowd && signalCandle != null && signalCandle.openTimeMs > 0L) {
            val jitterMs = SmartExecution.antiCrowdEntryJitterMs(symbol, signalCandle.openTimeMs)
            if (jitterMs > 0L) {
                onLog(LogLevel.INFO, "EXEC", "Anti-Crowd jitter ${jitterMs}ms trước khi gửi lệnh $symbol ${side.id}", false)
                delay(jitterMs)
            }
        }

        val isFastScalp = cfg.activeProfile.intervalMinutes <= 1
        val waitSteps = when {
            antiCrowd -> 10
            isFastScalp && isBreakout -> 1
            isFastScalp -> 3
            isReversal -> 6
            isBreakout -> 2
            else -> 4
        }
        val pollMs = when {
            antiCrowd -> 2_500L
            isFastScalp -> 1_200L
            isReversal -> 2_000L
            else -> 1_500L
        }
        val book = runCatching { exchange.bestBidAsk(symbol) }.getOrNull()
        val rawPx = if (side == PositionSide.LONG) book?.first ?: fallbackPrice else book?.second ?: fallbackPrice
        val makerPx = if (antiCrowd) {
            SmartExecution.passiveAntiCrowdLimitPrice(side, rawPx, signalCandle, filter.tickSize)
        } else {
            DecimalMath.roundStep(rawPx, filter.tickSize, if (side == PositionSide.LONG) RoundingMode.DOWN else RoundingMode.UP)
        }

        return try {
            onLog(LogLevel.INFO, "EXEC", "Gửi LIMIT_MAKER (GTX) $symbol ${side.id} [${strategy?.shortCode ?: "-"}] qty=${DecimalMath.formatQty(qty)} @ ${DecimalMath.formatQty(makerPx)}", false)
            var status = exchange.limitMakerEntry(symbol, side, qty, makerPx, clientOrderId)
            if (status == "FILLED") {
                onLog(LogLevel.INFO, "EXEC", "LIMIT_MAKER khớp ngay $symbol ${side.id} @ ${DecimalMath.formatQty(makerPx)}", false)
                return EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false, actualClientOrderId = clientOrderId)
            }
            var activeCid = clientOrderId
            var primaryFilledCid: String? = null
            var activePx = makerPx
            var filledSoFar = BigDecimal.ZERO
            var chasesLeft = if (chasingEnabled && !ufrWarning && !antiCrowd) 2 else 0
            val chasePctLimit = if (isBreakout) 0.0004 else 0.0012
            val chaseTickLimit = if (isBreakout) 2 else Int.MAX_VALUE
            repeat(waitSteps) { step ->
                delay(pollMs)
                val info = runCatching { exchange.orderStatusInfo(symbol, activeCid) }.getOrNull()
                status = info?.status ?: status
                val execNow = info?.executedQty ?: BigDecimal.ZERO
                if (execNow > BigDecimal.ZERO && primaryFilledCid == null) primaryFilledCid = activeCid
                val currentFilled = filledSoFar + execNow
                if (status == "FILLED" || currentFilled.compareTo(qty) >= 0) {
                    onLog(LogLevel.INFO, "EXEC", "LIMIT_MAKER đã khớp sau ${(step + 1) * pollMs / 1000}s ($symbol ${side.id})", false)
                    return EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false, actualClientOrderId = primaryFilledCid ?: activeCid)
                }
                if (status in setOf("CANCELED", "REJECTED", "EXPIRED")) {
                    if (currentFilled > BigDecimal.ZERO) {
                        onLog(LogLevel.WARN, "EXEC", "LIMIT_MAKER kết thúc $status nhưng đã khớp ${DecimalMath.formatQty(currentFilled)} ($symbol ${side.id}) -> gắn SL ngay", false)
                        return EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false, actualClientOrderId = primaryFilledCid ?: activeCid)
                    }
                    onLog(LogLevel.WARN, "EXEC", "LIMIT_MAKER kết thúc $status ($symbol ${side.id})", false)
                    return EntryExecutionOutcome(placed = false, shouldManage = false, dropSlot = true)
                }
                if (cfg.obiFilterEnabled && currentFilled.compareTo(BigDecimal.ZERO) == 0) {
                    val liveObi = flowProvider?.invoke()?.orderBookImbalance
                    val toxicFlip = liveObi != null && (
                        (side == PositionSide.LONG && liveObi < -0.60) ||
                            (side == PositionSide.SHORT && liveObi > 0.60)
                        )
                    if (toxicFlip) {
                        runCatching { exchange.cancelOrder(symbol, activeCid) }
                        val abortCheck = runCatching { exchange.orderStatusInfo(symbol, activeCid) }.getOrNull()
                        val abortExec = abortCheck?.executedQty ?: BigDecimal.ZERO
                        if (abortExec > BigDecimal.ZERO) {
                            return EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false, actualClientOrderId = primaryFilledCid ?: activeCid)
                        }
                        onLog(LogLevel.INFO, "EXEC", "Hủy GTX sớm $symbol ${side.id}: sổ lệnh L1 đảo chiều gắt (OBI=${String.format(java.util.Locale.US, "%.2f", liveObi)})", false)
                        return EntryExecutionOutcome(placed = false, shouldManage = false, dropSlot = true)
                    }
                }
                if (chasesLeft > 0 && (step == 0 || step == waitSteps / 2)) {
                    val liveBook = runCatching { exchange.bestBidAsk(symbol) }.getOrNull()
                    val chased = SmartExecution.chaseLimitPrice(
                        side = side,
                        initialRefPrice = makerPx,
                        liveBid = liveBook?.first,
                        liveAsk = liveBook?.second,
                        tickSize = filter.tickSize,
                        maxChasePct = chasePctLimit,
                        maxChaseTicks = chaseTickLimit
                    )
                    if (chased == null && isBreakout && !allowMarketFallback) {
                        runCatching { exchange.cancelOrder(symbol, activeCid) }
                        val abortCheck = runCatching { exchange.orderStatusInfo(symbol, activeCid) }.getOrNull()
                        val abortExec = abortCheck?.executedQty ?: BigDecimal.ZERO
                        if (abortExec > BigDecimal.ZERO && primaryFilledCid == null) primaryFilledCid = activeCid
                        filledSoFar += abortExec
                        if (filledSoFar > BigDecimal.ZERO) {
                            onLog(LogLevel.WARN, "EXEC", "Breakout đã khớp một phần ${DecimalMath.formatQty(filledSoFar)} trước khi trượt giá -> gắn SL ngay", false)
                            return EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false, actualClientOrderId = primaryFilledCid ?: activeCid)
                        }
                        onLog(LogLevel.INFO, "EXEC", "Bỏ kèo Breakout $symbol ${side.id}: giá trượt >0.04% hoặc >2 tick (không đuổi Market)", false)
                        return EntryExecutionOutcome(placed = false, shouldManage = false, dropSlot = true)
                    }
                    if (chased != null && chased.compareTo(activePx) != 0) {
                        runCatching { exchange.cancelOrder(symbol, activeCid) }
                        val verifyChase = runCatching { exchange.orderStatusInfo(symbol, activeCid) }.getOrNull()
                        val execThisOrder = verifyChase?.executedQty ?: BigDecimal.ZERO
                        if (execThisOrder > BigDecimal.ZERO && primaryFilledCid == null) primaryFilledCid = activeCid
                        filledSoFar += execThisOrder
                        val remainingQty = (qty - filledSoFar).max(BigDecimal.ZERO)
                        if (verifyChase?.status == "FILLED" || remainingQty <= BigDecimal.ZERO) {
                            return EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false, actualClientOrderId = primaryFilledCid ?: activeCid)
                        }
                        if (remainingQty < filter.minQty) {
                            onLog(LogLevel.INFO, "EXEC", "Đã khớp gần đủ ${DecimalMath.formatQty(filledSoFar)}/$qty ($symbol ${side.id}); dừng chase", false)
                            return EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false, actualClientOrderId = primaryFilledCid ?: activeCid)
                        }
                        chasesLeft--
                        activeCid = newEngineOrderId("CH")
                        activePx = chased
                        status = exchange.limitMakerEntry(symbol, side, remainingQty, activePx, activeCid)
                        onLog(LogLevel.INFO, "EXEC", "Chasing Limit dời giá $symbol ${side.id} qty=${DecimalMath.formatQty(remainingQty)} -> ${DecimalMath.formatQty(activePx)}", false)
                        if (status == "FILLED") {
                            if (primaryFilledCid == null) primaryFilledCid = activeCid
                            return EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false, actualClientOrderId = primaryFilledCid)
                        }
                    }
                }
            }
            runCatching { exchange.cancelOrder(symbol, activeCid) }
            val verify = runCatching { exchange.orderStatusInfo(symbol, activeCid) }.getOrNull()
            val verifyExec = verify?.executedQty ?: BigDecimal.ZERO
            if (verifyExec > BigDecimal.ZERO && primaryFilledCid == null) primaryFilledCid = activeCid
            filledSoFar += verifyExec
            val remainingQty = (qty - filledSoFar).max(BigDecimal.ZERO)
            if (verify?.status == "FILLED" || (filledSoFar > BigDecimal.ZERO && remainingQty < filter.minQty)) {
                onLog(LogLevel.INFO, "EXEC", "LIMIT_MAKER vừa khớp ngay lúc hủy ($symbol ${side.id}, qty=${DecimalMath.formatQty(filledSoFar)})", false)
                return EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false, actualClientOrderId = primaryFilledCid ?: activeCid)
            }
            if (allowMarketFallback && remainingQty >= filter.minQty) {
                onLog(LogLevel.INFO, "EXEC", "GTX chưa khớp đủ (đã khớp ${DecimalMath.formatQty(filledSoFar)}) -> Fallback MARKET phần còn lại ${DecimalMath.formatQty(remainingQty)} ($symbol ${side.id})", false)
                val mfCid = newEngineOrderId("MF")
                val marketOutcome = executeMarket(exchange, symbol, side, remainingQty, mfCid, onLog)
                // If partial fill already exists, NEVER drop slot even if remainder market order was rejected.
                return if (filledSoFar > BigDecimal.ZERO) {
                    EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false, actualClientOrderId = primaryFilledCid ?: activeCid)
                } else {
                    marketOutcome
                }
            }
            if (filledSoFar > BigDecimal.ZERO) {
                onLog(LogLevel.WARN, "EXEC", "LIMIT_MAKER khớp một phần ${DecimalMath.formatQty(filledSoFar)}/${DecimalMath.formatQty(qty)} ($symbol ${side.id}) -> giữ slot & gắn SL ngay", false)
                return EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false, actualClientOrderId = primaryFilledCid ?: activeCid)
            }
            onLog(LogLevel.INFO, "EXEC", "Hủy LIMIT_MAKER chưa khớp sau ${waitSteps * pollMs / 1000}s ($symbol ${side.id}) — giữ kỷ luật phí", false)
            EntryExecutionOutcome(placed = false, shouldManage = false, dropSlot = true)
        } catch (exc: ExchangeException.Rejected) {
            if (exc.code == -5022 && allowMarketFallback) {
                val mfCid = newEngineOrderId("MF")
                onLog(LogLevel.INFO, "EXEC", "GTX -5022 -> Fallback MARKET bắt sóng ${strategy?.shortCode} ($symbol ${side.id})", false)
                return executeMarket(exchange, symbol, side, qty, mfCid, onLog)
            }
            onLog(LogLevel.WARN, "EXEC", "Sàn từ chối LIMIT_MAKER $symbol ${side.id}: ${exc.message}", false)
            EntryExecutionOutcome(placed = false, shouldManage = false, dropSlot = true)
        } catch (exc: Exception) {
            onLog(LogLevel.CRITICAL, "EXEC", "Kết quả LIMIT_MAKER không rõ ràng $symbol ${side.id}; KHÔNG gửi lại: ${exc.message}", false)
            EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false, actualClientOrderId = clientOrderId)
        }
    }

    private suspend fun executeMarketSlices(
        exchange: ExchangeClient,
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        refPrice: BigDecimal,
        filter: ExchangeFilter,
        clientOrderId: String,
        twapSlices: Int,
        onLog: (LogLevel, String, String, Boolean) -> Unit
    ): EntryExecutionOutcome {
        val slices = SmartExecution.planTwapSlices(qty, refPrice, filter, twapSlices)
        if (slices.size <= 1) return executeMarket(exchange, symbol, side, qty, clientOrderId, onLog)
        onLog(LogLevel.INFO, "EXEC", "TWAP chia ${slices.size} phần $symbol ${side.id}", false)
        var anyPlaced = false
        var firstPlacedCid: String? = null
        slices.forEachIndexed { idx, sliceQty ->
            val cid = if (idx == 0) clientOrderId else newEngineOrderId("TW")
            val outcome = executeMarket(exchange, symbol, side, sliceQty, cid, onLog)
            if (outcome.placed) {
                anyPlaced = true
                if (firstPlacedCid == null) firstPlacedCid = outcome.actualClientOrderId ?: cid
            }
            if (idx < slices.lastIndex) delay(1_200L)
        }
        return EntryExecutionOutcome(placed = anyPlaced, shouldManage = anyPlaced, dropSlot = !anyPlaced, actualClientOrderId = firstPlacedCid)
    }

    private suspend fun executeMarket(
        exchange: ExchangeClient,
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        clientOrderId: String,
        onLog: (LogLevel, String, String, Boolean) -> Unit
    ): EntryExecutionOutcome = try {
        exchange.market(symbol, side, qty, clientOrderId, close = false)
        EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false, actualClientOrderId = clientOrderId)
    } catch (exc: ExchangeException.Rejected) {
        onLog(LogLevel.WARN, "EXEC", "Sàn từ chối lệnh $symbol ${side.id}: ${exc.message}", false)
        EntryExecutionOutcome(placed = false, shouldManage = false, dropSlot = true)
    } catch (exc: Exception) {
        onLog(LogLevel.CRITICAL, "EXEC", "Kết quả vào lệnh không rõ ràng $symbol ${side.id}; KHÔNG gửi lại: ${exc.message}", false)
        EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false, actualClientOrderId = clientOrderId)
    }
}

package com.nexo.binance.core.engine

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.LogLevel
import com.nexo.binance.core.model.PositionSide
import kotlinx.coroutines.delay
import java.math.BigDecimal
import java.math.RoundingMode

internal data class EntryExecutionOutcome(
    val placed: Boolean,
    val shouldManage: Boolean,
    val dropSlot: Boolean
)

/**
 * Handles entry order execution:
 * - True Post-Only LIMIT (timeInForce=GTX) when entryOrderType == LIMIT_MAKER and postOnlyMakerEnabled == true
 * - Polls briefly for fill; cancels safely if unfilled (never chases price)
 * - Falls back cleanly on GTX -5022 or MARKET mode
 */
internal object EntryExecutor {
    private const val MAKER_WAIT_STEPS = 4
    private const val MAKER_POLL_MS = 1_500L

    suspend fun execute(
        exchange: ExchangeClient,
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        fallbackPrice: BigDecimal,
        filter: ExchangeFilter,
        clientOrderId: String,
        cfg: BotConfig,
        onLog: (LogLevel, String, String, Boolean) -> Unit
    ): EntryExecutionOutcome {
        val usePostOnly = cfg.entryOrderType == EntryOrderType.LIMIT_MAKER && cfg.postOnlyMakerEnabled
        if (!usePostOnly) {
            onLog(
                LogLevel.INFO,
                "EXEC",
                "Gửi MARKET $symbol ${side.id} qty=${DecimalMath.formatQty(qty)} cid=$clientOrderId",
                false
            )
            return executeMarket(exchange, symbol, side, qty, clientOrderId, onLog)
        }

        val book = runCatching { exchange.bestBidAsk(symbol) }.getOrNull()
        val rawPx = when (side) {
            PositionSide.LONG -> book?.first ?: fallbackPrice
            PositionSide.SHORT -> book?.second ?: fallbackPrice
        }
        val makerPx = DecimalMath.roundStep(
            rawPx,
            filter.tickSize,
            if (side == PositionSide.LONG) RoundingMode.DOWN else RoundingMode.UP
        )

        return try {
            onLog(
                LogLevel.INFO,
                "EXEC",
                "Gửi LIMIT_MAKER (GTX) $symbol ${side.id} qty=${DecimalMath.formatQty(qty)} @ ${DecimalMath.formatQty(makerPx)}",
                false
            )
            var status = exchange.limitMakerEntry(symbol, side, qty, makerPx, clientOrderId)
            if (status == "FILLED") {
                onLog(LogLevel.INFO, "EXEC", "LIMIT_MAKER khớp ngay $symbol ${side.id} @ ${DecimalMath.formatQty(makerPx)}", false)
                return EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false)
            }
            repeat(MAKER_WAIT_STEPS) { step ->
                delay(MAKER_POLL_MS)
                status = exchange.orderStatus(symbol, clientOrderId) ?: status
                if (status == "FILLED") {
                    onLog(LogLevel.INFO, "EXEC", "LIMIT_MAKER đã khớp sau ${(step + 1) * MAKER_POLL_MS / 1000}s ($symbol ${side.id})", false)
                    return EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false)
                }
                if (status in setOf("CANCELED", "REJECTED", "EXPIRED")) {
                    onLog(LogLevel.WARN, "EXEC", "LIMIT_MAKER kết thúc với trạng thái $status ($symbol ${side.id})", false)
                    return EntryExecutionOutcome(placed = false, shouldManage = false, dropSlot = true)
                }
            }
            // Still unfilled after wait window -> cancel safely to avoid stale fills / chasing.
            runCatching { exchange.cancelOrder(symbol, clientOrderId) }
            val verify = runCatching { exchange.orderStatus(symbol, clientOrderId) }.getOrNull()
            if (verify == "FILLED") {
                onLog(LogLevel.INFO, "EXEC", "LIMIT_MAKER vừa khớp ngay lúc hủy ($symbol ${side.id})", false)
                EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false)
            } else {
                onLog(
                    LogLevel.INFO,
                    "EXEC",
                    "Hủy LIMIT_MAKER chưa khớp sau ${MAKER_WAIT_STEPS * MAKER_POLL_MS / 1000}s ($symbol ${side.id}) — không đuổi giá",
                    false
                )
                EntryExecutionOutcome(placed = false, shouldManage = false, dropSlot = true)
            }
        } catch (exc: ExchangeException.Rejected) {
            if (exc.code == -5022) {
                onLog(
                    LogLevel.WARN,
                    "EXEC",
                    "GTX $symbol ${side.id} bị từ chối (-5022: sẽ khớp Taker) — bỏ qua để giữ kỷ luật phí Maker",
                    false
                )
                EntryExecutionOutcome(placed = false, shouldManage = false, dropSlot = true)
            } else {
                onLog(LogLevel.WARN, "EXEC", "Sàn từ chối LIMIT_MAKER $symbol ${side.id}: ${exc.message}", false)
                EntryExecutionOutcome(placed = false, shouldManage = false, dropSlot = true)
            }
        } catch (exc: Exception) {
            onLog(LogLevel.CRITICAL, "EXEC", "Kết quả LIMIT_MAKER không rõ ràng $symbol ${side.id}; KHÔNG gửi lại: ${exc.message}", false)
            EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false)
        }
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
        EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false)
    } catch (exc: ExchangeException.Rejected) {
        onLog(LogLevel.WARN, "EXEC", "Sàn từ chối lệnh $symbol ${side.id}: ${exc.message}", false)
        EntryExecutionOutcome(placed = false, shouldManage = false, dropSlot = true)
    } catch (exc: Exception) {
        onLog(LogLevel.CRITICAL, "EXEC", "Kết quả vào lệnh không rõ ràng $symbol ${side.id}; KHÔNG gửi lại: ${exc.message}", false)
        EntryExecutionOutcome(placed = true, shouldManage = true, dropSlot = false)
    }
}

package com.nexo.binance.core.data.runtime

import com.nexo.binance.core.data.local.BotPreferencesStore
import com.nexo.binance.core.data.network.BinanceFuturesClient
import com.nexo.binance.core.data.network.BinanceTelemetryClient
import com.nexo.binance.core.data.network.BinanceUserDataStream
import com.nexo.binance.core.data.network.UserDataStreamEvent
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.LogLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates Binance account-level guardrails:
 * - Auto-syncs real account commission rates (`user-commission-rate`)
 * - Checks UFR / cancel-ratio quantitative rules (`apiTradingStatus`)
 * - Hosts `BinanceUserDataStream` for instant order fill & Maker fill-rate tracking.
 */
internal class ExchangeGuardrailsHelper(
    private val scope: CoroutineScope,
    private val prefs: BotPreferencesStore,
    private val onLog: (LogLevel, String, String, Boolean) -> Unit,
    private val onUpdate: (ufrWarning: String?, makerFills: Int, makerAttempts: Int) -> Unit,
    private val onRealtimeEvent: (UserDataStreamEvent) -> Unit = {}
) {
    private val userStream = BinanceUserDataStream(
        scope = scope,
        onDiagnostic = { lvl, msg ->
            onLog(if (lvl == "WARN") LogLevel.WARN else LogLevel.INFO, "USER-WS", msg, false)
        }
    )
    private var collectorJob: Job? = null
    private var lastUfrCheckMs = 0L
    private val makerAttempts = AtomicInteger(0)
    private val makerFills = AtomicInteger(0)
    @Volatile private var lastUfrWarning: String? = null

    fun start(restClient: BinanceFuturesClient, cfg: BotConfig) {
        if (cfg.mode == BotMode.PAPER || !restClient.hasCredentials()) return
        stop()
        collectorJob = scope.launch {
            userStream.events.collect { ev ->
                when (ev) {
                    is UserDataStreamEvent.OrderUpdate -> {
                        if (ev.orderType.equals("LIMIT", true) && ev.status.equals("NEW", true)) {
                            makerAttempts.incrementAndGet()
                        } else if (ev.status.equals("FILLED", true)) {
                            if (ev.isMaker) makerFills.incrementAndGet()
                            onLog(
                                LogLevel.INFO,
                                "USER-WS",
                                "Khớp lệnh ${ev.symbol} ${ev.side} [${if (ev.isMaker) "MAKER" else "TAKER"}] @ ${String.format(Locale.US, "%.4f", ev.avgPrice)}${if (ev.realizedProfit != 0.0) " • PnL=${String.format(Locale.US, "%+.2f", ev.realizedProfit)}" else ""}",
                                false
                            )
                        }
                        val upperStatus = ev.status.uppercase(Locale.US)
                        val isProtType = ev.orderType.uppercase(Locale.US) in setOf("STOP_MARKET", "TAKE_PROFIT_MARKET", "STOP", "TAKE_PROFIT")
                        if (isProtType && upperStatus in setOf("CANCELED", "EXPIRED")) {
                            onLog(
                                LogLevel.WARN,
                                "USER-WS",
                                "Lệnh bảo vệ ${ev.symbol} ${ev.orderType} đã $upperStatus — kích hoạt đối soát ngay!",
                                false
                            )
                        }
                        if (upperStatus in setOf("FILLED", "PARTIALLY_FILLED", "CANCELED", "EXPIRED")) {
                            onRealtimeEvent(ev)
                        }
                        onUpdate(lastUfrWarning, makerFills.get(), makerAttempts.get())
                    }
                    is UserDataStreamEvent.AccountUpdate -> {
                        onLog(LogLevel.INFO, "USER-WS", "Cập nhật tài khoản real-time (${ev.reason.ifBlank { "ORDER" }})", false)
                        onRealtimeEvent(ev)
                    }
                }
            }
        }
        userStream.start(restClient)
        scope.launch { syncCommissionRates(restClient, cfg) }
    }

    fun stop() {
        collectorJob?.cancel()
        collectorJob = null
        userStream.stop()
    }

    suspend fun checkUfrIfDue(restClient: BinanceFuturesClient, cfg: BotConfig) {
        if (cfg.mode == BotMode.PAPER || !restClient.hasCredentials()) return
        val now = System.currentTimeMillis()
        if (now - lastUfrCheckMs < 15 * 60_000L) return
        lastUfrCheckMs = now
        val status = BinanceTelemetryClient(restClient).fetchQuantitativeRules() ?: return
        lastUfrWarning = status.warningMessage
        if (status.isLocked) {
            onLog(LogLevel.CRITICAL, "FEE", "Cảnh báo quy tắc định lượng Binance: ${status.warningMessage}", false)
        } else if (!status.warningMessage.isNullOrBlank()) {
            onLog(LogLevel.WARN, "FEE", "Tỷ lệ hủy lệnh (UFR) gần ngưỡng phạt: ${status.warningMessage}", false)
        }
        onUpdate(lastUfrWarning, makerFills.get(), makerAttempts.get())
    }

    private suspend fun syncCommissionRates(restClient: BinanceFuturesClient, cfg: BotConfig) {
        val sym = cfg.symbols.firstOrNull() ?: return
        val rates = BinanceTelemetryClient(restClient).fetchCommissionRate(sym) ?: return
        if (rates.makerRate != cfg.makerFeeRate || rates.takerRate != cfg.feeRate) {
            prefs.saveConfig(cfg.copy(makerFeeRate = rates.makerRate, feeRate = rates.takerRate))
            onLog(
                LogLevel.INFO,
                "FEE",
                "Đồng bộ phí thực Binance ($sym): Maker=${rates.makerRate.multiply(java.math.BigDecimal(100)).stripTrailingZeros().toPlainString()}% | Taker=${rates.takerRate.multiply(java.math.BigDecimal(100)).stripTrailingZeros().toPlainString()}%",
                false
            )
        }
    }
}

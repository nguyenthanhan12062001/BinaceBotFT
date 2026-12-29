package com.nexo.binance.core.engine

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.OrderflowSnapshot
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.TrendCandle
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/**
 * Pure-quant profit & variance guards for Group 1 (default ON, zero extra risk)
 * and Group 2 (opt-in Runner / Free-Roll / EV sizing).
 */
object ProfitGuards {
    private const val FUNDING_PERIOD_MS = 8L * 3_600_000L
    private const val FUNDING_WINDOW_MS = 20L * 60_000L
    private const val ADVERSE_WINDOW_FUNDING = 0.0003
    private const val RUNNER_ADX_THRESHOLD = 28.0
    private const val RUNNER_MIN_RR = 3.2

    fun avgBarQuoteVolume(signalFrame: List<AnalyzedCandle>): Double? {
        if (signalFrame.isEmpty()) return null
        val slice = if (signalFrame.size > 20) signalFrame.subList(signalFrame.size - 21, signalFrame.size - 1) else signalFrame
        val vals = slice.map { it.candle.volume * it.candle.close }.filter { it > 0.0 }
        return if (vals.isEmpty()) null else vals.average()
    }

    fun checkOrderflowGuard(
        side: PositionSide,
        flow: OrderflowSnapshot?,
        cfg: BotConfig,
        avgBarQuoteVolUsd: Double? = null
    ): String? {
        if (!cfg.orderflowFilterEnabled || flow == null) return null
        val shortSqThreshold = if (cfg.antiCrowdMode && avgBarQuoteVolUsd != null && avgBarQuoteVolUsd > 0.0) {
            maxOf(50_000.0, avgBarQuoteVolUsd * 0.015)
        } else 100_000.0
        val longCasThreshold = if (cfg.antiCrowdMode && avgBarQuoteVolUsd != null && avgBarQuoteVolUsd > 0.0) {
            maxOf(75_000.0, avgBarQuoteVolUsd * 0.025)
        } else 150_000.0
        if (side == PositionSide.SHORT && flow.liqShortUsd1m >= shortSqThreshold) {
            return "forceOrder short squeeze cascade (${fmt1(flow.liqShortUsd1m / 1000.0)}k$/1m)"
        }
        if (side == PositionSide.LONG && flow.liqLongUsd1m >= longCasThreshold && (flow.takerBuySellRatio ?: 1.0) < 0.85) {
            return "forceOrder long cascade đang xả (${fmt1(flow.liqLongUsd1m / 1000.0)}k$/1m)"
        }
        if (cfg.antiCrowdMode) {
            val topLong = flow.topTraderLongRatio
            val f7dCheck = flow.fundingAvg7d ?: 0.0
            if (topLong != null) {
                if (side == PositionSide.LONG && topLong >= 0.68 && f7dCheck > 0.0002) {
                    return "đám đông LONG quá tải (topLong=${pct2(topLong)}, f7d=${pct4(f7dCheck)})"
                }
                if (side == PositionSide.SHORT && topLong <= 0.32 && f7dCheck < -0.0002) {
                    return "đám đông SHORT quá tải (topLong=${pct2(topLong)}, f7d=${pct4(f7dCheck)})"
                }
            }
        }
        val f7d = flow.fundingAvg7d ?: return null
        val oiChg = flow.oiChangePct ?: return null
        val taker = flow.takerBuySellRatio ?: return null
        val limit = cfg.maxFundingRateAbs * 1.2
        return when {
            side == PositionSide.LONG && f7d > limit && oiChg > 3.0 && taker < 0.90 ->
                "orderflow LONG crowding (f7d=${pct4(f7d)}, OI=+${fmt1(oiChg)}%, taker=${fmt2(taker)})"
            side == PositionSide.SHORT && f7d < -limit && oiChg > 3.0 && taker > 1.12 ->
                "orderflow SHORT squeeze risk (f7d=${pct4(f7d)}, OI=+${fmt1(oiChg)}%, taker=${fmt2(taker)})"
            else -> null
        }
    }

    fun liquidationBoost(
        side: PositionSide,
        strategy: StrategyId,
        flow: OrderflowSnapshot?,
        cfg: BotConfig,
        avgBarQuoteVolUsd: Double? = null
    ): BigDecimal {
        if (!cfg.orderflowFilterEnabled || flow == null) return BigDecimal.ONE
        val isReversal = strategy in setOf(StrategyId.LIQUIDITY_SWEEP, StrategyId.MEAN_REVERSION, StrategyId.VWAP_REVERSION)
        if (!isReversal) return BigDecimal.ONE
        val flushThreshold = if (cfg.antiCrowdMode && avgBarQuoteVolUsd != null && avgBarQuoteVolUsd > 0.0) {
            maxOf(30_000.0, avgBarQuoteVolUsd * 0.010)
        } else 50_000.0
        val flushOk = (side == PositionSide.LONG && flow.liqLongUsd1m >= flushThreshold) ||
            (side == PositionSide.SHORT && flow.liqShortUsd1m >= flushThreshold)
        return if (flushOk) BigDecimal("1.12") else BigDecimal.ONE
    }

    fun checkFundingWindowGuard(
        side: PositionSide,
        fundingRate: Double?,
        nowMs: Long,
        cfg: BotConfig,
        nextFundingTimeMs: Long? = null
    ): String? {
        if (!cfg.rsFundingGuardEnabled || fundingRate == null) return null
        val msUntil = if (nextFundingTimeMs != null && nextFundingTimeMs > nowMs) {
            nextFundingTimeMs - nowMs
        } else {
            val mod = ((nowMs % FUNDING_PERIOD_MS) + FUNDING_PERIOD_MS) % FUNDING_PERIOD_MS
            FUNDING_PERIOD_MS - mod
        }
        if (msUntil !in 1L..FUNDING_WINDOW_MS) return null
        val adverse = (side == PositionSide.LONG && fundingRate > ADVERSE_WINDOW_FUNDING) ||
            (side == PositionSide.SHORT && fundingRate < -ADVERSE_WINDOW_FUNDING)
        if (!adverse) return null
        val minsLeft = (msUntil / 60_000L).coerceAtLeast(1L)
        return "funding window ${minsLeft}m trước giờ chốt (${pct4(fundingRate)})"
    }

    /** Optional fixed macro event blackout windows (e.g. "2026-12-16 18:30-19:30,13:00-14:00") in UTC (3.6). */
    fun checkMacroEventBlackout(nowMs: Long, cfg: BotConfig): String? {
        val raw = cfg.macroBlackoutWindowsUtc.trim()
        if (raw.isEmpty()) return null
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { timeInMillis = nowMs }
        val curMins = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        for (token in raw.split(",", ";")) {
            val range = token.trim().substringAfterLast(" ")
            val parts = range.split("-")
            if (parts.size != 2) continue
            val s = parseHhMm(parts[0]) ?: continue
            val e = parseHhMm(parts[1]) ?: continue
            val inWindow = if (s <= e) curMins in s..e else (curMins >= s || curMins <= e)
            if (inWindow) return "khung giờ khóa sự kiện vĩ mô ($range UTC)"
        }
        return null
    }

    private fun parseHhMm(s: String): Int? {
        val p = s.trim().split(":")
        if (p.size != 2) return null
        val h = p[0].toIntOrNull() ?: return null
        val m = p[1].toIntOrNull() ?: return null
        return if (h in 0..23 && m in 0..59) h * 60 + m else null
    }

    fun checkRelativeStrengthGuard(
        symbol: String,
        side: PositionSide,
        signalFrame: List<AnalyzedCandle>,
        btcTrend: List<TrendCandle>?,
        cfg: BotConfig
    ): String? {
        if (!cfg.rsFundingGuardEnabled || symbol.equals("BTCUSDT", ignoreCase = true)) return null
        if (signalFrame.size < 6 || btcTrend == null || btcTrend.size < 3) return null
        val altStart = signalFrame[signalFrame.size - 6].candle.close
        val altEnd = signalFrame.last().candle.close
        val btcStart = btcTrend[btcTrend.size - 3].candle.close
        val btcEnd = btcTrend.last().candle.close
        if (altStart <= 0.0 || btcStart <= 0.0) return null
        val altRet = (altEnd - altStart) / altStart
        val btcRet = (btcEnd - btcStart) / btcStart
        if (cfg.antiCrowdMode) {
            if (side == PositionSide.LONG && btcRet <= -0.012) {
                return "BTC đang xả gắt (${pct2(btcRet)}) -> chặn alt LONG"
            }
            if (side == PositionSide.SHORT && btcRet >= 0.012) {
                return "BTC đang kéo gắt (${pct2(btcRet)}) -> chặn alt SHORT"
            }
        }
        return when {
            side == PositionSide.LONG && btcRet > 0.008 && altRet < btcRet * 0.25 ->
                "RS yếu hơn BTC (BTC=${pct2(btcRet)} vs alt=${pct2(altRet)})"
            side == PositionSide.SHORT && btcRet < -0.008 && altRet > btcRet * 0.25 ->
                "RS cứng hơn BTC (BTC=${pct2(btcRet)} vs alt=${pct2(altRet)})"
            else -> null
        }
    }

    /**
     * Anti-Crowd structural entry filter:
     * 1) Reject chasing candles overextended > 1.8 ATR from fast EMA.
     * 2) Reject buying right under 30-bar resistance / shorting right above 30-bar support (< 0.90R clearance).
     */
    fun checkAntiCrowdStructureGuard(
        side: PositionSide,
        signalFrame: List<AnalyzedCandle>,
        plan: ExitPlan,
        cfg: BotConfig
    ): String? {
        if (!cfg.antiCrowdMode || signalFrame.size < 12 || plan.slPct <= 0.0) return null
        val cur = signalFrame.last()
        val close = cur.candle.close
        if (close <= 0.0) return null
        val fastEma = cur.fastEma
        val atr = cur.atr
        if (fastEma != null && atr != null && atr > 0.0) {
            val stretch = kotlin.math.abs(close - fastEma) / atr
            if (stretch > 1.8) {
                return "giá giãn xa EMA (${fmt2(stretch)} ATR > 1.8) -> tránh đu đỉnh/đáy"
            }
        }
        val lookbackStart = maxOf(0, signalFrame.size - 31)
        val window = signalFrame.subList(lookbackStart, signalFrame.size - 1)
        if (window.isEmpty()) return null
        val swingHigh = window.maxOf { it.candle.high }
        val swingLow = window.minOf { it.candle.low }
        val minRoom = plan.slPct * 0.90
        if (side == PositionSide.LONG && swingHigh > close) {
            val roomPct = (swingHigh - close) / close
            if (roomPct < minRoom) {
                return "thiếu khoảng trống tới cản trên (${pct2(roomPct)} < ${pct2(minRoom)})"
            }
        }
        if (side == PositionSide.SHORT && swingLow < close) {
            val roomPct = (close - swingLow) / close
            if (roomPct < minRoom) {
                return "thiếu khoảng trống tới cản dưới (${pct2(roomPct)} < ${pct2(minRoom)})"
            }
        }
        return null
    }

    fun checkPreEntryGuards(
        symbol: String,
        side: PositionSide,
        fundingRate: Double?,
        spreadPct: Double?,
        flow: OrderflowSnapshot?,
        signalFrame: List<AnalyzedCandle>,
        btcTrend: List<TrendCandle>?,
        nowMs: Long,
        cfg: BotConfig,
        nextFundingTimeMs: Long? = null
    ): String? {
        val avgQuoteVol = if (cfg.antiCrowdMode) avgBarQuoteVolume(signalFrame) else null
        return checkMacroEventBlackout(nowMs, cfg)
            ?: checkTelemetryGuard(side, fundingRate, spreadPct, cfg)
            ?: checkOrderflowGuard(side, flow, cfg, avgQuoteVol)
            ?: checkFundingWindowGuard(side, fundingRate, nowMs, cfg, nextFundingTimeMs)
            ?: checkRelativeStrengthGuard(symbol, side, signalFrame, btcTrend, cfg)
    }

    /**
     * Tracks positive percentage excursions from entry:
     * mfePct >= 0 (max favorable move %), maePct >= 0 (max adverse move magnitude %).
     */
    fun updateMfeMae(
        plan: ExitPlan,
        side: PositionSide,
        entry: BigDecimal,
        mark: BigDecimal
    ): ExitPlan {
        if (entry <= BigDecimal.ZERO || mark <= BigDecimal.ZERO) return plan
        val dir = if (side == PositionSide.LONG) 1.0 else -1.0
        val retPct = (mark.toDouble() / entry.toDouble() - 1.0) * dir * 100.0
        val nextMfe = maxOf(plan.mfePct, retPct.coerceAtLeast(0.0))
        val nextMae = maxOf(plan.maePct, (-retPct).coerceAtLeast(0.0))
        return if (nextMfe != plan.mfePct || nextMae != plan.maePct) {
            plan.copy(mfePct = nextMfe, maePct = nextMae)
        } else plan
    }

    fun applyRunnerPlan(plan: ExitPlan, adx: Double?, cfg: BotConfig): ExitPlan {
        if (!cfg.runnerModeEnabled || adx == null || adx.isNaN() || adx < RUNNER_ADX_THRESHOLD || plan.slPct <= 0.0) {
            return plan
        }
        val rtCost = SizingUtils.effectiveRoundTripCost(cfg).toDouble()
        val runnerTp = plan.slPct * RUNNER_MIN_RR + (RUNNER_MIN_RR + 1.0) * rtCost
        return if (runnerTp > plan.tpPct) plan.copy(tpPct = runnerTp) else plan
    }

    fun partialTpQty(qty: BigDecimal, stepSize: BigDecimal, cfg: BotConfig): BigDecimal {
        val ratio = if (cfg.runnerModeEnabled) BigDecimal("0.35") else BigDecimal("0.50")
        return DecimalMath.roundStep(qty.multiply(ratio), stepSize, RoundingMode.DOWN)
    }

    fun partialTpPctLabel(cfg: BotConfig): String = if (cfg.runnerModeEnabled) "35%" else "50%"

    fun computeEffectiveOpenRisk(slots: Collection<PositionSlot>, cfg: BotConfig): BigDecimal =
        slots.fold(BigDecimal.ZERO) { acc, slot ->
            if (cfg.freeRollRiskEnabled && slot.plan.breakevenMoved) acc else acc + slot.riskUsdt
        }

    fun applyEvBoost(mult: BigDecimal, stratWeight: Double, cfg: BotConfig): BigDecimal {
        if (!cfg.freeRollRiskEnabled || stratWeight < 1.15) return mult
        val boost = BigDecimal.valueOf(stratWeight.coerceIn(1.0, 1.25))
        return mult.multiply(boost).coerceIn(BigDecimal("0.25"), BigDecimal("1.45"))
    }

    private fun pct4(v: Double): String = String.format(Locale.US, "%.4f%%", v * 100.0)
    private fun pct2(v: Double): String = String.format(Locale.US, "%+.2f%%", v * 100.0)
    private fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)
    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
}

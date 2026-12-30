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
            val short5mThresh = if (avgBarQuoteVolUsd != null && avgBarQuoteVolUsd > 0.0) {
                maxOf(150_000.0, avgBarQuoteVolUsd * 0.04)
            } else 250_000.0
            val long5mThresh = if (avgBarQuoteVolUsd != null && avgBarQuoteVolUsd > 0.0) {
                maxOf(220_000.0, avgBarQuoteVolUsd * 0.06)
            } else 350_000.0
            val oiChgNow = flow.oiChangePct ?: 0.0
            val takerNow = flow.takerBuySellRatio ?: 1.0
            if (side == PositionSide.LONG && flow.liqLongUsd5m >= long5mThresh && oiChgNow > 2.0 && takerNow < 0.90) {
                return "thanh lý LONG 5m chưa cạn (5m=${fmt1(flow.liqLongUsd5m / 1000.0)}k$, OI=+${fmt1(oiChgNow)}%)"
            }
            if (side == PositionSide.SHORT && flow.liqShortUsd5m >= short5mThresh && oiChgNow > 2.0 && takerNow > 1.10) {
                return "short squeeze 5m còn tăng (5m=${fmt1(flow.liqShortUsd5m / 1000.0)}k$, OI=+${fmt1(oiChgNow)}%)"
            }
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

    /**
     * L1 Order Book Imbalance anti-adverse-selection guard:
     * Rejects LONG when ask book depth overwhelms bids (OBI < -0.55) and SHORT when bid book
     * depth overwhelms asks (OBI > +0.55) to avoid stepping in front of toxic walls/sweeps.
     */
    fun checkObiGuard(
        side: PositionSide,
        flow: OrderflowSnapshot?,
        cfg: BotConfig
    ): String? {
        if (!cfg.obiFilterEnabled || flow == null) return null
        val obi = flow.orderBookImbalance ?: return null
        return when {
            side == PositionSide.LONG && obi < -0.55 ->
                "sổ lệnh L1 nghiêng bán gắt (OBI=${fmt2(obi)} < -0.55)"
            side == PositionSide.SHORT && obi > 0.55 ->
                "sổ lệnh L1 nghiêng mua gắt (OBI=+${fmt2(obi)} > +0.55)"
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
        val flush1m = if (side == PositionSide.LONG) flow.liqLongUsd1m else flow.liqShortUsd1m
        val flush5m = if (side == PositionSide.LONG) flow.liqLongUsd5m else flow.liqShortUsd5m
        val confirmed = if (cfg.antiCrowdMode) {
            val sustained = flush5m >= flush1m * 1.2 && flush5m >= flushThreshold * 1.5
            val oiExhausted = (flow.oiChangePct ?: 0.0) <= 0.5
            flush1m >= flushThreshold && (sustained || oiExhausted)
        } else {
            flush1m >= flushThreshold
        }
        return if (confirmed) BigDecimal("1.12") else BigDecimal.ONE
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
        return checkWhipsawGuard(signalFrame, cfg)
    }

    /**
     * Hard structural guard only: rejects EMA overstretch (>1.8 ATR) and dual-wick/Bart whipsaw,
     * delegating 30-bar swing room & TP pull-in to probabilistic ConvictionScorer.
     */
    fun checkAntiCrowdHardStructureGuard(
        signalFrame: List<AnalyzedCandle>,
        cfg: BotConfig
    ): String? {
        if (!cfg.antiCrowdMode || signalFrame.size < 12) return null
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
        return checkWhipsawGuard(signalFrame, cfg)
    }

    /**
     * Detects two-sided liquidity whipsaw / Bart chop:
     * 1) >= 3 of the last 5 bars exhibit dual long wicks (>= 30% range each)
     * 2) Last 2 bars swept BOTH the prior 10-bar high and low and closed back inside.
     */
    fun checkWhipsawGuard(signalFrame: List<AnalyzedCandle>, cfg: BotConfig): String? {
        if (!cfg.antiCrowdMode || signalFrame.size < 6) return null
        val tail5 = signalFrame.takeLast(5)
        var dualWickBars = 0
        for (ac in tail5) {
            val c = ac.candle
            val range = c.high - c.low
            val atr = ac.atr ?: (c.close * 0.004)
            if (range <= 0.0 || range < atr * 0.35) continue
            val upperWick = c.high - maxOf(c.open, c.close)
            val lowerWick = minOf(c.open, c.close) - c.low
            if (upperWick / range >= 0.30 && lowerWick / range >= 0.30) {
                dualWickBars++
            }
        }
        if (dualWickBars >= 3) {
            return "phát hiện nến quét 2 đầu (whipsaw $dualWickBars/5 nến) -> tạm tránh cặp"
        }
        if (signalFrame.size >= 13) {
            val prior10 = signalFrame.subList(signalFrame.size - 12, signalFrame.size - 2)
            val priorHigh = prior10.maxOf { it.candle.high }
            val priorLow = prior10.minOf { it.candle.low }
            val last2 = signalFrame.takeLast(2)
            val sweptHigh = last2.any { it.candle.high > priorHigh }
            val sweptLow = last2.any { it.candle.low < priorLow }
            val lastClose = last2.last().candle.close
            if (sweptHigh && sweptLow && lastClose in priorLow..priorHigh) {
                return "phát hiện quét thanh khoản 2 đầu (Bart trap) -> tạm tránh cặp"
            }
        }
        return null
    }

    /**
     * Institutional footprint filter using Binance public Futures telemetry:
     * - Live flow available: requires aligned non-crowded topTraderLongRatio, rising OI (>= 0.8%),
     *   and aligned takerBuySellRatio.
     * - No live flow (e.g. historical backtest): falls back to volume surge (>= 1.20x 20-bar avg)
     *   and candle close conviction (closeLocationRatio >= 0.58 LONG / <= 0.42 SHORT).
     */
    fun checkSmartMoneyGuard(
        side: PositionSide,
        flow: OrderflowSnapshot?,
        signalFrame: List<AnalyzedCandle>,
        cfg: BotConfig
    ): String? {
        if (!cfg.smartMoneyMode) return null
        val hasLiveFlow = flow != null && (
            flow.topTraderLongRatio != null ||
                flow.oiChangePct != null ||
                flow.takerBuySellRatio != null
            )
        if (hasLiveFlow && flow != null) {
            flow.topTraderLongRatio?.let { top ->
                if (side == PositionSide.LONG) {
                    if (top < 0.54) return "dòng tiền lớn chưa đồng thuận LONG (topTrader ${fmt2(top)} < 0.54)"
                    if (top > 0.68) return "top trader quá đông LONG (${fmt2(top)} > 0.68) -> tránh bẫy thanh khoản"
                } else {
                    if (top > 0.46) return "dòng tiền lớn chưa đồng thuận SHORT (topTrader ${fmt2(top)} > 0.46)"
                    if (top < 0.32) return "top trader quá đông SHORT (${fmt2(top)} < 0.32) -> tránh bẫy short squeeze"
                }
            }
            flow.oiChangePct?.let { oi ->
                if (oi < 0.8) return "OI tăng yếu (${fmt2(oi)}% < 0.80%) -> thiếu xác nhận dòng tiền mới"
            }
            flow.takerBuySellRatio?.let { taker ->
                if (side == PositionSide.LONG && taker < 1.03) {
                    return "lực mua chủ động yếu (taker ${fmt2(taker)} < 1.03)"
                }
                if (side == PositionSide.SHORT && taker > 0.97) {
                    return "lực bán chủ động yếu (taker ${fmt2(taker)} > 0.97)"
                }
            }
            return null
        }

        // Fallback when live orderflow is unavailable (historical backtest)
        if (signalFrame.size < 21) return null
        val last = signalFrame.last().candle
        val prev20 = signalFrame.subList(signalFrame.size - 21, signalFrame.size - 1)
        val avgVol = prev20.map { it.candle.volume }.average()
        if (avgVol > 0.0 && last.volume < avgVol * 1.20) {
            return "volume nến chưa đạt ngưỡng dòng tiền (${fmt2(last.volume / avgVol)}x < 1.20x)"
        }
        val range = last.high - last.low
        if (range > 0.0) {
            val closeLoc = (last.close - last.low) / range
            if (side == PositionSide.LONG && closeLoc < 0.58) {
                return "đóng nến thiếu lực mua (${fmt2(closeLoc)} < 0.58)"
            }
            if (side == PositionSide.SHORT && closeLoc > 0.42) {
                return "đóng nến thiếu lực bán (${fmt2(closeLoc)} > 0.42)"
            }
        }
        return null
    }

    /**
     * BTC Beta leader-follower guard:
     * 1) Requires clear BTC trend alignment with trade side.
     * 2) For altcoins, requires beta >= 1.15 and relative strength keeping pace with BTC.
     */
    fun checkBtcBetaGuard(
        symbol: String,
        side: PositionSide,
        signalFrame: List<AnalyzedCandle>,
        btcTrend: List<TrendCandle>?,
        betaVsBtc: Double,
        cfg: BotConfig
    ): String? {
        if (!cfg.btcBetaMode) return null
        if (btcTrend == null || btcTrend.size < 2) {
            return "thiếu dữ liệu xu hướng BTC cho chế độ BTC Beta"
        }
        val btcLast = btcTrend.last()
        val btcEma = btcLast.trendEma
        if (btcEma == null || btcLast.candle.close <= 0.0) {
            return "xu hướng BTC chưa rõ ràng"
        }
        val btcSide = if (btcLast.candle.close > btcEma) PositionSide.LONG else PositionSide.SHORT
        val btcSlope = btcLast.slope
        val clearSlope = btcSlope == null || (
            kotlin.math.abs(btcSlope) / btcLast.candle.close >= 0.00002 &&
                (btcSlope > 0.0) == (btcSide == PositionSide.LONG)
            )
        if (!clearSlope) return "BTC đang đi ngang (slope yếu) -> chờ BTC rõ sóng"
        if (side != btcSide) return "ngược xu hướng BTC (${btcSide.id}) trong chế độ BTC Beta"
        if (symbol.equals("BTCUSDT", ignoreCase = true)) return null

        if (betaVsBtc.isNaN() || betaVsBtc < 1.15) {
            return "beta so với BTC thấp (${fmt2(betaVsBtc)} < 1.15)"
        }
        if (signalFrame.size >= 2) {
            val btcPrevCandle = btcTrend[btcTrend.size - 2].candle
            val btcStart = btcPrevCandle.close
            val btcRet = if (btcStart > 0.0) (btcLast.candle.close - btcStart) / btcStart else 0.0
            val altStart = signalFrame.firstOrNull { it.candle.closeTimeMs >= btcPrevCandle.closeTimeMs }?.candle?.close
                ?: signalFrame.takeLast(minOf(9, signalFrame.size)).first().candle.close
            val altEnd = signalFrame.last().candle.close
            val altRet = if (altStart > 0.0) (altEnd - altStart) / altStart else 0.0
            if (side == PositionSide.LONG && btcRet > 0.002 && altRet < btcRet * 0.90) {
                return "alt tăng chậm hơn BTC (${pct2(altRet)} vs BTC ${pct2(btcRet)})"
            }
            if (side == PositionSide.SHORT && btcRet < -0.002 && altRet > btcRet * 0.90) {
                return "alt giảm yếu hơn BTC (${pct2(altRet)} vs BTC ${pct2(btcRet)})"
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
            ?: checkObiGuard(side, flow, cfg)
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

    fun applyRunnerPlan(
        plan: ExitPlan,
        adx: Double?,
        cfg: BotConfig,
        strategy: StrategyId? = null
    ): ExitPlan {
        if (!cfg.runnerModeEnabled || adx == null || adx.isNaN() || adx < RUNNER_ADX_THRESHOLD || plan.slPct <= 0.0) {
            return plan
        }
        val rtCost = SizingUtils.effectiveRoundTripCost(cfg, strategy).toDouble()
        val runnerTp = plan.slPct * RUNNER_MIN_RR + (RUNNER_MIN_RR + 1.0) * rtCost
        return if (runnerTp > plan.tpPct) plan.copy(tpPct = runnerTp) else plan
    }

    fun partialTpQty(qty: BigDecimal, stepSize: BigDecimal, cfg: BotConfig): BigDecimal {
        val ratio = if (cfg.runnerModeEnabled) BigDecimal("0.35") else BigDecimal("0.50")
        return DecimalMath.roundStep(qty.multiply(ratio), stepSize, RoundingMode.DOWN)
    }

    fun partialTpPctLabel(cfg: BotConfig): String = if (cfg.runnerModeEnabled) "35%" else "50%"

    fun isStopProtectingEntry(slot: PositionSlot): Boolean {
        val sp = slot.stopPrice ?: return false
        if (sp <= BigDecimal.ZERO || slot.entryPrice <= BigDecimal.ZERO) return false
        return if (slot.side == PositionSide.LONG) sp >= slot.entryPrice else sp <= slot.entryPrice
    }

    fun computeEffectiveOpenRisk(slots: Collection<PositionSlot>, cfg: BotConfig): BigDecimal =
        slots.fold(BigDecimal.ZERO) { acc, slot ->
            val confirmedFreeRoll = (slot.plan.breakevenConfirmed && isStopProtectingEntry(slot)) ||
                (slot.stopPrice == null && slot.plan.breakevenMoved)
            if (cfg.freeRollRiskEnabled && confirmedFreeRoll) acc else acc + slot.riskUsdt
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

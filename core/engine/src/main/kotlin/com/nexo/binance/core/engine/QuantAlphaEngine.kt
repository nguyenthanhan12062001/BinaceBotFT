package com.nexo.binance.core.engine

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.OrderflowSnapshot
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.StrategyExitGroup
import com.nexo.binance.core.model.StrategyId
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * UTC session classification for Layer 1 of QUANT_ALPHA (Session Playbook).
 */
enum class MarketSession(val labelVi: String) {
    ASIA_RANGE("Phiên Á (Sideway)"),
    LONDON_OPEN("Phiên Âu (Sweep)"),
    NY_TREND("Phiên Mỹ (Trend)"),
    FUNDING_WINDOW("Trước Funding 30p"),
    OFF_HOURS("Cuối ngày UTC")
}

data class CrowdPainSignal(
    val side: PositionSide,
    val owner: StrategyId,
    val reason: String
)

/**
 * Decayed expectancy Bandit tracker per (Regime x Strategy).
 * Exploits positive-expectancy pairs while keeping a 15% exploration floor so
 * strategies recover when market structure rotates.
 */
class BanditStrategyTracker(
    private val decay: Double = 0.92,
    private val exploreFloor: Double = 0.35
) {
    private data class Bucket(var sumR: Double = 0.0, var count: Double = 0.0)

    private val buckets = ConcurrentHashMap<String, Bucket>()

    private fun key(regime: String, strategy: StrategyId): String =
        "${regime.trim().uppercase().ifBlank { "GLOBAL" }}:${strategy.id}"

    fun recordOutcome(regime: String, strategy: StrategyId, rMultiple: Double) {
        val clampedR = rMultiple.coerceIn(-3.0, 5.0)
        val k = key(regime, strategy)
        buckets.compute(k) { _, existing ->
            val b = existing ?: Bucket()
            b.sumR = b.sumR * decay + clampedR
            b.count = b.count * decay + 1.0
            b
        }
    }

    fun weightFor(regime: String, strategy: StrategyId, enabled: Boolean): Double {
        if (!enabled) return 1.0
        val b = buckets[key(regime, strategy)] ?: return 1.0
        if (b.count < 2.0) return 1.0
        val expR = b.sumR / b.count
        val exploitWeight = (1.0 + expR * 0.45).coerceIn(0.40, 1.45)
        // 85% exploit + 15% explore baseline, clamped with exploration floor.
        return maxOf(exploreFloor, exploitWeight * 0.85 + 1.0 * 0.15)
    }

    fun snapshotExpectancy(): Map<String, Double> =
        buckets.mapValues { (_, b) -> if (b.count > 0.0) b.sumR / b.count else 0.0 }

    fun reset() {
        buckets.clear()
    }
}

/**
 * Unified 3-layer Adaptive Alpha engine behind the opt-in QUANT_ALPHA preset:
 * - Layer 1: UTC Session Playbook + pre-funding bias penalty.
 * - Layer 2: Active orderflow Squeeze Trap & Post-Flush Snapback signals + Bandit weights.
 * - Layer 3: Probe entry sizing, Early Thesis Decay, and Free-Roll Pyramiding.
 */
object QuantAlphaEngine {

    val globalBandit = BanditStrategyTracker()

    fun detectSession(nowMs: Long): MarketSession {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = nowMs }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        // 30 minutes prior to 00:00, 08:00, 16:00 UTC funding settlements.
        val isPreFunding = (hour == 23 || hour == 7 || hour == 15) && minute >= 30
        if (isPreFunding) return MarketSession.FUNDING_WINDOW
        return when (hour) {
            in 0..6 -> MarketSession.ASIA_RANGE
            in 7..12 -> MarketSession.LONDON_OPEN
            in 13..19 -> MarketSession.NY_TREND
            else -> MarketSession.OFF_HOURS
        }
    }

    fun sessionWeightMultiplier(
        session: MarketSession,
        strategy: StrategyId,
        side: PositionSide? = null,
        fundingRate: Double? = null,
        cfg: BotConfig
    ): Double {
        if (!cfg.sessionPlaybookEnabled) return 1.0
        return when (session) {
            MarketSession.ASIA_RANGE -> when (strategy) {
                StrategyId.MEAN_REVERSION, StrategyId.VWAP_REVERSION, StrategyId.LIQUIDITY_SWEEP, StrategyId.PAIR_SPREAD -> 1.25
                StrategyId.SESSION_ORB -> 0.90
                StrategyId.TREND, StrategyId.MOMENTUM -> 0.75
                else -> 1.0
            }
            MarketSession.LONDON_OPEN -> when (strategy) {
                StrategyId.SESSION_ORB -> 1.30
                StrategyId.LIQUIDITY_SWEEP, StrategyId.SQUEEZE -> 1.25
                StrategyId.MEAN_REVERSION -> 0.80
                else -> 1.0
            }
            MarketSession.NY_TREND -> when (strategy) {
                StrategyId.TREND, StrategyId.MOMENTUM, StrategyId.SQUEEZE, StrategyId.VOLATILITY_SPIKE -> 1.30
                StrategyId.SESSION_ORB -> 1.20
                StrategyId.MEAN_REVERSION, StrategyId.VWAP_REVERSION, StrategyId.PAIR_SPREAD -> 0.75
                else -> 1.0
            }
            MarketSession.FUNDING_WINDOW -> {
                if (fundingRate != null && side != null && abs(fundingRate) >= 0.0003) {
                    val chasingCrowd = (fundingRate > 0.0 && side == PositionSide.LONG) ||
                        (fundingRate < 0.0 && side == PositionSide.SHORT)
                    if (chasingCrowd) 0.40 else 1.25
                } else {
                    if (strategy.exitGroup == StrategyExitGroup.MEAN_REVERSION) 1.15 else 0.85
                }
            }
            MarketSession.OFF_HOURS -> if (strategy == StrategyId.PAIR_SPREAD) 1.10 else 1.0
        }
    }

    /**
     * Active Squeeze Trap signal: breakout attempt fails with rejection wick while OI expands,
     * top traders are crowded on the trapped side, 7d funding is tilted, and taker flow flips.
     */
    fun detectSqueezeTrap(
        signalFrame: List<AnalyzedCandle>,
        flow: OrderflowSnapshot?,
        cfg: BotConfig
    ): CrowdPainSignal? {
        if (!cfg.crowdPainSignalsEnabled || flow == null || signalFrame.size < 22) return null
        val cur = signalFrame.last().candle
        val prior = signalFrame.subList(signalFrame.size - 21, signalFrame.size - 1)
        val high20 = prior.maxOf { it.candle.high }
        val low20 = prior.minOf { it.candle.low }
        val range = (cur.high - cur.low).coerceAtLeast(1e-12)
        val closeLoc = ((cur.close - cur.low) / range).coerceIn(0.0, 1.0)
        val upperWick = cur.high - maxOf(cur.open, cur.close)
        val lowerWick = minOf(cur.open, cur.close) - cur.low
        val body = abs(cur.close - cur.open)

        val oi = flow.oiChangePct ?: return null
        val topLong = flow.topTraderLongRatio ?: return null
        val taker = flow.takerBuySellRatio ?: return null
        val fund7d = flow.fundingAvg7d ?: 0.0

        val bearTrap = cur.high > high20 &&
            cur.close < high20 &&
            (upperWick >= body * 0.60 || closeLoc <= 0.45) &&
            oi > 3.0 && topLong > 0.65 && fund7d > 0.0 && taker < 0.90
        if (bearTrap) {
            return CrowdPainSignal(
                side = PositionSide.SHORT,
                owner = StrategyId.LIQUIDITY_SWEEP,
                reason = "SqueezeTrap SHORT (OI +${"%.1f".format(oi)}%, TopL=${"%.2f".format(topLong)}, Taker=${"%.2f".format(taker)})"
            )
        }

        val bullTrap = cur.low < low20 &&
            cur.close > low20 &&
            (lowerWick >= body * 0.60 || closeLoc >= 0.55) &&
            oi > 3.0 && topLong < 0.35 && fund7d < 0.0 && taker > 1.10
        if (bullTrap) {
            return CrowdPainSignal(
                side = PositionSide.LONG,
                owner = StrategyId.LIQUIDITY_SWEEP,
                reason = "SqueezeTrap LONG (OI +${"%.1f".format(oi)}%, TopL=${"%.2f".format(topLong)}, Taker=${"%.2f".format(taker)})"
            )
        }
        return null
    }

    /**
     * Post-Flush Snapback signal: liquidation cascade + OI drop (flush complete) near VWAP/BB extreme.
     */
    fun detectPostFlushSnapback(
        signalFrame: List<AnalyzedCandle>,
        flow: OrderflowSnapshot?,
        cfg: BotConfig
    ): CrowdPainSignal? {
        if (!cfg.crowdPainSignalsEnabled || flow == null || signalFrame.size < 15) return null
        val oi = flow.oiChangePct ?: return null
        if (oi >= 0.0) return null
        val cur = signalFrame.last()
        val c = cur.candle
        val range = (c.high - c.low).coerceAtLeast(1e-12)
        val closeLoc = ((c.close - c.low) / range).coerceIn(0.0, 1.0)
        val vwap = cur.vwap
        val bbLo = cur.bbLower
        val bbHi = cur.bbUpper

        val longFlush = flow.liqLongUsd1m >= 50_000.0 || flow.liqLongUsd5m >= 150_000.0
        val nearLow = (bbLo != null && c.low <= bbLo * 1.003) || (vwap != null && c.low < vwap * 0.996)
        if (longFlush && nearLow && closeLoc >= 0.45) {
            return CrowdPainSignal(
                side = PositionSide.LONG,
                owner = StrategyId.VWAP_REVERSION,
                reason = "PostFlush Snapback LONG (OI ${"%.1f".format(oi)}%, LiqL=${flow.liqLongUsd5m.toInt()})"
            )
        }

        val shortFlush = flow.liqShortUsd1m >= 50_000.0 || flow.liqShortUsd5m >= 150_000.0
        val nearHigh = (bbHi != null && c.high >= bbHi * 0.997) || (vwap != null && c.high > vwap * 1.004)
        if (shortFlush && nearHigh && closeLoc <= 0.55) {
            return CrowdPainSignal(
                side = PositionSide.SHORT,
                owner = StrategyId.VWAP_REVERSION,
                reason = "PostFlush Snapback SHORT (OI ${"%.1f".format(oi)}%, LiqS=${flow.liqShortUsd5m.toInt()})"
            )
        }
        return null
    }

    /**
     * Layer 2 BTC Lead-Lag catch-up signal for high-beta altcoins (beta >= 1.30).
     * Guards against false-lag by requiring aligned timestamps, a clean BTC impulse
     * without rejection wick, non-decoupled alt price action, volume >= 0.85x avg,
     * and non-opposing taker orderflow.
     */
    fun detectBtcLeadLag(
        symbol: String,
        signalFrame: List<AnalyzedCandle>,
        btcSignalFrame: List<AnalyzedCandle>?,
        betaVsBtc: Double,
        flow: OrderflowSnapshot?,
        cfg: BotConfig
    ): CrowdPainSignal? {
        if (!cfg.btcLeadLagEnabled) return null
        if (symbol.equals("BTCUSDT", ignoreCase = true)) return null
        if (betaVsBtc.isNaN() || betaVsBtc < 1.30) return null
        if (btcSignalFrame == null || signalFrame.size < 5 || btcSignalFrame.size < 5) return null

        val btcByTs = btcSignalFrame.takeLast(12).associateBy { it.candle.openTimeMs }
        val altTail = signalFrame.takeLast(6)
        val altCur = altTail.last()
        val btcCur = btcByTs[altCur.candle.openTimeMs] ?: return null
        val altPrev = altTail.getOrNull(altTail.size - 4) ?: return null
        val btcPrev = btcByTs[altPrev.candle.openTimeMs] ?: return null
        if (btcPrev.candle.close <= 0.0 || altPrev.candle.close <= 0.0) return null

        val btcRet = (btcCur.candle.close / btcPrev.candle.close) - 1.0
        val minImpulse = maxOf(0.008, (btcCur.atrPct ?: 0.004) * 1.5)
        if (abs(btcRet) < minImpulse) return null

        val btcSide = if (btcRet > 0.0) PositionSide.LONG else PositionSide.SHORT
        val dir = if (btcSide == PositionSide.LONG) 1.0 else -1.0

        // Reject BTC fakeout impulses with heavy opposing wick rejection.
        val btcRange = (btcCur.candle.high - btcCur.candle.low).coerceAtLeast(1e-12)
        val btcCloseLoc = ((btcCur.candle.close - btcCur.candle.low) / btcRange).coerceIn(0.0, 1.0)
        if (btcSide == PositionSide.LONG && btcCloseLoc < 0.45) return null
        if (btcSide == PositionSide.SHORT && btcCloseLoc > 0.55) return null

        val altRet = (altCur.candle.close / altPrev.candle.close) - 1.0
        val expectedAltDir = (btcRet * betaVsBtc) * dir
        val actualAltDir = altRet * dir
        // False-lag guard: reject altcoins already dumping/pumping strongly against BTC.
        if (actualAltDir < -0.003) return null
        // Must still be lagging (< 45% of beta-expected move) with >= 0.60% catch-up gap.
        if (actualAltDir > expectedAltDir * 0.45) return null
        val lagGap = expectedAltDir - actualAltDir
        if (lagGap < 0.006) return null

        // Require participation volume and non-opposing taker flow.
        val volAvg = altCur.volumeAvg
        if (volAvg != null && volAvg > 0.0 && altCur.candle.volume < volAvg * 0.85) return null
        val taker = flow?.takerBuySellRatio
        if (taker != null) {
            if (btcSide == PositionSide.LONG && taker < 0.95) return null
            if (btcSide == PositionSide.SHORT && taker > 1.05) return null
        }

        return CrowdPainSignal(
            side = btcSide,
            owner = StrategyId.MOMENTUM,
            reason = "BTC Lead-Lag ${btcSide.id} (β=${"%.2f".format(betaVsBtc)}, BTC=${"%.2f".format(btcRet * 100)}%, Alt=${"%.2f".format(altRet * 100)}%, Gap=${"%.2f".format(lagGap * 100)}%)"
        )
    }

    /**
     * Layer 3 Early Thesis Decay: cut stale trend/breakout trades after 6 bars only when
     * already drifting negative (curR < -0.10) with both weak volume and weak ADX.
     */
    fun shouldDecayEarly(
        slot: PositionSlot,
        currentMark: BigDecimal,
        lastCandle: AnalyzedCandle?,
        cfg: BotConfig,
        nowMs: Long
    ): Boolean {
        if (!cfg.earlyThesisDecayEnabled) return false
        if (slot.strategy == StrategyId.EXTERNAL) return false
        val isDecayEligible = slot.strategy.exitGroup == StrategyExitGroup.TREND_FOLLOWING
        if (!isDecayEligible) return false
        if (slot.entryPrice <= BigDecimal.ZERO || slot.plan.slPct <= 0.0) return false
        val minHeldMs = 6L * cfg.activeProfile.intervalMinutes * 60_000L
        if (nowMs - slot.openTimeMs < minHeldMs) return false
        val dir = if (slot.side == PositionSide.LONG) 1.0 else -1.0
        val ret = (currentMark.toDouble() / slot.entryPrice.toDouble() - 1.0) * dir
        val curR = ret / slot.plan.slPct
        if (curR >= -0.10) return false
        val weakVol = lastCandle?.let { ac ->
            val avg = ac.volumeAvg
            avg != null && avg > 0.0 && ac.candle.volume < avg * 0.80
        } ?: false
        val weakAdx = lastCandle?.adx?.let { it < 16.0 } ?: false
        return weakVol && weakAdx
    }

    fun probeEntryScale(cfg: BotConfig): Double = SmartScalpLadder.effectiveProbeScale(cfg)

    fun canPyramidAddOn(
        slot: PositionSlot,
        currentMark: BigDecimal,
        flow: OrderflowSnapshot?,
        cfg: BotConfig
    ): Boolean {
        if (!cfg.pyramidingEnabled) return false
        if (slot.strategy == StrategyId.EXTERNAL) return false
        if (slot.plan.pyramidCount >= 1) return false
        if (!slot.plan.breakevenConfirmed || !ProfitGuards.isStopProtectingEntry(slot)) return false
        if (slot.entryPrice <= BigDecimal.ZERO || slot.plan.slPct <= 0.0) return false
        val dir = if (slot.side == PositionSide.LONG) 1.0 else -1.0
        val curR = ((currentMark.toDouble() / slot.entryPrice.toDouble() - 1.0) * dir) / slot.plan.slPct
        if (curR < 0.80) return false
        val taker = flow?.takerBuySellRatio
        if (taker != null) {
            if (slot.side == PositionSide.LONG && taker < 0.85) return false
            if (slot.side == PositionSide.SHORT && taker > 1.15) return false
        }
        return true
    }

    fun computeAddOnQty(
        slot: PositionSlot,
        currentMark: BigDecimal,
        filter: ExchangeFilter
    ): BigDecimal? {
        if (currentMark <= BigDecimal.ZERO || slot.qty <= BigDecimal.ZERO) return null
        val addRaw = slot.qty.multiply(BigDecimal("0.50"))
        val addQty = DecimalMath.roundStep(addRaw, filter.stepSize, RoundingMode.DOWN)
        val minNotionalQty = DecimalMath.roundStep(
            filter.minNotional.divide(currentMark, 10, RoundingMode.UP),
            filter.stepSize,
            RoundingMode.UP
        )
        val floorQty = filter.minQty.max(minNotionalQty)
        return if (addQty >= floorQty && slot.qty + addQty <= filter.maxQty) addQty else null
    }
}

package com.nexo.binance.core.engine

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.ExitPlan
import com.nexo.binance.core.model.PositionSide
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.min
import kotlin.math.pow

class PortfolioRiskManager(
    private val maxOpenRiskPct: BigDecimal?,
    private val maxMarginPct: BigDecimal?,
    private val maxSameSidePositions: Int = 2,
    private val correlationPenalty: BigDecimal = BigDecimal("0.6")
) {
    fun riskMultiplier(sameSideCount: Int, adx: Double?): BigDecimal {
        var mult = BigDecimal.ONE
        if (adx != null && !adx.isNaN()) {
            if (adx >= 28.0) mult = mult.multiply(BigDecimal("1.15"))
            else if (adx < 18.0) mult = mult.multiply(BigDecimal("0.75"))
        }
        if (sameSideCount > 0) {
            val penalty = correlationPenalty.toDouble().pow(sameSideCount.toDouble())
            mult = mult.multiply(BigDecimal.valueOf(penalty))
        }
        return mult.coerceIn(BigDecimal("0.25"), BigDecimal("1.25"))
    }

    fun authorize(
        equity: BigDecimal,
        currentRisk: BigDecimal,
        proposedRisk: BigDecimal,
        currentMargin: BigDecimal,
        proposedMargin: BigDecimal,
        sameSideCount: Int
    ): Pair<Boolean, String> {
        if (equity <= BigDecimal.ZERO ||
            currentRisk < BigDecimal.ZERO ||
            proposedRisk < BigDecimal.ZERO ||
            currentMargin < BigDecimal.ZERO ||
            proposedMargin < BigDecimal.ZERO
        ) return false to "invalid_portfolio_values"

        if (maxOpenRiskPct == null) return false to "MAX_OPEN_RISK_PCT_not_configured"
        if (maxMarginPct == null) return false to "MAX_PORTFOLIO_MARGIN_PCT_not_configured"
        if (sameSideCount >= maxSameSidePositions) {
            return false to "correlated_same_side_limit (sameSide=$sameSideCount >= max=$maxSameSidePositions)"
        }
        val maxRiskLimit = equity * maxOpenRiskPct
        if (currentRisk + proposedRisk > maxRiskLimit) {
            return false to "portfolio_open_risk_limit (cur=${fmt(currentRisk)} + prop=${fmt(proposedRisk)} > limit=${fmt(maxRiskLimit)} USDT | eq=${fmt(equity)} | max=${pct(maxOpenRiskPct)})"
        }
        val maxMarginLimit = equity * maxMarginPct
        if (currentMargin + proposedMargin > maxMarginLimit) {
            return false to "portfolio_margin_limit (cur=${fmt(currentMargin)} + prop=${fmt(proposedMargin)} > limit=${fmt(maxMarginLimit)} USDT | eq=${fmt(equity)} | max=${pct(maxMarginPct)})"
        }
        return true to "OK"
    }

    private fun fmt(v: BigDecimal): String = v.setScale(2, RoundingMode.HALF_UP).toPlainString()
    private fun pct(v: BigDecimal): String = "${v.multiply(DecimalMath.HUNDRED).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()}%"
}

class AdaptiveCooldown(
    private val baseMinutes: Int,
    private val maxMinutes: Int
) {
    fun durationMinutes(consecutiveLosses: Int): Int {
        val losses = consecutiveLosses.coerceAtLeast(0)
        val exp = (losses - 3).coerceAtLeast(0)
        val mult = 1L shl min(exp, 16)
        return min(baseMinutes.toLong() * mult, maxMinutes.toLong()).toInt()
    }
}

object SizingUtils {
    fun effectiveFeeRate(config: BotConfig): BigDecimal =
        if (config.entryOrderType == com.nexo.binance.core.model.EntryOrderType.LIMIT_MAKER) config.makerFeeRate
        else config.feeRate

    fun effectiveExitFeeRate(config: BotConfig): BigDecimal =
        if (config.makerTpEnabled) config.makerFeeRate else config.feeRate

    /** Best-case round-trip cost when both entry and exit execute as expected (e.g., Maker TP). */
    fun winRoundTripCost(config: BotConfig): BigDecimal {
        val isMakerEntry = config.entryOrderType == com.nexo.binance.core.model.EntryOrderType.LIMIT_MAKER
        val entryCost = effectiveFeeRate(config) + if (isMakerEntry) BigDecimal.ZERO else config.slippageRate
        val exitCost = effectiveExitFeeRate(config) + if (config.makerTpEnabled) BigDecimal.ZERO else config.slippageRate
        return entryCost + exitCost
    }

    private val TAKER_FALLBACK_STRATEGIES = setOf(
        com.nexo.binance.core.model.StrategyId.MOMENTUM,
        com.nexo.binance.core.model.StrategyId.VOLATILITY_SPIKE,
        com.nexo.binance.core.model.StrategyId.SQUEEZE
    )

    /** Conservative loss-case round-trip cost: accounts for taker fallback on Momentum/breakout or timeout fallback. */
    fun lossRoundTripCost(config: BotConfig, strategy: com.nexo.binance.core.model.StrategyId? = null): BigDecimal {
        val likelyTakerEntry = config.entryOrderType != com.nexo.binance.core.model.EntryOrderType.LIMIT_MAKER ||
            config.marketFallbackOnTimeoutEnabled ||
            (strategy != null && strategy in TAKER_FALLBACK_STRATEGIES)
        val entryCost = if (likelyTakerEntry) config.feeRate + config.slippageRate else config.makerFeeRate
        val exitStopCost = config.feeRate + config.slippageRate
        return entryCost + exitStopCost
    }

    /** Uses lossRoundTripCost conservatively for risk sizing and breakeven buffer. */
    fun effectiveRoundTripCost(config: BotConfig, strategy: com.nexo.binance.core.model.StrategyId? = null): BigDecimal =
        lossRoundTripCost(config, strategy)

    private val MAKER_FRIENDLY_STRATEGIES = setOf(
        com.nexo.binance.core.model.StrategyId.MEAN_REVERSION,
        com.nexo.binance.core.model.StrategyId.VWAP_REVERSION,
        com.nexo.binance.core.model.StrategyId.LIQUIDITY_SWEEP,
        com.nexo.binance.core.model.StrategyId.PAIR_SPREAD
    )

    /** Expected round-trip cost used ONLY by worthTrading/minAtrForFee (keeps lossRoundTripCost for SL sizing). */
    fun expectedWorthCost(config: BotConfig, strategy: com.nexo.binance.core.model.StrategyId? = null): BigDecimal {
        val isMakerMeanRev = strategy in MAKER_FRIENDLY_STRATEGIES &&
            config.entryOrderType == com.nexo.binance.core.model.EntryOrderType.LIMIT_MAKER &&
            config.makerTpEnabled
        return if (isMakerMeanRev) {
            val makerEntry = config.makerFeeRate
            val makerTp = config.makerFeeRate
            val takerSl = config.feeRate + config.slippageRate
            makerEntry + (makerTp + takerSl).multiply(BigDecimal("0.5"))
        } else {
            lossRoundTripCost(config, strategy)
        }
    }

    /** Effective SL cap per timeframe so 1h/4h are not artificially choked to 1.2%–1.8%. */
    fun effectiveMaxSlPct(config: BotConfig): Double {
        val tfCap = config.activeProfile.maxSlPctCap
        val base = if (config.activeProfile.intervalMinutes >= 60) maxOf(config.maxSlPct, tfCap) else config.maxSlPct
        return if (config.dangerMarketMode) maxOf(base, 0.025) else base
    }

    /** Effective risk % after applying per-slot margin cap, leverage, and hard USDT cap (P3). */
    fun effectiveRiskAfterCapsPct(equity: BigDecimal, slPct: Double, config: BotConfig): Double {
        if (equity <= BigDecimal.ZERO || slPct <= 0.0) return 0.0
        val unitRisk = BigDecimal.valueOf(slPct) + lossRoundTripCost(config)
        val perSlotMarginCap = equity.multiply(config.maxMarginFraction.max(BigDecimal("0.01")))
            .let { if (config.hardMarginCapUsdt > BigDecimal.ZERO) it.min(config.hardMarginCapUsdt) else it }
        val maxNotionalByMargin = perSlotMarginCap.multiply(BigDecimal.valueOf(config.leverage.coerceAtLeast(1).toLong()))
        val maxRiskByMargin = maxNotionalByMargin.multiply(unitRisk).divide(equity, 8, RoundingMode.HALF_UP)
        return config.riskPerTrade.min(maxRiskByMargin).toDouble() * 100.0
    }

    fun buildExitPlan(
        atrPct: Double?,
        slAtr: Double,
        rr: Double,
        config: BotConfig,
        adx: Double? = null,
        strategy: com.nexo.binance.core.model.StrategyId? = null
    ): ExitPlan? {
        if (atrPct == null || atrPct.isNaN() || atrPct <= 0.0) return null
        val slCap = effectiveMaxSlPct(config)
        val rawSl = atrPct * slAtr * if (config.antiCrowdMode) 1.18 else 1.0
        if (config.skipIfSlExceedsCap && rawSl > slCap) return null
        val sl = rawSl.coerceIn(config.minSlPct, slCap)
        val effectiveRr = if (config.runnerModeEnabled && adx != null && !adx.isNaN() && adx >= 28.0) {
            maxOf(rr, 3.2)
        } else rr
        val roundTripCost = effectiveRoundTripCost(config, strategy).toDouble()
        val tp = sl * effectiveRr + (effectiveRr + 1.0) * roundTripCost
        return ExitPlan(slPct = sl, tpPct = tp, breakevenMoved = false)
    }

    /**
     * Dynamic Mean-Target Exit: for Mean-Reversion / VWAP-Reversion / Pair-Spread strategies,
     * pulls over-ambitious fixed-RR TP toward actual equilibrium (bbMid or VWAP) so winning
     * bounces realize profit at true mean rather than reversing before touching the opposite band.
     */
    fun applyMeanTargetAdjustment(
        side: PositionSide,
        entryPrice: Double,
        lastCandle: com.nexo.binance.core.model.AnalyzedCandle?,
        plan: ExitPlan,
        config: BotConfig,
        strategy: com.nexo.binance.core.model.StrategyId?
    ): ExitPlan {
        if (!config.meanTargetExitEnabled || entryPrice <= 0.0 || plan.slPct <= 0.0 || lastCandle == null) return plan
        if (strategy !in setOf(
                com.nexo.binance.core.model.StrategyId.MEAN_REVERSION,
                com.nexo.binance.core.model.StrategyId.VWAP_REVERSION,
                com.nexo.binance.core.model.StrategyId.PAIR_SPREAD
            )
        ) return plan
        val eqPrice = when (strategy) {
            com.nexo.binance.core.model.StrategyId.VWAP_REVERSION -> lastCandle.vwap ?: lastCandle.bbMid
            else -> lastCandle.bbMid ?: lastCandle.vwap
        } ?: return plan
        val distPct = if (side == PositionSide.LONG) (eqPrice - entryPrice) / entryPrice else (entryPrice - eqPrice) / entryPrice
        if (distPct <= 0.0 || distPct >= plan.tpPct) return plan
        val rtCost = expectedWorthCost(config, strategy).toDouble()
        val targetCandidate = distPct * 1.05
        if (targetCandidate / plan.slPct >= 1.25 && targetCandidate >= rtCost * 3.0) {
            return plan.copy(tpPct = targetCandidate)
        }
        return plan
    }

    /**
     * Nudges stop loss outward behind recent 3-bar structural wicks and away from crowded
     * psychological round numbers when antiCrowdMode is active. Never tightens SL.
     */
    fun applyAntiCrowdStopOffset(
        side: PositionSide,
        entryPrice: Double,
        plan: ExitPlan,
        recentCandles: List<com.nexo.binance.core.model.AnalyzedCandle>,
        config: BotConfig,
        strategy: com.nexo.binance.core.model.StrategyId? = null
    ): ExitPlan {
        if (!config.antiCrowdMode || entryPrice <= 0.0 || plan.slPct <= 0.0) return plan
        val maxSl = effectiveMaxSlPct(config)
        var rawSlPct = plan.slPct
        if (recentCandles.isNotEmpty()) {
            val tail = recentCandles.takeLast(3)
            val atr = tail.lastOrNull()?.atr ?: (entryPrice * (plan.slPct / 2.0))
            val wickAnchor = if (side == PositionSide.LONG) {
                tail.minOf { it.candle.low } - atr * 0.25
            } else {
                tail.maxOf { it.candle.high } + atr * 0.25
            }
            val wickSlPct = if (side == PositionSide.LONG) (entryPrice - wickAnchor) / entryPrice else (wickAnchor - entryPrice) / entryPrice
            if (wickSlPct > rawSlPct && wickSlPct <= maxSl) {
                rawSlPct = wickSlPct
            }
        }
        val stopPrice = if (side == PositionSide.LONG) entryPrice * (1.0 - rawSlPct) else entryPrice * (1.0 + rawSlPct)
        val psychStep = roundNumberStep(stopPrice)
        val nearestRound = kotlin.math.round(stopPrice / psychStep) * psychStep
        val distToRoundPct = kotlin.math.abs(stopPrice - nearestRound) / stopPrice
        if (distToRoundPct < 0.0015) {
            val nudgedSlPct = (rawSlPct + 0.0018).coerceAtMost(maxSl)
            if (nudgedSlPct > rawSlPct) rawSlPct = nudgedSlPct
        }
        if (rawSlPct <= plan.slPct + 1e-9) return plan
        val rr = if (plan.slPct > 0.0) plan.tpPct / plan.slPct else config.effectiveRr
        val effRr = minOf(rr, 2.2)
        val rtCost = effectiveRoundTripCost(config, strategy).toDouble()
        val nextTp = maxOf(plan.tpPct, rawSlPct * effRr + (effRr + 1.0) * rtCost)
        return plan.copy(slPct = rawSlPct, tpPct = nextTp)
    }

    private fun roundNumberStep(price: Double): Double = when {
        price >= 20_000.0 -> 1_000.0
        price >= 1_000.0 -> 100.0
        price >= 100.0 -> 10.0
        price >= 10.0 -> 1.0
        price >= 1.0 -> 0.1
        price >= 0.1 -> 0.01
        else -> 0.001
    }

    fun effectiveMaxCostR(config: BotConfig): Double {
        config.maxCostROverride?.let { return it.coerceIn(0.05, 0.80) }
        return if (config.dangerMarketMode) maxOf(config.activeProfile.maxCostR, 0.42) else config.activeProfile.maxCostR
    }

    fun minAtrForFee(config: BotConfig, strategy: com.nexo.binance.core.model.StrategyId? = null): Double {
        val slAtr = config.slAtrOverride ?: config.activeProfile.slAtr
        val rtCost = expectedWorthCost(config, strategy).toDouble()
        val maxCostR = effectiveMaxCostR(config).coerceAtLeast(0.05)
        return (rtCost / maxCostR) / slAtr.coerceAtLeast(0.5)
    }

    fun isPriorBbCompressed(signalFrame: List<com.nexo.binance.core.model.AnalyzedCandle>?): Boolean {
        if (signalFrame == null || signalFrame.size < 12) return false
        val start = kotlin.math.max(0, signalFrame.size - 21)
        val widths = signalFrame.subList(start, signalFrame.size - 1).mapNotNull { ac ->
            val mid = ac.bbMid ?: return@mapNotNull null
            val up = ac.bbUpper ?: return@mapNotNull null
            val lo = ac.bbLower ?: return@mapNotNull null
            if (mid > 0.0) (up - lo) / mid else null
        }
        if (widths.size < 10) return false
        val avg = widths.average()
        return avg > 0.0 && widths.min() <= avg * 0.85
    }

    fun worthTrading(
        plan: ExitPlan?,
        config: BotConfig,
        strategy: com.nexo.binance.core.model.StrategyId? = null,
        signalFrame: List<com.nexo.binance.core.model.AnalyzedCandle>? = null
    ): Boolean {
        if (plan == null || plan.slPct <= 0.0) return false
        val cost = expectedWorthCost(config, strategy).toDouble()
        val maxCostR = effectiveMaxCostR(config)
        val squeezeGrace = if (strategy == com.nexo.binance.core.model.StrategyId.SQUEEZE && isPriorBbCompressed(signalFrame)) 1.25 else 1.0
        return (cost / plan.slPct) <= maxCostR * squeezeGrace
    }

    fun effectiveBreakevenR(config: BotConfig, strategy: com.nexo.binance.core.model.StrategyId?): Double =
        when (strategy?.exitGroup) {
            com.nexo.binance.core.model.StrategyExitGroup.MEAN_REVERSION -> minOf(config.breakevenR, 0.95)
            com.nexo.binance.core.model.StrategyExitGroup.TREND_FOLLOWING -> maxOf(config.breakevenR, 1.35)
            null -> config.breakevenR
        }

    fun effectiveTrailingMult(
        config: BotConfig,
        adx: Double?,
        anchorR: Double?,
        strategy: com.nexo.binance.core.model.StrategyId? = null
    ): Double {
        val base = config.trailingAtrMult
        val groupScale = when (strategy?.exitGroup) {
            com.nexo.binance.core.model.StrategyExitGroup.MEAN_REVERSION -> 0.85
            com.nexo.binance.core.model.StrategyExitGroup.TREND_FOLLOWING ->
                if (config.runnerModeEnabled && adx != null && !adx.isNaN() && adx >= 28.0) 1.25 else 1.15
            null -> if (config.runnerModeEnabled && adx != null && !adx.isNaN() && adx >= 28.0) 1.25 else 1.0
        }
        val phaseScale = when {
            anchorR == null || anchorR < 2.0 -> 1.0
            anchorR >= 3.5 -> 0.55
            else -> 0.72
        }
        return (base * groupScale * phaseScale).coerceAtLeast(0.45)
    }

    fun reachedBreakeven(
        side: PositionSide,
        entry: BigDecimal,
        price: BigDecimal,
        plan: ExitPlan,
        breakevenR: Double = 1.25
    ): Boolean {
        if (entry <= BigDecimal.ZERO) return false
        val dir = if (side == PositionSide.LONG) 1.0 else -1.0
        return (price.toDouble() / entry.toDouble() - 1.0) * dir + 1e-12 >= plan.slPct * breakevenR.coerceAtLeast(0.5)
    }

    /**
     * Fee-and-cushion-aware breakeven check: avoids jumping SL to `entry + lossCost` when mark
     * has barely cleared fee cost (which leaves ~0.01% room on tight SL scalps and causes instant stop-outs).
     */
    fun reachedBreakevenSafe(
        side: PositionSide,
        entry: BigDecimal,
        price: BigDecimal,
        plan: ExitPlan,
        config: BotConfig,
        strategy: com.nexo.binance.core.model.StrategyId? = null
    ): Boolean {
        if (entry <= BigDecimal.ZERO || price <= BigDecimal.ZERO || plan.slPct <= 0.0) return false
        val effBeR = effectiveBreakevenR(config, strategy)
        val lossCost = lossRoundTripCost(config, strategy).toDouble()
        val minCushion = maxOf(0.0010, plan.slPct * 0.30)
        val requiredMove = maxOf(plan.slPct * effBeR.coerceAtLeast(0.5), lossCost + minCushion)
        val dir = if (side == PositionSide.LONG) 1.0 else -1.0
        return (price.toDouble() / entry.toDouble() - 1.0) * dir + 1e-12 >= requiredMove
    }

    fun reachedPartialTp(
        side: PositionSide,
        entry: BigDecimal,
        price: BigDecimal,
        plan: ExitPlan,
        config: BotConfig = BotConfig(),
        strategy: com.nexo.binance.core.model.StrategyId? = null
    ): Boolean {
        if (entry <= BigDecimal.ZERO) return false
        val baseR = if (config.runnerModeEnabled) 1.5 else config.partialTpR.coerceIn(0.6, 1.5)
        val rawRMult = when (strategy?.exitGroup) {
            com.nexo.binance.core.model.StrategyExitGroup.MEAN_REVERSION -> minOf(baseR, 1.20)
            else -> baseR
        }
        // Avoid triggering partial TP at/above full TP (e.g. Mean Reversion RR 1.5 in runner mode).
        val maxUsefulR = if (plan.slPct > 0.0) (plan.tpPct / plan.slPct) * 0.75 else rawRMult
        val rMult = minOf(rawRMult, maxOf(0.85, maxUsefulR))
        val dir = if (side == PositionSide.LONG) 1.0 else -1.0
        return (price.toDouble() / entry.toDouble() - 1.0) * dir + 1e-12 >= plan.slPct * rMult
    }

    fun computeTrailingStop(
        side: PositionSide,
        anchorPrice: Double,
        currentStop: BigDecimal?,
        atrPct: Double?,
        tickSize: BigDecimal,
        config: BotConfig,
        adx: Double? = null,
        entryPrice: BigDecimal? = null,
        slPct: Double = 0.0,
        strategy: com.nexo.binance.core.model.StrategyId? = null
    ): BigDecimal? {
        if (anchorPrice <= 0.0 || atrPct == null || atrPct <= 0.0) return null
        val anchorR = if (entryPrice != null && entryPrice > BigDecimal.ZERO && slPct > 0.0) {
            val dir = if (side == PositionSide.LONG) 1.0 else -1.0
            (((anchorPrice / entryPrice.toDouble()) - 1.0) * dir) / slPct
        } else null
        val atrMult = effectiveTrailingMult(config, adx, anchorR, strategy)
        val trailDist = (atrPct * atrMult).coerceIn(config.minSlPct, effectiveMaxSlPct(config))
        val raw = if (side == PositionSide.LONG) {
            BigDecimal.valueOf(anchorPrice * (1.0 - trailDist))
        } else {
            BigDecimal.valueOf(anchorPrice * (1.0 + trailDist))
        }
        val candidate = DecimalMath.roundStep(
            raw,
            tickSize,
            if (side == PositionSide.LONG) RoundingMode.DOWN else RoundingMode.UP
        )
        if (currentStop == null) return candidate
        return if (side == PositionSide.LONG) {
            if (candidate > currentStop) candidate else currentStop
        } else {
            if (candidate < currentStop) candidate else currentStop
        }
    }

    fun protectionLevels(
        side: PositionSide,
        entry: BigDecimal,
        tickSize: BigDecimal,
        plan: ExitPlan,
        config: BotConfig,
        strategy: com.nexo.binance.core.model.StrategyId? = null
    ): Pair<BigDecimal, BigDecimal> {
        val sl = if (plan.breakevenMoved) {
            lossRoundTripCost(config, strategy).negate()
        } else {
            BigDecimal.valueOf(plan.slPct)
        }
        val tp = BigDecimal.valueOf(plan.tpPct)
        val d = if (side == PositionSide.LONG) BigDecimal.ONE else BigDecimal.ONE.negate()
        val rawStop = entry.multiply(BigDecimal.ONE - sl.multiply(d))
        val rawTarget = entry.multiply(BigDecimal.ONE + tp.multiply(d))
        val stop = DecimalMath.roundStep(
            rawStop,
            tickSize,
            if (side == PositionSide.LONG) RoundingMode.DOWN else RoundingMode.UP
        )
        val target = DecimalMath.roundStep(
            rawTarget,
            tickSize,
            if (side == PositionSide.LONG) RoundingMode.UP else RoundingMode.DOWN
        )
        return stop to target
    }

    fun calcBaseQty(
        price: BigDecimal,
        filter: ExchangeFilter,
        equity: BigDecimal,
        slPct: Double,
        config: BotConfig,
        currentMargin: BigDecimal = BigDecimal.ZERO,
        strategy: com.nexo.binance.core.model.StrategyId? = null
    ): Result<BigDecimal> {
        val portfolioLimit = config.maxPortfolioMarginPct?.let { equity.multiply(it) }
            ?: return Result.failure(IllegalArgumentException("MAX_PORTFOLIO_MARGIN_PCT chưa cấu hình"))
        val perSlotLimit = equity.multiply(config.maxMarginFraction.max(BigDecimal("0.01")))
        val remainingPortfolio = (portfolioLimit - currentMargin).max(BigDecimal.ZERO)
        var marginCap = perSlotLimit.min(remainingPortfolio)
        if (config.hardMarginCapUsdt > BigDecimal.ZERO) {
            marginCap = marginCap.min(config.hardMarginCapUsdt)
        }
        if (marginCap <= BigDecimal.ZERO) {
            return Result.failure(
                IllegalArgumentException(
                    "Hết dư địa ký quỹ (cur=${currentMargin.setScale(2, RoundingMode.HALF_UP)} / limit=${portfolioLimit.setScale(2, RoundingMode.HALF_UP)} USDT, eq=${equity.setScale(2, RoundingMode.HALF_UP)})"
                )
            )
        }
        var notional = marginCap.multiply(BigDecimal.valueOf(config.leverage.toLong()))
        if (slPct > 0.0) {
            val cost = effectiveRoundTripCost(config, strategy)
            val riskBudget = equity.multiply(config.riskPerTrade)
            val riskNotional = riskBudget.divide(BigDecimal.valueOf(slPct) + cost, 10, RoundingMode.DOWN)
            notional = notional.min(riskNotional)
        }
        val qty = DecimalMath.roundStep(notional.divide(price, 10, RoundingMode.DOWN), filter.stepSize, RoundingMode.DOWN)
        val floorQty = filter.minQty.max(
            DecimalMath.roundStep(
                filter.minNotional.divide(price, 10, RoundingMode.UP),
                filter.stepSize,
                RoundingMode.UP
            )
        )
        if (qty < floorQty) {
            return Result.failure(
                IllegalArgumentException(
                    "qty=${DecimalMath.formatQty(qty)} < floorQty=${DecimalMath.formatQty(floorQty)} (notional=${notional.setScale(1, RoundingMode.HALF_UP)} < min=${filter.minNotional.setScale(1, RoundingMode.UP)} | marginCap=${marginCap.setScale(2, RoundingMode.HALF_UP)} | eq=${equity.setScale(2, RoundingMode.HALF_UP)} | risk=${config.riskPerTrade.multiply(DecimalMath.HUNDRED).stripTrailingZeros().toPlainString()}%)"
                )
            )
        }
        if (qty > filter.maxQty) {
            return Result.failure(IllegalArgumentException("Qty ${DecimalMath.formatQty(qty)} > maxQty ${DecimalMath.formatQty(filter.maxQty)}"))
        }
        return Result.success(qty)
    }

    fun clampQtyToHeadroom(
        desiredQty: BigDecimal,
        floorQty: BigDecimal,
        price: BigDecimal,
        slPct: Double,
        equity: BigDecimal,
        currentRisk: BigDecimal,
        currentMargin: BigDecimal,
        filter: ExchangeFilter,
        config: BotConfig,
        strategy: com.nexo.binance.core.model.StrategyId? = null
    ): BigDecimal? {
        if (price <= BigDecimal.ZERO) return null
        val maxMarginPct = config.maxPortfolioMarginPct ?: return null
        val maxOpenRiskPct = config.maxOpenRiskPct ?: return null
        val cost = effectiveRoundTripCost(config, strategy)
        val unitRisk = BigDecimal.valueOf(slPct) + cost

        val availMargin = (equity * maxMarginPct - currentMargin).max(BigDecimal.ZERO)
        val maxNotionalByMargin = availMargin * BigDecimal.valueOf(config.leverage.toLong())
        val maxQtyByMargin = maxNotionalByMargin.divide(price, 10, RoundingMode.DOWN)

        val availRisk = (equity * maxOpenRiskPct - currentRisk).max(BigDecimal.ZERO)
        val maxQtyByRisk = if (unitRisk > BigDecimal.ZERO) {
            availRisk.divide(price * unitRisk, 10, RoundingMode.DOWN)
        } else desiredQty

        val hardCap = desiredQty.min(maxQtyByMargin).min(maxQtyByRisk).min(filter.maxQty)
        val clamped = DecimalMath.roundStep(hardCap, filter.stepSize, RoundingMode.DOWN)
        return if (clamped >= floorQty) clamped else null
    }

    fun resolveCandleExit(
        side: PositionSide,
        open: Double,
        high: Double,
        low: Double,
        stop: Double,
        target: Double
    ): Pair<String, Double>? = if (side == PositionSide.LONG) {
        when {
            open <= stop -> "stop_loss" to open
            low <= stop -> "stop_loss" to stop
            high >= target -> "take_profit" to target
            else -> null
        }
    } else {
        when {
            open >= stop -> "stop_loss" to open
            high >= stop -> "stop_loss" to stop
            low <= target -> "take_profit" to target
            else -> null
        }
    }
}

object HedgeModeParams {
    fun entryParams(
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        clientOrderId: String
    ): Map<String, String> = mapOf(
        "symbol" to symbol,
        "side" to if (side == PositionSide.LONG) "BUY" else "SELL",
        "type" to "MARKET",
        "quantity" to DecimalMath.formatQty(qty),
        "positionSide" to side.id,
        "newClientOrderId" to clientOrderId
    )

    fun limitMakerEntryParams(
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        price: BigDecimal,
        clientOrderId: String
    ): Map<String, String> = mapOf(
        "symbol" to symbol,
        "side" to if (side == PositionSide.LONG) "BUY" else "SELL",
        "type" to "LIMIT",
        "timeInForce" to "GTX",
        "price" to DecimalMath.formatQty(price),
        "quantity" to DecimalMath.formatQty(qty),
        "positionSide" to side.id,
        "newClientOrderId" to clientOrderId
    )

    fun limitTpParams(
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        price: BigDecimal,
        clientOrderId: String
    ): Map<String, String> = mapOf(
        "symbol" to symbol,
        "side" to if (side == PositionSide.LONG) "SELL" else "BUY",
        "type" to "LIMIT",
        "timeInForce" to "GTC",
        "price" to DecimalMath.formatQty(price),
        "quantity" to DecimalMath.formatQty(qty),
        "positionSide" to side.id,
        "newClientOrderId" to clientOrderId
    )

    fun reduceParams(
        symbol: String,
        side: PositionSide,
        qty: BigDecimal,
        clientOrderId: String
    ): Map<String, String> = mapOf(
        "symbol" to symbol,
        "side" to if (side == PositionSide.LONG) "SELL" else "BUY",
        "type" to "MARKET",
        "quantity" to DecimalMath.formatQty(qty),
        "positionSide" to side.id,
        "newClientOrderId" to clientOrderId
    )

    fun protectionParams(
        symbol: String,
        side: PositionSide,
        orderType: String,
        triggerPrice: BigDecimal,
        clientAlgoId: String
    ): Map<String, String> {
        require(orderType == "STOP_MARKET" || orderType == "TAKE_PROFIT_MARKET") {
            "Unsupported protection order type: $orderType"
        }
        return mapOf(
            "algoType" to "CONDITIONAL",
            "symbol" to symbol,
            "side" to if (side == PositionSide.LONG) "SELL" else "BUY",
            "type" to orderType,
            "triggerPrice" to DecimalMath.formatQty(triggerPrice),
            "closePosition" to "true",
            "workingType" to "MARK_PRICE",
            "positionSide" to side.id,
            "clientAlgoId" to clientAlgoId
        )
    }

    /** Quantity-based conditional protection order avoids Binance -4130 duplicate closePosition=true rejection (P0-10). */
    fun qtyProtectionParams(
        symbol: String,
        side: PositionSide,
        orderType: String,
        triggerPrice: BigDecimal,
        qty: BigDecimal,
        clientAlgoId: String,
        hedgeMode: Boolean = true
    ): Map<String, String> {
        require(orderType == "STOP_MARKET" || orderType == "TAKE_PROFIT_MARKET") {
            "Unsupported protection order type: $orderType"
        }
        val base = linkedMapOf(
            "algoType" to "CONDITIONAL",
            "symbol" to symbol,
            "side" to if (side == PositionSide.LONG) "SELL" else "BUY",
            "type" to orderType,
            "triggerPrice" to DecimalMath.formatQty(triggerPrice),
            "quantity" to DecimalMath.formatQty(qty),
            "workingType" to "MARK_PRICE",
            "clientAlgoId" to clientAlgoId
        )
        if (hedgeMode) {
            base["positionSide"] = side.id
        } else {
            base["reduceOnly"] = "true"
        }
        return base
    }
}

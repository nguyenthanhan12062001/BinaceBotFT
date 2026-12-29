package com.nexo.binance.core.engine

import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.ExchangeFilter
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

/**
 * Bidirectional AI risk scaling ([0.40, 1.35]) enforcing per-slot margin cap,
 * PortfolioRiskManager limits, and BTC-beta weighted risk cap.
 * Extracted into its own file to keep TradingEngineSupport.kt concise.
 */
internal object AiEntrySizingHelper {

    fun applyAiRiskScaleV2(
        current: SizedEntryMetrics,
        aiScaleRaw: Double,
        strategy: StrategyId,
        symbol: String,
        side: PositionSide,
        openSlotsBeta: List<Triple<String, PositionSide, BigDecimal>>,
        betaBySymbol: Map<String, Double>,
        baseQty: BigDecimal,
        floorQty: BigDecimal,
        price: BigDecimal,
        slPct: Double,
        equity: BigDecimal,
        currentRisk: BigDecimal,
        currentMargin: BigDecimal,
        sameSideCount: Int,
        filter: ExchangeFilter,
        cfg: BotConfig,
        riskMgr: PortfolioRiskManager
    ): SizedEntryMetrics {
        val aiScale = aiScaleRaw.coerceIn(0.40, 1.35)
        if (abs(aiScale - 1.0) < 0.05) return current

        val candMult = current.mult
            .multiply(BigDecimal.valueOf(aiScale))
            .coerceIn(BigDecimal("0.25"), BigDecimal("1.50"))

        val candQty = DecimalMath.roundStep(baseQty.multiply(candMult), filter.stepSize, RoundingMode.DOWN)
        if (candQty < floorQty || candQty > filter.maxQty) return current

        val candNotional = candQty * price
        val candRisk = candNotional * (BigDecimal.valueOf(slPct) + SizingUtils.effectiveRoundTripCost(cfg, strategy))
        val leverage = BigDecimal.valueOf(cfg.leverage.coerceAtLeast(1).toLong())
        val candMargin = candNotional.divide(leverage, 8, RoundingMode.HALF_UP)

        val slotCap = equity.multiply(cfg.maxMarginFraction).let {
            if (cfg.hardMarginCapUsdt > BigDecimal.ZERO) it.min(cfg.hardMarginCapUsdt) else it
        }
        if (candMargin > slotCap) return current

        val (candOk, _) = riskMgr.authorize(equity, currentRisk, candRisk, currentMargin, candMargin, sameSideCount)
        if (!candOk) return current

        val betaErr = InstitutionalRisk.checkBetaWeightedRiskCap(
            candidateSymbol = symbol,
            candidateSide = side,
            candidateRiskUsdt = candRisk,
            openSlots = openSlotsBeta,
            betaBySymbol = betaBySymbol,
            equity = equity,
            maxPortfolioBetaRiskPct = cfg.maxPortfolioBetaRiskPct
        )
        return if (betaErr == null) {
            SizedEntryMetrics(candMult, candQty, candNotional, candRisk, candMargin)
        } else current
    }
}

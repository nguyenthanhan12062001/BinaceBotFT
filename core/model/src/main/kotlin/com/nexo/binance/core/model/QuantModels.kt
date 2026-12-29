package com.nexo.binance.core.model

import java.math.BigDecimal

enum class AdaptiveRegime {
    QUIET_RANGE,
    SQUEEZE_COIL,
    CLEAN_TREND,
    CHOPPY_WHIPSAW,
    VOLATILITY_SHOCK
}

enum class GridMode(val id: String, val labelVi: String) {
    NEUTRAL("neutral", "Trung lập (Neutral)"),
    LONG("long", "Lưới Long"),
    SHORT("short", "Lưới Short")
}

data class GridLevel(
    val index: Int,
    val price: Double,
    val side: PositionSide,
    val qty: Double,
    val filled: Boolean = false
)

data class GridBotPlan(
    val symbol: String,
    val mode: GridMode,
    val lowerPrice: Double,
    val upperPrice: Double,
    val gridCount: Int,
    val totalMarginUsdt: Double,
    val leverage: Int,
    val stopLossPrice: Double,
    val stepPct: Double,
    val profitPerGridPct: Double,
    val levels: List<GridLevel>
)

data class FundingArbitrageOpportunity(
    val symbol: String,
    val currentFundingRate: Double,
    val avgFunding7d: Double,
    val annualizedAprPct: Double,
    val recommendedSide: String,
    val estDailyUsdPer1k: Double,
    val breakEvenDays: Double
)

data class WebhookSignal(
    val symbol: String,
    val side: PositionSide,
    val strategy: StrategyId,
    val priceHint: Double? = null,
    val slPct: Double? = null,
    val tpPct: Double? = null,
    val source: String = "TradingView",
    val receivedAtMs: Long = System.currentTimeMillis()
)

data class WalkForwardWindowStats(
    val windowIndex: Int,
    val stats: BacktestPeriodStats
)

data class QuantMetrics(
    val sharpeRatio: Double = 0.0,
    val sortinoRatio: Double = 0.0,
    val calmarRatio: Double = 0.0,
    val monteCarloP95DdPct: Double = 0.0,
    val monteCarloMedianRetPct: Double = 0.0,
    val monteCarloRuinProbPct: Double = 0.0,
    val intraBar1mUsed: Boolean = false,
    val historicalFundingUsed: Boolean = false
)

data class ArenaParticipantStats(
    val id: String,
    val labelVi: String,
    val trades: Int = 0,
    val wins: Int = 0,
    val netPnlUsdt: Double = 0.0,
    val openPositions: Int = 0,
    val maxDrawdownPct: Double = 0.0,
    val equity: Double = 2000.0
) {
    val winRatePct: Double get() = if (trades == 0) 0.0 else (wins.toDouble() / trades) * 100.0
}

data class LiquidationAlert(
    val symbol: String,
    val side: PositionSide,
    val markPrice: BigDecimal,
    val liquidationPrice: BigDecimal,
    val distancePct: Double,
    val severity: String
)

data class ScaledTpTier(
    val fraction: Double,
    val rMultiple: Double
)

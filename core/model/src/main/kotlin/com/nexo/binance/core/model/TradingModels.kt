package com.nexo.binance.core.model

import java.math.BigDecimal

enum class BotMode(val id: String) {
    PAPER("paper"),
    TESTNET("testnet"),
    LIVE("live");

    companion object {
        fun fromId(id: String): BotMode = entries.firstOrNull { it.id.equals(id, true) } ?: PAPER
    }
}

enum class EntryOrderType(val id: String) {
    MARKET("market"),
    LIMIT_MAKER("limit_maker");

    companion object {
        fun fromId(id: String): EntryOrderType = entries.firstOrNull { it.id.equals(id, true) } ?: MARKET
    }
}

enum class PositionSide(val id: String) {
    LONG("LONG"),
    SHORT("SHORT");

    fun opposite(): PositionSide = if (this == LONG) SHORT else LONG
}

enum class SlotStatus(val id: String) {
    OPENING("opening"),
    OPEN("open"),
    CLOSING("closing");

    companion object {
        fun fromId(id: String): SlotStatus = entries.firstOrNull { it.id.equals(id, true) } ?: OPEN
    }
}

enum class StrategyExitGroup {
    TREND_FOLLOWING,
    MEAN_REVERSION
}

enum class StrategyId(val id: String, val shortCode: String, val displayLabel: String) {
    TREND("trend", "T", "Trend"),
    MEAN_REVERSION("mean_reversion", "MR", "Mean Rev"),
    MOMENTUM("momentum", "M", "Momentum"),
    SQUEEZE("squeeze", "SQ", "Squeeze"),
    LIQUIDITY_SWEEP("liquidity_sweep", "SW", "Sweep"),
    VWAP_REVERSION("vwap_reversion", "VW", "VWAP"),
    VOLATILITY_SPIKE("volatility_spike", "VS", "Spike"),
    SESSION_ORB("session_orb", "ORB", "Session ORB"),
    PAIR_SPREAD("pair_spread", "SPR", "Spread vs BTC"),
    EXTERNAL("external", "EXT", "External");

    val exitGroup: StrategyExitGroup
        get() = when (this) {
            MEAN_REVERSION, VWAP_REVERSION, LIQUIDITY_SWEEP, PAIR_SPREAD -> StrategyExitGroup.MEAN_REVERSION
            TREND, MOMENTUM, SQUEEZE, VOLATILITY_SPIKE, SESSION_ORB, EXTERNAL -> StrategyExitGroup.TREND_FOLLOWING
        }

    companion object {
        fun fromId(id: String): StrategyId = entries.firstOrNull { it.id.equals(id, true) } ?: TREND
    }
}

enum class BotScenarioPreset(val id: String) {
    AI_AUTO("ai_auto"),
    CONSERVATIVE("conservative"),
    ACTIVE_OVERNIGHT("active_overnight"),
    GROWTH_RUNNER("growth_runner"),
    DANGER_HUNTER("danger_hunter"),
    SCALP_HIGH_WR("scalp_high_wr"),
    HYPER_SCALP("hyper_scalp"),
    SMALL_CAPITAL("small_capital"),
    ANTI_CROWD("anti_crowd"),
    SMART_MONEY("smart_money"),
    BTC_BETA("btc_beta"),
    QUANT_ALPHA("quant_alpha")
}

enum class AppLanguage(val code: String) {
    SYSTEM("system"),
    VI("vi"),
    EN("en");

    companion object {
        fun fromCode(code: String): AppLanguage = entries.firstOrNull { it.code.equals(code, true) } ?: SYSTEM
    }
}

enum class LogLevel {
    INFO,
    WARN,
    CRITICAL
}

enum class BotRuntimeStatus {
    STOPPED,
    RUNNING,
    PAUSED,
    COOLDOWN,
    HALT
}

data class TimeframeProfile(
    val signalInterval: String,
    val trendInterval: String,
    val intervalMinutes: Int,
    val slAtr: Double,
    val rr: Double,
    val minAdx: Double,
    val mrMaxAdx: Double,
    val volumeMult: Double,
    val maxCostR: Double,
    val loopSeconds: Double,
    val cooldownMinutes: Int,
    val maxDailyTrades: Int,
    val recommendedStrategies: Set<StrategyId>,
    val maxSlPctCap: Double = 0.018
) {
    val atrScale: Double get() = kotlin.math.sqrt(intervalMinutes.toDouble())

    companion object {
        val ALL: List<TimeframeProfile> = listOf(
            TimeframeProfile(
                signalInterval = "1m",
                trendInterval = "5m",
                intervalMinutes = 1,
                slAtr = 1.6,
                rr = 1.1,
                minAdx = 14.0,
                mrMaxAdx = 27.0,
                volumeMult = 1.0,
                maxCostR = 0.50,
                loopSeconds = 5.0,
                cooldownMinutes = 15,
                maxDailyTrades = 48,
                recommendedStrategies = setOf(StrategyId.TREND, StrategyId.MOMENTUM, StrategyId.MEAN_REVERSION, StrategyId.LIQUIDITY_SWEEP),
                maxSlPctCap = 0.012
            ),
            TimeframeProfile(
                signalInterval = "5m",
                trendInterval = "30m",
                intervalMinutes = 5,
                slAtr = 2.2,
                rr = 1.4,
                minAdx = 16.0,
                mrMaxAdx = 25.0,
                volumeMult = 1.15,
                maxCostR = 0.38,
                loopSeconds = 15.0,
                cooldownMinutes = 20,
                maxDailyTrades = 18,
                recommendedStrategies = setOf(StrategyId.TREND, StrategyId.MOMENTUM),
                maxSlPctCap = 0.016
            ),
            TimeframeProfile(
                signalInterval = "15m",
                trendInterval = "1h",
                intervalMinutes = 15,
                slAtr = 2.8,
                rr = 1.8,
                minAdx = 16.0,
                mrMaxAdx = 26.0,
                volumeMult = 1.2,
                maxCostR = 0.25,
                loopSeconds = 30.0,
                cooldownMinutes = 30,
                maxDailyTrades = 8,
                recommendedStrategies = setOf(StrategyId.TREND, StrategyId.MOMENTUM, StrategyId.MEAN_REVERSION),
                maxSlPctCap = 0.020
            ),
            TimeframeProfile(
                signalInterval = "30m",
                trendInterval = "4h",
                intervalMinutes = 30,
                slAtr = 2.9,
                rr = 2.0,
                minAdx = 17.0,
                mrMaxAdx = 25.0,
                volumeMult = 1.18,
                maxCostR = 0.20,
                loopSeconds = 45.0,
                cooldownMinutes = 45,
                maxDailyTrades = 6,
                recommendedStrategies = setOf(StrategyId.TREND, StrategyId.MOMENTUM, StrategyId.MEAN_REVERSION),
                maxSlPctCap = 0.028
            ),
            TimeframeProfile(
                signalInterval = "1h",
                trendInterval = "4h",
                intervalMinutes = 60,
                slAtr = 3.0,
                rr = 2.2,
                minAdx = 18.0,
                mrMaxAdx = 24.0,
                volumeMult = 1.15,
                maxCostR = 0.15,
                loopSeconds = 60.0,
                cooldownMinutes = 60,
                maxDailyTrades = 4,
                recommendedStrategies = setOf(StrategyId.TREND, StrategyId.MOMENTUM),
                maxSlPctCap = 0.035
            ),
            TimeframeProfile(
                signalInterval = "4h",
                trendInterval = "1d",
                intervalMinutes = 240,
                slAtr = 3.2,
                rr = 2.5,
                minAdx = 20.0,
                mrMaxAdx = 24.0,
                volumeMult = 1.1,
                maxCostR = 0.10,
                loopSeconds = 60.0,
                cooldownMinutes = 120,
                maxDailyTrades = 2,
                recommendedStrategies = setOf(StrategyId.TREND, StrategyId.MOMENTUM),
                maxSlPctCap = 0.060
            )
        )

        fun forInterval(interval: String): TimeframeProfile =
            ALL.firstOrNull { it.signalInterval == interval } ?: ALL.first { it.signalInterval == "15m" }
    }
}

data class BotConfig(
    val mode: BotMode = BotMode.PAPER,
    val symbols: List<String> = listOf("BTCUSDT", "ETHUSDT"),
    val signalInterval: String = "15m",
    val activeStrategies: Set<StrategyId> = setOf(
        StrategyId.TREND,
        StrategyId.MOMENTUM,
        StrategyId.MEAN_REVERSION,
        StrategyId.VWAP_REVERSION,
        StrategyId.LIQUIDITY_SWEEP,
        StrategyId.SQUEEZE
    ),
    val leverage: Int = 3,
    val breakevenEnabled: Boolean = true,
    val breakevenR: Double = 1.25,
    val paperWickSimulation: Boolean = true,
    val maxOpenRiskPct: BigDecimal? = BigDecimal("0.02"),
    val maxPortfolioMarginPct: BigDecimal? = BigDecimal("0.25"),
    val maxSameSidePositions: Int = 2,
    val correlationPenalty: BigDecimal = BigDecimal("0.6"),
    val riskPerTrade: BigDecimal = BigDecimal("0.005"),
    val maxDailyLossPct: BigDecimal = BigDecimal("0.01"),
    val maxWeeklyLossPct: BigDecimal = BigDecimal("0.03"),
    val maxDrawdownPct: BigDecimal = BigDecimal("0.06"),
    val maxDailyTradesOverride: Int? = null,
    val maxConsecutiveLosses: Int = 3,
    val cooldownMinutesOverride: Int? = null,
    val maxCooldownMinutes: Int = 240,
    val paperBalance: BigDecimal = BigDecimal("2000"),
    val feeRate: BigDecimal = BigDecimal("0.0005"),
    val makerFeeRate: BigDecimal = BigDecimal("0.0002"),
    val entryOrderType: EntryOrderType = EntryOrderType.LIMIT_MAKER,
    val partialTpEnabled: Boolean = true,
    val trailingStopEnabled: Boolean = true,
    val trailingAtrMult: Double = 1.5,
    val maxFundingRateAbs: Double = 0.0008,
    val maxSpreadPct: Double = 0.0010,
    val strictEntryFiltersEnabled: Boolean = false,
    val trendPullbackEnabled: Boolean = true,
    val requireConsensus: Boolean = false,
    val btcMacroFilterEnabled: Boolean = false,
    val timeStopBars: Int = 14,
    val sessionFilterEnabled: Boolean = false,
    val slippageRate: BigDecimal = BigDecimal("0.0001"),
    val maxMarginFraction: BigDecimal = BigDecimal("0.25"),
    val minSlPct: Double = 0.002,
    val maxSlPct: Double = 0.018,
    val minAtrPctBase: Double = 0.0004,
    val maxAtrPctBase: Double = 0.007,
    val biometricLockEnabled: Boolean = false,
    val aiAutoNewsGateEnabled: Boolean = false,
    val aiPreEntryFilterEnabled: Boolean = false,
    val aiFailOpenOnError: Boolean = true,
    val aiPositionWatcherEnabled: Boolean = false,
    val aiAutoTunerEnabled: Boolean = false,
    val aiPostTradeCoachEnabled: Boolean = false,
    val smartScannerEnabled: Boolean = true,
    val geminiModel: String = "",
    val dangerMarketMode: Boolean = false,
    val slAtrOverride: Double? = null,
    val rrOverride: Double? = null,
    val maxCostROverride: Double? = null,
    val skipIfSlExceedsCap: Boolean = false,
    val antiCrowdMode: Boolean = false,
    val smartMoneyMode: Boolean = false,
    val btcBetaMode: Boolean = false,
    val regimeRoutingEnabled: Boolean = true,
    val postOnlyMakerEnabled: Boolean = true,
    val marketFallbackOnTimeoutEnabled: Boolean = false,
    val hardMarginCapUsdt: BigDecimal = BigDecimal.ZERO,
    val intelligenceMode: BotIntelligenceMode = BotIntelligenceMode.AI_HYBRID,
    val autoFallbackToPureOnLimit: Boolean = true,
    val shadowAiEnabled: Boolean = false,
    val aiOverlayMode: AiOverlayMode = AiOverlayMode.OFF,
    val aiOverlayPosX: Float = 0.94f,
    val aiOverlayPosY: Float = 0.72f,
    val makerTpEnabled: Boolean = true,
    val orderflowFilterEnabled: Boolean = true,
    val rsFundingGuardEnabled: Boolean = true,
    val runnerModeEnabled: Boolean = false,
    val freeRollRiskEnabled: Boolean = false,
    val partialTpR: Double = 1.0,
    val liveConfirmed: Boolean = false,
    val fullAutoManageEnabled: Boolean = false,
    val useDemoTestnetEndpoint: Boolean = true,
    val macroBlackoutWindowsUtc: String = "",
    val maxPortfolioBetaRiskPct: BigDecimal = BigDecimal("0.03"),
    val minLiquidationBufferRatio: Double = 2.0,
    val basicSettingsMode: Boolean = false,
    val sessionPlaybookEnabled: Boolean = false,
    val crowdPainSignalsEnabled: Boolean = false,
    val earlyThesisDecayEnabled: Boolean = false,
    val pyramidingEnabled: Boolean = false,
    val banditWeightingEnabled: Boolean = false,
    val btcLeadLagEnabled: Boolean = false,
    val obiFilterEnabled: Boolean = true,
    val meanTargetExitEnabled: Boolean = true,
    val timeDecayRoiEnabled: Boolean = false,
    val leaderRotationEnabled: Boolean = false,
    val smartLadderEnabled: Boolean = false,
    val intrabarEntryEnabled: Boolean = false,
    val activeScenarioPreset: BotScenarioPreset? = null,
    val version: String = "7.7.0"
) {
    val activeProfile: TimeframeProfile get() = TimeframeProfile.forInterval(signalInterval)
    val maxDailyTrades: Int get() = maxDailyTradesOverride ?: activeProfile.maxDailyTrades
    val cooldownMinutes: Int get() = cooldownMinutesOverride ?: activeProfile.cooldownMinutes
    val loopSeconds: Double get() = activeProfile.loopSeconds

    /** Effective R:R target taking override and profile into account. */
    val effectiveRr: Double get() = rrOverride ?: activeProfile.rr

    /** Validates invariant breakevenR < partialTpR < tpR and Paper-only experimental preset warnings. */
    fun validateConstraints(): List<String> {
        val issues = mutableListOf<String>()
        val tpR = effectiveRr
        val effPartialR = if (runnerModeEnabled) maxOf(1.5, partialTpR) else partialTpR
        if (breakevenEnabled && breakevenR >= tpR) {
            issues += "breakevenR (${breakevenR}) phải nhỏ hơn TP R (${tpR})"
        }
        if (partialTpEnabled && effPartialR >= tpR) {
            issues += "partialTpR (${effPartialR}) phải nhỏ hơn TP R (${tpR})"
        }
        if (breakevenEnabled && partialTpEnabled && breakevenR > effPartialR) {
            issues += "breakevenR (${breakevenR}) nên nhỏ hơn hoặc bằng partialTpR (${effPartialR})"
        }
        if (mode != BotMode.PAPER && activeScenarioPreset == BotScenarioPreset.SCALP_HIGH_WR) {
            issues += "SCALP_HIGH_WR là preset thử nghiệm 1m, chỉ nên chạy trên Paper"
        }
        return issues
    }
}

data class Candle(
    val openTimeMs: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
    val closeTimeMs: Long
)

data class AnalyzedCandle(
    val candle: Candle,
    val fastEma: Double?,
    val slowEma: Double?,
    val rsi: Double?,
    val volumeAvg: Double?,
    val atr: Double?,
    val atrPct: Double?,
    val plusDi: Double?,
    val minusDi: Double?,
    val adx: Double?,
    val bbMid: Double?,
    val bbUpper: Double?,
    val bbLower: Double?,
    val vwap: Double? = null,
    val vwapStd: Double? = null
)

data class TrendCandle(
    val candle: Candle,
    val trendEma: Double?,
    val slope: Double?
)

data class ExitPlan(
    val slPct: Double,
    val tpPct: Double,
    val breakevenMoved: Boolean = false,
    val breakevenConfirmed: Boolean = false,
    val partialTpTaken: Boolean = false,
    val scaledStep: Int = 0,
    val pyramidCount: Int = 0,
    val dcaCount: Int = 0,
    val trailingAnchorPrice: Double = 0.0,
    val mfePct: Double = 0.0,
    val maePct: Double = 0.0
)

data class PositionSlot(
    val key: String,
    val symbol: String,
    val side: PositionSide,
    val status: SlotStatus,
    val strategy: StrategyId,
    val consensusCount: Int = 1,
    val totalStrategies: Int = 1,
    val clientOrderId: String,
    val openTimeMs: Long,
    val closeClientOrderId: String? = null,
    val closeTimeMs: Long? = null,
    val goneTimeMs: Long? = null,
    val closeReason: String? = null,
    val qty: BigDecimal = BigDecimal.ZERO,
    val entryPrice: BigDecimal = BigDecimal.ZERO,
    val markPrice: BigDecimal = BigDecimal.ZERO,
    val plan: ExitPlan,
    val riskUsdt: BigDecimal = BigDecimal.ZERO,
    val marginUsdt: BigDecimal = BigDecimal.ZERO,
    val riskMult: BigDecimal = BigDecimal.ONE,
    val stopPrice: BigDecimal? = null,
    val targetPrice: BigDecimal? = null,
    val regime: String = "",
    val invalidationThesisVi: String = "",
    val convictionScore: Int? = null,
    val aiEntryNote: String = "",
    val lastDcaTimeMs: Long = 0L
) {
    val unrealizedPnl: BigDecimal
        get() {
            if (qty <= BigDecimal.ZERO || entryPrice <= BigDecimal.ZERO || markPrice <= BigDecimal.ZERO) {
                return BigDecimal.ZERO
            }
            val sign = if (side == PositionSide.LONG) BigDecimal.ONE else BigDecimal.ONE.negate()
            return (markPrice - entryPrice) * qty * sign
        }

    val unrealizedPnlPct: Double
        get() {
            if (marginUsdt <= BigDecimal.ZERO) return 0.0
            return (unrealizedPnl.toDouble() / marginUsdt.toDouble()) * 100.0
        }
}

data class ProtectionOrder(
    val id: String,
    val symbol: String,
    val side: PositionSide,
    val type: String,
    val triggerPrice: BigDecimal,
    val clientAlgoId: String,
    val createdAtMs: Long = 0L,
    val qty: BigDecimal = BigDecimal.ZERO
)

data class ExchangeFilter(
    val symbol: String,
    val stepSize: BigDecimal,
    val minQty: BigDecimal,
    val maxQty: BigDecimal,
    val tickSize: BigDecimal,
    val minNotional: BigDecimal
)

data class SymbolMarketSnapshot(
    val symbol: String,
    val price: Double,
    val changePct: Double,
    val nextCandleCloseMs: Long,
    val trendDirection: PositionSide?,
    val trendSlopeOk: Boolean,
    val adx: Double?,
    val rsi: Double?,
    val atrPct: Double?,
    val atrRegimeLabel: String,
    val sparkline: List<Double>,
    val strategySignals: Map<StrategyId, PositionSide?>,
    val consensusCount: Int,
    val skipHint: String = "",
    val fundingRate: Double? = null,
    val spreadPct: Double? = null,
    val nextFundingTimeMs: Long? = null,
    val adaptiveRegime: AdaptiveRegime? = null,
    val convictionScore: Int? = null,
    val rsRank: Int? = null,
    val rsTotalSymbols: Int? = null,
    val obi: Double? = null,
    val formingRangePct: Double? = null,
    val lastUpdatedMs: Long = 0L
)

data class ClosedTradeRecord(
    val id: String,
    val mode: BotMode,
    val symbol: String,
    val side: PositionSide,
    val strategy: StrategyId,
    val consensusCount: Int,
    val qty: Double,
    val entryPrice: Double,
    val exitPrice: Double,
    val netPnl: Double,
    val feeUsdt: Double,
    val openTimeMs: Long,
    val closeTimeMs: Long,
    val exitReason: String,
    val signalInterval: String = "",
    val slPct: Double = 0.0,
    val tpPct: Double = 0.0,
    val feeTier: String = "TAKER",
    val mfePct: Double = 0.0,
    val maePct: Double = 0.0,
    val fundingUsdt: Double = 0.0,
    val expectedPrice: Double = 0.0,
    val slippagePct: Double = 0.0,
    val regime: String = ""
) {
    val durationMs: Long get() = (closeTimeMs - openTimeMs).coerceAtLeast(0L)
}

data class LogEvent(
    val id: Long = 0L,
    val timestampMs: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
    val isTradeEvent: Boolean = false
)

data class EquityPoint(
    val timestampMs: Long,
    val equity: Double,
    val drawdownPct: Double = 0.0
)

data class PaperStoreState(
    val realizedBalance: BigDecimal = BigDecimal("2000"),
    val positions: Map<String, Pair<BigDecimal, BigDecimal>> = emptyMap(),
    val ordersByCid: Map<String, String> = emptyMap(),
    val resultsByCid: Map<String, BigDecimal> = emptyMap(),
    val cidBySlot: Map<String, String> = emptyMap(),
    val entryFeeByCid: Map<String, BigDecimal> = emptyMap(),
    val totalFeeByCid: Map<String, BigDecimal> = emptyMap(),
    val exitPriceByCid: Map<String, BigDecimal> = emptyMap(),
    val protections: Map<String, ProtectionOrder> = emptyMap()
)

data class EngineState(
    val schemaVersion: Int = 2,
    val mode: BotMode = BotMode.PAPER,
    val dayUtc: String = "",
    val weekUtc: String = "",
    val dayStartEquity: BigDecimal = BigDecimal("2000"),
    val weekStartEquity: BigDecimal = BigDecimal.ZERO,
    val peakEquity: BigDecimal = BigDecimal("2000"),
    val equityBaselineInitialized: Boolean = false,
    val tradesToday: Int = 0,
    val consecutiveLosses: Int = 0,
    val cooldownUntilMs: Long = 0L,
    val symbolCooldowns: Map<String, Long> = emptyMap(),
    val strategyCooldowns: Map<String, Long> = emptyMap(),
    val symbolLossStreaks: Map<String, Int> = emptyMap(),
    val strategyLossStreaks: Map<String, Int> = emptyMap(),
    val haltReason: String? = null,
    val corruptedStateBackup: String? = null,
    val lastHeartbeatMs: Long = 0L,
    val consecutiveReconcileErrors: Map<String, Int> = emptyMap(),
    val closedTradeEquities: List<Double> = emptyList(),
    val lossStreakRiskHalf: Boolean = false,
    val slots: Map<String, PositionSlot> = emptyMap(),
    val paperState: PaperStoreState = PaperStoreState()
)

enum class BacktestMode {
    SINGLE,
    PORTFOLIO
}

data class SignalAuditRecord(
    val timestampMs: Long,
    val symbol: String,
    val side: PositionSide?,
    val strategy: StrategyId?,
    val regime: String,
    val taken: Boolean,
    val reason: String,
    val expectedPrice: Double = 0.0,
    val fillPrice: Double = 0.0,
    val slippagePct: Double = 0.0,
    val feeUsdt: Double = 0.0,
    val fundingUsdt: Double = 0.0,
    val mfePct: Double = 0.0,
    val maePct: Double = 0.0,
    val resultR: Double? = null,
    val atrPct: Double? = null,
    val adx: Double? = null,
    val rsi: Double? = null,
    val costR: Double? = null,
    val slPct: Double? = null,
    val tpPct: Double? = null,
    val fundingRate: Double? = null,
    val spreadPct: Double? = null,
    val oiChangePct: Double? = null,
    val takerRatio: Double? = null,
    val aiAllowed: Boolean? = null,
    val aiLatencyMs: Long? = null,
    val aiReason: String = ""
)

enum class BacktestExitMode(val id: String, val label: String) {
    DEFAULT("default", "Default"),
    FIXED_TP("fixed_tp", "Fixed TP"),
    TRAILING_ONLY("trailing_only", "Trailing Only"),
    NO_PARTIAL("no_partial", "No Partial")
}

data class BacktestConfig(
    val mode: BacktestMode = BacktestMode.PORTFOLIO,
    val days: Int = 30,
    val symbols: List<String> = listOf("BTCUSDT", "ETHUSDT"),
    val signalInterval: String = "15m",
    val strategies: Set<StrategyId> = setOf(
        StrategyId.TREND,
        StrategyId.MOMENTUM,
        StrategyId.MEAN_REVERSION,
        StrategyId.VWAP_REVERSION,
        StrategyId.LIQUIDITY_SWEEP,
        StrategyId.SQUEEZE
    ),
    val startBalance: Double = 2000.0,
    val useMakerFee: Boolean = false,
    val exitMode: BacktestExitMode = BacktestExitMode.DEFAULT,
    val ablationSkipFilters: Set<String> = emptySet(),
    val botConfig: BotConfig = BotConfig()
)

data class BacktestPeriodStats(
    val trades: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val totalReturnPct: Double,
    val maxDrawdownPct: Double
)

data class BacktestResult(
    val config: BacktestConfig,
    val inSample: BacktestPeriodStats,
    val outOfSample: BacktestPeriodStats,
    val equityCurve: List<EquityPoint>,
    val buyAndHoldCurve: List<EquityPoint>,
    val cachedCandleCount: Int,
    val altFeeInSample: BacktestPeriodStats? = null,
    val altFeeOutOfSample: BacktestPeriodStats? = null,
    val walkForwardWindows: List<WalkForwardWindowStats> = emptyList(),
    val quantMetrics: QuantMetrics = QuantMetrics(),
    val validationStats: BacktestPeriodStats? = null,
    val lockedTestStats: BacktestPeriodStats? = null,
    val dataRangeLabel: String = "",
    val combosTested: Int = 1,
    val skippedSignalsCount: Int = 0,
    val stressTestPositive: Boolean? = null
)

data class BacktestGridCandidate(
    val label: String,
    val slAtr: Double,
    val rr: Double,
    val strictFilters: Boolean,
    val pullback: Boolean,
    val useMakerFee: Boolean,
    val outOfSample: BacktestPeriodStats,
    val score: Double
)

enum class BacktestBenchmarkType(val id: String, val labelVi: String, val labelEn: String) {
    PRESETS("presets", "8 Hồ sơ Preset", "8 Presets"),
    TIMEFRAMES("timeframes", "Đa khung giờ", "Timeframes"),
    STRATEGIES("strategies", "9 Chiến lược", "9 Strategies"),
    MODES("modes", "Thoát & Bộ lọc", "Exits & Filters")
}

data class BacktestBenchmarkEntry(
    val id: String,
    val title: String,
    val subtitle: String,
    val preset: BotScenarioPreset? = null,
    val btConfig: BacktestConfig,
    val outOfSample: BacktestPeriodStats,
    val sharpeRatio: Double,
    val stressPositive: Boolean,
    val score: Double,
    val result: BacktestResult
)

data class StrategyMetrics(
    val trades: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val netPnl: Double,
    val maxDrawdownPct: Double
)

data class TradeAnalytics(
    val totalTrades: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val netPnl: Double,
    val maxDrawdownPct: Double,
    val equityCurve: List<EquityPoint>,
    val strategyBreakdown: Map<StrategyId, Double>,
    val strategyMetrics: Map<StrategyId, StrategyMetrics> = emptyMap(),
    val avgMfePct: Double = 0.0,
    val avgMaePct: Double = 0.0,
    val feeDragPct: Double = 0.0,
    val expectancyR: Double = 0.0
)

data class ChartMarker(
    val candleIndex: Int,
    val price: Double,
    val side: PositionSide,
    val label: String,
    val isEntry: Boolean
)

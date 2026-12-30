package com.nexo.binance.core.data.local

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.nexo.binance.core.model.*
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.math.BigDecimal

private val Context.botPrefsDataStore by preferencesDataStore(name = "botft_preferences")

class BotPreferencesStore(private val context: Context) {

    val languageFlow: Flow<AppLanguage> = context.botPrefsDataStore.data.map { prefs ->
        AppLanguage.fromCode(prefs[KEY_LANGUAGE] ?: AppLanguage.SYSTEM.code)
    }

    val onboardingCompletedFlow: Flow<Boolean> = context.botPrefsDataStore.data.map { prefs ->
        prefs[KEY_ONBOARDING_DONE] ?: false
    }

    val configFlow: Flow<BotConfig> = context.botPrefsDataStore.data.map { prefs ->
        val rawSymbols = prefs[KEY_SYMBOLS] ?: "BTCUSDT,ETHUSDT"
        val symbols = rawSymbols.split(",").map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct()
            .ifEmpty { listOf("BTCUSDT", "ETHUSDT") }
        val rawStrats = prefs[KEY_STRATEGIES] ?: "trend,momentum,mean_reversion,squeeze"
        val strategies = rawStrats.split(",").mapNotNull { id ->
            StrategyId.entries.firstOrNull { it.id == id.trim().lowercase() }
        }.toSet().ifEmpty {
            setOf(StrategyId.TREND, StrategyId.MOMENTUM, StrategyId.MEAN_REVERSION, StrategyId.SQUEEZE)
        }

        val maxOpenRisk = prefs[KEY_MAX_OPEN_RISK]?.takeIf { it.isNotBlank() }?.let { runCatching { BigDecimal(it) }.getOrNull() }
            ?: BigDecimal("0.02")
        val maxMargin = prefs[KEY_MAX_MARGIN]?.takeIf { it.isNotBlank() }?.let { runCatching { BigDecimal(it) }.getOrNull() }
            ?: BigDecimal("0.25")
        val perSlotMargin = prefs[KEY_MAX_MARGIN_FRACTION]?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: maxMargin

        BotConfig(
            mode = BotMode.fromId(prefs[KEY_MODE] ?: BotMode.PAPER.id),
            symbols = symbols,
            signalInterval = prefs[KEY_INTERVAL] ?: "15m",
            activeStrategies = strategies,
            leverage = prefs[KEY_LEVERAGE] ?: 3,
            breakevenEnabled = prefs[KEY_BREAKEVEN] ?: true,
            breakevenR = prefs[KEY_BREAKEVEN_R]?.toDoubleOrNull()?.coerceIn(0.6, 2.5) ?: 1.25,
            paperWickSimulation = prefs[KEY_PAPER_WICK] ?: true,
            maxOpenRiskPct = if (prefs[KEY_MAX_OPEN_RISK_UNSET] == true) null else maxOpenRisk,
            maxPortfolioMarginPct = if (prefs[KEY_MAX_MARGIN_UNSET] == true) null else maxMargin,
            maxSameSidePositions = (prefs[KEY_MAX_SAME_SIDE] ?: 2).coerceIn(1, 5),
            correlationPenalty = prefs[KEY_CORR_PENALTY]?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal("0.6"),
            riskPerTrade = prefs[KEY_RISK_PER_TRADE]?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal("0.005"),
            maxDailyLossPct = prefs[KEY_DAILY_LOSS]?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal("0.01"),
            maxWeeklyLossPct = prefs[KEY_WEEKLY_LOSS]?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal("0.03"),
            maxDrawdownPct = prefs[KEY_MAX_DD]?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal("0.06"),
            maxDailyTradesOverride = prefs[KEY_MAX_DAILY_TRADES_OVERRIDE]?.takeIf { it > 0 },
            cooldownMinutesOverride = prefs[KEY_COOLDOWN_MINUTES_OVERRIDE]?.takeIf { it > 0 },
            maxConsecutiveLosses = prefs[KEY_MAX_LOSSES] ?: 3,
            paperBalance = prefs[KEY_PAPER_BALANCE]?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal("2000"),
            entryOrderType = EntryOrderType.fromId(prefs[KEY_ENTRY_ORDER_TYPE] ?: EntryOrderType.LIMIT_MAKER.id),
            partialTpEnabled = prefs[KEY_PARTIAL_TP] ?: true,
            trailingStopEnabled = prefs[KEY_TRAILING_STOP] ?: true,
            strictEntryFiltersEnabled = prefs[KEY_STRICT_FILTERS] ?: false,
            trendPullbackEnabled = prefs[KEY_TREND_PULLBACK] ?: true,
            requireConsensus = prefs[KEY_REQUIRE_CONSENSUS] ?: false,
            btcMacroFilterEnabled = prefs[KEY_BTC_MACRO] ?: false,
            timeStopBars = prefs[KEY_TIME_STOP_BARS] ?: 14,
            sessionFilterEnabled = prefs[KEY_SESSION_FILTER] ?: false,
            maxMarginFraction = perSlotMargin,
            biometricLockEnabled = prefs[KEY_BIOMETRIC] ?: false,
            aiAutoNewsGateEnabled = prefs[KEY_AI_AUTO_NEWS_GATE] ?: false,
            aiPreEntryFilterEnabled = prefs[KEY_AI_PRE_ENTRY] ?: false,
            aiFailOpenOnError = prefs[KEY_AI_FAIL_OPEN] ?: true,
            aiPositionWatcherEnabled = prefs[KEY_AI_POSITION_WATCHER] ?: false,
            aiAutoTunerEnabled = prefs[KEY_AI_AUTO_TUNER] ?: false,
            aiPostTradeCoachEnabled = prefs[KEY_AI_POST_TRADE_COACH] ?: false,
            smartScannerEnabled = prefs[KEY_SMART_SCANNER] ?: true,
            geminiModel = prefs[KEY_GEMINI_MODEL].orEmpty(),
            dangerMarketMode = prefs[KEY_DANGER_MODE] ?: false,
            minAtrPctBase = prefs[KEY_MIN_ATR_BASE]?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.0004,
            maxAtrPctBase = prefs[KEY_MAX_ATR_BASE]?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.007,
            maxSlPct = prefs[KEY_MAX_SL_PCT]?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.018,
            maxSpreadPct = prefs[KEY_MAX_SPREAD_PCT]?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.0010,
            maxFundingRateAbs = prefs[KEY_MAX_FUNDING_ABS]?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.0008,
            slAtrOverride = prefs[KEY_SL_ATR_OVERRIDE]?.toDoubleOrNull()?.takeIf { it > 0.0 },
            rrOverride = prefs[KEY_RR_OVERRIDE]?.toDoubleOrNull()?.takeIf { it > 0.0 },
            maxCostROverride = prefs[KEY_MAX_COST_R_OVERRIDE]?.toDoubleOrNull()?.takeIf { it in 0.05..0.80 },
            skipIfSlExceedsCap = prefs[KEY_SKIP_IF_SL_EXCEEDS_CAP] ?: false,
            antiCrowdMode = prefs[KEY_ANTI_CROWD_MODE] ?: false,
            smartMoneyMode = prefs[KEY_SMART_MONEY_MODE] ?: false,
            btcBetaMode = prefs[KEY_BTC_BETA_MODE] ?: false,
            regimeRoutingEnabled = prefs[KEY_REGIME_ROUTING] ?: true,
            postOnlyMakerEnabled = prefs[KEY_POST_ONLY_MAKER] ?: true,
            marketFallbackOnTimeoutEnabled = prefs[KEY_MARKET_FALLBACK_TIMEOUT] ?: false,
            hardMarginCapUsdt = prefs[KEY_HARD_MARGIN_CAP]?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal.ZERO,
            intelligenceMode = BotIntelligenceMode.fromId(prefs[KEY_INTELLIGENCE_MODE] ?: BotIntelligenceMode.AI_HYBRID.id),
            autoFallbackToPureOnLimit = prefs[KEY_AUTO_FALLBACK_PURE] ?: true,
            shadowAiEnabled = prefs[KEY_SHADOW_AI] ?: false,
            aiOverlayMode = AiOverlayMode.fromId(prefs[KEY_AI_OVERLAY_MODE] ?: AiOverlayMode.OFF.id),
            aiOverlayPosX = (prefs[KEY_AI_OVERLAY_X] ?: 0.94f).coerceIn(0f, 1f),
            aiOverlayPosY = (prefs[KEY_AI_OVERLAY_Y] ?: 0.72f).coerceIn(0f, 1f),
            makerTpEnabled = prefs[KEY_MAKER_TP] ?: true,
            orderflowFilterEnabled = prefs[KEY_ORDERFLOW_FILTER] ?: true,
            rsFundingGuardEnabled = prefs[KEY_RS_FUNDING_GUARD] ?: true,
            runnerModeEnabled = prefs[KEY_RUNNER_MODE] ?: false,
            freeRollRiskEnabled = prefs[KEY_FREE_ROLL_RISK] ?: false,
            partialTpR = prefs[KEY_PARTIAL_TP_R]?.toDoubleOrNull()?.coerceIn(0.6, 1.5) ?: 1.0,
            liveConfirmed = prefs[KEY_LIVE_CONFIRMED] ?: false,
            fullAutoManageEnabled = prefs[KEY_FULL_AUTO_MANAGE] ?: false,
            useDemoTestnetEndpoint = prefs[KEY_DEMO_TESTNET_ENDPOINT] ?: true,
            macroBlackoutWindowsUtc = prefs[KEY_MACRO_BLACKOUT].orEmpty(),
            maxPortfolioBetaRiskPct = prefs[KEY_MAX_BETA_RISK]?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal("0.03"),
            minLiquidationBufferRatio = prefs[KEY_MIN_LIQ_BUFFER]?.toDoubleOrNull()?.coerceIn(1.2, 5.0) ?: 2.0,
            basicSettingsMode = prefs[KEY_BASIC_SETTINGS_MODE] ?: false,
            activeScenarioPreset = prefs[KEY_SCENARIO_PRESET]?.takeIf { it.isNotBlank() }?.let { id ->
                BotScenarioPreset.entries.firstOrNull { it.id == id }
            },
            sessionPlaybookEnabled = prefs[KEY_SESSION_PLAYBOOK] ?: false,
            crowdPainSignalsEnabled = prefs[KEY_CROWD_PAIN] ?: false,
            earlyThesisDecayEnabled = prefs[KEY_EARLY_THESIS_DECAY] ?: false,
            pyramidingEnabled = prefs[KEY_PYRAMIDING] ?: false,
            banditWeightingEnabled = prefs[KEY_BANDIT_WEIGHTING] ?: false,
            btcLeadLagEnabled = prefs[KEY_BTC_LEAD_LAG] ?: false,
            obiFilterEnabled = prefs[KEY_OBI_FILTER] ?: true,
            meanTargetExitEnabled = prefs[KEY_MEAN_TARGET_EXIT] ?: true,
            timeDecayRoiEnabled = prefs[KEY_TIME_DECAY_ROI] ?: true,
            leaderRotationEnabled = prefs[KEY_LEADER_ROTATION] ?: false,
            smartLadderEnabled = prefs[KEY_SMART_LADDER] ?: false,
            intrabarEntryEnabled = prefs[KEY_INTRABAR_ENTRY] ?: true
        )
    }

    val aiOverlayPrefsFlow: Flow<AiOverlayPreferences> = context.botPrefsDataStore.data.map { p ->
        AiOverlayPreferences(
            bubbleFilter = AiBubbleFilter.fromId(p[KEY_BUBBLE_FILTER] ?: AiBubbleFilter.TRADES_ALERTS.id),
            showTelemetryPill = p[KEY_TELEMETRY_PILL] ?: true,
            persona = AiPersona.fromId(p[KEY_AI_PERSONA] ?: AiPersona.BALANCED.id),
            coPilotMode = p[KEY_COPILOT_MODE] ?: false,
            asyncBiasEnabled = p[KEY_ASYNC_BIAS] ?: true,
            fallbackProvider = AiFallbackProvider.fromId(p[KEY_FALLBACK_PROVIDER] ?: AiFallbackProvider.NONE.id),
            fallbackModel = p[KEY_FALLBACK_MODEL].orEmpty(),
            webhookEnabled = p[KEY_WEBHOOK_ENABLED] ?: false,
            webhookPort = p[KEY_WEBHOOK_PORT] ?: 8788,
            chasingLimitEnabled = p[KEY_CHASING_LIMIT] ?: true,
            scaledExitEnabled = p[KEY_SCALED_EXIT] ?: false,
            twapSlices = (p[KEY_TWAP_SLICES] ?: 1).coerceIn(1, 6),
            equityCurveTradingEnabled = p[KEY_EQUITY_CURVE_TRADING] ?: true,
            realCorrelationEnabled = p[KEY_REAL_CORRELATION] ?: true,
            liqGuardEnabled = p[KEY_LIQ_GUARD] ?: true
        )
    }

    val customRulesFlow: Flow<List<AiCustomRule>> = context.botPrefsDataStore.data.map { p ->
        val raw = p[KEY_CUSTOM_RULES].orEmpty()
        if (raw.isBlank()) return@map emptyList()
        runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val txt = o.optString("text").trim()
                if (txt.isBlank()) null
                else AiCustomRule(id = o.optString("id", "r$i"), textVi = txt, enabled = o.optBoolean("enabled", true))
            }
        }.getOrDefault(emptyList())
    }

    suspend fun saveAiOverlayPrefs(v: AiOverlayPreferences) {
        context.botPrefsDataStore.edit { p ->
            p[KEY_BUBBLE_FILTER] = v.bubbleFilter.id
            p[KEY_TELEMETRY_PILL] = v.showTelemetryPill
            p[KEY_AI_PERSONA] = v.persona.id
            p[KEY_COPILOT_MODE] = v.coPilotMode
            p[KEY_ASYNC_BIAS] = v.asyncBiasEnabled
            p[KEY_FALLBACK_PROVIDER] = v.fallbackProvider.id
            p[KEY_FALLBACK_MODEL] = v.fallbackModel
            p[KEY_WEBHOOK_ENABLED] = v.webhookEnabled
            p[KEY_WEBHOOK_PORT] = v.webhookPort.coerceIn(1024, 65535)
            p[KEY_CHASING_LIMIT] = v.chasingLimitEnabled
            p[KEY_SCALED_EXIT] = v.scaledExitEnabled
            p[KEY_TWAP_SLICES] = v.twapSlices.coerceIn(1, 6)
            p[KEY_EQUITY_CURVE_TRADING] = v.equityCurveTradingEnabled
            p[KEY_REAL_CORRELATION] = v.realCorrelationEnabled
            p[KEY_LIQ_GUARD] = v.liqGuardEnabled
        }
    }

    suspend fun saveCustomRules(rules: List<AiCustomRule>) {
        val arr = JSONArray()
        rules.forEach { r ->
            arr.put(JSONObject().put("id", r.id).put("text", r.textVi).put("enabled", r.enabled))
        }
        context.botPrefsDataStore.edit { it[KEY_CUSTOM_RULES] = arr.toString() }
    }

    suspend fun getConfig(): BotConfig = configFlow.first()

    suspend fun setLanguage(language: AppLanguage) {
        context.botPrefsDataStore.edit { it[KEY_LANGUAGE] = language.code }
    }

    suspend fun setOnboardingDone(done: Boolean) {
        context.botPrefsDataStore.edit { it[KEY_ONBOARDING_DONE] = done }
    }

    suspend fun saveAiOverlayMode(mode: AiOverlayMode) {
        context.botPrefsDataStore.edit { it[KEY_AI_OVERLAY_MODE] = mode.id }
    }

    suspend fun saveAiOverlayPosition(normX: Float, normY: Float) {
        context.botPrefsDataStore.edit {
            it[KEY_AI_OVERLAY_X] = normX.coerceIn(0f, 1f)
            it[KEY_AI_OVERLAY_Y] = normY.coerceIn(0f, 1f)
        }
    }

    suspend fun saveConfig(config: BotConfig) {
        context.botPrefsDataStore.edit { p ->
            p[KEY_MODE] = config.mode.id
            p[KEY_SYMBOLS] = config.symbols.joinToString(",")
            p[KEY_INTERVAL] = config.signalInterval
            p[KEY_STRATEGIES] = config.activeStrategies.joinToString(",") { it.id }
            p[KEY_LEVERAGE] = config.leverage
            p[KEY_BREAKEVEN] = config.breakevenEnabled
            p[KEY_PAPER_WICK] = config.paperWickSimulation
            p[KEY_MAX_OPEN_RISK_UNSET] = config.maxOpenRiskPct == null
            p[KEY_MAX_OPEN_RISK] = config.maxOpenRiskPct?.toPlainString().orEmpty()
            p[KEY_MAX_MARGIN_UNSET] = config.maxPortfolioMarginPct == null
            p[KEY_MAX_MARGIN] = config.maxPortfolioMarginPct?.toPlainString().orEmpty()
            p[KEY_RISK_PER_TRADE] = config.riskPerTrade.toPlainString()
            p[KEY_DAILY_LOSS] = config.maxDailyLossPct.toPlainString()
            p[KEY_WEEKLY_LOSS] = config.maxWeeklyLossPct.toPlainString()
            p[KEY_MAX_DD] = config.maxDrawdownPct.toPlainString()
            p[KEY_MAX_LOSSES] = config.maxConsecutiveLosses
            p[KEY_PAPER_BALANCE] = config.paperBalance.toPlainString()
            p[KEY_ENTRY_ORDER_TYPE] = config.entryOrderType.id
            p[KEY_PARTIAL_TP] = config.partialTpEnabled
            p[KEY_TRAILING_STOP] = config.trailingStopEnabled
            p[KEY_STRICT_FILTERS] = config.strictEntryFiltersEnabled
            p[KEY_TREND_PULLBACK] = config.trendPullbackEnabled
            p[KEY_REQUIRE_CONSENSUS] = config.requireConsensus
            p[KEY_BTC_MACRO] = config.btcMacroFilterEnabled
            p[KEY_TIME_STOP_BARS] = config.timeStopBars
            p[KEY_SESSION_FILTER] = config.sessionFilterEnabled
            p[KEY_BIOMETRIC] = config.biometricLockEnabled
            p[KEY_AI_AUTO_NEWS_GATE] = config.aiAutoNewsGateEnabled
            p[KEY_AI_PRE_ENTRY] = config.aiPreEntryFilterEnabled
            p[KEY_AI_POSITION_WATCHER] = config.aiPositionWatcherEnabled
            p[KEY_AI_AUTO_TUNER] = config.aiAutoTunerEnabled
            p[KEY_AI_POST_TRADE_COACH] = config.aiPostTradeCoachEnabled
            p[KEY_SMART_SCANNER] = config.smartScannerEnabled
            p[KEY_GEMINI_MODEL] = config.geminiModel
            p[KEY_DANGER_MODE] = config.dangerMarketMode
            p[KEY_MIN_ATR_BASE] = config.minAtrPctBase.toString()
            p[KEY_MAX_ATR_BASE] = config.maxAtrPctBase.toString()
            p[KEY_MAX_SL_PCT] = config.maxSlPct.toString()
            p[KEY_MAX_SPREAD_PCT] = config.maxSpreadPct.toString()
            p[KEY_MAX_FUNDING_ABS] = config.maxFundingRateAbs.toString()
            p[KEY_SL_ATR_OVERRIDE] = config.slAtrOverride?.toString().orEmpty()
            p[KEY_RR_OVERRIDE] = config.rrOverride?.toString().orEmpty()
            p[KEY_MAX_COST_R_OVERRIDE] = config.maxCostROverride?.toString().orEmpty()
            p[KEY_SKIP_IF_SL_EXCEEDS_CAP] = config.skipIfSlExceedsCap
            p[KEY_ANTI_CROWD_MODE] = config.antiCrowdMode
            p[KEY_SMART_MONEY_MODE] = config.smartMoneyMode
            p[KEY_BTC_BETA_MODE] = config.btcBetaMode
            p[KEY_MAX_SAME_SIDE] = config.maxSameSidePositions
            p[KEY_CORR_PENALTY] = config.correlationPenalty.toPlainString()
            p[KEY_MAX_MARGIN_FRACTION] = config.maxMarginFraction.toPlainString()
            p[KEY_REGIME_ROUTING] = config.regimeRoutingEnabled
            p[KEY_POST_ONLY_MAKER] = config.postOnlyMakerEnabled
            p[KEY_MARKET_FALLBACK_TIMEOUT] = config.marketFallbackOnTimeoutEnabled
            p[KEY_HARD_MARGIN_CAP] = config.hardMarginCapUsdt.toPlainString()
            p[KEY_INTELLIGENCE_MODE] = config.intelligenceMode.id
            p[KEY_AUTO_FALLBACK_PURE] = config.autoFallbackToPureOnLimit
            p[KEY_SHADOW_AI] = config.shadowAiEnabled
            p[KEY_AI_OVERLAY_MODE] = config.aiOverlayMode.id
            p[KEY_AI_OVERLAY_X] = config.aiOverlayPosX.coerceIn(0f, 1f)
            p[KEY_AI_OVERLAY_Y] = config.aiOverlayPosY.coerceIn(0f, 1f)
            p[KEY_MAKER_TP] = config.makerTpEnabled
            p[KEY_ORDERFLOW_FILTER] = config.orderflowFilterEnabled
            p[KEY_RS_FUNDING_GUARD] = config.rsFundingGuardEnabled
            p[KEY_RUNNER_MODE] = config.runnerModeEnabled
            p[KEY_FREE_ROLL_RISK] = config.freeRollRiskEnabled
            p[KEY_BREAKEVEN_R] = config.breakevenR.toString()
            p[KEY_PARTIAL_TP_R] = config.partialTpR.toString()
            p[KEY_LIVE_CONFIRMED] = config.liveConfirmed
            p[KEY_FULL_AUTO_MANAGE] = config.fullAutoManageEnabled
            p[KEY_DEMO_TESTNET_ENDPOINT] = config.useDemoTestnetEndpoint
            p[KEY_MACRO_BLACKOUT] = config.macroBlackoutWindowsUtc
            p[KEY_MAX_BETA_RISK] = config.maxPortfolioBetaRiskPct.toPlainString()
            p[KEY_MIN_LIQ_BUFFER] = config.minLiquidationBufferRatio.toString()
            p[KEY_AI_FAIL_OPEN] = config.aiFailOpenOnError
            p[KEY_BASIC_SETTINGS_MODE] = config.basicSettingsMode
            p[KEY_SCENARIO_PRESET] = config.activeScenarioPreset?.id.orEmpty()
            p[KEY_SESSION_PLAYBOOK] = config.sessionPlaybookEnabled
            p[KEY_CROWD_PAIN] = config.crowdPainSignalsEnabled
            p[KEY_EARLY_THESIS_DECAY] = config.earlyThesisDecayEnabled
            p[KEY_PYRAMIDING] = config.pyramidingEnabled
            p[KEY_BANDIT_WEIGHTING] = config.banditWeightingEnabled
            p[KEY_BTC_LEAD_LAG] = config.btcLeadLagEnabled
            p[KEY_OBI_FILTER] = config.obiFilterEnabled
            p[KEY_MEAN_TARGET_EXIT] = config.meanTargetExitEnabled
            p[KEY_TIME_DECAY_ROI] = config.timeDecayRoiEnabled
            p[KEY_LEADER_ROTATION] = config.leaderRotationEnabled
            p[KEY_SMART_LADDER] = config.smartLadderEnabled
            p[KEY_INTRABAR_ENTRY] = config.intrabarEntryEnabled
            val dtOvr = config.maxDailyTradesOverride
            if (dtOvr != null && dtOvr > 0) p[KEY_MAX_DAILY_TRADES_OVERRIDE] = dtOvr else p.remove(KEY_MAX_DAILY_TRADES_OVERRIDE)
            val cdOvr = config.cooldownMinutesOverride
            if (cdOvr != null && cdOvr > 0) p[KEY_COOLDOWN_MINUTES_OVERRIDE] = cdOvr else p.remove(KEY_COOLDOWN_MINUTES_OVERRIDE)
        }
    }

    suspend fun loadScorecardJson(): String =
        context.botPrefsDataStore.data.first()[KEY_AI_SCORECARD_JSON].orEmpty()

    suspend fun saveScorecardJson(json: String) {
        context.botPrefsDataStore.edit { it[KEY_AI_SCORECARD_JSON] = json }
    }

    suspend fun loadAiLearningJson(): String =
        context.botPrefsDataStore.data.first()[KEY_AI_LEARNING_JSON].orEmpty()

    suspend fun saveAiLearningJson(json: String) {
        context.botPrefsDataStore.edit { it[KEY_AI_LEARNING_JSON] = json }
    }

    companion object {
        private val KEY_LANGUAGE = stringPreferencesKey("app_language")
        private val KEY_ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        private val KEY_MODE = stringPreferencesKey("bot_mode")
        private val KEY_SYMBOLS = stringPreferencesKey("bot_symbols")
        private val KEY_INTERVAL = stringPreferencesKey("signal_interval")
        private val KEY_STRATEGIES = stringPreferencesKey("active_strategies")
        private val KEY_LEVERAGE = intPreferencesKey("leverage")
        private val KEY_BREAKEVEN = booleanPreferencesKey("breakeven")
        private val KEY_PAPER_WICK = booleanPreferencesKey("paper_wick_sim")
        private val KEY_MAX_OPEN_RISK = stringPreferencesKey("max_open_risk_pct")
        private val KEY_MAX_OPEN_RISK_UNSET = booleanPreferencesKey("max_open_risk_unset")
        private val KEY_MAX_MARGIN = stringPreferencesKey("max_portfolio_margin_pct")
        private val KEY_MAX_MARGIN_UNSET = booleanPreferencesKey("max_margin_unset")
        private val KEY_RISK_PER_TRADE = stringPreferencesKey("risk_per_trade")
        private val KEY_DAILY_LOSS = stringPreferencesKey("max_daily_loss_pct")
        private val KEY_MAX_DD = stringPreferencesKey("max_drawdown_pct")
        private val KEY_MAX_LOSSES = intPreferencesKey("max_consecutive_losses")
        private val KEY_PAPER_BALANCE = stringPreferencesKey("paper_balance")
        private val KEY_ENTRY_ORDER_TYPE = stringPreferencesKey("entry_order_type")
        private val KEY_PARTIAL_TP = booleanPreferencesKey("partial_tp_enabled")
        private val KEY_TRAILING_STOP = booleanPreferencesKey("trailing_stop_enabled")
        private val KEY_STRICT_FILTERS = booleanPreferencesKey("strict_entry_filters")
        private val KEY_TREND_PULLBACK = booleanPreferencesKey("trend_pullback_enabled")
        private val KEY_REQUIRE_CONSENSUS = booleanPreferencesKey("require_consensus")
        private val KEY_BTC_MACRO = booleanPreferencesKey("btc_macro_filter")
        private val KEY_TIME_STOP_BARS = intPreferencesKey("time_stop_bars")
        private val KEY_SESSION_FILTER = booleanPreferencesKey("session_filter_enabled")
        private val KEY_BIOMETRIC = booleanPreferencesKey("biometric_lock")
        private val KEY_AI_AUTO_NEWS_GATE = booleanPreferencesKey("ai_auto_news_gate")
        private val KEY_AI_PRE_ENTRY = booleanPreferencesKey("ai_pre_entry_filter")
        private val KEY_AI_POSITION_WATCHER = booleanPreferencesKey("ai_position_watcher")
        private val KEY_AI_AUTO_TUNER = booleanPreferencesKey("ai_auto_tuner")
        private val KEY_AI_POST_TRADE_COACH = booleanPreferencesKey("ai_post_trade_coach")
        private val KEY_SMART_SCANNER = booleanPreferencesKey("smart_scanner_enabled")
        private val KEY_GEMINI_MODEL = stringPreferencesKey("gemini_model")
        private val KEY_DANGER_MODE = booleanPreferencesKey("danger_market_mode")
        private val KEY_MIN_ATR_BASE = stringPreferencesKey("min_atr_pct_base")
        private val KEY_MAX_ATR_BASE = stringPreferencesKey("max_atr_pct_base")
        private val KEY_MAX_SL_PCT = stringPreferencesKey("max_sl_pct")
        private val KEY_MAX_SPREAD_PCT = stringPreferencesKey("max_spread_pct")
        private val KEY_MAX_FUNDING_ABS = stringPreferencesKey("max_funding_abs")
        private val KEY_SL_ATR_OVERRIDE = stringPreferencesKey("sl_atr_override")
        private val KEY_RR_OVERRIDE = stringPreferencesKey("rr_override")
        private val KEY_MAX_COST_R_OVERRIDE = stringPreferencesKey("max_cost_r_override")
        private val KEY_SKIP_IF_SL_EXCEEDS_CAP = booleanPreferencesKey("skip_if_sl_exceeds_cap")
        private val KEY_ANTI_CROWD_MODE = booleanPreferencesKey("anti_crowd_mode")
        private val KEY_SMART_MONEY_MODE = booleanPreferencesKey("smart_money_mode")
        private val KEY_BTC_BETA_MODE = booleanPreferencesKey("btc_beta_mode")
        private val KEY_MAX_SAME_SIDE = intPreferencesKey("max_same_side_positions")
        private val KEY_CORR_PENALTY = stringPreferencesKey("correlation_penalty")
        private val KEY_MAX_MARGIN_FRACTION = stringPreferencesKey("max_margin_fraction")
        private val KEY_REGIME_ROUTING = booleanPreferencesKey("regime_routing_enabled")
        private val KEY_POST_ONLY_MAKER = booleanPreferencesKey("post_only_maker_enabled")
        private val KEY_HARD_MARGIN_CAP = stringPreferencesKey("hard_margin_cap_usdt")
        private val KEY_INTELLIGENCE_MODE = stringPreferencesKey("intelligence_mode")
        private val KEY_AUTO_FALLBACK_PURE = booleanPreferencesKey("auto_fallback_pure")
        private val KEY_SHADOW_AI = booleanPreferencesKey("shadow_ai_enabled")
        private val KEY_AI_OVERLAY_MODE = stringPreferencesKey("ai_overlay_mode")
        private val KEY_AI_OVERLAY_X = floatPreferencesKey("ai_overlay_pos_x")
        private val KEY_AI_OVERLAY_Y = floatPreferencesKey("ai_overlay_pos_y")
        private val KEY_MAKER_TP = booleanPreferencesKey("maker_tp_enabled")
        private val KEY_ORDERFLOW_FILTER = booleanPreferencesKey("orderflow_filter_enabled")
        private val KEY_RS_FUNDING_GUARD = booleanPreferencesKey("rs_funding_guard_enabled")
        private val KEY_RUNNER_MODE = booleanPreferencesKey("runner_mode_enabled")
        private val KEY_FREE_ROLL_RISK = booleanPreferencesKey("free_roll_risk_enabled")
        private val KEY_BREAKEVEN_R = stringPreferencesKey("breakeven_r")
        private val KEY_PARTIAL_TP_R = stringPreferencesKey("partial_tp_r")
        private val KEY_MARKET_FALLBACK_TIMEOUT = booleanPreferencesKey("market_fallback_timeout")
        private val KEY_BUBBLE_FILTER = stringPreferencesKey("ai_bubble_filter")
        private val KEY_TELEMETRY_PILL = booleanPreferencesKey("ai_telemetry_pill")
        private val KEY_AI_PERSONA = stringPreferencesKey("ai_persona")
        private val KEY_COPILOT_MODE = booleanPreferencesKey("ai_copilot_mode")
        private val KEY_ASYNC_BIAS = booleanPreferencesKey("ai_async_bias")
        private val KEY_FALLBACK_PROVIDER = stringPreferencesKey("ai_fallback_provider")
        private val KEY_FALLBACK_MODEL = stringPreferencesKey("ai_fallback_model")
        private val KEY_CUSTOM_RULES = stringPreferencesKey("ai_custom_rules_json")
        private val KEY_WEBHOOK_ENABLED = booleanPreferencesKey("webhook_enabled")
        private val KEY_WEBHOOK_PORT = intPreferencesKey("webhook_port")
        private val KEY_CHASING_LIMIT = booleanPreferencesKey("chasing_limit_enabled")
        private val KEY_SCALED_EXIT = booleanPreferencesKey("scaled_exit_enabled")
        private val KEY_TWAP_SLICES = intPreferencesKey("twap_slices")
        private val KEY_EQUITY_CURVE_TRADING = booleanPreferencesKey("equity_curve_trading")
        private val KEY_REAL_CORRELATION = booleanPreferencesKey("real_correlation_enabled")
        private val KEY_LIQ_GUARD = booleanPreferencesKey("liq_guard_enabled")
        private val KEY_LIVE_CONFIRMED = booleanPreferencesKey("live_confirmed")
        private val KEY_FULL_AUTO_MANAGE = booleanPreferencesKey("full_auto_manage_enabled")
        private val KEY_WEEKLY_LOSS = stringPreferencesKey("max_weekly_loss_pct")
        private val KEY_DEMO_TESTNET_ENDPOINT = booleanPreferencesKey("use_demo_testnet_endpoint")
        private val KEY_MACRO_BLACKOUT = stringPreferencesKey("macro_blackout_windows_utc")
        private val KEY_MAX_BETA_RISK = stringPreferencesKey("max_portfolio_beta_risk_pct")
        private val KEY_MIN_LIQ_BUFFER = stringPreferencesKey("min_liq_buffer_ratio")
        private val KEY_BASIC_SETTINGS_MODE = booleanPreferencesKey("basic_settings_mode")
        private val KEY_SCENARIO_PRESET = stringPreferencesKey("active_scenario_preset")
        private val KEY_MAX_DAILY_TRADES_OVERRIDE = intPreferencesKey("max_daily_trades_override")
        private val KEY_COOLDOWN_MINUTES_OVERRIDE = intPreferencesKey("cooldown_minutes_override")
        private val KEY_AI_FAIL_OPEN = booleanPreferencesKey("ai_fail_open_on_error")
        private val KEY_AI_SCORECARD_JSON = stringPreferencesKey("ai_scorecard_json")
        private val KEY_AI_LEARNING_JSON = stringPreferencesKey("ai_learning_json")
        private val KEY_SESSION_PLAYBOOK = booleanPreferencesKey("alpha_session_playbook")
        private val KEY_CROWD_PAIN = booleanPreferencesKey("alpha_crowd_pain")
        private val KEY_EARLY_THESIS_DECAY = booleanPreferencesKey("alpha_early_thesis_decay")
        private val KEY_PYRAMIDING = booleanPreferencesKey("alpha_pyramiding")
        private val KEY_BANDIT_WEIGHTING = booleanPreferencesKey("alpha_bandit_weighting")
        private val KEY_BTC_LEAD_LAG = booleanPreferencesKey("alpha_btc_lead_lag")
        private val KEY_OBI_FILTER = booleanPreferencesKey("obi_filter_enabled")
        private val KEY_MEAN_TARGET_EXIT = booleanPreferencesKey("mean_target_exit_enabled")
        private val KEY_TIME_DECAY_ROI = booleanPreferencesKey("time_decay_roi_enabled")
        private val KEY_LEADER_ROTATION = booleanPreferencesKey("leader_rotation_enabled")
        private val KEY_SMART_LADDER = booleanPreferencesKey("smart_ladder_enabled")
        private val KEY_INTRABAR_ENTRY = booleanPreferencesKey("intrabar_entry_enabled")
    }
}

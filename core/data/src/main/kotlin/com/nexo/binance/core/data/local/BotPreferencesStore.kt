package com.nexo.binance.core.data.local

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.nexo.binance.core.model.AppLanguage
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotMode
import com.nexo.binance.core.model.EntryOrderType
import com.nexo.binance.core.model.StrategyId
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
        val rawStrats = prefs[KEY_STRATEGIES] ?: "trend,momentum"
        val strategies = rawStrats.split(",").mapNotNull { id ->
            StrategyId.entries.firstOrNull { it.id == id.trim().lowercase() }
        }.toSet().ifEmpty { setOf(StrategyId.TREND, StrategyId.MOMENTUM) }

        val maxOpenRisk = prefs[KEY_MAX_OPEN_RISK]?.takeIf { it.isNotBlank() }?.let { runCatching { BigDecimal(it) }.getOrNull() }
            ?: BigDecimal("0.005")
        val maxMargin = prefs[KEY_MAX_MARGIN]?.takeIf { it.isNotBlank() }?.let { runCatching { BigDecimal(it) }.getOrNull() }
            ?: BigDecimal("0.20")

        BotConfig(
            mode = BotMode.fromId(prefs[KEY_MODE] ?: BotMode.PAPER.id),
            symbols = symbols,
            signalInterval = prefs[KEY_INTERVAL] ?: "5m",
            activeStrategies = strategies,
            leverage = prefs[KEY_LEVERAGE] ?: 2,
            breakevenEnabled = prefs[KEY_BREAKEVEN] ?: true,
            paperWickSimulation = prefs[KEY_PAPER_WICK] ?: true,
            maxOpenRiskPct = if (prefs[KEY_MAX_OPEN_RISK_UNSET] == true) null else maxOpenRisk,
            maxPortfolioMarginPct = if (prefs[KEY_MAX_MARGIN_UNSET] == true) null else maxMargin,
            riskPerTrade = prefs[KEY_RISK_PER_TRADE]?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal("0.001"),
            maxDailyLossPct = prefs[KEY_DAILY_LOSS]?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal("0.01"),
            maxDrawdownPct = prefs[KEY_MAX_DD]?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal("0.06"),
            maxConsecutiveLosses = prefs[KEY_MAX_LOSSES] ?: 3,
            paperBalance = prefs[KEY_PAPER_BALANCE]?.let { runCatching { BigDecimal(it) }.getOrNull() } ?: BigDecimal("2000"),
            entryOrderType = EntryOrderType.fromId(prefs[KEY_ENTRY_ORDER_TYPE] ?: EntryOrderType.MARKET.id),
            partialTpEnabled = prefs[KEY_PARTIAL_TP] ?: false,
            trailingStopEnabled = prefs[KEY_TRAILING_STOP] ?: false,
            strictEntryFiltersEnabled = prefs[KEY_STRICT_FILTERS] ?: true,
            trendPullbackEnabled = prefs[KEY_TREND_PULLBACK] ?: false,
            requireConsensus = prefs[KEY_REQUIRE_CONSENSUS] ?: false,
            btcMacroFilterEnabled = prefs[KEY_BTC_MACRO] ?: false,
            timeStopBars = prefs[KEY_TIME_STOP_BARS] ?: 0,
            sessionFilterEnabled = prefs[KEY_SESSION_FILTER] ?: false,
            biometricLockEnabled = prefs[KEY_BIOMETRIC] ?: false,
            aiAutoNewsGateEnabled = prefs[KEY_AI_AUTO_NEWS_GATE] ?: false,
            aiPreEntryFilterEnabled = prefs[KEY_AI_PRE_ENTRY] ?: false,
            aiPositionWatcherEnabled = prefs[KEY_AI_POSITION_WATCHER] ?: false,
            aiAutoTunerEnabled = prefs[KEY_AI_AUTO_TUNER] ?: false,
            aiPostTradeCoachEnabled = prefs[KEY_AI_POST_TRADE_COACH] ?: false,
            smartScannerEnabled = prefs[KEY_SMART_SCANNER] ?: false,
            geminiModel = prefs[KEY_GEMINI_MODEL].orEmpty(),
            dangerMarketMode = prefs[KEY_DANGER_MODE] ?: false,
            minAtrPctBase = prefs[KEY_MIN_ATR_BASE]?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.0008,
            maxAtrPctBase = prefs[KEY_MAX_ATR_BASE]?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.004,
            maxSlPct = prefs[KEY_MAX_SL_PCT]?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.012,
            maxSpreadPct = prefs[KEY_MAX_SPREAD_PCT]?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.0008,
            maxFundingRateAbs = prefs[KEY_MAX_FUNDING_ABS]?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.0005,
            slAtrOverride = prefs[KEY_SL_ATR_OVERRIDE]?.toDoubleOrNull()?.takeIf { it > 0.0 },
            rrOverride = prefs[KEY_RR_OVERRIDE]?.toDoubleOrNull()?.takeIf { it > 0.0 },
            liveConfirmed = prefs[KEY_LIVE_CONFIRMED] ?: false
        )
    }

    suspend fun getConfig(): BotConfig = configFlow.first()

    suspend fun setLanguage(language: AppLanguage) {
        context.botPrefsDataStore.edit { it[KEY_LANGUAGE] = language.code }
    }

    suspend fun setOnboardingDone(done: Boolean) {
        context.botPrefsDataStore.edit { it[KEY_ONBOARDING_DONE] = done }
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
            p[KEY_LIVE_CONFIRMED] = config.liveConfirmed
        }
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
        private val KEY_LIVE_CONFIRMED = booleanPreferencesKey("live_confirmed")
    }
}

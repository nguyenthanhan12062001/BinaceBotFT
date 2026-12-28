# BotFT — Codebase Map

## Tech Stack & Build
- **App Name:** `BotFT` (`metadata.json`, `settings.gradle.kts`, `app/src/main/res/values/strings.xml`)
- **Package / Namespace / `applicationId`:** `com.nexo.binance` (all `com/example` removed)
- **Toolchain:** Gradle 9.3.1, AGP `9.1.1` (built-in Kotlin for Android modules), Kotlin `2.4.21`, KSP `2.3.14`, Compose BOM `2026.06.01`, Room `2.7.0`, DataStore `1.1.7`, Navigation Compose `2.8.9`, OkHttp `4.10.0`
- **SDK Targets:** `compileSdk = 37`, `targetSdk = 37`, `minSdk = 24`, Java/JVM `11`
- **CI / Release Workflow:** `.github/workflows/android-release.yml`
  - Uses GitHub Secrets: `RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_PASSWORD`, `RELEASE_KEY_ALIAS` (`upload`)
  - Runs `:core:engine:test` and `:app:assembleRelease`, uploads APK artifact, removes decoded keystore in `if: always()`.
  - Note: `app/build.gradle.kts` keeps `signingConfigs.release.keyAlias = "upload"`; update there only if the keystore alias changes.

## Module & Folder Map
- `:app` — Application shell (`BotApplication`, `AppContainer` injecting `GeminiRestClient` via Keystore or `BuildConfig.GEMINI_API_KEY`, `CryptoNewsAggregator`, `MainActivity`, `BotForegroundService`), manifest, launcher icons, dark launch theme.
- `:core:model` (pure Kotlin JVM) — Immutable trading & AI models (`AiModels.kt`: `GeminiModelOption`, `NewsHeadline` w/ `publishedAtMs`/`ageTag`, `AiRiskLevel`, `AiMarketBias`, `AiNewsGateStatus`, `AiChartAnalysis`, `AiBacktestAdvice`, `AiEntryDecision`, `AiWatchAction`, `AiPositionWatchAdvice`, `AiRegimeProposal`, `AiPostTradeAudit` w/ `learnedRuleVi`, `AiMemoryLesson`, `SmartScanPick`; `BotConfig` v7.2.0 incl. `geminiModel`, `aiAutoNewsGateEnabled`, `aiPreEntryFilterEnabled`, `aiPositionWatcherEnabled`, `aiAutoTunerEnabled`, `aiPostTradeCoachEnabled`, `smartScannerEnabled`, `slAtrOverride`, `rrOverride`, Maker/Taker, Partial TP, ATR Trailing, funding/spread limits, `strictEntryFiltersEnabled`, `trendPullbackEnabled`, `requireConsensus`, `btcMacroFilterEnabled`, `timeStopBars`, `sessionFilterEnabled`), `BotMode`, `EntryOrderType`, `IntervalProfile`, `StrategyId` (6 strategies: `TREND`, `MOMENTUM`, `MEAN_REV`, `SQUEEZE`, `LIQUIDITY_SWEEP`, `VWAP_REVERSION`), `EngineState`, `PositionSlot`, `ProtectionOrder`, `ClosedTradeRecord`, `SymbolMarketSnapshot`, `LogEvent`, `BacktestConfig/Result/GridCandidate`, `StrategyMetrics`, `TradeAnalytics`, `AppLanguage`.
- `:core:common` (pure Kotlin JVM) — `DecimalMath`, `Indicators` (EMA, RSI, ADX, ATR, Bollinger Bands, daily UTC `rollingSessionVwap`).
- `:core:engine` (pure Kotlin JVM) — `Strategies` + `ExtraStrategies` (`StrategyRegistry`: 6 strategies — EMA Pullback Trend, Momentum Breakout, Mean Reversion, Bollinger Squeeze Breakout, Liquidity Sweep Reversal, Session VWAP Reversion), `SmartSymbolScanner` (dynamic USDT-M watchlist ranker selecting Top 3 pairs by ATR/cost headroom, ADX, volume surge, funding, and spread), `RiskAndSizing`, `ExchangeClient`, `PaperExchange`, `TradingEngine` + `TradingEngineSupport` (async `entryAdvisor` hook with bounded risk multiplier, `applyAiWatchAdvice()`), `BacktestEngine` (Maker vs Taker + Out-of-Sample `runGridSearch()`), `AnalyticsCalculator`, JVM unit tests (`TradingEngineTest`).
- `:core:data` (Android library) — `BotDatabase` v3 (incl. `cached_news` 30d archive + `ai_memory` long-term lessons w/ `MIGRATION_2_3`), `BotPreferencesStore`, `AtomicStateStore`, `SecureCredentialVault` (AES-256-GCM for Binance, Telegram, and free Gemini API key), `BinanceFuturesClient`, `BinanceWebSocketClient`, `NewsHistorySupport` & `CryptoNewsAggregator` (concurrent 9-source crypto/macro RSS incl. Google News 30d + 30d Fear&Greed trajectory + 2-page Binance CMS + balanced 0-48h & 3-30d merge), `AiQuotaManager` (18 req/h sliding quota guard + `FAST` Flash-Lite vs `DEEP` model routing), `AiAutopilotCodec` & `GeminiRestClient` (direct OkHttp Free-Tier Gemini via `x-goog-api-key`, dynamic `GET /v1beta/models` discovery + 404 auto-fallback, zero Firebase AI Logic), `TelegramNotifier`, `AiMemoryManager` (30d `(Symbol x Strategy)` scorecard, closed-trade mistake learning, confidence reinforcement/decay, prompt memory injection), `AiAutopilotCoordinator` (Pre-Entry Filter 3.5s fail-open, 5m Position Watcher, 45m Verified Auto-Tuner gated by local `BacktestEngine.run` OOS check, Loss-Streak Post-Trade Coach, 15m Smart Symbol Scanner), `AiRuntimeCoordinator`, `BotRuntimeManager` + `RuntimeSupport` (autonomous loop, verify-before-cancel AI slot protection, `applyBacktestPreset()`, `auditTradesWithAi()`, `applyPostTradeAuditAdvice()`).
- `:core:designsystem` (Android library) — `BotFTTheme`, `BotStrings` / `LocalBotStrings` (live `system`/`vi`/`en`), `QuantComponents`, `QuantCharts`, `CandlestickChartSuite`.
- `:feature:<name>:api` & `:feature:<name>:impl`:
  - `onboarding` — Permissions & Time Sync gate.
  - `dashboard` — Hero equity/PnL, risk meters, bot controls, `WS`/`REST` badge, `DashboardAiAutopilotCard` (News Gate + Quota + Regime Auto-Tuner + Smart Scanner Top 3), multi-row market matrix, active slots, 6-strategy breakdown, recent events.
  - `chart` — Header, indicator pills, `CandlestickChartSuite`, `ChartAiCard` (`AI Chart Copilot` + breaking 0-48h & 3-30d macro news w/ age badges + News Gate scan).
  - `positions` — Open Hedge slots, directional `PositionRangeBar`, manual close confirmation, pending Algo protections.
  - `history` — Room-backed closed trades, analytics KPIs, `HistoryAiCoachCard` (`AI Audit Trades` + 1-tap `Apply Advice` + `AI Long-Term Memory & Mistakes` rules w/ delete/clear), underwater drawdown, signed PnL bar chart, 6-strategy breakdown, CSV export.
  - `backtest` — 70/30 IS/OOS simulator across all 6 strategies, `BacktestAiCard` (natural-language prompt -> `BacktestConfig`, AI Overfitting audit, 1-tap `Apply to Bot` for live/paper automation from Backtest & Grid Top 3).
  - `logs` — Live filterable log stream with `AI`/`SCAN`/`BT` events, pause-scroll, clear, and export.
  - `settings` — Language, mode, symbols, timeframe, 2x3 strategy grid (6 strategies), `SettingsAiAutopilotCard` (5 autonomous AI & Smart Scanner switches), filter toggles, risk rules, Keystore vault incl. `Gemini Key (Free)`, `Load Models` / model selector (`BotConfig.geminiModel`), `Test AI`, optional Telegram, safety actions.
- Reference/Docs: `/docs/STRATEGY_UPGRADE_PROPOSALS.md`, `/docs/AI_INTEGRATION_PROPOSALS.md`, `/futures_bot_v7/` (pruned to core reference only: `runtime/engine.py`, `runtime/exchange.py`, `config.py`, `README.md`, `CHANGELOG.md`, `HUONG_DAN_BOT.txt`, `VERSION`), `/tinhnangdachot.md` (confirmed spec), `/chuyphathanh.md` (Google Play Creator Program compliance notes).

## Entry Points & Core Flows
1. `BotApplication.onCreate()` -> initializes manual `AppContainer`.
2. `MainActivity.onCreate()` -> edge-to-edge dark bars, live `CompositionLocalProvider(LocalBotStrings provides stringsFor(language))`, routes to `OnboardingRoute.ROUTE` until `onboardingDone == true`, then 5-tab `NavigationBar` (`Dashboard`, `Chart`, `Positions`, `History`, `More` modal sheet -> `Backtest`, `Logs`, `Settings`, `Permissions`).
3. `BotForegroundService` (`foregroundServiceType="dataSync"`, `START_NOT_STICKY`) -> manual start/stop only (no `BOOT_COMPLETED`), registers `ConnectivityManager.NetworkCallback` to call `runtime.onNetworkAvailable()`, persistent notification with Pause/Stop actions, delegates to `BotRuntimeManager.startBot()` / `stopBot()`.
4. `BotRuntimeManager` -> seeds history via REST, streams live `@kline`/`@markPrice@1s` via `BinanceWebSocketClient` (auto-falling back to REST polling if disconnected), coordinates `TradingEngine`, `AiAutopilotCoordinator` (Pre-Entry, Watcher, Verified Tuner, Post-Trade Coach, Smart Scanner), `BinanceFuturesClient` / `PaperExchange`, `AtomicStateStore`, `LocalBotStore`, and optional `TelegramNotifier` off the UI thread.

## Key Contracts & Interfaces
- `ExchangeClient` (`:core:engine`) — Exchange abstraction implemented by `PaperExchange` and `BinanceFuturesClient`.
- Feature boundaries — Every `:feature:*:impl` depends only on its own `:api` and `:core:*`; zero cross-feature `:impl` imports.
- `TradingEngine` — Fail-closed slot state machine (`opening -> open -> closing`), `entryAdvisor` pre-entry hook with bounded scaling, verify-before-cancel SL/TP replacement (also used by `applyAiWatchAdvice`), Safety Halt, real `ClosedTradeRecord` persistence callbacks.

## Current State
- Complete multi-module Android project implemented and upgraded with 6 quantitative strategies, Smart Multi-Symbol Scanner, 4 autonomous AI capabilities, and quota-guarded dual-model routing; every `.kt` file kept under 500 lines.
- GitHub Actions release workflow created at `.github/workflows/android-release.yml` (unconfirmed on GitHub runner until pushed with the 4 secrets).

## Conventions & Gotchas
- **API 24 safety:** `:core:engine` uses UTC `SimpleDateFormat` (`synchronized`) instead of `java.time.*` so `minSdk = 24` runs without desugaring.
- **No secrets in code/logs:** Binance API Key/Secret, free Gemini API Key, and optional Telegram Token/Chat ID live in Android Keystore (`SecureCredentialVault`), with optional `BuildConfig.GEMINI_API_KEY` fallback via `.env`; `android:allowBackup="false"`.
- **Direct Gemini REST (No Firebase AI Logic):** AI requests run via `GeminiRestClient` (`x-goog-api-key` header) using user-entered free Gemini API keys so the app works directly on real phones without Firebase provisioning.
- **Geo-restriction handling:** Cloud emulator IPs may receive Binance USD-M Futures `HTTP 451`; errors are caught and surfaced in Dashboard/Chart banners instead of crashing.
- **No auto-start or ambiguous retry:** Service uses `START_NOT_STICKY`; ambiguous market entries are reconciled rather than retried.
- **Play Store note:** Crypto/trading apps are prohibited under the Google Play Creator Program (see `/chuyphathanh.md`).

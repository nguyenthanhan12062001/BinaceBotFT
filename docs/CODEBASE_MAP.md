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
- `:app` — Application shell (`BotApplication`, `AppContainer`, `MainActivity`, `BotForegroundService`), `ui/overlay/` (`AiFloatingPetOverlay`, `AiOverlayPanel`, `AiOverlayTabs`, `AiControlCenterSheet`, `AiQuantToolsSection`), manifest, launcher icons, dark launch theme.
- `:core:model` (pure Kotlin JVM) — Immutable trading & AI models (`TradingModels.kt`, `AiModels.kt`, `QuantModels.kt`, `AiSuiteModels.kt`), incl. `BotConfig`, `QuantMetrics`, `WalkForwardWindowStats`, `GridBotPlan`, `FundingArbitrageOpportunity`, `WebhookSignal`, `ArenaParticipantStats`, `LiquidationAlert`, `AiPersona`, `AiCustomRule`, `AiContextBias`, `AiPendingApproval`, `AiScorecardSnapshot`, `AiOverlayPreferences`, `BotScenarioPreset`, `StrategyId`, `ClosedTradeRecord`, `BacktestConfig/Result/GridCandidate`, `TradeAnalytics`.
- `:core:common` (pure Kotlin JVM) — `DecimalMath`, `Indicators` (EMA, RSI, ADX, ATR, Bollinger Bands, daily UTC `rollingSessionVwap`).
- `:core:engine` (pure Kotlin JVM) — `Strategies` + `ExtraStrategies` (`StrategyRegistry`), `SmartSymbolScanner`, `RiskAndSizing`, `ExchangeClient`, `PaperExchange`, `EntryExecutor` + `SmartExecution` (`chaseLimitPrice`, `scaledExitLevels`, `planTwapSlices`), `TradingEngine` + `TradingEngineSupport` (majority voting, verify-before-cancel `LIMIT`/`STOP_MARKET` protection, multi-target scaled exit, `applyAiWatchAdvice()`), `InstitutionalRisk` (Equity Curve Trading, Pearson Correlation Matrix, Liquidation Distance Guard), `GridBotPlanner`, `FundingArbitrageScanner`, `TradingViewWebhookParser`, `QuantLab` + `ShadowPaperArena`, `BacktestEngine` (1m intra-bar resolution, historical funding drag, Sharpe/Sortino/Calmar/Monte Carlo, 3-window Walk-Forward), `AnalyticsCalculator`, JVM unit tests (`TradingEngineTest`, `ProfitGuardsTest`, `CommercialQuantTest`).
- `:core:data` (Android library) — `BotDatabase` v5 (`cached_news`, `ai_memory` w/ `PINNED` protection, MFE/MAE columns), `BotPreferencesStore` (`dangerMarketMode`, `AiOverlayPreferences`, `AiCustomRule` list), `AtomicStateStore`, `SecureCredentialVault` (AES-256-GCM for Binance, Telegram, Gemini Key, Multi-LLM Fallback Key, Webhook Token), `BinanceFuturesClient`, `BinanceTelemetryClient` (`/fapi/v1/fundingRate`, `/fapi/v2/positionRisk`), `BinanceWebSocketClient`, `BinanceUserDataStream`, `ExchangeGuardrailsHelper`, `NewsHistorySupport` & `CryptoNewsAggregator`, `AiQuotaManager`, `AiAutopilotCodec` & `GeminiRestClient` + `OpenAiCompatProvider` (Groq/OpenRouter/DeepSeek JSON & chat fallback), `AiCopilotService` (2-layer grounded prompt + live snapshot), `AiContextBiasCache`, `AiScorecardTracker`, `AiApprovalQueue`, `LocalWebhookServer` (`127.0.0.1` opt-in), `AiControlFacade`, `TelegramNotifier` (incl. Heartbeat & Daily UTC Summary), `AiMemoryManager` (pinning, verification, dual learning), `AiAutopilotCoordinator`, `AiRuntimeCoordinator`, `RuntimeLoopHelper`, `RuntimeMaintenanceHelper`, `BotRuntimeManager` + `RuntimeSupport`.
- `:core:designsystem` (Android library) — `BotFTTheme`, `BotStrings` / `LocalBotStrings` (live `system`/`vi`/`en`), `QuantComponents`, `QuantCharts`, `CandlestickChartSuite`.
- `:feature:<name>:api` & `:feature:<name>:impl`:
  - `onboarding` — Permissions & Time Sync gate.
  - `dashboard` — Hero equity/PnL, risk meters, bot controls, `WS`/`REST` + `DANGER` badges, `DashboardAiAutopilotCard` (News Gate + Quota + Regime Auto-Tuner + Smart Scanner Top 3), multi-row market matrix, active slots, 7-strategy breakdown, recent events.
  - `chart` — Header, indicator pills, `CandlestickChartSuite`, `ChartAiCard` (`AI Chart Copilot` + breaking 0-48h & 3-30d macro news w/ age badges + News Gate scan).
  - `positions` — Open Hedge slots, directional `PositionRangeBar`, manual close confirmation, pending Algo protections.
  - `history` — Room-backed closed trades, analytics KPIs, `HistoryAiCoachCard` (`AI Audit Trades` + 1-tap `Apply Advice` + `AI Long-Term Memory & Mistakes` rules w/ delete/clear), underwater drawdown, signed PnL bar chart, 7-strategy breakdown, CSV export.
  - `backtest` — 70/30 IS/OOS simulator across all 7 strategies, `BacktestAiCard` (natural-language prompt -> `BacktestConfig`, AI Overfitting audit, 1-tap `Apply to Bot` for live/paper automation from Backtest & Grid Top 3).
  - `logs` — Live filterable log stream with `AI`/`SCAN`/`BT` events, pause-scroll, clear, and export.
  - `settings` — Language, mode, 1-tap Market Scenario Presets (`Safe`, `Overnight`, `Danger Hunt`), Danger Market Mode toggle, symbols, timeframe, balanced 7-strategy grid, `SettingsAiAutopilotCard` (5 autonomous AI & Smart Scanner switches), filter toggles, risk rules, Keystore vault incl. `Gemini Key (Free)`, `Load Models` / model selector (`BotConfig.geminiModel`), `Test AI`, optional Telegram, safety actions.
- Reference/Docs: `/docs/STRATEGY_UPGRADE_PROPOSALS.md`, `/docs/AI_INTEGRATION_PROPOSALS.md`, `/futures_bot_v7/` (pruned to core reference only: `runtime/engine.py`, `runtime/exchange.py`, `config.py`, `README.md`, `CHANGELOG.md`, `HUONG_DAN_BOT.txt`, `VERSION`), `/tinhnangdachot.md` (confirmed spec), `/chuyphathanh.md` (Google Play Creator Program compliance notes).

## Entry Points & Core Flows
1. `BotApplication.onCreate()` -> initializes manual `AppContainer`.
2. `MainActivity.onCreate()` -> edge-to-edge dark bars, live `CompositionLocalProvider(LocalBotStrings provides stringsFor(language))`, routes to `OnboardingRoute.ROUTE` until `onboardingDone == true`, then 5-tab `NavigationBar` (`Dashboard`, `Chart`, `Positions`, `History`, `More` modal sheet -> `Backtest`, `Logs`, `Settings`, `Permissions`).
3. `BotForegroundService` (`foregroundServiceType="dataSync"`, `START_NOT_STICKY`) -> manual start/stop only (no `BOOT_COMPLETED`), registers `ConnectivityManager.NetworkCallback` to call `runtime.onNetworkAvailable()`, persistent notification with Pause/Stop actions, delegates to `BotRuntimeManager.startBot()` / `stopBot()`.
4. `BotRuntimeManager` -> seeds history via REST, streams live `@kline`/`@markPrice@1s` via `BinanceWebSocketClient` (auto-falling back to REST polling if disconnected), coordinates `TradingEngine`, `AiAutopilotCoordinator` (Pre-Entry, Watcher, Verified Tuner, Post-Trade Coach, Smart Scanner), `BinanceFuturesClient` / `PaperExchange`, `AtomicStateStore`, `LocalBotStore`, and optional `TelegramNotifier` off the UI thread.

## Key Contracts & Interfaces
- `ExchangeClient` (`:core:engine`) — Exchange abstraction implemented by `PaperExchange` and `BinanceFuturesClient`.
- Feature boundaries — Every `:feature:*:impl` depends only on its own `:api` and `:core:*`; zero cross-feature `:impl` imports.
- `TradingEngine` — Fail-closed slot state machine (`opening -> open -> closing`), `resolveStrategyVote` majority voting, `entryAdvisor` pre-entry hook with bounded scaling, verify-before-cancel SL/TP replacement (also used by `applyAiWatchAdvice`), Safety Halt, real `ClosedTradeRecord` persistence callbacks.

## Current State
- Complete multi-module Android project implementing all 5 stages of `/public/assets/aistudio/dexuatbot__1__1a22dd28.md`: event-driven `BinanceUserDataStream`, Position Guard loop, Async AI Context Bias, Quant Lab (1m intra-bar, historical funding, Sharpe/Sortino/Calmar, Monte Carlo, 3-window Walk-Forward, Shadow Paper Arena), Institutional Risk (Equity Curve Trading, Pearson Correlation Matrix, Liquidation Guard), Smart Execution (Chasing Limit, Scaled Exit, TWAP), Grid Bot Planner, Funding Arb Scanner, Local TradingView Webhook Server, Multi-LLM Fallback, AI Scorecard, Persona/Custom Rules + Pinning, 2-layer AI Copilot Chat, Co-Pilot Approval Cards, upgraded Edge-Dock Pet Overlay & 5-tab AI Control Center.
- Verified locally: `compile_applet` succeeds and `:core:engine:test` passes (`TradingEngineTest`, `ProfitGuardsTest`, `CommercialQuantTest`); every production `.kt` file is strictly under 500 lines.
- GitHub Actions release workflow created at `.github/workflows/android-release.yml` (unconfirmed on GitHub runner until pushed with the 4 secrets).

## Conventions & Gotchas
- **API 24 safety:** `:core:engine` uses UTC `SimpleDateFormat` (`synchronized`) instead of `java.time.*` so `minSdk = 24` runs without desugaring.
- **No secrets in code/logs:** Binance API Key/Secret, free Gemini API Key, and optional Telegram Token/Chat ID live in Android Keystore (`SecureCredentialVault`), with optional `BuildConfig.GEMINI_API_KEY` fallback via `.env`; `android:allowBackup="false"`.
- **Direct Gemini REST (No Firebase AI Logic):** AI requests run via `GeminiRestClient` (`x-goog-api-key` header) using user-entered free Gemini API keys so the app works directly on real phones without Firebase provisioning.
- **Geo-restriction handling:** Cloud emulator IPs may receive Binance USD-M Futures `HTTP 451`; errors are caught and surfaced in Dashboard/Chart banners instead of crashing.
- **No auto-start or ambiguous retry:** Service uses `START_NOT_STICKY`; ambiguous market entries are reconciled rather than retried.
- **Play Store note:** Crypto/trading apps are prohibited under the Google Play Creator Program (see `/chuyphathanh.md`).

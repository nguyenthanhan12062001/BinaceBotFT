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
- `:app` — Application shell (`BotApplication`, `AppContainer`, `MainActivity`, `BotForegroundService`), manifest, launcher icons, dark launch theme.
- `:core:model` (pure Kotlin JVM) — Immutable trading models, `BotConfig` (Maker/Taker, Partial TP, ATR Trailing, funding/spread limits, `strictEntryFiltersEnabled`, `trendPullbackEnabled`, `requireConsensus`, `btcMacroFilterEnabled`, `timeStopBars`, `sessionFilterEnabled`), `BotMode`, `EntryOrderType`, `IntervalProfile`, `StrategyId`, `EngineState`, `PositionSlot`, `ProtectionOrder`, `ClosedTradeRecord` (interval, SL/TP %, feeTier), `SymbolMarketSnapshot` (`skipHint`, funding/spread), `LogEvent`, `BacktestConfig/Result/GridCandidate`, `StrategyMetrics`, `TradeAnalytics`, `AppLanguage`.
- `:core:common` (pure Kotlin JVM) — `DecimalMath`, `Indicators` (EMA, RSI, ADX, ATR, Bollinger Bands).
- `:core:engine` (pure Kotlin JVM) — `Strategies` (`StrategyRegistry`: upgraded anti-fakeout close-location, body quality, RSI/ADX/ATR/slope, BB-expansion guard, optional Trend pullback mode), `RiskAndSizing` (Maker/Taker cost, Partial TP trigger, ATR trailing stop), `ExchangeClient`, `PaperExchange` (partial-close aware), `TradingEngine` (Partial TP, Trailing Stop, Time-Stop, funding/spread guard, consensus ≥ 2, BTC macro regime filter, UTC weekend session filter, explicit skip logs), `BacktestEngine` (Maker vs Taker side-by-side + Out-of-Sample `runGridSearch()`), `AnalyticsCalculator` (per-strategy `StrategyMetrics`), JVM unit tests (`TradingEngineTest`).
- `:core:data` (Android library) — `BotDatabase` v2 (Room: trades with interval/SL/TP/feeTier, logs, equity snapshots, cached 1m candles + `LocalBotStore`), `BotPreferencesStore` (DataStore incl. all strategy filter toggles), `AtomicStateStore` (atomic temp+fsync+rename JSON incl. `partialTpTaken`/`trailingAnchorPrice`), `SecureCredentialVault` (Android Keystore AES-256-GCM), `BinanceFuturesClient` (USD-M Hedge Mode, Isolated Margin, Algo Conditional Orders, `/fapi/v1/time` sync, funding & book spread), `BinanceWebSocketClient` (combined `@kline` + `@markPrice@1s` with exponential backoff reconnect), `TelegramNotifier` (300s spam dedup), `BotRuntimeManager` (WS + REST fallback, `onNetworkAvailable()`, `resetPaperAccount()`, `btcTrendProvider`, `runBacktestGridSearch()`, `skipHint`).
- `:core:designsystem` (Android library) — `BotFTTheme` (dark quant terminal palette `#0B0E14`/`#131822`, bundled `Inter` + `JetBrains Mono`), `BotStrings` / `LocalBotStrings` (live `system`/`vi`/`en`), `QuantComponents`, `QuantCharts`, `CandlestickChartSuite` (right price axis tags, floating crosshair tooltip, EMA 8/21/50, BB, crossover markers, Volume & RSI/ADX sub-panels, `detectTransformGestures`).
- `:feature:<name>:api` (pure Kotlin JVM contracts, routes, immutable `UiState`, sealed `UiEvent`/`Effect`) & `:feature:<name>:impl` (ViewModel + Compose UI):
  - `onboarding` — Permissions & Time Sync gate (`POST_NOTIFICATIONS`, battery optimization, Binance time sync, risk acknowledgement).
  - `dashboard` — Hero equity/PnL, risk meters, bot controls (disabled Pause when stopped + reset-on-stop + dynamic helper caption), `WS`/`REST` link badge, market & signal matrix with countdown, `skipHint`, and funding/spread readout, active slots preview, strategy breakdown, recent events (local timezone), non-fatal `syncError` warning banner.
  - `chart` — Mockup-aligned header with coin badge & symbol dropdown, indicator pills (`EMA 8/21`, `EMA 50`, `BB`, `RSI`, `ADX`), interactive `CandlestickChartSuite`, and error empty state.
  - `positions` — Open Hedge slots, directional `PositionRangeBar`, manual close confirmation, pending Algo protections.
  - `history` — Room-backed closed trades (with interval, fee tier, SL/TP % metadata), analytics KPIs, underwater drawdown, signed PnL bar chart, per-strategy `Trades / Win% / PF / DD` breakdown, CSV export (`ACTION_SEND`).
  - `backtest` — 70/30 In-Sample / Out-of-Sample simulator with cached 1m candles, Maker vs Taker toggle & side-by-side comparison, Out-of-Sample Grid Search optimizer (`Top 3`), equity/drawdown chart.
  - `logs` — Live filterable log stream (local timezone) with `SCAN`/`Skip` events, pause-scroll, clear, and share export.
  - `settings` — Mockup-aligned `SettingsScreen` + `SettingsComponents`: live language pills, mode pills (`PAPER`/`TESTNET`/`LIVE` with 3-checkbox + exact `YES` gate), dropdown/stepper risk rows (`%` equity), toggles for BE, Paper Wick, Maker/Limit entry, Partial TP, ATR Trailing Stop, Strict Anti-Fakeout Filters, Trend Pullback Entry, Consensus ≥ 2, BTC Macro Filter, Time-Stop (12 bars), Skip Weekend Session, Keystore API vault, optional Telegram badge/fields (`Không bắt buộc`), safety halt/baseline reset, and Paper-only account reset.
- Reference/Docs: `/docs/STRATEGY_UPGRADE_PROPOSALS.md`, `/docs/AI_INTEGRATION_PROPOSALS.md`, `/futures_bot_v7/` (pruned to core reference only: `runtime/engine.py`, `runtime/exchange.py`, `config.py`, `README.md`, `CHANGELOG.md`, `HUONG_DAN_BOT.txt`, `VERSION`), `/tinhnangdachot.md` (confirmed spec), `/chuyphathanh.md` (Google Play Creator Program compliance notes).

## Entry Points & Core Flows
1. `BotApplication.onCreate()` -> initializes manual `AppContainer`.
2. `MainActivity.onCreate()` -> edge-to-edge dark bars, live `CompositionLocalProvider(LocalBotStrings provides stringsFor(language))`, routes to `OnboardingRoute.ROUTE` until `onboardingDone == true`, then 5-tab `NavigationBar` (`Dashboard`, `Chart`, `Positions`, `History`, `More` modal sheet -> `Backtest`, `Logs`, `Settings`, `Permissions`).
3. `BotForegroundService` (`foregroundServiceType="dataSync"`, `START_NOT_STICKY`) -> manual start/stop only (no `BOOT_COMPLETED`), registers `ConnectivityManager.NetworkCallback` to call `runtime.onNetworkAvailable()`, persistent notification with Pause/Stop actions, delegates to `BotRuntimeManager.startBot()` / `stopBot()`.
4. `BotRuntimeManager` -> seeds history via REST, streams live `@kline`/`@markPrice@1s` via `BinanceWebSocketClient` (auto-falling back to REST polling if disconnected), coordinates `TradingEngine`, `BinanceFuturesClient` / `PaperExchange`, `AtomicStateStore`, `LocalBotStore`, and optional `TelegramNotifier` off the UI thread.

## Key Contracts & Interfaces
- `ExchangeClient` (`:core:engine`) — Exchange abstraction implemented by `PaperExchange` and `BinanceFuturesClient`.
- Feature boundaries — Every `:feature:*:impl` depends only on its own `:api` and `:core:*`; zero cross-feature `:impl` imports.
- `TradingEngine` — Fail-closed slot state machine (`opening -> open -> closing`), verify-before-cancel SL/TP replacement, Safety Halt, real `ClosedTradeRecord` persistence callbacks.

## Current State
- Complete multi-module Android project implemented and verified:
  - `compile_applet`: passed.
  - `./gradlew :core:engine:test --no-daemon`: passed.
  - Zero `com.example` references remaining in Android modules.
- GitHub Actions release workflow created at `.github/workflows/android-release.yml` (unconfirmed on GitHub runner until pushed with the 4 secrets).

## Conventions & Gotchas
- **API 24 safety:** `:core:engine` uses UTC `SimpleDateFormat` (`synchronized`) instead of `java.time.*` so `minSdk = 24` runs without desugaring.
- **No secrets in code/logs:** Binance API Key/Secret and optional Telegram Token/Chat ID live only in Android Keystore (`SecureCredentialVault`); `android:allowBackup="false"`.
- **Geo-restriction handling:** Cloud emulator IPs may receive Binance USD-M Futures `HTTP 451` (no official alternative USD-M Futures domain exists); errors are caught and surfaced in Dashboard/Chart banners instead of crashing.
- **No auto-start or ambiguous retry:** Service uses `START_NOT_STICKY`; ambiguous market entries are reconciled rather than retried.
- **Play Store note:** Crypto/trading apps are prohibited under the Google Play Creator Program (see `/chuyphathanh.md`).

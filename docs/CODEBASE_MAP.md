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
- `:core:model` (pure Kotlin JVM) — Immutable trading & AI models (`TradingModels.kt`, `ExchangeSyncModels.kt`, `AiModels.kt`, `QuantModels.kt`, `AiSuiteModels.kt`), incl. `PositionSlot` (`regime`, `invalidationThesisVi`, `lastDcaTimeMs`), `ExitPlan` (`scaledStep`, `dcaCount`), `PaperStoreState` (`totalFeeByCid`, `exitPriceByCid`), `ClosedTradeRecord.regime`, `OrderflowSnapshot.orderBookImbalance`, `SymbolMarketSnapshot` (`rsRank`, `rsTotalSymbols`, `obi`, `formingRangePct`, `adaptiveRegime`), `AiMarketBriefing`, `AiWatchAction` (`HOLD`, `MOVE_BE`, `TIGHTEN_TRAIL`, `TAKE_PARTIAL_NOW`, `EXTEND_TP`, `CLOSE_EARLY`), `AiPositionWatchAdvice` (`partialPct`, `thesisInvalidated`), `AiRegimeProposal`, `BotConfig` (`obiFilterEnabled`, `meanTargetExitEnabled`, `timeDecayRoiEnabled`, `leaderRotationEnabled`, `smartLadderEnabled`, `intrabarEntryEnabled`, safer `runnerModeEnabled = false` default), `TimeframeProfile`, `BotScenarioPreset`, `BacktestBenchmarkType` / `BacktestBenchmarkEntry`, `StrategyId` (9 real strategies + `EXTERNAL`) & `StrategyExitGroup` (`TREND_FOLLOWING`, `MEAN_REVERSION`).
- `:core:common` (pure Kotlin JVM) — `DecimalMath`, `Indicators` (EMA, RSI, ADX, ATR, Bollinger Bands, daily UTC `rollingSessionVwap`).
- `:core:engine` (pure Kotlin JVM) — `Strategies` (incl. BOS + Retest in `TrendStrategy` & Tight-Coil / overstretch filter in `MomentumStrategy`) + `AlphaStrategies` (`SessionOrbStrategy`, beta-adjusted residual `PairSpreadStrategy`) + `ExtraStrategies` (`StrategyRegistry`), `SmartSymbolScanner`, `LeaderRotationHelper` (cross-sectional RS vs BTC ranking), `SmartScalpLadder` (`HYPER_SCALP` 3-step DCA laddering), `IntrabarEntryHelper` (mid-candle qualification, partial-bar volume normalization, `(symbol, openTime, side)` anti-spam cache), `RiskAndSizing` (`expectedWorthCost()`, `applyMeanTargetAdjustment()`, `effectiveBreakevenR()`, 2-phase trailing), `AdaptiveRegimeDetector` (uses 6-bar impulse & ADX guards to prevent false `CHOPPY_WHIPSAW` freezes; supports breakout weights in `QUIET_RANGE`), `RegimeRouter`, `ProfitGuards` (incl. L1 `checkObiGuard()`), `ConvictionScorer`, `AiEntrySizingHelper`, `AiWatchActionExecutor`, `TradingEnginePipelineHelper`, `TradingEngine` (DCA ladder tranches, `evaluateTimeDecayExit`, portfolio caps, live `flowProvider`), `TradingEngineSupport`, `EntryExecutor` (reconciled GTX cancel on toxic L1 OBI flip), `ExternalSlotHelper`, `PaperExchange`, `SimulatedExchange` (weighted avg entry on DCA/pyramiding), `InstitutionalRisk`, `BacktestEngine` (BTC residual cross-pair, Leader RS rotation, Smart Ladder DCA & Time-Decay ROI sim).
- `:core:data` (Android library) — `BotDatabase` v6, `BotPreferencesStore` + `AtomicStateStore` (persists `dcaCount`, `lastDcaTimeMs`, `intrabarEntryEnabled`, and strategy/ladder flags), `SecureCredentialVault`, `BinanceFuturesClient` (`BookTickerQuote` bid/ask qty + spread) + `BinanceAccountReader`, `BinanceTelemetryClient`, `BinanceWebSocketClient` (L1 `BookTickerUpdate` w/ `bidQty`/`askQty`), `BinanceUserDataStream`, `MarketDataFeed` (captures forming candles on WS & REST fallback, populates `formingRangePct`, `adaptiveRegime`, L1 `obiBySymbol`, `leaderRankBySymbol`, `PairSpreadStrategy` signals), `RuntimeLoopHelper` (`processClosedCandles`, `processIntrabarEntries`), `RuntimeSupport` (`HYPER_SCALP` w/ `MOMENTUM`, `smartLadderEnabled`, widened `maxSpreadPct`), `AiCopilotService` / `AiControlFacade` (includes `formingRangePct`, recent 6-bar span, watchlist overview, Chart `activeSymbol` sync), `LiveSnapshotHelper`, `BotRuntimeManager`.
- `:core:designsystem` (Android library) — `BotFTTheme`, `BotStrings` / `LocalBotStrings` (live `system`/`vi`/`en`), `QuantComponents`, `QuantCharts`, `CandlestickChartSuite`.
- `:feature:<name>:api` & `:feature:<name>:impl`:
  - `onboarding` — Permissions & Time Sync gate.
  - `dashboard` — Hero equity/realized-wallet/uPnL, risk meters, bot controls, `WS`/`REST` + `DANGER` badges, `DashboardAiAutopilotCard`, multi-row market matrix w/ `#rank/total` RS chip & live `OBI %` inspection, active + unmanaged exchange slots peek, 9-strategy breakdown, recent events.
  - `chart` — Header, indicator pills, `CandlestickChartSuite`, `ChartAiCard`, syncs selected symbol to `AiControlFacade.activeSymbol`.
  - `positions` — Open Hedge slots, directional `PositionRangeBar`, unmanaged exchange positions (`ExchangeExternalPositionCard`) w/ 1-tap adopt/close actions.
  - `history` — Room-backed closed trades, analytics KPIs, `HistoryAiCoachCard`, underwater drawdown, signed PnL bar chart, 9-strategy breakdown & filter chips, CSV export.
  - `backtest` — Multi-mode IS/Validation/Locked-Test simulator, Batch Benchmark (`8 Presets`, `Timeframes`, `9 Strategies`, `Exits & Filters`), `BacktestAiCard`, and Grid Top 3.
  - `logs` — Live filterable log stream with `AI`/`SCAN`/`BT`/`INTRABAR` events.
  - `settings` — 4-tab layout (`GENERAL`, `STRATEGY` w/ 3×3 strategy grid + toggles for Intrabar Entry, Smart Ladder, Leader Rotation, L1 OBI, Mean-Target, Time-Decay ROI, `RISK_AI`, `API_SAFETY`), preset diff preview & rollback.
- Docs: `docs/CODEBASE_MAP.md`.

## Entry Points & Core Flows
1. `BotApplication.onCreate()` -> initializes manual `AppContainer`.
2. `MainActivity.onCreate()` -> edge-to-edge dark bars, live `CompositionLocalProvider(LocalBotStrings provides stringsFor(language))`, routes to `OnboardingRoute.ROUTE` until `onboardingDone == true`, then 5-tab `NavigationBar` (`Dashboard`, `Chart`, `Positions`, `History`, `More` modal sheet -> `Backtest`, `Logs`, `Settings`, `Permissions`).
3. `BotForegroundService` (`foregroundServiceType="dataSync"`, `START_NOT_STICKY`) -> manual start/stop only (no `BOOT_COMPLETED`), registers `ConnectivityManager.NetworkCallback` to call `runtime.onNetworkAvailable()`, persistent notification with Pause/Stop actions, delegates to `BotRuntimeManager.startBot()` / `stopBot()`.
4. `BotRuntimeManager` -> seeds history via REST, streams live `@kline`/`@markPrice@1s` via `BinanceWebSocketClient` (auto-falling back to REST polling if disconnected), evaluates both closed-bar and mid-candle intrabar setups via `RuntimeLoopHelper`, coordinates `TradingEngine`, `AiAutopilotCoordinator` (Pre-Entry, Watcher, Verified Tuner, Post-Trade Coach, Smart Scanner w/ `setupSymbols`, timeframe-scaled Starvation Doctor), `BinanceFuturesClient` + `BinanceAccountReader`, `AtomicStateStore`, `LocalBotStore`, and optional `TelegramNotifier` off the UI thread.

## Key Contracts & Interfaces
- `ExchangeClient` (`:core:engine`) — Exchange abstraction implemented by `PaperExchange` and `BinanceFuturesClient`.
- Feature boundaries — Every `:feature:*:impl` depends only on its own `:api` and `:core:*`; zero cross-feature `:impl` imports.
- `TradingEngine` — Fail-closed slot state machine (`opening -> open -> closing`), `resolveStrategyVote` majority voting, `entryAdvisor` pre-entry hook with bounded scaling, verify-before-cancel SL/TP replacement (also used by `applyAiWatchAdvice`), Safety Halt (`foreign position` consolidation), safe `finalizeSlot` (preserves protections within 60s grace window), `adoptExternalPosition` / `closeExternalPosition`, real `ClosedTradeRecord` persistence callbacks.

## Current State
- Complete multi-module Android project with persisted `scaledStep` & paper fees/exit prices, backtest single-trade partial aggregation & fill-bar SL check, resting maker fills, non-blocking/same-candle `reversal`, `ConcurrentHashMap` & diff-based feed cache, scoped `tradeResult`, `StrategyExitGroup` exits, 2-phase trailing, smart `timeStopBars`, unlocked `SmartSymbolScanner`, BOS + Retest, crash-proof `Đóng trên sàn` / `Nhận + Đặt SL/TP` / manual close handling with live position mode & `stepSize` quantization, and 15m/30m detailed Telegram reporting.
- **CaiTien Bot 2.0 Upgrades Integrated:**
  - Upgraded `HYPER_SCALP` preset to `SMART_SCALP_5M` (5m timeframe, `postOnly=true`, `marketFallback=false`, `slAtr=1.8`, `rr=1.35`, `maxCostR=0.30`, Maker-first).
  - Upgraded `BOT_CONFIG` default strategies to 6 core strategies including Sideway/Maker (`TREND`, `MOMENTUM`, `MEAN_REVERSION`, `VWAP_REVERSION`, `LIQUIDITY_SWEEP`, `SQUEEZE`).
  - Upgraded `MicroGridRangeHelper` with narrow-box ATR rank rule and direct Bollinger Band wick-rejection entry/TP mode.
  - Upgraded `EntryExecutor` to disallow Market fallback on Reversal and bound Momentum chasing (`0.04%` / 2 ticks max).
  - Upgraded `SmartSymbolScanner` with anchor sub-fee 3-cycle rotation into top ATR/Cost alts.
  - Upgraded AI Autopilot with interval-aware OOS sample thresholds, targetPreset merging, and `Bác sĩ Kèo` trade starvation diagnostics with 1-tap fix buttons.
  - Upgraded `TelegramNotifier` & `TelegramCardFormatter` with HTML formatting, Silent Digest (`disable_notification=true`), inline action buttons (`be:`, `pt:`, `cl:`, `ta:`, `tr:`, `df:`), and slash commands (`/positions`, `/pnl`, `/skip`, `/preset`).
  - Upgraded UI/UX with `DashboardRegimeMindStrip` skip/risk badges, net R:R after fees on position cards, and `lossStreakRiskHalf` (0.5x risk scaling after 3 consecutive losses).
- **Alpha & Smart-Ladder Upgrades Integrated:**
  - 4 core execution fixes: `meanTargetExitEnabled` (equilibrium BB/VWAP TP), `timeDecayRoiEnabled` (progressive TP tightening + early green exit), `MomentumStrategy` Tight-Coil + overstretch guard & `CHOPPY_WHIPSAW` stand-aside, and L1 Order Book Imbalance (`obiFilterEnabled`) pre-entry & GTX-cancel guard.
  - 3 offensive alpha strategies: `StrategyId.SESSION_ORB` (Asia box ORB + liquidity raid), `StrategyId.PAIR_SPREAD` (beta-adjusted BTC residual Z-score mean-reversion), and Cross-Sectional RS Leader Rotation (`leaderRotationEnabled`, enabled in `QUANT_ALPHA` alongside `SESSION_ORB` & `PAIR_SPREAD`).
  - `HYPER_SCALP` Smart Order Laddering (`smartLadderEnabled`): 50% probe entry + up to 2 ATR-spaced DCA tranches (`0.60x` -> `0.40x`), blended average entry, bounce TP tightening, SL/TP protection sync, and portfolio/beta/OBI/knife-catching caps.
  - UI updates: 3×3 strategy selector grid, new strategy/execution/exit toggles in Settings, updated preset cards & diff preview, `#RS` rank pills & `OBI %` on Dashboard cards, and 9-strategy palettes across Dashboard & History.
- **Intrabar Execution & Active-Volatility Unblock Upgrades Integrated:**
  - Smart Mid-Candle Intrabar Entry (`intrabarEntryEnabled`, `IntrabarEntryHelper`): evaluates forming candles once stabilized (>=15–45s elapsed) and either >=35% bar progress or >=1.4x ATR impulse, normalizing partial volume without mutating charts and rate-limiting duplicate `(symbol, openTime, side)` attempts across `5m`–`4h`.
  - Fixed 5m/active-volatility 0-trade freezes: `AdaptiveRegimeDetector` now checks 6-bar efficiency (`er6 < 0.42`) and `adx < 24` before locking into `CHOPPY_WHIPSAW`, tightens `VOLATILITY_SHOCK` percentile floor, and unblocks `MOMENTUM` / `TREND` breakout weights in `QUIET_RANGE` / `SIDEWAY`; `HYPER_SCALP` includes `MOMENTUM` with `0.0010` spread cap.
  - Fixed AI Copilot / Starvation Doctor context: `MarketDataFeed` captures forming candles on REST fallback and populates `formingRangePct` & `adaptiveRegime`; `ChartViewModel` syncs `activeSymbol`; `AiCopilotService` includes `FormingRange`, 6-bar span, and watchlist overview; `AiAutopilotCoordinator` scales `lowVolCeiling` by `atrScale`.
- GitHub Actions release workflow created at `.github/workflows/android-release.yml`.

## Conventions & Gotchas
- **API 24 safety:** `:core:engine` uses UTC `SimpleDateFormat` (`synchronized`) instead of `java.time.*` so `minSdk = 24` runs without desugaring.
- **No secrets in code/logs:** Binance API Key/Secret, free Gemini API Key, and optional Telegram Token/Chat ID live in Android Keystore (`SecureCredentialVault`), with optional `BuildConfig.GEMINI_API_KEY` fallback via `.env`; `android:allowBackup="false"`.
- **Direct Gemini REST (No Firebase AI Logic):** AI requests run via `GeminiRestClient` (`x-goog-api-key` header) using user-entered free Gemini API keys so the app works directly on real phones without Firebase provisioning.
- **Geo-restriction handling:** Cloud emulator IPs may receive Binance USD-M Futures `HTTP 451`; errors are caught and surfaced in Dashboard/Chart banners instead of crashing.
- **No auto-start or ambiguous retry:** Service uses `START_NOT_STICKY`; ambiguous market entries are reconciled rather than retried.
- **Play Store note:** Crypto/trading apps are prohibited under the Google Play Creator Program.

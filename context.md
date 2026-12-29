# Context & Progress Summary — BotFT (`context.md`)

## 1. Project Overview
- **App Name:** BotFT (`com.nexo.binance`)
- **Architecture:** Multi-module Kotlin / Jetpack Compose Android Quant Terminal.
- **Goal:** Complete implementation of all 4 Phases from `/lotrinh.md` (Institutional Quant Terminal styling, M3, strict `< 400` lines per file discipline, touch targets `>= 48.dp`, `testTag`s, accessibility, and real engine wiring for quick actions & AI overlays).

## 2. Completed Implementation Phases
- **Phase 1:** Design System V2 & Tokens (`QuantDesignTokens.kt`, `QuantComponentsV2.kt`, `BotDesignTokens`, `ElevatedQuantCard`, `LivePulseDot`, `GuardMeterV2`, `PositionRangeBarV2`, `RegimeChip`, `AiBoostPill`).
- **Phase 2:** Dashboard V2 & Data Wiring (`AdaptiveRegime` & `convictionScore` on `SymbolMarketSnapshot`, `winRatePct`, `profitFactor`, `activeRegime`, `topConvictionScore` on `DashboardContract` & `DashboardViewModel`, `HeroEquityCardV2`, `RegimeMindStrip`, `SymbolMatrixCardV2`).
- **Phase 3:** Positions Quick Actions (`moveSlotToBreakeven` and `takePartialSlot` in `TradingEngine` & `BotRuntimeManager`, `PositionCards.kt`, `ChartHeaderBar.kt`, `CandlestickChartSuite.kt` BB Squeeze Coil highlighting and dynamic height).
- **Phase 4:** AI Orb/Timeline, Settings Preset Carousel (`SettingsPresetCarousel.kt`), and Floating Bottom Nav (`FloatingQuantNavBar.kt` with `navigationBarsPadding`).

## 3. Verification
- `compile_applet`: **SUCCESS**
- `./gradlew :core:engine:test :app:testDebugUnitTest --console=plain`: **SUCCESS (all tests passed)**
- All modified/created files are strictly under 400 lines.
- `/lotrinh.md` updated with `[x]` for all items across Phases 1–4.

# Changelog

## 7.1.1
- Risk equity now uses Binance `totalMarginBalance` rather than wallet balance, so unrealized PnL affects daily-loss and drawdown checks.
- Paper equity now includes unrealized PnL for open positions.
- Any exception while managing an existing position triggers a persistent Safety Halt, preventing new entries while reconciliation is uncertain.
- SL/TP replacement now creates and verifies replacement protection before canceling old protection, avoiding an intentional unprotected gap.
- If an SL/TP update fails but both old protections remain active, the bot retains them and halts instead of immediately closing the position.
- Added regression tests for equity, management failures and protection replacement.

## 7.1.0
- Added runtime Engine and shared Binance/Paper exchange interface.
- Added per-symbol/side position slots and persistent order intent before submission.
- Added three strategy modules, portfolio risk checks, adaptive cooldown and Hedge Mode exchange integration.
- Backtest remains per-strategy; Testnet has not been certified.

## 7.0.0
- Introduced multi-symbol configuration targeting BTCUSDT and ETHUSDT.
- Added trend, mean-reversion and momentum strategy modules and registry.
- Added virtual strategy allocation ledger and signal arbitration.
- Added fail-closed configurable portfolio risk and adaptive cooldown baseline.
- Added Hedge Mode parameter builders, order lifecycle model, atomic state manager and instance lock.
- Preserved V6.4 implementation under compatibility filenames.

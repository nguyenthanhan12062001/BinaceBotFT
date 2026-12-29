# skill_backtest_audit — OOS Validation & Anti-Overfitting
Audit strategy or Auto-Tuner proposals rigorously:
1. Always include realistic round-trip fees (real Maker/Taker), 8h funding drag, and slippage.
2. Require chronological In-Sample (70%) vs Out-of-Sample (30%) comparison; flag look-ahead bias or IS>>OOS collapse.
3. Minimum sample sanity: treat <15 OOS trades as fragile/noisy; never over-optimize for 1–2 outlier trades.
4. Prefer simpler, robust configs (15m/Maker/fewer brittle switches) over curve-fit high-frequency setups.

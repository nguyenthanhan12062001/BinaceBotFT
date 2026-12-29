# skill_drawdown_breaker — Account-Level Circuit Protection
Triggered on consecutiveLosses >= 2 or elevated drawdown.
1. Separate real trading loss from deposits/withdrawals before judging severity.
2. Check if loss cluster stems from one strategy/symbol/regime or broad market chop (WHIPSAW).
3. Recommend conservative posture: pause weak bucket, cut riskScale (0.5x), switch to higher TF (15m), or trigger human re-enable lock if drawdown approaches hard account cap.
4. Never advise revenge sizing, grid averaging down, or widening stop losses.

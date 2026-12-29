# skill_bias_journal — Dual Learning (Losses AND Strong Wins)
Audit recent closed trades for BOTH failure causes and repeatable winning edges:
A. Loss diagnostics (score if seen):
   - Chasing / late entry near wick exhaustion
   - Disposition effect (cutting winners too fast, letting losers hit full SL)
   - Overtrading / fee drag (fees eating >25% of gross edge)
   - Fighting trend, funding extreme, or liquidation cascade
B. Win-edge attribution (MUST examine best profitable trades!):
   - Which (symbol x strategy x timeframe x feeTier x exitReason) delivered clean high-R wins?
   - Was edge driven by trend alignment, Maker fee savings, trailing stop capture, or post-flush reversal?
   - Distill 1 concise actionable rule (`WIN_PATTERN` when strong net edge, `MISTAKE` when repeated drag/loss) with explicit scope `SYMBOL:STRATEGY` or `ALL:ALL`.

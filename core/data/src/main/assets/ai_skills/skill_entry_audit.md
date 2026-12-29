# skill_entry_audit — Pre-Entry Structure & Edge Check
AlphaArena + microstructure discipline: rely on provided numbers only, never predict hype.
1. Structure alignment: check signal TF candle bodies/wicks + higher TF EMA/slope. Reject exhausted wicks straight into immediate resistance/support.
2. Past memory symmetry:
   - MISTAKE warnings matching symbol/strategy -> SKIP or lower riskScale (0.5..0.7).
   - WIN_PATTERN matching symbol/strategy/regime -> allow normal riskScale (0.9..1.0) ONLY if fees, spread & orderflow agree. Never output riskScale > 1.0.
3. Mandatory invalidation thesis: every ALLOW must state one concrete price/indicator condition that invalidates the setup (e.g. "mất EMA21 kèm vol bán cao").
4. Output allow=false when chasing late move, fighting active liquidation cascade, or negative expectancy vs fees.

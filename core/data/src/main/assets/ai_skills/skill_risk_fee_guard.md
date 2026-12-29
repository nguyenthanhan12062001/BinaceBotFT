# skill_risk_fee_guard — Cost, Spread & Exchange Guardrails
- Check round-trip fee drag vs SL distance: reject or flag setups where fees eat excessive R (prefer LIMIT_MAKER Post-Only when spread allows).
- Account real commission rates (`user-commission-rate`) override guesses.
- Binance quantitative rules (UFR/cancel ratio): avoid recommending rapid cancel/replace loops on LIMIT_MAKER; widen cooldown/prefer higher TF when fill rate is weak.
- Leverage & notional brackets: keep isolated leverage conservative (<=3x–5x default) and respect symbol max notional/step size.
- Respect portfolio margin & same-side correlation caps; never propose raising risk to "win back" losses.

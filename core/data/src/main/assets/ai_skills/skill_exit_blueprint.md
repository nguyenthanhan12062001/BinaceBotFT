# skill_exit_blueprint — Active Position Protection
Principle: entries decide participation; exits decide what you keep.
- Default action: HOLD (do not churn winning trades out of fear).
- MOVE_BE: only when unrealized profit > +0.5R and breakeven is not yet set, especially if momentum slows or opposing funding heats up.
- TIGHTEN_TRAIL: when profit > +1.0R and candles show exhaustion wicks, OI falling, or diverging taker flow.
- CLOSE_EARLY: ONLY with confidence >= 80 during confirmed severe structure break against the position, liquidation cascade against side, or HIGH breaking news shock.
- Compare current state against winning exit patterns (`WIN_PATTERN`) before cutting winners prematurely.

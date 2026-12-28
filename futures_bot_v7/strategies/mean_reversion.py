import pandas as pd
from strategies.base import Strategy
from strategy_v6_compat import exit_plan

class MeanReversionStrategy(Strategy):
    strategy_id = "mean_reversion"
    def generate_signal(self, frame, trend_frame=None):
        if len(frame) < 25: return None
        close = frame.close
        mean = close.rolling(20).mean()
        std = close.rolling(20).std(ddof=0)
        if pd.isna(std.iloc[-1]) or std.iloc[-1] <= 0: return None
        lower, upper = mean.iloc[-1] - 2*std.iloc[-1], mean.iloc[-1] + 2*std.iloc[-1]
        prev, cur = frame.iloc[-2], frame.iloc[-1]
        # Skip fading strong trends where mean reversion gets stopped out repeatedly.
        adx = cur.get("adx")
        if adx is not None and not pd.isna(adx) and float(adx) >= 25.0:
            return None
        # Entry only after close returns inside the band; avoid catching a falling knife.
        if prev.close < lower and cur.close > lower and cur.close > prev.close: return "LONG"
        if prev.close > upper and cur.close < upper and cur.close < prev.close: return "SHORT"
        return None
    def exit_plan(self, frame):
        return exit_plan(frame.iloc[-1].get("atr_pct"), sl_atr=2.0, rr=1.5)

import pandas as pd
from strategies.base import Strategy
from strategy_v6_compat import exit_plan

class MomentumStrategy(Strategy):
    strategy_id = "momentum"
    def generate_signal(self, frame, trend_frame=None):
        if len(frame) < 22: return None
        cur, prev = frame.iloc[-1], frame.iloc[-2]
        high = frame.high.iloc[-21:-1].max()
        low = frame.low.iloc[-21:-1].min()
        volume_avg = frame.volume.iloc[-21:-1].mean()
        if volume_avg <= 0 or cur.volume < volume_avg * 1.2: return None
        trend = None
        if trend_frame is not None and len(trend_frame):
            t = trend_frame.iloc[-1]
            ema = t.get("trend_ema")
            if ema is not None and not pd.isna(ema):
                trend = "LONG" if t["close"] > ema else "SHORT"
        if cur.close > high and cur.close > prev.close and trend in (None, "LONG"): return "LONG"
        if cur.close < low and cur.close < prev.close and trend in (None, "SHORT"): return "SHORT"
        return None
    def exit_plan(self, frame):
        return exit_plan(frame.iloc[-1].get("atr_pct"), sl_atr=2.5, rr=2.0)

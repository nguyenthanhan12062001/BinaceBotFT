from strategies.base import Strategy
from strategy_v6_compat import get_signal, exit_plan

class TrendStrategy(Strategy):
    strategy_id = "trend"
    def generate_signal(self, frame, trend_frame=None):
        return get_signal(frame, trend_frame)
    def exit_plan(self, frame):
        return exit_plan(frame.iloc[-1].get("atr_pct"))

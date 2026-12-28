from market.market_data import BinanceMarketData
from portfolio.signal_arbiter import SignalArbiter
from strategies.registry import build_strategies

class MultiSymbolSignalController:
    """Signal analysis only. Execution is deliberately a separate, gated subsystem."""
    def __init__(self, client, symbols, strategy_ids, signal_interval, trend_interval):
        self.market = BinanceMarketData(client)
        self.symbols = tuple(symbols)
        self.strategies = build_strategies(strategy_ids)
        self.signal_interval, self.trend_interval = signal_interval, trend_interval
        self.arbiter = SignalArbiter()
    def scan_once(self):
        results = {}
        for symbol in self.symbols:
            frame, trend = self.market.analyzed(symbol, self.signal_interval, self.trend_interval)
            strategy_signals = {s.strategy_id: s.generate_signal(frame, trend) for s in self.strategies}
            results[symbol] = {"signals": strategy_signals,
                               "consensus": self.arbiter.resolve(strategy_signals),
                               "last_close": float(frame.iloc[-1].close) if len(frame) else None}
        return results

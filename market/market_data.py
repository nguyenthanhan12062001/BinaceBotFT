from strategy_v6_compat import parse_klines, add_indicators, add_trend_indicator

class BinanceMarketData:
    def __init__(self, client): self.client = client
    def candles(self, symbol, interval, limit=180):
        raw = self.client.futures_klines(symbol=symbol, interval=interval, limit=limit)
        # Drop the still-forming candle. Strategies must only see closed candles.
        frame = parse_klines(raw)
        return frame.iloc[:-1].reset_index(drop=True)
    def analyzed(self, symbol, signal_interval, trend_interval):
        signal = add_indicators(self.candles(symbol, signal_interval))
        trend = add_trend_indicator(self.candles(symbol, trend_interval))
        return signal, trend

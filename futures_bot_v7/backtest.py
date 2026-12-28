"""python backtest.py [ngày]: từng chiến lược trên từng symbol, 70% đầu / 30% cuối."""
import json, sys, time, urllib.request
import config as cfg
from backtest_v6_compat import PublicInfo, find_signals, resample, simulate, stats
from market.exchange_filters import ExchangeFilterCache
from strategies.registry import build_strategies
from strategy_v6_compat import add_indicators, parse_klines

EXITS = {"trend": (3, 2), "mean_reversion": (2.0, 1.5), "momentum": (2.5, 2.0)}  # (SL_ATR, RR)

def download(symbol, days):
    end = int(time.time() // 60 * 60000)
    start, rows = end - days * 86400000, []
    while start < end:
        url = (f"https://fapi.binance.com/fapi/v1/klines?symbol={symbol}&interval=1m"
               f"&limit=1500&startTime={start}&endTime={end - 1}")
        batch = json.load(urllib.request.urlopen(url, timeout=20))
        if not batch:
            break
        rows += batch
        start = batch[-1][0] + 60000
        time.sleep(0.25)
    return parse_klines(rows)

def signals_for(raw, strategy):
    if strategy.strategy_id == "trend":
        return find_signals(raw, cfg.SIGNAL_INTERVAL)
    n = int(cfg.SIGNAL_INTERVAL[:-1])
    m = add_indicators(resample(raw, n))
    times, out = raw.open_time.to_numpy(), {}
    for i in range(30, len(m)):
        side = strategy.generate_signal(m.iloc[i - 29:i + 1])
        if side:
            j = times.searchsorted((m.index[i] + 1) * n * 60000)
            if j < len(times):
                out[int(j)] = (side, m.atr_pct.iat[i])
    return out

if __name__ == "__main__":
    days = int(sys.argv[1]) if len(sys.argv) > 1 else 90
    filters = ExchangeFilterCache().load(PublicInfo().futures_exchange_info(), cfg.SYMBOLS)
    for symbol in cfg.SYMBOLS:
        data = download(symbol, days)
        cut = int(len(data) * 0.7)
        for strategy in build_strategies(cfg.STRATEGIES):
            sig = signals_for(data, strategy)
            print(f"{symbol} {strategy.strategy_id}")
            for name, a, b in (("70% đầu", 0, cut), ("30% cuối", cut, len(data))):
                part = data.iloc[a:b]
                bars = list(zip(part.open, part.high, part.low, part.close))
                x = stats(simulate(bars, {i - a: v for i, v in sig.items() if a <= i < b},
                                   *EXITS[strategy.strategy_id], cfg.BREAKEVEN, filters[symbol], 0.4))
                print(f"   {name:<9} lệnh={x['n']:<5} thắng={x['rate']:.1f}% PF={x['pf']:.2f} "
                      f"tổng={x['total']:+.2f}% DD={x['max_dd']:.2f}%")

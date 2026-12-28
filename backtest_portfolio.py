"""Synchronized BTCUSDT + ETHUSDT portfolio backtest.

Usage:
  python backtest_portfolio.py --synthetic [bars]
  python backtest_portfolio.py --days 90
"""
import sys
from decimal import Decimal
import numpy as np
import pandas as pd

import config as cfg
from risk_v7.portfolio_risk import PortfolioRiskManager
from strategies.registry import build_strategies
from strategy_v6_compat import add_indicators, add_trend_indicator, exit_plan, worth_trading


def make_synthetic_pair(bars=5000, seed=42):
    """Generate correlated BTC/ETH 1m OHLCV across ranging, trending, and volatile regimes."""
    rng = np.random.default_rng(seed)
    btc_ret = np.zeros(bars)
    eth_ret = np.zeros(bars)
    regime_len = 500
    for i in range(0, bars, regime_len):
        end = min(i + regime_len, bars)
        n = end - i
        r = (i // regime_len) % 3
        if r == 0:  # uptrend
            drift, vol = 0.00018, 0.0014
        elif r == 1:  # ranging
            drift, vol = 0.0, 0.0011
        else:  # downtrend / higher vol
            drift, vol = -0.00016, 0.0018
        shared = rng.normal(drift, vol, n)
        btc_ret[i:end] = shared + rng.normal(0, vol * 0.35, n)
        eth_ret[i:end] = shared * 1.15 + rng.normal(0, vol * 0.45, n)

    def to_df(rets, start_price):
        close = start_price * np.cumprod(1 + rets)
        open_ = np.r_[start_price, close[:-1]]
        spread = np.abs(rng.normal(0, 0.0007, bars))
        high = np.maximum(open_, close) * (1 + spread)
        low = np.minimum(open_, close) * (1 - spread)
        vol = rng.lognormal(mean=5.0, sigma=0.6, size=bars)
        ts = np.arange(bars, dtype="int64") * 60_000
        return pd.DataFrame({
            "open_time": ts, "open": open_, "high": high,
            "low": low, "close": close, "volume": vol,
        })

    return {"BTCUSDT": to_df(btc_ret, 60000.0), "ETHUSDT": to_df(eth_ret, 3000.0)}


def resample_5m(df):
    g = df.copy()
    g["bucket"] = g["open_time"] // (5 * 60_000)
    out = g.groupby("bucket").agg(
        open_time=("open_time", "first"),
        open=("open", "first"),
        high=("high", "max"),
        low=("low", "min"),
        close=("close", "last"),
        volume=("volume", "sum"),
    ).reset_index(drop=True)
    return add_trend_indicator(out)


def run_backtest(data_map, strategy_names, max_same_side=1, start_balance=1000.0,
                 risk_per_trade=0.002, fee=0.0005, slip=0.0001):
    strategies = build_strategies(strategy_names)
    risk_mgr = PortfolioRiskManager(
        max_open_risk_pct=Decimal("0.01"),
        max_margin_pct=Decimal("0.30"),
        max_same_side_positions=max_same_side,
    )
    ind = {s: add_indicators(df) for s, df in data_map.items()}
    trends = {s: resample_5m(df) for s, df in data_map.items()}
    trend_times = {s: trends[s]["open_time"].to_numpy() for s in data_map}

    symbols = list(data_map.keys())
    n_bars = min(len(ind[s]) for s in symbols)
    equity = start_balance
    peak = start_balance
    max_dd = 0.0
    open_pos = {}  # key -> dict
    trades = []
    rt_cost = 2 * (fee + slip)

    for i in range(60, n_bars):
        # 1) Check exits
        for key in list(open_pos):
            p = open_pos[key]
            bar = ind[p["symbol"]].iloc[i]
            sign = 1 if p["side"] == "LONG" else -1
            exit_price = None
            if sign == 1:
                if bar.low <= p["stop"]:
                    exit_price = p["stop"]
                elif bar.high >= p["target"]:
                    exit_price = p["target"]
            else:
                if bar.high >= p["stop"]:
                    exit_price = p["stop"]
                elif bar.low <= p["target"]:
                    exit_price = p["target"]
            if exit_price is not None:
                gross_ret = (exit_price / p["entry"] - 1.0) * sign
                net_pnl = p["notional"] * (gross_ret - rt_cost)
                equity += net_pnl
                peak = max(peak, equity)
                dd = (peak - equity) / peak if peak > 0 else 0.0
                max_dd = max(max_dd, dd)
                trades.append({"symbol": p["symbol"], "strategy": p["strategy"], "pnl": net_pnl})
                del open_pos[key]

        # 2) Check entries on closed bar i
        for s in symbols:
            frame = ind[s].iloc[i - 40:i + 1]
            t_idx = int(trend_times[s].searchsorted(int(frame.iloc[-1]["open_time"]), side="right")) - 1
            t_frame = trends[s].iloc[:t_idx + 1] if t_idx >= 0 else None
            found = {st.strategy_id: st.generate_signal(frame, t_frame) for st in strategies}
            sides = {v for v in found.values() if v}
            if len(sides) != 1:
                continue
            side = sides.pop()
            key = f"{s}:{side}"
            if key in open_pos:
                continue
            owner = next(st for st in strategies if found[st.strategy_id] == side)
            plan = owner.exit_plan(frame)
            if not worth_trading(plan):
                continue
            sl_pct = float(plan["sl"])
            tp_pct = float(plan["tp"])
            same_side = sum(1 for p in open_pos.values() if p["side"] == side)
            cur_risk = sum(Decimal(str(p["risk"])) for p in open_pos.values())
            cur_margin = sum(Decimal(str(p["margin"])) for p in open_pos.values())
            notional = equity * risk_per_trade / (sl_pct + rt_cost)
            prop_risk = notional * (sl_pct + rt_cost)
            prop_margin = notional / float(cfg.LEVERAGE)
            ok, _ = risk_mgr.authorize(
                Decimal(str(equity)), cur_risk, Decimal(str(prop_risk)),
                cur_margin, Decimal(str(prop_margin)), same_side_count=same_side,
            )
            if not ok:
                continue
            entry = float(frame.iloc[-1]["close"])
            sign = 1 if side == "LONG" else -1
            open_pos[key] = {
                "symbol": s, "side": side, "strategy": owner.strategy_id,
                "entry": entry, "notional": notional, "risk": prop_risk, "margin": prop_margin,
                "stop": entry * (1 - sl_pct * sign), "target": entry * (1 + tp_pct * sign),
            }

    wins = [t["pnl"] for t in trades if t["pnl"] > 0]
    losses = [-t["pnl"] for t in trades if t["pnl"] <= 0]
    n = len(trades)
    wr = (len(wins) / n * 100.0) if n else 0.0
    pf = (sum(wins) / sum(losses)) if losses and sum(losses) > 0 else (99.0 if wins else 0.0)
    return {"n": n, "win_rate": wr, "pf": pf, "max_dd": max_dd * 100.0,
            "net_pnl": equity - start_balance, "equity": equity}


def main():
    bars = 6000
    if len(sys.argv) >= 3 and sys.argv[1] == "--synthetic":
        bars = int(sys.argv[2])
    data = make_synthetic_pair(bars=bars)
    print(f"Synchronized BTCUSDT + ETHUSDT Portfolio Backtest ({bars} 1m bars)")
    print("-" * 72)
    for label, strats in [
        ("trend", ("trend",)),
        ("mean_reversion", ("mean_reversion",)),
        ("momentum", ("momentum",)),
        ("combined (same_side=1)", ("trend", "mean_reversion", "momentum")),
    ]:
        r = run_backtest(data, strats, max_same_side=1)
        print(f"{label:<24} trades={r['n']:<4} WR={r['win_rate']:5.1f}% "
              f"PF={r['pf']:4.2f} MaxDD={r['max_dd']:5.2f}% PnL={r['net_pnl']:+7.2f}")


if __name__ == "__main__":
    main()

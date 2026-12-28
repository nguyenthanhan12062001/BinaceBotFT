"""Dò cấu hình: python backtest.py [số_ngày]. Chưa tính funding, cooldown, giới hạn lỗ ngày."""
import json, sys, time, urllib.request
from config_v6_compat import FEE_RATE, SLIPPAGE_RATE, INTERVAL_MINUTES, TREND_FOR, PAPER_BALANCE
from strategy_v6_compat import (add_indicators, add_trend_indicator, get_signal, parse_klines,
                      protection_levels, resolve_exit,
                      exit_plan, reached_breakeven,
                      calc_qty, load_filters, worth_trading)

def download(days):
    end = int(time.time() // 60 * 60000)
    start, rows = end - days * 86400000, []
    while start < end:
        url = ("https://fapi.binance.com/fapi/v1/klines?symbol=BTCUSDT&interval=1m"
               f"&limit=1500&startTime={start}&endTime={end - 1}")
        batch = json.load(urllib.request.urlopen(url, timeout=20))
        if not batch:
            break
        rows += batch
        start = batch[-1][0] + 60000
        time.sleep(0.25)
    return parse_klines(rows)

TREND_MIN = {"5m": 5, "30m": 30, "1h": 60}

def resample(raw, minutes):
    g = raw.groupby(raw["open_time"] // (minutes * 60000))
    frame = g.agg(open_time=("open_time", "first"), high=("high", "max"), low=("low", "min"),
                  close=("close", "last"), volume=("volume", "sum"))
    # Không đưa cây 5m/30m/1h chưa đóng vào bộ lọc xu hướng.
    last_closed_ms = int(raw["close_time"].iloc[-1]) + 1
    return frame[frame["open_time"] + minutes * 60_000 <= last_closed_ms]

def find_signals(raw, interval):
    """{chỉ số nến 1m vào lệnh: (chiều, ATR)}"""
    n = INTERVAL_MINUTES[interval]
    t = TREND_MIN[TREND_FOR[interval]]
    m = add_indicators(resample(raw, n))
    trend = add_trend_indicator(resample(raw, t))
    up = (m.fast > m.slow) & (m.fast.shift() <= m.slow.shift())
    down = (m.fast < m.slow) & (m.fast.shift() >= m.slow.shift())
    times, out = raw.open_time.to_numpy(), {}
    for i in (up | down).to_numpy().nonzero()[0]:
        end = (m.index[i] + 1) * n * 60000
        key = end // (t * 60000) - 1  # nến xu hướng đã đóng
        if i < 60 or key not in trend.index:
            continue
        s = get_signal(m.iloc[i - 1:i + 1], trend.loc[[key]], scale=n ** 0.5)
        if s:
            j = times.searchsorted(end)
            if j < len(times):
                out[int(j)] = (s, m.atr_pct.iat[i])
    return out

class PublicInfo:
    def futures_exchange_info(self):
        url = "https://fapi.binance.com/fapi/v1/exchangeInfo"
        return json.load(urllib.request.urlopen(url, timeout=20))

def affordable(price, plan, filters):
    """Dùng đúng phép tính cỡ lệnh của bot."""
    if filters is None:
        return True
    try:
        calc_qty(price, filters, PAPER_BALANCE, plan["sl"])
        return True
    except ValueError:
        return False

def simulate(bars, signals, sl_atr, rr, be, filters=None, max_cost=1.0):
    """Mô phỏng bảo thủ: phí/slippage hai chiều, SL ưu tiên khi cùng nến chạm cả hai."""
    slip, fee = float(SLIPPAGE_RATE), float(FEE_RATE)
    pos, nets = None, []

    def close(price):
        nonlocal pos
        d = 1 if pos["side"] == "LONG" else -1
        fill = price * (1 - slip * d)
        net = (fill / pos["entry"] - 1) * d - fee * (1 + fill / pos["entry"])
        nets.append(net)
        pos = None

    for i, (o, h, l, c) in enumerate(bars):
        sig = signals.get(i)
        if sig and pos and sig[0] != pos["side"]:
            close(o)
        if sig and pos is None:
            side, plan = sig[0], exit_plan(sig[1], sl_atr, rr)
            if worth_trading(plan, max_cost) and affordable(o, plan, filters):
                d = 1 if side == "LONG" else -1
                entry = o * (1 + slip * d)
                stop, target = protection_levels(side, entry, "0.1", plan)
                pos = {"side": side, "entry": entry, "plan": plan,
                       "stop": float(stop), "target": float(target)}

        if not pos:
            continue
        hit = resolve_exit(pos["side"], o, h, l, pos["stop"], pos["target"])
        if hit:
            close(hit[1])
            continue

        # Nếu chạm 1R trong nến, dời SL; nếu cùng nến có thể chạm SL mới,
        # giả định bất lợi là SL mới bị khớp (không cho lợi thế thứ tự OHLC).
        if be and not pos["plan"]["be"]:
            trigger = h if pos["side"] == "LONG" else l
            if reached_breakeven(pos["side"], pos["entry"], trigger, pos["plan"]):
                pos["plan"]["be"] = True
                pos["stop"] = float(protection_levels(
                    pos["side"], pos["entry"], "0.1", pos["plan"])[0])
                be_hit = (l <= pos["stop"]) if pos["side"] == "LONG" else (h >= pos["stop"])
                if be_hit:
                    close(pos["stop"])

    # Không bỏ quên vị thế còn mở ở cuối tập dữ liệu.
    if pos and bars:
        close(bars[-1][3])
    return nets


def stats(nets):
    wins = [x for x in nets if x > 0]
    losses = [-x for x in nets if x < 0]
    gross_win, gross_loss = sum(wins), sum(losses)
    equity, peak, max_dd = 1.0, 1.0, 0.0
    for result in nets:
        equity *= max(0.0, 1.0 + result)
        peak = max(peak, equity)
        if peak:
            max_dd = max(max_dd, (peak - equity) / peak)
    return {
        "n": len(nets),
        "pf": gross_win / gross_loss if gross_loss else (float("inf") if gross_win else 0.0),
        "total": 100 * (equity - 1),
        "rate": 100 * len(wins) / len(nets) if nets else 0.0,
        "expectancy": 100 * sum(nets) / len(nets) if nets else 0.0,
        "max_dd": 100 * max_dd,
        "avg_win": 100 * sum(wins) / len(wins) if wins else 0.0,
        "avg_loss": 100 * gross_loss / len(losses) if losses else 0.0,
    }


def optimize(data, filters=None):
    cut = int(len(data) * 0.7)
    # Tính indicator trên toàn chuỗi theo thứ tự thời gian để holdout được warm-up
    # bằng dữ liệu trước split; không khởi tạo lại EMA/ADX ở đầu tập kiểm tra.
    parts = [data[:cut].reset_index(drop=True), data[cut:].reset_index(drop=True)]
    bars = [list(zip(p.open, p.high, p.low, p.close)) for p in parts]
    results = []
    for interval in INTERVAL_MINUTES:
        full_signals = find_signals(data.reset_index(drop=True), interval)
        split_signals = [
            {i: value for i, value in full_signals.items() if i < cut},
            {i - cut: value for i, value in full_signals.items() if i >= cut},
        ]
        for sl in (2, 3, 4):
            for rr in (1.5, 2, 3):
                for be in (True, False):
                    for cost in (0.4, 1.0):
                        a, b = (stats(simulate(bars[k], split_signals[k], sl, rr, be, filters, cost))
                                for k in (0, 1))
                        results.append((interval, sl, rr, int(be), a, b, cost))
    return sorted((r for r in results if r[4]["n"] >= 100),
                  key=lambda r: (r[4]["pf"], r[4]["total"]), reverse=True)

if __name__ == "__main__":
    filters = load_filters(PublicInfo())
    print(f"Vốn={PAPER_BALANCE} USDT, minNotional={filters['min_notional']}")
    ranked = optimize(download(int(sys.argv[1]) if len(sys.argv) > 1 else 180), filters)
    if not ranked:
        print("Không cấu hình nào đủ 100 lệnh. Kiểm tra vốn so với minNotional.")
    print("Xếp hạng theo 70% đầu; cột 'kiểm tra' là 30% cuối chưa dùng để chọn.")
    for interval, sl, rr, be, a, b, cost in ranked[:5]:
        print(f"SIGNAL_INTERVAL={interval} SL_ATR={sl} RR={rr} BREAKEVEN={be} MAX_COST_R={cost}")
        for name, x in (("chọn", a), ("kiểm tra", b)):
            print(f"   {name:<9} lệnh={x['n']:<5} thắng={x['rate']:.1f}% PF={x['pf']:.2f} "
              f"tổng={x['total']:+.2f}% DD={x['max_dd']:.2f}% "
              f"EV={x['expectancy']:+.4f}%")

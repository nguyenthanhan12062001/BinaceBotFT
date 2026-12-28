"""Tín hiệu scalping: EMA 8/21 trên 1m, xu hướng EMA50 trên 5m."""
from decimal import ROUND_DOWN, ROUND_UP
import pandas as pd
from config_v6_compat import (MAX_COST_R, ATR_SCALE, SL_ATR, RR, MIN_SL, MAX_SL, RISK_PER_TRADE, FEE_RATE, SLIPPAGE_RATE,
                    ALLOW_SHORT, FAST_MA, LEVERAGE, MARGIN_USDT, MIN_BARS,
                    RSI_LONG, RSI_PERIOD, RSI_SHORT, SIGNAL_INTERVAL, SLOW_MA, TREND_INTERVAL,
                    STOP_LOSS, SYMBOL, HARD_MARGIN_FRACTION, MIN_ATR_PCT, MAX_ATR_PCT, TAKE_PROFIT, TREND_EMA, MAX_MARGIN_FRACTION)
from utils_v6_compat import dec, round_step

KLINE_COLUMNS = ["open_time", "open", "high", "low", "close", "volume",
                 "close_time", "quote_volume", "trades", "taker_buy", "taker_quote", "ignore"]

def parse_klines(raw):
    frame = pd.DataFrame(raw, columns=KLINE_COLUMNS)
    for col in ("open", "high", "low", "close", "volume"):
        frame[col] = frame[col].astype(float)
    frame["open_time"] = frame["open_time"].astype("int64")
    return frame

def load_filters(client):
    info = client.futures_exchange_info()
    item = next((s for s in info["symbols"] if s["symbol"] == SYMBOL), None)
    if item is None:
        raise RuntimeError(f"Không tìm thấy {SYMBOL}")
    fs = {f["filterType"]: f for f in item["filters"]}
    market = fs.get("MARKET_LOT_SIZE", fs["LOT_SIZE"])
    return {"step": market["stepSize"], "min_qty": market["minQty"],
            "max_qty": market["maxQty"], "tick": fs["PRICE_FILTER"]["tickSize"],
            "min_notional": fs.get("MIN_NOTIONAL", {}).get("notional", "0")}

def fetch_signal_candles(client):
    raw = client.futures_klines(symbol=SYMBOL, interval=SIGNAL_INTERVAL, limit=150)
    return parse_klines(raw).iloc[:-1].reset_index(drop=True)

def fetch_trend_candles(client):
    raw = client.futures_klines(symbol=SYMBOL, interval=TREND_INTERVAL, limit=100)
    return parse_klines(raw).iloc[:-1].reset_index(drop=True)

def add_indicators(frame):
    frame = frame.copy()
    close = frame["close"]
    frame["fast"] = close.ewm(span=FAST_MA, adjust=False).mean()
    frame["slow"] = close.ewm(span=SLOW_MA, adjust=False).mean()
    delta = close.diff()
    gain, loss = delta.clip(lower=0), -delta.clip(upper=0)
    avg_gain = gain.ewm(alpha=1 / RSI_PERIOD, adjust=False, min_periods=RSI_PERIOD).mean()
    avg_loss = loss.ewm(alpha=1 / RSI_PERIOD, adjust=False, min_periods=RSI_PERIOD).mean()
    rs = avg_gain / avg_loss.replace(0, float("nan"))
    frame["rsi"] = 100 - 100 / (1 + rs)
    # Nếu không có nến giảm, RSI = 100; nếu không có nến tăng, RSI = 0.
    frame.loc[(avg_loss == 0) & (avg_gain > 0), "rsi"] = 100
    frame.loc[(avg_gain == 0) & (avg_loss > 0), "rsi"] = 0
    frame["volume_avg"] = frame["volume"].rolling(20).mean()
    if {"high", "low"} <= set(frame.columns):
        pc = close.shift()
        tr = pd.concat([frame["high"] - frame["low"], (frame["high"] - pc).abs(),
                        (frame["low"] - pc).abs()], axis=1).max(axis=1)
        atr = tr.ewm(alpha=1 / 14, adjust=False, min_periods=14).mean()
        frame["atr"] = atr
        frame["atr_pct"] = atr / close
        # Wilder Directional Movement / ADX: lọc thị trường không có xu hướng.
        up_move = frame["high"].diff()
        down_move = -frame["low"].diff()
        plus_dm = up_move.where((up_move > down_move) & (up_move > 0), 0.0)
        minus_dm = down_move.where((down_move > up_move) & (down_move > 0), 0.0)
        atr_safe = atr.replace(0, float("nan"))
        plus_di = 100 * plus_dm.ewm(alpha=1 / 14, adjust=False, min_periods=14).mean() / atr_safe
        minus_di = 100 * minus_dm.ewm(alpha=1 / 14, adjust=False, min_periods=14).mean() / atr_safe
        dx = 100 * (plus_di - minus_di).abs() / (plus_di + minus_di).replace(0, float("nan"))
        frame["plus_di"] = plus_di
        frame["minus_di"] = minus_di
        frame["adx"] = dx.ewm(alpha=1 / 14, adjust=False, min_periods=14).mean()
    return frame

def add_trend_indicator(frame):
    frame = frame.copy()
    frame["trend_ema"] = frame["close"].ewm(span=TREND_EMA, adjust=False).mean()
    frame["slope"] = frame["trend_ema"].diff(3)
    return frame

def get_signal(frame, trend_frame=None, scale=ATR_SCALE):
    """Chỉ phát tín hiệu khi giao cắt, động lượng, regime và xu hướng đồng thuận."""
    if len(frame) < 2:
        return None
    prev, cur = frame.iloc[-2], frame.iloc[-1]
    vals = (prev["fast"], prev["slow"], cur["fast"], cur["slow"], cur["rsi"])
    if any(pd.isna(v) for v in vals):
        return None
    cross_up = prev["fast"] <= prev["slow"] and cur["fast"] > cur["slow"]
    cross_down = prev["fast"] >= prev["slow"] and cur["fast"] < cur["slow"]

    # Không giao dịch trong vùng ATR quá thấp/cao hoặc volume suy yếu.
    if "volume_avg" in frame.columns and not pd.isna(cur.get("volume_avg")):
        if cur["volume"] < cur["volume_avg"] * 0.8:
            return None
    atr = cur.get("atr_pct")
    if atr is not None and not pd.isna(atr):
        if not MIN_ATR_PCT * scale <= atr <= MAX_ATR_PCT * scale:
            return None

    # ADX tránh thị trường sideway; DI xác nhận hướng lực mua/bán.
    adx = cur.get("adx")
    plus_di, minus_di = cur.get("plus_di"), cur.get("minus_di")
    if adx is not None and not pd.isna(adx):
        if adx < 16:
            return None
        if plus_di is None or minus_di is None or pd.isna(plus_di) or pd.isna(minus_di):
            return None

    trend = None
    if trend_frame is not None and len(trend_frame):
        t = trend_frame.iloc[-1]
        if pd.isna(t.get("trend_ema")):
            return None
        trend = "LONG" if t["close"] > t["trend_ema"] else "SHORT"
        slope = t.get("slope")
        # Đòi hỏi EMA xu hướng có độ dốc thực chất, không chỉ nằm trên/dưới giá.
        if slope is not None and not pd.isna(slope):
            slope_pct = abs(float(slope)) / float(t["close"])
            if slope_pct < 0.00002 or (slope > 0) != (trend == "LONG"):
                return None

    rsi = float(cur["rsi"])
    # Nến xác nhận phải đóng đúng phía EMA nhanh, tránh giao cắt nhưng giá đã hụt lực.
    close = cur.get("close")
    fast = cur.get("fast")
    candle_ok_long = close is None or pd.isna(close) or close >= fast
    candle_ok_short = close is None or pd.isna(close) or close <= fast

    if cross_up and candle_ok_long and RSI_LONG[0] <= rsi <= RSI_LONG[1] and trend in (None, "LONG"):
        if plus_di is None or pd.isna(plus_di) or plus_di > minus_di:
            return "LONG"
    if ALLOW_SHORT and cross_down and candle_ok_short and RSI_SHORT[0] <= rsi <= RSI_SHORT[1] and trend in (None, "SHORT"):
        if minus_di is None or pd.isna(minus_di) or minus_di > plus_di:
            return "SHORT"
    return None

def calc_qty(price, filters, equity=None, sl_pct=None):
    margin = MARGIN_USDT
    if equity is not None:
        margin = min(margin, dec(equity) * MAX_MARGIN_FRACTION)
    if margin <= 0:
        raise ValueError("Equity không đủ để mở vị thế")
    notional = margin * LEVERAGE
    if equity is not None and sl_pct:
        cost = 2 * (FEE_RATE + SLIPPAGE_RATE)
        notional = min(notional, dec(equity) * RISK_PER_TRADE / (dec(sl_pct) + cost))
    qty = round_step(notional / dec(price), filters["step"], ROUND_DOWN)
    floor_qty = max(dec(filters["min_qty"]),
                    round_step(dec(filters["min_notional"]) / dec(price), filters["step"], ROUND_UP))
    if qty < floor_qty:
        raise ValueError("Khối lượng tối thiểu của sàn vượt ngân sách rủi ro; bỏ qua tín hiệu")
    if qty > dec(filters["max_qty"]):
        raise ValueError(f"Khối lượng {qty} vượt giới hạn tối đa của sàn")
    return qty

def exit_plan(atr_pct, sl_atr=SL_ATR, rr=RR):
    """Khoảng cách SL/TP theo ATR, chốt lúc vào lệnh."""
    if atr_pct is None or pd.isna(atr_pct):
        return None
    sl = min(max(float(atr_pct) * sl_atr, MIN_SL), MAX_SL)
    # Bù phí + slippage hai chiều để RR mục tiêu gần với RR ròng hơn.
    round_trip_cost = 2 * (float(FEE_RATE) + float(SLIPPAGE_RATE))
    tp = sl * rr + (rr + 1) * round_trip_cost
    return {"sl": f"{sl:.5f}", "tp": f"{tp:.5f}", "be": False}

def worth_trading(plan, max_cost_r=MAX_COST_R):
    """SL quá hẹp so với phí thì kỳ vọng bị phí ăn mất."""
    cost = 2 * (float(FEE_RATE) + float(SLIPPAGE_RATE))
    return plan is not None and cost / float(plan["sl"]) <= max_cost_r

def reached_breakeven(side, entry, price, plan):
    d = 1 if side == "LONG" else -1
    return (float(price) / float(entry) - 1) * d >= float(plan["sl"])

def protection_levels(side, entry, tick, plan=None):
    entry = dec(entry)
    sl = dec(plan["sl"]) if plan else STOP_LOSS
    tp = dec(plan["tp"]) if plan else TAKE_PROFIT
    if plan and plan.get("be"):
        sl = -2 * (FEE_RATE + SLIPPAGE_RATE)  # SL âm = nằm bên phía lãi, đủ bù phí
    d = 1 if side == "LONG" else -1
    stop = round_step(entry * (1 - sl * d), tick, ROUND_DOWN if d == 1 else ROUND_UP)
    target = round_step(entry * (1 + tp * d), tick, ROUND_UP if d == 1 else ROUND_DOWN)
    return stop, target

def resolve_exit(side, open_, high, low, stop, target):
    if side == "LONG":
        if open_ <= stop: return "stop_loss", open_
        if low <= stop: return "stop_loss", stop
        if high >= target: return "take_profit", target
    else:
        if open_ >= stop: return "stop_loss", open_
        if high >= stop: return "stop_loss", stop
        if low <= target: return "take_profit", target
    return None

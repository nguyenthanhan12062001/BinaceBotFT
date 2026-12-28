"""Broker mô phỏng: dùng giá và nến thật, không gửi lệnh nào tới sàn."""

from config_v6_compat import BREAKEVEN, EXIT_INTERVAL, FEE_RATE, PAPER_BALANCE, SLIPPAGE_RATE, SYMBOL
from strategy_v6_compat import calc_qty, parse_klines, protection_levels, resolve_exit, reached_breakeven
from utils_v6_compat import (
    append_trade, current_minute_ms, now_ms, dec, fmt, log, save_state,
    utc_day_key, utc_now_iso,
)


def fetch_exit_candles(client, start_ms):
    raw = client.futures_klines(
        symbol=SYMBOL, interval=EXIT_INTERVAL, startTime=start_ms, limit=100
    )
    return parse_klines(raw)


class PaperBroker:
    """Mô phỏng khớp lệnh. Số dư và vị thế nằm trong state, theo chế độ paper."""

    def __init__(self, client, filters, state, risk):
        self.client = client
        self.filters = filters
        self.state = state
        self.risk = risk
        self.data = state.setdefault("paper", {})
        self.data.setdefault("balance", fmt(PAPER_BALANCE))
        self.data.setdefault("trades", 0)
        self.data.setdefault("wins", 0)
        self.data.setdefault("position", None)
        self._roll_day()
        save_state(self.state)

    @property
    def balance(self):
        return dec(self.data["balance"])

    def _roll_day(self):
        day = utc_day_key()
        if self.data.get("day") == day:
            return False
        self.data["day"] = day
        self.data["day_start"] = self.data["balance"]
        return True

    def account_state(self):
        """(vốn hiện có, vốn đầu ngày UTC). Paper chưa tính PnL chưa chốt."""
        if self._roll_day():
            save_state(self.state)
        return self.balance, dec(self.data["day_start"])

    def price(self):
        return dec(self.client.futures_symbol_ticker(symbol=SYMBOL)["price"])

    def position(self):
        pos = self.data.get("position")
        if not pos:
            return None
        return {"side": pos["side"], "qty": dec(pos["qty"]), "entry": dec(pos["entry"])}

    def open(self, side, price, plan=None):
        if self.data.get("position"):
            return False
        allowed, reason = self.risk.check_open(*self.account_state())
        if not allowed:
            log.warning("[RISK] Không mở lệnh: %s", reason)
            return False

        direction = 1 if side == "LONG" else -1
        qty = calc_qty(price, self.filters, self.balance, plan and plan["sl"])
        fill = dec(price) * (1 + SLIPPAGE_RATE * direction)   # mua khớp cao hơn, bán khớp thấp hơn
        stop, target = protection_levels(side, fill, self.filters["tick"], plan)
        self.state["exit"] = plan

        self.data["position"] = {
            "side": side,
            "qty": fmt(qty),
            "entry": fmt(fill),
            "sl": fmt(stop),
            "tp": fmt(target),
            "entry_fee": fmt(qty * fill * FEE_RATE),
            # Timestamp chính xác lúc vào; bỏ nến đang chạy có open_time trước entry.
            "checked_ms": now_ms(),
        }
        self.risk.register_open()
        log.info("[PAPER] MỞ %s | qty=%s | fill=%s | SL=%s | TP=%s",
                 side, fmt(qty), fmt(fill), fmt(stop), fmt(target))
        return True

    def close(self, reason, raw_price=None):
        pos = self.data.get("position")
        if not pos:
            return
        raw = dec(raw_price) if raw_price is not None else self.price()
        direction = 1 if pos["side"] == "LONG" else -1
        qty, entry = dec(pos["qty"]), dec(pos["entry"])

        fill = raw * (1 - SLIPPAGE_RATE * direction)          # đóng lệnh khớp bất lợi hơn
        gross = (fill - entry) * qty * direction
        fees = dec(pos["entry_fee"]) + fill * qty * FEE_RATE
        net = gross - fees

        self.data["balance"] = fmt(self.balance + net)
        self.data["trades"] = int(self.data["trades"]) + 1
        if net > 0:
            self.data["wins"] = int(self.data["wins"]) + 1
        self.data["position"] = None
        self.state.pop("exit", None)

        save_state(self.state)              # lưu trạng thái trước khi ghi nhật ký
        self.risk.record_result(net)
        append_trade({
            "time_utc": utc_now_iso(),
            "mode": "paper",
            "side": pos["side"],
            "qty": fmt(qty),
            "entry": fmt(entry),
            "exit": fmt(fill),
            "gross_pnl": fmt(gross),
            "fees": fmt(fees),
            "funding": "0",                 # chưa mô phỏng funding
            "net_pnl": fmt(net),
            "reason": reason,
            "source": "paper",
        })
        log.info("[PAPER] ĐÓNG %s | %s | fill=%s | PnL ròng=%s | balance=%s",
                 pos["side"], reason, fmt(fill), fmt(net), fmt(self.balance))

    def check_risk(self, price):
        """Kiểm tra ticker hiện tại mỗi vòng; chỉ dùng OHLC của nến 1m đã đóng sau entry."""
        pos = self.data.get("position")
        if not pos:
            return
        current = dec(price)
        stop, target = dec(pos["sl"]), dec(pos["tp"])
        if pos["side"] == "LONG":
            if current <= stop:
                self.close("stop_loss_intrabar_paper", current)
                return
            if current >= target:
                self.close("take_profit_intrabar_paper", current)
                return
        else:
            if current >= stop:
                self.close("stop_loss_intrabar_paper", current)
                return
            if current <= target:
                self.close("take_profit_intrabar_paper", current)
                return

        plan = self.state.get("exit")
        if BREAKEVEN and plan and not plan["be"] and reached_breakeven(
                pos["side"], pos["entry"], current, plan):
            plan["be"] = True
            pos["sl"] = fmt(protection_levels(pos["side"], pos["entry"], self.filters["tick"], plan)[0])
            pos["checked_ms"] = now_ms()  # không áp SL mới cho giá trước đó
            save_state(self.state)
            return

        start = int(pos["checked_ms"])
        now_minute = current_minute_ms()
        candles = fetch_exit_candles(self.client, start)
        progressed = False
        for row in candles.itertuples(index=False):
            open_time = int(row.open_time)
            # Không dùng nến chứa thời điểm vào lệnh vì OHLC có thể gồm biến động trước entry.
            # Cũng không dùng nến hiện tại chưa đóng; ticker đã được kiểm tra ở trên.
            if open_time < start or open_time >= now_minute:
                continue
            hit = resolve_exit(pos["side"], dec(row.open), dec(row.high),
                               dec(row.low), stop, target)
            if hit:
                reason, raw = hit
                self.close(f"{reason}_closed_1m_paper", raw)
                return
            pos["checked_ms"] = open_time + 60_000
            progressed = True
        if progressed:
            save_state(self.state)

"""Risk guard: giới hạn lỗ ngày, số lệnh, chuỗi thua và drawdown."""
import time
from config_v6_compat import COOLDOWN_MINUTES, MAX_CONSECUTIVE_LOSSES, MAX_DAILY_LOSS_PCT, MAX_DAILY_TRADES, MAX_DRAWDOWN_PCT
from utils_v6_compat import dec, fmt, log, save_state, utc_day_key

class RiskManager:
    def __init__(self, state):
        self.state = state
        self._roll_day()
    def _roll_day(self):
        today = utc_day_key()
        if self.state.get("risk_day") != today:
            self.state["risk_day"] = today
            self.state["daily_trades"] = 0
            self.state["daily_realized_pnl"] = "0"
            save_state(self.state)
    def _update_peak(self, equity):
        peak = dec(self.state.get("equity_peak", fmt(equity)))
        if equity > peak:
            self.state["equity_peak"] = fmt(equity)
            save_state(self.state)
            return equity
        return peak
    def check_open(self, equity, day_start_equity):
        self._roll_day()
        equity, day_start_equity = dec(equity), dec(day_start_equity)
        until = float(self.state.get("cooldown_until", 0))
        if time.time() < until:
            return False, "đang trong cooldown sau chuỗi thua"
        daily_pnl = equity - day_start_equity
        daily_limit = day_start_equity * MAX_DAILY_LOSS_PCT
        if daily_pnl <= -daily_limit:
            return False, f"chạm giới hạn lỗ ngày ({fmt(daily_pnl)} USDT / giới hạn {fmt(daily_limit)} USDT)"
        if int(self.state.get("daily_trades", 0)) >= MAX_DAILY_TRADES:
            return False, "đã đạt giới hạn số lệnh trong ngày"
        peak = self._update_peak(equity)
        if peak > 0 and (peak - equity) / peak >= MAX_DRAWDOWN_PCT:
            return False, "chạm giới hạn drawdown"
        return True, "OK"
    def register_open(self):
        self._roll_day()
        self.state["daily_trades"] = int(self.state.get("daily_trades", 0)) + 1
        save_state(self.state)
    def record_result(self, net):
        self._roll_day()
        net = dec(net)
        self.state["daily_realized_pnl"] = fmt(dec(self.state.get("daily_realized_pnl", "0")) + net)
        losses = int(self.state.get("consecutive_losses", 0))
        if net < 0:
            losses += 1
            if losses >= MAX_CONSECUTIVE_LOSSES:
                self.state["cooldown_until"] = time.time() + COOLDOWN_MINUTES * 60
                log.warning("Thua liên tiếp %d lệnh; tạm nghỉ %d phút.", losses, COOLDOWN_MINUTES)
                losses = 0
        else:
            losses = 0
        self.state["consecutive_losses"] = losses
        save_state(self.state)
    def reset_peak(self, equity):
        self.state["equity_peak"] = fmt(equity)
        save_state(self.state)
        log.warning("Reset equity peak về %s", fmt(equity))

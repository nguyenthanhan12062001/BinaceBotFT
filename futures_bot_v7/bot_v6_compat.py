"""V6.3 controller: 1m scalp signal + 5m trend, fail-closed monitoring."""
import math
import time
from binance.client import Client
from analytics import trade_analytics
from config_v6_compat import (API_KEY, API_SECRET, CONFIRM_LIVE, LEVERAGE, LOOP_SECONDS,
    MAX_API_BACKOFF_SECONDS, MAX_CANDLE_RETRIES, MIN_BARS, MODE, RESET_DRAWDOWN_PEAK,
    RESET_SAFETY_HALT, SIGNAL_INTERVAL, TREND_INTERVAL, STATUS_SECONDS, SYMBOL, TRADES_FILE, VALID_MODES)
from live_broker_v6_compat import LiveBroker
from paper_broker_v6_compat import PaperBroker
from risk_v6_compat import RiskManager
from strategy_v6_compat import (add_indicators, add_trend_indicator, fetch_signal_candles,
    fetch_trend_candles, get_signal, load_filters, exit_plan, worth_trading)
from notify import attach_telegram
from utils_v6_compat import fmt, load_state, log, save_state, setup_logging


def make_client():
    if MODE != "paper":
        raise RuntimeError("Bản compat chỉ còn chạy paper; dùng bot.py")
    if MODE not in VALID_MODES:
        raise RuntimeError("BOT_MODE phải là paper, testnet hoặc live")
    timeout = {"timeout": 12}
    if MODE == "paper":
        return Client(API_KEY or None, API_SECRET or None, requests_params=timeout)
    if not API_KEY or not API_SECRET:
        raise RuntimeError("Thiếu BINANCE_API_KEY hoặc BINANCE_API_SECRET")
    if MODE == "live" and CONFIRM_LIVE != "YES":
        raise RuntimeError("Chạy live cần CONFIRM_LIVE=YES")
    return Client(API_KEY, API_SECRET, testnet=(MODE == "testnet"), requests_params=timeout)


class Bot:
    def __init__(self):
        self.state = load_state()
        self.client = make_client()
        self.filters = load_filters(self.client)
        self.risk = RiskManager(self.state)
        self.broker = (PaperBroker(self.client, self.filters, self.state, self.risk)
                       if MODE == "paper" else LiveBroker(self.client, self.filters, self.risk, self.state))
        if RESET_SAFETY_HALT:
            if self.state.get("account_config_mismatch"):
                raise RuntimeError("Không thể reset halt: vị thế hiện có sai leverage/margin. Xử lý vị thế thủ công trước.")
            if self.state.get("live", {}).get("pending_order"):
                raise RuntimeError("Không thể reset halt khi còn pending order cần đối soát.")
            if MODE != "paper":
                live_position = self.broker.position()
                if live_position is not None:
                    # Chỉ cho reset sau khi xác minh lại hai lệnh bảo vệ trên sàn.
                    self.broker.protect(live_position)
            self.state.pop("safety_halt", None)
            self.state.pop("safety_halt_reason", None)
            save_state(self.state)
            log.warning("Safety halt đã được reset thủ công qua RESET_SAFETY_HALT=YES")
        if RESET_DRAWDOWN_PEAK:
            equity, _ = self.broker.account_state()
            self.risk.reset_peak(equity)
        self.last_done = None
        self.pending = None
        self.failures = 0
        self.last_status = 0.0
        self.last_trend_fetch = 0.0
        self.trend_frame = None
        self.monitor_errors = 0
        self.healthy = 0
        self.warned_short_data = False

    def tick(self):
        price = self.broker.price()
        monitor_ok = True
        try:
            self.broker.check_risk(price)
            self.monitor_errors = 0
            self._auto_resume()
        except Exception:
            monitor_ok = False
            self.monitor_errors += 1
            self.healthy = 0
            log.exception("Lỗi kiểm tra vị thế/SL/TP (%d lần liên tiếp).", self.monitor_errors)
            if self.monitor_errors >= 3 and not self.state.get("safety_halt"):
                self.state["safety_halt"] = True
                self.state["safety_halt_reason"] = "risk_monitor_api_failures"
                save_state(self.state)
                log.critical("Đã bật SAFETY HALT do không xác minh được trạng thái bảo vệ.")

        candles = fetch_signal_candles(self.client)
        if len(candles) < MIN_BARS:
            if not self.warned_short_data:
                log.info("Đang chờ đủ dữ liệu nến.")
                self.warned_short_data = True
            return
        frame = add_indicators(candles)
        candle_time = int(frame.iloc[-1]["open_time"])

        if self.last_done is None:
            self.last_done = candle_time
            log.info("Khởi động: bỏ qua tín hiệu nến đã đóng gần nhất.")
        elif candle_time != self.last_done:
            if candle_time != self.pending:
                self.pending, self.failures = candle_time, 0
            if monitor_ok:
                self._process_candle(frame, candle_time)
            else:
                log.warning("Bỏ qua entry vì vòng kiểm tra SL/TP không thành công.")

        self._status(price)

    def _auto_resume(self):
        """Chỉ gỡ halt do mất kết nối, sau 12 lần kiểm tra vị thế thành công liên tiếp."""
        if (self.state.get("safety_halt_reason") != "risk_monitor_api_failures"
                or self.state.get("live", {}).get("pending_order")):
            self.healthy = 0
            return
        self.healthy += 1
        if self.healthy >= 12:
            self.state.pop("safety_halt", None)
            self.state.pop("safety_halt_reason", None)
            save_state(self.state)
            log.warning("Kết nối ổn định lại; tự gỡ SAFETY HALT.")

    def _get_trend(self):
        now = time.monotonic()
        if self.trend_frame is None or now - self.last_trend_fetch >= 30:
            self.trend_frame = add_trend_indicator(fetch_trend_candles(self.client))
            self.last_trend_fetch = now
        return self.trend_frame

    def _process_candle(self, frame, candle_time):
        try:
            self._handle_candle(frame)
        except Exception:
            self.failures += 1
            log.exception("Lỗi xử lý nến %s (%d/%d)", candle_time, self.failures, MAX_CANDLE_RETRIES)
            if self.failures < MAX_CANDLE_RETRIES:
                return
            # Lệnh không rõ trạng thái đã do broker tự halt; lỗi khác chỉ bỏ nến này.
            log.error("Bỏ qua nến %s sau nhiều lần lỗi.", candle_time)
        self.last_done, self.pending, self.failures = candle_time, None, 0

    def _handle_candle(self, frame):
        trend = self._get_trend()
        signal = get_signal(frame, trend)
        current = frame.iloc[-1]
        position = self.broker.position()
        log.info("Nến %s đóng | close=%.2f | RSI=%.1f | signal=%s | trend=%s | pos=%s",
                 SIGNAL_INTERVAL, float(current["close"]), float(current["rsi"]), signal or "none",
                 "up" if trend.iloc[-1]["close"] > trend.iloc[-1]["trend_ema"] else "down",
                 position["side"] if position else "flat")
        if signal is None:
            return
        if self.state.get("safety_halt"):
            log.warning("Có tín hiệu %s nhưng SAFETY HALT đang bật; không mở lệnh.", signal)
            return
        if position is None:
            self._try_open(signal, current.get("atr_pct"))
        elif position["side"] != signal:
            self.broker.close("signal_reversal")
            if self.broker.position() is None and not self.state.get("safety_halt"):
                self._try_open(signal, current.get("atr_pct"))

    def _try_open(self, signal, atr_pct):
        try:
            plan = exit_plan(atr_pct)
            if not worth_trading(plan):
                log.info("Bỏ qua %s: SL quá hẹp so với phí.", signal)
                return
            self.broker.open(signal, self.broker.price(), plan)
        except ValueError as exc:  # không đủ cỡ lệnh: bỏ qua, không khóa bot
            log.warning("Bỏ qua tín hiệu %s: %s", signal, exc)

    def _status(self, price):
        if time.monotonic() - self.last_status < STATUS_SECONDS:
            return
        self.last_status = time.monotonic()
        pos = self.broker.position()
        pos_text = f"{pos['side']} {fmt(pos['qty'])} @ {fmt(pos['entry'])}" if pos else "flat"
        equity, _ = self.broker.account_state()
        stats = trade_analytics(TRADES_FILE)
        pf = stats["profit_factor"]
        pf_text = "∞" if pf == math.inf else f"{pf:.2f}"
        halt = self.state.get("safety_halt_reason", "") if self.state.get("safety_halt") else "OFF"
        log.info("BTC=%s | pos=%s | equity=%s | trades=%d | win=%.1f%% | PF=%s | DD=%.2f | HALT=%s",
                 fmt(price), pos_text, fmt(equity), stats["trades"], stats["win_rate"],
                 pf_text, stats["max_drawdown"], halt)

    def run(self):
        log.info("BOT V6.3 | %s | mode=%s | signal=%s | trend=%s | leverage=%dx",
                 SYMBOL, MODE.upper(), SIGNAL_INTERVAL, TREND_INTERVAL, LEVERAGE)
        backoff = LOOP_SECONDS
        while True:
            started = time.monotonic()
            try:
                self.tick()
                backoff = LOOP_SECONDS
            except KeyboardInterrupt:
                raise
            except Exception:
                log.exception("Lỗi vòng lặp; sẽ kết nối lại với backoff.")
                backoff = min(max(backoff * 2, LOOP_SECONDS), MAX_API_BACKOFF_SECONDS)
            elapsed = time.monotonic() - started
            time.sleep(max(1, backoff - elapsed))


def main():
    setup_logging()
    attach_telegram(log)
    try:
        Bot().run()
    except KeyboardInterrupt:
        log.info("Bot dừng. Kiểm tra vị thế và lệnh bảo vệ trên Binance trước khi thoát.")
    except Exception:
        log.exception("Không khởi động được Bot V6.")
        raise

if __name__ == "__main__":
    main()

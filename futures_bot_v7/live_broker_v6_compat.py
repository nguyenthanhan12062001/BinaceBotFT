"""Live/Testnet broker V6.3: idempotency, fail-closed, SL/TP verification.

Không tự gửi lại lệnh Market khi kết quả API không rõ. Trường hợp không thể
đối soát sẽ khóa mở lệnh mới để người vận hành kiểm tra trên Binance.
"""
import time
from datetime import datetime, timezone
from config_v6_compat import BREAKEVEN, CLIENT_ID_PREFIX, FEE_RATE, LEVERAGE, SIDE_BUY, SIDE_SELL, SYMBOL, TRADING_INCOME_TYPES
from strategy_v6_compat import calc_qty, protection_levels, reached_breakeven
from utils_v6_compat import append_trade, dec, fmt, log, make_client_id, now_ms, save_state, utc_now_iso

INCOME_PAGE = 1000
# Mã lỗi nghĩa là sàn CHẮC CHẮN từ chối lệnh (không phải timeout).
REJECT_CODES = {-1013, -1102, -1106, -1111, -1116, -2019, -2022, -4003, -4164}

def fetch_trading_income(client, start_ms):
    rows, cursor, bnb = [], int(start_ms), None
    for _ in range(50):
        batch = client.futures_income_history(symbol=SYMBOL, startTime=cursor, limit=INCOME_PAGE)
        for item in batch:
            if item.get("incomeType") in TRADING_INCOME_TYPES:
                amount = dec(item["income"])
                if item.get("asset") == "BNB":  # quy đổi theo giá hiện tại (xấp xỉ)
                    bnb = bnb or dec(client.futures_symbol_ticker(symbol="BNBUSDT")["price"])
                    amount *= bnb
                rows.append((int(item["time"]), item["incomeType"], amount, item.get("tranId")))
        if len(batch) < INCOME_PAGE:
            break
        next_cursor = int(batch[-1]["time"]) + 1
        if next_cursor <= cursor:
            break
        cursor = next_cursor
    # Khử trùng bản ghi theo tranId nếu API trả lại trang trùng.
    unique = {}
    for row in rows:
        unique[row[3] if row[3] is not None else (row[0], row[1], row[2])] = row
    return list(unique.values())

def _sum_type(rows, kind):
    return sum((r[2] for r in rows if r[1] == kind), dec(0))

def _matches(order, order_type, price, side):
    return (
        (order.get("orderType") or order.get("type")) == order_type
        and dec(order.get("triggerPrice", order.get("stopPrice", "0"))) == dec(price)
        and order.get("side") == side
        and order.get("closePosition") in (True, "true", "TRUE")
        and order.get("workingType") == "MARK_PRICE"
        and order.get("positionSide", "BOTH") == "BOTH"
        and order.get("algoStatus", "NEW") == "NEW"
    )

class LiveBroker:
    def __init__(self, client, filters, risk, state):
        self.client, self.filters, self.risk, self.state = client, filters, risk, state
        self.live = state.setdefault("live", {})
        self._setup_account()
        if "session_start_ms" not in self.live:
            self.live["session_start_ms"] = now_ms()
            self.live["session_base"] = fmt(self._wallet_balance())
            self.live["income_cursor_ms"] = int(self.live["session_start_ms"])
            self.live["income_totals"] = {"REALIZED_PNL": "0", "COMMISSION": "0", "FUNDING_FEE": "0"}
            self.live["income_seen"] = []
            self.live["income_day_key"] = datetime.now(timezone.utc).strftime("%Y-%m-%d")
            self.live["income_today"] = "0"
            save_state(state)
        self.live.setdefault("income_cursor_ms", int(self.live["session_start_ms"]))
        self.live.setdefault("income_totals", {"REALIZED_PNL": "0", "COMMISSION": "0", "FUNDING_FEE": "0"})
        self.live.setdefault("income_seen", [])
        # Không tiếp quản lệnh của V5: cần xử lý thủ công trước khi bật V6.
        try:
            legacy = self._legacy_orders()
        except Exception:
            legacy = []
            self._halt("cannot_check_legacy_fvb5_orders")
        if legacy:
            self._halt("legacy_fvb5_orders_found_manual_cleanup_required")
            log.critical("Tìm thấy %d lệnh FVB5 còn mở. V6 sẽ không tiếp quản chúng.", len(legacy))
        # Không tự xóa pending intent khi khởi động lại.
        if self.live.get("pending_order"):
            log.critical("Phát hiện lệnh đang chờ đối soát từ phiên trước: %s",
                         self.live["pending_order"].get("client_id"))
            self._halt("pending_order_requires_reconciliation")

    def _halt(self, reason):
        self.state["safety_halt"] = True
        self.state["safety_halt_reason"] = reason
        save_state(self.state)
        log.critical("SAFETY HALT: %s", reason)

    def _setup_account(self):
        mode = self.client.futures_get_position_mode()
        if mode.get("dualSidePosition"):
            raise RuntimeError("Tài khoản đang ở Hedge Mode. V6 yêu cầu One-way Mode.")
        positions = self.client.futures_position_information(symbol=SYMBOL)
        active = [p for p in positions if dec(p.get("positionAmt", "0")) != 0]
        if active:
            # Không tự đổi leverage/margin khi người dùng đang có vị thế.
            mismatch = any(int(p.get("leverage", LEVERAGE)) != LEVERAGE
                           or str(p.get("isolated", "true")).lower() not in ("true", "1")
                           for p in active)
            if mismatch:
                self.state["account_config_mismatch"] = True
                self._halt("existing_position_leverage_or_margin_mismatch")
            return
        self.client.futures_change_leverage(symbol=SYMBOL, leverage=LEVERAGE)
        try:
            self.client.futures_change_margin_type(symbol=SYMBOL, marginType="ISOLATED")
        except Exception as exc:
            if "No need to change margin type" not in str(exc) and "-4046" not in str(exc):
                raise
        self.state.pop("account_config_mismatch", None)
        save_state(self.state)

    def _wallet_balance(self):
        return dec(self.client.futures_account().get("totalWalletBalance", "0"))

    def _refresh_income_cache(self):
        cursor = int(self.live.get("income_cursor_ms", self.live["session_start_ms"]))
        # Income History giới hạn khoảng truy vấn; nếu bot offline quá lâu,
        # không thể chứng minh cache đã đầy đủ nên phải fail closed.
        if now_ms() - cursor > 6 * 24 * 60 * 60 * 1000:
            self._halt("income_history_gap_over_six_days_manual_reconciliation_required")
            raise RuntimeError("Income History cache bị gián đoạn quá 6 ngày; cần đối soát thủ công.")
        rows = fetch_trading_income(self.client, cursor)
        seen = dict.fromkeys(str(x) for x in self.live.get("income_seen", []))
        totals = self.live.setdefault("income_totals", {"REALIZED_PNL": "0", "COMMISSION": "0", "FUNDING_FEE": "0"})
        day_key = datetime.now(timezone.utc).strftime("%Y-%m-%d")
        if self.live.get("income_day_key") != day_key:
            self.live["income_day_key"] = day_key
            self.live["income_today"] = "0"
        midnight = int(datetime.now(timezone.utc).replace(hour=0, minute=0, second=0, microsecond=0).timestamp() * 1000)
        max_time = cursor
        for row in rows:
            time_ms, kind, amount, tran_id = row
            identity = str(tran_id) if tran_id is not None else f"{time_ms}:{kind}:{amount}"
            if identity in seen:
                continue
            seen[identity] = None
            totals[kind] = fmt(dec(totals.get(kind, "0")) + amount)
            if time_ms >= midnight:
                self.live["income_today"] = fmt(dec(self.live.get("income_today", "0")) + amount)
            max_time = max(max_time, time_ms)
        # Chỉ giữ cửa sổ ID gần nhất để state không tăng vô hạn.
        self.live["income_seen"] = list(seen)[-3000:]
        # Quét chồng 60 giây để bắt income được Binance cập nhật trễ;
        # tranId/identity đã thấy sẽ bị loại trùng.
        self.live["income_cursor_ms"] = max(
            int(self.live.get("session_start_ms", cursor)),
            max(max_time, now_ms()) - 60_000,
        )
        save_state(self.state)

    def account_state(self):
        self._refresh_income_cache()
        base = dec(self.live["session_base"])
        totals = self.live["income_totals"]
        total = sum((dec(totals.get(k, "0")) for k in ("REALIZED_PNL", "COMMISSION", "FUNDING_FEE")), dec(0))
        equity = base + total
        day_start = equity - dec(self.live.get("income_today", "0"))
        return equity, day_start

    def price(self):
        return dec(self.client.futures_symbol_ticker(symbol=SYMBOL)["price"])

    def position(self):
        for item in self.client.futures_position_information(symbol=SYMBOL):
            amount = dec(item["positionAmt"])
            if amount:
                return {"side": "LONG" if amount > 0 else "SHORT",
                        "qty": abs(amount), "entry": dec(item["entryPrice"])}
        return None

    def _all_open_orders(self):
        # Binance migrated USDⓈ-M conditional orders to Algo Service.
        regular = self.client.futures_get_open_orders(symbol=SYMBOL)
        algo = self.client.futures_get_open_algo_orders(symbol=SYMBOL)
        return list(regular) + list(algo)

    def _legacy_orders(self):
        return [o for o in self._all_open_orders()
                if str(o.get("clientAlgoId", o.get("clientOrderId", ""))).startswith("FVB5")]

    def _owned_orders(self):
        return [o for o in self._all_open_orders()
                if str(o.get("clientAlgoId", o.get("clientOrderId", ""))).startswith(CLIENT_ID_PREFIX)]

    def _cancel_owned_orders(self):
        try:
            for order in self._owned_orders():
                if order.get("algoId") is not None:
                    self.client.futures_cancel_algo_order(symbol=SYMBOL, algoId=order["algoId"])
                else:
                    self.client.futures_cancel_order(symbol=SYMBOL, orderId=order["orderId"])
            remaining = self._owned_orders()
            if remaining:
                raise RuntimeError("Vẫn còn lệnh bot sau khi yêu cầu hủy.")
        except Exception:
            self._halt("owned_order_cancel_not_confirmed")
            raise

    def _wait_position(self, expected_side=None, tries=12):
        for _ in range(tries):
            p = self.position()
            if p and (expected_side is None or p["side"] == expected_side):
                return p
            time.sleep(1)
        return None

    def _wait_flat(self, tries=15):
        for _ in range(tries):
            if self.position() is None:
                return True
            time.sleep(1)
        return False

    def _query_order(self, client_id):
        return self.client.futures_get_order(symbol=SYMBOL, origClientOrderId=client_id)

    def open(self, side, price, plan=None):
        if self.state.get("safety_halt"):
            log.error("Không mở lệnh vì safety halt đang bật.")
            return False
        if self.live.get("pending_order"):
            self._halt("unresolved_pending_order_before_new_entry")
            return False
        if self.position() is not None:
            log.warning("Đã có vị thế trên sàn; từ chối mở thêm.")
            return False
        allowed, reason = self.risk.check_open(*self.account_state())
        if not allowed:
            log.warning("[RISK] Không mở lệnh: %s", reason)
            return False
        account_equity, _ = self.account_state()
        qty = calc_qty(price, self.filters, account_equity, plan and plan["sl"])
        self.state["exit"] = plan
        client_id = make_client_id("ENTRY")
        intent = {"action": "OPEN", "side": side, "qty": fmt(qty),
                  "client_id": client_id, "opened_ms": now_ms(), "created_ms": now_ms()}
        self.live["pending_order"] = intent
        save_state(self.state)  # ghi intent trước khi gọi API
        try:
            self.client.futures_create_order(
                symbol=SYMBOL, side=SIDE_BUY if side == "LONG" else SIDE_SELL,
                type="MARKET", quantity=fmt(qty), newClientOrderId=client_id)
        except Exception as exc:
            if getattr(exc, "code", None) in REJECT_CODES:
                self.live.pop("pending_order", None)
                save_state(self.state)
                log.error("Sàn từ chối lệnh mở: %s", exc)
                return False
            log.warning("Kết quả gửi lệnh mở không rõ; truy vấn đúng clientOrderId: %s", exc)
            try:
                self._query_order(client_id)
            except Exception:
                self._halt("entry_api_outcome_unknown_do_not_resubmit")
                raise RuntimeError("Không xác định được lệnh mở; không gửi lệnh mới.") from exc
        position = self._wait_position(side)
        if position is None:
            self._halt("entry_order_submitted_but_position_not_confirmed")
            raise RuntimeError("Không xác nhận được vị thế sau lệnh mở.")
        self.live["position"] = {"side": side, "qty": fmt(position["qty"]),
                                 "entry": fmt(position["entry"]), "opened_ms": intent["opened_ms"]}
        self.live.pop("pending_order", None)
        self.risk.register_open()
        save_state(self.state)
        log.info("[LIVE] MỞ %s qty=%s entry=%s", side, fmt(position["qty"]), fmt(position["entry"]))
        self.protect(position)
        return True

    def protect(self, position):
        legacy = self._legacy_orders()
        if legacy:
            self._halt("legacy_fvb5_protective_orders_must_be_managed_manually")
            raise RuntimeError("Còn lệnh bảo vệ FVB5 trên sàn; V6 không tự hủy lệnh phiên bản cũ.")
        stop, target = protection_levels(position["side"], position["entry"], self.filters["tick"], self.state.get("exit"))
        close_side = SIDE_SELL if position["side"] == "LONG" else SIDE_BUY
        owned = self._owned_orders()
        stop_ok = any(_matches(o, "STOP_MARKET", stop, close_side) for o in owned)
        target_ok = any(_matches(o, "TAKE_PROFIT_MARKET", target, close_side) for o in owned)
        if len(owned) == 2 and stop_ok and target_ok:
            return
        log.warning("Đồng bộ lại SL/TP: SL=%s TP=%s", fmt(stop), fmt(target))
        self._cancel_owned_orders()
        try:
            self.client.futures_create_algo_order(
                algoType="CONDITIONAL", symbol=SYMBOL, side=close_side, type="STOP_MARKET",
                triggerPrice=fmt(stop), closePosition="true", workingType="MARK_PRICE",
                clientAlgoId=make_client_id("SL"))
            self.client.futures_create_algo_order(
                algoType="CONDITIONAL", symbol=SYMBOL, side=close_side, type="TAKE_PROFIT_MARKET",
                triggerPrice=fmt(target), closePosition="true", workingType="MARK_PRICE",
                clientAlgoId=make_client_id("TP"))
            verified = self._owned_orders()
            if len(verified) != 2 or not any(_matches(o, "STOP_MARKET", stop, close_side) for o in verified) \
                    or not any(_matches(o, "TAKE_PROFIT_MARKET", target, close_side) for o in verified):
                raise RuntimeError("Không xác minh được đầy đủ hai lệnh bảo vệ SL/TP.")
        except Exception:
            self._halt("protective_orders_setup_or_verification_failed")
            self.emergency_close()
            raise

    def close(self, reason):
        if self.live.get("pending_order"):
            self._halt("pending_order_blocks_close_until_reconciled")
            raise RuntimeError("Có lệnh đang chờ đối soát; không gửi lệnh đóng mới.")
        position = self.position()
        if position is None:
            self._finalize(self.price(), reason)
            return True
        client_id = make_client_id("EXIT")
        intent = {"action": "CLOSE", "side": position["side"], "qty": fmt(position["qty"]),
                  "client_id": client_id, "created_ms": now_ms(), "reason": reason}
        self.live["pending_order"] = intent
        save_state(self.state)
        # Giữ SL/TP cho đến khi chắc chắn đã đóng được vị thế.
        try:
            self.client.futures_create_order(
                symbol=SYMBOL, side=SIDE_SELL if position["side"] == "LONG" else SIDE_BUY,
                type="MARKET", quantity=fmt(position["qty"]), reduceOnly="true",
                newClientOrderId=client_id)
        except Exception as exc:
            if getattr(exc, "code", None) in REJECT_CODES:
                self.live.pop("pending_order", None)
                self._halt("exit_order_rejected")
                raise
            try:
                self._query_order(client_id)
            except Exception:
                self._halt("exit_api_outcome_unknown_do_not_resubmit")
                raise RuntimeError("Không rõ lệnh đóng đã được nhận hay chưa; không gửi lại.") from exc
        if not self._wait_flat():
            self._halt("exit_order_sent_but_position_not_flat")
            raise RuntimeError("Vị thế chưa về 0; không mở lệnh ngược.")
        self.live.pop("pending_order", None)
        save_state(self.state)
        self._finalize(self.price(), reason)
        return True

    def emergency_close(self):
        try:
            self.close("emergency_close_after_protection_failure")
        except Exception:
            self._halt("emergency_close_failed_manual_intervention_required")
            log.critical("KHÔNG ĐÓNG ĐƯỢC VỊ THẾ. Kiểm tra Binance ngay.", exc_info=True)

    def _finalize(self, exit_price, reason):
        snapshot = self.live.get("position")
        if not snapshot:
            self._cancel_owned_orders()
            return
        if not snapshot.get("opened_ms"):
            self._halt("position_open_time_unknown_manual_reconciliation_required")
            return
        side, qty, entry = snapshot["side"], dec(snapshot["qty"]), dec(snapshot["entry"])
        exit_ref = dec(exit_price)
        rows = []
        # Cho Binance thời gian cập nhật income. Không dùng income rỗng như PnL=0.
        for _ in range(6):
            rows = fetch_trading_income(self.client, int(snapshot["opened_ms"]))
            if any(r[1] == "REALIZED_PNL" for r in rows) and any(r[1] == "COMMISSION" for r in rows):
                break
            time.sleep(2)
        if any(r[1] == "REALIZED_PNL" for r in rows) and any(r[1] == "COMMISSION" for r in rows):
            gross = _sum_type(rows, "REALIZED_PNL")
            fees = -_sum_type(rows, "COMMISSION")
            funding = _sum_type(rows, "FUNDING_FEE")
            source = "exchange_income"
        else:
            # PnL ước tính chỉ để nhật ký; không coi là số liệu đối soát chính thức.
            direction = 1 if side == "LONG" else -1
            gross = (exit_ref - entry) * qty * direction
            fees = (entry + exit_ref) * qty * FEE_RATE
            funding, source = dec(0), "estimate_unconfirmed"
            self._halt("exchange_income_not_ready_trade_result_estimated")
        net = gross - fees + funding
        self.live.pop("position", None)
        self.state.pop("exit", None)
        save_state(self.state)
        self.risk.record_result(net)
        self._cancel_owned_orders()
        append_trade({"time_utc": utc_now_iso(), "mode": "live", "side": side,
                      "qty": fmt(qty), "entry": fmt(entry), "exit": fmt(exit_ref),
                      "gross_pnl": fmt(gross), "fees": fmt(fees), "funding": fmt(funding),
                      "net_pnl": fmt(net), "reason": reason, "source": source})
        log.warning("[LIVE] ĐÓNG %s | %s | net=%s (%s)", side, reason, fmt(net), source)

    def check_risk(self, price):
        if self._legacy_orders():
            self._halt("legacy_fvb5_orders_found_manual_cleanup_required")
            raise RuntimeError("Còn lệnh FVB5 trên sàn; V6 không tiếp quản.")
        position = self.position()
        pending = self.live.get("pending_order")

        if pending:
            try:
                order = self._query_order(pending["client_id"])
                status = order.get("status", "UNKNOWN")
            except Exception as exc:
                self._halt("pending_order_status_unavailable_manual_reconciliation_required")
                # -2013: sàn không có lệnh này. Sau 60s thì gỡ pending (halt vẫn giữ).
                if getattr(exc, "code", None) == -2013 and now_ms() - pending["created_ms"] > 60_000:
                    if pending.get("action") == "CLOSE" or position is None:
                        self.live.pop("pending_order", None)
                        save_state(self.state)
                if position:
                    self.protect(position)
                return

            if pending.get("action") == "OPEN":
                if position and position["side"] == pending.get("side"):
                    self.live["position"] = {
                        "side": position["side"], "qty": fmt(position["qty"]),
                        "entry": fmt(position["entry"]), "opened_ms": int(pending["opened_ms"]),
                    }
                    self.live.pop("pending_order", None)
                    self.risk.register_open()
                    save_state(self.state)
                    log.warning("Đã phục hồi entry từ clientOrderId cũ; không gửi lệnh mới.")
                elif status in ("CANCELED", "REJECTED", "EXPIRED") and position is None:
                    self.live.pop("pending_order", None)
                    save_state(self.state)
                else:
                    self._halt("entry_order_pending_or_position_mismatch")
                    return
            elif pending.get("action") == "CLOSE":
                if position is None:
                    self.live.pop("pending_order", None)
                    save_state(self.state)
                    self._finalize(price, pending.get("reason", "recovered_close"))
                    return
                if status in ("CANCELED", "REJECTED", "EXPIRED"):
                    self.live.pop("pending_order", None)
                    save_state(self.state)
                    self._halt("close_order_not_executed_position_still_open")
                    self.protect(position)
                    return
                self._halt("close_order_pending_or_partially_filled")
                self.protect(position)
                return

        if position is None:
            if self.live.get("position"):
                self._finalize(price, "exchange_or_manual_close")
            else:
                self._cancel_owned_orders()
            return
        if not self.live.get("position"):
            # Không bịa thời điểm mở; vẫn cố bảo vệ vị thế, nhưng khóa mở lệnh mới.
            self.live["position"] = {"side": position["side"], "qty": fmt(position["qty"]),
                                     "entry": fmt(position["entry"]), "opened_ms": 0}
            save_state(self.state)
            self._halt("recovered_exchange_position_open_time_unknown")
        plan = self.state.get("exit")
        if BREAKEVEN and plan and not plan["be"] and reached_breakeven(
                position["side"], position["entry"], price, plan):
            plan["be"] = True
            save_state(self.state)
        self.protect(position)

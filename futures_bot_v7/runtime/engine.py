"""Mỗi (symbol, chiều) tối đa một vị thế, thuộc đúng một chiến lược, nên SL/TP không xung đột."""
import logging, time, uuid
from datetime import datetime, timezone
from decimal import Decimal
import config as cfg
from risk_v7.cooldown import AdaptiveCooldown
from risk_v7.portfolio_risk import PortfolioRiskManager
from strategy_v6_compat import calc_qty, protection_levels, reached_breakeven, worth_trading
from runtime.exchange import Rejected

log = logging.getLogger("futures_bot")
D = lambda x: Decimal(str(x))
now_ms = lambda: int(time.time() * 1000)
new_id = lambda tag: f"FVB7-{tag}-{uuid.uuid4().hex[:16]}"

class Engine:
    def __init__(self, exchange, filters, strategies, state, save):
        self.ex, self.filters, self.strategies, self.st, self.save = exchange, filters, strategies, state, save
        self.slots = state.setdefault("slots", {})
        self.portfolio = PortfolioRiskManager(cfg.MAX_OPEN_RISK_PCT, cfg.MAX_PORTFOLIO_MARGIN_PCT)
        self.cooldown = AdaptiveCooldown(cfg.COOLDOWN_MINUTES, cfg.MAX_COOLDOWN_MINUTES)

    def halt(self, reason):
        self.st["halt"] = reason
        self.save()
        log.critical("SAFETY HALT: %s", reason)

    def account(self):
        equity = self.ex.balance()
        day = datetime.now(timezone.utc).strftime("%Y-%m-%d")
        if self.st.get("day") != day:
            self.st.update(day=day, day_start=str(equity), trades_today=0)
        self.st["peak"] = str(max(equity, D(self.st.get("peak", equity))))
        return equity

    def block_reason(self, equity):
        start, peak = D(self.st["day_start"]), D(self.st["peak"])
        if self.st.get("halt"):
            return "halt: " + self.st["halt"]
        if time.time() < self.st.get("cooldown_until", 0):
            return "đang cooldown"
        if start - equity >= start * cfg.MAX_DAILY_LOSS_PCT:
            return "chạm lỗ ngày"
        if peak - equity >= peak * cfg.MAX_DRAWDOWN_PCT:
            return "chạm drawdown"
        if self.st["trades_today"] >= cfg.MAX_DAILY_TRADES:
            return "đủ số lệnh trong ngày"

    def manage(self):
        positions = self.ex.positions()
        for key in set(f"{s}:{d}" for s, d in positions) - set(self.slots):
            if self.st.get("halt") != f"vị thế lạ {key}":
                self.halt(f"vị thế lạ {key}")  # không tự đụng vào
        for key, slot in list(self.slots.items()):
            try:
                self._manage(key, slot, positions.get(tuple(key.split(":"))))
            except Exception as exc:
                # A position that cannot be reconciled must stop new entries.
                log.exception("Lỗi quản lý %s; thử lại vòng sau", key)
                self.halt(f"lỗi quản lý vị thế {key}: {type(exc).__name__}")

    def _sync_slot_position(self, slot, pos):
        qty, entry = D(pos[0]), D(pos[1])
        slot["qty"] = str(qty)
        slot["entry"] = str(entry)
        notional = qty * entry
        slot["risk"] = str(notional * (D(slot["plan"]["sl"]) + 2 * (cfg.FEE_RATE + cfg.SLIPPAGE_RATE)))
        slot["margin"] = str(notional / cfg.LEVERAGE)

    def _manage(self, key, slot, pos):
        s, side = key.split(":")
        if slot["status"] == "opening":
            if pos:
                self._sync_slot_position(slot, pos)
                slot["status"] = "open"
                self.st["trades_today"] = self.st.get("trades_today", 0) + 1
                self.save()
                log.info("MỞ %s %s qty=%s entry=%s [%s]", s, side, pos[0], pos[1], slot["strategy"])
            else:
                status = self.ex.order_status(s, slot["cid"])
                old = now_ms() - slot["ms"] > 60_000
                if status in ("CANCELED", "REJECTED", "EXPIRED"):
                    self._drop(key)
                elif old and status is None:
                    self._drop(key)
                    self.halt(f"lệnh mở {key} không tìm thấy, hãy kiểm tra sàn")
                elif old and status == "FILLED":
                    self._finalize(key, slot)
                return
        if not pos:
            return self._finalize(key, slot)
        # Keep slot synced if additional partial fills arrive or a close partially filled.
        if str(pos[0]) != slot.get("qty") or str(pos[1]) != slot.get("entry"):
            self._sync_slot_position(slot, pos)
            self.save()
        if slot["status"] == "closing":
            status = self.ex.order_status(s, slot["close_cid"])
            timed_out = now_ms() - slot["close_ms"] > 60_000
            if status in ("CANCELED", "REJECTED", "EXPIRED") or (status is None and timed_out):
                slot["status"] = "open"
                self.save()
            elif status == "PARTIALLY_FILLED" or (status == "NEW" and timed_out):
                try:
                    self.ex.cancel_order(s, slot["close_cid"])
                except Exception:
                    log.exception("Không hủy được lệnh đóng %s; giữ closing để đối soát", slot["close_cid"])
                    return
                # Only revert once the hanging close order is confirmed canceled.
                if self.ex.order_status(s, slot["close_cid"]) in ("CANCELED", "EXPIRED", None):
                    slot["status"] = "open"
                    self.save()
            return
        if cfg.BREAKEVEN and not slot["plan"]["be"] and \
                reached_breakeven(side, slot["entry"], self.ex.price(s), slot["plan"]):
            slot["plan"]["be"] = True
            self.save()
        self._protect(key, slot)

    def _protect(self, key, slot):
        s, side = key.split(":")
        stop, target = protection_levels(side, slot["entry"], self.filters[s]["tick"], slot["plan"])
        want = {("STOP_MARKET", stop), ("TAKE_PROFIT_MARKET", target)}
        have = self.ex.protections(s, side)
        if len(have) == 2 and {(o["type"], o["trigger"]) for o in have} == want:
            return
        try:
            # Install and verify replacements before removing the currently active
            # protection orders. This avoids deliberately creating an unprotected gap.
            have_set = {(o["type"], o["trigger"]) for o in have}
            for kind, trigger in sorted(want - have_set):
                self.ex.protect(s, side, kind, trigger, new_id(kind[:2]))
            current = self.ex.protections(s, side)
            current_set = {(o["type"], o["trigger"]) for o in current}
            if not want.issubset(current_set):
                raise RuntimeError("không xác minh được SL/TP mới")
            for o in current:
                if (o["type"], o["trigger"]) not in want:
                    self.ex.cancel(s, o["id"])
        except Exception:
            if (s, side) not in self.ex.positions():
                return  # vị thế vừa đóng; vòng sau chốt sổ
            log.exception("Không cập nhật được SL/TP %s", key)
            self.halt(f"SL/TP lỗi {key}")
            # If both old protections remain active, retain them and retry later.
            remaining = self.ex.protections(s, side)
            protected = {o["type"] for o in remaining}
            if not {"STOP_MARKET", "TAKE_PROFIT_MARKET"}.issubset(protected):
                self.close(key, "emergency")

    def close(self, key, reason):
        slot, (s, side) = self.slots[key], key.split(":")
        slot.update(status="closing", close_cid=new_id("CL"), close_ms=now_ms(), reason=reason)
        self.save()
        try:
            self.ex.market(s, side, D(slot["qty"]), slot["close_cid"], close=True)
        except Rejected as exc:
            slot["status"] = "open"
            self.halt(f"sàn từ chối đóng {key}: {exc}")
        except Exception:
            log.exception("Chưa rõ kết quả đóng %s; sẽ đối soát", key)

    def _drop(self, key):
        del self.slots[key]
        self.save()

    def _finalize(self, key, slot):
        s, side = key.split(":")
        for o in self.ex.protections(s, side):
            self.ex.cancel(s, o["id"])
        net = self.ex.trade_result(s, side, slot["ms"])
        if net is None:
            slot.setdefault("gone_ms", now_ms())
            if now_ms() - slot["gone_ms"] < 60_000:
                return
            self.halt(f"không lấy được PnL {key}")
        else:
            losses = self.st.get("losses", 0) + 1 if net < 0 else 0
            self.st["losses"] = losses
            if losses >= cfg.MAX_CONSECUTIVE_LOSSES:
                self.st["cooldown_until"] = time.time() + 60 * self.cooldown.duration(losses)
        self._drop(key)
        log.info("ĐÓNG %s %s [%s] net=%s", s, side, slot["strategy"], net)

    def on_candle(self, symbol, frame, trend):
        found = {st.strategy_id: st.generate_signal(frame, trend) for st in self.strategies}
        sides = {x for x in found.values() if x}
        if len(sides) != 1:
            return  # không có tín hiệu hoặc mâu thuẫn
        side = sides.pop()
        owner = next(st for st in self.strategies if found[st.strategy_id] == side)
        other = f"{symbol}:{'SHORT' if side == 'LONG' else 'LONG'}"
        key = f"{symbol}:{side}"
        if other in self.slots:
            # Chỉ chiến lược chủ vị thế mới được đảo chiều.
            if self.slots[other]["status"] == "open" and self.slots[other]["strategy"] == owner.strategy_id:
                self.close(other, "reversal")
            return
        if key in self.slots:
            return
        plan = owner.exit_plan(frame)
        if not worth_trading(plan):
            return
        equity = self.account()
        reason = self.block_reason(equity)
        if reason:
            log.info("Bỏ %s %s: %s", symbol, side, reason)
            return
        price = self.ex.price(symbol)
        try:
            base_qty = calc_qty(price, self.filters[symbol], equity, plan["sl"])
        except ValueError as exc:
            log.info("Bỏ %s %s: %s", symbol, side, exc)
            return
        same_side_count = sum(1 for k in self.slots if k.endswith(f":{side}"))
        adx_val = frame.iloc[-1].get("adx") if frame is not None and len(frame) else None
        if adx_val is not None and str(adx_val) == "nan":
            adx_val = None
        mult = self.portfolio.risk_multiplier(side, same_side_count=same_side_count, adx=adx_val)
        from decimal import ROUND_DOWN, ROUND_UP
        from utils_v6_compat import round_step
        f = self.filters[symbol]
        qty = round_step(base_qty * mult, f["step"], ROUND_DOWN)
        floor_qty = max(D(f["min_qty"]), round_step(D(f["min_notional"]) / price, f["step"], ROUND_UP))
        if qty < floor_qty:
            log.info("Bỏ %s %s: khối lượng sau risk_mult=%s nhỏ hơn tối thiểu sàn", symbol, side, mult)
            return
        notional = qty * price
        risk = notional * (D(plan["sl"]) + 2 * (cfg.FEE_RATE + cfg.SLIPPAGE_RATE))
        margin = notional / cfg.LEVERAGE
        ok, why = self.portfolio.authorize(
            equity, sum(D(x["risk"]) for x in self.slots.values()), risk,
            sum(D(x["margin"]) for x in self.slots.values()), margin,
            same_side_count=same_side_count)
        if not ok:
            log.info("Bỏ %s %s: %s", symbol, side, why)
            return
        self.slots[key] = {"status": "opening", "strategy": owner.strategy_id, "cid": new_id("EN"),
                           "ms": now_ms(), "plan": plan, "risk": str(risk), "margin": str(margin),
                           "risk_mult": str(mult)}
        self.save()  # ghi ý định trước khi gọi sàn
        try:
            self.ex.market(symbol, side, qty, self.slots[key]["cid"])
        except Rejected as exc:
            self._drop(key)
            log.error("Sàn từ chối %s: %s", key, exc)
            return
        except Exception:
            log.exception("Chưa rõ kết quả mở %s; không gửi lại", key)
        self.manage()  # đặt SL/TP ngay

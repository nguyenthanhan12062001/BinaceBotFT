"""Hai sàn cùng giao diện: Binance (testnet/live) và Paper. Engine không phân biệt."""
from decimal import Decimal
from execution.hedge_mode import HedgeModeAdapter as H

PREFIX = "FVB7"
REJECT_CODES = {-1013, -1102, -1106, -1111, -1116, -2019, -2022, -4003, -4061, -4164}
D = lambda x: Decimal(str(x))

class Rejected(Exception):
    """Sàn chắc chắn không nhận lệnh."""

class BinanceExchange:
    def __init__(self, client, symbols, leverage):
        self.c, self.symbols, self.leverage = client, symbols, leverage

    def setup(self):
        if not self.c.futures_get_position_mode().get("dualSidePosition"):
            # Binance tự từ chối nếu còn vị thế hoặc lệnh mở.
            self.c.futures_change_position_mode(dualSidePosition="true")
        busy = {s for s, _ in self.positions()}
        for s in self.symbols:
            if s in busy:
                continue
            self.c.futures_change_leverage(symbol=s, leverage=self.leverage)
            try:
                self.c.futures_change_margin_type(symbol=s, marginType="ISOLATED")
            except Exception as exc:
                if getattr(exc, "code", None) != -4046:
                    raise

    def price(self, s):
        return D(self.c.futures_symbol_ticker(symbol=s)["price"])

    def balance(self):
        # Equity includes unrealized PnL; wallet balance alone can hide open losses.
        account = self.c.futures_account()
        value = account.get("totalMarginBalance")
        if value is None:
            raise RuntimeError("Binance response thiếu totalMarginBalance; từ chối dùng wallet balance thay thế")
        equity = D(value)
        if equity <= 0:
            raise RuntimeError(f"Equity không hợp lệ: {equity}")
        return equity

    def positions(self):
        out = {}
        for p in self.c.futures_position_information():
            qty = abs(D(p["positionAmt"]))
            if qty and p["symbol"] in self.symbols:
                out[(p["symbol"], p["positionSide"])] = (qty, D(p["entryPrice"]))
        return out

    def market(self, s, side, qty, cid, close=False):
        params = (H.reduce_params if close else H.entry_params)(s, side, qty, cid)
        try:
            self.c.futures_create_order(**params)
        except Exception as exc:
            if getattr(exc, "code", None) in REJECT_CODES:
                raise Rejected(str(exc)) from exc
            raise

    def order_status(self, s, cid):
        try:
            return self.c.futures_get_order(symbol=s, origClientOrderId=cid)["status"]
        except Exception as exc:
            if getattr(exc, "code", None) == -2013:
                return None
            raise

    def protections(self, s, side):
        return [{"id": o["algoId"], "type": o.get("orderType") or o.get("type"),
                 "trigger": D(o["triggerPrice"])}
                for o in self.c.futures_get_open_algo_orders(symbol=s)
                if o.get("positionSide") == side and str(o.get("clientAlgoId", "")).startswith(PREFIX)]

    def protect(self, s, side, kind, trigger, cid):
        close_side = "SELL" if side == "LONG" else "BUY"
        self.c.futures_create_algo_order(**H.protection_params(s, side, close_side, kind, trigger, cid))

    def cancel(self, s, order_id):
        self.c.futures_cancel_algo_order(symbol=s, algoId=order_id)

    def cancel_order(self, s, cid):
        self.c.futures_cancel_order(symbol=s, origClientOrderId=cid)

    def trade_result(self, s, side, since_ms):
        close_side = "SELL" if side == "LONG" else "BUY"
        rows = [t for t in self.c.futures_account_trades(symbol=s, startTime=since_ms - 5000)
                if t["positionSide"] == side]
        if not any(t["side"] == close_side for t in rows):
            return None
        net = D(0)
        for t in rows:
            fee = D(t["commission"])
            if t.get("commissionAsset") == "BNB":
                fee *= self.price("BNBUSDT")
            net += D(t["realizedPnl"]) - fee
        return net

class PaperExchange:
    """Khớp tại giá ticker lúc kiểm tra (có phí, trượt giá; chưa có funding)."""
    def __init__(self, price_fn, store, start_balance, fee, slip):
        self.price, self.fee, self.slip = price_fn, D(fee), D(slip)
        store.setdefault("balance", str(start_balance))
        for key in ("positions", "orders", "protections", "results"):
            store.setdefault(key, {})
        self.d = store

    def setup(self):
        pass

    def balance(self):
        # Paper equity = realized balance + unrealized PnL of all open positions.
        equity = D(self.d["balance"])
        for key, (qty, entry) in self.d["positions"].items():
            symbol, side = key.split(":")
            sign = D(1) if side == "LONG" else D(-1)
            equity += (D(self.price(symbol)) - D(entry)) * D(qty) * sign
        return equity

    def _fill(self, key, qty, price, close):
        s, side = key.split(":")
        sign = 1 if side == "LONG" else -1
        price = price * (1 + self.slip * sign * (-1 if close else 1))
        fee = qty * price * self.fee
        if close:
            entry = D(self.d["positions"][key][1])
            pnl = (price - entry) * qty * sign - fee
            self.d["results"][key] = str(D(self.d["results"][key]) + pnl)
            del self.d["positions"][key]
            self.d["balance"] = str(D(self.d["balance"]) + pnl)
        else:
            self.d["positions"][key] = [str(qty), str(price)]
            self.d["results"][key] = str(-fee)
            self.d["balance"] = str(D(self.d["balance"]) - fee)

    def positions(self):
        for key in list(self.d["positions"]):
            s, side = key.split(":")
            price, sign = self.price(s), 1 if side == "LONG" else -1
            for o in [o for o in self.d["protections"].values() if o["key"] == key]:
                diff = (price - D(o["trigger"])) * sign
                if (o["type"] == "STOP_MARKET" and diff <= 0) or (o["type"] != "STOP_MARKET" and diff >= 0):
                    self._fill(key, D(self.d["positions"][key][0]), price, True)
                    break
        return {tuple(k.split(":")): (D(q), D(e)) for k, (q, e) in self.d["positions"].items()}

    def market(self, s, side, qty, cid, close=False):
        key = f"{s}:{side}"
        if close != (key in self.d["positions"]):
            raise Rejected("trạng thái vị thế không khớp")
        self._fill(key, D(qty), self.price(s), close)
        self.d["orders"][cid] = "FILLED"

    def order_status(self, s, cid):
        return self.d["orders"].get(cid)

    def protections(self, s, side):
        return [{"id": i, "type": o["type"], "trigger": D(o["trigger"])}
                for i, o in self.d["protections"].items() if o["key"] == f"{s}:{side}"]

    def protect(self, s, side, kind, trigger, cid):
        self.d["protections"][cid] = {"key": f"{s}:{side}", "type": kind, "trigger": str(trigger)}

    def cancel(self, s, order_id):
        self.d["protections"].pop(order_id, None)

    def cancel_order(self, s, cid):
        if cid in self.d["orders"] and self.d["orders"][cid] in ("NEW", "PARTIALLY_FILLED"):
            self.d["orders"][cid] = "CANCELED"

    def trade_result(self, s, side, since_ms):
        v = self.d["results"].get(f"{s}:{side}")
        return None if v is None else D(v)

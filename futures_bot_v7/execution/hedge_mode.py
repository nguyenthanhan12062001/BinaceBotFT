"""Helpers tao tham so Binance USD-M Hedge Mode; chua tu gui lenh."""

class HedgeModeAdapter:
    @staticmethod
    def entry_params(symbol, side, quantity, client_order_id):
        if side not in ("LONG", "SHORT"): raise ValueError("side must be LONG or SHORT")
        return {"symbol": symbol, "side": "BUY" if side == "LONG" else "SELL",
                "type": "MARKET", "quantity": str(quantity),
                "positionSide": side, "newClientOrderId": client_order_id}

    @staticmethod
    def reduce_params(symbol, side, quantity, client_order_id):
        if side not in ("LONG", "SHORT"): raise ValueError("side must be LONG or SHORT")
        # Hedge mode close: opposite order side + positionSide. Do not send reduceOnly.
        return {"symbol": symbol, "side": "SELL" if side == "LONG" else "BUY",
                "type": "MARKET", "quantity": str(quantity),
                "positionSide": side, "newClientOrderId": client_order_id}

    @staticmethod
    def protection_params(symbol, side, close_side, order_type, trigger_price, client_algo_id):
        if side not in ("LONG", "SHORT"): raise ValueError("side must be LONG or SHORT")
        if order_type not in ("STOP_MARKET", "TAKE_PROFIT_MARKET"):
            raise ValueError("Unsupported protection type")
        expected = "SELL" if side == "LONG" else "BUY"
        if close_side != expected: raise ValueError("Protection close side mismatch")
        return {"algoType": "CONDITIONAL", "symbol": symbol, "side": close_side,
                "type": order_type, "triggerPrice": str(trigger_price),
                "closePosition": "true", "workingType": "MARK_PRICE",
                "positionSide": side, "clientAlgoId": client_algo_id}

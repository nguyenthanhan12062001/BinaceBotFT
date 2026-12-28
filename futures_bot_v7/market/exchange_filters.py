from decimal import Decimal

class ExchangeFilterCache:
    def __init__(self): self._filters = {}
    def load(self, exchange_info, symbols):
        by_symbol = {x["symbol"]: x for x in exchange_info.get("symbols", [])}
        for symbol in symbols:
            item = by_symbol.get(symbol)
            if item is None: raise RuntimeError(f"Symbol unavailable on exchange: {symbol}")
            fs = {x["filterType"]: x for x in item.get("filters", [])}
            lot = fs.get("MARKET_LOT_SIZE") or fs.get("LOT_SIZE")
            price = fs.get("PRICE_FILTER")
            if not lot or not price: raise RuntimeError(f"Missing filters for {symbol}")
            self._filters[symbol] = {
                "step": Decimal(lot["stepSize"]), "min_qty": Decimal(lot["minQty"]),
                "max_qty": Decimal(lot["maxQty"]), "tick": Decimal(price["tickSize"]),
                "min_notional": Decimal((fs.get("MIN_NOTIONAL") or {}).get("notional", "0")),
            }
        return dict(self._filters)
    def get(self, symbol): return self._filters[symbol]

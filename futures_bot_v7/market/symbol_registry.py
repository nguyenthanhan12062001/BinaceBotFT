from dataclasses import dataclass

@dataclass(frozen=True)
class SymbolConfig:
    symbol: str
    enabled: bool = True
    signal_interval: str = "1m"
    strategies: tuple = ("trend", "mean_reversion", "momentum")

class SymbolRegistry:
    def __init__(self, symbols):
        self._symbols = {}
        for item in symbols:
            cfg = item if isinstance(item, SymbolConfig) else SymbolConfig(str(item).upper())
            if cfg.symbol in self._symbols: raise ValueError(f"Duplicate symbol: {cfg.symbol}")
            self._symbols[cfg.symbol] = cfg
    def enabled(self): return tuple(x for x in self._symbols.values() if x.enabled)
    def get(self, symbol): return self._symbols[symbol]

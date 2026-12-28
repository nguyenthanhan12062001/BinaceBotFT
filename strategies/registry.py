from strategies.trend import TrendStrategy
from strategies.mean_reversion import MeanReversionStrategy
from strategies.momentum import MomentumStrategy

_FACTORIES = {x.strategy_id: x for x in (TrendStrategy, MeanReversionStrategy, MomentumStrategy)}

def build_strategies(names):
    unknown = set(names) - set(_FACTORIES)
    if unknown: raise ValueError(f"Unknown strategies: {sorted(unknown)}")
    return [_FACTORIES[name]() for name in names]

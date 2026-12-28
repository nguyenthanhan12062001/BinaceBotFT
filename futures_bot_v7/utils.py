"""V7 utility exports; state persistence is handled by core.StateManager."""
from decimal import Decimal
from core.state_manager import StateManager

def dec(value): return Decimal(str(value))
def fmt(value): return format(dec(value), "f")

def round_step(value, step, rounding):
    return (dec(value) / dec(step)).to_integral_value(rounding=rounding) * dec(step)

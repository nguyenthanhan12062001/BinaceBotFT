from dataclasses import dataclass
from decimal import Decimal
from typing import Literal

Side = Literal["LONG", "SHORT"]

@dataclass(frozen=True)
class PositionKey:
    symbol: str
    position_side: Side

@dataclass
class Allocation:
    allocation_id: str
    strategy_id: str
    symbol: str
    position_side: Side
    quantity: Decimal
    entry_price: Decimal
    risk_amount: Decimal
    margin_amount: Decimal

    def __post_init__(self):
        if self.position_side not in ("LONG", "SHORT"):
            raise ValueError("position_side phai la LONG hoac SHORT")
        if min(self.quantity, self.entry_price, self.risk_amount, self.margin_amount) < 0:
            raise ValueError("Gia tri allocation khong duoc am")

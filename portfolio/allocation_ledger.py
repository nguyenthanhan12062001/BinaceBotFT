"""So phan bo virtual theo strategy; khong nham voi vi the vat ly tren san."""
from collections import defaultdict
from decimal import Decimal
from threading import RLock
from portfolio.models import Allocation, PositionKey

class AllocationLedger:
    def __init__(self):
        self._items = {}
        self._lock = RLock()

    def add(self, allocation: Allocation):
        with self._lock:
            if allocation.allocation_id in self._items:
                raise ValueError("allocation_id da ton tai")
            self._items[allocation.allocation_id] = allocation

    def total_quantity(self, symbol, side):
        with self._lock:
            return sum((a.quantity for a in self._items.values()
                        if a.symbol == symbol and a.position_side == side), Decimal("0"))

    def total_risk(self):
        with self._lock:
            return sum((a.risk_amount for a in self._items.values()), Decimal("0"))

    def total_margin(self):
        with self._lock:
            return sum((a.margin_amount for a in self._items.values()), Decimal("0"))

    def allocations(self, symbol=None, side=None):
        with self._lock:
            return tuple(a for a in self._items.values()
                         if (symbol is None or a.symbol == symbol)
                         and (side is None or a.position_side == side))

    def reduce(self, allocation_id, quantity):
        quantity = Decimal(str(quantity))
        if quantity <= 0:
            raise ValueError("quantity phai lon hon 0")
        with self._lock:
            item = self._items[allocation_id]
            if quantity > item.quantity:
                raise ValueError("Khong the giam vuot allocation")
            ratio = (item.quantity - quantity) / item.quantity
            item.quantity -= quantity
            item.risk_amount *= ratio
            item.margin_amount *= ratio
            if item.quantity == 0:
                del self._items[allocation_id]
            return item

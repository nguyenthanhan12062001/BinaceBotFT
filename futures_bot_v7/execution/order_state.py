from enum import Enum

class OrderStatus(str, Enum):
    INTENT_CREATED = "INTENT_CREATED"
    SUBMITTING = "SUBMITTING"
    UNKNOWN = "UNKNOWN"
    RECONCILING = "RECONCILING"
    ACKNOWLEDGED = "ACKNOWLEDGED"
    PARTIALLY_FILLED = "PARTIALLY_FILLED"
    FILLED = "FILLED"
    CANCELED = "CANCELED"
    REJECTED = "REJECTED"

_ALLOWED = {
    OrderStatus.INTENT_CREATED: {OrderStatus.SUBMITTING},
    OrderStatus.SUBMITTING: {OrderStatus.ACKNOWLEDGED, OrderStatus.UNKNOWN, OrderStatus.REJECTED},
    OrderStatus.UNKNOWN: {OrderStatus.RECONCILING},
    OrderStatus.RECONCILING: {OrderStatus.ACKNOWLEDGED, OrderStatus.PARTIALLY_FILLED,
                               OrderStatus.FILLED, OrderStatus.CANCELED, OrderStatus.REJECTED,
                               OrderStatus.UNKNOWN},
    OrderStatus.ACKNOWLEDGED: {OrderStatus.PARTIALLY_FILLED, OrderStatus.FILLED, OrderStatus.CANCELED},
    OrderStatus.PARTIALLY_FILLED: {OrderStatus.PARTIALLY_FILLED, OrderStatus.FILLED, OrderStatus.CANCELED},
    OrderStatus.FILLED: set(), OrderStatus.CANCELED: set(), OrderStatus.REJECTED: set(),
}

def transition(current, target):
    current, target = OrderStatus(current), OrderStatus(target)
    if target not in _ALLOWED[current]: raise ValueError(f"Illegal order transition: {current} -> {target}")
    return target

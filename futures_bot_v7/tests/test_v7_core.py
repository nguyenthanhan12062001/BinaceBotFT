import unittest
from decimal import Decimal
from datetime import datetime, timezone
from portfolio.models import Allocation
from portfolio.allocation_ledger import AllocationLedger
from portfolio.signal_arbiter import SignalArbiter
from risk_v7.portfolio_risk import PortfolioRiskManager
from risk_v7.cooldown import AdaptiveCooldown
from execution.hedge_mode import HedgeModeAdapter
from execution.order_state import OrderStatus, transition
from core.state_manager import StateManager
from market.symbol_registry import SymbolRegistry
from strategies.registry import build_strategies

class V7Tests(unittest.TestCase):
    def test_custom_risk_is_fail_closed(self):
        ok, reason = PortfolioRiskManager(None, None).authorize(1000, 0, 1, 0, 1)
        self.assertFalse(ok); self.assertIn("not_configured", reason)
    def test_risk_limits(self):
        r = PortfolioRiskManager(Decimal("0.002"), Decimal("0.10"))
        self.assertTrue(r.authorize(1000, 1, 1, 20, 20)[0])
        self.assertFalse(r.authorize(1000, 1, 2, 20, 20)[0])
        self.assertFalse(r.authorize(1000, 1, 1, 90, 20)[0])
    def test_allocation_ledger_separates_hedge_sides(self):
        l = AllocationLedger()
        l.add(Allocation("a", "trend", "BTCUSDT", "LONG", Decimal(".01"), Decimal("100"), Decimal("1"), Decimal("5")))
        l.add(Allocation("b", "momentum", "BTCUSDT", "SHORT", Decimal(".02"), Decimal("100"), Decimal("2"), Decimal("5")))
        self.assertEqual(l.total_quantity("BTCUSDT", "LONG"), Decimal(".01"))
        self.assertEqual(l.total_quantity("BTCUSDT", "SHORT"), Decimal(".02"))
    def test_allocation_reduce_proportional(self):
        l = AllocationLedger(); l.add(Allocation("a", "trend", "ETHUSDT", "LONG", Decimal("2"), Decimal("100"), Decimal("4"), Decimal("10")))
        l.reduce("a", 1)
        self.assertEqual(l.total_risk(), Decimal("2")); self.assertEqual(l.total_margin(), Decimal("5"))
    def test_signal_tie_rejected(self):
        self.assertIsNone(SignalArbiter().resolve({"a":"LONG", "b":"SHORT"}))
    def test_signal_majority(self):
        self.assertEqual(SignalArbiter().resolve({"a":"LONG", "b":"LONG", "c":"SHORT"}), "LONG")
    def test_cooldown_baseline(self):
        c = AdaptiveCooldown()
        self.assertEqual(c.duration(0), 20); self.assertEqual(c.duration(3), 20); self.assertEqual(c.duration(4), 40)
    def test_cooldown_cap(self):
        self.assertEqual(AdaptiveCooldown().duration(99), 240)
    def test_hedge_entry_params(self):
        p = HedgeModeAdapter.entry_params("BTCUSDT", "LONG", "0.01", "x")
        self.assertEqual(p["positionSide"], "LONG"); self.assertEqual(p["side"], "BUY")
    def test_hedge_close_no_reduce_only(self):
        p = HedgeModeAdapter.reduce_params("BTCUSDT", "SHORT", "0.01", "x")
        self.assertEqual(p["positionSide"], "SHORT"); self.assertEqual(p["side"], "BUY")
        self.assertNotIn("reduceOnly", p)
    def test_protection_side(self):
        p = HedgeModeAdapter.protection_params("ETHUSDT", "LONG", "SELL", "STOP_MARKET", "90", "x")
        self.assertEqual(p["positionSide"], "LONG"); self.assertEqual(p["closePosition"], "true")
    def test_order_state_transition(self):
        self.assertEqual(transition(OrderStatus.SUBMITTING, OrderStatus.UNKNOWN), OrderStatus.UNKNOWN)
        with self.assertRaises(ValueError): transition(OrderStatus.FILLED, OrderStatus.SUBMITTING)
    def test_state_atomic_roundtrip(self):
        import tempfile, os
        with tempfile.TemporaryDirectory() as d:
            p=os.path.join(d,"state.json"); m=StateManager(p); m.save({"schema_version":1,"x":2})
            self.assertEqual(m.load()["x"],2)
    def test_symbol_registry(self):
        r=SymbolRegistry(["BTCUSDT","ETHUSDT"])
        self.assertEqual([x.symbol for x in r.enabled()], ["BTCUSDT","ETHUSDT"])
        with self.assertRaises(ValueError): SymbolRegistry(["BTCUSDT","BTCUSDT"])
    def test_strategy_registry(self):
        self.assertEqual([s.strategy_id for s in build_strategies(["trend","mean_reversion","momentum"])], ["trend","mean_reversion","momentum"])
        with self.assertRaises(ValueError): build_strategies(["missing"])

if __name__ == "__main__": unittest.main()

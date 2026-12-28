import unittest
from decimal import Decimal as D
from unittest import mock
import config as cfg
from runtime.engine import Engine
from runtime.exchange import PaperExchange, BinanceExchange, Rejected

F = {s: {"step": D("0.001"), "min_qty": D("0.001"), "max_qty": D("1000"), "tick": D("0.1"),
         "min_notional": D("5")} for s in ("BTCUSDT", "ETHUSDT")}

class Strat:
    def __init__(self, name, side): self.strategy_id, self.side = name, side
    def generate_signal(self, *a): return self.side
    def exit_plan(self, frame): return {"sl": "0.005", "tp": "0.01", "be": False}

class EngineTests(unittest.TestCase):
    def setUp(self):
        for name, value in (("MAX_OPEN_RISK_PCT", D("0.01")), ("MAX_PORTFOLIO_MARGIN_PCT", D("0.5"))):
            p = mock.patch.object(cfg, name, value); p.start(); self.addCleanup(p.stop)
        self.px = {"BTCUSDT": D("90000"), "ETHUSDT": D("3000")}
        self.state = {}
        self.strat = Strat("a", "LONG")
        self.ex = PaperExchange(lambda s: self.px[s], {}, D("2000"), "0.0005", "0.0001")
        self.e = Engine(self.ex, F, [self.strat], self.state, lambda: None)

    def test_open_protect_take_profit(self):
        self.e.on_candle("BTCUSDT", None, None)
        self.e.on_candle("ETHUSDT", None, None)
        self.assertEqual(len(self.e.slots), 2)
        self.assertEqual(len(self.ex.protections("BTCUSDT", "LONG")), 2)
        self.px["BTCUSDT"] = D("92000"); self.e.manage()
        self.assertEqual(list(self.e.slots), ["ETHUSDT:LONG"])
        self.assertEqual(self.ex.protections("BTCUSDT", "LONG"), [])
        self.assertGreater(self.ex.balance(), D("2000"))

    def test_breakeven_then_stop(self):
        self.e.on_candle("BTCUSDT", None, None)
        self.px["BTCUSDT"] = D("90600"); self.e.manage()
        self.assertTrue(self.e.slots["BTCUSDT:LONG"]["plan"]["be"])
        self.px["BTCUSDT"] = D("90000"); self.e.manage()
        self.assertEqual(self.e.slots, {})

    def test_protection_failure_closes_and_halts(self):
        with mock.patch.object(self.ex, "protect", side_effect=RuntimeError("x")):
            self.e.on_candle("BTCUSDT", None, None)
        self.e.manage()
        self.assertIn("SL/TP", self.state["halt"])
        self.assertEqual(self.ex.positions(), {})

    def test_unknown_outcome_is_not_resubmitted(self):
        with mock.patch.object(self.ex, "market", side_effect=TimeoutError) as m:
            self.e.on_candle("BTCUSDT", None, None)
            self.e.on_candle("BTCUSDT", None, None)
        self.assertEqual(m.call_count, 1)
        self.e.slots["BTCUSDT:LONG"]["ms"] = 0; self.e.manage()
        self.assertIn("không tìm thấy", self.state["halt"])

    def test_rejected_order_frees_slot(self):
        with mock.patch.object(self.ex, "market", side_effect=Rejected("margin")):
            self.e.on_candle("BTCUSDT", None, None)
        self.assertEqual(self.e.slots, {})

    def test_foreign_position_halts(self):
        self.ex.market("BTCUSDT", "SHORT", D("0.001"), "manual")
        self.e.manage()
        self.assertIn("vị thế lạ", self.state["halt"])

    def test_conflict_and_missing_limits_block(self):
        self.e.strategies = [self.strat, Strat("b", "SHORT")]
        self.e.on_candle("BTCUSDT", None, None)
        self.assertEqual(self.e.slots, {})
        self.e.strategies = [self.strat]
        self.e.portfolio.max_open_risk_pct = None
        self.e.on_candle("BTCUSDT", None, None)
        self.assertEqual(self.e.slots, {})


    def test_paper_equity_includes_unrealized_loss(self):
        self.e.on_candle("BTCUSDT", None, None)
        entry_equity = self.ex.balance()
        self.px["BTCUSDT"] = D("89000")
        self.assertLess(self.ex.balance(), entry_equity)
        self.assertLess(self.ex.balance(), D("2000"))

    def test_binance_balance_uses_margin_equity(self):
        c = mock.Mock()
        c.futures_account.return_value = {
            "totalWalletBalance": "2000", "totalMarginBalance": "1975"
        }
        ex = BinanceExchange(c, ("BTCUSDT",), 2)
        self.assertEqual(ex.balance(), D("1975"))

    def test_binance_balance_fails_closed_without_equity_field(self):
        c = mock.Mock()
        c.futures_account.return_value = {"totalWalletBalance": "2000"}
        ex = BinanceExchange(c, ("BTCUSDT",), 2)
        with self.assertRaises(RuntimeError):
            ex.balance()

    def test_management_exception_halts_new_entries(self):
        self.e.on_candle("BTCUSDT", None, None)
        with mock.patch.object(self.ex, "protections", side_effect=RuntimeError("api")):
            self.e.manage()
        self.assertIn("lỗi quản lý vị thế", self.state.get("halt", ""))

    def test_failed_protection_replacement_keeps_existing_protection(self):
        self.e.on_candle("BTCUSDT", None, None)
        before = self.ex.protections("BTCUSDT", "LONG")
        self.e.slots["BTCUSDT:LONG"]["plan"]["be"] = True
        with mock.patch.object(self.ex, "protect", side_effect=RuntimeError("api")):
            self.e.manage()
        after = self.ex.protections("BTCUSDT", "LONG")
        self.assertEqual(len(before), 2)
        self.assertEqual(len(after), 2)
        self.assertIn("SL/TP lỗi", self.state.get("halt", ""))

    def test_binance_adapter_params(self):
        c = mock.Mock()
        ex = BinanceExchange(c, ("BTCUSDT",), 2)
        ex.market("BTCUSDT", "SHORT", D("0.01"), "id", close=True)
        kw = c.futures_create_order.call_args.kwargs
        self.assertEqual((kw["side"], kw["positionSide"]), ("BUY", "SHORT"))
        self.assertNotIn("reduceOnly", kw)
        err = Exception("no"); err.code = -2019
        c.futures_create_order.side_effect = err
        with self.assertRaises(Rejected):
            ex.market("BTCUSDT", "LONG", D("0.01"), "id2")

if __name__ == "__main__": unittest.main()

"""Kiểm thử các hàm thuần: chiến lược, khớp SL/TP, rủi ro, thống kê.
Không cần kết nối Binance.

Chạy: python -m unittest test_core -v
"""

import os
import tempfile
import time
import unittest
from decimal import Decimal
from unittest import mock

import pandas as pd

from analytics import trade_analytics
from config_v6_compat import MAX_CONSECUTIVE_LOSSES
from risk_v6_compat import RiskManager
from live_broker_v6_compat import _matches
from strategy_v6_compat import calc_qty, get_signal, protection_levels, resolve_exit, exit_plan, reached_breakeven, worth_trading

D = Decimal
FILTERS = {
    "step": "0.001", "min_qty": "0.001", "max_qty": "1000",
    "tick": "0.1", "min_notional": "5",
}


def signal_frame(prev_fast, prev_slow, cur_fast, cur_slow, rsi):
    return pd.DataFrame({
        "fast": [prev_fast, cur_fast],
        "slow": [prev_slow, cur_slow],
        "rsi": [50.0, rsi],
    })


class StrategyTests(unittest.TestCase):
    def test_long_signal(self):
        self.assertEqual(get_signal(signal_frame(9, 10, 11, 10, 60)), "LONG")

    def test_short_signal(self):
        self.assertEqual(get_signal(signal_frame(11, 10, 9, 10, 40)), "SHORT")

    def test_adx_blocks_sideways_market(self):
        frame = signal_frame(9, 10, 11, 10, 60)
        frame["adx"] = [12.0, 12.0]
        frame["plus_di"] = [25.0, 25.0]
        frame["minus_di"] = [10.0, 10.0]
        self.assertIsNone(get_signal(frame))

    def test_directional_index_must_confirm_long(self):
        frame = signal_frame(9, 10, 11, 10, 60)
        frame["adx"] = [22.0, 22.0]
        frame["plus_di"] = [10.0, 10.0]
        frame["minus_di"] = [25.0, 25.0]
        self.assertIsNone(get_signal(frame))

    def test_rsi_filter_blocks_signal(self):
        self.assertIsNone(get_signal(signal_frame(9, 10, 11, 10, 80)))

    def test_nan_blocks_signal(self):
        self.assertIsNone(get_signal(signal_frame(9, 10, 11, 10, float("nan"))))

    def test_trend_filter_blocks_long_against_downtrend(self):
        trend = pd.DataFrame({"close": [99.0], "trend_ema": [100.0]})
        self.assertIsNone(get_signal(signal_frame(9, 10, 11, 10, 60), trend))

    def test_protection_levels_long(self):
        stop, target = protection_levels("LONG", "100", "0.1")
        self.assertEqual((stop, target), (D("99.7"), D("100.7")))

    def test_protection_levels_short(self):
        stop, target = protection_levels("SHORT", "100", "0.1")
        self.assertEqual((stop, target), (D("100.3"), D("99.3")))

    def test_qty_ok(self):
        self.assertEqual(calc_qty("10000", FILTERS), D("0.02"))

    def test_qty_too_small_is_rejected(self):
        with self.assertRaises(ValueError):
            calc_qty("250000", FILTERS)

    def test_equity_caps_margin(self):
        # Equity 100 USDT -> margin cap 5 USDT, leverage 2 -> notional 10 USDT.
        self.assertEqual(calc_qty("10000", FILTERS, D("100")), D("0.001"))

    def test_realistic_btc_minimum_quantity_at_100k(self):
        # Equity 1,000 -> margin 50 (5% cap), notional 100 -> 0.001 BTC.
        self.assertEqual(calc_qty("100000", FILTERS, D("1000")), D("0.001"))

    def test_small_equity_cannot_bypass_exchange_min_qty(self):
        with self.assertRaises(ValueError):
            calc_qty("100000", FILTERS, D("400"))


    def test_rejects_exchange_minimum_when_it_exceeds_risk_budget(self):
        f = dict(FILTERS, min_notional="100")
        with self.assertRaisesRegex(ValueError, "vượt ngân sách rủi ro"):
            calc_qty("90000", f, D("1000"))


    def test_atr_plan_and_breakeven(self):
        plan = exit_plan(0.001, sl_atr=3, rr=2)
        self.assertEqual(protection_levels("LONG", "100000", "0.1", plan), (D("99700"), D("100960")))
        self.assertTrue(reached_breakeven("SHORT", 100000, 99700, plan))
        plan["be"] = True
        self.assertGreater(protection_levels("LONG", "100000", "0.1", plan)[0], D("100000"))
        self.assertLess(protection_levels("SHORT", "100000", "0.1", plan)[0], D("100000"))

    def test_risk_sizing_shrinks_wide_stop(self):
        self.assertLess(calc_qty("10000", FILTERS, D("1000"), "0.012"),
                        calc_qty("10000", FILTERS, D("1000")))


    def test_cost_filter(self):
        self.assertFalse(worth_trading({"sl": "0.002"}, 0.4))
        self.assertTrue(worth_trading({"sl": "0.004"}, 0.4))
        self.assertFalse(worth_trading(None))


class ExitTests(unittest.TestCase):
    def test_long_stop(self):
        self.assertEqual(
            resolve_exit("LONG", D("100"), D("101"), D("97"), D("98"), D("104")),
            ("stop_loss", D("98")),
        )

    def test_long_gap_below_stop_fills_at_open(self):
        self.assertEqual(
            resolve_exit("LONG", D("97"), D("97.5"), D("96"), D("98"), D("104")),
            ("stop_loss", D("97")),
        )

    def test_long_take_profit(self):
        self.assertEqual(
            resolve_exit("LONG", D("100"), D("105"), D("99"), D("98"), D("104")),
            ("take_profit", D("104")),
        )

    def test_both_levels_hit_in_one_candle_stop_first(self):
        self.assertEqual(
            resolve_exit("LONG", D("100"), D("105"), D("97"), D("98"), D("104")),
            ("stop_loss", D("98")),
        )

    def test_no_hit(self):
        self.assertIsNone(
            resolve_exit("LONG", D("100"), D("101"), D("99"), D("98"), D("104"))
        )

    def test_short_stop(self):
        self.assertEqual(
            resolve_exit("SHORT", D("100"), D("103"), D("99"), D("102"), D("96")),
            ("stop_loss", D("102")),
        )

    def test_short_take_profit(self):
        self.assertEqual(
            resolve_exit("SHORT", D("100"), D("101"), D("95"), D("102"), D("96")),
            ("take_profit", D("96")),
        )


class RiskTests(unittest.TestCase):
    def setUp(self):
        patcher = mock.patch("risk_v6_compat.save_state")
        patcher.start()
        self.addCleanup(patcher.stop)
        self.state = {}
        self.risk = RiskManager(self.state)

    def test_cooldown_after_consecutive_losses(self):
        for _ in range(MAX_CONSECUTIVE_LOSSES):
            self.risk.record_result(D("-1"))
        allowed, _ = self.risk.check_open(D("1000"), D("1000"))
        self.assertFalse(allowed)

    def test_trading_resumes_after_cooldown(self):
        for _ in range(MAX_CONSECUTIVE_LOSSES):
            self.risk.record_result(D("-1"))
        self.state["cooldown_until"] = time.time() - 1
        allowed, _ = self.risk.check_open(D("1000"), D("1000"))
        self.assertTrue(allowed)
        self.assertEqual(self.state["consecutive_losses"], 0)

    def test_daily_loss_limit(self):
        allowed, _ = self.risk.check_open(D("960"), D("1000"))
        self.assertFalse(allowed)

    def test_drawdown_limit(self):
        self.state["equity_peak"] = "1000"
        allowed, _ = self.risk.check_open(D("850"), D("850"))
        self.assertFalse(allowed)

    def test_win_resets_streak(self):
        self.risk.record_result(D("-1"))
        self.risk.record_result(D("2"))
        self.assertEqual(self.state["consecutive_losses"], 0)



class LiveSafetyTests(unittest.TestCase):
    def test_algo_protective_order_requires_mark_price_and_new_status(self):
        order = {"orderType": "STOP_MARKET", "triggerPrice": "99.7", "side": "SELL",
                 "closePosition": True, "workingType": "CONTRACT_PRICE",
                 "positionSide": "BOTH", "algoStatus": "NEW"}
        self.assertFalse(_matches(order, "STOP_MARKET", D("99.7"), "SELL"))
        order["workingType"] = "MARK_PRICE"
        self.assertTrue(_matches(order, "STOP_MARKET", D("99.7"), "SELL"))
        order["algoStatus"] = "CANCELED"
        self.assertFalse(_matches(order, "STOP_MARKET", D("99.7"), "SELL"))


class AnalyticsTests(unittest.TestCase):
    def test_metrics(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "trades.csv")
            with open(path, "w", encoding="utf-8", newline="") as handle:
                handle.write("net_pnl\n5\n-2\n3\n-1\n")
            stats = trade_analytics(path)

        self.assertEqual(stats["trades"], 4)
        self.assertAlmostEqual(stats["win_rate"], 50.0)
        self.assertAlmostEqual(stats["profit_factor"], 8 / 3)
        self.assertAlmostEqual(stats["max_drawdown"], 2.0)

    def test_missing_file_returns_zeros(self):
        stats = trade_analytics("does_not_exist.csv")
        self.assertEqual(stats["trades"], 0)


if __name__ == "__main__":
    unittest.main()

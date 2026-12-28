"""Thống kê giao dịch đọc từ file nhật ký CSV của từng chế độ."""

import csv
import math
import os


def trade_analytics(path):
    empty = {"trades": 0, "win_rate": 0.0, "profit_factor": 0.0, "max_drawdown": 0.0}
    if not os.path.exists(path):
        return empty

    nets = []
    with open(path, "r", encoding="utf-8") as handle:
        for row in csv.DictReader(handle):
            try:
                nets.append(float(row["net_pnl"]))
            except (KeyError, TypeError, ValueError):
                continue
    if not nets:
        return empty

    wins = [x for x in nets if x > 0]
    gross_profit = sum(wins)
    gross_loss = -sum(x for x in nets if x < 0)
    if gross_loss > 0:
        profit_factor = gross_profit / gross_loss
    else:
        profit_factor = math.inf if gross_profit > 0 else 0.0

    equity = peak = max_drawdown = 0.0
    for x in nets:
        equity += x
        peak = max(peak, equity)
        max_drawdown = max(max_drawdown, peak - equity)

    return {
        "trades": len(nets),
        "win_rate": len(wins) / len(nets) * 100,
        "profit_factor": profit_factor,
        "max_drawdown": max_drawdown,
    }

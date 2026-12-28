"""Compact ANSI terminal dashboard optimized for Termux (no extra dependencies)."""
from decimal import Decimal
import os
import shutil
import sys
import time
from datetime import datetime, timezone

RESET = "\033[0m"
BOLD = "\033[1m"
GREEN = "\033[32m"
RED = "\033[31m"
YELLOW = "\033[33m"
CYAN = "\033[36m"
DIM = "\033[2m"

D = lambda x: Decimal(str(x))


def _use_color():
    return sys.stdout.isatty() and os.getenv("NO_COLOR", "") == ""


def _c(text, code, color):
    return f"{code}{text}{RESET}" if color else text


def render_dashboard(cfg, equity, state, slots, color=None):
    """Return a compact, Termux-friendly status screen as a string."""
    if color is None:
        color = _use_color()
    width = max(36, min(60, shutil.get_terminal_size((48, 24)).columns))
    sep = "-" * width
    now_str = datetime.now(timezone.utc).strftime("%H:%M:%S UTC")

    halt = state.get("halt")
    cooldown_left = max(0, int(state.get("cooldown_until", 0) - time.time()))
    if halt:
        status = _c(f"HALT: {halt[:24]}", BOLD + RED, color)
    elif cooldown_left > 0:
        status = _c(f"COOLDOWN ({cooldown_left // 60}m{cooldown_left % 60:02d}s)", BOLD + YELLOW, color)
    else:
        status = _c("RUNNING", BOLD + GREEN, color)

    eq = D(equity)
    day_start = D(state.get("day_start", equity))
    peak = D(state.get("peak", equity))
    day_pnl_pct = ((eq - day_start) / day_start * 100) if day_start > 0 else D(0)
    dd_pct = ((peak - eq) / peak * 100) if peak > 0 else D(0)

    pnl_color = GREEN if day_pnl_pct >= 0 else RED
    dd_color = GREEN if dd_pct < 2 else (YELLOW if dd_pct < 4 else RED)

    lines = [
        _c(f"FUTURES BOT V{cfg.VERSION} | {cfg.MODE.upper()}", BOLD + CYAN, color),
        f"{cfg.SIGNAL_INTERVAL}->{cfg.TREND_INTERVAL} | {','.join(cfg.STRATEGIES)} | {now_str}",
        sep,
        f"Status : {status}",
        f"Equity : {_c(f'{eq:.2f}', BOLD, color)} USDT",
        f"DayPnL : {_c(f'{day_pnl_pct:+.2f}%', pnl_color, color)}  DD: {_c(f'{dd_pct:.2f}%', dd_color, color)}",
        f"Trades : {state.get('trades_today', 0)}/{cfg.MAX_DAILY_TRADES}  Losses: {state.get('losses', 0)}",
        sep,
        _c(f"Positions ({len(slots)})", BOLD, color),
    ]

    if not slots:
        lines.append(_c("  (none)", DIM, color))
    else:
        for key, s in slots.items():
            sym, side = key.split(":")
            side_txt = _c(side, GREEN if side == "LONG" else RED, color)
            be_txt = _c(" BE", CYAN, color) if s.get("plan", {}).get("be") else ""
            lines.append(f"  {sym} {side_txt} [{s.get('strategy', '?')}]{be_txt}")
            lines.append(
                f"    {s.get('status', '?')} qty={s.get('qty', '-')} "
                f"ent={s.get('entry', '-')} mult={s.get('risk_mult', '1.0')}"
            )

    lines.append(sep)
    return "\n".join(lines)


def show_dashboard(cfg, equity, state, slots):
    clear = "\033[2J\033[H" if sys.stdout.isatty() else ""
    sys.stdout.write(clear + render_dashboard(cfg, equity, state, slots) + "\n")
    sys.stdout.flush()

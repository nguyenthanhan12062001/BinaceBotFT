"""Tiện ích dùng chung: số thập phân, thời gian, lưu trạng thái, nhật ký giao dịch."""

import csv
import json
import logging
import os
import time
import uuid
from datetime import datetime, timezone
from decimal import Decimal

from config_v6_compat import CLIENT_ID_PREFIX, LOG_FILE, STATE_FILE, TRADES_FILE

log = logging.getLogger("futures_bot")

TRADE_FIELDS = [
    "time_utc", "mode", "side", "qty", "entry", "exit", "gross_pnl",
    "fees", "funding", "net_pnl", "reason", "source",
]


def setup_logging():
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s | %(levelname)s | %(message)s",
        handlers=[
            logging.StreamHandler(),
            logging.FileHandler(LOG_FILE, encoding="utf-8"),
        ],
    )


# ---------- Số thập phân ----------

def dec(value):
    return Decimal(str(value))


def fmt(value):
    return format(dec(value), "f")


def round_step(value, step, rounding):
    value, step = dec(value), dec(step)
    return (value / step).to_integral_value(rounding=rounding) * step


# ---------- Thời gian ----------

def now_ms():
    return int(time.time() * 1000)


def current_minute_ms():
    return now_ms() // 60_000 * 60_000


def utc_day_key():
    return datetime.now(timezone.utc).strftime("%Y-%m-%d")


def utc_day_start_ms():
    midnight = datetime.now(timezone.utc).replace(
        hour=0, minute=0, second=0, microsecond=0
    )
    return int(midnight.timestamp() * 1000)


def utc_now_iso():
    return datetime.now(timezone.utc).isoformat()


# ---------- Mã lệnh ----------

def make_client_id(tag):
    return f"{CLIENT_ID_PREFIX}-{tag}-{uuid.uuid4().hex[:12]}"


# ---------- Trạng thái và nhật ký ----------

def load_state():
    if not os.path.exists(STATE_FILE):
        return {}
    try:
        with open(STATE_FILE, "r", encoding="utf-8") as handle:
            data = json.load(handle)
    except Exception as exc:
        raise RuntimeError(
            f"State file {STATE_FILE} bị lỗi. Không tự ghi đè; hãy sao lưu và kiểm tra."
        ) from exc
    if not isinstance(data, dict):
        raise RuntimeError(f"State file {STATE_FILE} không đúng định dạng.")
    return data


def save_state(state):
    """Ghi tạm rồi thay thế, tránh file hỏng nếu bot bị tắt giữa chừng."""
    temp = f"{STATE_FILE}.tmp"
    with open(temp, "w", encoding="utf-8") as handle:
        json.dump(state, handle, ensure_ascii=False, indent=2)
        handle.flush()
        os.fsync(handle.fileno())
    os.replace(temp, STATE_FILE)


def append_trade(row):
    new_file = not os.path.exists(TRADES_FILE)
    with open(TRADES_FILE, "a", newline="", encoding="utf-8") as handle:
        writer = csv.DictWriter(handle, fieldnames=TRADE_FIELDS)
        if new_file:
            writer.writeheader()
        writer.writerow(row)

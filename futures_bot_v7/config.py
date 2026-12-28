"""Cau hinh Futures Bot V7. Gia tri rui ro danh muc phai duoc nguoi van hanh cau hinh."""
import os
from decimal import Decimal

def _load_dotenv(path=".env"):
    if not os.path.exists(path):
        return
    with open(path, encoding="utf-8") as f:
        for raw in f:
            line = raw.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            k = k.strip()
            v = v.strip().strip('"').strip("'")
            if k:
                os.environ.setdefault(k, v)

_load_dotenv()

VERSION = "7.1.2"
MODE = os.getenv("BOT_MODE", "paper").lower()
VALID_MODES = ("paper", "testnet", "live")
SYMBOLS = tuple(x.strip().upper() for x in os.getenv("BOT_SYMBOLS", "BTCUSDT,ETHUSDT").split(",") if x.strip())
if not SYMBOLS or len(set(SYMBOLS)) != len(SYMBOLS):
    raise ValueError("BOT_SYMBOLS phai co it nhat mot symbol va khong trung lap")

API_KEY = os.getenv("BINANCE_API_KEY", "")
API_SECRET = os.getenv("BINANCE_API_SECRET", "")
CONFIRM_LIVE = os.getenv("CONFIRM_LIVE", "")
POSITION_MODE = "HEDGE"
LEVERAGE = int(os.getenv("LEVERAGE", "2"))
MARGIN_TYPE = "ISOLATED"
SIGNAL_INTERVAL = os.getenv("SIGNAL_INTERVAL", "1m")
INTERVAL_PROFILES = {
    "1m": {
        "trend_interval": "5m",
        "sl_atr": 2.5,
        "rr": 1.4,
        "min_adx": 20.0,
        "mr_max_adx": 22.0,
        "volume_mult": 1.5,
        "max_cost_r": 0.35,
        "loop_seconds": 5.0,
        "cooldown_minutes": 25,
        "max_daily_trades": 16,
        "recommended_strategies": ("trend", "momentum"),
    },
    "5m": {
        "trend_interval": "30m",
        "sl_atr": 2.5,
        "rr": 1.6,
        "min_adx": 18.0,
        "mr_max_adx": 25.0,
        "volume_mult": 1.3,
        "max_cost_r": 0.30,
        "loop_seconds": 15.0,
        "cooldown_minutes": 20,
        "max_daily_trades": 12,
        "recommended_strategies": ("trend", "momentum"),
    },
    "15m": {
        "trend_interval": "1h",
        "sl_atr": 2.8,
        "rr": 1.8,
        "min_adx": 16.0,
        "mr_max_adx": 26.0,
        "volume_mult": 1.2,
        "max_cost_r": 0.25,
        "loop_seconds": 30.0,
        "cooldown_minutes": 30,
        "max_daily_trades": 8,
        "recommended_strategies": ("trend", "momentum", "mean_reversion"),
    },
}
ACTIVE_PROFILE = INTERVAL_PROFILES.get(SIGNAL_INTERVAL)
if ACTIVE_PROFILE is None:
    raise ValueError("SIGNAL_INTERVAL chi ho tro 1m, 5m, 15m")
TREND_INTERVAL = ACTIVE_PROFILE["trend_interval"]

# Custom: de trong = fail-closed, khong cap phep entry moi.
def _optional_pct(name):
    raw = os.getenv(name, "").strip()
    if not raw:
        return None
    value = Decimal(raw)
    if value <= 0 or value > 1:
        raise ValueError(f"{name} phai nam trong (0, 1]")
    return value

MAX_OPEN_RISK_PCT = _optional_pct("MAX_OPEN_RISK_PCT")
MAX_PORTFOLIO_MARGIN_PCT = _optional_pct("MAX_PORTFOLIO_MARGIN_PCT")
RISK_PER_TRADE = Decimal(os.getenv("RISK_PER_TRADE", "0.001"))
MAX_DAILY_LOSS_PCT = Decimal(os.getenv("MAX_DAILY_LOSS_PCT", "0.01"))
MAX_DRAWDOWN_PCT = Decimal(os.getenv("MAX_DRAWDOWN_PCT", "0.06"))
MAX_DAILY_TRADES = int(os.getenv("MAX_DAILY_TRADES", str(ACTIVE_PROFILE["max_daily_trades"])))
MAX_CONSECUTIVE_LOSSES = int(os.getenv("MAX_CONSECUTIVE_LOSSES", "3"))
COOLDOWN_MINUTES = int(os.getenv("COOLDOWN_MINUTES", str(ACTIVE_PROFILE["cooldown_minutes"])))
MAX_COOLDOWN_MINUTES = int(os.getenv("MAX_COOLDOWN_MINUTES", "240"))

PAPER_BALANCE = Decimal(os.getenv("PAPER_BALANCE", "1000"))
FEE_RATE = Decimal(os.getenv("FEE_RATE", "0.0005"))
SLIPPAGE_RATE = Decimal(os.getenv("SLIPPAGE_RATE", "0.0001"))
LOOP_SECONDS = float(os.getenv("LOOP_SECONDS", str(ACTIVE_PROFILE["loop_seconds"])))
CLIENT_ID_PREFIX = "FVB7"
STATE_FILE = f"state_v7_{MODE}.json"
TRADES_FILE = f"trades_v7_{MODE}.csv"
LOG_FILE = f"bot_v7_{MODE}.log"
_default_strats = ",".join(ACTIVE_PROFILE["recommended_strategies"])
STRATEGIES = tuple(x.strip().lower() for x in os.getenv("BOT_STRATEGIES", _default_strats).split(",") if x.strip())
SUPPORTED_STRATEGIES = ("trend", "mean_reversion", "momentum")
if set(STRATEGIES) - set(SUPPORTED_STRATEGIES):
    raise ValueError(f"Strategy khong ho tro: {sorted(set(STRATEGIES)-set(SUPPORTED_STRATEGIES))}")
BREAKEVEN = os.getenv("BREAKEVEN", "1") == "1"

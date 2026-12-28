"""Cấu hình V6.3: regime-aware scalping, mặc định PAPER."""
import os
from decimal import Decimal

MODE = os.getenv("BOT_MODE", "paper").lower()
API_KEY = os.getenv("BINANCE_API_KEY", "")
API_SECRET = os.getenv("BINANCE_API_SECRET", "")
CONFIRM_LIVE = os.getenv("CONFIRM_LIVE", "")
RESET_DRAWDOWN_PEAK = os.getenv("RESET_DRAWDOWN_PEAK", "") == "YES"
RESET_SAFETY_HALT = os.getenv("RESET_SAFETY_HALT", "") == "YES"
VALID_MODES = ("paper", "testnet", "live")

SYMBOL = "BTCUSDT"
SIGNAL_INTERVAL = os.getenv("SIGNAL_INTERVAL", "1m")  # 1m, 5m hoặc 15m
INTERVAL_MINUTES = {"1m": 1, "5m": 5, "15m": 15}
TREND_FOR = {"1m": "5m", "5m": "30m", "15m": "1h"}
TREND_INTERVAL = TREND_FOR[SIGNAL_INTERVAL]
ATR_SCALE = INTERVAL_MINUTES[SIGNAL_INTERVAL] ** 0.5
SL_ATR = float(os.getenv("SL_ATR", "3"))     # SL = SL_ATR x ATR
RR = float(os.getenv("RR", "2"))             # TP = RR x SL
BREAKEVEN = os.getenv("BREAKEVEN", "1") == "1"  # lãi đạt 1R thì dời SL về hòa vốn
MIN_SL, MAX_SL = 0.002, 0.012
RISK_PER_TRADE = Decimal("0.001")            # mất tối đa khoảng 0.1% vốn mỗi lệnh
EXIT_INTERVAL = "1m"
SIDE_BUY, SIDE_SELL = "BUY", "SELL"

# EMA crossover 1m, xác nhận xu hướng 5m và RSI.
FAST_MA = 8
SLOW_MA = 21
TREND_EMA = 50
RSI_PERIOD = 14
RSI_LONG = (52, 68)
RSI_SHORT = (32, 48)
ALLOW_SHORT = True
MIN_BARS = max(SLOW_MA, RSI_PERIOD) + 5

LEVERAGE = int(os.getenv("LEVERAGE", "2"))
MARGIN_USDT = Decimal("100")
MAX_MARGIN_FRACTION = Decimal("0.05")  # không dùng quá 5% equity làm ký quỹ một vị thế
# Scalping: stop ngắn, target lớn hơn để bù phí và trượt giá.
HARD_MARGIN_FRACTION = Decimal("0.10")  # giữ để tương thích cấu hình cũ; không tự nâng khối lượng
MIN_ATR_PCT = 0.0008   # thị trường quá lặng: khó chạm TP, phí ăn hết
MAX_ATR_PCT = 0.004    # biến động giật: dễ quét SL
STOP_LOSS = Decimal("0.003")       # 0.30%
TAKE_PROFIT = Decimal("0.007")     # 0.70%
FEE_RATE = Decimal("0.0005")
SLIPPAGE_RATE = Decimal("0.0001")
PAPER_BALANCE = Decimal(os.getenv("PAPER_BALANCE", "1000"))

MAX_DAILY_LOSS_PCT = Decimal("0.01")  # dừng entry khi lỗ ngày đạt 1% vốn đầu ngày
MAX_DAILY_TRADES = 20
MAX_CONSECUTIVE_LOSSES = 3
COOLDOWN_MINUTES = 20
MAX_DRAWDOWN_PCT = Decimal("0.06")
TRADING_INCOME_TYPES = ("REALIZED_PNL", "COMMISSION", "FUNDING_FEE")

LOOP_SECONDS = 5
STATUS_SECONDS = 60
MAX_CANDLE_RETRIES = 3
MAX_API_BACKOFF_SECONDS = 60
CLIENT_ID_PREFIX = "FVB6"
STATE_FILE = f"state_v6_{MODE}.json"
TRADES_FILE = f"trades_v6_{MODE}.csv"
LOG_FILE = f"bot_v6_{MODE}.log"
MAX_COST_R = float(os.getenv("MAX_COST_R", "0.4"))  # bỏ lệnh khi phí + trượt giá > 0.4 x SL

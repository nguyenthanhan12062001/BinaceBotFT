"""Futures Bot V7.1: một engine cho paper, testnet, live."""
import fcntl, logging, os, time
from binance.client import Client
import config as cfg
from core.state_manager import StateManager
from market.exchange_filters import ExchangeFilterCache
from market.market_data import BinanceMarketData
from notify import attach_telegram
from runtime.dashboard import show_dashboard
from runtime.engine import Engine
from runtime.exchange import BinanceExchange, PaperExchange
from strategies.registry import build_strategies

log = logging.getLogger("futures_bot")

def main():
    termux_ui = os.getenv("TERMUX_UI", "1") == "1"
    handlers = [logging.FileHandler(cfg.LOG_FILE, encoding="utf-8")]
    if not termux_ui:
        handlers.insert(0, logging.StreamHandler())
    logging.basicConfig(level=logging.INFO, format="%(asctime)s | %(levelname)s | %(message)s",
                        handlers=handlers)
    attach_telegram(log)
    if cfg.MODE not in cfg.VALID_MODES:
        raise SystemExit("BOT_MODE phải là paper, testnet hoặc live")
    if cfg.MODE != "paper" and not (cfg.API_KEY and cfg.API_SECRET):
        raise SystemExit("Thiếu API key/secret")
    if cfg.MODE == "live" and cfg.CONFIRM_LIVE != "YES":
        raise SystemExit("Live cần CONFIRM_LIVE=YES")
    lock = open(f".lock_{cfg.MODE}", "w")  # tự nhả khi tiến trình chết
    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)

    keys = (None, None) if cfg.MODE == "paper" else (cfg.API_KEY, cfg.API_SECRET)
    client = Client(*keys, testnet=cfg.MODE == "testnet", requests_params={"timeout": 12})
    store = StateManager(cfg.STATE_FILE)
    state = store.load()
    filters = ExchangeFilterCache().load(client.futures_exchange_info(), cfg.SYMBOLS)
    if cfg.MODE == "paper":
        price = lambda s: cfg.Decimal(client.futures_symbol_ticker(symbol=s)["price"])
        exchange = PaperExchange(price, state.setdefault("paper", {}), cfg.PAPER_BALANCE,
                                 cfg.FEE_RATE, cfg.SLIPPAGE_RATE)
    else:
        exchange = BinanceExchange(client, cfg.SYMBOLS, cfg.LEVERAGE)
    exchange.setup()
    engine = Engine(exchange, filters, build_strategies(cfg.STRATEGIES), state, lambda: store.save(state))
    if os.getenv("RESET_SAFETY_HALT") == "YES":
        state.pop("halt", None)
    if cfg.MAX_OPEN_RISK_PCT is None or cfg.MAX_PORTFOLIO_MARGIN_PCT is None:
        log.warning("CHƯA đặt MAX_OPEN_RISK_PCT / MAX_PORTFOLIO_MARGIN_PCT: sẽ không mở lệnh.")
    log.info("V7.1 | %s | %s | %s", cfg.MODE, cfg.SYMBOLS, cfg.STRATEGIES)

    market, seen, status_at = BinanceMarketData(client), {}, 0
    while True:
        try:
            engine.account()
            engine.manage()
            for symbol in cfg.SYMBOLS:
                frame, trend = market.analyzed(symbol, cfg.SIGNAL_INTERVAL, cfg.TREND_INTERVAL)
                candle = int(frame.iloc[-1]["open_time"])
                if symbol in seen and candle != seen[symbol]:
                    engine.on_candle(symbol, frame, trend)
                seen[symbol] = candle
            store.save(state)
            if termux_ui:
                show_dashboard(cfg, exchange.balance(), state, engine.slots)
            if time.time() - status_at >= 300:
                status_at = time.time()
                log.info("Vốn=%s vị thế=%s halt=%s", exchange.balance(), list(engine.slots), state.get("halt"))
            time.sleep(cfg.LOOP_SECONDS)
        except KeyboardInterrupt:
            break
        except Exception:
            log.exception("Lỗi vòng lặp; chờ 30s")
            time.sleep(30)

if __name__ == "__main__":
    main()

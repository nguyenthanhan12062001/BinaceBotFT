"""Interactive Termux launcher menu for Futures Bot V7.

Provides mode selection (paper/testnet/live), API key login, and a Settings menu
with zero external dependencies. Settings can be persisted to .env (chmod 600).
"""
import getpass
import os
import subprocess
import sys

ENV_FILE = ".env"
DEFAULTS = {
    "BOT_MODE": "paper",
    "SIGNAL_INTERVAL": "1m",
    "BOT_SYMBOLS": "BTCUSDT,ETHUSDT",
    "BOT_STRATEGIES": "trend,momentum",
    "LEVERAGE": "2",
    "MAX_OPEN_RISK_PCT": "0.01",
    "MAX_PORTFOLIO_MARGIN_PCT": "0.20",
    "PAPER_BALANCE": "1000",
    "TERMUX_UI": "1",
    "BINANCE_API_KEY": "",
    "BINANCE_API_SECRET": "",
}


def load_env(path=ENV_FILE):
    data = dict(DEFAULTS)
    if os.path.exists(path):
        with open(path, encoding="utf-8") as f:
            for raw in f:
                line = raw.strip()
                if not line or line.startswith("#") or "=" not in line:
                    continue
                k, v = line.split("=", 1)
                data[k.strip()] = v.strip().strip('"').strip("'")
    for k in data:
        if k in os.environ and os.environ[k] != "":
            data[k] = os.environ[k]
    return data


def save_env(data, path=ENV_FILE):
    with open(path, "w", encoding="utf-8") as f:
        for k, v in data.items():
            f.write(f"{k}={v}\n")
    try:
        os.chmod(path, 0o600)
    except OSError:
        pass


def clear():
    if sys.stdout.isatty():
        sys.stdout.write("\033[2J\033[H")
        sys.stdout.flush()


def mask_key(key):
    if not key:
        return "(chưa đặt)"
    if len(key) <= 8:
        return "*" * len(key)
    return f"{key[:4]}...{key[-4:]}"


def header(env):
    print("=" * 44)
    print("  FUTURES BOT V7 - TERMUX LAUNCHER")
    print("=" * 44)
    print(f"  Khung nến : {env['SIGNAL_INTERVAL']}   Leverage : x{env['LEVERAGE']}")
    print(f"  Symbols   : {env['BOT_SYMBOLS']}")
    print(f"  Strategy  : {env['BOT_STRATEGIES']}")
    print(f"  Risk/Margin: {env['MAX_OPEN_RISK_PCT']} / {env['MAX_PORTFOLIO_MARGIN_PCT']}")
    print(f"  API Key   : {mask_key(env['BINANCE_API_KEY'])}")
    print("-" * 44)


def login_menu(env):
    clear()
    print("=== DANG NHAP / CAU HINH API KEY ===")
    print("Để trống và nhấn Enter để giữ nguyên.\n")
    key = input(f"BINANCE_API_KEY [{mask_key(env['BINANCE_API_KEY'])}]: ").strip()
    secret = getpass.getpass("BINANCE_API_SECRET (ẩn): ").strip()
    if key:
        env["BINANCE_API_KEY"] = key
    if secret:
        env["BINANCE_API_SECRET"] = secret
    save_env(env)
    print("\nĐã lưu vào .env (quyền 600).")
    input("Nhấn Enter để quay lại...")


def settings_menu(env):
    while True:
        clear()
        print("=== SETTINGS ===")
        print(f"  1. SIGNAL_INTERVAL         : {env['SIGNAL_INTERVAL']} (1m / 5m / 15m)")
        print(f"  2. BOT_SYMBOLS             : {env['BOT_SYMBOLS']}")
        print(f"  3. BOT_STRATEGIES          : {env['BOT_STRATEGIES']}")
        print(f"  4. LEVERAGE                : {env['LEVERAGE']}")
        print(f"  5. MAX_OPEN_RISK_PCT       : {env['MAX_OPEN_RISK_PCT']}")
        print(f"  6. MAX_PORTFOLIO_MARGIN_PCT: {env['MAX_PORTFOLIO_MARGIN_PCT']}")
        print(f"  7. PAPER_BALANCE           : {env['PAPER_BALANCE']}")
        print(f"  8. TERMUX_UI               : {env['TERMUX_UI']} (1=bật, 0=tắt)")
        print("  0. Lưu & Quay lại")
        choice = input("\nChọn mục: ").strip()
        if choice == "0":
            save_env(env)
            return
        elif choice == "1":
            v = input("Chọn khung (1m / 5m / 15m): ").strip()
            if v in ("1m", "5m", "15m"):
                env["SIGNAL_INTERVAL"] = v
        elif choice == "2":
            v = input("Nhập symbols (vd BTCUSDT,ETHUSDT): ").strip().upper()
            if v:
                env["BOT_SYMBOLS"] = v
        elif choice == "3":
            v = input("Nhập strategies (trend,momentum,mean_reversion): ").strip().lower()
            if v:
                env["BOT_STRATEGIES"] = v
        elif choice == "4":
            v = input("Nhập leverage (vd 2): ").strip()
            if v.isdigit() and int(v) >= 1:
                env["LEVERAGE"] = v
        elif choice == "5":
            v = input("MAX_OPEN_RISK_PCT (0 < x <= 1, vd 0.01): ").strip()
            if v:
                env["MAX_OPEN_RISK_PCT"] = v
        elif choice == "6":
            v = input("MAX_PORTFOLIO_MARGIN_PCT (0 < x <= 1, vd 0.20): ").strip()
            if v:
                env["MAX_PORTFOLIO_MARGIN_PCT"] = v
        elif choice == "7":
            v = input("PAPER_BALANCE (USDT): ").strip()
            if v:
                env["PAPER_BALANCE"] = v
        elif choice == "8":
            env["TERMUX_UI"] = "0" if env["TERMUX_UI"] == "1" else "1"


def launch(env, mode):
    env = dict(env)
    env["BOT_MODE"] = mode
    if mode != "paper" and not (env.get("BINANCE_API_KEY") and env.get("BINANCE_API_SECRET")):
        print("\nThiếu API Key/Secret! Vui lòng vào mục 4 để đăng nhập trước.")
        input("Nhấn Enter để quay lại...")
        return
    if mode == "live":
        confirm = input("\nCẢNH BÁO LIVE! Gõ YES để xác nhận chạy tiền thật: ").strip()
        if confirm != "YES":
            print("Đã hủy.")
            input("Nhấn Enter để quay lại...")
            return
        env["CONFIRM_LIVE"] = "YES"
    run_env = os.environ.copy()
    run_env.update(env)
    print(f"\nĐang khởi chạy bot ở chế độ {mode.upper()}...\n")
    try:
        subprocess.call([sys.executable, "bot.py"], env=run_env)
    except KeyboardInterrupt:
        pass
    input("\nBot đã dừng. Nhấn Enter để về menu...")


def main():
    env = load_env()
    while True:
        clear()
        header(env)
        print("  1. Chạy PAPER   (giả lập, không cần API)")
        print("  2. Chạy TESTNET (Binance Futures Testnet)")
        print("  3. Chạy LIVE    (Binance tiền thật)")
        print("  4. Đăng nhập / API Key")
        print("  5. Settings")
        print("  0. Thoát")
        choice = input("\nChọn: ").strip()
        if choice == "1":
            launch(env, "paper")
        elif choice == "2":
            launch(env, "testnet")
        elif choice == "3":
            launch(env, "live")
        elif choice == "4":
            login_menu(env)
        elif choice == "5":
            settings_menu(env)
        elif choice == "0":
            print("Tạm biệt!")
            break


if __name__ == "__main__":
    main()

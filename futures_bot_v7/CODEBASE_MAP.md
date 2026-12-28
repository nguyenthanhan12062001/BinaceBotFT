# Codebase map — V7.1.1

## Luồng
`run.sh` → `bot.py` → `Engine.account` (equity) → `Engine.manage` (đối soát, SL/TP) → `Engine.on_candle` (tín hiệu, rủi ro, mở lệnh)

| File | Vai trò |
|---|---|
| `bot.py` | Khởi động, khóa tiến trình, vòng lặp |
| `runtime/engine.py` | Vòng đời lệnh, rủi ro, halt, cooldown, bảo vệ SL/TP |
| `runtime/exchange.py` | Binance equity và Paper equity, vị thế, lệnh, bảo vệ |
| `strategies/` | trend, mean_reversion, momentum |
| `risk_v7/` | Giới hạn danh mục, cooldown |
| `execution/hedge_mode.py` | Tham số lệnh Hedge Mode |
| `market/` | Nến đóng, bộ lọc sàn |
| `core/state_manager.py` | State `state_v7_<mode>.json` |
| `strategy_v6_compat.py` | Chỉ báo, cỡ lệnh, SL/TP (đang dùng) |
| `config_v6_compat.py` | Tham số chỉ báo (đang dùng) |
| `backtest.py` | Backtest từng chiến lược, chưa mô phỏng danh mục đồng bộ |

Chưa dùng trong runtime: `portfolio/`, `core/controller.py`, `core/instance_guard.py`, `execution/order_state.py`, các file compat còn lại.

## Quy tắc
- Slot `SYMBOL:SIDE`: một vị thế, một chiến lược. Trạng thái `opening → open → closing`.
- Ghi slot trước khi gọi sàn; không tự gửi lại lệnh mở khi chưa rõ kết quả.
- Chiến lược mâu thuẫn thì bỏ; chỉ chiến lược chủ được đảo chiều.
- Equity dùng margin balance gồm unrealized PnL; Paper equity cũng mark-to-market.
- Lỗi quản lý vị thế kích hoạt Safety Halt; SL/TP mới phải được xác minh trước khi hủy bảo vệ cũ.

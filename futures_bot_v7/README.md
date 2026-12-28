# Futures Bot V7.1.1

BTCUSDT + ETHUSDT, 3 chiến lược, Hedge Mode, một engine cho paper/testnet/live.

**Chưa từng chạy với Binance thật hay testnet.** Test dùng sàn giả lập. Không có cam kết lợi nhuận.

```bash
pip install -r requirements.txt
python -m unittest test_core tests.test_v7_core tests.test_engine
export MAX_OPEN_RISK_PCT=0.005 MAX_PORTFOLIO_MARGIN_PCT=0.2 PAPER_BALANCE=2000   # ví dụ, tự chọn
python backtest.py 90
./run.sh                                   # paper (mặc định)
BOT_MODE=testnet BINANCE_API_KEY=... BINANCE_API_SECRET=... ./run.sh
BOT_MODE=live CONFIRM_LIVE=YES BINANCE_API_KEY=... BINANCE_API_SECRET=... ./run.sh
```

- Dùng sub-account riêng. Thấy vị thế không do bot mở thì bot dừng mở lệnh.
- Gỡ halt sau khi đã kiểm tra sàn: `RESET_SAFETY_HALT=YES python bot.py`, rồi chạy lại bình thường.
- Trước khi nâng cấp: đóng hết vị thế và hủy lệnh của V6.
- Nạp/rút tiền trong ngày làm lệch giới hạn lỗ ngày và drawdown.

## Kiểm thử testnet trước khi live
Mở LONG và SHORT, khớp SL, khớp TP, dời hòa vốn, tắt bot khi đang có vị thế rồi chạy lại, ngắt mạng lúc gửi lệnh.

## Giới hạn
Paper chỉ xét giá ticker mỗi vòng (bỏ sót râu nến), không có funding/thanh lý. PnL live không gồm funding.
Backtest chạy riêng từng chiến lược, không mô phỏng giới hạn danh mục. Dời SL có khoảng trống ngắn.

## V7.1.1 improvements
- Risk checks use account equity including unrealized PnL.
- Paper equity marks open positions to market.
- Position-management exceptions trigger Safety Halt.
- SL/TP replacements are installed and verified before old protections are canceled.

These changes improve safeguards but do not certify Testnet/Live behavior. Binance API integration, partial fills, funding, liquidation and long-duration recovery still require testing.

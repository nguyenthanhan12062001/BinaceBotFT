# Đề xuất nâng cấp chiến lược & chất lượng vào lệnh — BotFT

> Tài liệu này tổng hợp các đề xuất nhằm giảm lệnh nhiễu (fakeout), cải thiện chất lượng điểm vào và tối ưu **Kỳ vọng mỗi lệnh (Expectancy)** dựa trên cấu trúc hiện tại của `core/engine/src/main/kotlin/com/nexo/binance/core/engine/Strategies.kt` và `RiskAndSizing.kt`.

## 0. Nguyên tắc cốt lõi

- **Không chạy theo Win Rate ảo:** Tỷ lệ thắng cao bằng cách thu hẹp TP / nới SL vẫn có thể thua lỗ. Mục tiêu đúng là tối ưu:
  - `Expectancy = (Win% × AvgWin) − (Loss% × AvgLoss) − Fees`
  - `Profit Factor` và `Max Drawdown` trên dữ liệu ngoài mẫu (`Out-of-Sample`).
- Với cấu hình `R:R` hiện tại (`Trend` theo profile, `Momentum` `2.0`, `MeanReversion` `1.5`), chỉ cần `Win%` ổn định quanh **45–52%** đã có thể đạt kỳ vọng dương tốt sau phí.
- Mọi bộ lọc mới nên thiết kế **bật/tắt được** (tùy chọn trong `BotConfig` / `BacktestConfig`) và kiểm chứng song song bằng **Backtest Lab** trước khi bật thực chiến.

---

## 1. Vá trực tiếp 3 chiến lược hiện tại *(Ưu tiên cao nhất)*

### 1.1 `MomentumStrategy` *(điểm yếu lớn nhất hiện tại)*
- **Hiện trạng trong code (`Strategies.kt`):**
  - Chỉ kiểm tra phá đỉnh/đáy 20 nến (`window = 20`), `volume >= volAvg × 1.2`, hướng nến tăng/giảm và `close` so với `trendEma`.
  - **Thiếu:** lọc `ATR` (min/max), lọc `ADX`, lọc độ dốc xu hướng (`slope`), lọc `RSI` quá mua/quá bán, và lọc râu nến/phá vỡ giả.
- **Đề xuất nâng cấp:**
  1. **Lọc nến đóng chắc (chống fakeout):** Chỉ nhận breakout LONG khi giá đóng cửa nằm ở top ~30% biên độ nến (`(close - low) / (high - low) >= 0.7`), SHORT ở bottom ~30% (`<= 0.3`).
  2. **Lọc `ATR` & `ADX`:** Áp dụng cùng khung `minAtrPctBase/maxAtrPctBase` và `minAdx` như `TrendStrategy` để tránh breakout trong vùng sideway hoặc biến động cực đoan.
  3. **Kiểm tra độ dốc `trendEma` (`slope`):** Chỉ đánh thuận xu hướng khung lớn khi `trendEma` thực sự đang dốc cùng chiều.
  4. **Lọc `RSI` quá cực đoan:** Tránh đuổi breakout khi `RSI` đã quá nóng/lạnh (ví dụ chặn LONG khi `RSI > 75`, SHORT khi `RSI < 25`).

### 1.2 `MeanReversionStrategy`
- **Hiện trạng trong code (`Strategies.kt`):**
  - Kiểm tra `adx < profile.mrMaxAdx` và nến trước đóng ngoài Bollinger Band, nến hiện tại đóng ngược lại vào trong dải (`prevClose < lower && curClose > lower` hoặc ngược lại).
  - **Thiếu:** xác nhận quá bán/quá mua (`RSI`), xác nhận dòng tiền đảo chiều (`volume`), và cảnh báo mở rộng biên Bollinger (bắt đầu trend mạnh).
- **Đề xuất nâng cấp:**
  1. **Xác nhận `RSI` cực trị:** Ví dụ LONG yêu cầu `RSI <= 32` (hoặc nến trước chạm vùng quá bán), SHORT yêu cầu `RSI >= 68`.
  2. **Lọc `volume` đảo chiều:** Tránh bắt dao rơi trên nến hồi yếu thiếu lực mua/bán.
  3. **Chặn khi Bollinger Band đang mở rộng đột ngột:** Khi độ rộng BB (`(upper - lower) / mid`) tăng vọt liên tiếp, thị trường thường đang chuyển từ sideway sang trend mạnh — tạm khóa Mean Reversion.

### 1.3 `TrendStrategy`
- **Hiện trạng trong code (`Strategies.kt`):**
  - Đã có bộ lọc chặt (`EMA cross`, `volume`, `ATR`, `ADX + DI`, `trendEma + slope`, `RSI`).
  - **Hạn chế:** Chỉ vào lệnh đúng cây nến giao cắt EMA → dễ vào trễ sau khi nến đã phóng xa, và chưa kiểm tra chất lượng thân nến.
- **Đề xuất nâng cấp:**
  1. **Lọc tỷ lệ thân nến:** Bỏ qua nến doji/râu 2 đầu nhiễu (ví dụ `abs(close - open) / (high - low) >= 0.4`).
  2. **Tùy chọn chế độ vào theo Pullback:** Cho phép chờ giá hồi lại gần `fastEma` rồi bật xác nhận cùng chiều xu hướng thay vì đuổi theo ngay nến giao cắt.

---

## 2. Bộ lọc đồng thuận & quản trị thoát lệnh nâng cao

1. **Chế độ Đồng thuận (`Consensus Mode`):**
   - Hiện tại: 1 chiến lược phát tín hiệu là vào (chỉ bỏ qua khi có xung đột hướng).
   - Đề xuất: thêm tùy chọn yêu cầu **≥ 2 chiến lược đồng thuận** cùng hướng (`consensusCount >= 2`) hoặc chấm điểm tín hiệu (Signal Score). Số lệnh giảm nhưng độ tin cậy tăng rõ.
2. **Bộ lọc `BTCUSDT` (`BTC Macro Regime Filter`):**
   - Khi giao dịch Altcoin (`ETHUSDT`, `SOLUSDT`...), chỉ cho phép LONG khi xu hướng khung lớn của `BTCUSDT` không giảm mạnh (và ngược lại cho SHORT).
3. **Time-Stop (cắt lệnh ì):**
   - Nếu vị thế mở quá `N` nến mà vẫn chưa đạt ngưỡng lợi nhuận tối thiểu (ví dụ `+0.5R`), chủ động thoát sớm để giảm rủi ro quay đầu quét SL và giải phóng ký quỹ.
4. **Lọc khung giờ thanh khoản (`Session Filter`):**
   - Tùy chọn bỏ qua các khung giờ thanh khoản mỏng / biến động nhiễu (ví dụ cuối tuần hoặc giờ ít volume).

---

## 3. Nâng cấp Backtest & đo lường hiệu suất

1. **Thống kê hiệu suất tách theo từng chiến lược (`T` / `M` / `MR`):**
   - Hiển thị riêng số lệnh, `Win%`, `Profit Factor`, `Avg R`, `PnL ròng` và `Max DD` cho từng chiến lược trên màn hình **Lịch sử / Phân tích** (và CSV) để giữ/tắt dựa trên số liệu thật.
2. **Tự động dò tham số (`Walk-Forward / Grid Search`) trong Backtest Lab:**
   - Quét các tổ hợp `SL-ATR`, `R:R`, `minAdx`, `volumeMult`, chế độ `Maker/Taker` và chấm điểm ưu tiên theo **Out-of-Sample Expectancy & Profit Factor** (tránh overfitting).
3. **Kiểm nghiệm khung thời gian cao hơn:**
   - So sánh trực tiếp `1m→5m` với **`5m→15m`** và **`15m→1h`**. Khung lớn hơn thường giảm nhiễu mạnh và giảm tỷ lệ `cost / SL` (như trường hợp `costR=0.36 > max 0.35` ở log `1m`).

---

## 4. Lộ trình triển khai gợi ý

- **Giai đoạn 1 (tác động nhanh, rủi ro thấp):**
  - Bổ sung bộ lọc cho `MomentumStrategy` (nến đóng chắc, `ATR`, `ADX`, `slope`, `RSI`).
  - Bổ sung bộ lọc cho `MeanReversionStrategy` (`RSI`, `volume`, độ rộng BB).
  - Bổ sung lọc thân nến cho `TrendStrategy`.
  - Thêm thống kê hiệu suất tách theo từng chiến lược (`T` / `M` / `MR`).
- **Giai đoạn 2 (chất lượng danh mục & thoát lệnh):**
  - Thêm tùy chọn `Consensus ≥ 2`.
  - Thêm `BTC Macro Regime Filter` cho các cặp Altcoin.
  - Thêm `Time-Stop` (cắt lệnh đi ngang quá `N` nến).
- **Giai đoạn 3 (kiểm chứng & tự tối ưu):**
  - Chế độ vào lệnh theo **Pullback** cho `TrendStrategy`.
  - **Grid Search / Walk-Forward** trong Backtest Lab.
  - Tùy chọn lọc khung giờ thanh khoản (`Session Filter`).

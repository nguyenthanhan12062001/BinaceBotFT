# Đề xuất tích hợp AI an toàn cho BotFT

> Tài liệu này ghi lại **3 hướng tích hợp AI thực tế** đứng sau engine định lượng (`TradingEngine`), giữ nguyên nguyên tắc: **không giao toàn quyền đặt lệnh trực tiếp cho LLM**, đặc biệt ở khung ngắn `1m–5m`.

## Nguyên tắc thiết kế

- **AI là lớp hỗ trợ/kiểm duyệt, không phải người bấm lệnh trực tiếp:** Mọi phép tính khối lượng, `SL/TP`, đòn bẩy, `costR`, giới hạn lỗ ngày và bảo vệ vị thế luôn do `TradingEngine` thuần Kotlin đảm nhiệm.
- **Có thể bật/tắt & fail-open/fail-closed rõ ràng:** Nếu mất mạng hoặc API AI lỗi/timeout, bot không được kẹt vị thế đang mở hoặc phá vỡ SL/TP trên sàn.
- **Không lộ khóa bí mật:** Không hardcode API key trong mã nguồn hay log.

---

## Hướng 1: `AI Trade Reviewer` *(Khuyến nghị làm đầu tiên — an toàn 100%)*

- **Vai trò:** Phân tích lịch sử lệnh đã đóng (`ClosedTradeRecord`) và kết quả **Backtest Lab** sau mỗi phiên giao dịch.
- **Đầu vào:** Danh sách lệnh đã đóng (symbol, hướng, chiến lược `T/M/MR`, khung nến, bậc phí `MAKER/TAKER`, lý do đóng, `PnL`, `R`), thống kê theo từng chiến lược, và kết quả In-Sample / Out-of-Sample từ `BacktestEngine`.
- **Đầu ra:** Báo cáo tiếng Việt chỉ ra:
  - Khung giờ hoặc cặp tiền có hiệu suất kém / hay bị quét SL.
  - Chiến lược (`T`, `M`, `MR`) nào đang suy giảm hoặc có `Profit Factor < 1`.
  - Tác động thực tế của phí & trượt giá so với `avgWin` / `avgLoss`.
  - Gợi ý chỉnh cấu hình cụ thể để người dùng **tự kiểm chứng lại trên Backtest Lab**.
- **Rủi ro:** Gần như bằng `0` vì hoàn toàn chỉ đọc dữ liệu, không can thiệp vào lệnh giao dịch.

---

## Hướng 2: `News & Macro Sentiment Gate` *(Lọc rủi ro tin tức / vĩ mô)*

- **Vai trò:** Bổ sung thông tin mà chỉ báo kỹ thuật (`EMA`, `RSI`, `ADX`, `ATR`) không nhìn thấy được — các sự kiện tin nóng như CPI, FOMC, biến động lãi suất, sự cố sàn/dự án.
- **Đầu vào:** Tiêu đề tin tức vĩ mô / crypto đã lọc theo nguồn uy tín hoặc lịch kinh tế + trạng thái biến động bất thường (`funding`, `spread`, `ATR`).
- **Đầu ra (JSON có kiểu chặt chẽ):**
  - `riskLevel`: `NORMAL` | `ELEVATED` | `HIGH`
  - `pauseNewEntries`: `Boolean`
  - `cooldownMinutes`: `Int`
  - `summaryVi`: lý do ngắn gọn hiển thị trong Log trực tiếp.
- **Tác động:** Khi `riskLevel == HIGH`, hệ thống chỉ bật/gợi ý **tạm ngừng mở lệnh mới** (`pauseNewEntries = true`), vẫn giữ nguyên cơ chế bảo vệ SL/TP cho các vị thế đang mở.

---

## Hướng 3: `Second-Opinion Entry Filter` *(Bộ lọc xác nhận lớp 2 — chỉ dùng từ `15m–1h` trở lên)*

- **Vai trò:** Đóng vai trò "người phản biện" cho tín hiệu đã được `TradingEngine` duyệt qua tất cả bộ lọc định lượng.
- **Đầu vào:** Ngữ cảnh đã tóm gọn (cấu trúc `20–30` nến gần nhất, `ATR`, `ADX`, `RSI`, `trendSlope`, `fundingRate`, `spreadPct`, xu hướng `BTCUSDT`, đồng thuận chiến lược `T/M/MR`).
- **Đầu ra (JSON có kiểu chặt chẽ):**
  - `decision`: `ALLOW` | `SKIP`
  - `confidence`: `0..100`
  - `reasonVi`: giải thích ngắn gọn ghi vào Log.
- **Ràng buộc an toàn:**
  - Chỉ chạy khi người dùng bật tường minh và ưu tiên khung **`15m` / `1h`** (tránh độ trễ `0.5–3s` ở khung `1m`).
  - Timeout ngắn (ví dụ `2.5s`): quá thời gian sẽ fallback theo chế độ an toàn người dùng chọn (`SKIP` hoặc `ALLOW_QUANT_ONLY`).
  - AI **không được phép** tự sửa khối lượng, đòn bẩy, SL/TP hay bỏ qua kiểm tra `costR`.

---

## Ghi chú về AI / ML định lượng

Nếu mục tiêu dài hạn là tự động chấm điểm xác suất trên hàng nghìn nến để backtest lặp lại chính xác 100%, giải pháp phù hợp là **mô hình ML định lượng** (ví dụ XGBoost / LightGBM phân loại xác suất thắng hay Market Regime), chạy song song trong pipeline backtest — khác với chatbot LLM.

## Thứ tự triển khai khuyến nghị

1. Hoàn thành toàn bộ nâng cấp định lượng trong `docs/STRATEGY_UPGRADE_PROPOSALS.md`.
2. Tích hợp **Hướng 1 (`AI Trade Reviewer`)** trước (đọc số liệu thật từ lịch sử & thống kê từng chiến lược).
3. Xem xét **Hướng 2 (`News & Macro Sentiment Gate`)** nếu muốn giảm rủi ro tin tức bất ngờ.
4. Chỉ thử nghiệm **Hướng 3 (`Second-Opinion Entry Filter`)** trên Paper/Testnet khung `15m–1h` khi đã có benchmark so sánh có/không có AI.

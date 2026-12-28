# Tính năng & Kiến trúc đã chốt (`tinhnangdachot.md`)

> Chuyển đổi dự án **`futures_bot_v7` (V7.1.2)** từ Python sang ứng dụng Android gốc (**Kotlin + Jetpack Compose + Material 3**).
> **Trạng thái:** Đã chốt phạm vi thiết kế — **chưa bắt đầu viết code**.
> **Lưu ý phát hành:** App dùng cá nhân/riêng tư; mọi lưu ý CH Play được tách riêng tại `chuyphathanh.md`.

---

## 1. Phạm vi chế độ hoạt động
- Hỗ trợ đầy đủ cả **3 chế độ**:
  - **Paper** (mặc định, an toàn để thử nghiệm)
  - **Testnet** (Binance USD-M Futures Testnet)
  - **Live** (Binance USD-M Futures thật — có lớp xác nhận 2 bước giống `CONFIRM_LIVE=YES` + checklist đã kiểm thử Testnet)
- Chạy **Hedge Mode** (`LONG` / `SHORT` song song), **Isolated Margin**, tối đa **1 vị thế / 1 chiến lược** cho mỗi slot `SYMBOL:SIDE`.
- Hỗ trợ cấu hình nhiều symbol (mặc định `BTCUSDT, ETHUSDT`).

## 2. Sửa lỗi & Đồng nhất cấu hình (từ V7.1.2)
- **Đồng nhất `INTERVAL_PROFILES`:** Loại bỏ tình trạng lệch giữa `config.py` và `config_v6_compat.py`; mọi thông số theo khung thời gian (`1m→5m`, `5m→30m`, `15m→1h`: `sl_atr`, `rr`, `min_adx`, `mr_max_adx`, `volume_mult`, `max_cost_r`, `loop_seconds`, `cooldown_minutes`, `max_daily_trades`, `recommended_strategies`) được truyền thống nhất vào **Indicators, 3 Strategies, Exit Plan, Worth-Trading check và Risk**.
- **Lưu lịch sử lệnh thật (bổ sung chỗ thiếu ở V7):** Ghi từng giao dịch đã đóng vào **Room** để phục vụ thống kê & đối soát (thay vì chỉ log text như `runtime/engine.py` cũ).
- **Sửa key kết quả PaperExchange:** Lưu kết quả lệnh theo `clientOrderId` (`cid`) thay vì `SYMBOL:SIDE` để tránh ghi đè khi đối soát.
- **Paper mô phỏng râu nến (tùy chọn bật/tắt):** Kiểm tra `high`/`low` của nến mới nhất khi khớp SL/TP giả lập thay vì chỉ xét giá ticker mỗi vòng.
- **Xử lý nhiều chiến lược cùng tín hiệu:** Làm rõ luật ưu tiên khi >1 chiến lược cùng chiều và ghi nhãn **đồng thuận (consensus)** (ví dụ 2/3) trên UI/log. Chiến lược mâu thuẫn chiều vẫn bỏ qua; chỉ chiến lược chủ vị thế được phép đảo chiều.

## 3. Logic giao dịch & Quản trị rủi ro giữ nguyên từ V7
- **State machine slot:** `opening → open → closing`, ghi slot trước khi gửi lệnh; **không tự gửi lại lệnh mở vị thế (market entry)** khi timeout/chưa rõ kết quả.
- **3 chiến lược thuần Kotlin:** `trend` (EMA crossover + RSI + ATR/Volume/ADX/DI + Trend EMA slope), `mean_reversion` (Bollinger 20/2σ + lọc ADX < ngưỡng), `momentum` (breakout high/low 20 nến + volume + trend filter).
- **Chỉ báo thuần Kotlin:** EMA, RSI (Wilder), ATR/ATR%, ADX/+DI/-DI, SMA/STD (không phụ thuộc `pandas`).
- **Quản trị rủi ro danh mục (`PortfolioRiskManager`):** Fail-closed khi chưa cấu hình `MAX_OPEN_RISK_PCT` / `MAX_PORTFOLIO_MARGIN_PCT`, giới hạn vị thế cùng chiều, `correlation_penalty`, điều chỉnh `risk_multiplier` theo ADX.
- **Bảo vệ & an toàn:**
  - `Equity` tính cả unrealized PnL (Binance `totalMarginBalance` và Paper mark-to-market).
  - Cài đặt và xác minh SL/TP mới (`STOP_MARKET`, `TAKE_PROFIT_MARKET` qua Algo Conditional Orders) **trước khi** hủy bảo vệ cũ.
  - Breakeven bù phí + slippage khi lãi đạt 1R (bật/tắt được).
  - `AdaptiveCooldown` tăng gấp đôi sau mỗi lần vượt ngưỡng thua liên tiếp.
  - `Safety Halt` khi gặp vị thế lạ, lỗi quản lý vị thế, hoặc SL/TP lỗi.
  - `ExchangeFilterCache` (`stepSize`, `tickSize`, `minQty`, `maxQty`, `minNotional`).

## 4. Tính năng đặc thù cho Android & Binance Futures
- **Tự đồng bộ thời gian Binance (`/fapi/v1/time`):** Bù offset khi ký HMAC-SHA256 để tránh lỗi `-1021 Timestamp outside recvWindow`.
- **Rate limit & mạng:** Backoff tự động cho `429`/`418`; vẫn tuyệt đối không auto-retry lệnh mở vị thế khi chưa rõ kết quả.
- **Bảo mật & khóa an toàn:**
  - API Key/Secret và Telegram Token do người dùng nhập trên app, mã hóa bằng **Android Keystore**.
  - Khóa **Biometric / PIN** (tùy chọn) trước khi mở cấu hình API, chuyển sang Live, gỡ Safety Halt, hoặc đóng khẩn cấp.
  - Xác nhận 2 bước khi bật Live, gỡ Safety Halt, Đóng khẩn cấp tất cả, hoặc Đặt lại mốc ngày/Peak (khi nạp/rút tiền).
- **Foreground Service & Notification:**
  - Notification cố định hiển thị trạng thái (`RUNNING` / `PAUSED` / `COOLDOWN` / `HALT`), Equity, PnL ngày, nút **Tạm dừng mở lệnh mới** và **Dừng khẩn cấp**.
  - Kiểm tra & nhắc người dùng tắt Battery Optimization cho app để tránh bị hệ thống kill khi chạy nền.
- **Thông báo Telegram:** Giữ cơ chế gửi cảnh báo qua Telegram Bot (mở lệnh, đóng lệnh, lỗi/halt, chống spam cảnh báo trùng) + **Local Notification** trên máy + nút **Test kết nối API / Telegram**.

## 5. Màn hình & Trải nghiệm người dùng
0. **Xin quyền & An toàn (Onboarding / Permissions Gate):** Hiển thị khi vừa vào app (hoặc khi còn thiếu quyền quan trọng) để kiểm tra & hướng dẫn cấp quyền tránh sự cố khi chạy nền:
   - Quyền thông báo (`POST_NOTIFICATIONS` trên Android 13+).
   - Hướng dẫn tắt tối ưu pin (Battery Optimization) để Foreground Service không bị kill.
   - Kiểm tra kết nối mạng / quyền lưu file xuất qua SAF (không cần quyền bộ nhớ rộng).
   - Xác nhận hiểu rủi ro giao dịch Futures, mặc định vào app ở chế độ **Paper**.
   - **Sau khi khởi động lại máy:** **không tự chạy bot** — luôn chờ người dùng mở app tự bấm Start cho an toàn.
1. **Dashboard:** Trạng thái bot/service, Equity, Day PnL %, Drawdown %, số lệnh hôm nay, chuỗi thua/cooldown, trạng thái Halt, biểu đồ vốn/PnL trực quan (Equity Curve + Drawdown), nút Start/Stop/Pause mở lệnh mới/Emergency Close.
2. **Biểu đồ chi tiết & Tín hiệu (Chart & Signals):** Biểu đồ **Candlestick** tương tác (zoom/pan, crosshair tooltip), overlay **EMA 8/21**, **EMA 50 trend**, **Bollinger Bands (20, 2σ)**, panel phụ **RSI / ADX / Volume**, đánh dấu trực tiếp điểm **Entry (LONG/SHORT)**, **SL**, **TP**, **Breakeven** và **Exit**.
3. **Vị thế & Lệnh:** Danh sách slot đang `opening`/`open`/`closing`, chiến lược chủ, tag đồng thuận/BE, qty, entry, SL/TP hiện tại, risk/margin sử dụng, thao tác đóng vị thế thủ công (có xác nhận).
4. **Lịch sử & Thống kê (Analytics):** Danh sách giao dịch đã đóng từ Room, lọc theo mode/symbol/strategy; hiển thị Win Rate, Profit Factor, Max Drawdown, tổng PnL ròng, đường cong vốn, biểu đồ Drawdown (underwater) & phân phối PnL theo cột; hỗ trợ xuất CSV.
5. **Backtest:**
   - Chọn số ngày linh hoạt (**7 / 14 / 30 / 90 ngày**), symbol, timeframe, strategy.
   - Cache nến local để chạy lại nhanh với bộ tham số khác; hiển thị progress bar và nút Hủy.
   - Dùng đúng `INTERVAL_PROFILES` thay cho thông số cứng.
   - Hỗ trợ 2 chế độ: **Single Strategy** và **Portfolio** (áp dụng `PortfolioRiskManager` + `AdaptiveCooldown` + giới hạn lệnh ngày), chia 70% đầu / 30% cuối, kèm biểu đồ vốn & drawdown so sánh.
6. **Log trực tiếp:** Xem log thời gian thực, lọc theo mức (`INFO` / `WARN` / `CRITICAL`), xuất file log.
7. **Cài đặt:** Chuyển đổi ngôn ngữ trực tiếp (**Tiếng Việt / English / Theo hệ thống** — cập nhật UI tức thì không cần thoát app), chọn mode (`Paper` / `Testnet` / `Live`), Symbols, Timeframe, Strategies, Leverage, Breakeven, thông số Risk & Cooldown, Paper balance/fee/slippage, bật mô phỏng râu nến Paper, API Key/Secret (mã hóa), Telegram Token/Chat ID, bật/tắt khóa Biometric, Test kết nối API/Telegram, Tải lại Exchange Filters, Reset ngày/Peak, Gỡ Safety Halt.

- **Đa ngôn ngữ cập nhật trực tiếp:** Hỗ trợ `en`, `vi`, và `system`; đổi ngôn ngữ cập nhật ngay toàn bộ màn hình đang mở thông qua `CompositionLocal`/resource locale state mà không cần khởi động lại ứng dụng.

## 6. Kiến trúc kỹ thuật (theo System instructions)
- **Feature-first + API/Impl separation + Pure Kotlin core:**
  - `:core:model` — immutable domain models, enums, configs (pure Kotlin, zero `android.*`).
  - `:core:common` — math/decimal utils, indicators, `Result<T>`, error types (pure Kotlin).
  - `:core:engine` *(hoặc tách trong `:core:domain`)* — `TradingEngine`, 3 strategies, `PortfolioRiskManager`, `AdaptiveCooldown`, `HedgeModeParams`, `PaperExchange`, `BacktestEngine` (pure Kotlin, unit-testable trên JVM).
  - `:core:data` — Room database, atomic state store, encrypted credentials (Android Keystore), Binance Futures Retrofit/OkHttp client (HMAC-SHA256 + server time sync), Telegram notifier.
  - `:feature:<name>:api` — public interfaces, models, navigation routes (chỉ giao tiếp qua `:api` hoặc `:core:*`).
  - `:feature:<name>:impl` — Compose UI, ViewModel, UseCase (khi tái sử dụng/phức tạp), Repository impl, DI bindings.
  - Các feature chính: `dashboard`, `positions`, `history`, `backtest`, `logs`, `settings`.
  - `:app` — App shell, navigation graph, Foreground Service hosting engine, manual `AppContainer`.
- **Unidirectional Data Flow (MVI / StateFlow):** Mỗi màn hình dùng 1 immutable `UiState` qua `StateFlow`, xử lý input qua sealed `UiEvent`/`UiIntent`, one-shot actions (snackbar, navigation, dialog trigger) qua `Effect` channel/flow.
- **Tài liệu:** Duy trì `docs/CODEBASE_MAP.md` cập nhật đồng bộ theo cấu trúc thực tế khi bắt đầu code.

## 7. Đã chốt bổ sung & điểm còn để mở
- **Ngôn ngữ:** Đã chốt `en` / `vi` / `system`, đổi là cập nhật UI trực tiếp.
- **Biểu đồ:** Đã chốt làm chi tiết & đẹp (Candlestick + EMA/Bollinger/RSI/ADX/Volume + đánh dấu Entry/SL/TP/Exit + Equity/Drawdown/PnL bar charts).
- **Khởi động sau reboot:** Đã chốt chờ người dùng tự bấm Start; thêm màn hình xin quyền khi vừa vào app.
- **Thư viện thêm (chờ chốt):** Đề xuất phương án tối giản để build nhanh & ít lỗi:
  - Dùng **Compose Canvas thuần** để vẽ Candlestick/Equity/Drawdown/PnL chart (tùy biến cao, zoom/pan mượt, không phụ thuộc lib chart ngoài).
  - Dùng **Android Keystore (AES-GCM)** chuẩn + **DataStore Preferences** (thay vì `security-crypto` đã deprecated).
  - Dùng **Navigation Compose** có sẵn trong catalog.
  - Chỉ thêm **`androidx.biometric`** nếu bạn muốn bật khóa vân tay/PIN thực sự.
  - Tất cả dependency sẽ chốt trước khi bắt đầu code.

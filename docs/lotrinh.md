# Lộ trình nâng cấp BotFT (lotrinh.md)

Nguồn: `dexuatbot__2__c2acd44e.md` (lập ngày 29/12/2026, bao gồm cả đợt 2). Tài liệu này giữ nguyên toàn bộ nội dung kỹ thuật, mức kiểm chứng, điều kiện nghiệm thu và cổng kiểm định để triển khai đầy đủ theo đúng thứ tự ưu tiên.

---

## 0. Nguyên tắc cốt lõi

1. **Thứ tự bắt buộc:** Sửa lỗi (P0) → Đo cho đúng (P1) → Tìm lợi thế (P2) → Kiểm soát rủi ro đa lớp (P3) → Nâng cấp tốc độ, biểu đồ và giao diện.
2. **Không viết lại từ đầu:** Giữ kiến trúc multi-module Kotlin sạch (`:core:model`, `:core:common`, `:core:engine`, `:core:data`, `:core:designsystem`, `:feature:*`).
3. **Không khẳng định chắc chắn có lãi:** Mục tiêu là đo được kỳ vọng dương sau phí, trượt giá, funding và giới hạn chặt khoản lỗ khi không có lợi thế.
4. **LLM/AI chỉ hỗ trợ:** Không tự đặt lệnh, không nới stop, không tự áp dụng cấu hình khi mẫu OOS chưa đủ lớn.

---

## 1. Giai đoạn 1 — P0: Sửa toàn bộ lỗi nghiêm trọng trước khi dùng tiền thật

- [x] **P0-1. Tách URL WebSocket Binance USD-M (ngừng `/stream` và `/ws/<listenKey>` từ 23/04/2026)**
  - Tách 2 kết nối thị trường: `/public` (`bookTicker`) và `/market` (`kline`, `markPrice@1s`, `forceOrder`, `aggTrade`).
  - User data stream dùng `/private/ws?listenKey=...`.
  - Theo dõi trạng thái "im lặng" (staleness) **theo từng loại stream**, không gộp chung theo tin nhắn bất kỳ.
  - Hỗ trợ endpoint Testnet mới (`demo-fapi.binance.com` / `demo-fstream.binance.com`) bên cạnh URL cũ để tương thích (bật mặc định).

- [x] **P0-2. Giữ bất biến stop-loss chỉ tiến về phía có lợi**
  - Gom mọi nơi ghi `stopPrice` (`syncSlotPosition`, nhánh breakeven trong `manageSlot`, 2 nhánh partial TP, `applyAiWatchAdvice`) qua một hàm `tightenStopPrice(side, currentStop, candidateStop)` (`max` cho LONG, `min` cho SHORT).
  - Đã thêm unit test (`RoadmapSafetyTest.p0_2_tightenStopPriceIsStrictlyMonotonic`).

- [x] **P0-3. Xử lý khớp một phần (`PARTIALLY_FILLED`) tránh mở gấp đôi khối lượng**
  - `orderStatusInfo` trả về `executedQty` và `avgPrice`.
  - Trong `EntryExecutor` (và chase flow): hủy phần còn lại, chỉ gửi MARKET cho **khối lượng còn thiếu** (`targetQty - executedQty`).
  - Phần đã khớp tạo/cập nhật slot và gắn SL ngay lập tức (`RoadmapSafetyTest.p0_3_partialFillSendsOnlyRemainingQtyOnMarketFallback`).

- [x] **P0-4. Phân loại HTTP 408, `-1007`, 503 "Unknown error" là `Ambiguous`**
  - Trong `BinanceFuturesClient`: không xếp 408 / `-1007` / 503 vào `Rejected`.
  - Đối soát bằng `clientOrderId`, không gửi lại lệnh mù.

- [x] **P0-5. Chống halt giả vì một lỗi mạng thoáng qua**
  - Trong `TradingEngine.manage()` và `manageSlot()`: lỗi mạng tạm thời (`exchange.positions()` hoặc quản lý slot) → thử lại với counter; chỉ `halt()` khi lỗi lặp lại 3 lần liên tiếp hoặc vị thế xác nhận **không có SL**.
  - Gửi cảnh báo Telegram ngay khi halt (`RoadmapSafetyTest.p0_5_transientReconcileErrorsOnlyHaltOnThirdConsecutiveFailure`).

- [x] **P0-6. Cảnh báo trước giới hạn FGS 6 giờ của Android** *(đã bổ sung cảnh báo critical lúc 5h45m `PRE_TIMEOUT_WARN_MS`, heartbeat định kỳ, và action `Pause`/`Resume`/`Stop` trong thông báo).*

- [x] **P0-7. Không trộn nến khi đổi khung giờ đang chạy**
  - `MarketDataFeed` tự xóa/reset buffer khi `wsKey` (khung giờ) đổi.

- [x] **P0-8. User data stream tự nối lại với backoff**
  - `BinanceUserDataStream`: vòng reconnect tự động có exponential backoff, tạo `listenKey` mới khi `onFailure` hoặc keepalive lỗi.

- [x] **P0-9. Mặc định tắt tự nhận lệnh đặt tay (`fullAutoManageEnabled = false`)**
  - Khi người dùng chủ động bật: chỉ bảo vệ (đặt SL), **không** đóng bằng time-stop (`RoadmapSafetyTest.p0_9_externalSlotSkipsTimeStop`).
  - Gắn nhãn chiến lược `EXTERNAL` để không làm méo thống kê `TREND`.

- [x] **P0-10. Dời stop tránh lỗi `-4130` và xử lý `-2021`**
  - Ưu tiên STOP theo `quantity` (`protectWithQty`, kèm `positionSide` ở Hedge hoặc `reduceOnly=true` ở One-Way) để đặt mới, xác minh rồi mới hủy cũ; cập nhật lại `quantity` sau partial TP.
  - Fallback `-4130` (hủy cũ → đặt mới → rollback nếu lỗi) và xử lý `-2021` có kiểm soát (`RoadmapSafetyTest.p0_10_*`).
  - So sánh cả **khối lượng** khi kiểm tra khớp lệnh TP limit sau partial (mục 3.6).

- [x] **P0-11. Khởi tạo `peakEquity` đúng cho Testnet/Live**
  - Không dùng `paperBalance` (2000 USDT) làm đỉnh equity mặc định cho Testnet/Live; khởi tạo từ equity thật ở lần đọc đầu (`RoadmapSafetyTest.p0_11_uninitializedLiveEquityInitializesFromRealBalance`).
  - Hỗ trợ `adjustBaselineForCashflow()` và sửa `resetBaselineOffline` cho chế độ ngoài PAPER.

- [x] **P0-12. Đưa gọi AI và chờ khớp ra ngoài `engineMutex`** *(`TradingEngine.onCandleNonBlocking` chỉ giữ `stateMutex` ở pha kiểm tra/đặt chỗ/cập nhật ngắn; `entryAdvisor` và `EntryExecutor.execute` chạy hoàn toàn ngoài khóa; có test `UnifiedQuantTest.onCandleNonBlockingRunsAdvisorOutsideMutex`).*

- [x] **P0-13. Đóng khẩn cấp lúc bot tắt hoạt động minh bạch**
  - Gọi `refreshPositionMode()` trước khi đóng, trả báo cáo từng vị thế và đọc lại để xác nhận đã phẳng.

- [x] **P0-14. Bảo toàn file state hỏng**
  - `AtomicStateStore.load`: sao lưu file lỗi (`.corrupt.<ts>`), khởi động ở trạng thái **HALT** và gửi cảnh báo Telegram critical.

- [x] **Sửa râu nến cũ của `PaperExchange` (mục 2.4)**
  - Chỉ xét nến phát sinh **sau** thời điểm đặt lệnh bảo vệ (`RoadmapSafetyTest.paperExchange_staleCandleWickDoesNotStopOutNewPosition`).

---

## 2. Giai đoạn 2 — P1: Đo cho đúng & Hợp nhất Backtest

- [x] **2.1. Đồng bộ Backtest với `TradingEngine`** *(đã thêm `SimulatedExchange` với đồng hồ giả, kiểm tra khớp maker phải xuyên giá `cross-through`, SL trước TP không lookahead, tính funding, và `UnifiedBacktestRunner` chạy trực tiếp qua `TradingEngine` thật; có test trong `UnifiedQuantTest`).*
- [x] **2.2. Chống overfitting và sửa các chỉ số làm đẹp giả** *(tải bù đầu/đuôi nến, 60/20/20, `combosTested`, tắt auto-apply AI Auto Tuner, bỏ nhân hệ số giả `ShadowPaperArena`, ngưỡng `AiMemoryManager` 30 lệnh, `closedTradeEquities`).*
- [x] **2.3 & 3.7. Nhật ký tín hiệu & lệnh bị bỏ qua (`SignalAuditRecord`, ablation `BacktestExitMode`, mở rộng CSV `funding_usdt`, `expected_price`, `slippage_pct`, `regime`).**
- [x] **2.4. Sửa nguồn sai số liệu** *(ghép nến theo timestamp, SL trước time-stop, cộng `FUNDING_FEE`, chia cửa sổ `userTrades` 6 ngày).*

---

## 3. Giai đoạn 3 — P2: Mô hình phí, khung giờ, định tuyến chế độ & bộ lọc

- [x] **3.1. Tách `winRoundTripCost` và `lossRoundTripCost`** *(sizing/breakeven/`costR` dùng `lossRoundTripCost`).*
- [x] **3.2. Mặc định 15m, kiểm tra ràng buộc TP/Partial/BE (`validateConstraints()` hiển thị cảnh báo trong Settings).**
- [x] **3.3. Ma trận `RegimeRouter` rõ ràng + hysteresis (`HIGH_VOL` mặc định đứng ngoài).**
- [x] **3.4–3.5. Sàng lọc chiến lược & nguồn lợi thế** *(đã hoàn thiện `PerformanceScreener` với khoảng tin cậy 95% CI theo `Strategy × Symbol × Interval × Regime`, gắn nhãn `CHƯA ĐỦ MẪU` / `GIỮ` / `THEO DÕI` / `TẮT` trực tiếp trên màn hình Lịch sử; phần kiểm chứng dài hạn 4–8 tuần ngoài đời vẫn cần dữ liệu chạy thật).*
- [x] **3.6. Chi tiết thực thi** *(`nextFundingTimeMs` thật từ sàn, blackout vĩ mô UTC, khớp TP limit theo cả loại/giá/khối lượng).*

---

## 4. Giai đoạn 4 — P3: Rủi ro đa lớp & Vận hành thương mại

- [x] Hiển thị **rủi ro thực tế sau mọi trần** (`effectiveRiskPct`) và cảnh báo lệch cấu hình.
- [x] Giới hạn rủi ro danh mục theo **beta BTC** (`InstitutionalRisk.computeBetaVsBtc`, `computeBetaMap`, `checkBetaWeightedRiskCap`, `maxPortfolioBetaRiskPct` — chặn dồn altcoin tương quan cùng chiều).
- [x] Ngắt mạch ngày/tuần **3 bậc** + giới hạn tuần (`maxWeeklyLossPct`).
- [x] Khóa riêng cặp/chiến lược sau chuỗi SL (`symbolCooldowns`, `strategyCooldowns`).
- [x] Từ chối lệnh theo khoảng cách thanh lý (`InstitutionalRisk.estimatedLiquidationDistancePct`, `checkLiquidationBuffer`, `minLiquidationBufferRatio`).
- [x] Heartbeat + giám sát định kỳ mọi vị thế đều có SL (`missingSlSymbols`).
- [x] **Điều khiển Telegram 2 chiều** (polling `getUpdates`, khóa theo `chatId`): `/status`, `/pause`, `/resume`, `/closeall`.

---

## 5. Giai đoạn 5 — Giao diện, Điều hướng, Tốc độ cập nhật & Biểu đồ

### 5.1. Theme, Typography & Ngôn ngữ (Mục 8.1–8.2)
- [x] Palette chuẩn: nền `#0B0E14`, mặt nổi `#151B26`, chữ chính `#F1F5F9`, phụ `#9AA8BC`, lãi `#00D084`, lỗ `#FF4D6A`, thao tác/chọn `#4DA3FF`, cảnh báo `#F5A623` (`Purple`/`Cyan` alias trung tính/xanh).
- [x] Thang chữ 5 bậc: `30 / 20 / 16 / 14 / 12sp`, bật `tnum` cho số (`StatusPill` >= `12.sp`).
- [ ] Đưa toàn bộ chuỗi cứng còn lại (vi/en) vào `BotStrings`.
- [x] Touch target tối thiểu `48.dp` cho các nút thao tác chính và biểu đồ fullscreen.

### 5.2. Điều hướng & Trang chủ (Mục 8.3–8.4)
- [x] Gom về 4 tab chính (`Trang chủ · Thị trường · Lịch sử · Cài đặt`); `AI Control Center` ở header Trang chủ, `Backtest`/`Logs` ở đầu Lịch sử, `Vị thế` từ Trang chủ, `Quyền` trong Cài đặt.
- [x] Thanh tiến độ vị thế `PositionRangeBar` (SL/BE → Giá vào → Mark → TP) hiển thị trên Trang chủ & Vị thế.
- [x] Nút Đóng khẩn cấp **giữ 2 giây** có thanh tiến độ (`HoldToConfirmEmergencyButton`) kèm hộp thoại liệt kê vị thế sẽ đóng.
- [x] Chế độ Cài đặt **Cơ bản / Nâng cao** (`basicSettingsMode` — màn hình Cơ bản gọn gồm Mode, 3 Preset rủi ro, trần margin USDT, ngôn ngữ).
- [x] Dải đỏ trên đầu khi chế độ `LIVE`.
- [x] Banner vị thế thiếu SL ghim đầu trang kèm nút `Set SL` 1 chạm.
- [x] Banner Halt nói rõ lý do và nút gỡ xác nhận ngay tại chỗ (`ConfirmClearHalt`).
- [x] Hộp thoại Đóng tất cả liệt kê các vị thế sẽ đóng trước khi xác nhận.
- [x] Bóng nổi AI mặc định `OFF` (`AiOverlayMode.OFF`).
- [x] Cài đặt có công tắc chọn endpoint Demo mới (`demo-fapi.binance.com`) và hiển thị cảnh báo `validateConstraints()`.

### 5.3. Tốc độ cập nhật & Biểu đồ (Mục 9)
- [x] Luồng giá trực tiếp (`livePrices` + `livePricesUpdatedMs`, gộp ~350 ms) chạy khi mở app nhờ `LifecycleEventObserver` (`setUiVisible`).
- [x] Engine xử lý sự kiện nến `isClosed` qua `onClosedCandle` đánh thức vòng lặp ngay lập tức.
- [x] Hiển thị độ tươi giá (làm mờ khi >5s cũ).
- [x] Sửa lỗi thu phóng (`visibleCountF` Float) và kéo (`panOffsetF` chặn hai đầu) + double-tap reset.
- [x] Biểu đồ đa khung (`1m, 3m, 5m, 15m, 30m, 1h, 4h, 1d`) độc lập với khung bot, tải 500–1.200 nến, cache Room, kéo mép trái tải thêm.
- [x] `CrosshairHeaderStrip` trên đầu, vạch Vào/SL/TP kèm `%` và `R`, đếm ngược đóng nến, nút toàn màn hình; phần AI đưa vào ngăn kéo gập mặc định.

---

## 6. Cổng kiểm định trước khi chạy Live (Mục 6)

- Walk-forward ngoài mẫu: `>= 200` lệnh, `Profit Factor >= 1.2` sau phí, funding và trượt giá.
- Vẫn dương khi phí và trượt giá tăng `+50%`.
- Không phụ thuộc vào 1 symbol, 1 tháng hay vài lệnh lớn.
- Drawdown Monte Carlo p95 nằm trong mức chấp nhận được.
- Testnet/Paper chạy liên tục `>= 4–8 tuần`, kết quả nằm trong biên backtest dự báo.
- Live bắt đầu bằng vốn nhỏ chấp nhận mất được, rủi ro `<= 0.25%`/lệnh; chỉ tăng sau `>= 100` lệnh thật đạt kỳ vọng.

---

## 7. Đã hoàn thiện bổ sung từ `dexuatcaitien.md`

- [x] Preset **Vốn nhỏ (`SMALL_CAPITAL`)** kèm xem trước diff cũ/mới, xác nhận, nút **Khôi phục cũ**, tự xóa `activeScenarioPreset` khi sửa tay.
- [x] Bổ sung khung thời gian **30m → 4h**, mở chọn đầy đủ `1m / 5m / 15m / 30m / 1h / 4h`, thêm `maxCostROverride` (`0.15` cho vốn nhỏ) và `skipIfSlExceedsCap`.
- [x] Khóa cứng hệ số `riskScale` của LLM trong khoảng `0.5..1.0` (không bao giờ tăng vốn quá 1.0x) và fallback `0.5x` khi `AiContextBiasCache` stale/chưa có dữ liệu.
- [x] Hỗ trợ cặp hợp đồng `USDC` bên cạnh `USDT` trong webhook parser và bộ nhớ AI.
- [x] Mở rộng `SignalAuditRecord` (ATR, ADX, RSI, costR, SL/TP, funding, spread, OI, taker ratio, AI allowed/latency/reason), xuất CSV từ Lịch sử (`Journal`), và thẻ tổng hợp nghiên cứu tuần (`AiResearchDigest`, ngưỡng `>= 30` mẫu).
- [x] Thiết kế lại **Floating AI Overlay** thành Bottom Sheet 2 nấc (`60%` / `92%`, Side Panel khi màn hình rộng/ngang), nền đặc `0.96f`, chữ `13sp/11sp`, menu `⋮` kèm xác nhận trước khi ẩn, banner Reset Breaker chỉ hiện khi ngắt, tự mở tab Đề xuất khi có thẻ chờ duyệt, chat smart-scroll + `↓ Tin mới` + multiline Send + xóa chat + tap copy + retry + markdown bold/code.

## 8. Mục để sau (Chưa triển khai ngay — Mục 4)

- [ ] **ML chấm điểm tín hiệu (LightGBM / ONNX):** Chỉ xem xét khi đã thu thập đủ dữ liệu journal sạch (`>= 500–1.000` tín hiệu đã gán nhãn) để tránh overfitting trên mẫu nhỏ.
- [ ] **Thử nghiệm Shadow 20–30 nến chuẩn hóa ATR (200 tín hiệu):** Để sau khi dữ liệu `SignalAuditRecord` tích lũy đủ chu kỳ đa chế độ thị trường.
- [ ] **Tách dịch vụ chạy 24/7 lên VPS:** Chỉ làm khi đã vượt cổng kiểm định Testnet/Paper 4–8 tuần và cần độ sẵn sàng máy chủ độc lập với Android.


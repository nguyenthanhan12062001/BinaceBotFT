# Đề xuất nâng cấp BotFT: tăng cơ hội có lãi và giữ rủi ro trong tầm kiểm soát

Ngày lập: 29/12/2026. Phạm vi: toàn bộ source code trong file zip, đối chiếu với `docs/CODEBASE_MAP.md`. Bổ sung đợt 2 cùng ngày: các mục P0-10 đến P0-14, 2.4, 3.7.

## 0. Kết luận trước

1. **Chưa nên chạy Live.** Có lỗi làm mất dữ liệu thị trường, nới stop-loss ngoài ý muốn, có thể mở gấp đôi khối lượng, khiến stop trên sàn không dời được (P0-10) và chặn mọi lệnh mới với tài khoản nhỏ (P0-11).
2. **Chưa thể biết bot có lãi hay không.** Backtest đang mô phỏng một bot khác với bot chạy thật, còn Paper có thể cắt lỗ bằng râu nến xảy ra trước khi vào lệnh.
3. **Nền tảng tốt:** engine thuần Kotlin tách riêng, có state machine, đặt SL/TP mới và xác minh rồi mới hủy cũ, sizing theo rủi ro, có phí và funding. Không cần viết lại.
4. **Thứ tự đúng:** sửa lỗi → đo cho đúng → tìm lợi thế → mới thêm tính năng "thông minh".

Không bot nào, kể cả bot thương mại, bảo đảm có lãi. Mục tiêu khả thi là: biết chắc chiến lược có kỳ vọng dương sau phí hay không, và giới hạn được khoản lỗ khi nó không có.

### Mức độ kiểm chứng

| Ký hiệu | Nghĩa |
|---|---|
| **[Đã tái hiện]** | Biên dịch `core:model`, `core:common`, `core:engine` và chạy thử trên sàn giả lập |
| **[Đọc code]** | Suy ra từ code, chưa chạy (phần `core:data` và app cần Android SDK) |
| **[Tài liệu]** | Đối chiếu tài liệu chính thức, chưa kết nối thử tới Binance |

46/46 unit test có sẵn của engine đều pass (đợt 1), nhưng chúng không phủ các tình huống dưới đây. Đợt 2 tái hiện thêm P0-10, P0-11 và lỗi râu nến Paper. Mình chưa build APK, chưa chạy trên điện thoại và chưa backtest trên dữ liệu thật.

---

## 1. P0: lỗi phải sửa trước khi dùng tiền thật

### P0-1. URL WebSocket đã bị Binance gỡ **[Tài liệu + Đọc code]**
- `BinanceWebSocketClient.kt:124-142` gộp kline, markPrice, bookTicker, forceOrder vào `wss://fstream.binance.com/stream`. `BinanceUserDataStream.kt:115-116` dùng `/ws/<listenKey>`.
- Theo [thông báo của Binance](https://developers.binance.com/en/docs/products/derivatives-trading-usds-futures/websocket-market-streams/Important-WebSocket-Change-Notice), URL cũ ngừng từ **23/04/2026**. Kết nối chưa chuyển chỉ còn nhận dữ liệu nhóm `/public`.
- Hậu quả dự kiến: bookTicker vẫn chạy nên app tưởng WS còn sống, trong khi kline, markPrice, thanh lý và sự kiện khớp lệnh im lặng. Tín hiệu trễ (chỉ lấy qua REST khi nến quá hạn 15 giây) và bộ lọc dòng thanh lý không còn tác dụng.
- Sửa: tách 2 kết nối `/public` (bookTicker) và `/market` (kline, markPrice, forceOrder); user data dùng `/private`. Theo dõi "im lặng" **theo từng loại stream**, không theo tin nhắn bất kỳ.
- Testnet: tài liệu hiện ghi [`demo-fapi.binance.com` và `demo-fstream.binance.com`](https://developers.binance.com/docs/derivatives/usds-margined-futures/general-info); app còn dùng `testnet.binancefuture.com`.

### P0-2. Stop đã siết bị trả về mức cũ **[Đã tái hiện]**
- `syncSlotPosition` (`TradingEngineSupport.kt:38-46`) tính lại `stopPrice` từ kế hoạch ban đầu mỗi khi giá đổi.
- Kết quả chạy thử:
  - AI `TIGHTEN_TRAIL` đưa stop 99 → 100,09; giá nhích 0,01 thì sàn bị đặt lại **99**.
  - Trailing stop đang ở 101,69; ATR tăng thì stop **lùi về 100,77**.
- Sửa: gom mọi chỗ ghi `stopPrice` vào một hàm giữ bất biến "stop chỉ được tiến về phía có lợi" (`max` cho LONG, `min` cho SHORT). Ngoài `syncSlotPosition`, nhánh breakeven trong `TradingEngine.manageSlot` và hai nhánh chốt một phần cũng ghi đè trực tiếp. Thêm 2 unit test cho hai tình huống trên.

### P0-3. Khớp một phần có thể thành gấp đôi khối lượng **[Đã tái hiện]**
- `EntryExecutor.kt` chỉ đọc trạng thái lệnh, không đọc `executedQty`. Lệnh limit `PARTIALLY_FILLED` bị hủy rồi gửi **MARKET đủ 100% khối lượng** (chạy thử: `[LIMIT qty=1, MARKET qty=1]`). Luồng đuổi giá (chase) có cùng kiểu lỗi.
- Nếu không fallback, slot bị xóa trong khi phần đã khớp vẫn nằm trên sàn, chưa có SL cho đến vòng quản lý sau.
- Sửa: `orderStatus` trả về cả `executedQty`; chỉ gửi phần còn thiếu; phần đã khớp phải thành slot và gắn SL ngay.

### P0-4. Timeout HTTP 408 bị coi là "sàn từ chối" **[Đọc code + Tài liệu]**
- `BinanceFuturesClient.kt:468` xếp mọi mã 4xx vào `Rejected`, nên slot bị xóa. Với 408 (timeout chờ backend), lệnh có thể đã được nhận.
- Sửa: 408, mã `-1007` và 503 "Unknown error" là `Ambiguous`; đối soát bằng `clientOrderId`, không gửi lại.

### P0-5. Một lỗi mạng thoáng qua làm dừng cả bot **[Đọc code]**
- `TradingEngine.kt:123-127`: bất kỳ exception nào khi quản lý slot đều gọi `halt()`, và phải gỡ bằng tay. Trên mạng di động, bot chạy đêm dễ "chết" mà không ai biết.
- Sửa: lỗi mạng thì thử lại có backoff; chỉ halt khi lỗi lặp nhiều lần hoặc vị thế **không có SL**. Gửi Telegram ngay khi halt.

### P0-6. Android dừng bot sau 6 giờ
Bạn đã có cách giải quyết, nên mục này nằm ngoài phạm vi. Heartbeat và cảnh báo khi halt vẫn đáng làm (mục 4).

### P0-7. Đổi khung giờ khi đang chạy làm trộn nến **[Đọc code]**
- `MarketDataFeed.kt` lưu buffer theo symbol, không theo interval, và `startWebSocketFor` không xóa buffer. AI Tuner hoặc người dùng đổi 5m → 15m thì nến 15m được nối vào chuỗi 5m.
- Sửa: khóa buffer theo `symbol + interval`, hoặc reset khi `wsKey` đổi.

### P0-8. User data stream không tự nối lại **[Đọc code]**
- `onFailure` chỉ ghi log; keepalive lỗi thì `break` dù log nói "sẽ tạo listenKey mới".
- Sửa: vòng reconnect có backoff, tạo listenKey mới.

### P0-9. Mặc định tự nhận quản lý cả lệnh bạn đặt tay **[Đọc code]**
- `fullAutoManageEnabled = true` mặc định. Bot gắn SL/TP cho vị thế lạ và có thể đóng nó bằng time-stop. Lệnh nhận về còn bị ghi nhãn `TREND`, làm sai thống kê.
- Đề xuất: mặc định **tắt**; khi bật thì chỉ bảo vệ (đặt SL), không time-stop; thêm nhãn `EXTERNAL`.

### P0-10. Dời stop có thể bị Binance từ chối (-4130) **[Đã tái hiện trên sàn giả + Nguồn cộng đồng]**
- `verifyAndProtectSlot` đặt STOP mới **trước** khi hủy STOP cũ, cả hai dùng `closePosition=true`.
- Nhiều dự án báo Binance [không cho hai lệnh conditional `closePosition` cùng chiều](https://github.com/tinhha7949/telegram-future-bot/pull/135) (mã -4130). Mình chưa thử trên Binance thật.
- Chạy engine với sàn giả áp ràng buộc này: giá lên 102, app ghi stop 101,23 nhưng sàn **vẫn giữ 99**, bot vào Safety Halt.
- Hậu quả nếu đúng: breakeven, trailing và `TIGHTEN_TRAIL` đều không tới được sàn; mỗi lần dời là một lần halt. `PaperExchange` cho đặt trùng nên Paper không lộ lỗi.
- Sửa: thử trên Testnet trước. Hướng ưu tiên là STOP theo `quantity` (kèm `positionSide`, hoặc `reduceOnly` ở One-way) để đặt mới, xác minh, rồi hủy cũ; nhớ cập nhật khối lượng sau partial. Hướng còn lại là hủy rồi đặt, có rollback, chấp nhận một khoảng ngắn không có stop.
- Cùng đường code: giá đã vượt mức stop mới thì sàn từ chối (-2021), cũng dẫn tới halt. Nên đóng lệnh hoặc giữ stop cũ.

### P0-11. Đỉnh equity mặc định 2000 USDT chặn lệnh trên Testnet/Live **[Đã tái hiện]**
- State mới lấy `peakEquity = paperBalance` (2000) cho **mọi** chế độ; `account()` chỉ nâng đỉnh, không hạ.
- Tài khoản 100 USDT bị tính drawdown 95%: `blockReason = max drawdown limit reached`. Với cấu hình mặc định, mọi tài khoản dưới khoảng 1880 USDT không mở được lệnh.
- Tạm tránh: bấm reset baseline **khi bot đang chạy**. Reset lúc bot tắt (`resetBaselineOffline`) lấy số dư Paper nên vẫn sai.
- Sửa: với Testnet/Live, khởi tạo đỉnh từ equity thật ở lần đọc đầu; hiệu chỉnh khi nạp/rút.

### P0-12. Vào lệnh làm đứng vòng bảo vệ vị thế **[Đọc code]**
- `runLoop` giữ `engineMutex` suốt `onCandle`, gồm gọi AI duyệt lệnh và chờ khớp maker (tới khoảng 12 giây, có chase). Vòng Position Guard dùng cùng khóa.
- Trong lúc đó trailing, time-stop và kiểm tra SL của các vị thế khác đều dừng. Phần khớp sớm của lệnh mới cũng chưa có SL.
- Giá dùng để tính size và SL/TP được lấy trước khi gọi AI, nên có thể đã cũ.
- Sửa: gọi AI và chờ khớp ngoài khóa; chỉ khóa khi đọc/ghi state; kiểm tra lại giá và giới hạn rủi ro ngay trước khi gửi lệnh.

### P0-13. Đóng khẩn cấp lúc bot tắt có thể thất bại im lặng **[Đọc code]**
- `buildClient` không gọi `setup()`, nên `isHedgeMode` luôn là `true`. Với tài khoản đang ở One-way (khi bot không chuyển được sang Hedge), lệnh đóng gửi sai `positionSide`.
- `emergencyCloseAll` bọc `runCatching` và không báo lỗi.
- Sửa: đọc position mode trước khi đóng, báo kết quả từng vị thế, đọc lại để xác nhận đã phẳng.

### P0-14. File state hỏng thì bị thay bằng state trắng **[Đọc code]**
- `AtomicStateStore.load` lỗi parse thì trả state mới, không log: mất halt, cooldown, mốc lỗ ngày và kế hoạch SL của slot.
- Sửa: giữ lại file lỗi, khởi động ở trạng thái HALT và báo Telegram.

---

## 2. P1: đo cho đúng (điều kiện để nói đến lợi nhuận)

### 2.1 Backtest khác bot thật

| Điểm lệch | Live | Backtest | Mức kiểm chứng |
|---|---|---|---|
| Chọn tín hiệu | `RegimeRouter` (bật mặc định) | Đếm phiếu đơn giản | Đọc code |
| Rủi ro mỗi lệnh (config mặc định, SL 0,5%) | **0,054%** vì bị chặn ở 5% margin × 2x | 0,5% | Live: đã tái hiện |
| Giới hạn lỗ ngày, drawdown, tổng rủi ro | Có | Không | Đọc code |
| Khớp lệnh maker | Có thể không khớp | Luôn khớp ở giá đóng nến | Đọc code |
| Trailing trong nến | Theo thời gian thực | Dời stop bằng `high/close` rồi xét lại chính nến đó | Đọc code |
| VWAP phiên | Chỉ 180–200 nến (1m ≈ 3 giờ) | Cả ngày UTC | Đọc code |

Hệ quả: lợi nhuận và drawdown backtest không dùng để dự đoán live được. Riêng sizing lệch khoảng 9 lần.

**Sửa (quan trọng nhất trong cả tài liệu):** backtest phải chạy chính `TradingEngine` với một `SimulatedExchange` và đồng hồ giả. Cùng một code đường vào, sizing, thoát lệnh, giới hạn rủi ro. `PaperExchange` là điểm xuất phát tốt, cần thêm: maker chỉ khớp khi giá **đi xuyên qua** giá đặt, khớp một phần, độ trễ, funding. Hiện Paper cho limit khớp ngay lập tức nên cũng lạc quan.

### 2.2 Lỗi và phương pháp làm kết quả đẹp giả

- **Cache nến thiếu dữ liệu** (`RuntimeSupport.kt:loadCandlesForBacktest`): nếu cache chỉ có đoạn gần đây, app chỉ tải tiếp từ nến cuối, không tải phần cũ. Chọn 30 ngày có thể chỉ chạy trên 1 ngày mà không báo. **[Đọc code]** → tải bù cả đầu chuỗi, hiển thị khoảng ngày thực tế.
- **Grid search xếp hạng bằng chính Out-of-Sample**, nên OOS không còn là ngoài mẫu. → chia 3 phần: train, validation, test khóa kín.
- **"Walk-forward"** hiện chỉ cắt một chuỗi kết quả thành 3 đoạn. → walk-forward thật: tối ưu trên cửa sổ trước, đo trên cửa sổ sau, trượt dần.
- **AI Auto Tuner tự đổi cấu hình** dựa trên tối đa vài ngày dữ liệu, OOS chỉ cần ≥3 lệnh và PF ≥ 1,10. Đó là nhiễu. → tắt tự áp dụng; yêu cầu ≥100 lệnh OOS.
- **Shadow Arena không phải so sánh thật** (`QuantLab.kt:131-141`): nó nhân PnL của cùng một lệnh với hệ số, preset Runner được ×1,35 khi lãi và ×1,10 khi lỗ. → bỏ, hoặc chạy 3 engine paper độc lập.
- **Trọng số học từ 3 lệnh** (`AiMemoryManager.refreshWeightsCache`) → nâng lên ≥30–50 lệnh, co về 1,0 khi mẫu nhỏ.
- **Equity-curve sizing** lấy 30 mẫu equity của vòng lặp (vài phút), không phải 30 lệnh. → tính theo equity sau mỗi lệnh đóng.

Số lần thử cấu hình càng nhiều thì càng dễ gặp một kết quả đẹp do may mắn; xem [Bailey và López de Prado về overfitting](https://www.davidhbailey.com/dhbpapers/overfit-tools-at.pdf). Nên ghi lại số tổ hợp đã thử cùng mỗi kết quả.

### 2.3 Nhật ký đủ để phân tích
(Xem thêm 2.4 về số liệu đang sai.)

Ghi cho mỗi tín hiệu (kể cả bị bỏ qua): lý do, chế độ thị trường, giá dự kiến và giá khớp, trượt giá, phí, funding, MFE/MAE, kết quả theo R. Báo cáo theo chiến lược × symbol × khung giờ × chế độ, kèm khoảng tin cậy.

### 2.4 Thêm các nguồn sai số liệu
- **Paper dùng râu nến cũ [Đã tái hiện]:** `PaperExchange` so SL/TP với `high/low` của cả nến gần nhất. Vào LONG ở 100, SL 99, nến trước đó có đáy 97,5: vị thế bị đóng ngay dù giá vẫn 100. → chỉ xét giá phát sinh sau thời điểm đặt lệnh bảo vệ. Sửa xong mới dùng Paper làm bằng chứng.
- **Backtest nhiều cặp ghép nến theo chỉ số, không theo thời gian [Đọc code]:** `series[i]` của mọi symbol được coi là cùng lúc. Một cặp thiếu nến là lệch, có thể nhìn thấy tương lai. → ghép theo timestamp.
- **Time-stop được xét trước SL trong nến [Đọc code]:** nến đã chạm SL vẫn có thể thoát ở giá đóng tốt hơn.
- **PnL live thiếu funding [Đọc code]:** `tradeResult` chỉ cộng `userTrades`. → lấy thêm income `FUNDING_FEE`.
- **Vị thế giữ quá 7 ngày [Đọc code + Tài liệu]:** truy vấn chỉ gửi `startTime`, còn [`userTrades` giới hạn cửa sổ 7 ngày](https://developers.binance.com/docs/derivatives/usds-margined-futures/trade/rest-api/Account-Trade-List), nên có thể không thấy lệnh đóng và halt. Phải sửa trước khi thử chiến lược 1h/4h.

---

## 3. P2: tăng cơ hội có lãi

Mọi mục ở đây là **giả thuyết phải qua cổng kiểm định (mục 6)**, chưa phải cải thiện đã được chứng minh.

### 3.1 Mô hình phí đang đánh giá thấp lỗ **[Đã tái hiện]**
Bot giả định phí khứ hồi 0,04% (maker vào, maker ra). Lệnh thua thoát bằng `STOP_MARKET` nên thực tế khoảng **0,08%** (0,02 + 0,05 + trượt 0,01).
- Stop "hòa vốn" đặt ở entry + 0,04% nên vẫn lỗ.
- Bộ lọc `costR` lỏng hơn ý định.
- Sửa: tách `winCost` và `lossCost`; dùng `lossCost` cho sizing, breakeven, `costR`. Đo trượt giá thật theo từng symbol.

### 3.2 Khung 1m chịu phí nặng
Ví dụ SL = 0,4%, phí theo mục 3.1, lệnh Trend, chưa tính partial/trailing:

| Khung | TP theo R | Tỷ lệ thắng tối thiểu để hòa vốn |
|---|---|---|
| 1m | 1,31R | ~50% |
| 5m | 1,64R | ~44% |
| 15m | 2,08R | ~38% |

- Đề xuất: mặc định **15m** (thử thêm 1h). Coi `SCALP_HIGH_WR` là thử nghiệm, chỉ cho Paper: preset này có RR 1,0, breakeven và partial ở 0,65R, tới 48 lệnh/ngày.
- Ở 1m mặc định, TP = 1,31R nên mốc partial 1,5R **không bao giờ đạt**. Cần kiểm tra ràng buộc `breakevenR < partialR < TP_R` khi lưu cấu hình.
- Tỷ lệ thắng cao không đồng nghĩa có lãi. Chỉ số cần tối ưu là kỳ vọng theo R sau phí.

### 3.3 Bộ định tuyến chế độ gần như không lọc **[Đã tái hiện]**
Ngưỡng là 0,55 (1m: 0,42), còn trọng số thấp nhất hầu hết ≥ 0,55. Khi chưa có trọng số học từ lịch sử, một chiến lược đơn lẻ luôn qua, trừ Mean Reversion khi biến động cao.
- Sửa: ma trận cho phép rõ ràng, ví dụ TRENDING chỉ Trend/Momentum; SIDEWAY chỉ Mean Reversion/VWAP; HIGH_VOL mặc định đứng ngoài.
- Thêm vùng đệm (hysteresis) và dùng ADX của khung lớn để chế độ không đổi liên tục.

### 3.4 Ít chiến lược hơn, chất lượng hơn
- Hiện bật 6/7 chiến lược cùng lúc. Nhiều chiến lược dùng chung RSI/EMA/BB nên "đồng thuận" không phải bằng chứng độc lập.
- Backtest từng chiến lược × symbol × khung bằng engine mới, **tắt mọi tổ hợp không có kỳ vọng dương ngoài mẫu**.
- Đừng kỳ vọng nhiều ở tín hiệu chỉ báo đơn lẻ. Một [bản thảo arXiv 2026](https://arxiv.org/pdf/2607.20093) không tìm thấy họ tín hiệu phổ biến nào có lợi thế bền sau phí (khác thị trường và khung thời gian với bot này, nên chỉ để tham khảo).

### 3.5 Nguồn lợi thế nên thử thêm
1. **Theo xu hướng khung lớn (1h/4h)** trên vài cặp thanh khoản cao, giữ lâu, ít lệnh, trailing theo ATR.
2. **Momentum chéo:** xếp hạng 10–20 cặp, ưu tiên mạnh nhất cho LONG, yếu nhất cho SHORT. Tận dụng được `SmartSymbolScanner`.
3. **Funding/basis arbitrage trung tính giá** (đã có `FundingArbitrageScanner`). Cần cả chân spot, quản lý ký quỹ hai phía; lợi suất thay đổi và vẫn có rủi ro.
4. **Meta-labeling:** mô hình nhỏ (logistic hoặc gradient boosting) ước lượng xác suất thắng của tín hiệu đã có, dùng để **bỏ lệnh hoặc giảm size**. Chỉ làm khi đã có vài trăm đến vài nghìn mẫu sạch.

### 3.6 Chi tiết khác
- `checkFundingWindowGuard` giả định funding mỗi 8 giờ. Một số cặp có chu kỳ 4 hoặc 1 giờ → dùng `nextFundingTime` từ sàn.
- Lịch sự kiện cố định (FOMC, CPI): ngừng mở lệnh trước và sau, không cần AI.
- Trên Binance, TP một phần đang gửi lệnh **MARKET** (taker) dù bật maker TP, vì `BinanceFuturesClient` không ghi đè `partialTakeProfit`. Backtest và mô hình phí cần tính đúng như vậy, hoặc làm lệnh limit có xác nhận khớp.
- Sau partial, lệnh TP limit cũ giữ nguyên khối lượng vì việc so khớp chỉ xét loại và giá → so cả khối lượng.

### 3.7 Đo xem bộ lọc và cách thoát lệnh có đáng giữ không
Đây là cách tăng lợi nhuận rẻ nhất: dùng chính tín hiệu đang có.
- **Ghi cả lệnh bị bỏ qua** và kết quả giả định của nó. Bot có nhiều bộ lọc (BTC macro, funding, spread, orderflow, RS, AI, cooldown) nhưng chưa biết cái nào chặn lệnh xấu, cái nào chặn lệnh tốt.
- **Tắt từng bộ lọc một** trong backtest (ablation); bỏ cái không cải thiện kỳ vọng ngoài mẫu.
- **So các kiểu thoát trên cùng tập điểm vào:** TP cố định, chỉ trailing, có/không partial, time-stop 14 nến và 30 nến.
- **Đo lệnh maker bị lỡ:** lệnh không khớp thường là lúc giá chạy đúng hướng. So kỳ vọng của nhóm khớp và nhóm lỡ trước khi quyết định maker hay taker.
- **Chưa nới trần margin** để "tăng lãi": nó nhân cả lãi lẫn lỗ. Chỉ nâng sau khi qua cổng ở mục 6.

---

## 4. P3: rủi ro trong tầm kiểm soát

| Lớp | Hiện có | Đề xuất |
|---|---|---|
| Mỗi lệnh | `riskPerTrade` + trần margin | Hiển thị **rủi ro thực tế sau mọi trần**; cảnh báo khi lệch cấu hình |
| Danh mục | Tổng rủi ro, số lệnh cùng chiều, tương quan | Giới hạn theo "beta BTC"; 3 lệnh LONG altcoin gần như là một lệnh |
| Ngày/tuần | Lỗ ngày 1%, drawdown 6% (chỉ chặn lệnh mới) | 3 bậc: giảm nửa size → ngừng mở → đóng hết và khóa; thêm giới hạn tuần |
| Theo cặp/chiến lược | Cooldown toàn cục | Khóa riêng cặp hoặc chiến lược sau chuỗi SL (kiểu StoplossGuard của Freqtrade) |
| Thanh lý | Cảnh báo khoảng cách | Từ chối lệnh nếu SL không nằm xa giá thanh lý một biên an toàn |
| Vận hành | Safety Halt | Watchdog bên ngoài: mất heartbeat thì báo Telegram; kiểm tra định kỳ mọi vị thế đều có SL |
| Khóa API | Android Keystore | Chỉ quyền Futures, **tắt rút tiền**, whitelist IP (khi có IP cố định) |

Giữ đòn bẩy 2–3x và Isolated margin. Không thêm martingale hay DCA gồng lỗ: chúng tạo tỷ lệ thắng đẹp và thua lỗ rất lớn ở đuôi.

---

## 5. Để ngang tầm bot thương mại

| Năng lực | BotFT | Cần làm |
|---|---|---|
| Nhiều chiến lược, lọc chế độ, trailing, partial | Có | Sửa P0, P2 |
| Paper, Testnet, Live | Có | Paper sát thực tế hơn |
| Backtest tin cậy (cùng engine, chống nhìn trước) | Chưa | Mục 2 |
| Tối ưu tham số có walk-forward | Chưa thật | Mục 2.2 |
| Chạy 24/7 | Bạn tự xử lý | Heartbeat, watchdog |
| Điều khiển từ xa | Một chiều (thông báo) | Lệnh Telegram: trạng thái, tạm dừng, đóng hết |
| Cảnh báo và giám sát | Cơ bản | Heartbeat, báo cáo ngày, độ trễ, tỷ lệ khớp maker |
| Grid | Chỉ lập kế hoạch (`GridBotPlanner`) | Để sau; rủi ro cao khi thị trường có xu hướng |

**Về AI/LLM:** giữ đúng nguyên tắc trong `docs/AI_INTEGRATION_PROPOSALS.md`: LLM không đặt lệnh, không nới stop. Dùng cho đọc tin, tóm tắt, soát lịch sử lệnh. Đo giá trị bằng cách so A/B có và không có bộ lọc AI; không chứng minh được thì tắt. Trường `confidence` của LLM không phải xác suất thắng.

---

## 6. Lộ trình và cổng kiểm định

| Giai đoạn | Việc | Cỡ | Điều kiện để đi tiếp |
|---|---|---|---|
| 1 | P0-1 đến P0-5, P0-7 đến P0-14, lỗi râu nến Paper | Vừa | Mỗi lỗi có unit test; Testnet chạy 1 tuần không halt giả, không vị thế thiếu SL |
| 2 | Backtest dùng `TradingEngine`, sửa cache, mô hình phí | Lớn | Backtest và Paper cùng khoảng thời gian cho cùng tín hiệu |
| 3 | Sàng lọc chiến lược, walk-forward, định tuyến mới | Lớn | Cổng bên dưới |
| 4 | Lệnh Telegram, watchdog | Vừa | Chạy ổn định liên tục 2 tuần |
| 5 | Meta-labeling, momentum chéo, funding arb | Lớn | Chỉ làm khi giai đoạn 3 đạt |

**Cổng trước khi dùng tiền thật** (ngưỡng đề xuất, bạn có thể chỉnh, nhưng chốt trước khi xem kết quả):
- Walk-forward ngoài mẫu: ≥ 200 lệnh, profit factor ≥ 1,2 sau phí, funding và trượt giá.
- Vẫn dương khi phí và trượt giá tăng 50%.
- Không phụ thuộc vào một symbol, một tháng, hay vài lệnh lớn.
- Drawdown Monte Carlo p95 trong mức bạn chấp nhận được.
- Testnet/Paper ≥ 4–8 tuần, kết quả nằm trong khoảng backtest dự báo.
- Live bắt đầu bằng vốn mất được, rủi ro ≤ 0,25% mỗi lệnh; chỉ tăng sau ≥ 100 lệnh thật đạt kỳ vọng.

Nếu không chiến lược nào qua cổng, quyết định đúng là **không chạy Live** với chiến lược đó.

---

## 7. Mười việc đầu tiên

1. Kiểm tra -4130 trên Testnet rồi sửa cách dời stop (P0-10), sửa luôn stop bị lùi (P0-2).
2. Sửa đỉnh equity (P0-11): sửa nhỏ, mở khóa giao dịch.
3. Chuyển WebSocket sang `/public`, `/market`, `/private`.
4. Xử lý khớp một phần; phân loại 408/503 là "chưa rõ kết quả".
5. Đưa AI và chờ khớp ra ngoài `engineMutex`.
6. Không halt vì một lỗi mạng; reconnect user stream; sửa trộn nến.
7. Sửa đóng khẩn cấp và state hỏng; tắt mặc định Full Auto và AI Auto Tuner tự áp dụng.
8. Sửa râu nến Paper, ghép timestamp, cache backtest, mô hình phí.
9. Hợp nhất backtest với `TradingEngine`.
10. Ghi lệnh bị bỏ qua, sàng lọc chiến lược ở 15m/1h, rồi mới bàn đến ML.

## 8. Giao diện, điều hướng, trải nghiệm

Dựa trên đọc code Compose; mình chưa chạy app nên chưa đánh giá bằng mắt.

### 8.1 Vấn đề hiện tại
- **Việc quan trọng nằm sâu:** Dashboard xếp chế độ, AI, equity, đường vốn, rủi ro rồi mới đến nút Start/Đóng khẩn cấp; vị thế đang mở còn ở dưới Market Matrix.
- **Chữ quá nhỏ:** 90/212 chỗ đặt cỡ chữ trực tiếp dùng 8–10sp.
- **Quá nhiều thứ cùng nổi:** mọi khối là một card viền giống nhau; thẻ symbol nhồi 7 chiến lược, ADX, RSI, funding, spread, đếm ngược.
- **Màu mất nghĩa:** xanh lá vừa là lãi, vừa là kết nối tốt, vừa là công tắc cài đặt.
- **Ngôn ngữ lẫn lộn:** chuỗi tiếng Việt và tiếng Anh viết cứng trong code, ví dụ hộp xác nhận đóng vị thế chỉ có tiếng Anh.
- **Điều hướng:** Cài đặt, Backtest, Logs nằm sau “Thêm”; AI xuất hiện ở card, nút nổi và Control Center; nút xử lý halt chỉ đưa sang Cài đặt.
- **Font:** `BotFTTheme` chỉ khai báo độ đậm Normal, nên chữ đậm có thể là giả lập.

### 8.2 Hướng thiết kế: “thang giá” làm điểm nhấn
Một thành phần đáng nhớ duy nhất, mọi thứ còn lại để yên. Mỗi vị thế vẽ một thang SL → vào → giá hiện tại → TP, đánh dấu theo R. Khi stop được dời, vạch SL trượt theo. Nhìn một giây là biết đang lời bao nhiêu R và còn rủi ro gì. Nâng cấp từ `PositionRangeBar` đã có.

| Vai trò | Màu |
|---|---|
| Nền / mặt nổi | `#0B0E14` / `#151B26` |
| Chữ chính / phụ | `#F1F5F9` / `#9AA8BC` |
| Chỉ dùng cho lãi / lỗ | `#00D084` / `#FF4D6A` |
| Thao tác, mục đang chọn | `#4DA3FF` |
| Cảnh báo | `#F5A623` |

- Bỏ Purple và Cyan trang trí.
- Thang chữ 5 bậc: 30 / 20 / 16 / 14 / 12sp, không dưới 12sp. Số dùng chữ số đều bề rộng.
- Bớt viền; phân nhóm bằng khoảng cách. Chỉ card vị thế và cảnh báo có viền.
- Chuyển động chỉ khi có thay đổi thật: khớp lệnh, dời SL, halt.

### 8.3 Điều hướng mới
4 tab: **Trang chủ · Thị trường · Lịch sử · Cài đặt**.
- Vị thế đưa lên Trang chủ; chạm để mở chi tiết.
- Thị trường = danh sách cặp + biểu đồ.
- Lịch sử gồm Lệnh, Backtest, Nhật ký.
- AI chỉ còn một lối vào ở góc trên; nút nổi mặc định tắt.

```
┌──────────────────────────────┐
│ ● Đang chạy   LIVE       AI  │
│ [cảnh báo + nút xử lý]       │
│ 1.248,50 USDT                │
│ Hôm nay +12,30 (+0,99%)      │
│ Rủi ro mở ▓▓░░░░ 0,8 / 2%    │
│ Vị thế                       │
│  BTC LONG          +0,8R     │
│  SL ──●────◆──○──── TP       │
│ [Tạm dừng] [Dừng bot]        │
├──────────────────────────────┤
│ Trang chủ  Thị trường  …     │
└──────────────────────────────┘
(số liệu chỉ để minh họa)
```

### 8.4 Trải nghiệm
- **Thanh điều khiển cố định** ở đáy Trang chủ. “Đóng tất cả” tách riêng, nhấn giữ 2 giây và liệt kê vị thế sẽ đóng.
- **Chế độ LIVE** có dải màu đỏ trên đầu, khác hẳn Paper.
- **Halt:** nói rõ lý do bằng tiếng người, việc cần kiểm tra, nút gỡ ngay tại chỗ (có xác nhận).
- **Vị thế thiếu SL:** ghim đầu trang, một nút “Đặt SL”.
- **Thẻ cặp:** chỉ giá, %, sparkline, một dòng trạng thái (“Chờ: biến động thấp”). Chi tiết 7 chiến lược mở khi chạm.
- **Cài đặt:** mặc định 3 mức rủi ro (thận trọng, cân bằng, mạo hiểm) kèm số USDT tối đa mỗi lệnh; hơn 20 công tắc đưa vào “Nâng cao”, mỗi cái một dòng giải thích.
- **Trạng thái rỗng và lỗi:** nói việc cần làm tiếp.
- **Ngôn ngữ:** đưa mọi chuỗi vào `BotStrings`.
- **Trợ năng:** vùng chạm từ 48dp; lãi/lỗ luôn có dấu +/−, không chỉ dựa vào màu.

### 8.5 Thứ tự làm
| Bước | Việc | Cỡ |
|---|---|---|
| 1 | Cỡ chữ, token màu, chuỗi cứng, font đủ độ đậm | Nhỏ |
| 2 | Sắp lại Dashboard, thanh điều khiển, banner halt/SL | Vừa |
| 3 | Thang giá, thẻ cặp gọn | Vừa |
| 4 | Điều hướng 4 tab, Cài đặt cơ bản/nâng cao | Vừa |

Làm bước 1–2 cùng giai đoạn sửa lỗi P0; phần còn lại không nên chen trước.

---

## 9. Tốc độ cập nhật và biểu đồ

Phân tích từ code, chưa đo trên điện thoại.

### 9.1 Vì sao chậm
Đường đi hiện tại: WebSocket → `MarketDataFeed` (lưu vào map) → **chờ vòng lặp bot** → `LiveRuntimeSnapshot` → ViewModel → màn hình.

| Nguyên nhân | Chi tiết |
|---|---|
| UI ăn theo vòng lặp giao dịch | `runLoop` nghỉ 5s (1m), 15s (5m), 30s (15m) |
| Vòng lặp làm quá nhiều việc trước khi cập nhật | Equity, telemetry, AI autopilot, đồng bộ tài khoản, protections từng vị thế, phần lớn gọi tuần tự |
| Bot tắt thì không có dữ liệu sống | WebSocket chỉ được mở trong `startBot`; lúc tắt chỉ có làm mới một lần |
| URL WebSocket cũ (P0-1) | Kline và markPrice có thể không về, trong khi bookTicker làm app tưởng WS còn sống |

Vòng lặp cũng là nơi phát hiện nến đóng, nên **tín hiệu vào lệnh có thể trễ** thêm bằng khoảng nghỉ đó.

### 9.2 Vì sao biểu đồ thiếu chi tiết và khó thao tác
- Mặc định 46 nến, tối đa 120; REST tải 180 nến.
- Chỉ xem được khung giờ bot đang chạy.
- **Lỗi thu phóng:** `visibleCount` là số nguyên và bị cắt phần lẻ sau mỗi bước. Bước thu nhỏ rất nhỏ bị cắt về số cũ, bước phóng to nhỏ vẫn giảm 1. Chụm tay chậm gần như không thu nhỏ được.
- **Lỗi kéo:** `panOffset` không bị chặn trên. Kéo quá đầu dữ liệu rồi kéo ngược lại có một đoạn không phản hồi.
- Đường ngắm chỉ đặt bằng chạm, không rê được. Trục giá 5 mức, trục giờ chỉ `HH:mm`, không có ngày.
- Biểu đồ nằm trong màn hình cuộn dọc, nên thao tác kéo có thể tranh chấp với cuộn.

### 9.3 Thiết kế đề xuất

**A. Tách luồng hiển thị khỏi luồng giao dịch**

```
WebSocket ─┬─> MarketStore (StateFlow) ──> UI   (gộp mỗi 250–500 ms)
           ├─> Engine: xử lý ngay khi nến đóng
REST ──────┴─> tài khoản, lịch sử nến, bù khi mất kết nối
```

| Dữ liệu | Nguồn | Nhịp hiển thị đề xuất |
|---|---|---|
| Giá cuối | `aggTrade` | 250–500 ms |
| Nến đang hình thành | `kline` | Theo stream, gộp 250–500 ms |
| Mark, funding | `markPrice@1s` | 1 s |
| uPnL, số R | Tính tại máy từ giá mark | 1 s |
| Vị thế, số dư | User data stream | Ngay khi có sự kiện; REST 30 s để đối soát |

- `MarketStore` sống cùng màn hình, chạy cả khi bot tắt, ngắt khi app vào nền và không có bot.
- Engine nhận sự kiện `isClosed` để xử lý nến ngay, vẫn giữ REST làm dự phòng.
- Hiện độ trễ thật (“cập nhật 0,4 s trước”); quá 5 s thì làm mờ giá và báo mất kết nối.
- Chỉ màn đang mở mới thu dữ liệu (`collectAsStateWithLifecycle`), tách state giá khỏi state lớn để không vẽ lại cả màn.

**B. Dữ liệu riêng cho biểu đồ**
- Khung 1m, 3m, 5m, 15m, 30m, 1h, 4h, 1D, độc lập với khung của bot.
- Tải 1.000 nến lần đầu (REST cho tối đa 1.500 mỗi lần), kéo gần mép trái thì tải thêm.
- Lưu vào Room theo `symbol + interval`, mở lại hiện ngay rồi bù phần thiếu.
- Đổi khung trên biểu đồ không được đổi cấu hình bot hay buffer của engine.
- EMA, RSI, ADX tính trên toàn chuỗi, cập nhật riêng nến cuối.

**C. Thư viện vẽ**

| | Sửa Canvas hiện có | [Lightweight Charts](https://github.com/tradingview/lightweight-charts) trong WebView |
|---|---|---|
| Thu phóng, kéo, đường ngắm | Tự viết | Có sẵn |
| Tích hợp Compose | Liền mạch | Cần cầu nối Kotlin–JS |
| Hàng nghìn nến | Phải tự tối ưu | Thiết kế cho việc này |
| Ràng buộc | Không | Apache 2.0, phải ghi công TradingView |

Đề xuất dùng Lightweight Charts, đóng gói file JS trong `assets` (không tải từ mạng). Gửi toàn bộ dữ liệu một lần bằng `setData`, sau đó chỉ `update` nến cuối. WebView chỉ nạp nội dung cục bộ và không nhận API key. Có [bản bọc Android chính thức](https://github.com/tradingview/lightweight-charts-android), cần kiểm tra phiên bản của nó trước khi chọn.

**D. Nội dung và bố cục màn biểu đồ**

```
┌──────────────────────────────┐
│ BTCUSDT ▾   giá   %   ● 0,4s │
│ 1m 5m [15m] 1h 4h 1D    ƒx  ⛶│
│                              │
│  nến + EMA          ── TP    │
│        ▲ vào        ── Vào   │
│                     ── SL    │
│  khối lượng                  │
│  RSI                         │
├──────────────────────────────┤
│ Vị thế: +0,8R    [Đóng]      │
└──────────────────────────────┘
```

- Vạch Vào/SL/TP kèm khoảng cách % và số R; vạch SL trượt khi được dời.
- Đánh dấu điểm vào, ra và lý do thoát của lệnh cũ.
- Nhấn giữ để rê đường ngắm, hiện OHLC ở đầu biểu đồ thay vì thẻ che nến.
- Đếm ngược đến lúc nến đóng; toàn màn hình khi xoay ngang.
- Biểu đồ chiếm hết chiều cao còn lại; phần AI đưa vào ngăn kéo dưới.

### 9.4 Thứ tự làm và cách nghiệm thu
| Bước | Việc | Đạt khi |
|---|---|---|
| 1 | Sửa WebSocket (P0-1) | Kline, markPrice về liên tục trên máy thật |
| 2 | `MarketStore`, nến đóng theo sự kiện | Giá lên màn dưới 1 s, kể cả bot tắt; bot xử lý nến đóng dưới 2 s |
| 3 | Biểu đồ mới, đa khung, tải thêm lịch sử | 2.000 nến kéo mượt trên máy của bạn |
| 4 | Vạch lệnh, đánh dấu, toàn màn hình | Khớp với vị thế thật trên sàn |

Nếu chưa làm bước 3 ngay, sửa hai lỗi thu phóng và kéo (dùng số thực, chặn `panOffset`): rất nhỏ, hiệu quả thấy liền.

---

*Đề xuất kỹ thuật, không phải tư vấn đầu tư. Giao dịch Futures có đòn bẩy có thể mất toàn bộ vốn.*

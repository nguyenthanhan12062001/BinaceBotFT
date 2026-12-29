# Báo cáo Kiểm tra Lỗi Logic & Đề xuất Nâng cấp BotFT

Tài liệu tổng hợp các lỗi logic/lỗ hổng thực tế đã rà soát trực tiếp trong mã nguồn hiện tại của BotFT, kèm lộ trình cải tiến chiến lược được phân loại rõ theo tác động: **Sửa lỗi hệ thống**, **Tăng hiệu quả kiếm lãi (nới/tối ưu thoát lệnh)** và **Tăng ràng buộc chọn lọc**.

---

## Phần A: Lỗi logic & lỗ hổng đã tìm thấy trong code

### 1. Thống kê Win Rate trong `BacktestEngine` bị thổi phồng khi bật Partial TP
- **Vị trí:** `core/engine/.../BacktestEngine.kt` (dòng 520–524, 551–563)
- **Nguyên nhân:** Khi kích hoạt Partial TP, `pnlPart` được đẩy vào `allPnls` như một giao dịch riêng; đến khi đóng phần vị thế còn lại, `pnl` tiếp tục được đẩy vào `allPnls` thêm một lần nữa.
- **Hậu quả:** 1 lệnh vào thật nếu chốt 50% rồi đóng phần còn lại sẽ bị đếm thành **2 lệnh thắng**, làm số lượng lệnh và Win Rate trong Backtest bị đội lên giả tạo.

### 2. `BacktestEngine` bỏ qua kiểm tra SL ở chính cây nến vừa khớp `LIMIT_MAKER`
- **Vị trí:** `core/engine/.../BacktestEngine.kt` (dòng 455–493)
- **Nguyên nhân:** Khi `PendingLimitOrder` khớp trong nến `i`, `openPositions[sym]` được tạo với `openBarMs = barTime`. Ngay bên dưới, vòng check SL/TP có điều kiện `if (bar.openTimeMs <= t.openBarMs) continue`.
- **Hậu quả:** Nếu nến `i` vừa chạm giá limit để khớp lệnh rồi cắm thẳng thủng SL trong cùng cây nến đó, lượt SL đầu tiên bị bỏ qua. (Ngoài ra `limitPrice` đang đặt ngay giá `close` nến trước chứ chưa tính độ lùi 15% của chế độ `Anti-Crowd`).

### 3. `PaperExchange` khớp Limit Maker tức thì & thiếu dữ liệu tổng phí khi restart
- **Vị trí:** `core/engine/.../PaperExchange.kt` (dòng 32–45, 194–215, 282–294)
- **Nguyên nhân:**
  - `limitMakerEntry()` trả về `"FILLED"` 100% ngay lập tức ở mức giá đặt (kể cả giá đặt thấp/cao hơn thị trường) thay vì chờ thị trường chạm giá, đồng thời dùng biến `feeRate` truyền tĩnh lúc khởi tạo bot.
  - `snapshot()` không lưu `exitPriceByCid` và `totalFeeByCid`; nếu bot restart giữa lúc đã chốt 1 phần (`partialTakeProfit`), tổng phí partial trước đó bị mất khi tính `tradeResult()`.

### 4. Lỗi đồng bộ & mất nhịp đảo chiều (`reversal`) trong `TradingEngine`
- **Vị trí:** `core/engine/.../TradingEngine.kt` (dòng 552–555, 786–796)
- **Nguyên nhân:**
  - Trong `onCandleNonBlocking()`, khi gặp vị thế đối nghịch (`opp = state.slots[otherKey]`), code gọi `closeSlot(otherKey, "reversal")` **ngay bên trong `stateMutex.withLock`**, giữ lock qua lệnh mạng và chặn `PositionGuardLoop`.
  - Sau khi gửi lệnh đóng, hàm `return` luôn mà không mở chiều mới; đến nến sau tín hiệu cross EMA đã trôi qua nên bot đóng lệnh cũ xong bị lỡ nhịp đảo chiều.

### 5. `scaledTierProgress` lưu trên RAM & xung đột giữa `Scaled Exit` với `Partial TP`
- **Vị trí:** `core/engine/.../TradingEngine.kt` (dòng 50), `core/engine/.../TradingEngineSupport.kt` (dòng 444–492)
- **Nguyên nhân:**
  - `scaledTierProgress` chỉ nằm trong `mutableMapOf` trên RAM, không lưu vào `ExitPlan`/`EngineState` xuống `AtomicStateStore`. Restart app/service là mất tiến độ tầng T1, có thể kích hoạt chốt trùng.
  - Nếu đã chốt T1 (`partialTpTaken == false`) mà tắt *Scaled Exit*, nhánh `Partial TP` mặc định (`50%`) sẽ tiếp tục chốt thêm một lần nữa trên phần còn lại.

### 6. `BinanceFuturesClient.tradeResult()` có nguy cơ cộng nhầm lệnh cũ & funding khác chiều
- **Vị trí:** `core/data/.../BinanceFuturesClient.kt` (dòng 422–483)
- **Nguyên nhân:**
  - `tradeResult(symbol, side, clientOrderId, sinceMs)` nhận `clientOrderId` nhưng không lọc theo `orderId`/`clientOrderId`, mà cộng toàn bộ `userTrades` từ `sinceMs - 5_000L` đến hiện tại. Đóng/mở lệnh sát nhau hoặc giao dịch tay song song dễ làm sai `netPnl` và `feeTotal`.
  - Truy vấn `FUNDING_FEE` từ `/fapi/v1/income` lấy theo `symbol` từ `sinceMs` mà không lọc `positionSide`. Khi phí trả bằng `BNB` và gọi giá `BNBUSDT` lỗi (nhất là Testnet), phí bị fallback về `0`.

### 7. Race condition tiềm ẩn & xóa sạch cache nến khi đổi watchlist trong `MarketDataFeed`
- **Vị trí:** `core/data/.../MarketDataFeed.kt` (dòng 48–60, 122–132)
- **Nguyên nhân:**
  - `liveMarkPrices`, `fundingBySymbol`, `spreadBySymbol`, `orderflowBySymbol` dùng `mutableMapOf` thường trong khi coroutine WebSocket ghi và engine/UI đọc đồng thời không đồng bộ hóa.
  - Mỗi lần `SmartSymbolScanner` đổi watchlist, `wsKeyFor(cfg)` thay đổi làm `startWebSocketFor()` gọi `clear()` toàn bộ cache nến `signalRawBySymbol`, `trendRawBySymbol`, `lastCandleBySymbol` của **cả những cặp giữ nguyên** (như `BTCUSDT`, `ETHUSDT`).

---

## Phần B: Phân loại các Đề xuất Nâng cấp (Kiếm lãi vs Ràng buộc)

Để tránh bẫy "càng thêm bộ lọc, bot càng tịt lệnh", các nâng cấp được chia rõ làm **3 nhóm**:

### Nhóm 1: Sửa lỗi thực thi & đo lường (Không thêm ràng buộc) — **[ĐÃ TRIỂN KHAI]**
- Lưu `scaledStep` vào `ExitPlan` thay vì RAM `scaledTierProgress`.
- Sửa `BacktestEngine` gom `pnlPart` + phần đóng cuối thành **1 giao dịch hoàn chỉnh** khi thống kê, và kiểm tra SL đúng ngay nến khớp limit (kèm mô phỏng lùi 15% Anti-Crowd).
- Sửa `reversal` trong `TradingEngine` để cho phép chuyển sang vào chiều mới khi đã đóng phẳng.
- Đồng bộ `ConcurrentHashMap` trong `MarketDataFeed` và chỉ xóa cache nến của các cặp thực sự bị loại khỏi watchlist.
- Sửa `tradeResult()` bám theo mốc lệnh/chiều chính xác & bounded `endTime`, đồng thời cho `PaperExchange` mô phỏng khớp limit chờ giá thị trường và lưu phí/giá thoát.
- **Bổ sung khẩn cấp — Sửa lỗi crash khi bấm "Đóng trên sàn":** Tự đồng bộ chế độ Hedge/One-Way (`refreshPositionMode()`), đọc lại khối lượng mở trực tiếp & làm tròn `stepSize`, xử lý lỗi `-4061`/`-2022`, hủy protection dư, và bọc `Result`/băng thông báo trên `PositionsScreen` để không bao giờ crash khi lỗi mạng/sàn.

### Nhóm 2: Tăng hiệu quả kiếm lãi & mở rộng cơ hội (Nới trói / Tối ưu thoát lệnh) — **[ĐÃ TRIỂN KHAI]**
*Nhóm này không chặn đầu vào mà tăng lợi nhuận trên mỗi cơ hội hợp lệ:*
1. **Tách Exit Profile theo nhóm chiến lược (`Trend` vs `Mean Reversion`):**
   - Nhóm **Trend / Momentum / Squeeze** nới trailing và giữ mốc BE rộng hơn để gồng trọn sóng.
   - Nhóm **Mean Reversion / VWAP / Liquidity Sweep** kéo BE/chốt từng phần gọn hơn (`≤ 1.0R`) và siết trail vừa phải thay vì trả lại lãi.
2. **Trailing Stop 2 pha (`RiskAndSizing.kt` & `BacktestEngine.kt`):**
   - Pha 1 (`< 2R`): trail rộng để không bị rũ hàng sớm trong nhịp điều chỉnh bình thường.
   - Pha 2 (`2R → 3.5R` siết `0.72×`, `≥ 3.5R` siết `0.55×`): khóa phần lớn lợi nhuận khi giá đảo chiều chữ V.
3. **Cho phép `SmartSymbolScanner` đổi slot trống (`RuntimeLoopHelper.kt` & `SmartSymbolScanner.kt`):**
   - Giữ cố định các cặp đang có vị thế mở (và anchor), cho phép hoán đổi các slot watchlist chưa có lệnh sang cặp đang có sóng mạnh hơn thay vì đóng băng toàn bộ scanner khi `hasOpenSlots == true`.
4. **Sửa `TrendStrategy` bổ sung Pullback/Retest sau BOS (`Strategies.kt`):**
   - Đánh dấu phá cấu trúc và ưu tiên khớp ở nhịp retest EMA nhanh / vùng phá vỡ gần nhất.
5. **Xử lý `timeStopBars` thông minh hơn (`TradingEngineSupport.kt` & `BacktestEngine.kt`):**
   - Gia hạn `1.5×` số nến cho nhóm Mean Reversion hoặc vị thế đi ngang chưa vi phạm cấu trúc (`favRet >= -0.05 * slPct`), giảm cắt non vặt.

### Nhóm 3: Tăng ràng buộc chọn lọc đầu vào (Giảm tần suất, nâng chất lượng kèo)
*Nhóm này làm bot vào ÍT lệnh hơn — chỉ nên giữ những bộ lọc chứng minh được lợi ích trên Backtest:*
1. **Siết `maxCostR` khung `1m` (`TradingModels.kt`):**
   - Profile `1m` hiện để `maxCostR = 0.50` (cho phép phí ăn tới 50% rủi ro 1R) với `rr = 1.1` nên cực kỳ khó hòa vốn dài hạn. Đề xuất hạ về `0.25–0.30` hoặc ưu tiên khung `5m`/`15m`.
2. **Chống "đồng thuận ảo" giữa 3 chiến lược Breakout (`RegimeRouter.kt`, `ConvictionScorer.kt`):**
   - `TREND`, `MOMENTUM`, `SQUEEZE` dễ cùng báo 1 chiều trên đúng một cây nến phá vỡ đã giãn dài, đẩy `consensusCount = 3` -> nâng size `1.30x` ngay đỉnh/đáy ngắn hạn. Nên phân nhóm theo họ tín hiệu (Breakout vs Reversion).
3. **Lọc phân kỳ RSI cho `MeanReversionStrategy` & `VwapReversionStrategy`:**
   - Tránh bắt dao rơi giữa sóng xả mạnh chỉ vì 1 cây nến hồi đóng lại vào trong Bollinger Band.
4. **Vùng cấm đuổi giá theo VWAP ngày (`±2.5σ`) & giới hạn cụm coin tương quan (`InstitutionalRisk.kt`):**
   - Không mở mới lệnh theo xu hướng khi giá đã giãn quá `±2.5σ` trên VWAP ngày, và giảm size (`0.5x`) cho Altcoin cùng chiều khi đã giữ vị thế BTC tương quan cao (`> 0.8`).

---

## Phần C: Khuyến nghị thứ tự triển khai
1. **Làm trước:** Nhóm 1 (sửa lỗi Backtest/Engine/Paper) + Nhóm 2 (tối ưu Exit theo chiến lược, Trailing 2 pha, mở khóa Scanner) — vừa an toàn vừa tăng hiệu quả kiếm tiền mà **không làm bot bị ít lệnh**.
2. **Kiểm chứng Nhóm 3 bằng Backtest Lab:** Dùng **Đấu trường Backtest đa kịch bản** (`7 Chiến lược đơn lẻ` & `Chế độ thoát / Ablation`) trên cặp/khung hay đánh để chỉ giữ lại các ràng buộc thực sự làm tăng *Net Return* và *Sharpe Ratio* vượt qua bài test Stress `+50%` phí.

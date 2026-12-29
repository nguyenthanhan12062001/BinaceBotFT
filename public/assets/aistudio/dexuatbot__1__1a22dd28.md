# Đề Xuất Nâng Cấp Hệ Thống BotFT (Hiệu Quả Hơn – Lợi Nhuận Tốt Hơn – Chạy Đều 24/24)

> Tài liệu tổng hợp toàn bộ các đề xuất nâng cấp cho dự án **BotFT** (Kotlin/Android + lõi `TradingEngine`), dựa trên việc rà soát trực tiếp mã nguồn hiện tại. Mỗi đề xuất đều nêu rõ **Nguyên nhân / Hiện trạng trong code**, **Nội dung đề xuất chi tiết**, và **Lý do / Tác động kỳ vọng**.
> *(Ghi chú: Giới hạn 6h của Android Foreground Service `dataSync` được bỏ qua theo yêu cầu vì người vận hành tự xử lý).*

---

## Mục lục
1. [Nhóm 1: Chạy Đều 24/24 & Độ Ổn Định Vận Hành](#nhóm-1-chạy-đều-2424--độ-ổn-định-vận-hành)
2. [Nhóm 2: Tối Ưu Lợi Nhuận & Giảm Thất Thoát Phí](#nhóm-2-tối-ưu-lợi-nhuận--giảm-thất-thoát-phí)
3. [Nhóm 3: Nâng Cao Hiệu Năng, AI & Độ Chính Xác Backtest](#nhóm-3-nâng-cao-hiệu-năng-ai--độ-chính-xác-backtest)
4. [Nhóm 4: Nâng Tầm Chuẩn Bot Thương Mại (Đã chốt mục 2, 3, 4, 5)](#nhóm-4-nâng-tầm-chuẩn-bot-thương-mại-đã-chốt-mục-2-3-4-5)
5. [Nhóm 5: Nâng Cấp Phía AI & Đặc Tả Chi Tiết UI AI Linh Hoạt](#nhóm-5-nâng-cấp-phía-ai--đặc-tả-chi-tiết-ui-ai-linh-hoạt)
6. [Lộ Trình Triển Khai & Kiểm Thử Khuyến Nghị](#lộ-trình-triển-khai--kiểm-thử-khuyến-nghị)

---

## Nhóm 1: Chạy Đều 24/24 & Độ Ổn Định Vận Hành

### [x] 1.1. Đấu nối `BinanceUserDataStream` trực tiếp vào `TradingEngine` (Event-Driven) — *ĐÃ HOÀN THÀNH*
- **Nguyên nhân / Hiện trạng**:
  - `ExchangeGuardrailsHelper` đã khởi tạo và lắng nghe `BinanceUserDataStream` (`OrderUpdate`, `AccountUpdate`), nhưng hiện tại **chỉ dùng để ghi log và đếm tỷ lệ Maker fill**.
  - Trong khi đó, `TradingEngine.manage()` vẫn phụ thuộc hoàn toàn vào việc **polling REST API** (`positions()`, `protections()`, `orderStatus()`) ở mỗi chu kỳ `loopSeconds` (15s ở khung `5m`, 30s ở khung `15m`).
- **Đề xuất chi tiết**:
  - Khi `BinanceUserDataStream` nhận sự kiện `OrderUpdate` (`FILLED`, `CANCELED`, `EXPIRED`) hoặc `AccountUpdate`, kích hoạt ngay hàm đồng bộ/quản lý slot (`manage()` hoặc reconcile riêng slot đó) thay vì đợi đến vòng lặp kế tiếp.
  - Vẫn giữ polling REST ở tần suất thưa hơn (ví dụ 30–60s/lần) làm lớp dự phòng (fallback) phòng trường hợp User Stream bị trễ hoặc rớt tạm thời.
- **Lý do**:
  - Giảm độ trễ phản ứng khi khớp lệnh, dính SL/TP hoặc khớp Partial TP từ **15–30 giây xuống dưới 1 giây**.
  - Giảm mạnh số lượng REST request gửi lên Binance mỗi phút, hạn chế tối đa nguy cơ chạm rate-limit (`HTTP 429` / `418`) khi chạy liên tục 24/24 với nhiều cặp coin.

### [x] 1.2. Tách riêng vòng lặp "Canh Vị Thế" (Position Guard) khỏi vòng lặp "Quét Nến & AI" — *ĐÃ HOÀN THÀNH*
- **Nguyên nhân / Hiện trạng**:
  - Trong `BotRuntimeManager.runLoop()`, mọi tác vụ — từ cập nhật trạng thái vị thế, kiểm tra Breakeven/Trailing Stop/Partial TP (`eng.manage()`), tải nến (`loadMarketSnapshots`), đến gọi AI (`ai.runAutopilotCycle`) — đều chạy tuần tự trong **cùng một vòng lặp** theo `loopSeconds`.
  - Khi khung thời gian là `15m` (`loopSeconds = 30s`) hoặc khi AI/mạng phản hồi chậm, việc canh vị thế mở bị chậm theo.
- **Đề xuất chi tiết**:
  - Tách thành 2 coroutine/vòng lặp độc lập dùng chung `engineMutex`:
    1. **Position Guard Loop (nhịp nhanh 3–5 giây, hoặc kích hoạt theo `MarkPriceUpdate` WebSocket)**: Chỉ thực hiện kiểm tra giá mark, kích hoạt Breakeven, cập nhật Trailing Stop, Partial TP, Time-Stop khi đang có slot mở.
    2. **Candle & AI Loop**: Chỉ xử lý nến đóng, tính chỉ báo, chạy `SmartSymbolScanner` và các tác vụ AI nền.
- **Lý do**:
  - Đảm bảo vị thế đang mở được bảo vệ sát giá thị trường theo thời gian thực (đặc biệt quan trọng khi bật Trailing Stop hoặc mô phỏng râu nến Paper), không bị nghẽn bởi các tác vụ nặng như gọi API Gemini hay tải lại nến.

### [x] 1.3. Đồng bộ lại thời gian & Reconcile trạng thái sàn ngay khi có mạng trở lại — *ĐÃ HOÀN THÀNH*
- **Nguyên nhân / Hiện trạng**:
  - `BotRuntimeManager.onNetworkAvailable()` hiện chỉ đánh thức `networkWakeChannel` và gọi `marketFeed.triggerReconnectNow()`.
  - Nếu thiết bị mất mạng trong thời gian dài (hoặc chuyển giữa Wi-Fi và 4G/5G), đồng hồ cục bộ có thể lệch hoặc trạng thái lệnh/vị thế trên sàn đã thay đổi trong lúc mất kết nối.
- **Đề xuất chi tiết**:
  - Khi mạng phục hồi sau một khoảng gián đoạn (ví dụ > 15 giây):
    1. Gọi lại `syncServerTime()` để cập nhật `timeOffsetMs` trước khi ký bất kỳ request nào.
    2. Tải lại nến REST (`forceRest = true`) để lấp khoảng trống nến bị mất trên WebSocket.
    3. Chạy `eng.manage()` ngay để đối soát vị thế và lệnh SL/TP trên sàn trước khi cho phép `onCandle()` mở lệnh mới.
- **Lý do**:
  - Ngăn ngừa lỗi `-1021 Timestamp outside recvWindow` khi vào lệnh lại sau rớt mạng.
  - Tránh tình trạng bot ra quyết định dựa trên bộ đệm nến WebSocket bị khuyết hoặc lệch trạng thái vị thế thực tế.

### [x] 1.4. Tự động làm mới `ExchangeFilterCache` định kỳ — *ĐÃ HOÀN THÀNH*
- **Nguyên nhân / Hiện trạng**:
  - `BotRuntimeManager` chỉ tải `filters` (`tickSize`, `stepSize`, `minQty`, `minNotional`) một lần lúc `startBot()` hoặc khi `SmartSymbolScanner` thay đổi watchlist.
- **Đề xuất chi tiết**:
  - Thêm bộ đếm thời gian để tự động làm mới `fetchExchangeFilters()` mỗi **6–12 giờ** trong quá trình chạy 24/24, hoặc tự động refresh ngay nếu gặp mã lỗi từ chối liên quan đến precision/notional (`-1013`, `-1111`, `-4164`).
- **Lý do**:
  - Binance định kỳ điều chỉnh `tickSize` và `minNotional` cho các cặp Futures; cập nhật tự động giúp bot không bị kẹt lệnh hoặc dính Safety Halt khi chạy dài ngày không tắt.

### [x] 1.5. Thêm Telegram Heartbeat & Báo cáo tổng kết ngày — *ĐÃ HOÀN THÀNH*
- **Nguyên nhân / Hiện trạng**:
  - `TelegramNotifier` hiện chỉ gửi tin nhắn khi có sự kiện giao dịch (mở/đóng lệnh) hoặc khi có lỗi/cảnh báo. Nếu thị trường ít biến động hoặc bot âm thầm bị treo/dừng, người dùng khó nhận biết kịp thời.
- **Đề xuất chi tiết**:
  - **Heartbeat định kỳ (mỗi 4–6 giờ)**: Gửi 1 tin nhắn ngắn gọn gồm trạng thái (`RUNNING`/`PAUSED`), Equity, số vị thế đang mở, trạng thái WebSocket (`WS OK/Fallback`), và thời gian chạy liên tục.
  - **Báo cáo cuối ngày (00:00 UTC)**: Tổng hợp Equity đầu/cuối ngày, PnL ròng ngày, Winrate, Profit Factor, số lệnh đã đánh, và thống kê lý do bỏ qua kèo phổ biến (ví dụ `FEE LOW`, `Cooldown`).
- **Lý do**:
  - Giúp giám sát vận hành 24/24 từ xa hoàn toàn chủ động mà không cần mở app liên tục.

---

## Nhóm 2: Tối Ưu Lợi Nhuận & Giảm Thất Thoát Phí

### [x] 2.1. Khắc phục sự sai lệch của `makerTpEnabled` (Chốt lời Maker thật vs `TAKE_PROFIT_MARKET`) — *ĐÃ HOÀN THÀNH (Hướng A: `LIMIT` GTC Hedge-Mode an toàn + giữ `STOP_MARKET`, mô phỏng Maker cho Partial TP)*
- **Nguyên nhân / Hiện trạng**:
  - Trong `BotConfig`, `makerTpEnabled` đang mặc định là `true`. Điều này làm `SizingUtils.effectiveExitFeeRate()` và `PaperExchange` tính phí thoát lệnh theo **phí Maker (`0.02%`, `0` slippage)**.
  - **Tuy nhiên**, trong `TradingEngineSupport.verifyAndProtectSlot()` và `BinanceFuturesClient.protect()`, bot vẫn luôn đặt lệnh **`TAKE_PROFIT_MARKET`** qua `/fapi/v1/algoOrder`. Trên sàn Binance thật, `TAKE_PROFIT_MARKET` khi kích hoạt sẽ khớp như lệnh Market, tức là **vẫn chịu phí Taker (`0.05%`) + slippage**.
- **Đề xuất chi tiết**:
  - Chọn một trong hai hướng đồng nhất:
    - **Hướng A (Tối ưu lợi nhuận nhất)**: Khi `makerTpEnabled = true`, đặt lệnh chốt lời là **lệnh `LIMIT` (`reduceOnly=true`, `timeInForce=GTX` hoặc `GTC`) tại `targetPrice`** (kết hợp `STOP_MARKET` cho SL). Lưu ý kiểm tra nếu giá hiện tại đã vượt `targetPrice` thì xử lý đóng trực tiếp, và xử lý hủy lệnh Limit TP khi SL khớp hoặc khi dời TP/đóng vị thế.
    - **Hướng B (An toàn, giữ nguyên `TAKE_PROFIT_MARKET`)**: Tắt mặc định `makerTpEnabled = false` và tính đúng phí Taker cho chiều thoát lệnh trong `SizingUtils` và `BacktestEngine`.
- **Lý do**:
  - Nếu đi theo Hướng A, mỗi lệnh TP tiết kiệm được **0.03% phí + slippage** (tăng đáng kể lợi nhuận ròng trên tổng số lệnh).
  - Loại bỏ ảo giác lợi nhuận khiến kết quả Paper/Backtest đẹp hơn thực tế Live và ngăn bộ lọc `worthTrading` nhận nhầm kèo có biên lợi nhuận mỏng hơn chi phí thật.

### [x] 2.2. Nâng cấp `EntryExecutor` theo đặc tính từng chiến lược & theo dõi UFR — *ĐÃ HOÀN THÀNH*
- **Nguyên nhân / Hiện trạng**:
  - Khi bật `LIMIT_MAKER` (`GTX`), `EntryExecutor` chỉ đặt đúng 1 mức giá (`bestBid` cho LONG / `bestAsk` cho SHORT), chờ tối đa **6 giây (`4 x 1.5s`)**, nếu không khớp hoặc dính lỗi `-5022` (sẽ khớp Taker) thì hủy lệnh và **bỏ kèo luôn**.
  - Cách này phù hợp để giữ kỷ luật phí, nhưng với các chiến lược đánh theo đà (`MOMENTUM`, `VOLATILITY_SPIKE`), giá thường chạy rất nhanh khiến bot **lỡ phần lớn các sóng mạnh nhất**, đồng thời việc đặt rồi hủy liên tục làm tăng tỷ lệ hủy lệnh (**UFR - Unfilled Order Ratio**).
- **Đề xuất chi tiết**:
  - **Phân loại cách vào lệnh theo nhóm chiến lược**:
    - Nhóm bắt hồi / đảo chiều (`MEAN_REVERSION`, `VWAP_REVERSION`, `LIQUIDITY_SWEEP`): Giữ `LIMIT_MAKER (GTX)` để ăn phí rẻ (0.02%) vì giá thường có nhịp test lại. Có thể kéo dài thời gian chờ lên 10–15s hoặc cho phép dời giá 1 lần nếu giá mới dịch chuyển nhẹ.
    - Nhóm phá vỡ / theo đà (`MOMENTUM`, `VOLATILITY_SPIKE`, `SQUEEZE`): Nếu `LIMIT_MAKER` không khớp sau 3–4s (hoặc bị `-5022`), kiểm tra nếu `spreadPct` vẫn nhỏ hơn ngưỡng an toàn thì **fallback sang `MARKET`** (hoặc `LIMIT IOC` có giới hạn trượt giá) thay vì bỏ lỡ sóng lớn.
  - **Tích hợp phản hồi UFR**: Khi `ExchangeGuardrailsHelper` báo UFR gần ngưỡng cảnh báo của Binance, tự động giảm tần suất hủy/đặt lại Limit hoặc tạm ưu tiên `MARKET` cho các tín hiệu chất lượng cao.
- **Lý do**:
  - Vừa giữ được lợi thế phí Maker ở các kèo sideway/pullback, vừa không bỏ lỡ các con sóng bùng nổ có tỷ lệ R:R cao, đồng thời bảo vệ tài khoản khỏi bị Binance phạt quy tắc định lượng (UFR).

### [x] 2.3. Kích hoạt hệ sinh thái đa chiến lược cho `RegimeRouter` & bật `SmartSymbolScanner` — *ĐÃ HOÀN THÀNH*
- **Nguyên nhân / Hiện trạng**:
  - Mặc định `BotConfig` chỉ bật `TREND` + `MOMENTUM` trên 2 cặp `BTCUSDT, ETHUSDT`.
  - Trong thực tế, thị trường crypto đi ngang (sideway) khoảng 60–70% thời gian. Khi đó `TREND` và `MOMENTUM` không có tín hiệu hoặc dễ bị quét SL hai đầu, trong khi 5 chiến lược còn lại (`MEAN_REVERSION`, `VWAP_REVERSION`, `LIQUIDITY_SWEEP`, `SQUEEZE`, `VOLATILITY_SPIKE`) đã được xây dựng đầy đủ nhưng lại không được bật mặc định.
- **Đề xuất chi tiết**:
  - Bật đồng thời bộ chiến lược bổ trợ nhau (ví dụ: `TREND`, `MOMENTUM`, `SQUEEZE`, `MEAN_REVERSION`, `VWAP_REVERSION`, `LIQUIDITY_SWEEP`) kết hợp `regimeRoutingEnabled = true`. Khi đó `RegimeRouter` sẽ tự động tăng trọng số cho `TREND`/`MOMENTUM`/`SQUEEZE` lúc có xu hướng (`ADX` cao) và chuyển sang ưu tiên `MEAN_REVERSION`/`VWAP_REVERSION`/`LIQUIDITY_SWEEP` lúc đi ngang (`ADX` thấp).
  - Bật `smartScannerEnabled = true` với cấu hình giữ 2 cặp neo (`BTCUSDT`, `ETHUSDT`) + tự động xoay vòng 1–2 cặp altcoin có thanh khoản tốt và `ATR / cost` cao nhất từ danh sách `DEFAULT_WATCHLIST`.
- **Lý do**:
  - Giúp bot tạo ra cơ hội giao dịch đều đặn 24/24 ở cả pha có sóng lẫn pha đi ngang, tránh tình trạng "đói kèo" (`FEE LOW` / `SIDEWAY`) kéo dài trên BTC/ETH.

### [x] 2.4. Tinh chỉnh bộ tham số Risk & Exit mặc định để tối ưu tăng trưởng vốn — *ĐÃ HOÀN THÀNH*
- **Nguyên nhân / Hiện trạng**:
  - Mặc định hiện tại rất dè dặt: `riskPerTrade = 0.001` (`0.1%` equity/lệnh — với vốn 2.000 USDT chỉ rủi ro 2 USDT/lệnh), `partialTpEnabled = false`, `trailingStopEnabled = false`, `runnerModeEnabled = false`, `freeRollRiskEnabled = false`, `timeStopBars = 0`.
  - Với `riskPerTrade = 0.1%`, kích thước lệnh nhỏ rất dễ bị `minNotional` hoặc bước `stepSize` của sàn làm tròn thô, khiến R:R thực tế bị méo và lợi nhuận tuyệt đối tăng quá chậm so với công sức vận hành.
  - Ngoài ra, Breakeven hiện kích hoạt ngay tại `1.0R` và dời SL về sát điểm hòa vốn, rất dễ bị râu nến quét hòa vốn trước khi giá đi tiếp.
- **Đề xuất chi tiết**:
  - **Điều chỉnh `riskPerTrade`**: Sau khi vượt qua giai đoạn kiểm thử Testnet, khuyến nghị mức chuẩn **0.4% – 0.8%/lệnh** (vẫn giữ trần `maxOpenRiskPct` danh mục ở mức an toàn như 1.5%–2.5%).
  - **Bật mặc định bộ chốt lời linh hoạt (`Partial TP` + `Runner Mode` + `Trailing Stop`)**:
    - Chốt 35%–50% khối lượng tại `1.2R – 1.5R` để thu hồi vốn/lợi nhuận chắc chắn.
    - Phần còn lại kéo Trailing Stop theo ATR (mở rộng hệ số ATR khi `ADX >= 28` ở chế độ Runner) để ăn trọn các con sóng xu hướng lớn (`3R+`).
  - **Nới ngưỡng Breakeven**: Thay vì kích hoạt tại `1.0R`, nâng lên **`1.2R – 1.3R`** (hoặc chỉ dời SL lên giảm một nửa rủi ro tại `0.8R` rồi mới về hòa vốn hẳn tại `1.3R`).
  - **Bật `timeStopBars` (ví dụ `12–16` nến)**: Tự động đóng các vị thế bị kẹt quá lâu mà lợi nhuận vẫn dưới `+0.5R`.
- **Lý do**:
  - Giảm tỷ lệ bị quét hòa vốn oan, giữ được phần lời lớn từ các sóng dài (cải thiện Profit Factor), đồng thời giải phóng margin và slot khỏi các lệnh đi ngang chết vốn để đón cơ hội mới và tránh phí funding tích tụ.

### [x] 2.5. Tận dụng dữ liệu Thanh lý (`forceOrder`) thành tín hiệu định lượng — *ĐÃ HOÀN THÀNH*
- **Nguyên nhân / Hiện trạng**:
  - `MarketDataFeed` đã lắng nghe stream `@forceOrder` và tổng hợp `liqLongUsd1m/5m`, `liqShortUsd1m/5m` trong `OrderflowSnapshot`, nhưng hiện dữ liệu này **chưa được dùng trong logic tính điểm định lượng** của `TradingEngine` / `ProfitGuards` (chỉ mới truyền cho AI tham khảo).
- **Đề xuất chi tiết**:
  - Dùng dữ liệu thanh lý đột biến (Liquidation Cascade) làm bộ lọc xác nhận hoặc tăng trọng số cho `LIQUIDITY_SWEEP` và `MEAN_REVERSION` (ví dụ: chỉ ưu tiên bắt đảo chiều LONG khi vừa có lượng thanh lý LONG lớn trong 1–5 phút kèm nến rút chân và volume đột biến).
- **Lý do**:
  - Các đợt quét thanh lý thường tạo ra điểm đảo chiều ngắn hạn có xác suất thắng và tỷ lệ R:R rất cao; biến dữ liệu có sẵn thành tín hiệu định lượng giúp tăng độ chính xác mà không tốn thêm bất kỳ chi phí API nào.

---

## Nhóm 3: Nâng Cao Hiệu Năng, AI & Độ Chính Xác Backtest

### [x] 3.1. Tách AI khỏi đường găng vào lệnh (Asynchronous Context Bias) — *ĐÃ HOÀN THÀNH (`AiContextBiasCache` <1ms cho khung <15m)*
- **Nguyên nhân / Hiện trạng**:
  - `AiAutopilotCoordinator.evaluatePreEntry()` gọi Gemini ngay trước khi đặt lệnh với `withTimeoutOrNull(3_500L)`. Ở các khung nhanh như `1m` hoặc `5m`, việc chờ 2–3.5 giây làm trượt điểm vào lệnh đẹp, đồng thời gọi AI cho mọi tín hiệu đơn lẻ dễ gây cạn quota Gemini khi bot chạy 24/24.
- **Đề xuất chi tiết**:
  - Chuyển AI sang cơ chế **chạy nền bất đồng bộ theo chu kỳ (15–30 phút/lần)**:
    - AI đánh giá tin tức (`NewsGate`), bối cảnh vĩ mô BTC, và hiệu suất gần đây để xuất ra **Bias / Risk Scale / Blacklist theo từng symbol** lưu sẵn trong bộ nhớ đệm.
    - Khi nến đóng, `TradingEngine` đọc trực tiếp cấu hình bias này để ra quyết định vào lệnh **trong vài mili-giây (<50ms)**, không phải chờ network call tới LLM.
  - Chỉ giữ gọi AI đồng bộ (nếu bật) cho khung thời gian lớn (`>= 15m`) hoặc các trường hợp có xung đột tín hiệu sát điểm.
- **Lý do**:
  - Loại bỏ độ trễ khớp lệnh, tiết kiệm quota Gemini để bot chạy bền bỉ 24/24, nhưng vẫn giữ được khả năng né tin xấu và điều chỉnh khẩu vị rủi ro thông minh.

### [x] 3.2. Nâng cấp `BacktestEngine` sát với điều kiện Live hơn — *ĐÃ HOÀN THÀNH (1m intra-bar + lịch sử `/fapi/v1/fundingRate` + Walk-Forward 3 cửa sổ + Maker TP/Runner/ADX)*
- **Nguyên nhân / Hiện trạng**:
  - `BacktestEngine` hiện tại chưa mô phỏng chi phí **Funding Rate lịch sử** (các lệnh giữ qua mốc 00:00 / 08:00 / 16:00 UTC), và giả định TP luôn khớp với mức phí Maker nếu bật `useMakerFee` (trong khi Live đang dùng `TAKE_PROFIT_MARKET`).
  - Việc chỉ chia 1 lần `70% In-Sample / 30% Out-of-Sample` trong Grid Search vẫn tiềm ẩn nguy cơ overfit vào một giai đoạn thị trường cụ thể.
- **Đề xuất chi tiết**:
  - Đồng bộ mô hình phí TP trong Backtest khớp với loại lệnh thực tế được chọn trên Live.
  - Tích hợp ước lượng hoặc dữ liệu Funding Rate lịch sử (`/fapi/v1/fundingRate`) vào phép tính PnL ròng của Backtest.
  - Bổ sung kiểm định **Walk-Forward nhiều cửa sổ** (ví dụ chia 3–4 giai đoạn cuốn chiếu) khi đánh giá bộ tham số từ Grid Search.
- **Lý do**:
  - Giúp các con số Winrate, Profit Factor và Max Drawdown trên Backtest phản ánh trung thực hiệu quả khi đưa ra chạy Live 24/24, tránh "lãi trên giấy, lỗ trên sàn".

---

## Nhóm 4: Nâng Tầm Chuẩn Bot Thương Mại (Đã chốt mục 2, 3, 4, 5)

### [x] 4.1. Mở rộng sang các mô hình bot kiếm tiền đều trong mọi pha thị trường — *ĐÃ HOÀN THÀNH (`GridBotPlanner` + `FundingArbitrageScanner` + `LocalWebhookServer`/`TradingViewWebhookParser`)*
- **Nguyên nhân / Hiện trạng**:
  - `TradingEngine` hiện tại mới chỉ hoạt động theo mô hình **Directional Signal Bot** (chờ nến đóng → mở 1 vị thế theo tín hiệu và đặt 1 SL/TP).
  - Trong thị trường crypto, pha đi ngang (sideway) chiếm 60–70% thời gian khiến bot tín hiệu đơn thuần bị giảm tần suất giao dịch hoặc dễ nhiễu.
- **Đề xuất chi tiết**:
  - **Futures Grid Bot (Long / Short / Neutral Grid)**: Tự động chia biên độ giá thành nhiều lưới (grid levels), liên tục đặt lệnh mua thấp – bán cao trong vùng sideway với giới hạn tổng rủi ro và stop-loss toàn lưới.
  - **Funding Rate Arbitrage (Delta-Neutral)**: Quét định kỳ các cặp có Funding Rate dương/âm lệch cực đoan, mở vị thế phòng hộ (Long Spot + Short Futures hoặc ngược lại) để thu phí funding mỗi 8 giờ với rủi ro biến động giá gần như bằng 0.
  - **TradingView Webhook Receiver**: Cung cấp cơ chế nhận tín hiệu chuẩn JSON từ TradingView (Pine Script) hoặc nguồn tín hiệu ngoài để người dùng cắm thêm chiến lược mới mà không cần sửa hay build lại mã nguồn app.
- **Lý do**:
  - Tạo dòng tiền đều đặn 24/24 ngay cả khi thị trường không có xu hướng rõ ràng, đa dạng hóa nguồn lợi nhuận thay vì phụ thuộc 100% vào các pha breakout/trend.

### [x] 4.2. Thực thi lệnh thông minh (Smart Order Execution) — *ĐÃ HOÀN THÀNH (`SmartExecution` Chasing Limit + Multi-Target Scaled Exit + TWAP)*
- **Nguyên nhân / Hiện trạng**:
  - `EntryExecutor` hiện mới hỗ trợ vào `MARKET` hoặc `LIMIT_MAKER` tĩnh 1 mức giá (`bestBid`/`bestAsk`) và hủy nếu không khớp sau 6 giây.
  - `TradingEngine` mới hỗ trợ tối đa 1 lần Partial TP và 1 lệnh TP cuối.
- **Đề xuất chi tiết**:
  - **Chasing Limit (Orderbook Pegging)**: Tự động bám theo `bestBid`/`bestAsk` mới nhất (dời giá Limit trong biên độ trượt cho phép) khi giá dịch chuyển nhẹ, giúp tăng tỷ lệ khớp Maker lên >80% mà không bỏ lỡ kèo.
  - **Multi-Target TP (Scaled Exit)**: Cho phép chia 3–4 mức chốt lời theo từng mốc R (ví dụ: 30% @ `1.0R`, 30% @ `2.0R`, 40% còn lại kéo Trailing Stop).
  - **TWAP / Chia nhỏ lệnh**: Tự động chia nhỏ lệnh lớn thành nhiều phần theo thời gian hoặc thanh khoản sổ lệnh (`bookTicker`) khi kích thước lệnh vượt ngưỡng thanh khoản tức thời.
- **Lý do**:
  - Giảm thiểu tối đa trượt giá (slippage) và phí giao dịch, đồng thời giúp đường cong vốn (Equity Curve) tăng trưởng mượt mà hơn nhờ chốt lời từng phần theo nhịp thị trường.

### [x] 4.3. Quản trị rủi ro cấp tổ chức (Dynamic Risk & Correlation thực) — *ĐÃ HOÀN THÀNH (`InstitutionalRisk`: Equity Curve Trading + Pearson Correlation Matrix + Liquidation Distance Guard)*
- **Nguyên nhân / Hiện trạng**:
  - `PortfolioRiskManager` hiện dùng hệ số `correlationPenalty = 0.6` cố định cho mọi cặp cùng chiều và chưa đo tương quan biến động thực tế giữa các coin.
  - `AdaptiveCooldown` chỉ kích hoạt sau khi đã thua đủ `maxConsecutiveLosses` chứ chưa co giãn size mượt mà theo phong độ gần nhất, và chưa giám sát trực tiếp khoảng cách thanh lý thực tế của sàn.
- **Đề xuất chi tiết**:
  - **Equity Curve Trading (Co giãn size động)**: Tự động giảm `riskPerTrade` (ví dụ về 50%) khi đường cong vốn rơi dưới đường trung bình (MA) của chính nó (đang trong pha drawdown), và tăng dần về mức chuẩn khi phong độ hồi phục.
  - **Ma trận tương quan thực (Real-time Correlation Matrix)**: Tính hệ số tương quan giá thực tế (Pearson 24h–7d) giữa các cặp trước khi mở thêm vị thế; chặn hoặc giảm mạnh size nếu các cặp đang mở có độ tương quan > 0.85–0.90 cùng chiều.
  - **Liquidation Distance Guard**: Giám sát trực tiếp `liquidationPrice` thực tế từ `/fapi/v2/positionRisk` để cảnh báo sớm hoặc tự động hạ đòn bẩy / giảm vị thế khi giá tiến gần vùng nguy hiểm trong các cú flash-crash.
- **Lý do**:
  - Tránh rủi ro "ngụy trang đa dạng hóa" (mở nhiều altcoin nhưng thực chất cùng chạy theo BTC với rủi ro gộp 3x–4x), giữ drawdown nông và bảo vệ tài khoản trước các sự kiện thiên nga đen.

### [x] 4.4. Quant Lab & Forward Testing (Kiểm định chống Overfit) — *ĐÃ HOÀN THÀNH (`QuantLab` Sharpe/Sortino/Calmar/Monte Carlo 500x + 1m Intra-bar + `ShadowPaperArena`)*
- **Nguyên nhân / Hiện trạng**:
  - `BacktestEngine` hiện mô phỏng khớp SL/TP trên nến đóng của khung tín hiệu (`5m`/`15m`), có thể sai thứ tự chạm SL hay TP trong cùng một cây nến có râu dài.
  - Chưa có đánh giá độ bền thống kê (Monte Carlo, Sharpe/Sortino/Calmar) và chưa có cơ chế chạy thử nghiệm song song nhiều bộ tham số trên dữ liệu thật.
- **Đề xuất chi tiết**:
  - **Intra-bar 1m/Tick Simulation**: Nạp dữ liệu nến `1m` làm lớp phân giải chi tiết bên trong nến `5m`/`15m` để xác định chính xác thứ tự khớp SL, TP, Breakeven và Trailing Stop.
  - **Monte Carlo Simulation & Chuẩn hóa chỉ số Quant**: Chạy xáo trộn ngẫu nhiên chuỗi lệnh hàng nghìn lần để đo xác suất drawdown cực đại, kèm các chỉ số **Sharpe Ratio, Sortino Ratio, Calmar Ratio**.
  - **Shadow Forward Testing (Paper Arena)**: Cho phép chạy ngầm song song nhiều bộ chiến lược/tham số trên dữ liệu thị trường thật (không dùng tiền thật) để hệ thống tự xếp hạng và đề xuất bộ cấu hình hiệu quả nhất theo từng tuần.
- **Lý do**:
  - Loại bỏ hoàn toàn hiện tượng "lãi ảo do backtest thô" hoặc overfit vào quá khứ; đảm bảo mọi cấu hình đưa ra chạy Live đều đã được kiểm chứng độ bền xác suất.

---

## Nhóm 5: Nâng Cấp Phía AI & Đặc Tả Chi Tiết UI AI Linh Hoạt

### A. Nâng Cấp Phía AI (Trí Tuệ, Độ Tin Cậy & Tùy Biến)

#### [x] 5.1. Đa nhà cung cấp LLM (Multi-LLM Fallback) — *ĐÃ HOÀN THÀNH (`OpenAiCompatProvider` Groq/OpenRouter/DeepSeek cho cả Copilot Chat & toàn bộ Gemini JSON loops)*
- **Nguyên nhân / Hiện trạng**:
  - `GeminiRestClient` hiện chỉ kết nối duy nhất tới Gemini Free-Tier REST API. Khi chạm giới hạn quota phút/ngày hoặc API Google gặp sự cố, `AiQuotaManager` kích hoạt Circuit Breaker và đưa toàn bộ hệ thống về `PURE_BOT`.
- **Đề xuất chi tiết**:
  - Trừu tượng hóa tầng gọi mô hình thành interface `AiProviderClient`, hỗ trợ cấu hình **Provider chính + Provider dự phòng** (ví dụ: Gemini làm chính; Groq / OpenRouter / DeepSeek làm fallback).
  - Khi Provider chính gặp `429` hoặc timeout liên tiếp, tự động chuyển luồng sang Provider dự phòng trước khi buộc phải ngắt AI.
- **Lý do**:
  - Đảm bảo lớp AI hoạt động liên tục 24/24 không bị gián đoạn giữa chừng bởi giới hạn của một nhà cung cấp đơn lẻ.

#### [x] 5.2. AI Scorecard (Chấm điểm hiệu quả thật: AI vs Pure Bot) — *ĐÃ HOÀN THÀNH (`AiScorecardTracker`)*
- **Nguyên nhân / Hiện trạng**:
  - Chế độ `Shadow AI` trong `AiRuntimeCoordinator` hiện mới đếm tổng số tín hiệu và số kèo bị AI chê (`shadowStatsText`), nhưng **chưa theo dõi kết quả giá sau đó** để biết kèo AI chặn thực tế là **thắng hay thua**.
- **Đề xuất chi tiết**:
  - Bổ sung cơ chế **Virtual Outcome Tracking**: với mỗi kèo bị AI chặn (hoặc bị AI giảm size), hệ thống tiếp tục theo dõi giá đến khi chạm SL hoặc TP giả lập ban đầu và lưu kết quả đối soát.
  - Tính toán chỉ số **AI Net Value Added** (PnL tiết kiệm được nhờ chặn kèo thua trừ đi PnL bị bỏ lỡ do chặn nhầm kèo thắng). Nếu AI chặn sai quá ngưỡng (ví dụ Winrate kèo bị chặn > 55% trong 20 mẫu gần nhất), tự cảnh báo hoặc tự hạ quyền AI xuống chỉ điều chỉnh `riskScale`.
- **Lý do**:
  - Biến AI từ "hộp đen cảm tính" thành công cụ đo lường được bằng số liệu thực; giúp người dùng biết chính xác nên bật `AI_HYBRID` hay `PURE_BOT` cho từng cặp coin.

#### [x] 5.3. Dynamic Skills & Luật cá nhân hóa (User Custom Rules) — *ĐÃ HOÀN THÀNH (`AiPersona` + `AiCustomRule` trong DataStore & prompt toàn hệ thống)*
- **Nguyên nhân / Hiện trạng**:
  - `AiSkillLoader` hiện đọc các file `.md` tĩnh từ `assets/ai_skills/`, người dùng không thể sửa luật hoặc tinh chỉnh phong cách AI nếu không build lại APK.
- **Đề xuất chi tiết**:
  - Lưu trữ thêm lớp **Custom Rules & AI Persona** trong local database (Room/DataStore) và ghép tự động vào prompt sau phần skill gốc:
    - **Persona Preset**: `Thận trọng (Conservative)`, `Cân bằng (Balanced)`, `Săn sóng (Aggressive)`.
    - **Custom Rules**: Danh sách các câu luật ngắn bằng ngôn ngữ tự nhiên do người dùng tự bật/tắt (ví dụ: *"Không vào LONG khi Funding > 0.03%"*, *"Ưu tiên giữ lệnh Runner khi BTC đang trên EMA50 H1"*).
- **Lý do**:
  - Cho phép người dùng "dạy" và điều chỉnh hành vi AI theo kinh nghiệm giao dịch thực chiến của bản thân ngay trên app.

#### [x] 5.4. AI Copilot Hỏi–Đáp có ngữ cảnh thời gian thực (Context-Aware Chat & System Prompt 2 lớp) — *ĐÃ HOÀN THÀNH (`AiCopilotService`)*
- **Nguyên nhân / Hiện trạng**:
  - Hiện tại AI chỉ chạy theo các luồng tự động hoặc bấm nút phân tích cố định tại `ChartAiCard`, `HistoryAiCoachCard`, `BacktestAiCard`; người dùng không thể đặt câu hỏi tự do.
  - Nếu gọi LLM chat mà không có System Prompt chuyên biệt, model dễ trả lời dài dòng, lan man, tự đoán/bịa số liệu không có trong snapshot hoặc đưa gợi ý trái nguyên tắc quản trị rủi ro của `TradingEngine`.
- **Đề xuất chi tiết**:
  - Bổ sung luồng chat ngắn gọn tự động đính kèm **Snapshot ngữ cảnh hiện tại** theo mô hình **System Prompt 2 lớp**:
    - **Lớp 1 – Core System Prompt (Cố định)**: Định danh vai trò trợ lý định lượng riêng cho BotFT, ép nguyên tắc chống bịa số liệu (Strict Grounding), kỷ luật bảo toàn vốn và format trả lời tối ưu cho màn hình di động.
    - **Lớp 2 – Dynamic Context Block (Bơm tự động theo lượt hỏi)**: Tự động đính kèm Mode (`PAPER`/`TESTNET`/`LIVE`), Equity, uPnL, trạng thái `RUNNING/PAUSED/COOLDOWN/HALT`, vị thế đang mở, 5–10 log gần nhất, ngữ cảnh màn hình đang mở và bộ **User Custom Rules** (từ mục 5.3).
- **Lý do**:
  - Giúp người dùng tra cứu nhanh nguyên nhân quyết định của bot (ví dụ: *"Tại sao vừa bỏ qua tín hiệu ETH?"*) hoặc tham vấn nhận định trước khi can thiệp thủ công, đảm bảo câu trả lời chính xác, súc tích và tiết kiệm token Free-Tier.

##### Mẫu System Prompt chuẩn đề xuất cho AI Chat (Sẵn sàng sử dụng)

**Lớp 1: Core System Prompt (gửi ở `systemInstruction`)**
```text
Bạn là BotFT Copilot — Trợ lý Phân tích Định lượng và Giám sát Vận hành cho hệ thống giao dịch Binance USD-M Futures (Hedge Mode, Isolated Margin).

NGUYÊN TẮC BẮT BUỘC:
1. Chỉ phân tích và kết luận dựa trên dữ liệu có trong [LIVE_CONTEXT] được cung cấp ở tin nhắn hiện tại. Nếu thiếu dữ liệu nào (giá, chỉ báo, funding, lịch sử), phải nói rõ "Không có dữ liệu trong snapshot hiện tại", tuyệt đối KHÔNG tự đoán hoặc bịa số liệu.
2. Phân biệt rõ chế độ đang chạy (PAPER / TESTNET / LIVE). Mọi đánh giá phải tính đến chi phí giao dịch (phí Maker/Taker, slippage, funding) và bộ lọc rủi ro của BotFT (PortfolioRiskManager, Safety Halt, Cooldown).
3. Kỷ luật an toàn vốn là tối thượng: KHÔNG bao giờ khuyến khích gỡ Stop-Loss, gồng lỗ, trung bình giá xuống không kiểm soát, hay vào lệnh khi hệ thống đang ở trạng thái Safety Halt / Cooldown mà chưa xử lý nguyên nhân gốc.
4. Tuân thủ [AI_PERSONA] và ưu tiên kiểm tra [USER_CUSTOM_RULES] nếu được cung cấp.
5. Không khẳng định chắc chắn tương lai (tránh "chắc chắn tăng/giảm"), luôn trình bày theo xác suất, kịch bản và mức vô hiệu (invalidation).

ĐỊNH DẠNG TRẢ LỜI (Tối ưu cho Mobile Overlay):
- Ngôn ngữ: Tiếng Việt rõ ràng, thực dụng (hoặc theo ngôn ngữ người dùng hỏi).
- Độ dài: Ngắn gọn, đi thẳng vào trọng tâm (tối đa 3–6 gạch đầu dòng khi ở Quick Chat; có thể chi tiết hơn nếu người dùng yêu cầu phân tích sâu).
- Cấu trúc chuẩn:
  1. **Kết luận nhanh**: Trả lời trực tiếp câu hỏi trong 1–2 câu.
  2. **Số liệu dẫn chứng**: Trích đúng các con số từ `[LIVE_CONTEXT]` (giá, ATR%, ADX, RSI, R:R, log/lý do skip...).
  3. **Gợi ý hành động / Lưu ý rủi ro**: Đề xuất bước tiếp theo an toàn (hoặc giữ nguyên trạng thái nếu không nên can thiệp).
```

**Lớp 2: Dynamic Context Block (tự động ghép vào trước câu hỏi của người dùng)**
```text
[LIVE_CONTEXT]
- Mode: {{MODE}} | Bot Status: {{STATUS}} | Intelligence: {{INTELLIGENCE_MODE}}
- Equity: {{EQUITY_USDT}} USDT | uPnL: {{UPNL_USDT}} USDT | Day PnL: {{DAY_PNL_PCT}}% | Drawdown: {{DRAWDOWN_PCT}}%
- Risk Limits: ConsecutiveLosses={{CONSECUTIVE_LOSSES}} | CooldownUntil={{COOLDOWN_STR}} | HaltReason={{HALT_REASON}}
- News Gate: {{NEWS_SENTIMENT}} (Risk={{NEWS_RISK_LEVEL}}, Summary={{NEWS_SUMMARY}})
- Active Screen: {{CURRENT_SCREEN}} (SelectedSymbol={{ACTIVE_SYMBOL}}, Interval={{INTERVAL}})
- Market Snapshot ({{ACTIVE_SYMBOL}}): Price={{PRICE}} | ATR%={{ATR_PCT}} | ADX={{ADX}} | RSI={{RSI}} | Funding={{FUNDING_RATE}} | Spread={{SPREAD_PCT}} | SkipHint={{SKIP_HINT}}
- Open Slots:
{{OPEN_SLOTS_LIST}}
- Recent Relevant Logs (newest first):
{{RECENT_LOGS_LIST}}
- AI Persona: {{AI_PERSONA}}
- User Custom Rules:
{{USER_CUSTOM_RULES}}
[/LIVE_CONTEXT]

Câu hỏi của người dùng: {{USER_QUESTION}}
```


---

### B. Đặc Tả Chi Tiết UI AI Linh Hoạt & Tương Tác Cao

#### [x] 5.5. Floating Pet & Mini Telemetry Pill (Trạng thái thu gọn) — *ĐÃ HOÀN THÀNH (`AiFloatingPetOverlay` Status Ring + Pill + Edge-Dock + Auto-Fade + Bubble Filter + Swipe)*
- **Nguyên nhân / Hiện trạng**:
  - `AiFloatingPetOverlay` hiện chỉ hiển thị một icon tròn `AutoAwesome` kèm badge số lượng log chưa đọc và bong bóng text tự tắt sau 3.6s; dễ che khuất góc biểu đồ nến nếu đứng yên và chưa truyền tải được thông số nhanh.
- **Đặc tả UI chi tiết**:
  1. **Vòng trạng thái & Nhịp thở (Status Ring)**:
     - Viền icon Pet hiển thị vòng trạng thái theo màu sắc: `Cyan` (đang suy nghĩ/gọi API), `Xanh lá` (vĩ mô thuận lợi/vừa duyệt kèo), `Vàng` (cảnh báo/đang cooldown/Shadow), `Đỏ` (Circuit Breaker đang ngắt hoặc lỗi API).
  2. **Mini Telemetry Pill (tùy chọn bật/tắt)**:
     - Dạng viên thuốc nhỏ gọn gắn liền cạnh icon Pet, hiển thị tối đa 2 chỉ số ngắn (ví dụ: `2 vị thế | +12.4$ | AI 85%`) giúp nắm tình hình mà không cần mở panel.
  3. **Hành vi Edge-Dock & Auto-Fade**:
     - Khi người dùng kéo thả Pet đến bất kỳ đâu, lúc thả tay Pet tự hít mượt (`spring animation`) về sát mép trái hoặc mép phải màn hình gần nhất (Edge-Dock) để không nằm chắn giữa vùng nến.
     - Sau **4–5 giây không chạm**, Pet tự giảm độ mờ xuống khoảng `0.45f` (Auto-Fade) để hòa vào nền; chạm 1 lần sẽ sáng rõ lại ngay hoặc mở rộng panel.
  4. **Bộ lọc Bong bóng thông báo (Bubble Filter)**:
     - Cho phép cấu hình mức hiện bong bóng: `Tất cả` / `Chỉ kèo & Cảnh báo` / `Tắt bong bóng`. Hỗ trợ thao tác **vuốt ngang (swipe)** trên bong bóng để đóng tức thì.

#### [x] 5.6. AI Glass Panel Mở Rộng (Control Hub thay cho Log Viewer thuần) — *ĐÃ HOÀN THÀNH (`AiOverlayPanel` 4 tầng + 3 tab `Log`/`Đề xuất`/`Hỏi AI`)*
- **Nguyên nhân / Hiện trạng**:
  - `AiGlassLogPanel` trong `AiOverlayPanel.kt` hiện chỉ là danh sách log một chiều (`Tất cả / Lệnh / Học / Hệ thống`) kèm 3 nút thu gọn/ẩn/mở Full Logs. Muốn đổi chế độ AI hay chạy quét tin phải thoát ra màn hình khác.
- **Đặc tả UI chi tiết**:
  - **Cấu trúc 4 tầng trong Glass Panel nổi**:
    1. **Header gọn**: Tên chế độ hiệu lực (`BOT AI` / `BOT THUẦN` / `Shadow`), badge Provider & Quota còn lại (ví dụ: `Gemini 2.5 • 82%`), và 3 nút góc phải (`Mở rộng Control Center`, `Thu gọn về Pet`, `Ẩn Overlay`).
    2. **Thanh Quick Action Bar (1 chạm, cuộn ngang)**:
       - Chip chuyển nhanh chế độ: `AI Hybrid` ↔ `Pure Bot` ↔ `Shadow AI`.
       - Nút `Quét tin ngay` (kích hoạt `refreshNewsGate`).
       - Nút `Watch vị thế` (kích hoạt kiểm tra vị thế mở ngay).
       - Nút `Reset Breaker` (chỉ hiển thị nổi bật màu đỏ/vàng khi Circuit Breaker đang bị ngắt).
    3. **3 Tab chức năng chính**:
       - **Tab `Log`**: Giữ bộ lọc `Tất cả / Lệnh / Học / Hệ thống`; mỗi dòng log khi bấm mở rộng sẽ có thêm nút **`Hỏi AI về log này`** (chuyển thẳng sang Tab Chat với ngữ cảnh dòng log đó) và nút `Copy`.
       - **Tab `Đề xuất` (kèm badge số lượng chờ duyệt)**: Hiển thị danh sách các **Thẻ đề xuất hành động tương tác** (xem mục 5.7).
       - **Tab `Hỏi AI` (Quick Chat)**: Khung hội thoại mini với 1 hàng **Prompt Chips gợi ý theo màn hình đang đứng** (ví dụ: đang ở màn `Chart` → *"Phân tích cấu trúc nến này"*; đang ở `Positions` → *"Đánh giá rủi ro các lệnh đang mở"*; đang ở `History` → *"Vì sao chuỗi lệnh vừa rồi thua?"*) + ô nhập câu hỏi ngắn và nút gửi.

#### [x] 5.7. Thẻ Đề Xuất Hành Động Tương Tác (Interactive Approval Cards – Co-Pilot Mode) — *ĐÃ HOÀN THÀNH (`AiApprovalQueue` + `AiOverlayTabs`)*
- **Nguyên nhân / Hiện trạng**:
  - Hiện tại khi `AiPositionWatcher` hoặc `AiAutoTuner` đề xuất hành động (`MOVE_BE`, `TIGHTEN_TRAIL`, `CLOSE_EARLY`, hoặc đổi tham số SL/RR), hệ thống hoặc tự áp dụng (nếu conf ≥ 80%) hoặc chỉ ghi log, thiếu bước tương tác trực quan cho người dùng xác nhận nhanh.
- **Đặc tả UI chi tiết**:
  - Cho phép bật chế độ **Co-Pilot (AI Gợi ý – Người duyệt)** bên cạnh chế độ Autopilot hoàn toàn.
  - Mỗi đề xuất hiển thị thành một **Card nổi bật** trong Tab `Đề xuất` (và nháy badge trên Pet):
    - **Dòng tiêu đề**: Tag nguồn (`AI-WATCH` / `AI-TUNER` / `AI-NEWS`) + Cặp & Chiều (`ETHUSDT SHORT`) + Badge độ tin cậy (`Conf 84%`).
    - **Nội dung đề xuất**: Hành động cụ thể bằng chữ đậm (ví dụ: *Dời SL về hòa vốn 2,450.5* hoặc *Đóng sớm 100% vị thế*) + Lý do ngắn gọn 1–2 dòng.
    - **Thanh đếm ngược TTL (Time-To-Live)**: Thanh progress bar mảnh đếm ngược (ví dụ 60–120 giây). Nếu hết thời gian mà người dùng không bấm, thẻ tự hết hạn để tránh bấm nhầm đề xuất cũ khi giá thị trường đã thay đổi.
    - **Cặp nút hành động**: Nút **`Áp dụng ngay`** (màu nổi bật theo hướng lệnh/cảnh báo) và nút **`Bỏ qua`**.

#### [x] 5.8. AI Control Center (Trung tâm quản lý AI tập trung) — *ĐÃ HOÀN THÀNH (`AiControlCenterSheet` 5 tab + Pin/Delete Bộ nhớ + `AiQuantToolsSection`)*
- **Nguyên nhân / Hiện trạng**:
  - Cấu hình và kết quả AI hiện nằm rải rác ở nhiều màn hình (`ChartAiCard`, `HistoryAiCoachCard`, `BacktestAiCard`, `SettingsAdvancedCard`, `AiFloatingPetOverlay`), gây khó khăn khi muốn theo dõi tổng thể hoặc tinh chỉnh nhanh.
- **Đặc tả UI chi tiết (dạng Full-Height BottomSheet hoặc Screen mở trực tiếp từ Pet/Dashboard)**:
  - Tổ chức thành **4 phân khu rõ ràng**:
    1. **Khu 1 – Điều khiển Vòng AI & Provider**:
       - Công tắc bật/tắt độc lập cho 5 vòng: `Auto News Gate`, `Pre-Entry Filter`, `Position Watcher`, `Regime Auto-Tuner`, `Post-Trade Coach`.
       - Bộ chọn **Provider chính / Fallback**, chọn **Persona** (`Thận trọng / Cân bằng / Săn sóng`), và chọn chế độ thực thi (`Autopilot` vs `Co-Pilot chờ duyệt`).
    2. **Khu 2 – AI Scorecard (Hiệu quả thực chiến)**:
       - Thẻ so sánh trực quan 2 cột: **`BOT AI`** vs **`PURE BOT (Shadow)`**.
       - Hiển thị: Tổng số kèo AI đã chặn, số kèo chặn đúng (sau đó giá chạm SL) vs chặn nhầm (sau đó giá chạm TP), và **PnL ròng chênh lệch** để người dùng ra quyết định bật/tắt AI dựa trên số liệu thật.
    3. **Khu 3 – Trình quản lý Custom Rules & Skills**:
       - Danh sách các luật cá nhân (có switch bật/tắt từng luật, nút thêm/sửa/xóa luật bằng tiếng Việt tự nhiên) và mục xem trước (Preview) tóm tắt bộ Skill đang được nạp cho từng giai đoạn.
    4. **Khu 4 – Bộ nhớ AI (`AiMemoryManager`)**:
       - Danh sách các bài học/nhận định vĩ mô đã lưu và bảng trọng số `(Symbol × Strategy)` mà AI đang dùng để tăng/giảm size lệnh.
       - Mỗi mục có nút **Ghim (Pin)** để giữ cố định các nhận định chuẩn xác hoặc **Xóa** các ký ức nhiễu.

---

## Lộ Trình Triển Khai & Kiểm Thử Khuyến Nghị

| Giai đoạn | Hạng mục trọng tâm | Mục tiêu đạt được |
| :--- | :--- | :--- |
| **Giai đoạn 1: Khóa rò rỉ & Đồng bộ** | ✅ **[x] ĐÃ HOÀN THÀNH** — Sửa lệch `makerTpEnabled` bằng lệnh `LIMIT` TP thật (giữ `STOP_MARKET`), đồng bộ Server Time & Exchange Filters định kỳ 6h / khi rớt mạng / lỗi `-1013/-1111/-4164`. | Loại bỏ sai lệch phí giữa Backtest/Paper và Live; không lỗi `-1021` hay precision khi chạy dài ngày. |
| **Giai đoạn 2: Tăng tốc & Ổn định 24/24** | ✅ **[x] ĐÃ HOÀN THÀNH** — Đấu nối `BinanceUserDataStream` đánh thức `TradingEngine` tức thì, tách Position Guard Loop (3.5s mở / 30s rảnh), thêm Telegram Heartbeat (6h) & Daily Summary (00:00 UTC). | Phản ứng SL/TP/Trailing nhanh, giảm mạnh tải REST API, giám sát 24/24 chủ động. |
| **Giai đoạn 3: Tối ưu Lợi nhuận & AI** | ✅ **[x] ĐÃ HOÀN THÀNH** — `EntryExecutor` theo chiến lược & UFR, `forceOrder`, mặc định 2.3/2.4, `AiContextBiasCache` (<15m), `BacktestEngine` 1m intra-bar + funding lịch sử `/fapi/v1/fundingRate` + Walk-Forward 3 cửa sổ. | Bot có kèo đều hơn, bắt sóng breakout tốt hơn, backtest sát Live và không tốn thêm quota AI. |
| **Giai đoạn 4: Chuẩn Bot Thương Mại** | ✅ **[x] ĐÃ HOÀN THÀNH** — `GridBotPlanner`, `FundingArbitrageScanner`, `LocalWebhookServer` + `TradingViewWebhookParser`, Chasing Limit + Scaled Exit + TWAP, Equity Curve Trading + Pearson Correlation Matrix + Liquidation Guard, Quant Lab (Sharpe/Sortino/Calmar, Monte Carlo 500x, `ShadowPaperArena`). | Kiếm tiền đều mọi pha thị trường, khớp lệnh tối ưu phí/slippage, quản trị rủi ro cấp tổ chức và kiểm định chống overfit. |
| **Giai đoạn 5: AI & UI AI Tương Tác** | ✅ **[x] ĐÃ HOÀN THÀNH** — Multi-LLM Fallback (`OpenAiCompatProvider` Groq/OpenRouter/DeepSeek), `AiScorecardTracker`, `AiPersona` & `AiCustomRule`, `AiCopilotService` 2 lớp, Floating Pet nâng cấp (Status Ring, Pill, Edge-Dock, Auto-Fade), Glass Control Hub 4 tầng, Approval Cards TTL & AI Control Center 5 tab (kèm Pin/Xóa bộ nhớ). | AI chạy bền 24/24 không phụ thuộc 1 API, đo được hiệu quả thật bằng số liệu, giao diện nổi tương tác 2 chiều cực kỳ linh hoạt. |

> **Nguyên tắc kiểm thử bắt buộc trước khi Live**: Mọi thay đổi sau khi triển khai đều phải chạy kiểm chứng đủ chu kỳ trên **Testnet** (kiểm tra khớp `LIMIT_MAKER`, `LIMIT TP`, `STOP_MARKET`, Partial TP, Trailing Stop, ngắt mạng giữa chừng, và đối soát `realizedPnl` + `commission` trên Binance Testnet) trước khi bật chế độ `LIVE`.

# Lộ trình Nâng cấp Giao diện (UI/UX) — BotFT (`lotrinh.md`)

> Tài liệu này tổng hợp toàn bộ kế hoạch từ `nangcapui_3a6a6c06.md` theo phong cách **Institutional Quant Terminal**, **kèm kết quả đối chiếu trực tiếp với từng file mã nguồn thực tế trong repo BotFT**, chỉ rõ phần nào đã có sẵn, chỗ nào code mẫu nháp bị lệch chữ ký/thiếu state/nguy cơ làm mất tính năng cũ (regression) hoặc vượt trần số dòng (`< 400` dòng/file), đồng thời cung cấp code mẫu Kotlin/Compose đã hiệu chỉnh chuẩn xác để triển khai theo 4 pha an toàn.

---

## Phần 0. Đối chiếu Chi tiết với Mã nguồn Thực tế

### A. Điểm mạnh & Thành phần ĐÃ CÓ SẴN trong codebase (Xác nhận đúng)
| Hạng mục trong `nangcapui` | Vị trí thực tế trong repo | Kết quả kiểm chứng |
| :--- | :--- | :--- |
| Bảng màu tối & Typography tài chính (`#0B0E14`, `#151B26`, `Inter`, `JetBrains Mono` `tnum`, xanh/đỏ `#00D084` / `#FF4D6A` cho PnL & nến) | `core/designsystem/.../theme/BotFTTheme.kt:20-60` | **Khớp 100%**. Lưu ý `BotColors.Purple` (`line 38-39`) cố tình alias về `#9AA8BC` để chống "rainbow noise" — do đó màu AI `#7C5CFF` cần tách thành token riêng `BotDesignTokens.AiPrimary` thay vì sửa `BotColors.Purple`. |
| Chart đã có đường SL / Entry / TP nét đứt & Label giá trục phải (`TP +R`, `BE`, `SL -%`, `E`) | `core/designsystem/.../components/CandlestickChartSuite.kt:218-234, 381-400` & `CandlestickSubPanels.kt:238-255` | **Đã có sẵn** (`drawRect` vùng TP/SL + `drawLine` nét đứt + `PriceAxisTag` bên trục phải). |
| Chart đã có dải Bollinger Bands mờ & đếm ngược nến | `CandlestickChartSuite.kt:236-260` & `ChartScreen.kt:225-226` | **Đã có sẵn** (`band` fill `alpha = 0.08f` + `countdownText`). Cần bổ sung phần *nhấn màu vùng BB Squeeze Coil* khi độ rộng dải BB bị nén và gọn hóa header. |
| AI Floating Pet đã có Glass panel, auto-fade `4.5s`, bubble `maxLines = 2`, pill telemetry | `app/.../ui/overlay/AiFloatingPetOverlay.kt` & `AiOverlayPanel.kt:89-96` | **Đã có sẵn khung nền**, cần nâng cấp thêm viền gradient xoay khi `isThinking`, quick-action chips trên bubble (`Duyệt` / `Xem Log`), và AI Decision Timeline. |
| Nút Reset chuỗi thua & Safety Halt | `SettingsApiSafetyTab.kt:145`, `BotRuntimeManager.kt:628`, `DashboardCards.kt:145-184` | **Đã có sẵn** (logic Reset hoạt động cho Paper/Testnet, Dashboard hiển thị 5 chấm loss streak + cooldown). |

---

### B. Phát hiện Lệch chuẩn, Thiếu hụt Data/Wiring & Nguy cơ Regression (BẮT BUỘC XỬ LÝ)

1. **Có 2 hàm `PositionRangeBar` trùng tên nhưng lệch chữ ký & thiếu thông số:**
   - `QuantComponents.kt:296`: `PositionRangeBar(sideLabel: String, entryPrice, currentPrice, stopPrice, targetPrice, isBreakeven)` — **không còn được màn hình nào gọi** (trùng lặp thừa).
   - `QuantCharts.kt:238`: `PositionRangeBar(side: PositionSide, stop, entry, mark, target)` — đang được gọi tại `DashboardCards.kt:344` và `PositionsScreen.kt:286`, nhưng **chưa nhận** `isBreakeven`, `partialTpTaken`, `slPct` nên chưa vẽ được mốc vàng `BE / PT` và badge `%+.2fR`.
   - **Giải pháp:** Hợp nhất thành 1 component chuẩn **`PositionRangeBarV2`** (đặt ở file mới `QuantComponentsV2.kt`), hỗ trợ chuẩn 2 chiều `LONG` (`SL < Entry < TP`) và `SHORT` (`SL > Entry > TP`), hiển thị `BE`/`PT` marker + con trỏ Mark phát sáng + badge `+R`, đồng thời xóa bản trùng lặp thừa ở `QuantComponents.kt`.

2. **Code mẫu `HeroEquityCardV2` trong `nangcapui` làm MẤT dữ liệu quan trọng của `DashboardHeroEquityCard`:**
   - `DashboardHeroEquityCard` hiện tại (`DashboardCards.kt:70-187`) có **3 khối**: (1) Equity + Day PnL + Realized/uPnL, (2) **3 thanh `GuardMeter` (`dayLoss`, `drawdown`, `tradesToday`)**, và (3) **Loss Streak 5 chấm tròn + đếm ngược cooldown**.
   - Code mẫu `HeroEquityCardV2` trong tài liệu gốc chỉ vẽ phần (1) — **bỏ mất 3 `GuardMeter` và `Loss Streak`**, đồng thời phần mô tả ghi "3 cột KPI (`Realized`, `uPnL`, `Win% / PF`)" và "Mini Equity Area Sparkline" nhưng code mẫu lại chỉ viết 2 cột và thiếu cả sparkline lẫn `Win% / PF`!
   - Ngoài ra `DashboardViewModel.kt:46` đã gọi `runtime.computeAnalytics(...)` (`TradeAnalytics` có `winRatePct` và `profitFactor`), nhưng `DashboardUiState` (`DashboardContract.kt`) **chưa truyền 2 trường này ra UI**.
   - **Giải pháp:** Mở rộng `DashboardUiState` thêm `winRatePct`, `profitFactor`; nâng cấp `HeroEquityCardV2` giữ đầy đủ **3 cột KPI + Mini Equity Sparkline + 3 `GuardMeter` (Gradient + Threshold Ticks 50%/80%) + Loss Streak Dots**.

3. **Thiếu dữ liệu thật cho `Regime & Bot Mind Strip` và `Market Matrix`:**
   - `SymbolMarketSnapshot` (`TradingModels.kt:440`) hiện chỉ có `atrRegimeLabel: String` (`"OK"`, `"SIDEWAY"`, `"LOW VOL"`...), `adx`, `rsi`, `atrPct`, `strategySignals`, `consensusCount`, `skipHint`, `sparkline`, `fundingRate`, `spreadPct` — **chưa có** `adaptiveRegime: AdaptiveRegime?` hay `bestConvictionScore: Int?`.
   - `DashboardUiState` cũng chưa có trường tổng hợp trạng thái `AdaptiveRegime` chủ đạo, điểm `conviction` cao nhất hiện hành, hoặc số slot AI đang theo dõi.
   - **Giải pháp:** Tính `adaptiveRegime` (qua `AdaptiveRegimeDetector`) và `convictionScore` (hoặc điểm đồng thuận có trọng số) ngay trong `MarketDataFeed.kt`, gắn vào `SymbolMarketSnapshot` và tổng hợp lên `DashboardUiState` để strip & ticker cards hiển thị **dữ liệu định lượng thật 100%**.

4. **Quick Actions trên `PositionsScreen` (`Dời BE`, `Chốt 50%`, `Đóng`) & Nút `Duyệt` trên Bubble AI (Quy tắc No Dead-End UI):**
   - Kiểm tra `PositionsContract.kt` và `BotRuntimeManager.kt:549`: hiện **chỉ có `closePosition(key)`**. Chưa có hàm thực thi `movePositionToBreakeven(key)` và `takePartialPosition(key, 0.5)`.
   - **Giải pháp:** Bổ sung thật `moveSlotToBreakeven(key)` và `takePartialSlot(key, 0.5)` vào `TradingEngine` + `BotRuntimeManager` + `PositionsUiEvent` (có bảo vệ `ConfirmActionDialog` hoặc kiểm tra `minQty`/`minNotional`, cập nhật SL/Protection Orders thật trên Paper/Testnet/Live). Chỉ bật nút `Dời BE` khi `!slot.plan.breakevenMoved && inProfit`, bật `Chốt 50%` khi `!slot.plan.partialTpTaken && slot.status == SlotStatus.OPEN`.
   - Tương tự với AI Pet Bubble: chỉ hiện nút `Duyệt` khi `approvals.firstOrNull()` thực sự có thẻ chờ duyệt (bấm gọi thẳng `onApproveCard(approval.id)`), còn khi chỉ là log thông thường thì hiện chip `Xem Log`.

5. **Chart Screen (`ChartScreen.kt` & `CandlestickChartSuite.kt`):**
   - `ChartUiState` chưa truyền `fundingRate` và `nextFundingTimeMs` (dù `SymbolMarketSnapshot` đã có sẵn!) → cần nối từ `MarketDataFeed` snapshot sang `ChartUiState` để gộp vào header gọn kiểu TradingView Mobile.
   - `ChartScreen.kt` hiện dùng `Column.verticalScroll` với chiều cao nến cố định `320.dp` → cần dùng `BoxWithConstraints` hoặc tỷ lệ linh hoạt đảm bảo vùng nến chính chiếm **≥ 65% chiều cao màn hình** ở chế độ mặc định, và bổ sung dải tô nhấn **BB Squeeze Coil** khi độ rộng dải BB nằm vùng nén.

6. **Settings Carousel & Floating Bottom Navigation Bar:**
   - `SettingsPresetMeta` (`SettingsPresetComponents.kt:54`) hiện chưa có 3 thang điểm mini (*Tần suất*, *Rủi ro*, *Hợp Sideway*) → cần bổ sung `frequencyRating: Int`, `riskRating: Int`, `sidewayFitRating: Int` (`1..5`) phản ánh đúng tham số thật của 9 `BotScenarioPreset`, đồng thời giữ bộ lọc `basicModePresetOrder()` ở Basic Mode và nút khôi phục `RestorePreviousPreset`.
   - `MainActivity.kt:212`: khi chuyển `NavigationBar` mặc định sang **Floating Bottom Navigation Bar** (`24.dp` corner, cách đáy `10.dp`), bắt buộc áp `.navigationBarsPadding()`, đảm bảo chiều cao touch target `>= 48.dp`, và cấp `bottomBarClearance` / `contentPadding` đáy hợp lý cho mọi màn hình danh sách (`Dashboard`, `Positions`, `Chart`, `History`, `Settings`) cũng như né vùng `AiCollapsibleBarOverlay`.

7. **Áp lực Kỷ luật Số dòng (`< 400` dòng / file) & Bản đồ tách file:**
   Các file mục tiêu hiện tại đều đã chạm hoặc vượt ngưỡng `400` dòng:
   - `QuantComponents.kt`: **400 dòng** | `SettingsPresetComponents.kt`: **403 dòng** | `CandlestickChartSuite.kt`: **432 dòng**
   - `DashboardCards.kt`: **466 dòng** | `DashboardScreen.kt`: **503 dòng** | `AiOverlayPanel.kt`: **520 dòng** | `ChartScreen.kt`: **521 dòng**
   - **Chiến lược bắt buộc:** Tuyệt đối **không nhồi thêm** vào các file trên. Mọi UI V2 mới sẽ tách ra thành các file chuyên biệt (`< 350` dòng) và thu gọn phần cũ đang quá dài để **100% file sau nâng cấp đều < 400 dòng**.

---

## Phần 1. Kiến trúc Tách file & Tuân thủ Chuẩn UI/UX

### 1.1. Bản đồ Module & File mới / File tách nhỏ
| Module | File hiện tại (đang lớn) | File mới tách ra / chỉnh sửa (Mục tiêu < 400 dòng) |
| :--- | :--- | :--- |
| `:core:designsystem` | `BotFTTheme.kt` (114), `QuantComponents.kt` (400), `CandlestickChartSuite.kt` (432) | • Tạo `QuantDesignTokens.kt` (`BotDesignTokens`, `ElevatedQuantCard`, `LivePulseDot`, `GuardMeterV2`)<br>• Tạo `QuantComponentsV2.kt` (`PositionRangeBarV2`, `RegimeChip`, `ConvictionBadge`, `AreaSparkline`)<br>• Xóa bản `PositionRangeBar` thừa trong `QuantComponents.kt` (~295 dòng)<br>• Tách helper gesture/axis khỏi `CandlestickChartSuite.kt` sang `CandlestickOverlayDrawer.kt` (< 360 dòng mỗi file) |
| `:feature:dashboard` | `DashboardScreen.kt` (503), `DashboardCards.kt` (466) | • Mở rộng `DashboardContract.kt` & `DashboardViewModel.kt` (`winRatePct`, `profitFactor`, `activeRegime`, `topConvictionScore`, `watchingSlotsCount`)<br>• Tạo `DashboardHeroV2.kt` (`HeroEquityCardV2` + `RegimeMindStrip`)<br>• Tạo `DashboardMatrixCards.kt` (`SymbolMatrixRowCard` mới) và rút gọn `DashboardScreen.kt` + `DashboardCards.kt` về < 350 dòng |
| `:feature:positions` | `PositionsScreen.kt` (387) | • Mở rộng `PositionsContract.kt`, `BotRuntimeManager`, `TradingEngine` cho `Dời BE` & `Chốt 50%`<br>• Tách `PositionCardV2` & `ExchangeExternalPositionCard` sang `PositionCards.kt` (< 300 dòng mỗi file) |
| `:feature:chart` | `ChartScreen.kt` (521) | • Mở rộng `ChartContract.kt` & `ChartViewModel` (`fundingRate`, `nextFundingTimeMs`)<br>• Tách `ChartHeaderBar.kt` (header TradingView compact + Funding countdown) & đưa `ChartScreen.kt` xuống < 350 dòng |
| `:feature:settings` | `SettingsPresetComponents.kt` (403) | • Tạo `SettingsPresetCarousel.kt` (Horizontal Carousel Cards + 3 mini rating bars)<br>• Giữ `SettingsPresetComponents.kt` < 300 dòng cho metadata & active banner |
| `:app` | `MainActivity.kt` (355), `AiOverlayPanel.kt` (520), `AiControlCenterSheet.kt` (267) | • Tạo `FloatingQuantNavBar.kt` (Floating Bottom Bar + safe bottom insets)<br>• Tạo `AiDecisionTimeline.kt` (Timeline dọc trong `AiControlCenterSheet`)<br>• Cập nhật `AiFloatingPetOverlay.kt` (Orb viền gradient xoay khi thinking + bubble quick actions) và tách log list khỏi `AiOverlayPanel.kt` để đưa về < 380 dòng |

### 1.2. Tiêu chuẩn Accessibility, Touch Target & Responsive (Bắt buộc)
- Mọi nút/chip/item tương tác đều dùng `Modifier.minimumInteractiveComponentSize()` trước `.size()`/`.clickable()` (đảm bảo tối thiểu `48.dp × 48.dp`).
- Mọi thành phần chính và thẻ tương tác gắn `Modifier.testTag("...")` dạng `snake_case` và `contentDescription` rõ nghĩa.
- Mọi danh sách cuộn truyền `contentPadding = PaddingValues(bottom = ...)` đủ thoáng để **Floating Bottom Navigation Bar** và **AI Overlay** không che mất card cuối.
- Màu AI `#7C5CFF` → `#4DA3FF` chỉ áp dụng cho lớp **AI Copilot / Orb / Timeline / Badge AI**, tuyệt đối không lạm dụng lên PnL hay thanh giá để giữ nguyên tính kỷ luật tài chính.

---

## Phần 2. Đặc tả Thiết kế & Code Mẫu Đã Hiệu chỉnh

### 2.1. Design System (`QuantDesignTokens.kt` & `QuantComponentsV2.kt`)

#### a) `BotDesignTokens`, `ElevatedQuantCard`, `LivePulseDot`
```kotlin
package com.nexo.binance.core.designsystem.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nexo.binance.core.designsystem.theme.BotColors

object BotDesignTokens {
    val GlassBorderTop = Color(0x28FFFFFF)
    val GlassBorderBottom = Color(0x0AFFFFFF)

    // AI Copilot accent (Violet -> Electric Blue), tách riêng khỏi PnL colors
    val AiPrimary = Color(0xFF7C5CFF)
    val AiSecondary = Color(0xFF4DA3FF)
    val AiGlow = Color(0x227C5CFF)
    val AiGradientBrush = Brush.linearGradient(listOf(AiSecondary, AiPrimary))

    val CardGradientBrush = Brush.verticalGradient(
        colors = listOf(Color(0xFF1A2232), Color(0xFF121824))
    )
    val GlassBorderBrush = Brush.verticalGradient(
        colors = listOf(GlassBorderTop, GlassBorderBottom)
    )
}

@Composable
fun ElevatedQuantCard(
    modifier: Modifier = Modifier,
    glowColor: Color? = null,
    cornerRadius: Dp = 18.dp,
    contentPadding: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val borderBrush = if (glowColor != null) {
        Brush.verticalGradient(listOf(glowColor.copy(alpha = 0.55f), glowColor.copy(alpha = 0.14f)))
    } else {
        BotDesignTokens.GlassBorderBrush
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(BotDesignTokens.CardGradientBrush)
            .then(
                if (glowColor != null) {
                    Modifier.background(
                        Brush.radialGradient(
                            colors = listOf(glowColor.copy(alpha = 0.10f), Color.Transparent),
                            radius = 520f
                        )
                    )
                } else Modifier
            )
            .border(1.dp, borderBrush, shape)
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

@Composable
fun LivePulseDot(
    color: Color,
    active: Boolean,
    size: Dp = 8.dp,
    contentDesc: String? = null
) {
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val scale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (active) 2.2f else 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1300, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulseScale"
    )
    val alpha by infiniteTransition.animateFloat(
        initialValue = if (active) 0.55f else 0f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1300, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulseAlpha"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size * 2.2f)
            .then(if (contentDesc != null) Modifier.semantics { contentDescription = contentDesc } else Modifier)
    ) {
        if (active) {
            Box(
                modifier = Modifier
                    .size(size)
                    .scale(scale)
                    .clip(CircleShape)
                    .background(color.copy(alpha = alpha))
            )
        }
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(color)
        )
    }
}
```

#### b) `GuardMeterV2` (Gradient Xanh → Vàng → Đỏ + Vạch mốc 50% & 80%)
```kotlin
@Composable
fun GuardMeterV2(
    label: String,
    valueText: String,
    progress: Float,
    modifier: Modifier = Modifier,
    neutralColor: Color? = null
) {
    val clamped = progress.coerceIn(0f, 1f)
    val barBrush = if (neutralColor != null) {
        Brush.horizontalGradient(listOf(neutralColor.copy(alpha = 0.75f), neutralColor))
    } else {
        Brush.horizontalGradient(
            0.0f to BotColors.Profit,
            0.55f to BotColors.Warning,
            1.0f to BotColors.Loss
        )
    }

    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = label, style = MaterialTheme.typography.bodySmall, color = BotColors.TextSecondary)
            Text(text = valueText, style = MaterialTheme.typography.labelMedium, color = BotColors.TextPrimary)
        }
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(7.dp)
                .clip(RoundedCornerShape(50))
                .background(BotColors.Border)
                .drawBehind {
                    if (clamped > 0f) {
                        drawRect(
                            brush = barBrush,
                            size = androidx.compose.ui.geometry.Size(size.width * clamped, size.height)
                        )
                    }
                    // Vạch mốc cảnh báo 50% và 80%
                    listOf(0.50f, 0.80f).forEach { tick ->
                        val x = size.width * tick
                        drawLine(
                            color = Color.White.copy(alpha = 0.55f),
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = 2f
                        )
                    }
                }
        )
    }
}
```

#### c) `PositionRangeBarV2` (Hợp nhất chuẩn 2 chiều `LONG`/`SHORT` + mốc `BE/PT` + badge `+R`)
> Khắc phục hoàn toàn lỗi code mẫu `QuantComponents.kt:296` trước đây không xử lý đúng chiều `SHORT` và thiếu mốc `BE / PT`.
```kotlin
@Composable
fun PositionRangeBarV2(
    side: PositionSide,
    stop: Double,
    entry: Double,
    mark: Double,
    target: Double,
    slPct: Double,
    isBreakeven: Boolean,
    partialTaken: Boolean,
    modifier: Modifier = Modifier
) {
    val minP = minOf(stop, entry, mark, target)
    val maxP = maxOf(stop, entry, mark, target)
    val span = kotlin.math.max(0.00001, maxP - minP)

    fun fracOf(price: Double): Float = if (side == PositionSide.LONG) {
        ((price - minP) / span).toFloat().coerceIn(0f, 1f)
    } else {
        ((maxP - price) / span).toFloat().coerceIn(0f, 1f)
    }

    val riskDist = if (slPct > 0.0 && entry > 0.0) entry * slPct else kotlin.math.abs(entry - stop).takeIf { it > 0.0 }
    val rNow = riskDist?.let {
        val diff = if (side == PositionSide.LONG) mark - entry else entry - mark
        diff / it
    }
    val entryF = fracOf(entry)
    val stopF = fracOf(stop)
    val markF = fracOf(mark)
    val inProfit = if (side == PositionSide.LONG) mark >= entry else mark <= entry
    val rColor = if (inProfit) BotColors.Profit else BotColors.Loss

    // Mốc 1.0R tham chiếu cho Breakeven / Partial TP
    val oneRPrice = riskDist?.let { if (side == PositionSide.LONG) entry + it else entry - it }
    val oneRF = oneRPrice?.let(::fracOf)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (isBreakeven) "BE ${DecimalMath.formatPrice(stop)}" else "SL ${DecimalMath.formatPrice(stop)}",
                fontSize = 10.sp,
                fontFamily = MonoFontFamily,
                color = if (isBreakeven) BotColors.Warning else BotColors.Loss
            )
            StatusPill(
                label = rNow?.let { String.format(java.util.Locale.US, "%+.2fR", it) } ?: "—",
                color = rColor
            )
            Text(
                text = "TP ${DecimalMath.formatPrice(target)}",
                fontSize = 10.sp,
                fontFamily = MonoFontFamily,
                color = BotColors.Profit
            )
        }
        Spacer(Modifier.height(4.dp))
        Canvas(modifier = Modifier.fillMaxWidth().height(20.dp)) {
            val cy = size.height / 2f
            drawLine(BotColors.BorderStrong, Offset(0f, cy), Offset(size.width, cy), strokeWidth = 8f, cap = StrokeCap.Round)
            val startX = kotlin.math.min(entryF, markF) * size.width
            val endX = kotlin.math.max(entryF, markF) * size.width
            drawLine(rColor, Offset(startX, cy), Offset(endX, cy), strokeWidth = 8f, cap = StrokeCap.Round)

            // SL / BE marker thực tế
            drawCircle(if (isBreakeven) BotColors.Warning else BotColors.Loss, radius = 6f, center = Offset((stopF * size.width).coerceIn(6f, size.width - 6f), cy))
            // Mốc 1R BE/PT (vạch vàng)
            oneRF?.let { f ->
                val x1r = f * size.width
                drawLine(if (partialTaken) BotColors.Profit else BotColors.Warning, Offset(x1r, cy - 6f), Offset(x1r, cy + 6f), strokeWidth = 2.5f)
            }
            // TP marker
            drawCircle(BotColors.Profit, radius = 6f, center = Offset(size.width - 6f, cy))
            // Entry marker (vạch trắng)
            drawLine(Color.White, Offset(entryF * size.width, cy - 8f), Offset(entryF * size.width, cy + 8f), strokeWidth = 3f)
            // Mark Price phát sáng
            val mx = (markF * size.width).coerceIn(8f, size.width - 8f)
            drawCircle(rColor.copy(alpha = 0.28f), radius = 12f, center = Offset(mx, cy))
            drawCircle(rColor, radius = 7f, center = Offset(mx, cy))
            drawCircle(Color.White, radius = 3f, center = Offset(mx, cy))
        }
    }
}
```

---

### 2.2. Dashboard (`DashboardHeroV2.kt` & `DashboardMatrixCards.kt`)

1. **`HeroEquityCardV2` hoàn chỉnh (Không bỏ sót KPI, Sparkline, GuardMeters hay Loss Streak):**
   - Header: `LivePulseDot` (active khi `st.isServiceRunning`) + `"TỔNG TÀI SẢN (EQUITY)"` + **Day PnL `StatusPill`**.
   - Số dư Equity `30.sp` `MonoFontFamily` với `animateFloatAsState` (500ms).
   - **Mini Equity Area Sparkline** mờ (vẽ trực tiếp từ `st.equityCurve.takeLast(24).map { it.equity }`, `height(34.dp)`) nằm ngay dưới con số Equity.
   - **3 cột KPI rõ ràng:** `Ví thực (Realized)` | `Đang gồng (uPnL)` | `Win% / PF` (được expose từ `DashboardViewModel` qua `analytics.winRatePct` & `analytics.profitFactor`).
   - **Khu vực Risk & Streak:** giữ đủ **3 `GuardMeterV2`** (`dayLoss`, `drawdown`, `tradesToday/maxDailyTrades`) bên trái + **Loss Streak 5 chấm tròn & Cooldown countdown** bên phải (tương đương 100% tính năng `DashboardHeroEquityCard` cũ nhưng đẹp và dễ đọc hơn hẳn).

2. **`RegimeMindStrip` (Mới — đặt ngay dưới Hero Card):**
   - Một hàng pill cuộn ngang (`horizontalScroll`) hiển thị 3 chỉ báo "Tư duy Bot":
     - **Regime chủ đạo:** `QUIET_RANGE` / `CLEAN_TREND` / `SQUEEZE_COIL` / `CHOPPY_WHIPSAW` / `VOLATILITY_SHOCK` (kèm màu ngữ nghĩa dịu).
     - **Tín hiệu / Conviction:** `Conviction XX/100` (lấy giá trị cao nhất từ `marketSnapshots`, thanh tiến trình mini `4.dp`).
     - **Trạng thái AI:** `"AI Hybrid • ${quotaStatus}"` hoặc `"Watching ${st.activeSlots.size} slots"` (dùng `BotDesignTokens.AiGradientBrush` làm viền mảnh).

3. **Market Matrix Ticker Row Cards (`DashboardMatrixCards.kt`):**
   - Giữ dạng lưới hoặc hàng thẻ ticker gọn (`ElevatedQuantCard(contentPadding = 12.dp)`):
     - Dòng đầu: Tên cặp + Giá Mark + `% change` + **Regime Chip** (`RANGE`, `TREND`, `SQUEEZE`, `CHOP`, `SHOCK`).
     - Giữa: `MiniSparkline` (đường + tô gradient mờ sẵn có trong `QuantCharts.kt`).
     - Cuối: **Signal / Conviction Pill** (VD: `LONG • 78/100` hoặc `WAIT • ADX 15`) thay cho dòng `skipHint` dài ngoằng; chạm vào card mở Sheet/Dialog chi tiết hoặc nhảy thẳng sang tab `Chart`.

---

### 2.3. Positions Screen (`PositionsScreen.kt`, `PositionCards.kt`, & Engine Quick Actions)

1. **`PositionCardV2`:**
   - Dùng `ElevatedQuantCard(glowColor = sideColor.copy(alpha = 0.7f))`.
   - Hiển thị **Tag Chiến lược** (`[SW] Sweep`, `[SQ] Squeeze`, `[MR] Mean Rev`...) + **AI Boost Badge** (nếu `slot.riskMult > BigDecimal.ONE`, hiển thị pill gradient AI `AI +${((riskMult - 1)*100).roundToInt()}%`) + badge `BE` / `PT 50%` / `Consensus`.
   - Dùng **`PositionRangeBarV2`** có `BE/PT` marker & badge `+R`.
   - **Hàng nút Quick Actions (1 hàng, chạm tối thiểu `48.dp`, nối thật vào Engine):**
     - `Dời BE`: kích hoạt khi `slot.status == OPEN && !slot.plan.breakevenMoved && inProfit` → gọi `PositionsUiEvent.RequestMoveBe(slot.key)` → `runtime.moveSlotToBreakeven(key)` (cập nhật `stopPrice` về entry ± phí + đặt lại protection order).
     - `Chốt 50%`: kích hoạt khi `slot.status == OPEN && !slot.plan.partialTpTaken` → gọi `PositionsUiEvent.RequestPartialClose(slot.key)` → `runtime.takePartialSlot(key, 0.5)` (đóng 50% qty hợp lệ theo `minQty/minNotional`, đánh dấu `partialTpTaken = true`).
     - `Đóng`: giữ nguyên hộp thoại `ConfirmActionDialog` đóng `100%` vị thế.

---

### 2.4. Chart Screen (`ChartHeaderBar.kt` & `CandlestickChartSuite.kt`)

1. **Header gọn kiểu TradingView Mobile (`ChartHeaderBar.kt`):**
   - Gộp **Symbol selector** (`BTCUSDT ▾`) + **Live Mark Price** + **`% 24h`** + **Funding Rate & Countdown** (`F:+0.010% • 02:14:05`) + nút `Refresh` / `Settings` (`48.dp`) thành header 2 tầng siêu gọn.
   - Đẩy `ChartUiState` nhận `fundingRate` & `nextFundingTimeMs` từ `SymbolMarketSnapshot`.
   - Tính chiều cao vùng nến chính bằng `BoxWithConstraints` sao cho ở chế độ chuẩn nến chiếm **≥ 65% chiều cao màn hình** (kể cả trên máy màn hình dài hay tablet).
2. **Nâng cấp Overlay trên Nến (`CandlestickChartSuite.kt`):**
   - Giữ toàn bộ đường nét đứt `SL / Entry / TP` + `PriceAxisTag` trục phải đã có.
   - Bổ sung tô nhấn dải **Bollinger Squeeze Coil** (vùng nền tím-lam nhạt `AiPrimary.copy(alpha = 0.08f)` + viền chấm tại những nến có `(bbUpper - bbLower) / bbMid` hẹp thuộc `25%` thấp nhất của cửa sổ).

---

### 2.5. AI Floating Pet & Decision Timeline (`AiFloatingPetOverlay.kt`, `AiDecisionTimeline.kt`)

1. **AI Orb với viền Gradient xoay khi `isThinking`:**
   - Khi `thought.isThinking == true`, vẽ vòng tròn viền bằng `SweepGradient` (`#4DA3FF` → `#7C5CFF` → `#4DA3FF`) kết hợp `animateFloat` quay `0f..360f` (`tween(1800, LinearEasing)`), thay cho viền 1 màu tĩnh hiện tại.
2. **Bong bóng Thought Glassmorphism + Quick Action Chips:**
   - Bong bóng dùng `Color(0xE6141A26)` + viền sáng mỏng `GlassBorderTop`, giữ tối đa 2 dòng text.
   - Thêm hàng chip nhanh phía dưới dòng text (đạt chuẩn touch `48.dp`):
     - Nếu `approvals.isNotEmpty()`: chip **`Duyệt`** (gọi thẳng `onApproveCard(approvals.first().id)`) + chip **`Xem Log`** (mở `AiGlassLogPanel`).
     - Nếu không có approval chờ duyệt: chip **`Xem Log`** + chip **`Đóng`** (`onDismissBubble`).
3. **AI Decision Timeline trong `AiControlCenterSheet.kt`:**
   - Thêm mục/tab **`Timeline`** (trong `AiControlCenterSheet`, dùng `AiDecisionTimeline.kt` riêng < 250 dòng):
     - Tổng hợp dòng thời gian dọc từ các sự kiện `AI-ENTRY`, `AI-WATCH`, `AI-TUNE`, `AI-GUARD`, `AI-COACH`, kèm điểm nối dọc & badge kết quả trích xuất chuẩn (`DUYỆT 1.2x`, `CHỐT 50%`, `DỜI BE`, `TỪ CHỐI`, `ÁP DỤNG TUNER`).

---

### 2.6. Settings Preset Carousel & Floating Bottom Navigation (`SettingsPresetCarousel.kt`, `FloatingQuantNavBar.kt`)

1. **Horizontal Preset Visual Carousel (`SettingsPresetCarousel.kt`):**
   - Bổ sung 3 thuộc tính đánh giá (`1..5`) cho `SettingsPresetMeta`:
     - `freqScore` (*Tần suất lệnh*)
     - `riskScore` (*Mức rủi ro*)
     - `sidewayScore` (*Hợp Sideway*)
   - Chuyển danh sách dọc dài trên `SettingsGeneralTab` & `SettingsBasicContent` sang **`LazyRow` Carousel** các thẻ rộng `248.dp`, hiển thị: Tên Preset + Tag khung giờ (`1m→5m`, `15m→1h`...) + Mô tả 2 dòng + **3 thanh mini 5 nấc** (*Tần suất*, *Rủi ro*, *Sideway*).
   - Giữ nguyên nút `RestorePreviousPreset` và dialog xem diff trước khi áp dụng (`ConfirmActionDialog`).
2. **Floating Bottom Navigation Bar (`FloatingQuantNavBar.kt`):**
   - Thay `NavigationBar` phẳng toàn chiều rộng trong `MainActivity.kt` bằng `FloatingQuantNavBar`:
     - `Surface` bo tròn `24.dp`, đặt cách 2 mép `12.dp`, cách đáy `10.dp` + `.navigationBarsPadding()`, nền bán trong suốt `Color(0xEB151B26)`, viền `GlassBorderBrush`.
     - Tab đang chọn có pill sáng `BotColors.AccentSoft` + icon filled; mọi tab đảm bảo chiều cao tối thiểu `48.dp` (`minHeight = 56.dp`) và giữ nguyên `testTag("nav_dashboard")`, `"nav_chart"`, `"nav_history"`, `"nav_settings"`.
     - Bổ sung `bottomInset` / `contentPadding(bottom = 92.dp)` ở các màn hình chính để không bị che item cuối.

---

## Phần 3. Lộ trình Triển khai Từng Pha (Chưa thực hiện)

> Quy tắc: Làm cuốn chiếu từng Pha, đảm bảo **100% file sau sửa < 400 dòng**, chạy `./gradlew :core:engine:test :app:testDebugUnitTest --console=plain` hoặc `compile_applet` xác nhận xanh trước khi chuyển Pha kế tiếp.

### Pha 1 — Design System Tokens & Core Components V2
- [x] **1.1** Tạo `core/designsystem/.../components/QuantDesignTokens.kt`: `BotDesignTokens`, `ElevatedQuantCard`, `LivePulseDot`, `GuardMeterV2`.
- [x] **1.2** Tạo `core/designsystem/.../components/QuantComponentsV2.kt`: `PositionRangeBarV2`, `RegimeChip`, `ConvictionPill`.
- [x] **1.3** Dọn bỏ `PositionRangeBar` trùng lặp thừa trong `QuantComponents.kt` (giữ file < 300 dòng).

### Pha 2 — Dashboard V2 & Nối Dữ liệu Regime/Conviction/Analytics
- [x] **2.1** Nối dữ liệu thật: thêm `adaptiveRegime` & `convictionScore` vào `SymbolMarketSnapshot` (`TradingModels.kt` + `MarketDataFeed.kt`), và thêm `winRatePct`, `profitFactor`, `activeRegime`, `topConvictionScore` vào `DashboardContract.kt` + `DashboardViewModel.kt`.
- [x] **2.2** Tạo `DashboardHeroV2.kt`: `HeroEquityCardV2` (30sp animated counter, Day PnL pill, Mini Equity Sparkline, 3 cột KPI, 3 `GuardMeterV2`, Loss Streak Dots + Cooldown) và `RegimeMindStrip`.
- [x] **2.3** Tạo `DashboardMatrixCards.kt`: `SymbolMatrixCardV2` (Regime Chip + Area Sparkline + Signal/Conviction Pill, chạm mở Chart hoặc xem chi tiết skipHint) & rút gọn `DashboardScreen.kt` + `DashboardCards.kt` xuống < 350 dòng.

### Pha 3 — Positions Quick Actions (Nối Engine Thật) & Chart Terminal Nâng cấp
- [x] **3.1** Nối thật `moveSlotToBreakeven(key)` & `takePartialSlot(key, 0.5)` trong `TradingEngine` + `BotRuntimeManager` + `PositionsContract.kt` + `PositionsViewModel` (có kiểm tra `minQty/minNotional` and cập nhật protection orders).
- [x] **3.2** Tách `PositionCards.kt` từ `PositionsScreen.kt`: áp dụng `ElevatedQuantCard`, Strategy + AI boost badge, `PositionRangeBarV2`, và hàng nút `Dời BE` / `Chốt 50%` / `Đóng` (chỉ bật khi điều kiện hợp lệ, `48.dp` target).
- [x] **3.3** Mở rộng `ChartContract.kt` + `ChartViewModel` with `fundingRate` & `nextFundingTimeMs`; tách `ChartHeaderBar.kt` (header TradingView compact), tối ưu chiều cao chart `>= 65%` màn hình, and thêm highlight vùng **BB Squeeze Coil** trong `CandlestickChartSuite.kt` (tách file phụ nếu cần để < 400 dòng).

### Pha 4 — AI Orb/Timeline, Settings Preset Carousel & Floating Bottom Nav
- [x] **4.1** Nâng cấp `AiFloatingPetOverlay.kt`: Orb có viền gradient xoay `#4DA3FF → #7C5CFF` when `isThinking`, bong bóng glassmorphism 2 dòng kèm chip nhanh `Duyệt` (khi có approval) / `Xem Log`.
- [x] **4.2** Tạo `AiDecisionTimeline.kt` & tích hợp vào `AiControlCenterSheet.kt`; tách log list khỏi `AiOverlayPanel.kt` để mọi file < 380 dòng.
- [x] **4.3** Tạo `SettingsPresetCarousel.kt` (thêm 3 thanh mini *Tần suất*, *Rủi ro*, *Hợp Sideway* for 9 Preset) & rút gọn `SettingsPresetComponents.kt`.
- [x] **4.4** Tạo `FloatingQuantNavBar.kt` & cập nhật `MainActivity.kt` + `contentPadding(bottom = 92.dp)` an toàn cho các màn hình danh sách; chạy `compile_applet` & unit tests kiểm tra toàn diện.

---

## Phần 4. Tiêu chí Kiểm chứng Hoàn thành
1. **Biên dịch & Test:** `compile_applet` báo thành công và `./gradlew :core:engine:test :app:testDebugUnitTest --console=plain` pass 100% (bao gồm test cho `moveSlotToBreakeven` & `takePartialSlot`).
2. **Kỷ luật kiến trúc & Số dòng:** Không có file UI/ViewModel nào chạm/vượt quá `400` dòng; ranh giới `:feature:*:api` vs `:impl` giữ nguyên.
3. **Không regression & Không nút chết:** Dashboard giữ đủ 3 `GuardMeterV2` + Loss Streak + Cooldown; mọi nút mới (`Dời BE`, `Chốt 50%`, `Duyệt` trên AI Bubble) đều chạy logic thật; toàn bộ nút/chip đạt chuẩn `>= 48.dp`, có `testTag` và `navigationBarsPadding()` an toàn.

package com.nexo.binance.core.designsystem.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.PositionSlot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full terminal-grade Candlestick Chart Suite matching the quant dark mockup:
 * - Right price axis with colored TP / BE / ENTRY / SL badges
 * - Floating crosshair tooltip card with OHLC, % delta, RSI(14), ADX(14), Vol
 * - EMA 8 / EMA 21 / computed EMA 50 / Bollinger Bands envelope
 * - Crossover signal arrows (computed strictly from real candle EMAs)
 * - Volume histogram with header readout & axis
 * - RSI(14) & ADX(14) oscillator panel with 70/30/20 guidelines & labels
 */
@Composable
fun InteractiveCandlestickSuite(
    candles: List<AnalyzedCandle>,
    activeSlot: PositionSlot?,
    showEma: Boolean,
    showBb: Boolean,
    showRsi: Boolean,
    showAdx: Boolean,
    modifier: Modifier = Modifier,
    showEma50: Boolean = true
) {
    var visibleCount by remember { mutableIntStateOf(46) }
    var panOffset by remember { mutableFloatStateOf(0f) }
    var selectedIdx by remember { mutableIntStateOf(-1) }
    var expanded by remember { mutableStateOf(false) }

    val ema50Full = remember(candles) { computeEmaSeries(candles.map { it.candle.close }, 50) }

    val sliceRange = remember(candles, visibleCount, panOffset) {
        if (candles.isEmpty()) 0..0
        else {
            val count = visibleCount.coerceIn(20, min(120, candles.size))
            val maxShift = (candles.size - count).coerceAtLeast(0)
            val shift = panOffset.toInt().coerceIn(0, maxShift)
            val end = candles.size - shift
            val start = (end - count).coerceAtLeast(0)
            start until end
        }
    }

    val slice = remember(candles, sliceRange) {
        if (candles.isEmpty()) emptyList() else candles.subList(sliceRange.first, sliceRange.last + 1)
    }
    val ema50Slice = remember(ema50Full, sliceRange) {
        if (ema50Full.isEmpty()) emptyList() else ema50Full.subList(sliceRange.first, sliceRange.last + 1)
    }

    val transformState = rememberTransformableState { zoomChange, _, _ ->
        visibleCount = (visibleCount / zoomChange).toInt().coerceIn(20, min(120, max(20, candles.size)))
    }

    val activeIdx = selectedIdx.takeIf { it in slice.indices } ?: (slice.lastIndex.coerceAtLeast(0))
    val activeCandle = slice.getOrNull(activeIdx)
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.US) }

    val priceBounds = remember(slice, showBb, activeSlot) {
        val vals = buildList {
            slice.forEach {
                add(it.candle.high)
                add(it.candle.low)
                if (showBb) {
                    it.bbUpper?.let { u -> add(u) }
                    it.bbLower?.let { l -> add(l) }
                }
            }
            activeSlot?.stopPrice?.toDouble()?.let { add(it) }
            activeSlot?.targetPrice?.toDouble()?.let { add(it) }
            activeSlot?.entryPrice?.toDouble()?.let { add(it) }
        }
        val rawMin = vals.minOrNull() ?: 0.0
        val rawMax = vals.maxOrNull() ?: 1.0
        val pad = max(0.0001, (rawMax - rawMin) * 0.06)
        (rawMin - pad) to (rawMax + pad)
    }
    val minP = priceBounds.first
    val maxP = priceBounds.second
    val priceSpan = max(0.0001, maxP - minP)

    val chartHeight = if (expanded) 430.dp else 310.dp
    val axisWidth = 66.dp

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Main Candlestick Chart Area
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(BotColors.SurfaceTerminal)
                .border(1.dp, BotColors.Border, RoundedCornerShape(12.dp))
                .padding(top = 6.dp, bottom = 6.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth().height(chartHeight)) {
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .transformable(state = transformState)
                        .pointerInput(slice.size) {
                            detectHorizontalDragGestures { _, dragAmount ->
                                panOffset = (panOffset + dragAmount * 0.08f).coerceAtLeast(0f)
                            }
                        }
                        .pointerInput(slice.size) {
                            detectTapGestures { offset ->
                                if (slice.isNotEmpty()) {
                                    val idx = ((offset.x / size.width) * slice.size).toInt().coerceIn(0, slice.lastIndex)
                                    selectedIdx = if (selectedIdx == idx) -1 else idx
                                }
                            }
                        }
                ) {
                    val density = LocalDensity.current
                    val wPx = with(density) { maxWidth.toPx() }
                    val hPx = with(density) { maxHeight.toPx() }
                    val padTop = 18f
                    val padBottom = 18f
                    fun yOf(p: Double): Float = (padTop + (1.0 - (p - minP) / priceSpan) * (hPx - padTop - padBottom)).toFloat()

                    Canvas(modifier = Modifier.fillMaxSize()) {
                        if (slice.isEmpty()) return@Canvas
                        val gridColor = BotColors.Border.copy(alpha = 0.50f)
                        for (g in 0..4) {
                            val y = padTop + (size.height - padTop - padBottom) * (g / 4f)
                            drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                        }
                        for (v in 1..3) {
                            val x = size.width * (v / 4f)
                            drawLine(gridColor.copy(alpha = 0.35f), Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                        }

                        val step = size.width / slice.size.toFloat()
                        val bodyW = max(3f, step * 0.62f)
                        val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 7f), 0f)

                        // Active Slot TP/SL Zones
                        activeSlot?.let { slot ->
                            val entry = slot.entryPrice.toDouble()
                            val stop = slot.stopPrice?.toDouble()
                            val target = slot.targetPrice?.toDouble()
                            val ye = yOf(entry)
                            if (target != null) {
                                val yt = yOf(target)
                                drawRect(BotColors.Profit.copy(alpha = 0.10f), Offset(size.width * 0.65f, min(yt, ye)), Size(size.width * 0.35f, abs(yt - ye)))
                                drawLine(BotColors.Profit, Offset(0f, yt), Offset(size.width, yt), strokeWidth = 2f, pathEffect = dash)
                            }
                            if (stop != null) {
                                val ys = yOf(stop)
                                drawRect(BotColors.Loss.copy(alpha = 0.10f), Offset(size.width * 0.65f, min(ys, ye)), Size(size.width * 0.35f, abs(ys - ye)))
                                drawLine(if (slot.plan.breakevenMoved) BotColors.Warning else BotColors.Loss, Offset(0f, ys), Offset(size.width, ys), strokeWidth = 2f, pathEffect = dash)
                            }
                            drawLine(BotColors.Profit.copy(alpha = 0.85f), Offset(0f, ye), Offset(size.width, ye), strokeWidth = 2f, pathEffect = dash)
                        }

                        // Bollinger Bands
                        if (showBb) {
                            val upper = Path(); val lower = Path(); val band = Path()
                            var started = false
                            val lowerPts = mutableListOf<Offset>()
                            slice.forEachIndexed { idx, ac ->
                                val u = ac.bbUpper; val l = ac.bbLower
                                if (u != null && l != null) {
                                    val x = idx * step + step / 2f
                                    val yu = yOf(u); val yl = yOf(l)
                                    if (!started) {
                                        upper.moveTo(x, yu); lower.moveTo(x, yl); band.moveTo(x, yu); started = true
                                    } else {
                                        upper.lineTo(x, yu); lower.lineTo(x, yl); band.lineTo(x, yu)
                                    }
                                    lowerPts += Offset(x, yl)
                                }
                            }
                            if (started && lowerPts.isNotEmpty()) {
                                for (pt in lowerPts.asReversed()) band.lineTo(pt.x, pt.y)
                                band.close()
                                drawPath(band, BotColors.Accent.copy(alpha = 0.10f))
                                drawPath(upper, BotColors.Accent.copy(alpha = 0.65f), style = Stroke(2f))
                                drawPath(lower, BotColors.Accent.copy(alpha = 0.65f), style = Stroke(2f))
                            }
                        }

                        // EMA 50 (computed trend line)
                        if (showEma50) {
                            val p50 = Path(); var s50 = false
                            ema50Slice.forEachIndexed { idx, v ->
                                if (v != null) {
                                    val x = idx * step + step / 2f
                                    if (!s50) { p50.moveTo(x, yOf(v)); s50 = true } else p50.lineTo(x, yOf(v))
                                }
                            }
                            if (s50) drawPath(p50, BotColors.Purple, style = Stroke(2.5f))
                        }

                        // Candlesticks
                        slice.forEachIndexed { idx, ac ->
                            val c = ac.candle
                            val bull = c.close >= c.open
                            val color = if (bull) BotColors.Profit else BotColors.Loss
                            val cx = idx * step + step / 2f
                            drawLine(color, Offset(cx, yOf(c.high)), Offset(cx, yOf(c.low)), strokeWidth = 2f)
                            val top = yOf(max(c.open, c.close))
                            val bot = yOf(min(c.open, c.close))
                            drawRect(color, Offset(cx - bodyW / 2f, top), Size(bodyW, max(2.5f, bot - top)))
                        }

                        // EMA 8 / EMA 21 + real crossover triangles
                        if (showEma) {
                            val fPath = Path(); val sPath = Path()
                            var fs = false; var ss = false
                            slice.forEachIndexed { idx, ac ->
                                val x = idx * step + step / 2f
                                ac.fastEma?.let { if (!fs) { fPath.moveTo(x, yOf(it)); fs = true } else fPath.lineTo(x, yOf(it)) }
                                ac.slowEma?.let { if (!ss) { sPath.moveTo(x, yOf(it)); ss = true } else sPath.lineTo(x, yOf(it)) }
                                if (idx > 0) {
                                    val pf = slice[idx - 1].fastEma; val ps = slice[idx - 1].slowEma
                                    val cf = ac.fastEma; val cs = ac.slowEma
                                    if (pf != null && ps != null && cf != null && cs != null) {
                                        if (pf <= ps && cf > cs) {
                                            val ty = yOf(ac.candle.low) + 12f
                                            val tri = Path().apply {
                                                moveTo(x, ty - 9f); lineTo(x - 7f, ty + 3f); lineTo(x + 7f, ty + 3f); close()
                                            }
                                            drawPath(tri, BotColors.Profit)
                                        } else if (pf >= ps && cf < cs) {
                                            val ty = yOf(ac.candle.high) - 12f
                                            val tri = Path().apply {
                                                moveTo(x, ty + 9f); lineTo(x - 7f, ty - 3f); lineTo(x + 7f, ty - 3f); close()
                                            }
                                            drawPath(tri, BotColors.Loss)
                                        }
                                    }
                                }
                            }
                            if (fs) drawPath(fPath, BotColors.Cyan, style = Stroke(2.5f))
                            if (ss) drawPath(sPath, BotColors.Warning, style = Stroke(2.5f))
                        }

                        // Crosshair vertical line & target marker
                        if (selectedIdx in slice.indices) {
                            val ac = slice[selectedIdx]
                            val cx = selectedIdx * step + step / 2f
                            val cy = yOf(ac.candle.close)
                            val cDash = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                            drawLine(Color.White.copy(alpha = 0.65f), Offset(cx, 0f), Offset(cx, size.height), strokeWidth = 1.5f, pathEffect = cDash)
                            drawCircle(BotColors.SurfaceElevated, radius = 11f, center = Offset(cx, cy))
                            drawCircle(Color.White.copy(alpha = 0.85f), radius = 11f, center = Offset(cx, cy), style = Stroke(1.8f))
                            drawLine(Color.White, Offset(cx - 5f, cy), Offset(cx + 5f, cy), strokeWidth = 1.8f)
                            drawLine(Color.White, Offset(cx, cy - 5f), Offset(cx, cy + 5f), strokeWidth = 1.8f)
                        }
                    }

                    // Expand button (top-left, matching mockup)
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(BotColors.SurfaceElevated.copy(alpha = 0.88f))
                            .border(1.dp, BotColors.BorderStrong, RoundedCornerShape(8.dp))
                            .clickable { expanded = !expanded },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (expanded) Icons.Filled.CloseFullscreen else Icons.Filled.OpenInFull,
                            contentDescription = "Expand chart",
                            tint = BotColors.TextPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    // Floating Crosshair Tooltip (shown on tap, matching mockup)
                    if (selectedIdx in slice.indices && activeCandle != null) {
                        val c = activeCandle.candle
                        val deltaPct = if (c.open > 0.0) ((c.close - c.open) / c.open) * 100.0 else 0.0
                        val bull = c.close >= c.open
                        val alignLeft = selectedIdx > slice.size / 2
                        Box(
                            modifier = Modifier
                                .align(if (alignLeft) Alignment.TopStart else Alignment.TopEnd)
                                .padding(
                                    start = if (alignLeft) 48.dp else 8.dp,
                                    end = 8.dp,
                                    top = 8.dp
                                )
                                .clip(RoundedCornerShape(10.dp))
                                .background(BotColors.Surface.copy(alpha = 0.94f))
                                .border(1.dp, BotColors.BorderStrong, RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Text("Time: ${timeFmt.format(Date(c.openTimeMs))}", fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.TextSecondary)
                                Text("O: ${DecimalMath.formatPrice(c.open)}", fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.TextPrimary)
                                Text("H: ${DecimalMath.formatPrice(c.high)}", fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.TextPrimary)
                                Text("L: ${DecimalMath.formatPrice(c.low)}", fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.TextPrimary)
                                Text(
                                    "C: ${DecimalMath.formatPrice(c.close)} (${DecimalMath.formatPct(deltaPct, true)})",
                                    fontSize = 10.sp,
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (bull) BotColors.Profit else BotColors.Loss
                                )
                                Spacer(Modifier.height(2.dp))
                                Text("RSI(14): ${activeCandle.rsi?.let { "%.1f".format(it) } ?: "-"}", fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.Accent)
                                Text("ADX(14): ${activeCandle.adx?.let { "%.1f".format(it) } ?: "-"}", fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.Purple)
                                Text("Vol: ${formatCompactVolume(c.volume)}", fontSize = 10.sp, fontFamily = MonoFontFamily, color = BotColors.TextSecondary)
                            }
                        }
                    }

                    // Position-aware price tags right-edge overlay inside axis area (drawn cleanly in sibling Box below)
                    val _unused = wPx + hPx
                }

                // Right Price Axis + Colored TP / BE / ENTRY / SL Tags
                BoxWithConstraints(
                    modifier = Modifier
                        .width(axisWidth)
                        .fillMaxHeight()
                        .padding(end = 4.dp)
                ) {
                    val density = LocalDensity.current
                    val hPx = with(density) { maxHeight.toPx() }
                    val padTop = 18f
                    val padBottom = 18f
                    fun yOf(p: Double): Float = (padTop + (1.0 - (p - minP) / priceSpan) * (hPx - padTop - padBottom)).toFloat()

                    for (g in 0..4) {
                        val frac = g / 4.0
                        val price = maxP - frac * priceSpan
                        val y = padTop + (hPx - padTop - padBottom) * frac.toFloat()
                        Text(
                            text = DecimalMath.formatPrice(price),
                            fontSize = 9.sp,
                            fontFamily = MonoFontFamily,
                            color = BotColors.TextSecondary,
                            maxLines = 1,
                            modifier = Modifier.offset { IntOffset(4, (y - 14f).roundToInt()) }
                        )
                    }

                    activeSlot?.let { slot ->
                        slot.targetPrice?.toDouble()?.let { tp ->
                            PriceAxisTag("TP", DecimalMath.formatPrice(tp), BotColors.Profit, BotColors.Background, yOf(tp))
                        }
                        if (slot.plan.breakevenMoved) {
                            slot.stopPrice?.toDouble()?.let { be ->
                                PriceAxisTag("BE", DecimalMath.formatPrice(be), BotColors.Warning, BotColors.Background, yOf(be))
                            }
                        } else {
                            slot.stopPrice?.toDouble()?.let { sl ->
                                PriceAxisTag("SL", DecimalMath.formatPrice(sl), BotColors.Loss, Color.White, yOf(sl))
                            }
                        }
                        PriceAxisTag("E", DecimalMath.formatPrice(slot.entryPrice.toDouble()), BotColors.Accent, BotColors.Background, yOf(slot.entryPrice.toDouble()))
                    }
                }
            }

            // Bottom Time Axis
            if (slice.size >= 4) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = axisWidth, top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val step = (slice.size - 1) / 4
                    for (k in 0..4) {
                        val idx = (k * step).coerceIn(0, slice.lastIndex)
                        Text(
                            text = timeFmt.format(Date(slice[idx].candle.openTimeMs)),
                            fontSize = 9.sp,
                            fontFamily = MonoFontFamily,
                            color = BotColors.TextSecondary
                        )
                    }
                }
            }
        }

        // Volume Histogram Panel
        val volVal = activeCandle?.candle?.volume ?: 0.0
        val maxVol = max(0.0001, slice.maxOfOrNull { it.candle.volume } ?: 1.0)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(BotColors.SurfaceTerminal)
                .border(1.dp, BotColors.Border, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.BarChart, contentDescription = null, tint = BotColors.Accent, modifier = Modifier.size(14.dp))
                Text("Volume", fontSize = 11.sp, color = BotColors.TextPrimary, fontWeight = FontWeight.Medium)
                Text(formatCompactVolume(volVal), fontSize = 11.sp, fontFamily = MonoFontFamily, color = BotColors.Profit, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth().height(54.dp)) {
                Canvas(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    if (slice.isEmpty()) return@Canvas
                    val step = size.width / slice.size.toFloat()
                    val barW = max(2f, step * 0.65f)
                    slice.forEachIndexed { idx, ac ->
                        val h = ((ac.candle.volume / maxVol) * (size.height - 4f)).toFloat()
                        val color = (if (ac.candle.close >= ac.candle.open) BotColors.Profit else BotColors.Loss).copy(alpha = 0.85f)
                        drawRect(color, Offset(idx * step + (step - barW) / 2f, size.height - h), Size(barW, h))
                    }
                }
                Column(
                    modifier = Modifier.width(46.dp).fillMaxHeight().padding(start = 6.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(formatCompactVolume(maxVol), fontSize = 9.sp, fontFamily = MonoFontFamily, color = BotColors.TextSecondary)
                    Text(formatCompactVolume(maxVol / 2.0), fontSize = 9.sp, fontFamily = MonoFontFamily, color = BotColors.TextSecondary)
                    Text("0", fontSize = 9.sp, fontFamily = MonoFontFamily, color = BotColors.TextSecondary)
                }
            }
        }

        // RSI(14) & ADX(14) Dual Panel
        if (showRsi || showAdx) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(BotColors.SurfaceTerminal)
                    .border(1.dp, BotColors.Border, RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (showRsi) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(BotColors.Accent))
                            Text("RSI(14)", fontSize = 11.sp, color = BotColors.TextPrimary)
                            Text(activeCandle?.rsi?.let { "%.1f".format(it) } ?: "-", fontSize = 11.sp, fontFamily = MonoFontFamily, color = BotColors.Accent, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (showAdx) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(BotColors.Purple))
                            Text("ADX(14)", fontSize = 11.sp, color = BotColors.TextPrimary)
                            Text(activeCandle?.adx?.let { "%.1f".format(it) } ?: "-", fontSize = 11.sp, fontFamily = MonoFontFamily, color = BotColors.Purple, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(modifier = Modifier.fillMaxWidth().height(76.dp)) {
                    Canvas(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        if (slice.isEmpty()) return@Canvas
                        fun yOsc(v: Double): Float = ((1.0 - (v.coerceIn(0.0, 100.0) / 100.0)) * (size.height - 10f) + 5f).toFloat()
                        val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                        drawLine(BotColors.BorderStrong, Offset(0f, yOsc(70.0)), Offset(size.width, yOsc(70.0)), strokeWidth = 1f, pathEffect = dash)
                        drawLine(BotColors.BorderStrong, Offset(0f, yOsc(30.0)), Offset(size.width, yOsc(30.0)), strokeWidth = 1f, pathEffect = dash)
                        drawLine(BotColors.Purple.copy(alpha = 0.45f), Offset(0f, yOsc(20.0)), Offset(size.width, yOsc(20.0)), strokeWidth = 1f, pathEffect = dash)

                        val step = size.width / slice.size.toFloat()
                        if (showRsi) {
                            val p = Path(); var started = false
                            slice.forEachIndexed { i, ac ->
                                ac.rsi?.let { v ->
                                    val x = i * step + step / 2f
                                    if (!started) { p.moveTo(x, yOsc(v)); started = true } else p.lineTo(x, yOsc(v))
                                }
                            }
                            if (started) drawPath(p, BotColors.Accent, style = Stroke(2.5f))
                        }
                        if (showAdx) {
                            val p = Path(); var started = false
                            slice.forEachIndexed { i, ac ->
                                ac.adx?.let { v ->
                                    val x = i * step + step / 2f
                                    if (!started) { p.moveTo(x, yOsc(v)); started = true } else p.lineTo(x, yOsc(v))
                                }
                            }
                            if (started) drawPath(p, BotColors.Purple, style = Stroke(2.5f))
                        }
                    }
                    Column(
                        modifier = Modifier.width(46.dp).fillMaxHeight().padding(start = 6.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("70.0", fontSize = 9.sp, fontFamily = MonoFontFamily, color = BotColors.TextSecondary)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(BotColors.Purple.copy(alpha = 0.30f))
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                        ) {
                            Text("20.0", fontSize = 9.sp, fontFamily = MonoFontFamily, color = Color.White)
                        }
                        Text("30.0", fontSize = 9.sp, fontFamily = MonoFontFamily, color = BotColors.TextSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun PriceAxisTag(
    prefix: String,
    priceText: String,
    bg: Color,
    fg: Color,
    yPx: Float
) {
    Box(
        modifier = Modifier
            .offset { IntOffset(0, (yPx - 14f).roundToInt()) }
            .clip(RoundedCornerShape(4.dp))
            .background(bg)
            .padding(horizontal = 4.dp, vertical = 1.dp)
    ) {
        Text("$prefix $priceText", fontSize = 8.sp, fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold, color = fg, maxLines = 1)
    }
}

private fun formatCompactVolume(v: Double): String = when {
    v >= 1_000_000.0 -> String.format(Locale.US, "%.2fM", v / 1_000_000.0)
    v >= 1_000.0 -> String.format(Locale.US, "%.2fK", v / 1_000.0)
    else -> String.format(Locale.US, "%.1f", v)
}

private fun computeEmaSeries(closes: List<Double>, period: Int): List<Double?> {
    if (closes.isEmpty() || period <= 0) return emptyList()
    val out = arrayOfNulls<Double>(closes.size)
    if (closes.size < period) return out.toList()
    var ema = closes.take(period).average()
    out[period - 1] = ema
    val k = 2.0 / (period + 1.0)
    for (i in period until closes.size) {
        ema = closes[i] * k + ema * (1.0 - k)
        out[i] = ema
    }
    return out.toList()
}

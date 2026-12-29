package com.nexo.binance.core.designsystem.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.BotDesignTokens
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
    showEma50: Boolean = true,
    countdownText: String? = null,
    onNearStart: (() -> Unit)? = null
) {
    // Section 9.2: Float visibleCount prevents truncation drift during slow pinch zoom.
    var visibleCountF by remember { mutableFloatStateOf(48f) }
    var panOffsetF by remember { mutableFloatStateOf(0f) }
    var selectedIdx by remember { mutableIntStateOf(-1) }
    var expanded by remember { mutableStateOf(false) }

    val ema50Full = remember(candles) { computeEmaSeries(candles.map { it.candle.close }, 50) }
    val bbSqueezeThreshold = remember(candles) {
        val widths = candles.mapNotNull { ac ->
            val u = ac.bbUpper
            val l = ac.bbLower
            if (u != null && l != null) {
                val mid = (u + l) * 0.5
                if (mid > 0.0) (u - l) / mid else null
            } else null
        }.sorted()
        if (widths.size >= 20) widths[(widths.size * 0.20).toInt().coerceIn(0, widths.lastIndex)] else null
    }

    val maxVisible = min(160, max(20, candles.size)).toFloat()
    val effectiveCount = visibleCountF.coerceIn(16f, maxVisible).roundToInt().coerceAtLeast(1)
    val maxShift = (candles.size - effectiveCount).coerceAtLeast(0).toFloat()

    val sliceRange = remember(candles, effectiveCount, panOffsetF) {
        if (candles.isEmpty()) 0..0
        else {
            val shift = panOffsetF.coerceIn(0f, maxShift).roundToInt()
            val end = candles.size - shift
            val start = (end - effectiveCount).coerceAtLeast(0)
            start until end
        }
    }

    val slice = remember(candles, sliceRange) {
        if (candles.isEmpty()) emptyList() else candles.subList(sliceRange.first, (sliceRange.last + 1).coerceAtMost(candles.size))
    }
    val ema50Slice = remember(ema50Full, sliceRange) {
        if (ema50Full.isEmpty()) emptyList() else ema50Full.subList(sliceRange.first, (sliceRange.last + 1).coerceAtMost(ema50Full.size))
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
        val pad = max(0.0001, (rawMax - rawMin) * 0.07)
        (rawMin - pad) to (rawMax + pad)
    }
    val minP = priceBounds.first
    val maxP = priceBounds.second
    val priceSpan = max(0.0001, maxP - minP)

    val chartHeight = if (expanded) 440.dp else 320.dp
    val axisWidth = 82.dp

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(BotColors.SurfaceTerminal)
                .border(1.dp, BotColors.Border, RoundedCornerShape(12.dp))
                .padding(top = 4.dp, bottom = 6.dp)
        ) {
            if (activeCandle != null) {
                CrosshairHeaderStrip(
                    activeCandle = activeCandle,
                    timeFmt = timeFmt,
                    countdownText = countdownText
                )
            }
            Row(modifier = Modifier.fillMaxWidth().height(chartHeight)) {
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .pointerInput(candles.size) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val curMaxVis = min(160, max(20, candles.size)).toFloat()
                                if (zoom != 1f && zoom > 0f) {
                                    visibleCountF = (visibleCountF / zoom).coerceIn(16f, curMaxVis)
                                }
                                if (pan.x != 0f) {
                                    val pxPerBar = max(4f, size.width / visibleCountF)
                                    val curMaxShift = (candles.size - visibleCountF.roundToInt()).coerceAtLeast(0).toFloat()
                                    val nextPan = (panOffsetF + pan.x / pxPerBar).coerceIn(0f, curMaxShift)
                                    panOffsetF = nextPan
                                    if (curMaxShift > 0f && nextPan >= curMaxShift - 5f) {
                                        onNearStart?.invoke()
                                    }
                                }
                            }
                        }
                        .pointerInput(slice.size) {
                            detectTapGestures(
                                onDoubleTap = {
                                    panOffsetF = 0f
                                    selectedIdx = -1
                                },
                                onTap = { offset ->
                                    if (slice.isNotEmpty()) {
                                        val idx = ((offset.x / size.width) * slice.size).toInt().coerceIn(0, slice.lastIndex)
                                        selectedIdx = if (selectedIdx == idx) -1 else idx
                                    }
                                }
                            )
                        }
                ) {
                    val density = LocalDensity.current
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

                        activeSlot?.let { slot ->
                            val entry = slot.entryPrice.toDouble()
                            val stop = slot.stopPrice?.toDouble()
                            val target = slot.targetPrice?.toDouble()
                            val ye = yOf(entry)
                            if (target != null) {
                                val yt = yOf(target)
                                drawRect(BotColors.Profit.copy(alpha = 0.08f), Offset(size.width * 0.65f, min(yt, ye)), Size(size.width * 0.35f, abs(yt - ye)))
                                drawLine(BotColors.Profit, Offset(0f, yt), Offset(size.width, yt), strokeWidth = 2f, pathEffect = dash)
                            }
                            if (stop != null) {
                                val ys = yOf(stop)
                                drawRect(BotColors.Loss.copy(alpha = 0.08f), Offset(size.width * 0.65f, min(ys, ye)), Size(size.width * 0.35f, abs(ys - ye)))
                                drawLine(if (slot.plan.breakevenMoved) BotColors.Warning else BotColors.Loss, Offset(0f, ys), Offset(size.width, ys), strokeWidth = 2f, pathEffect = dash)
                            }
                            drawLine(BotColors.Accent.copy(alpha = 0.90f), Offset(0f, ye), Offset(size.width, ye), strokeWidth = 2f, pathEffect = dash)
                        }

                        if (showBb) {
                            bbSqueezeThreshold?.let { threshold ->
                                var runStart = -1
                                for (idx in slice.indices) {
                                    val ac = slice[idx]
                                    val u = ac.bbUpper
                                    val l = ac.bbLower
                                    val isSqueeze = if (u != null && l != null) {
                                        val mid = (u + l) * 0.5
                                        mid > 0.0 && ((u - l) / mid) <= threshold
                                    } else false
                                    if (isSqueeze && runStart == -1) {
                                        runStart = idx
                                    } else if (!isSqueeze && runStart != -1) {
                                        val x0 = runStart * step
                                        val w = (idx - runStart) * step
                                        drawRect(BotDesignTokens.AiPrimary.copy(alpha = 0.08f), Offset(x0, padTop), Size(w, size.height - padTop - padBottom))
                                        drawRect(BotDesignTokens.AiPrimary.copy(alpha = 0.42f), Offset(x0, padTop), Size(w, 4f))
                                        runStart = -1
                                    }
                                }
                                if (runStart != -1) {
                                    val x0 = runStart * step
                                    val w = (slice.size - runStart) * step
                                    drawRect(BotDesignTokens.AiPrimary.copy(alpha = 0.08f), Offset(x0, padTop), Size(w, size.height - padTop - padBottom))
                                    drawRect(BotDesignTokens.AiPrimary.copy(alpha = 0.42f), Offset(x0, padTop), Size(w, 4f))
                                }
                            }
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
                                drawPath(band, BotColors.Accent.copy(alpha = 0.08f))
                                drawPath(upper, BotColors.Accent.copy(alpha = 0.55f), style = Stroke(1.8f))
                                drawPath(lower, BotColors.Accent.copy(alpha = 0.55f), style = Stroke(1.8f))
                            }
                        }

                        if (showEma50) {
                            val p50 = Path(); var s50 = false
                            ema50Slice.forEachIndexed { idx, v ->
                                if (v != null) {
                                    val x = idx * step + step / 2f
                                    if (!s50) { p50.moveTo(x, yOf(v)); s50 = true } else p50.lineTo(x, yOf(v))
                                }
                            }
                            if (s50) drawPath(p50, BotColors.TextSecondary.copy(alpha = 0.85f), style = Stroke(2.2f))
                        }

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
                            if (fs) drawPath(fPath, BotColors.Accent, style = Stroke(2.3f))
                            if (ss) drawPath(sPath, BotColors.Warning, style = Stroke(2.3f))
                        }

                        if (selectedIdx in slice.indices) {
                            val ac = slice[selectedIdx]
                            val cx = selectedIdx * step + step / 2f
                            val cy = yOf(ac.candle.close)
                            val cDash = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                            drawLine(Color.White.copy(alpha = 0.65f), Offset(cx, 0f), Offset(cx, size.height), strokeWidth = 1.5f, pathEffect = cDash)
                            drawLine(Color.White.copy(alpha = 0.45f), Offset(0f, cy), Offset(size.width, cy), strokeWidth = 1.2f, pathEffect = cDash)
                            drawCircle(BotColors.SurfaceElevated, radius = 10f, center = Offset(cx, cy))
                            drawCircle(Color.White.copy(alpha = 0.9f), radius = 10f, center = Offset(cx, cy), style = Stroke(1.8f))
                        }
                    }

                    // Fullscreen button with 48.dp touch target
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(4.dp)
                            .size(48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { expanded = !expanded },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(BotColors.SurfaceElevated.copy(alpha = 0.88f))
                                .border(1.dp, BotColors.BorderStrong, RoundedCornerShape(8.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (expanded) Icons.Filled.CloseFullscreen else Icons.Filled.OpenInFull,
                                contentDescription = if (expanded) "Exit fullscreen chart" else "Expand chart",
                                tint = BotColors.TextPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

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
                            fontSize = 10.sp,
                            fontFamily = MonoFontFamily,
                            color = BotColors.TextSecondary,
                            maxLines = 1,
                            modifier = Modifier.offset { IntOffset(4, (y - 14f).roundToInt()) }
                        )
                    }

                    activeSlot?.let { slot ->
                        val entry = slot.entryPrice.toDouble()
                        val riskPct = slot.plan.slPct.takeIf { it > 0.0 }
                        slot.targetPrice?.toDouble()?.let { tp ->
                            val pct = if (entry > 0.0) abs(tp - entry) / entry else 0.0
                            val rTag = riskPct?.let { " ${String.format(Locale.US, "%.1fR", pct / it)}" }.orEmpty()
                            PriceAxisTag("TP", "${DecimalMath.formatPrice(tp)}$rTag", BotColors.Profit, BotColors.Background, yOf(tp))
                        }
                        if (slot.plan.breakevenMoved) {
                            slot.stopPrice?.toDouble()?.let { be ->
                                PriceAxisTag("BE", DecimalMath.formatPrice(be), BotColors.Warning, BotColors.Background, yOf(be))
                            }
                        } else {
                            slot.stopPrice?.toDouble()?.let { sl ->
                                val pct = if (entry > 0.0) abs(sl - entry) / entry * 100.0 else 0.0
                                PriceAxisTag("SL", "${DecimalMath.formatPrice(sl)} -${String.format(Locale.US, "%.1f%%", pct)}", BotColors.Loss, Color.White, yOf(sl))
                            }
                        }
                        PriceAxisTag("E", DecimalMath.formatPrice(entry), BotColors.Accent, BotColors.Background, yOf(entry))
                    }
                }
            }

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
                            fontSize = 10.sp,
                            fontFamily = MonoFontFamily,
                            color = BotColors.TextSecondary
                        )
                    }
                }
            }
        }

        VolumeHistogramPanel(slice = slice, activeCandle = activeCandle)

        if (showRsi || showAdx) {
            OscillatorPanel(slice = slice, activeCandle = activeCandle, showRsi = showRsi, showAdx = showAdx)
        }
    }
}

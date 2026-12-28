package com.nexo.binance.core.designsystem.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.AnalyzedCandle
import com.nexo.binance.core.model.EquityPoint
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Smooth gradient Equity Curve with Peak & Day-Start reference lines plus Underwater Drawdown panel.
 */
@Composable
fun EquityAndDrawdownChart(
    points: List<EquityPoint>,
    comparisonPoints: List<EquityPoint> = emptyList(),
    peakReference: Double? = null,
    dayStartReference: Double? = null,
    lineColor: Color = BotColors.Profit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(BotColors.SurfaceTerminal)
        ) {
            if (points.size < 2) {
                drawLine(BotColors.Border, Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), strokeWidth = 1f)
                return@Canvas
            }
            val padY = 18f
            val allVals = buildList {
                addAll(points.map { it.equity })
                addAll(comparisonPoints.map { it.equity })
                peakReference?.let { add(it) }
                dayStartReference?.let { add(it) }
            }
            val minV = allVals.minOrNull() ?: 0.0
            val maxV = allVals.maxOrNull() ?: 1.0
            val span = max(0.0001, maxV - minV)

            // Grid
            for (g in 1..3) {
                val y = padY + (size.height - 2 * padY) * (g / 4f)
                drawLine(BotColors.Border.copy(alpha = 0.55f), Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
            }

            fun yOf(v: Double): Float = (padY + (1.0 - (v - minV) / span) * (size.height - 2 * padY)).toFloat()

            val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
            peakReference?.let { p ->
                val y = yOf(p)
                drawLine(BotColors.Accent.copy(alpha = 0.7f), Offset(0f, y), Offset(size.width, y), strokeWidth = 2f, pathEffect = dash)
            }
            dayStartReference?.let { d ->
                val y = yOf(d)
                drawLine(BotColors.TextMuted.copy(alpha = 0.75f), Offset(0f, y), Offset(size.width, y), strokeWidth = 1.5f, pathEffect = dash)
            }

            if (comparisonPoints.size >= 2) {
                val cPath = Path()
                comparisonPoints.forEachIndexed { idx, pt ->
                    val x = idx.toFloat() / (comparisonPoints.size - 1) * size.width
                    val y = yOf(pt.equity)
                    if (idx == 0) cPath.moveTo(x, y) else cPath.lineTo(x, y)
                }
                drawPath(cPath, BotColors.TextSecondary.copy(alpha = 0.65f), style = Stroke(width = 3f, pathEffect = dash))
            }

            val linePath = Path()
            val fillPath = Path()
            points.forEachIndexed { idx, pt ->
                val x = idx.toFloat() / (points.size - 1) * size.width
                val y = yOf(pt.equity)
                if (idx == 0) {
                    linePath.moveTo(x, y)
                    fillPath.moveTo(x, size.height)
                    fillPath.lineTo(x, y)
                } else {
                    linePath.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
            }
            fillPath.lineTo(size.width, size.height)
            fillPath.close()

            drawPath(
                fillPath,
                Brush.verticalGradient(listOf(lineColor.copy(alpha = 0.28f), Color.Transparent))
            )
            drawPath(linePath, lineColor, style = Stroke(width = 3.5f, cap = StrokeCap.Round))

            val last = points.last()
            val lx = size.width - 4f
            val ly = yOf(last.equity)
            drawCircle(lineColor.copy(alpha = 0.3f), radius = 12f, center = Offset(lx, ly))
            drawCircle(lineColor, radius = 5f, center = Offset(lx, ly))
        }

        Spacer(Modifier.height(6.dp))

        // Underwater drawdown panel
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(BotColors.SurfaceTerminal)
        ) {
            if (points.size < 2) return@Canvas
            val minDd = min(-0.5, points.minOf { it.drawdownPct })
            val path = Path()
            path.moveTo(0f, 0f)
            points.forEachIndexed { idx, pt ->
                val x = idx.toFloat() / (points.size - 1) * size.width
                val ratio = (pt.drawdownPct / minDd).coerceIn(0.0, 1.0)
                val y = (ratio * (size.height - 4f)).toFloat()
                path.lineTo(x, y)
            }
            path.lineTo(size.width, 0f)
            path.close()
            drawPath(path, Brush.verticalGradient(listOf(BotColors.Loss.copy(alpha = 0.15f), BotColors.Loss.copy(alpha = 0.45f))))
            drawLine(BotColors.Border, Offset(0f, 0f), Offset(size.width, 0f), strokeWidth = 1f)
        }
    }
}

/**
 * Signed vertical PnL bar chart: profit bars grow UP (emerald) and loss bars grow DOWN (coral) from 0 baseline.
 */
@Composable
fun SignedPnlBarChart(
    pnls: List<Double>,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(92.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(BotColors.SurfaceTerminal)
            .padding(horizontal = 4.dp, vertical = 8.dp)
    ) {
        val midY = size.height / 2f
        drawLine(BotColors.BorderStrong, Offset(0f, midY), Offset(size.width, midY), strokeWidth = 1.5f)
        if (pnls.isEmpty()) return@Canvas
        val maxAbs = max(0.01, pnls.maxOf { abs(it) })
        val step = size.width / pnls.size.toFloat()
        val barW = max(3f, step * 0.65f)
        pnls.forEachIndexed { idx, v ->
            val h = ((abs(v) / maxAbs) * (midY - 4f)).toFloat().coerceAtLeast(2f)
            val x = idx * step + (step - barW) / 2f
            val color = if (v >= 0.0) BotColors.Profit else BotColors.Loss
            val top = if (v >= 0.0) midY - h else midY
            drawRect(color = color, topLeft = Offset(x, top), size = Size(barW, h))
        }
    }
}

@Composable
fun MiniSparkline(
    values: List<Double>,
    positive: Boolean,
    modifier: Modifier = Modifier
) {
    val color = if (positive) BotColors.Profit else BotColors.Loss
    Canvas(modifier = modifier) {
        if (values.size < 2) return@Canvas
        val minV = values.minOrNull() ?: 0.0
        val maxV = values.maxOrNull() ?: 1.0
        val span = max(0.0001, maxV - minV)
        val line = Path()
        val fill = Path()
        values.forEachIndexed { i, v ->
            val x = i.toFloat() / (values.size - 1) * size.width
            val y = ((1.0 - (v - minV) / span) * (size.height - 4f) + 2f).toFloat()
            if (i == 0) {
                line.moveTo(x, y); fill.moveTo(x, size.height); fill.lineTo(x, y)
            } else {
                line.lineTo(x, y); fill.lineTo(x, y)
            }
        }
        fill.lineTo(size.width, size.height); fill.close()
        drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = 0.25f), Color.Transparent)))
        drawPath(line, color, style = Stroke(width = 2.5f, cap = StrokeCap.Round))
    }
}

/**
 * Correct directional SL — Entry — Mark — TP range slider for BOTH LONG (SL < Entry < TP)
 * and SHORT (SL > Entry > TP).
 */
@Composable
fun PositionRangeBar(
    side: PositionSide,
    stop: Double,
    entry: Double,
    mark: Double,
    target: Double,
    modifier: Modifier = Modifier
) {
    val minP = minOf(stop, entry, mark, target)
    val maxP = maxOf(stop, entry, mark, target)
    val span = max(0.00001, maxP - minP)

    // For LONG: left = SL, right = TP. For SHORT: left = SL (higher price), right = TP (lower price).
    fun fracOf(price: Double): Float = if (side == PositionSide.LONG) {
        ((price - minP) / span).toFloat().coerceIn(0f, 1f)
    } else {
        ((maxP - price) / span).toFloat().coerceIn(0f, 1f)
    }

    val entryF = fracOf(entry)
    val markF = fracOf(mark)
    val inProfit = if (side == PositionSide.LONG) mark >= entry else mark <= entry

    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(18.dp)
        ) {
            val cy = size.height / 2f
            drawLine(BotColors.BorderStrong, Offset(0f, cy), Offset(size.width, cy), strokeWidth = 8f, cap = StrokeCap.Round)
            val startX = min(entryF, markF) * size.width
            val endX = max(entryF, markF) * size.width
            drawLine(
                color = if (inProfit) BotColors.Profit else BotColors.Loss,
                start = Offset(startX, cy),
                end = Offset(endX, cy),
                strokeWidth = 8f,
                cap = StrokeCap.Round
            )
            // SL dot
            drawCircle(BotColors.Loss, radius = 6f, center = Offset(6f, cy))
            // TP dot
            drawCircle(BotColors.Profit, radius = 6f, center = Offset(size.width - 6f, cy))
            // Entry marker
            drawLine(Color.White, Offset(entryF * size.width, cy - 8f), Offset(entryF * size.width, cy + 8f), strokeWidth = 3f)
            // Mark dot
            drawCircle(if (inProfit) BotColors.Profit else BotColors.Loss, radius = 7f, center = Offset(markF * size.width, cy))
            drawCircle(BotColors.Background, radius = 3f, center = Offset(markF * size.width, cy))
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("SL ${DecimalMath.formatPrice(stop)}", fontSize = 9.sp, fontFamily = MonoFontFamily, color = BotColors.Loss)
            Text("E ${DecimalMath.formatPrice(entry)}", fontSize = 9.sp, fontFamily = MonoFontFamily, color = BotColors.TextSecondary)
            Text("TP ${DecimalMath.formatPrice(target)}", fontSize = 9.sp, fontFamily = MonoFontFamily, color = BotColors.Profit)
        }
    }
}


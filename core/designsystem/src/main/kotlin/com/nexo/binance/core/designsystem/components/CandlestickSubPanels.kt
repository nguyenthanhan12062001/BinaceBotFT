package com.nexo.binance.core.designsystem.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.AnalyzedCandle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
internal fun CrosshairHeaderStrip(
    activeCandle: AnalyzedCandle,
    timeFmt: SimpleDateFormat,
    countdownText: String? = null,
    modifier: Modifier = Modifier
) {
    val c = activeCandle.candle
    val deltaPct = if (c.open > 0.0) ((c.close - c.open) / c.open) * 100.0 else 0.0
    val bull = c.close >= c.open
    val deltaColor = if (bull) BotColors.Profit else BotColors.Loss
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "${timeFmt.format(Date(c.openTimeMs))}  O:${DecimalMath.formatPrice(c.open)}  H:${DecimalMath.formatPrice(c.high)}  L:${DecimalMath.formatPrice(c.low)}",
                fontSize = 11.sp,
                fontFamily = MonoFontFamily,
                color = BotColors.TextSecondary,
                maxLines = 1
            )
            if (!countdownText.isNullOrBlank()) {
                Text(
                    countdownText,
                    fontSize = 11.sp,
                    fontFamily = MonoFontFamily,
                    color = BotColors.Warning,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "C:${DecimalMath.formatPrice(c.close)} (${DecimalMath.formatPct(deltaPct, true)})",
                fontSize = 12.sp,
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                color = deltaColor,
                maxLines = 1
            )
            Text(
                "Vol:${formatCompactVolume(c.volume)}  RSI:${activeCandle.rsi?.let { "%.1f".format(it) } ?: "-"}  ADX:${activeCandle.adx?.let { "%.1f".format(it) } ?: "-"}",
                fontSize = 11.sp,
                fontFamily = MonoFontFamily,
                color = BotColors.TextSecondary,
                maxLines = 1
            )
        }
    }
}

@Composable
internal fun VolumeHistogramPanel(
    slice: List<AnalyzedCandle>,
    activeCandle: AnalyzedCandle?
) {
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
}

@Composable
internal fun OscillatorPanel(
    slice: List<AnalyzedCandle>,
    activeCandle: AnalyzedCandle?,
    showRsi: Boolean,
    showAdx: Boolean
) {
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

@Composable
internal fun PriceAxisTag(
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

internal fun formatCompactVolume(v: Double): String = when {
    v >= 1_000_000.0 -> String.format(Locale.US, "%.2fM", v / 1_000_000.0)
    v >= 1_000.0 -> String.format(Locale.US, "%.2fK", v / 1_000.0)
    else -> String.format(Locale.US, "%.1f", v)
}

internal fun computeEmaSeries(closes: List<Double>, period: Int): List<Double?> {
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

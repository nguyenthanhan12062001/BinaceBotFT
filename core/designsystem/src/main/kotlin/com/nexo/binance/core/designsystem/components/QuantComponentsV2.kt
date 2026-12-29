package com.nexo.binance.core.designsystem.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.BotDesignTokens
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.AdaptiveRegime
import com.nexo.binance.core.model.ClosedTradeRecord
import com.nexo.binance.core.model.ExchangePositionSnapshot
import com.nexo.binance.core.model.PositionSide
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Elevated glass-depth card with vertical dark gradient, subtle top glass edge,
 * and optional status radial glow (Profit / Loss / AI).
 */
@Composable
fun ElevatedQuantCard(
    modifier: Modifier = Modifier,
    glowColor: Color? = null,
    cornerRadius: Dp = 18.dp,
    contentPadding: Dp = 16.dp,
    borderColor: Color? = null,
    containerColor: Color? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val borderBrush = when {
        glowColor != null -> Brush.verticalGradient(
            listOf(glowColor.copy(alpha = 0.58f), glowColor.copy(alpha = 0.14f))
        )
        borderColor != null -> Brush.verticalGradient(
            listOf(borderColor, borderColor.copy(alpha = 0.45f))
        )
        else -> BotDesignTokens.GlassBorderBrush
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .then(
                if (containerColor != null) Modifier.background(containerColor)
                else Modifier.background(BotDesignTokens.CardGradientBrush)
            )
            .then(
                if (glowColor != null) {
                    Modifier.background(
                        Brush.radialGradient(
                            colors = listOf(glowColor.copy(alpha = 0.11f), Color.Transparent),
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

/** Animated radar pulse indicator showing live WebSocket/engine activity. */
@Composable
fun LivePulseDot(
    color: Color,
    active: Boolean,
    size: Dp = 8.dp,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "live_pulse")
    val scale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (active) 2.2f else 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1300, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse_scale"
    )
    val alpha by infiniteTransition.animateFloat(
        initialValue = if (active) 0.55f else 0f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1300, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse_alpha"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(size * 2.1f)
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

/**
 * Upgraded risk meter with gradient progress bar (Profit -> Warning -> Loss)
 * and subtle white threshold ticks at 50% and 80%.
 */
@Composable
fun GuardMeterV2(
    label: String,
    valueText: String,
    progress: Float,
    modifier: Modifier = Modifier,
    accentBrush: Brush? = null
) {
    val clamped = progress.coerceIn(0f, 1f)
    val barBrush = accentBrush ?: when {
        clamped >= 0.80f -> Brush.horizontalGradient(listOf(BotColors.Warning, BotColors.Loss))
        clamped >= 0.50f -> Brush.horizontalGradient(listOf(BotColors.Profit, BotColors.Warning))
        else -> Brush.horizontalGradient(listOf(BotColors.Accent, BotColors.Profit))
    }

    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = BotColors.TextSecondary,
                fontSize = 11.sp
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                color = if (clamped >= 0.80f) BotColors.Loss else BotColors.TextPrimary,
                fontSize = 11.sp
            )
        }
        Spacer(Modifier.height(4.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(50))
        ) {
            val r = CornerRadius(size.height / 2f, size.height / 2f)
            drawRoundRect(color = BotColors.Border, cornerRadius = r)
            if (clamped > 0f) {
                drawRoundRect(
                    brush = barBrush,
                    size = Size(size.width * clamped, size.height),
                    cornerRadius = r
                )
            }
            // Threshold ticks at 50% and 80%
            val tickColor = Color.White.copy(alpha = 0.45f)
            drawLine(
                color = tickColor,
                start = Offset(size.width * 0.50f, 0f),
                end = Offset(size.width * 0.50f, size.height),
                strokeWidth = 1.5f
            )
            drawLine(
                color = tickColor,
                start = Offset(size.width * 0.80f, 0f),
                end = Offset(size.width * 0.80f, size.height),
                strokeWidth = 1.5f
            )
        }
    }
}

@Composable
fun RegimeChip(
    regime: AdaptiveRegime,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val (label, color) = when (regime) {
        AdaptiveRegime.QUIET_RANGE -> (if (compact) "RANGE" else "QUIET RANGE") to BotColors.Cyan
        AdaptiveRegime.SQUEEZE_COIL -> (if (compact) "SQUEEZE" else "SQUEEZE COIL") to BotDesignTokens.AiPrimary
        AdaptiveRegime.CLEAN_TREND -> (if (compact) "TREND" else "CLEAN TREND") to BotColors.Profit
        AdaptiveRegime.CHOPPY_WHIPSAW -> (if (compact) "CHOPPY" else "CHOPPY WHIP") to BotColors.Warning
        AdaptiveRegime.VOLATILITY_SHOCK -> (if (compact) "SHOCK" else "VOL SHOCK") to BotColors.Loss
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.48f), RoundedCornerShape(50))
            .padding(horizontal = if (compact) 7.dp else 9.dp, vertical = if (compact) 2.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            fontSize = if (compact) 9.sp else 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = MonoFontFamily,
            color = color,
            maxLines = 1
        )
    }
}

@Composable
fun AiBoostPill(
    label: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(
                Brush.horizontalGradient(
                    listOf(
                        BotDesignTokens.AiSecondary.copy(alpha = 0.18f),
                        BotDesignTokens.AiPrimary.copy(alpha = 0.22f)
                    )
                )
            )
            .border(1.dp, BotDesignTokens.AiBorderBrush, RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(BotDesignTokens.AiPrimary)
        )
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = MonoFontFamily,
            color = BotColors.TextPrimary,
            maxLines = 1
        )
    }
}

/**
 * Directional visual price ladder [SL -> Entry -> BE -> Mark -> TP] with live R-multiple readout.
 */
@Composable
fun PositionRangeBarV2(
    side: PositionSide,
    stop: Double,
    entry: Double,
    mark: Double,
    target: Double,
    isBreakeven: Boolean,
    modifier: Modifier = Modifier
) {
    val isLong = side == PositionSide.LONG
    val riskDist = abs(entry - stop).takeIf { it > 0.0 }
    val rNow = riskDist?.let {
        val diff = if (isLong) mark - entry else entry - mark
        diff / it
    }
    val minP = minOf(stop, entry, mark, target)
    val maxP = maxOf(stop, entry, mark, target)
    val span = max(0.00001, maxP - minP)

    fun frac(price: Double): Float = if (isLong) {
        ((price - minP) / span).toFloat().coerceIn(0f, 1f)
    } else {
        ((maxP - price) / span).toFloat().coerceIn(0f, 1f)
    }

    val entryF = frac(entry)
    val markF = frac(mark)
    val stopF = frac(stop)
    val targetF = frac(target)
    val inProfit = if (isLong) mark >= entry else mark <= entry
    val rColor = if (inProfit) BotColors.Profit else BotColors.Loss

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${if (isBreakeven) "BE" else "SL"} ${DecimalMath.formatPrice(stop)}",
                fontSize = 10.sp,
                fontFamily = MonoFontFamily,
                color = if (isBreakeven) BotColors.Warning else BotColors.Loss
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(rColor.copy(alpha = 0.16f))
                    .border(1.dp, rColor.copy(alpha = 0.5f), RoundedCornerShape(50))
                    .padding(horizontal = 7.dp, vertical = 1.dp)
            ) {
                Text(
                    text = rNow?.let { String.format(Locale.US, "%+.2fR", it) } ?: "—",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = MonoFontFamily,
                    color = rColor
                )
            }
            Text(
                text = "TP ${DecimalMath.formatPrice(target)}",
                fontSize = 10.sp,
                fontFamily = MonoFontFamily,
                color = BotColors.Profit
            )
        }
        Spacer(Modifier.height(5.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(18.dp)
        ) {
            val cy = size.height / 2f
            val pad = 7f
            val usableW = (size.width - pad * 2f).coerceAtLeast(1f)
            fun xOf(f: Float) = pad + f * usableW

            // Base rail
            drawLine(
                color = BotColors.BorderStrong,
                start = Offset(pad, cy),
                end = Offset(size.width - pad, cy),
                strokeWidth = 8f,
                cap = StrokeCap.Round
            )
            // Entry -> Mark active fill
            drawLine(
                color = rColor.copy(alpha = 0.85f),
                start = Offset(min(xOf(entryF), xOf(markF)), cy),
                end = Offset(max(xOf(entryF), xOf(markF)), cy),
                strokeWidth = 8f,
                cap = StrokeCap.Round
            )
            // SL / BE tick
            drawLine(
                color = if (isBreakeven) BotColors.Warning else BotColors.Loss,
                start = Offset(xOf(stopF), cy - 7f),
                end = Offset(xOf(stopF), cy + 7f),
                strokeWidth = 3f,
                cap = StrokeCap.Round
            )
            // TP marker
            drawCircle(
                color = BotColors.Profit,
                radius = 5.5f,
                center = Offset(xOf(targetF), cy)
            )
            // Entry marker
            drawLine(
                color = Color.White.copy(alpha = 0.9f),
                start = Offset(xOf(entryF), cy - 8f),
                end = Offset(xOf(entryF), cy + 8f),
                strokeWidth = 3f,
                cap = StrokeCap.Round
            )
            // Mark price glowing indicator
            drawCircle(
                color = rColor.copy(alpha = 0.30f),
                radius = 12f,
                center = Offset(xOf(markF), cy)
            )
            drawCircle(
                color = Color.White,
                radius = 5.5f,
                center = Offset(xOf(markF), cy)
            )
        }
    }
}

@Composable
fun ExchangeExternalPositionCard(
    pos: ExchangePositionSnapshot,
    canAdopt: Boolean,
    isVi: Boolean,
    onAdopt: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLong = pos.side == PositionSide.LONG
    val pnl = pos.unrealizedPnl
    val sideColor = if (isLong) BotColors.Profit else BotColors.Loss

    ElevatedQuantCard(
        modifier = modifier,
        glowColor = BotColors.Warning,
        cornerRadius = 16.dp,
        contentPadding = 14.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(pos.symbol, style = MaterialTheme.typography.headlineSmall, fontFamily = MonoFontFamily)
                    StatusPill(if (isVi) "NGOÀI BOT" else "UNMANAGED", BotColors.Warning)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    StatusPill(pos.side.id, sideColor)
                    StatusPill("${pos.leverage}x • ${if (pos.isolated) "ISO" else "CROSS"}", BotColors.TextSecondary)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (pos.hasStopLoss) StatusPill(if (isVi) "Có SL" else "Has SL", BotColors.Profit)
                    else StatusPill(if (isVi) "Thiếu SL" else "No SL", BotColors.Loss)
                    if (pos.hasTakeProfit) StatusPill(if (isVi) "Có TP" else "Has TP", BotColors.Profit)
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    "${if (pnl >= 0) "+" else ""}${DecimalMath.formatUsdt(pnl)} USDT",
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    color = if (pnl >= 0) BotColors.Profit else BotColors.Loss
                )
                Text(
                    "Qty: ${DecimalMath.formatPlain(pos.qty.toBigDecimal())}",
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    color = BotColors.TextSecondary
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MiniMetric("Entry", DecimalMath.formatPrice(pos.entryPrice), BotColors.TextPrimary, Modifier.weight(1f))
            MiniMetric("Mark", DecimalMath.formatPrice(pos.markPrice), BotColors.TextPrimary, Modifier.weight(1f))
            MiniMetric("Margin", DecimalMath.formatUsdt(pos.marginUsdt), BotColors.TextPrimary, Modifier.weight(1f))
        }
        Spacer(Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onAdopt,
                enabled = canAdopt,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                border = BorderStroke(1.dp, if (canAdopt) BotColors.Accent else BotColors.BorderStrong)
            ) {
                Text(
                    if (isVi) "Nhận + Đặt SL/TP" else "Adopt & Protect",
                    color = if (canAdopt) BotColors.Accent else BotColors.TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
            Button(
                onClick = onClose,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BotColors.Loss)
            ) {
                Text(
                    if (isVi) "Đóng trên sàn" else "Close on Exchange",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
fun FilterChipPill(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(50),
        color = if (selected) BotColors.Accent.copy(alpha = 0.2f) else BotColors.Surface,
        border = BorderStroke(1.dp, if (selected) BotColors.Accent else BotColors.BorderStrong)
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                fontFamily = MonoFontFamily,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                color = if (selected) BotColors.Accent else BotColors.TextSecondary
            )
        }
    }
}

@Composable
fun KpiTile(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    ElevatedQuantCard(modifier = modifier, cornerRadius = 14.dp, contentPadding = 12.dp) {
        Text(label, fontSize = 11.sp, color = BotColors.TextSecondary)
        Spacer(Modifier.height(4.dp))
        Text(
            text = value,
            fontFamily = MonoFontFamily,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            color = valueColor
        )
    }
}

@Composable
fun MiniMetric(
    label: String,
    value: String,
    color: Color = BotColors.TextPrimary,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 10.sp, color = BotColors.TextSecondary, maxLines = 1)
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            fontFamily = MonoFontFamily,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = color,
            maxLines = 1
        )
    }
}

@Composable
fun TradeRow(trade: ClosedTradeRecord, modifier: Modifier = Modifier) {
    val isWin = trade.netPnl >= 0.0
    val pnlColor = if (isWin) BotColors.Profit else BotColors.Loss
    val pnlPct = if (trade.entryPrice > 0.0) {
        val diff = if (trade.side == PositionSide.LONG) trade.exitPrice - trade.entryPrice else trade.entryPrice - trade.exitPrice
        (diff / trade.entryPrice) * 100.0
    } else 0.0

    ElevatedQuantCard(
        modifier = modifier,
        cornerRadius = 14.dp,
        contentPadding = 12.dp,
        borderColor = pnlColor.copy(alpha = 0.25f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(trade.symbol, style = MaterialTheme.typography.titleMedium, fontFamily = MonoFontFamily)
                StatusPill(trade.side.id, if (trade.side == PositionSide.LONG) BotColors.Profit else BotColors.Loss)
                StatusPill(trade.strategy.shortCode, BotColors.TextSecondary)
            }
            Text(
                "${if (isWin) "+" else ""}${DecimalMath.formatUsdt(trade.netPnl)} USDT",
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                color = pnlColor
            )
        }
        Spacer(Modifier.height(4.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                "Entry ${DecimalMath.formatPrice(trade.entryPrice)} → Exit ${DecimalMath.formatPrice(trade.exitPrice)}",
                fontSize = 11.sp,
                color = BotColors.TextSecondary,
                fontFamily = MonoFontFamily
            )
            Text(
                DecimalMath.formatPct(pnlPct, true),
                fontSize = 11.sp,
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                color = pnlColor
            )
        }
        val totalFees = trade.feeUsdt + trade.fundingUsdt
        val notional = trade.entryPrice * trade.qty
        val estRisk = if (trade.slPct > 0.0 && notional > 0.0) notional * trade.slPct else 0.0
        val realizedR = if (estRisk > 0.0) trade.netPnl / estRisk else null
        Spacer(Modifier.height(4.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${trade.feeTier.ifBlank { "FEE" }} • Phí: -${DecimalMath.formatUsdt(totalFees)} $ • ${trade.exitReason}",
                fontSize = 10.sp,
                color = BotColors.TextMuted,
                fontFamily = MonoFontFamily
            )
            Text(
                text = realizedR?.let { String.format(java.util.Locale.US, "Net %+.2fR", it) } ?: "—",
                fontSize = 10.sp,
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.SemiBold,
                color = pnlColor
            )
        }
    }
}

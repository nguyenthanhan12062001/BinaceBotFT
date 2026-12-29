package com.nexo.binance.core.designsystem.components

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.BotRuntimeStatus

@Composable
fun QuantCard(
    modifier: Modifier = Modifier,
    borderColor: Color = BotColors.Border,
    containerColor: Color = BotColors.Surface,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        content = { Column(modifier = Modifier.padding(14.dp), content = content) }
    )
}

@Composable
fun StatusPill(
    label: String,
    color: Color,
    background: Color = color.copy(alpha = 0.14f),
    dot: Boolean = false
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(background)
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(50))
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (dot) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(color)
            )
        }
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = MonoFontFamily,
            color = color
        )
    }
}

@Composable
fun BotStatusBadge(status: BotRuntimeStatus) {
    val s = LocalBotStrings.current
    val (label, color) = when (status) {
        BotRuntimeStatus.RUNNING -> s.statusRunning to BotColors.Profit
        BotRuntimeStatus.PAUSED -> s.statusPaused to BotColors.Warning
        BotRuntimeStatus.COOLDOWN -> s.statusCooldown to BotColors.Warning
        BotRuntimeStatus.HALT -> s.statusHalt to BotColors.Loss
        BotRuntimeStatus.STOPPED -> s.statusStopped to BotColors.TextSecondary
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        LivePulseDot(
            color = color,
            active = status == BotRuntimeStatus.RUNNING,
            size = 6.dp
        )
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = MonoFontFamily,
            color = color
        )
    }
}

@Composable
fun GuardMeter(
    label: String,
    valueText: String,
    progress: Float,
    barColor: Color,
    modifier: Modifier = Modifier
) {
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
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(50)),
            color = barColor,
            trackColor = BotColors.Border
        )
    }
}

@Composable
fun LiveConfirmationDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val s = LocalBotStrings.current
    var c1 by remember { mutableStateOf(false) }
    var c2 by remember { mutableStateOf(false) }
    var c3 by remember { mutableStateOf(false) }
    var confirmText by remember { mutableStateOf("") }
    val unlocked = c1 && c2 && c3 && confirmText.trim().equals("YES", ignoreCase = false)

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = BotColors.SurfaceElevated,
            border = BorderStroke(1.5.dp, BotColors.Loss.copy(alpha = 0.75f))
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        tint = BotColors.Warning,
                        modifier = Modifier.size(38.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = s.liveDialogTitle,
                        style = MaterialTheme.typography.headlineSmall,
                        color = BotColors.TextPrimary
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = s.liveDialogWarn,
                    style = MaterialTheme.typography.bodySmall,
                    color = BotColors.TextSecondary
                )
                Spacer(Modifier.height(12.dp))
                QuantCard(containerColor = BotColors.Background) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.CheckCircle, null, tint = BotColors.Profit, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(s.liveChecklistTitle, style = MaterialTheme.typography.titleSmall, color = BotColors.TextPrimary)
                    }
                    Spacer(Modifier.height(6.dp))
                    CheckRow(c1, { c1 = it }, s.liveCheck1)
                    CheckRow(c2, { c2 = it }, s.liveCheck2)
                    CheckRow(c3, { c3 = it }, s.liveCheck3)
                }
                Spacer(Modifier.height(12.dp))
                Text(s.typeYesLabel, style = MaterialTheme.typography.bodySmall, color = BotColors.Warning)
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = confirmText,
                    onValueChange = { confirmText = it },
                    singleLine = true,
                    placeholder = { Text("YES", fontFamily = MonoFontFamily) },
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.labelMedium.copy(fontSize = 14.sp, color = BotColors.TextPrimary),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = BotColors.Accent,
                        unfocusedBorderColor = BotColors.BorderStrong,
                        cursorColor = BotColors.Accent
                    )
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, BotColors.Accent)
                    ) {
                        Text(s.cancel, color = BotColors.TextPrimary)
                    }
                    Button(
                        onClick = onConfirm,
                        enabled = unlocked,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BotColors.Loss,
                            disabledContainerColor = BotColors.LossSoft
                        )
                    ) {
                        Text(s.activateLive, color = if (unlocked) Color.White else BotColors.TextMuted)
                    }
                }
            }
        }
    }
}

@Composable
private fun CheckRow(checked: Boolean, onChange: (Boolean) -> Unit, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Checkbox(
            checked = checked,
            onCheckedChange = onChange,
            colors = CheckboxDefaults.colors(checkedColor = BotColors.Profit, uncheckedColor = BotColors.TextMuted)
        )
        Text(text, style = MaterialTheme.typography.bodySmall, color = BotColors.TextPrimary)
    }
}

@Composable
fun ConfirmActionDialog(
    title: String,
    body: String,
    confirmText: String,
    confirmColor: Color = BotColors.Loss,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val s = LocalBotStrings.current
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = BotColors.SurfaceElevated,
            border = BorderStroke(1.dp, confirmColor.copy(alpha = 0.65f))
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text(title, style = MaterialTheme.typography.headlineSmall, color = BotColors.TextPrimary)
                Spacer(Modifier.height(8.dp))
                Text(body, style = MaterialTheme.typography.bodyMedium, color = BotColors.TextSecondary)
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text(s.cancel, color = BotColors.TextPrimary)
                    }
                    Button(
                        onClick = onConfirm,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = confirmColor)
                    ) {
                        Text(confirmText, color = Color.White)
                    }
                }
            }
        }
    }
}

/**
 * Visualizes an open position's live price along the [SL -> Entry -> TP] range (8.4),
 * with trailing stop indicator and live R multiple readout.
 */
@Composable
fun PositionRangeBar(
    sideLabel: String,
    entryPrice: Double,
    currentPrice: Double,
    stopPrice: Double?,
    targetPrice: Double?,
    isBreakeven: Boolean,
    modifier: Modifier = Modifier
) {
    if (entryPrice <= 0.0) return
    val isLong = sideLabel.equals("LONG", ignoreCase = true)
    val riskDist = if (stopPrice != null && stopPrice > 0.0) {
        kotlin.math.abs(entryPrice - stopPrice).takeIf { it > 0.0 }
    } else null
    val rNow = if (riskDist != null) {
        val diff = if (isLong) currentPrice - entryPrice else entryPrice - currentPrice
        diff / riskDist
    } else null

    val loPrice = listOfNotNull(stopPrice, entryPrice, targetPrice, currentPrice).minOrNull() ?: entryPrice
    val hiPrice = listOfNotNull(stopPrice, entryPrice, targetPrice, currentPrice).maxOrNull() ?: entryPrice
    val span = (hiPrice - loPrice).coerceAtLeast(entryPrice * 0.0005)
    fun frac(p: Double): Float = ((p - loPrice) / span).toFloat().coerceIn(0f, 1f)

    val rColor = when {
        rNow == null -> BotColors.TextSecondary
        rNow >= 0.0 -> BotColors.Profit
        else -> BotColors.Loss
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = if (isBreakeven) "BE" else "SL",
                fontSize = 11.sp,
                fontFamily = MonoFontFamily,
                color = if (isBreakeven) BotColors.Warning else BotColors.Loss
            )
            Text(
                text = rNow?.let { String.format(java.util.Locale.US, "%+.2fR", it) } ?: "—",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = MonoFontFamily,
                color = rColor
            )
            Text(
                text = "TP",
                fontSize = 11.sp,
                fontFamily = MonoFontFamily,
                color = BotColors.Profit
            )
        }
        Spacer(Modifier.height(4.dp))
        androidx.compose.foundation.layout.BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(RoundedCornerShape(50))
                .background(BotColors.Border)
        ) {
            val w = maxWidth
            val entryF = frac(entryPrice)
            val curF = frac(currentPrice)
            val slF = stopPrice?.let { frac(it) }
            val startF = minOf(entryF, curF)
            val endF = maxOf(entryF, curF)
            androidx.compose.foundation.layout.Box(
                modifier = Modifier
                    .padding(start = w * startF)
                    .width((w * (endF - startF)).coerceAtLeast(3.dp))
                    .height(10.dp)
                    .clip(RoundedCornerShape(50))
                    .background(rColor.copy(alpha = 0.75f))
            )
            // Entry marker
            androidx.compose.foundation.layout.Box(
                modifier = Modifier
                    .padding(start = (w * entryF - 1.dp).coerceAtLeast(0.dp))
                    .width(2.dp)
                    .height(10.dp)
                    .background(BotColors.TextPrimary)
            )
            // Stop / trailing marker
            if (slF != null) {
                androidx.compose.foundation.layout.Box(
                    modifier = Modifier
                        .padding(start = (w * slF - 1.dp).coerceAtLeast(0.dp))
                        .width(2.dp)
                        .height(10.dp)
                        .background(if (isBreakeven) BotColors.Warning else BotColors.Loss)
                )
            }
            // Current price dot
            androidx.compose.foundation.layout.Box(
                modifier = Modifier
                    .padding(start = (w * curF - 4.dp).coerceIn(0.dp, (w - 8.dp).coerceAtLeast(0.dp)))
                    .size(8.dp)
                    .align(Alignment.CenterStart)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White)
            )
        }
    }
}




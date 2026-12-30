package com.nexo.binance.feature.dashboard.impl

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.designsystem.components.AiBoostPill
import com.nexo.binance.core.designsystem.components.ElevatedQuantCard
import com.nexo.binance.core.designsystem.components.MiniSparkline
import com.nexo.binance.core.designsystem.components.RegimeChip
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.AdaptiveRegime
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.StrategyId
import com.nexo.binance.core.model.SymbolMarketSnapshot
import java.util.Locale

@Composable
internal fun SymbolMatrixCardV2(
    snap: SymbolMarketSnapshot,
    modifier: Modifier = Modifier,
    onOpenChart: () -> Unit,
    onInspect: () -> Unit
) {
    val positive = snap.changePct >= 0.0
    val conviction = snap.convictionScore
    val signalReady = conviction != null || snap.skipHint == "SIGNAL READY"
    val glow = when {
        conviction != null && conviction >= 70 -> BotColors.Profit
        snap.adaptiveRegime == AdaptiveRegime.VOLATILITY_SHOCK -> BotColors.Loss
        else -> null
    }
    val secsLeft = ((snap.nextCandleCloseMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)

    ElevatedQuantCard(
        glowColor = glow,
        cornerRadius = 14.dp,
        contentPadding = 12.dp,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onOpenChart)
            .testTag("matrix_card_${snap.symbol}")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = snap.symbol.removeSuffix("USDT"),
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                color = BotColors.TextPrimary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                val rRank = snap.rsRank
                val rTotal = snap.rsTotalSymbols ?: 0
                if (rRank != null && rTotal >= 2) {
                    val rsColor = when {
                        rRank == 1 -> BotColors.Profit
                        rRank == rTotal -> BotColors.Loss
                        else -> BotColors.TextSecondary
                    }
                    StatusPill("#$rRank/$rTotal", rsColor)
                }
                snap.adaptiveRegime?.let { RegimeChip(regime = it, compact = true) }
            }
        }

        Spacer(Modifier.height(4.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = DecimalMath.formatPrice(snap.price),
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                color = BotColors.TextPrimary,
                maxLines = 1
            )
            Text(
                text = DecimalMath.formatPct(snap.changePct, true),
                fontFamily = MonoFontFamily,
                fontSize = 10.sp,
                color = if (positive) BotColors.Profit else BotColors.Loss,
                maxLines = 1
            )
        }

        Spacer(Modifier.height(6.dp))
        MiniSparkline(
            values = snap.sparkline,
            positive = positive,
            modifier = Modifier
                .fillMaxWidth()
                .height(32.dp)
        )
        Spacer(Modifier.height(6.dp))

        val arrow = when (snap.trendDirection) {
            PositionSide.LONG -> "↑ EMA50"
            PositionSide.SHORT -> "↓ EMA50"
            null -> "– EMA50"
        }
        Text(
            text = "$arrow • ADX ${snap.adx?.let { "%.0f".format(it) } ?: "-"} • RSI ${snap.rsi?.let { "%.0f".format(it) } ?: "-"}",
            fontFamily = MonoFontFamily,
            fontSize = 9.sp,
            color = BotColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val conv = snap.convictionScore
            if (conv != null) {
                val stratTotal = StrategyId.entries.count { it != StrategyId.EXTERNAL }
                AiBoostPill(
                    label = if (snap.consensusCount >= 2) "${snap.consensusCount}/$stratTotal • ${conv}/100"
                    else "Conv $conv/100"
                )
            } else {
                StatusPill(
                    label = "${if (signalReady) "READY" else snap.atrRegimeLabel} • ${secsLeft}s",
                    color = if (signalReady) BotColors.Profit else BotColors.TextSecondary
                )
            }
            IconButton(
                onClick = onInspect,
                modifier = Modifier.testTag("matrix_inspect_${snap.symbol}")
            ) {
                Icon(
                    imageVector = Icons.Filled.Info,
                    contentDescription = "Inspect ${snap.symbol} signals",
                    tint = BotColors.TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
internal fun SymbolSnapshotDetailDialog(
    snap: SymbolMarketSnapshot,
    isVi: Boolean,
    onDismiss: () -> Unit,
    onOpenChart: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = BotColors.SurfaceElevated,
            border = BorderStroke(1.dp, BotColors.BorderStrong)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(snap.symbol, style = MaterialTheme.typography.headlineSmall, fontFamily = MonoFontFamily)
                    snap.adaptiveRegime?.let { RegimeChip(regime = it, compact = false) }
                }
                Text(
                    "${DecimalMath.formatPrice(snap.price)} (${DecimalMath.formatPct(snap.changePct, true)})",
                    fontFamily = MonoFontFamily,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (snap.changePct >= 0.0) BotColors.Profit else BotColors.Loss
                )
                if (snap.skipHint.isNotBlank()) {
                    Text(
                        "${if (isVi) "Trạng thái" else "Status"}: ${snap.skipHint}",
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = if (snap.skipHint == "SIGNAL READY") BotColors.Profit else BotColors.Warning
                    )
                }
                StrategyId.entries.filter { it != StrategyId.EXTERNAL }.chunked(2).forEach { pair ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        pair.forEach { id ->
                            val sig = snap.strategySignals[id]
                            val col = when (sig) {
                                PositionSide.LONG -> BotColors.Profit
                                PositionSide.SHORT -> BotColors.Loss
                                null -> BotColors.TextMuted
                            }
                            Text(
                                "${id.displayLabel}: ${sig?.id ?: "—"}",
                                fontFamily = MonoFontFamily,
                                fontSize = 11.sp,
                                color = col,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
                val meta = listOfNotNull(
                    snap.fundingRate?.let { String.format(Locale.US, "Funding: %.4f%%", it * 100.0) },
                    snap.spreadPct?.let { String.format(Locale.US, "Spread: %.3f%%", it * 100.0) },
                    snap.obi?.let { String.format(Locale.US, "OBI: %+.0f%%", it * 100.0) },
                    snap.rsRank?.let { r ->
                        val total = snap.rsTotalSymbols ?: 0
                        if (total >= 2) "RS: #$r/$total" else null
                    }
                ).joinToString(" • ")
                if (meta.isNotEmpty()) {
                    Text(meta, fontFamily = MonoFontFamily, fontSize = 10.sp, color = BotColors.TextSecondary)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text(if (isVi) "Đóng" else "Close", color = BotColors.TextPrimary)
                    }
                    Button(
                        onClick = onOpenChart,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = BotColors.Accent)
                    ) {
                        Text(if (isVi) "Mở Biểu đồ" else "Open Chart", color = BotColors.Background, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

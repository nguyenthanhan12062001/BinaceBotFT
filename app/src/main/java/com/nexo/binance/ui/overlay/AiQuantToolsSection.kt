package com.nexo.binance.ui.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.GridBotPlan
import com.nexo.binance.core.model.GridMode
import java.util.Locale

@Composable
internal fun AiQuantToolsSection(runtime: BotRuntimeManager) {
    val snap by runtime.snapshot.collectAsState()
    val arbList by runtime.control.fundingArb.collectAsState()
    val arenaList by runtime.control.arenaBoard.collectAsState()
    val liqAlerts by runtime.control.liqAlerts.collectAsState()
    val webhooks by runtime.control.recentWebhooks.collectAsState()
    val ovPrefs by runtime.control.overlayPrefs.collectAsState()
    val cfg by runtime.configState.collectAsState()

    var gridMode by remember { mutableStateOf(GridMode.NEUTRAL) }
    var gridMarginText by remember { mutableStateOf("200") }
    var gridPlan by remember { mutableStateOf<GridBotPlan?>(null) }
    var webhookDraft by remember { mutableStateOf("""{"symbol":"BTCUSDT","side":"LONG","strategy":"trend"}""") }
    var webhookMsg by remember { mutableStateOf("") }
    var tokenDraft by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Liquidation Distance Guard alerts
        if (liqAlerts.isNotEmpty()) {
            SectionCard("Cảnh báo Thanh lý (Liquidation Guard)", BotColors.Loss) {
                liqAlerts.forEach { a ->
                    Text("${a.severity} • ${a.symbol} ${a.side.id}: cách giá thanh lý ${fmt(a.distancePct)}% (Liq ${a.liquidationPrice.toPlainString()})", fontSize = 11.sp, color = BotColors.Loss, fontFamily = MonoFontFamily)
                }
            }
        }

        // Shadow Paper Arena leaderboard
        SectionCard("Shadow Paper Arena (So sánh 3 bộ preset)", BotColors.Purple) {
            arenaList.forEachIndexed { idx, item ->
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("#${idx + 1} ${item.labelVi}", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = BotColors.TextPrimary, modifier = Modifier.weight(1f))
                    Text("${item.trades}L | WR ${fmt(item.winRatePct)}% | ${String.format(Locale.US, "%+.2f$", item.netPnlUsdt)}", fontSize = 10.sp, fontFamily = MonoFontFamily, color = if (item.netPnlUsdt >= 0) BotColors.Profit else BotColors.Loss)
                }
            }
        }

        // Funding Rate Arbitrage Scanner
        SectionCard("Quét Funding Rate Arbitrage (Delta-Neutral)", BotColors.Cyan) {
            if (arbList.isEmpty()) {
                Text("Chưa có cặp funding lệch cực đoan (|funding| >= 0.015%/8h).", fontSize = 11.sp, color = BotColors.TextMuted)
            } else {
                arbList.take(4).forEach { op ->
                    Text(
                        "${op.symbol}: APR ${fmt(op.annualizedAprPct)}% | ${op.recommendedSide} | hòa vốn phí ~${fmt(op.breakEvenDays)} ngày",
                        fontSize = 10.sp, color = BotColors.TextPrimary, fontFamily = MonoFontFamily
                    )
                }
            }
        }

        // Futures Grid Bot Planner
        SectionCard("Futures Grid Bot Planner", BotColors.Accent) {
            val activeSym = cfg.symbols.firstOrNull() ?: "BTCUSDT"
            val mkt = snap.marketSnapshots.firstOrNull { it.symbol == activeSym }
            val livePx = mkt?.price ?: 0.0
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                GridMode.entries.forEach { m ->
                    FilterChip(
                        selected = gridMode == m,
                        onClick = { gridMode = m },
                        label = { Text(m.name, fontSize = 10.sp) },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = gridMarginText,
                    onValueChange = { gridMarginText = it.filter { ch -> ch.isDigit() || ch == '.' } },
                    label = { Text("Vốn USDT", fontSize = 10.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val m = gridMarginText.toDoubleOrNull() ?: 200.0
                        gridPlan = runtime.control.buildGridPreview(activeSym, livePx, mkt?.atrPct, m, cfg.leverage, gridMode, 10).getOrNull()
                    },
                    enabled = livePx > 0.0,
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("grid_plan_btn")
                ) {
                    Text("Tính lưới", fontSize = 11.sp)
                }
            }
            gridPlan?.let { p ->
                Text("${p.symbol} ${p.mode.labelVi}: [${fmt(p.lowerPrice)} – ${fmt(p.upperPrice)}] | ${p.gridCount} lưới | lãi ròng/ô ${fmt(p.profitPerGridPct)}% | SL lưới ${fmt(p.stopLossPrice)}", fontSize = 10.sp, color = BotColors.Profit, fontFamily = MonoFontFamily)
            }
        }

        // TradingView Webhook Receiver
        SectionCard("TradingView Webhook Receiver (127.0.0.1:${ovPrefs.webhookPort})", BotColors.Warning) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Bật HTTP Listener nội bộ", fontSize = 11.sp, color = BotColors.TextPrimary, modifier = Modifier.weight(1f))
                Switch(checked = ovPrefs.webhookEnabled, onCheckedChange = { en -> runtime.control.updateOverlayPrefs { it.copy(webhookEnabled = en) } })
            }
            OutlinedTextField(
                value = tokenDraft,
                onValueChange = { tokenDraft = it },
                label = { Text("Webhook Secret Token (Keystore)", fontSize = 10.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = webhookDraft,
                onValueChange = { webhookDraft = it },
                label = { Text("Test JSON payload", fontSize = 10.sp) },
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { runtime.control.setWebhookToken(tokenDraft); webhookMsg = "Đã lưu token" }, modifier = Modifier.minimumInteractiveComponentSize()) {
                    Text("Lưu token", fontSize = 11.sp)
                }
                Button(
                    onClick = {
                        runtime.control.testWebhookPayload(webhookDraft)
                            .onSuccess { webhookMsg = "OK: ${it.symbol} ${it.side.id} [${it.strategy.shortCode}]" }
                            .onFailure { webhookMsg = "Lỗi: ${it.message}" }
                    },
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("webhook_test_btn")
                ) {
                    Text("Test JSON", fontSize = 11.sp)
                }
            }
            if (webhookMsg.isNotBlank()) Text(webhookMsg, fontSize = 10.sp, color = BotColors.Cyan, fontFamily = MonoFontFamily)
            if (webhooks.isNotEmpty()) Text("Gần nhất: ${webhooks.first().symbol} ${webhooks.first().side.id}", fontSize = 10.sp, color = BotColors.TextSecondary, fontFamily = MonoFontFamily)
        }
    }
}

@Composable
internal fun SectionCard(title: String, accent: Color, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(BotColors.SurfaceElevated.copy(alpha = 0.85f))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(title, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = accent)
        content()
    }
}

private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)

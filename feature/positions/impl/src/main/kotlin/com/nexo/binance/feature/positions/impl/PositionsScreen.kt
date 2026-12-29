package com.nexo.binance.feature.positions.impl

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.designsystem.components.ConfirmActionDialog
import com.nexo.binance.core.designsystem.components.GuardMeter
import com.nexo.binance.core.designsystem.components.PositionRangeBar
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.ExchangePositionSnapshot
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SlotStatus
import com.nexo.binance.feature.positions.api.PositionsUiEvent
import com.nexo.binance.feature.positions.api.PositionsUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class PositionsViewModel(
    private val runtime: BotRuntimeManager
) : ViewModel() {
    private val _state = MutableStateFlow(PositionsUiState())
    val state: StateFlow<PositionsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(runtime.snapshot, runtime.configState) { snap, cfg ->
                val eq = snap.equity
                val slots = snap.engineState.slots
                val unmanaged = snap.exchangePositions.filter { it.slotKey !in slots.keys }
                val riskUsdt = slots.values.sumOf { it.riskUsdt.toDouble() }
                val usedPct = if (eq > 0.0) (riskUsdt / eq) * 100.0 else 0.0
                _state.value.copy(
                    slots = slots.values.toList(),
                    unmanagedPositions = unmanaged,
                    protections = snap.protections,
                    openRiskPctUsed = usedPct,
                    maxOpenRiskPct = cfg.maxOpenRiskPct?.let { it.toDouble() * 100.0 },
                    leverage = cfg.leverage,
                    isBotRunning = snap.isServiceRunning
                )
            }.collect { _state.value = it }
        }
    }

    fun onEvent(event: PositionsUiEvent) {
        when (event) {
            is PositionsUiEvent.RequestClose -> _state.update { it.copy(pendingCloseKey = event.key) }
            PositionsUiEvent.DismissClose -> _state.update { it.copy(pendingCloseKey = null) }
            PositionsUiEvent.ConfirmClose -> viewModelScope.launch {
                val key = _state.value.pendingCloseKey ?: return@launch
                _state.update { it.copy(pendingCloseKey = null) }
                runtime.closePosition(key)
            }
            is PositionsUiEvent.RequestAdoptExternal -> viewModelScope.launch {
                runtime.adoptExchangePosition(event.pos.symbol, event.pos.side)
            }
            is PositionsUiEvent.RequestCloseExternal -> _state.update { it.copy(pendingExternalClose = event.pos) }
            PositionsUiEvent.DismissCloseExternal -> _state.update { it.copy(pendingExternalClose = null) }
            PositionsUiEvent.ConfirmCloseExternal -> viewModelScope.launch {
                val target = _state.value.pendingExternalClose ?: return@launch
                _state.update { it.copy(pendingExternalClose = null) }
                runtime.closeExchangePosition(target.symbol, target.side, target.qty)
            }
            PositionsUiEvent.ToggleProtections -> _state.update { it.copy(protectionsExpanded = !it.protectionsExpanded) }
        }
    }
}

@Composable
fun PositionsScreen(viewModel: PositionsViewModel) {
    val s = LocalBotStrings.current
    val st = viewModel.state.collectAsStateWithLifecycle().value

    st.pendingCloseKey?.let { key ->
        ConfirmActionDialog(
            title = "${s.closePosition}: $key?",
            body = "Sends a Hedge Mode MARKET reduce order for this slot.",
            confirmText = s.confirm,
            onDismiss = { viewModel.onEvent(PositionsUiEvent.DismissClose) },
            onConfirm = { viewModel.onEvent(PositionsUiEvent.ConfirmClose) }
        )
    }
    st.pendingExternalClose?.let { ext ->
        ConfirmActionDialog(
            title = "${s.closePosition}: ${ext.slotKey}?",
            body = if (s.isVi) "Gửi lệnh MARKET đóng vị thế đang mở trên sàn Binance (${DecimalMath.formatPlain(ext.qty.toBigDecimal())} ${ext.symbol})." else "Sends a MARKET close order for this exchange position.",
            confirmText = s.confirm,
            onDismiss = { viewModel.onEvent(PositionsUiEvent.DismissCloseExternal) },
            onConfirm = { viewModel.onEvent(PositionsUiEvent.ConfirmCloseExternal) }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BotColors.Background)
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${s.openPositionsTitle} (${st.slots.size + st.unmanagedPositions.size})", style = MaterialTheme.typography.headlineSmall)
                StatusPill("HEDGE • ISO ${st.leverage}x", BotColors.Profit)
            }
            Spacer(Modifier.height(8.dp))
            val maxR = st.maxOpenRiskPct
            GuardMeter(
                label = s.openRisk,
                valueText = "${DecimalMath.formatPct(st.openRiskPctUsed)} / ${maxR?.let { DecimalMath.formatPct(it) } ?: "UNSET"}",
                progress = if (maxR != null && maxR > 0.0) (st.openRiskPctUsed / maxR).toFloat() else 1f,
                barColor = if (maxR == null) BotColors.Loss else BotColors.Profit
            )
        }

        if (st.slots.isEmpty() && st.unmanagedPositions.isEmpty()) {
            item {
                QuantCard {
                    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
                        Text(s.noPositions, style = MaterialTheme.typography.bodyMedium, color = BotColors.TextMuted)
                    }
                }
            }
        } else {
            items(st.slots, key = { it.key }) { slot ->
                PositionCard(slot = slot, onClose = { viewModel.onEvent(PositionsUiEvent.RequestClose(slot.key)) })
            }
            items(st.unmanagedPositions, key = { "ext_${it.slotKey}" }) { pos ->
                ExchangeExternalPositionCard(
                    pos = pos,
                    canAdopt = st.isBotRunning,
                    isVi = s.isVi,
                    onAdopt = { viewModel.onEvent(PositionsUiEvent.RequestAdoptExternal(pos)) },
                    onClose = { viewModel.onEvent(PositionsUiEvent.RequestCloseExternal(pos)) }
                )
            }
        }

        // Collapsible Algo Protections
        item {
            QuantCard {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { viewModel.onEvent(PositionsUiEvent.ToggleProtections) },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Filled.Shield, null, tint = BotColors.Accent, modifier = Modifier.size(18.dp))
                        Text("${s.pendingProtections} (${st.protections.size})", style = MaterialTheme.typography.titleMedium)
                    }
                    Icon(
                        if (st.protectionsExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        null,
                        tint = BotColors.TextSecondary
                    )
                }
                if (st.protectionsExpanded) {
                    Spacer(Modifier.height(8.dp))
                    if (st.protections.isEmpty()) {
                        Text("—", color = BotColors.TextMuted, fontSize = 12.sp)
                    } else {
                        st.protections.forEach { p ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(Icons.Filled.CheckCircle, null, tint = BotColors.Profit, modifier = Modifier.size(14.dp))
                                    Text("${p.type} • ${p.symbol} (${p.side.id})", fontFamily = MonoFontFamily, fontSize = 10.sp)
                                }
                                Text(DecimalMath.formatQty(p.triggerPrice), fontFamily = MonoFontFamily, fontSize = 11.sp, color = BotColors.Accent)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun PositionCard(slot: PositionSlot, onClose: () -> Unit) {
    val s = LocalBotStrings.current
    val isLong = slot.side == PositionSide.LONG
    val pnl = slot.unrealizedPnl.toDouble()
    val pnlPct = slot.unrealizedPnlPct
    val sideColor = if (isLong) BotColors.Profit else BotColors.Loss

    QuantCard {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(slot.symbol, style = MaterialTheme.typography.headlineSmall, fontFamily = MonoFontFamily)
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    StatusPill(slot.side.id, sideColor)
                    StatusPill(
                        if (slot.status == SlotStatus.OPENING) s.syncingState else slot.status.id.uppercase(),
                        if (slot.status == SlotStatus.OPEN) BotColors.Accent else BotColors.Warning
                    )
                    Text(slot.strategy.id, fontSize = 10.sp, color = BotColors.TextSecondary, modifier = Modifier.align(Alignment.CenterVertically))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (slot.plan.breakevenMoved) StatusPill(s.beActive, BotColors.Cyan)
                    if (slot.consensusCount >= 2) StatusPill("${slot.consensusCount}/${slot.totalStrategies} ${s.agree}", BotColors.Profit)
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
                    DecimalMath.formatPct(pnlPct, true),
                    fontFamily = MonoFontFamily,
                    fontSize = 12.sp,
                    color = if (pnl >= 0) BotColors.Profit else BotColors.Loss
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricCell(s.qtyLabel, DecimalMath.formatQty(slot.qty), Modifier.weight(1f))
            MetricCell(s.entryLabel, DecimalMath.formatPrice(slot.entryPrice.toDouble()), Modifier.weight(1f))
            MetricCell(s.markLabel, DecimalMath.formatPrice(slot.markPrice.toDouble()), Modifier.weight(1f))
        }
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricCell(s.marginLabel, DecimalMath.formatUsdt(slot.marginUsdt.toDouble()), Modifier.weight(1f))
            MetricCell(s.riskLabel, "${DecimalMath.formatUsdt(slot.riskUsdt.toDouble())} USDT", Modifier.weight(1f))
            MetricCell(s.riskMultLabel, "${DecimalMath.formatPlain(slot.riskMult)}x", Modifier.weight(1f))
        }
        if (slot.stopPrice != null && slot.targetPrice != null) {
            Spacer(Modifier.height(10.dp))
            PositionRangeBar(
                side = slot.side,
                stop = slot.stopPrice!!.toDouble(),
                entry = slot.entryPrice.toDouble(),
                mark = slot.markPrice.toDouble(),
                target = slot.targetPrice!!.toDouble()
            )
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onClose,
            enabled = slot.status == SlotStatus.OPEN,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            border = BorderStroke(1.dp, if (slot.status == SlotStatus.OPEN) sideColor else BotColors.BorderStrong)
        ) {
            Text(
                if (slot.status == SlotStatus.OPEN) s.closePosition else s.syncingState,
                color = if (slot.status == SlotStatus.OPEN) sideColor else BotColors.TextMuted,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun MetricCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(label, fontSize = 10.sp, color = BotColors.TextSecondary)
        Text(value, fontFamily = MonoFontFamily, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = BotColors.TextPrimary)
    }
}

@Composable
private fun ExchangeExternalPositionCard(
    pos: ExchangePositionSnapshot,
    canAdopt: Boolean,
    isVi: Boolean,
    onAdopt: () -> Unit,
    onClose: () -> Unit
) {
    val isLong = pos.side == PositionSide.LONG
    val sideColor = if (isLong) BotColors.Profit else BotColors.Loss
    val slMissing = !pos.hasStopLoss
    QuantCard(borderColor = if (slMissing) BotColors.Warning else BotColors.Cyan) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(pos.symbol, style = MaterialTheme.typography.headlineSmall, fontFamily = MonoFontFamily)
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    StatusPill(pos.side.id, sideColor)
                    StatusPill("${if (pos.isolated) "ISO" else "CROSS"} ${pos.leverage}x", BotColors.Cyan)
                    StatusPill(
                        if (slMissing) (if (isVi) "CHƯA CÓ SL" else "NO SL") else "SL/TP OK",
                        if (slMissing) BotColors.Loss else BotColors.Profit
                    )
                }
                Text(
                    if (isVi) "Vị thế đang mở trên Binance (chưa nằm trong slot bot)" else "Exchange position outside bot slots",
                    fontSize = 10.sp,
                    color = BotColors.Warning
                )
            }
            Text(
                text = DecimalMath.formatUsdt(pos.unrealizedPnl, true) + " USDT",
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = if (pos.unrealizedPnl >= 0) BotColors.Profit else BotColors.Loss
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricCell("KL", pos.qty.toString(), Modifier.weight(1f))
            MetricCell(if (isVi) "Giá vào" else "Entry", DecimalMath.formatPrice(pos.entryPrice), Modifier.weight(1f))
            MetricCell(if (isVi) "Giá Mark" else "Mark", DecimalMath.formatPrice(pos.markPrice), Modifier.weight(1f))
        }
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MetricCell(if (isVi) "Ký quỹ" else "Margin", DecimalMath.formatUsdt(pos.marginUsdt), Modifier.weight(1f))
            MetricCell("Liq", if (pos.liquidationPrice > 0.0) DecimalMath.formatPrice(pos.liquidationPrice) else "—", Modifier.weight(1f))
            MetricCell("Open Ord", "${pos.openOrdersCount}", Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onAdopt,
                enabled = canAdopt,
                modifier = Modifier.weight(1f).height(48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BotColors.Accent)
            ) {
                Text(if (isVi) "Nhận + Đặt SL/TP" else "Adopt + SL/TP", fontSize = 11.sp, color = BotColors.Background, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier.weight(1f).height(48.dp),
                border = BorderStroke(1.dp, BotColors.Loss)
            ) {
                Text(if (isVi) "Đóng trên sàn" else "Close Market", fontSize = 11.sp, color = BotColors.Loss, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

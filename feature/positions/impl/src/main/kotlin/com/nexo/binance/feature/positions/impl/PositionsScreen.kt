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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.compose.foundation.layout.PaddingValues
import com.nexo.binance.core.common.DecimalMath
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.designsystem.components.AiBoostPill
import com.nexo.binance.core.designsystem.components.ConfirmActionDialog
import com.nexo.binance.core.designsystem.components.ElevatedQuantCard
import com.nexo.binance.core.designsystem.components.ExchangeExternalPositionCard
import com.nexo.binance.core.designsystem.components.GuardMeterV2
import com.nexo.binance.core.designsystem.components.PositionRangeBarV2
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.PositionSide
import com.nexo.binance.core.model.PositionSlot
import com.nexo.binance.core.model.SlotStatus
import com.nexo.binance.feature.positions.api.PositionsUiEvent
import com.nexo.binance.feature.positions.api.PositionsUiState
import kotlin.math.roundToInt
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
                val estRtCosts = slots.values.associate { s -> s.key to runtime.estimatedRoundTripCost(cfg, s.strategy) }
                _state.value.copy(
                    slots = slots.values.toList(),
                    unmanagedPositions = unmanaged,
                    protections = snap.protections,
                    openRiskPctUsed = usedPct,
                    maxOpenRiskPct = cfg.maxOpenRiskPct?.let { it.toDouble() * 100.0 },
                    leverage = cfg.leverage,
                    isBotRunning = snap.isServiceRunning,
                    estRtCostBySlot = estRtCosts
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
                _state.update { it.copy(pendingCloseKey = null, actionFeedback = null) }
                runtime.closePosition(key)
                    .onFailure { err ->
                        _state.update { it.copy(actionFeedback = err.message ?: "Không thể đóng vị thế $key", actionIsError = true) }
                    }
            }
            is PositionsUiEvent.RequestMoveBe -> viewModelScope.launch {
                try {
                    val ok = runtime.movePositionToBreakeven(event.key)
                    if (!ok) _state.update { it.copy(actionFeedback = "Chưa đủ điều kiện dời BE cho ${event.key}", actionIsError = false) }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    _state.update { it.copy(actionFeedback = t.message ?: "Lỗi dời BE", actionIsError = true) }
                }
            }
            is PositionsUiEvent.RequestTakePartial50 -> viewModelScope.launch {
                try {
                    val ok = runtime.takePartialPosition(event.key, 0.5)
                    if (!ok) _state.update { it.copy(actionFeedback = "Không thể chốt 50% cho ${event.key}", actionIsError = false) }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    _state.update { it.copy(actionFeedback = t.message ?: "Lỗi chốt 50%", actionIsError = true) }
                }
            }
            is PositionsUiEvent.RequestAdoptExternal -> viewModelScope.launch {
                try {
                    runtime.adoptExchangePosition(event.pos.symbol, event.pos.side)
                        .onFailure { err ->
                            _state.update { it.copy(actionFeedback = err.message ?: "Không thể nhận vị thế ${event.pos.symbol}", actionIsError = true) }
                        }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    _state.update { it.copy(actionFeedback = t.message ?: "Lỗi nhận vị thế", actionIsError = true) }
                }
            }
            is PositionsUiEvent.RequestCloseExternal -> _state.update { it.copy(pendingExternalClose = event.pos) }
            PositionsUiEvent.DismissCloseExternal -> _state.update { it.copy(pendingExternalClose = null) }
            PositionsUiEvent.ConfirmCloseExternal -> viewModelScope.launch {
                val target = _state.value.pendingExternalClose ?: return@launch
                _state.update { it.copy(pendingExternalClose = null, actionFeedback = null) }
                try {
                    runtime.closeExchangePosition(target.symbol, target.side, target.qty)
                        .onSuccess { msg ->
                            _state.update { it.copy(actionFeedback = msg, actionIsError = false) }
                        }
                        .onFailure { err ->
                            _state.update { it.copy(actionFeedback = err.message ?: "Đóng vị thế ${target.symbol} thất bại", actionIsError = true) }
                        }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    _state.update { it.copy(actionFeedback = t.message ?: "Lỗi đóng vị thế trên sàn", actionIsError = true) }
                }
            }
            PositionsUiEvent.ToggleProtections -> _state.update { it.copy(protectionsExpanded = !it.protectionsExpanded) }
            PositionsUiEvent.DismissActionFeedback -> _state.update { it.copy(actionFeedback = null) }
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
        val safeQtyText = if (ext.qty.isFinite() && ext.qty > 0.0) {
            DecimalMath.formatQty(java.math.BigDecimal.valueOf(ext.qty))
        } else "0"
        ConfirmActionDialog(
            title = "${s.closePosition}: ${ext.slotKey}?",
            body = if (s.isVi) "Gửi lệnh MARKET đóng vị thế đang mở trên sàn Binance ($safeQtyText ${ext.symbol})." else "Sends a MARKET close order for this exchange position ($safeQtyText ${ext.symbol}).",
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
            GuardMeterV2(
                label = s.openRisk,
                valueText = "${DecimalMath.formatPct(st.openRiskPctUsed)} / ${maxR?.let { DecimalMath.formatPct(it) } ?: "UNSET"}",
                progress = if (maxR != null && maxR > 0.0) (st.openRiskPctUsed / maxR).toFloat() else 1f
            )
            st.actionFeedback?.let { feedback ->
                Spacer(Modifier.height(8.dp))
                val bannerColor = if (st.actionIsError) BotColors.Loss else BotColors.Profit
                QuantCard(
                    modifier = Modifier.clickable { viewModel.onEvent(PositionsUiEvent.DismissActionFeedback) }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = feedback,
                            style = MaterialTheme.typography.bodySmall,
                            color = bannerColor,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (s.isVi) "Đóng" else "OK",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = BotColors.TextSecondary
                        )
                    }
                }
            }
        }

        if (st.slots.isEmpty() && st.unmanagedPositions.isEmpty()) {
            item {
                ElevatedQuantCard {
                    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
                        Text(s.noPositions, style = MaterialTheme.typography.bodyMedium, color = BotColors.TextMuted)
                    }
                }
            }
        } else {
            items(st.slots, key = { it.key }) { slot ->
                PositionCard(
                    slot = slot,
                    estRtCostRate = st.estRtCostBySlot[slot.key] ?: 0.0004,
                    onMoveBe = { viewModel.onEvent(PositionsUiEvent.RequestMoveBe(slot.key)) },
                    onTakePartial50 = { viewModel.onEvent(PositionsUiEvent.RequestTakePartial50(slot.key)) },
                    onClose = { viewModel.onEvent(PositionsUiEvent.RequestClose(slot.key)) }
                )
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
            Spacer(Modifier.height(96.dp))
        }
    }
}

@Composable
private fun PositionCard(
    slot: PositionSlot,
    estRtCostRate: Double,
    onMoveBe: () -> Unit,
    onTakePartial50: () -> Unit,
    onClose: () -> Unit
) {
    val s = LocalBotStrings.current
    val isLong = slot.side == PositionSide.LONG
    val pnl = slot.unrealizedPnl.toDouble()
    val pnlPct = slot.unrealizedPnlPct
    val sideColor = if (isLong) BotColors.Profit else BotColors.Loss
    val isOpen = slot.status == SlotStatus.OPEN
    val inProfit = if (isLong) slot.markPrice > slot.entryPrice else slot.markPrice < slot.entryPrice
    val canMoveBe = isOpen && !slot.plan.breakevenMoved && inProfit
    val canPartial = isOpen && !slot.plan.partialTpTaken
    val riskMultVal = slot.riskMult.toDouble()

    ElevatedQuantCard(
        glowColor = sideColor.copy(alpha = 0.75f),
        cornerRadius = 18.dp,
        contentPadding = 14.dp
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(slot.symbol, style = MaterialTheme.typography.headlineSmall, fontFamily = MonoFontFamily)
                    StatusPill(slot.side.id, sideColor)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusPill("[${slot.strategy.shortCode}] ${slot.strategy.displayLabel}", BotColors.Accent)
                    if (riskMultVal >= 1.05 || riskMultVal <= 0.90) {
                        val deltaPct = ((riskMultVal - 1.0) * 100.0).roundToInt()
                        AiBoostPill("AI ${if (deltaPct >= 0) "+" else ""}$deltaPct%")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (slot.status != SlotStatus.OPEN) {
                        StatusPill(
                            if (slot.status == SlotStatus.OPENING) s.syncingState else slot.status.id.uppercase(),
                            BotColors.Warning
                        )
                    }
                    if (slot.plan.breakevenMoved) StatusPill(s.beActive, BotColors.Warning)
                    if (slot.plan.partialTpTaken) StatusPill(if (s.isVi) "Đã chốt 1/2" else "PT Done", BotColors.Cyan)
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
        val slPctVal = slot.plan.slPct
        val tpPctVal = slot.plan.tpPct
        if (slPctVal > 0.0 && tpPctVal > 0.0) {
            val notional = slot.entryPrice.toDouble() * slot.qty.toDouble()
            val estFeeUsdt = notional * estRtCostRate
            val netRr = (tpPctVal - estRtCostRate) / (slPctVal + estRtCostRate)
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCell(
                    if (s.isVi) "Phí dự kiến" else "Est. Fee",
                    "-${DecimalMath.formatUsdt(estFeeUsdt)} $",
                    Modifier.weight(1f)
                )
                MetricCell(
                    if (s.isVi) "Net R:R (sau phí)" else "Net R:R",
                    String.format(java.util.Locale.US, "1:%.2f", netRr),
                    Modifier.weight(1f),
                    valueColor = when {
                        netRr < 1.0 -> BotColors.Loss
                        netRr >= 1.25 -> BotColors.Profit
                        else -> BotColors.Warning
                    }
                )
            }
        }
        if (slot.stopPrice != null && slot.targetPrice != null) {
            Spacer(Modifier.height(10.dp))
            PositionRangeBarV2(
                side = slot.side,
                stop = slot.stopPrice!!.toDouble(),
                entry = slot.entryPrice.toDouble(),
                mark = slot.markPrice.toDouble(),
                target = slot.targetPrice!!.toDouble(),
                isBreakeven = slot.plan.breakevenMoved
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = onMoveBe,
                enabled = canMoveBe,
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.weight(1f).height(48.dp),
                border = BorderStroke(1.dp, if (canMoveBe) BotColors.Warning else BotColors.BorderStrong)
            ) {
                Text(
                    if (s.isVi) "Dời BE" else "Move BE",
                    color = if (canMoveBe) BotColors.Warning else BotColors.TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
            OutlinedButton(
                onClick = onTakePartial50,
                enabled = canPartial,
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.weight(1f).height(48.dp),
                border = BorderStroke(1.dp, if (canPartial) BotColors.Accent else BotColors.BorderStrong)
            ) {
                Text(
                    if (s.isVi) "Chốt 50%" else "Take 50%",
                    color = if (canPartial) BotColors.Accent else BotColors.TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
            Button(
                onClick = onClose,
                enabled = isOpen,
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.weight(1f).height(48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = sideColor,
                    disabledContainerColor = BotColors.Border
                )
            ) {
                Text(
                    if (isOpen) (if (s.isVi) "Đóng" else "Close") else s.syncingState,
                    color = if (isOpen) Color.White else BotColors.TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun MetricCell(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = BotColors.TextPrimary) {
    Column(modifier = modifier) {
        Text(label, fontSize = 10.sp, color = BotColors.TextSecondary)
        Text(value, fontFamily = MonoFontFamily, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = valueColor)
    }
}



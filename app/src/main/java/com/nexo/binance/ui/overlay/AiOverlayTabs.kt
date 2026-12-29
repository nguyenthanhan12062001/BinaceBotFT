package com.nexo.binance.ui.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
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
import com.nexo.binance.core.model.AiChatMessage
import com.nexo.binance.core.model.AiOverlayMode
import com.nexo.binance.core.model.AiPendingApproval
import com.nexo.binance.core.model.BotConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
internal fun AiApprovalsTabContent(
    approvals: List<AiPendingApproval>,
    onApprove: (String) -> Unit,
    onDismiss: (String) -> Unit
) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(approvals.size) {
        while (approvals.isNotEmpty()) {
            delay(500L)
            nowMs = System.currentTimeMillis()
        }
    }
    val live = approvals.filterNot { it.isExpired(nowMs) }
    if (live.isEmpty()) {
        Box(modifier = Modifier.fillMaxWidth().height(92.dp), contentAlignment = Alignment.Center) {
            Text("Chưa có đề xuất Co-Pilot chờ duyệt", fontSize = 11.sp, color = BotColors.TextMuted, fontFamily = MonoFontFamily)
        }
        return
    }
    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(live, key = { it.id }) { card ->
            val rem = card.remainingFraction(nowMs)
            val secs = ((card.ttlMs - (nowMs - card.createdAtMs)).coerceAtLeast(0L) / 1000L)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(BotColors.SurfaceElevated.copy(alpha = 0.85f))
                    .border(1.dp, BotColors.Warning.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(card.source.tag, fontSize = 9.sp, fontWeight = FontWeight.Bold, color = BotColors.Warning, fontFamily = MonoFontFamily)
                    Text(card.symbolSideLabel, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = BotColors.TextPrimary, modifier = Modifier.weight(1f))
                    Text("Conf ${card.confidence}%", fontSize = 9.sp, color = BotColors.Cyan, fontFamily = MonoFontFamily)
                }
                Text(card.actionLabelVi, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = BotColors.TextPrimary)
                Text(card.reasonVi, fontSize = 10.sp, color = BotColors.TextSecondary, maxLines = 2, lineHeight = 14.sp)
                LinearProgressIndicator(
                    progress = { rem },
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                    color = if (rem < 0.3f) BotColors.Loss else BotColors.Warning,
                    trackColor = Color.White.copy(alpha = 0.12f)
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Còn ${secs}s", fontSize = 9.sp, color = BotColors.TextMuted, fontFamily = MonoFontFamily, modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = { onDismiss(card.id) },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("approval_dismiss_${card.id}")
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Bỏ qua", tint = BotColors.TextMuted, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("Bỏ qua", fontSize = 10.sp, color = BotColors.TextMuted)
                    }
                    Button(
                        onClick = { onApprove(card.id) },
                        colors = ButtonDefaults.buttonColors(containerColor = BotColors.Profit, contentColor = Color.Black),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("approval_apply_${card.id}")
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = "Áp dụng ngay", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("Áp dụng", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
internal fun AiQuickChatTabContent(
    activeScreenName: String,
    messages: List<AiChatMessage>,
    isSending: Boolean,
    prefillQuestion: String,
    onPrefillConsumed: () -> Unit,
    onSendQuestion: (String) -> Unit
) {
    var input by remember { mutableStateOf("") }
    LaunchedEffect(prefillQuestion) {
        if (prefillQuestion.isNotBlank()) {
            input = prefillQuestion
            onPrefillConsumed()
        }
    }
    val chips = remember(activeScreenName) {
        when (activeScreenName.lowercase()) {
            "chart" -> listOf("Phân tích nến hiện tại", "Rủi ro vào lệnh lúc này?", "Vùng vô hiệu kịch bản?")
            "positions" -> listOf("Đánh giá lệnh đang mở", "Nên dời SL chưa?", "Rủi ro danh mục?")
            "history" -> listOf("Vì sao chuỗi vừa rồi thua?", "Chiến lược nào tốt nhất?")
            else -> listOf("Tóm tắt tình trạng bot", "Vì sao bot chưa vào lệnh?", "Vĩ mô hiện tại ra sao?")
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            chips.forEach { chip ->
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(50))
                        .background(BotColors.Cyan.copy(alpha = 0.14f))
                        .border(1.dp, BotColors.Cyan.copy(alpha = 0.45f), RoundedCornerShape(50))
                        .clickable { onSendQuestion(chip) }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(chip, fontSize = 10.sp, color = BotColors.Cyan, fontFamily = MonoFontFamily)
                }
            }
        }
        LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(min = 76.dp, max = 165.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (messages.isEmpty()) {
                item {
                    Text("Chọn gợi ý nhanh hoặc hỏi BotFT Copilot dựa trên dữ liệu live.", fontSize = 10.sp, color = BotColors.TextMuted, modifier = Modifier.padding(8.dp))
                }
            }
            items(messages, key = { it.id }) { m ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (m.isUser) BotColors.Accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.06f))
                        .padding(8.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(if (m.isUser) "BẠN" else "COPILOT", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = if (m.isUser) BotColors.Accent else BotColors.Cyan, fontFamily = MonoFontFamily)
                        if (m.providerTag.isNotBlank()) Text(m.providerTag, fontSize = 8.sp, color = BotColors.TextMuted, fontFamily = MonoFontFamily)
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(m.text, fontSize = 11.sp, color = BotColors.TextPrimary, lineHeight = 15.sp)
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text("Hỏi nhanh về bot…", fontSize = 11.sp, color = BotColors.TextMuted) },
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(fontSize = 11.sp, color = BotColors.TextPrimary),
                modifier = Modifier.weight(1f).testTag("ai_chat_input")
            )
            IconButton(
                onClick = {
                    val q = input.trim()
                    if (q.isNotBlank()) {
                        input = ""
                        onSendQuestion(q)
                    }
                },
                enabled = !isSending,
                modifier = Modifier.testTag("ai_chat_send")
            ) {
                if (isSending) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = BotColors.Cyan)
                else Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Gửi câu hỏi AI", tint = BotColors.Cyan, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
internal fun AiOverlayShellHost(
    runtime: BotRuntimeManager,
    cfg: BotConfig,
    currentRoute: String?,
    onOpenControlCenter: () -> Unit,
    onOpenFullLogs: () -> Unit
) {
    val uiScope = rememberCoroutineScope()
    val aiThought by runtime.ai.activeThought.collectAsState()
    val snap by runtime.snapshot.collectAsState()
    val allLogs by runtime.logsFlow.collectAsState(initial = emptyList())
    val ovPrefs by runtime.control.overlayPrefs.collectAsState()
    val approvals by runtime.control.approvals.items.collectAsState()
    val chatMessages by runtime.control.chatMessages.collectAsState()
    val isChatSending by runtime.control.isChatSending.collectAsState()
    val totalOpen = maxOf(snap.engineState.slots.size, snap.exchangePositions.size)
    val pillText = "${totalOpen}L | ${String.format(Locale.US, "%+.1f$", snap.unrealizedPnl)}"

    AiReasoningOverlay(
        mode = cfg.aiOverlayMode,
        savedPosX = cfg.aiOverlayPosX,
        savedPosY = cfg.aiOverlayPosY,
        thought = aiThought,
        allLogs = allLogs,
        effectiveModeLabel = snap.aiEffectiveModeLabel,
        quotaLabel = snap.aiDailyQuotaText,
        telemetryPillText = pillText,
        breakerTripped = snap.aiBreakerTripped,
        bubbleFilter = ovPrefs.bubbleFilter,
        showTelemetryPill = ovPrefs.showTelemetryPill,
        activeScreenName = currentRoute ?: "Dashboard",
        approvals = approvals,
        chatMessages = chatMessages,
        isChatSending = isChatSending,
        onSetIntelligenceMode = { mode -> uiScope.launch { runtime.setIntelligenceMode(mode) } },
        onScanNewsNow = { runtime.triggerNewsScanNow() },
        onWatchPositionsNow = { runtime.triggerPositionWatchNow() },
        onResetBreaker = { runtime.resetAiBreaker() },
        onApproveCard = { runtime.approvePendingCard(it) },
        onDismissCard = { runtime.control.approvals.dismiss(it) },
        onSendChat = { q -> runtime.control.sendCopilotQuestion(q, cfg, snap, snap.engineState.slots.values.toList(), allLogs) },
        onOpenControlCenter = onOpenControlCenter,
        onSavePosition = { x, y -> runtime.setAiOverlayPosition(x, y) },
        onHideOverlay = { runtime.setAiOverlayMode(AiOverlayMode.OFF) },
        onOpenFullLogs = onOpenFullLogs
    )
}

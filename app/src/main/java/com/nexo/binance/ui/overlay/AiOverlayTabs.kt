package com.nexo.binance.ui.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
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
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Chưa có đề xuất Co-Pilot chờ duyệt", fontSize = 13.sp, color = BotColors.TextMuted)
        }
        return
    }
    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(live, key = { it.id }) { card ->
            val rem = card.remainingFraction(nowMs)
            val secs = ((card.ttlMs - (nowMs - card.createdAtMs)).coerceAtLeast(0L) / 1000L)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(BotColors.SurfaceElevated)
                    .border(1.dp, BotColors.Warning.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(card.source.tag, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = BotColors.Warning, fontFamily = MonoFontFamily)
                    Text(card.symbolSideLabel, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = BotColors.TextPrimary, modifier = Modifier.weight(1f))
                    Text("Conf ${card.confidence}%", fontSize = 11.sp, color = BotColors.Cyan, fontFamily = MonoFontFamily)
                }
                Text(card.actionLabelVi, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = BotColors.TextPrimary)
                Text(card.reasonVi, fontSize = 13.sp, color = BotColors.TextSecondary, lineHeight = 18.sp)
                LinearProgressIndicator(
                    progress = { rem },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                    color = if (rem < 0.3f) BotColors.Loss else BotColors.Warning,
                    trackColor = Color.White.copy(alpha = 0.12f)
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Còn ${secs}s", fontSize = 11.sp, color = BotColors.TextMuted, fontFamily = MonoFontFamily, modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = { onDismiss(card.id) },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("approval_dismiss_${card.id}")
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Bỏ qua", tint = BotColors.TextMuted, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Bỏ qua", fontSize = 12.sp, color = BotColors.TextMuted)
                    }
                    Button(
                        onClick = { onApprove(card.id) },
                        colors = ButtonDefaults.buttonColors(containerColor = BotColors.Profit, contentColor = Color.Black),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("approval_apply_${card.id}")
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = "Áp dụng ngay", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Áp dụng", fontSize = 12.sp, fontWeight = FontWeight.Bold)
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
    input: String,
    onInputChange: (String) -> Unit,
    onSendQuestion: (String) -> Unit,
    onClearChat: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var lastUserSent by remember { mutableStateOf<String?>(null) }
    var copiedId by remember { mutableStateOf<Long?>(null) }
    var showNewMsgPill by remember { mutableStateOf(false) }

    val nearBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount == 0 || lastVisible >= info.totalItemsCount - 2
        }
    }

    LaunchedEffect(Unit) {
        if (messages.isNotEmpty()) listState.scrollToItem(messages.lastIndex)
    }

    LaunchedEffect(messages.size) {
        if (messages.isEmpty()) {
            showNewMsgPill = false
        } else if (nearBottom || messages.last().isUser) {
            listState.animateScrollToItem(messages.lastIndex)
            showNewMsgPill = false
        } else {
            showNewMsgPill = true
        }
    }

    LaunchedEffect(nearBottom) {
        if (nearBottom) showNewMsgPill = false
    }

    LaunchedEffect(copiedId) {
        if (copiedId != null) {
            delay(1_400L)
            copiedId = null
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

    fun submitInput() {
        val q = input.trim()
        if (q.isNotBlank() && !isSending) {
            lastUserSent = q
            onInputChange("")
            onSendQuestion(q)
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                chips.forEach { chip ->
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(50))
                            .background(BotColors.Cyan.copy(alpha = 0.14f))
                            .border(1.dp, BotColors.Cyan.copy(alpha = 0.45f), RoundedCornerShape(50))
                            .clickable {
                                lastUserSent = chip
                                onSendQuestion(chip)
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(chip, fontSize = 11.sp, color = BotColors.Cyan, fontFamily = MonoFontFamily)
                    }
                }
            }
            if (messages.isNotEmpty()) {
                IconButton(
                    onClick = onClearChat,
                    modifier = Modifier.testTag("ai_chat_clear")
                ) {
                    Icon(Icons.Filled.DeleteOutline, contentDescription = "Xóa hội thoại", tint = BotColors.TextMuted, modifier = Modifier.size(20.dp))
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (messages.isEmpty()) {
                    item {
                        Box(modifier = Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                            Text("Chọn gợi ý nhanh hoặc hỏi BotFT Copilot dựa trên dữ liệu live.", fontSize = 13.sp, color = BotColors.TextMuted)
                        }
                    }
                }
                items(messages, key = { it.id }) { m ->
                    val isErr = m.providerTag == "ERR"
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                when {
                                    isErr -> BotColors.LossSoft
                                    m.isUser -> BotColors.Accent.copy(alpha = 0.18f)
                                    else -> BotColors.SurfaceElevated
                                }
                            )
                            .border(
                                1.dp,
                                when {
                                    isErr -> BotColors.Loss.copy(alpha = 0.45f)
                                    m.isUser -> BotColors.Accent.copy(alpha = 0.35f)
                                    else -> BotColors.Border
                                },
                                RoundedCornerShape(12.dp)
                            )
                            .clickable {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("BotFT AI", m.text))
                                copiedId = m.id
                            }
                            .padding(10.dp)
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (m.isUser) "BẠN" else "COPILOT",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isErr) BotColors.Loss else if (m.isUser) BotColors.Accent else BotColors.Cyan,
                                fontFamily = MonoFontFamily
                            )
                            if (m.providerTag.isNotBlank()) {
                                Text(m.providerTag, fontSize = 11.sp, color = BotColors.TextMuted, fontFamily = MonoFontFamily)
                            }
                            if (copiedId == m.id) {
                                Text("Đã copy", fontSize = 11.sp, color = BotColors.Profit, fontFamily = MonoFontFamily)
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = renderSimpleMarkdown(m.text),
                            fontSize = 13.sp,
                            color = BotColors.TextPrimary,
                            lineHeight = 19.sp
                        )
                        if (isErr && !lastUserSent.isNullOrBlank()) {
                            Spacer(Modifier.height(4.dp))
                            TextButton(
                                onClick = { lastUserSent?.let(onSendQuestion) },
                                modifier = Modifier.minimumInteractiveComponentSize().testTag("ai_chat_retry")
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = "Thử lại", tint = BotColors.Warning, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Thử lại", fontSize = 12.sp, color = BotColors.Warning)
                            }
                        }
                    }
                }
            }
            if (showNewMsgPill && messages.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = BotColors.Accent,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 8.dp)
                        .minimumInteractiveComponentSize()
                        .clickable {
                            scope.launch {
                                listState.animateScrollToItem(messages.lastIndex)
                                showNewMsgPill = false
                            }
                        }
                        .testTag("ai_chat_new_messages_pill")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Filled.ArrowDownward, null, tint = BotColors.Background, modifier = Modifier.size(14.dp))
                        Text("Tin mới", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = BotColors.Background)
                    }
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = input,
                onValueChange = onInputChange,
                placeholder = { Text("Hỏi về bot, lệnh, vĩ mô…", fontSize = 13.sp, color = BotColors.TextMuted) },
                minLines = 1,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submitInput() }),
                textStyle = LocalTextStyle.current.copy(fontSize = 13.sp, color = BotColors.TextPrimary),
                modifier = Modifier.weight(1f).testTag("ai_chat_input")
            )
            IconButton(
                onClick = { submitInput() },
                enabled = !isSending,
                modifier = Modifier.testTag("ai_chat_send")
            ) {
                if (isSending) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = BotColors.Cyan)
                else Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Gửi câu hỏi AI", tint = BotColors.Cyan, modifier = Modifier.size(22.dp))
            }
        }
    }
}

private fun renderSimpleMarkdown(raw: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < raw.length) {
        when {
            raw.startsWith("**", i) -> {
                val end = raw.indexOf("**", i + 2)
                if (end != -1) {
                    val startLen = length
                    append(raw.substring(i + 2, end))
                    addStyle(SpanStyle(fontWeight = FontWeight.Bold), startLen, length)
                    i = end + 2
                } else {
                    append(raw[i])
                    i++
                }
            }
            raw[i] == '`' -> {
                val end = raw.indexOf('`', i + 1)
                if (end != -1) {
                    val startLen = length
                    append(raw.substring(i + 1, end))
                    addStyle(
                        SpanStyle(
                            fontFamily = MonoFontFamily,
                            color = BotColors.Cyan,
                            background = Color.White.copy(alpha = 0.08f)
                        ),
                        startLen,
                        length
                    )
                    i = end + 1
                } else {
                    append(raw[i])
                    i++
                }
            }
            else -> {
                append(raw[i])
                i++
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
        onClearChat = { runtime.control.clearChat() },
        onOpenControlCenter = onOpenControlCenter,
        onSavePosition = { x, y -> runtime.setAiOverlayPosition(x, y) },
        onHideOverlay = { runtime.setAiOverlayMode(AiOverlayMode.OFF) },
        onOpenFullLogs = onOpenFullLogs
    )
}

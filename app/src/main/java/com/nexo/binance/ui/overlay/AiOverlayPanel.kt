package com.nexo.binance.ui.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal enum class AiOverlayFilter(val label: String) {
    ALL("Tất cả"), TRADES("Lệnh"), LEARNING("Học"), SYSTEM("Hệ thống");
    fun matches(ev: LogEvent): Boolean = when (this) {
        ALL -> ev.tag.startsWith("AI")
        TRADES -> ev.tag == "AI-ENTRY" || ev.tag == "AI-WATCH"
        LEARNING -> ev.tag == "AI-WIN" || ev.tag == "AI-MEM" || ev.tag == "AI-COACH" || ev.tag == "AI-TUNE"
        SYSTEM -> ev.tag == "AI-NEWS" || ev.tag == "AI-GUARD" || ev.tag == "AI-SHADOW" || ev.tag == "AI"
    }
}

internal enum class AiHubTab(val label: String) { LOG("Log"), PROPOSALS("Đề xuất"), CHAT("Hỏi AI") }

@Stable
internal class AiOverlayPanelState {
    var hubTab by mutableStateOf(AiHubTab.LOG)
    var filter by mutableStateOf(AiOverlayFilter.ALL)
    var expandedLogId by mutableStateOf<Long?>(null)
    var chatInput by mutableStateOf("")
    var isFullHeight by mutableStateOf(false)
}

internal fun toneColor(tone: AiThoughtTone): Color = when (tone) {
    AiThoughtTone.THINKING -> BotColors.Cyan
    AiThoughtTone.POSITIVE -> BotColors.Profit
    AiThoughtTone.WARNING -> BotColors.Warning
    AiThoughtTone.SHADOW -> BotColors.Purple
    AiThoughtTone.ERROR -> BotColors.Loss
    AiThoughtTone.IDLE -> BotColors.Accent
}

internal fun aiTagColor(ev: LogEvent): Color = when {
    ev.tag == "AI-WIN" -> BotColors.Profit
    ev.tag == "AI-GUARD" -> BotColors.Warning
    ev.tag == "AI-SHADOW" -> BotColors.Purple
    ev.level == LogLevel.CRITICAL -> BotColors.Loss
    ev.level == LogLevel.WARN -> BotColors.Warning
    ev.tag == "AI-ENTRY" -> BotColors.Cyan
    ev.tag == "AI-COACH" -> BotColors.Warning
    else -> BotColors.Accent
}

internal fun Modifier.frostedGlassSurface(accent: Color, cornerRadius: Int = 20): Modifier {
    val shape = RoundedCornerShape(cornerRadius.dp)
    return this
        .shadow(16.dp, shape, ambientColor = accent.copy(alpha = 0.22f), spotColor = Color.Black.copy(alpha = 0.65f))
        .clip(shape)
        .background(BotColors.Surface.copy(alpha = 0.96f))
        .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), accent.copy(alpha = 0.35f), BotColors.Border)), shape)
}

@Composable
internal fun AiGlassLogPanel(
    thought: AiActiveThought,
    aiLogs: List<LogEvent>,
    effectiveModeLabel: String,
    quotaLabel: String = "",
    breakerTripped: Boolean = false,
    activeScreenName: String = "Dashboard",
    approvals: List<AiPendingApproval> = emptyList(),
    chatMessages: List<AiChatMessage> = emptyList(),
    isChatSending: Boolean = false,
    modifier: Modifier = Modifier,
    onSetIntelligenceMode: (BotIntelligenceMode) -> Unit = {},
    onScanNewsNow: () -> Unit = {},
    onWatchPositionsNow: () -> Unit = {},
    onResetBreaker: () -> Unit = {},
    onApproveCard: (String) -> Unit = {},
    onDismissCard: (String) -> Unit = {},
    onSendChat: (String) -> Unit = {},
    onClearChat: () -> Unit = {},
    onOpenControlCenter: () -> Unit = {},
    onCollapse: () -> Unit,
    onHideOverlay: () -> Unit,
    onOpenFullLogs: () -> Unit,
    panelState: AiOverlayPanelState = remember { AiOverlayPanelState() }
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val imeOpen = WindowInsets.ime.getBottom(density) > 0

    BackHandler(onBack = onCollapse)

    LaunchedEffect(Unit, approvals.size) {
        if (approvals.isNotEmpty() && panelState.hubTab == AiHubTab.LOG) {
            panelState.hubTab = AiHubTab.PROPOSALS
        }
    }
    LaunchedEffect(imeOpen, panelState.hubTab) {
        if (imeOpen || panelState.hubTab == AiHubTab.CHAT) {
            panelState.isFullHeight = true
        }
    }

    var menuExpanded by remember { mutableStateOf(false) }
    var confirmHideOpen by remember { mutableStateOf(false) }

    if (confirmHideOpen) {
        AlertDialog(
            onDismissRequest = { confirmHideOpen = false },
            containerColor = BotColors.SurfaceElevated,
            title = { Text("Ẩn AI Pet?", color = BotColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = { Text("Bạn có thể bật lại bóng nổi hoặc thanh gập trong Cài đặt → Chung.", color = BotColors.TextSecondary, fontSize = 13.sp) },
            confirmButton = {
                Button(
                    onClick = { confirmHideOpen = false; onHideOverlay() },
                    colors = ButtonDefaults.buttonColors(containerColor = BotColors.Loss, contentColor = Color.White),
                    modifier = Modifier.testTag("ai_overlay_confirm_hide")
                ) { Text("Ẩn") }
            },
            dismissButton = {
                TextButton(onClick = { confirmHideOpen = false }) { Text("Hủy", color = BotColors.TextSecondary) }
            }
        )
    }

    val hubTab = panelState.hubTab
    val filter = panelState.filter
    val expandedLogId = panelState.expandedLogId
    val filtered = remember(aiLogs, filter) { aiLogs.filter { filter.matches(it) }.take(60) }
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val accent = toneColor(if (breakerTripped) AiThoughtTone.ERROR else thought.tone)

    Column(
        modifier = modifier
            .frostedGlassSurface(accent = accent, cornerRadius = 22)
            .imePadding()
            .padding(top = 6.dp, bottom = 10.dp, start = 14.dp, end = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Drag handle for 2-detent toggling (60% / 92%) or swipe-down close
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
                .pointerInput(Unit) {
                    var totalDy = 0f
                    detectVerticalDragGestures(
                        onDragStart = { totalDy = 0f },
                        onDragEnd = {
                            when {
                                totalDy < -40f -> panelState.isFullHeight = true
                                totalDy > 140f -> onCollapse()
                                totalDy > 40f -> if (panelState.isFullHeight) panelState.isFullHeight = false else onCollapse()
                            }
                        }
                    ) { _, dy -> totalDy += dy }
                }
                .clickable { panelState.isFullHeight = !panelState.isFullHeight }
                .testTag("ai_sheet_drag_handle"),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(42.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.28f))
            )
        }

        // Compact Header + Overflow menu
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.18f))
                    .border(1.dp, accent.copy(alpha = 0.65f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.AutoAwesome, contentDescription = "AI Control Hub", tint = accent, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "${effectiveModeLabel.ifBlank { "AI Pet" }}${if (quotaLabel.isNotBlank()) " • $quotaLabel" else ""}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                    fontFamily = MonoFontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    thought.labelVi,
                    fontSize = 13.sp,
                    color = BotColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box {
                IconButton(onClick = { menuExpanded = true }, modifier = Modifier.testTag("ai_overlay_more_menu")) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "Tùy chọn nhanh", tint = BotColors.TextSecondary, modifier = Modifier.size(20.dp))
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = BotColors.SurfaceElevated
                ) {
                    DropdownMenuItem(
                        text = { Text("Chế độ AI Hybrid", fontSize = 13.sp, color = BotColors.Cyan) },
                        leadingIcon = { Icon(Icons.Filled.AutoAwesome, null, tint = BotColors.Cyan) },
                        onClick = { menuExpanded = false; onSetIntelligenceMode(BotIntelligenceMode.AI_HYBRID) }
                    )
                    DropdownMenuItem(
                        text = { Text("Chế độ Pure Bot", fontSize = 13.sp, color = BotColors.TextPrimary) },
                        leadingIcon = { Icon(Icons.Filled.Memory, null, tint = BotColors.TextSecondary) },
                        onClick = { menuExpanded = false; onSetIntelligenceMode(BotIntelligenceMode.PURE_BOT) }
                    )
                    DropdownMenuItem(
                        text = { Text("Quét tin ngay", fontSize = 13.sp, color = BotColors.Accent) },
                        leadingIcon = { Icon(Icons.Filled.Newspaper, null, tint = BotColors.Accent) },
                        onClick = { menuExpanded = false; onScanNewsNow() }
                    )
                    DropdownMenuItem(
                        text = { Text("Watch lệnh ngay", fontSize = 13.sp, color = BotColors.Profit) },
                        leadingIcon = { Icon(Icons.Filled.Visibility, null, tint = BotColors.Profit) },
                        onClick = { menuExpanded = false; onWatchPositionsNow() }
                    )
                    DropdownMenuItem(
                        text = { Text("AI Control Center", fontSize = 13.sp, color = BotColors.TextPrimary) },
                        leadingIcon = { Icon(Icons.Filled.Tune, null, tint = BotColors.Cyan) },
                        onClick = { menuExpanded = false; onOpenControlCenter() }
                    )
                    DropdownMenuItem(
                        text = { Text("Mở Full Logs", fontSize = 13.sp, color = BotColors.TextPrimary) },
                        leadingIcon = { Icon(Icons.Filled.Article, null, tint = BotColors.TextSecondary) },
                        onClick = { menuExpanded = false; onOpenFullLogs() }
                    )
                    HorizontalDivider(color = BotColors.Border)
                    DropdownMenuItem(
                        text = { Text("Ẩn AI Pet…", fontSize = 13.sp, color = BotColors.Loss) },
                        leadingIcon = { Icon(Icons.Filled.VisibilityOff, null, tint = BotColors.Loss) },
                        onClick = { menuExpanded = false; confirmHideOpen = true }
                    )
                }
            }
            IconButton(onClick = onCollapse, modifier = Modifier.testTag("ai_overlay_collapse")) {
                Icon(Icons.Filled.Close, contentDescription = "Đóng bảng AI", tint = BotColors.TextPrimary, modifier = Modifier.size(20.dp))
            }
        }

        // Breaker Warning Banner — shown ONLY when tripped
        if (breakerTripped) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(BotColors.LossSoft)
                    .border(1.dp, BotColors.Loss.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("AI Breaker đang tạm ngắt do lỗi liên tiếp", fontSize = 12.sp, color = BotColors.Loss, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onResetBreaker, modifier = Modifier.testTag("ai_overlay_reset_breaker")) {
                    Text("Reset Breaker", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = BotColors.Loss)
                }
            }
        }

        // 3 Hub Tabs (Log / Đề xuất / Hỏi AI)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AiHubTab.entries.forEach { tab ->
                val active = hubTab == tab
                val badge = if (tab == AiHubTab.PROPOSALS && approvals.isNotEmpty()) " (${approvals.size})" else ""
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (active) accent.copy(alpha = 0.22f) else BotColors.SurfaceElevated)
                        .border(1.dp, if (active) accent.copy(alpha = 0.8f) else BotColors.Border, RoundedCornerShape(12.dp))
                        .clickable { panelState.hubTab = tab }
                        .padding(vertical = 8.dp)
                        .testTag("ai_hub_tab_${tab.name.lowercase()}"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "${tab.label}$badge",
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) accent else BotColors.TextSecondary,
                        fontFamily = MonoFontFamily,
                        maxLines = 1
                    )
                }
            }
        }
        HorizontalDivider(color = BotColors.Border)

        // Tab Body fills remaining sheet height
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (hubTab) {
                AiHubTab.LOG -> {
                    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AiOverlayFilter.entries.forEach { f ->
                                val active = f == filter
                                QuickChip(f.label, if (active) accent else BotColors.TextMuted) { panelState.filter = f }
                            }
                        }
                        if (filtered.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Chưa có suy luận AI trong mục này", fontSize = 13.sp, color = BotColors.TextMuted)
                            }
                        } else {
                            LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(filtered, key = { it.id }) { ev ->
                                    val col = aiTagColor(ev)
                                    val exp = expandedLogId == ev.id
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(if (exp) BotColors.SurfaceElevated else BotColors.Background.copy(alpha = 0.65f))
                                            .border(1.dp, col.copy(alpha = if (exp) 0.55f else 0.22f), RoundedCornerShape(12.dp))
                                            .clickable { panelState.expandedLogId = if (exp) null else ev.id }
                                            .padding(horizontal = 10.dp, vertical = 8.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(timeFmt.format(Date(ev.timestampMs)), fontSize = 11.sp, fontFamily = MonoFontFamily, color = BotColors.TextMuted)
                                            Text(ev.tag, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFontFamily, color = col)
                                        }
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            ev.message,
                                            fontSize = 13.sp,
                                            color = BotColors.TextPrimary,
                                            maxLines = if (exp) Int.MAX_VALUE else 3,
                                            overflow = TextOverflow.Ellipsis,
                                            lineHeight = 18.sp
                                        )
                                        if (exp) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                                                QuickChip("Hỏi AI về log này", BotColors.Cyan) {
                                                    panelState.chatInput = "Giải thích log [${ev.tag}]: ${ev.message.take(120)}"
                                                    panelState.hubTab = AiHubTab.CHAT
                                                }
                                                QuickChip("Copy", BotColors.TextSecondary) {
                                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                    cm.setPrimaryClip(ClipData.newPlainText("BotFT log", "[${ev.tag}] ${ev.message}"))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                AiHubTab.PROPOSALS -> AiApprovalsTabContent(approvals, onApproveCard, onDismissCard)
                AiHubTab.CHAT -> AiQuickChatTabContent(
                    activeScreenName = activeScreenName,
                    messages = chatMessages,
                    isSending = isChatSending,
                    input = panelState.chatInput,
                    onInputChange = { panelState.chatInput = it },
                    onSendQuestion = onSendChat,
                    onClearChat = onClearChat
                )
            }
        }
    }
}

@Composable
private fun QuickChip(label: String, tint: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(50))
            .background(tint.copy(alpha = 0.14f))
            .border(1.dp, tint.copy(alpha = 0.45f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = tint, fontFamily = MonoFontFamily, maxLines = 1)
    }
}

@Composable
internal fun AiCollapsibleBarOverlay(
    thought: AiActiveThought,
    aiLogs: List<LogEvent>,
    effectiveModeLabel: String,
    unreadCount: Int,
    quotaLabel: String = "",
    breakerTripped: Boolean = false,
    activeScreenName: String = "Dashboard",
    approvals: List<AiPendingApproval> = emptyList(),
    chatMessages: List<AiChatMessage> = emptyList(),
    isChatSending: Boolean = false,
    onRead: () -> Unit,
    onSetIntelligenceMode: (BotIntelligenceMode) -> Unit = {},
    onScanNewsNow: () -> Unit = {},
    onWatchPositionsNow: () -> Unit = {},
    onResetBreaker: () -> Unit = {},
    onApproveCard: (String) -> Unit = {},
    onDismissCard: (String) -> Unit = {},
    onSendChat: (String) -> Unit = {},
    onClearChat: () -> Unit = {},
    onOpenControlCenter: () -> Unit = {},
    onHideOverlay: () -> Unit,
    onOpenFullLogs: () -> Unit,
    panelState: AiOverlayPanelState = remember { AiOverlayPanelState() },
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val latest = aiLogs.firstOrNull()
    val accent = toneColor(if (breakerTripped) AiThoughtTone.ERROR else thought.tone)

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isWide = maxWidth > maxHeight || maxWidth >= 600.dp
        val sheetHeightFraction = if (panelState.isFullHeight || isWide) 0.92f else 0.60f

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut(),
            modifier = Modifier
                .align(if (isWide) Alignment.BottomEnd else Alignment.BottomCenter)
                .padding(horizontal = 8.dp, vertical = 8.dp)
                .padding(bottom = 52.dp)
        ) {
            AiGlassLogPanel(
                thought = thought, aiLogs = aiLogs, effectiveModeLabel = effectiveModeLabel,
                quotaLabel = quotaLabel, breakerTripped = breakerTripped, activeScreenName = activeScreenName,
                approvals = approvals, chatMessages = chatMessages, isChatSending = isChatSending,
                modifier = (if (isWide) Modifier.widthIn(max = 420.dp) else Modifier.fillMaxWidth())
                    .fillMaxHeight(sheetHeightFraction),
                onSetIntelligenceMode = onSetIntelligenceMode, onScanNewsNow = onScanNewsNow,
                onWatchPositionsNow = onWatchPositionsNow, onResetBreaker = onResetBreaker,
                onApproveCard = onApproveCard, onDismissCard = onDismissCard, onSendChat = onSendChat,
                onClearChat = onClearChat,
                onOpenControlCenter = { expanded = false; onOpenControlCenter() },
                onCollapse = { expanded = false }, onHideOverlay = onHideOverlay, onOpenFullLogs = onOpenFullLogs,
                panelState = panelState
            )
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp)
                .frostedGlassSurface(accent = accent, cornerRadius = 14)
                .clickable { expanded = !expanded; if (expanded) onRead() }
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .testTag("ai_bar_toggle"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(accent))
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (thought.isThinking) thought.labelVi else (latest?.let { "[${it.tag}] ${it.message}" } ?: thought.labelVi),
                fontSize = 12.sp, color = BotColors.TextPrimary, fontFamily = MonoFontFamily,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
            )
            if (unreadCount > 0 && !expanded) {
                Spacer(Modifier.width(6.dp))
                Box(Modifier.clip(RoundedCornerShape(50)).background(accent.copy(alpha = 0.25f)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                    Text(if (unreadCount > 9) "9+" else unreadCount.toString(), fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFontFamily, color = accent)
                }
            }
            Spacer(Modifier.width(4.dp))
            Icon(if (expanded) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowUp, contentDescription = if (expanded) "Thu gọn" else "Mở rộng", tint = BotColors.TextSecondary, modifier = Modifier.size(20.dp))
        }
    }
}

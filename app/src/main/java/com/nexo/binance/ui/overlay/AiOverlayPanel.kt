package com.nexo.binance.ui.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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

internal fun Modifier.frostedGlassSurface(accent: Color, cornerRadius: Int = 18): Modifier {
    val shape = RoundedCornerShape(cornerRadius.dp)
    return this
        .shadow(14.dp, shape, ambientColor = accent.copy(alpha = 0.25f), spotColor = Color.Black.copy(alpha = 0.55f))
        .clip(shape)
        .background(Brush.verticalGradient(listOf(BotColors.SurfaceElevated.copy(alpha = 0.84f), BotColors.SurfaceTerminal.copy(alpha = 0.76f))))
        .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.24f), accent.copy(alpha = 0.34f), Color.White.copy(alpha = 0.08f))), shape)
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
    maxListHeightDp: Int = 210,
    onSetIntelligenceMode: (BotIntelligenceMode) -> Unit = {},
    onScanNewsNow: () -> Unit = {},
    onWatchPositionsNow: () -> Unit = {},
    onResetBreaker: () -> Unit = {},
    onApproveCard: (String) -> Unit = {},
    onDismissCard: (String) -> Unit = {},
    onSendChat: (String) -> Unit = {},
    onOpenControlCenter: () -> Unit = {},
    onCollapse: () -> Unit,
    onHideOverlay: () -> Unit,
    onOpenFullLogs: () -> Unit
) {
    val context = LocalContext.current
    var hubTab by remember { mutableStateOf(AiHubTab.LOG) }
    var filter by remember { mutableStateOf(AiOverlayFilter.ALL) }
    var expandedLogId by remember { mutableStateOf<Long?>(null) }
    var prefillChat by remember { mutableStateOf("") }
    val filtered = remember(aiLogs, filter) { aiLogs.filter { filter.matches(it) }.take(40) }
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val accent = toneColor(if (breakerTripped) AiThoughtTone.ERROR else thought.tone)

    Column(
        modifier = modifier
            .frostedGlassSurface(accent = accent, cornerRadius = 18)
            .padding(top = 8.dp, bottom = 10.dp, start = 12.dp, end = 8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        // Tier 1: Compact Header
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(28.dp).clip(CircleShape).background(accent.copy(alpha = 0.20f)).border(1.dp, accent.copy(alpha = 0.65f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.AutoAwesome, contentDescription = "AI Control Hub", tint = accent, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("${effectiveModeLabel.ifBlank { "AI Pet" }}${if (quotaLabel.isNotBlank()) " • $quotaLabel" else ""}", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = accent, fontFamily = MonoFontFamily, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(thought.labelVi, fontSize = 11.sp, color = BotColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onOpenControlCenter, modifier = Modifier.testTag("ai_overlay_control_center")) {
                Icon(Icons.Filled.Tune, contentDescription = "Mở AI Control Center", tint = BotColors.Cyan, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onHideOverlay, modifier = Modifier.testTag("ai_overlay_hide")) {
                Icon(Icons.Filled.VisibilityOff, contentDescription = "Ẩn AI Pet", tint = BotColors.TextMuted, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onCollapse, modifier = Modifier.testTag("ai_overlay_collapse")) {
                Icon(Icons.Filled.Close, contentDescription = "Thu gọn", tint = BotColors.TextPrimary, modifier = Modifier.size(18.dp))
            }
        }

        // Tier 2: Horizontal Quick Action Bar
        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            QuickChip("AI Hybrid", BotColors.Cyan) { onSetIntelligenceMode(BotIntelligenceMode.AI_HYBRID) }
            QuickChip("Pure Bot", BotColors.TextSecondary) { onSetIntelligenceMode(BotIntelligenceMode.PURE_BOT) }
            QuickChip("Quét tin", BotColors.Accent, onScanNewsNow)
            QuickChip("Watch lệnh", BotColors.Profit, onWatchPositionsNow)
            QuickChip("Full Logs", BotColors.TextMuted, onOpenFullLogs)
            if (breakerTripped) QuickChip("Reset Breaker", BotColors.Loss, onResetBreaker)
        }

        // Tier 3: 3 Hub Tabs (Log / Đề xuất / Hỏi AI)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AiHubTab.entries.forEach { tab ->
                val active = hubTab == tab
                val badge = if (tab == AiHubTab.PROPOSALS && approvals.isNotEmpty()) " (${approvals.size})" else ""
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.05f))
                        .border(1.dp, if (active) accent.copy(alpha = 0.75f) else Color.White.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                        .clickable { hubTab = tab }
                        .padding(vertical = 6.dp)
                        .testTag("ai_hub_tab_${tab.name.lowercase()}"),
                    contentAlignment = Alignment.Center
                ) {
                    Text("${tab.label}$badge", fontSize = 10.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, color = if (active) accent else BotColors.TextSecondary, fontFamily = MonoFontFamily)
                }
            }
        }
        HorizontalDivider(color = Color.White.copy(alpha = 0.10f))

        // Tier 4: Tab Body
        when (hubTab) {
            AiHubTab.LOG -> {
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    AiOverlayFilter.entries.forEach { f ->
                        val active = f == filter
                        QuickChip(f.label, if (active) accent else BotColors.TextMuted) { filter = f }
                    }
                }
                if (filtered.isEmpty()) {
                    Box(modifier = Modifier.fillMaxWidth().height(76.dp), contentAlignment = Alignment.Center) {
                        Text("Chưa có suy luận AI trong mục này", fontSize = 11.sp, color = BotColors.TextMuted, fontFamily = MonoFontFamily)
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = maxListHeightDp.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        items(filtered, key = { it.id }) { ev ->
                            val col = aiTagColor(ev)
                            val exp = expandedLogId == ev.id
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.White.copy(alpha = if (exp) 0.10f else 0.05f))
                                    .border(1.dp, col.copy(alpha = if (exp) 0.45f else 0.16f), RoundedCornerShape(10.dp))
                                    .clickable { expandedLogId = if (exp) null else ev.id }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(timeFmt.format(Date(ev.timestampMs)), fontSize = 9.sp, fontFamily = MonoFontFamily, color = BotColors.TextMuted)
                                    Text(ev.tag, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFontFamily, color = col)
                                }
                                Text(ev.message, fontSize = 11.sp, color = BotColors.TextPrimary, fontFamily = MonoFontFamily, maxLines = if (exp) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis, lineHeight = 15.sp)
                                if (exp) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                                        QuickChip("Hỏi AI về log này", BotColors.Cyan) {
                                            prefillChat = "Giải thích log [${ev.tag}]: ${ev.message.take(120)}"
                                            hubTab = AiHubTab.CHAT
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
            AiHubTab.PROPOSALS -> AiApprovalsTabContent(approvals, onApproveCard, onDismissCard)
            AiHubTab.CHAT -> AiQuickChatTabContent(activeScreenName, chatMessages, isChatSending, prefillChat, { prefillChat = "" }, onSendChat)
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
            .padding(horizontal = 9.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 9.sp, fontWeight = FontWeight.SemiBold, color = tint, fontFamily = MonoFontFamily, maxLines = 1)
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
    onOpenControlCenter: () -> Unit = {},
    onHideOverlay: () -> Unit,
    onOpenFullLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val latest = aiLogs.firstOrNull()
    val accent = toneColor(if (breakerTripped) AiThoughtTone.ERROR else thought.tone)

    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut()
        ) {
            AiGlassLogPanel(
                thought = thought, aiLogs = aiLogs, effectiveModeLabel = effectiveModeLabel,
                quotaLabel = quotaLabel, breakerTripped = breakerTripped, activeScreenName = activeScreenName,
                approvals = approvals, chatMessages = chatMessages, isChatSending = isChatSending,
                maxListHeightDp = 210, modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                onSetIntelligenceMode = onSetIntelligenceMode, onScanNewsNow = onScanNewsNow,
                onWatchPositionsNow = onWatchPositionsNow, onResetBreaker = onResetBreaker,
                onApproveCard = onApproveCard, onDismissCard = onDismissCard, onSendChat = onSendChat,
                onOpenControlCenter = { expanded = false; onOpenControlCenter() },
                onCollapse = { expanded = false }, onHideOverlay = onHideOverlay, onOpenFullLogs = onOpenFullLogs
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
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
                fontSize = 11.sp, color = BotColors.TextPrimary, fontFamily = MonoFontFamily,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
            )
            if (unreadCount > 0 && !expanded) {
                Spacer(Modifier.width(6.dp))
                Box(Modifier.clip(RoundedCornerShape(50)).background(accent.copy(alpha = 0.25f)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                    Text(if (unreadCount > 9) "9+" else unreadCount.toString(), fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFontFamily, color = accent)
                }
            }
            Spacer(Modifier.width(4.dp))
            Icon(if (expanded) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowUp, contentDescription = if (expanded) "Thu gọn" else "Mở rộng", tint = BotColors.TextSecondary, modifier = Modifier.size(18.dp))
        }
    }
}

package com.nexo.binance.ui.overlay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Canvas
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.BotDesignTokens
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.*
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

@Composable
fun AiReasoningOverlay(
    mode: AiOverlayMode,
    savedPosX: Float,
    savedPosY: Float,
    thought: AiActiveThought,
    allLogs: List<LogEvent>,
    effectiveModeLabel: String,
    quotaLabel: String = "",
    telemetryPillText: String = "",
    breakerTripped: Boolean = false,
    bubbleFilter: AiBubbleFilter = AiBubbleFilter.TRADES_ALERTS,
    showTelemetryPill: Boolean = true,
    activeScreenName: String = "Dashboard",
    approvals: List<AiPendingApproval> = emptyList(),
    chatMessages: List<AiChatMessage> = emptyList(),
    isChatSending: Boolean = false,
    onSetIntelligenceMode: (BotIntelligenceMode) -> Unit = {},
    onScanNewsNow: () -> Unit = {},
    onWatchPositionsNow: () -> Unit = {},
    onResetBreaker: () -> Unit = {},
    onApproveCard: (String) -> Unit = {},
    onDismissCard: (String) -> Unit = {},
    onSendChat: (String) -> Unit = {},
    onClearChat: () -> Unit = {},
    onOpenControlCenter: () -> Unit = {},
    onSavePosition: (Float, Float) -> Unit,
    onHideOverlay: () -> Unit,
    onOpenFullLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (mode == AiOverlayMode.OFF) return

    val aiLogs = remember(allLogs) { allLogs.filter { it.tag.startsWith("AI") } }
    val panelState = remember { AiOverlayPanelState() }
    var lastSeenId by remember { mutableLongStateOf(aiLogs.firstOrNull()?.id ?: 0L) }
    var unreadCount by remember { mutableIntStateOf(0) }
    var bubbleText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(aiLogs.firstOrNull()?.id, bubbleFilter) {
        val newest = aiLogs.firstOrNull() ?: return@LaunchedEffect
        if (lastSeenId == 0L) {
            lastSeenId = newest.id
            return@LaunchedEffect
        }
        if (newest.id != lastSeenId) {
            lastSeenId = newest.id
            unreadCount = (unreadCount + 1).coerceAtMost(99)
            val show = when (bubbleFilter) {
                AiBubbleFilter.OFF -> false
                AiBubbleFilter.ALL -> true
                AiBubbleFilter.TRADES_ALERTS -> newest.tag in setOf("AI-ENTRY", "AI-WATCH", "AI-GUARD", "AI-NEWS") || newest.level != LogLevel.INFO
            }
            if (show) bubbleText = "[${newest.tag}] ${newest.message}"
        }
    }

    LaunchedEffect(bubbleText) {
        if (bubbleText != null) {
            delay(3_600L)
            bubbleText = null
        }
    }

    when (mode) {
        AiOverlayMode.OFF -> Unit
        AiOverlayMode.COLLAPSIBLE_BAR -> {
            Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                AiCollapsibleBarOverlay(
                    thought = thought, aiLogs = aiLogs, effectiveModeLabel = effectiveModeLabel,
                    unreadCount = unreadCount + approvals.size, quotaLabel = quotaLabel, breakerTripped = breakerTripped,
                    activeScreenName = activeScreenName, approvals = approvals, chatMessages = chatMessages, isChatSending = isChatSending,
                    onRead = { unreadCount = 0; bubbleText = null },
                    onSetIntelligenceMode = onSetIntelligenceMode, onScanNewsNow = onScanNewsNow,
                    onWatchPositionsNow = onWatchPositionsNow, onResetBreaker = onResetBreaker,
                    onApproveCard = onApproveCard, onDismissCard = onDismissCard, onSendChat = onSendChat,
                    onClearChat = onClearChat,
                    onOpenControlCenter = onOpenControlCenter, onHideOverlay = onHideOverlay, onOpenFullLogs = onOpenFullLogs,
                    panelState = panelState
                )
            }
        }
        AiOverlayMode.FLOATING_PET -> {
            FloatingPetCanvas(
                savedPosX = savedPosX, savedPosY = savedPosY, thought = thought, aiLogs = aiLogs,
                effectiveModeLabel = effectiveModeLabel, quotaLabel = quotaLabel,
                telemetryPillText = telemetryPillText, breakerTripped = breakerTripped,
                showTelemetryPill = showTelemetryPill, activeScreenName = activeScreenName,
                approvals = approvals, chatMessages = chatMessages, isChatSending = isChatSending,
                unreadCount = unreadCount + approvals.size, bubbleText = bubbleText,
                onDismissBubble = { bubbleText = null },
                onRead = { unreadCount = 0; bubbleText = null },
                onSetIntelligenceMode = onSetIntelligenceMode, onScanNewsNow = onScanNewsNow,
                onWatchPositionsNow = onWatchPositionsNow, onResetBreaker = onResetBreaker,
                onApproveCard = onApproveCard, onDismissCard = onDismissCard, onSendChat = onSendChat,
                onClearChat = onClearChat,
                onOpenControlCenter = onOpenControlCenter, onSavePosition = onSavePosition,
                onHideOverlay = onHideOverlay, onOpenFullLogs = onOpenFullLogs, panelState = panelState, modifier = modifier
            )
        }
    }
}

@Composable
private fun FloatingPetCanvas(
    savedPosX: Float, savedPosY: Float, thought: AiActiveThought, aiLogs: List<LogEvent>,
    effectiveModeLabel: String, quotaLabel: String, telemetryPillText: String, breakerTripped: Boolean,
    showTelemetryPill: Boolean, activeScreenName: String, approvals: List<AiPendingApproval>,
    chatMessages: List<AiChatMessage>, isChatSending: Boolean, unreadCount: Int, bubbleText: String?,
    onDismissBubble: () -> Unit, onRead: () -> Unit,
    onSetIntelligenceMode: (BotIntelligenceMode) -> Unit, onScanNewsNow: () -> Unit,
    onWatchPositionsNow: () -> Unit, onResetBreaker: () -> Unit,
    onApproveCard: (String) -> Unit, onDismissCard: (String) -> Unit, onSendChat: (String) -> Unit,
    onClearChat: () -> Unit,
    onOpenControlCenter: () -> Unit, onSavePosition: (Float, Float) -> Unit,
    onHideOverlay: () -> Unit, onOpenFullLogs: () -> Unit, panelState: AiOverlayPanelState, modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    var expanded by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }
    var lastTouchMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var idleFaded by remember { mutableStateOf(false) }
    var normX by remember(savedPosX) { mutableFloatStateOf(savedPosX.coerceIn(0f, 1f)) }
    var normY by remember(savedPosY) { mutableFloatStateOf(savedPosY.coerceIn(0f, 1f)) }

    // Auto-Fade to 0.45f after 4.5s without interaction so charts stay unobstructed.
    LaunchedEffect(lastTouchMs, expanded, isDragging, thought.isThinking, bubbleText) {
        if (expanded || isDragging || thought.isThinking || bubbleText != null || approvals.isNotEmpty()) {
            idleFaded = false
        } else {
            delay(4_500L)
            idleFaded = true
        }
    }

    val targetAlpha = if (idleFaded) 0.45f else 1f
    val smoothAlpha by animateFloatAsState(targetAlpha, tween(320), label = "pet_alpha")
    val animX by animateFloatAsState(normX, if (isDragging) tween(0) else spring(0.78f, 420f), label = "pet_x")
    val animY by animateFloatAsState(normY, if (isDragging) tween(0) else spring(0.85f, 420f), label = "pet_y")

    val pulseTransition = rememberInfiniteTransition(label = "pet_pulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 1f, targetValue = if (thought.isThinking) 1.14f else 1f,
        animationSpec = infiniteRepeatable(tween(850, easing = LinearEasing), RepeatMode.Reverse), label = "pet_scale"
    )
    val ringSpin by pulseTransition.animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart), label = "pet_ring_spin"
    )
    val accent = toneColor(if (breakerTripped) AiThoughtTone.ERROR else thought.tone)

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val padPx = with(density) { 10.dp.toPx() }
        val petSizeDp = 52.dp
        val petSizePx = with(density) { petSizeDp.toPx() }
        val maxXPx = (constraints.maxWidth - petSizePx - padPx * 2f).coerceAtLeast(1f)
        val maxYPx = (constraints.maxHeight - petSizePx - padPx * 2f).coerceAtLeast(1f)
        val petXPx = padPx + animX * maxXPx
        val petYPx = padPx + animY * maxYPx
        val dismissCenterX = constraints.maxWidth / 2f
        val dismissCenterY = constraints.maxHeight - with(density) { 54.dp.toPx() }
        val overDismiss = isDragging && hypot(petXPx + petSizePx / 2f - dismissCenterX, petYPx + petSizePx / 2f - dismissCenterY) < with(density) { 68.dp.toPx() }
        val snappedRight = animX >= 0.5f

        // Mini Telemetry Pill next to Pet
        if (!expanded && !isDragging && showTelemetryPill && telemetryPillText.isNotBlank() && bubbleText == null) {
            Box(
                modifier = Modifier
                    .offset {
                        val pillW = with(density) { 132.dp.toPx() }
                        val px = if (snappedRight) (petXPx - pillW - with(density) { 6.dp.toPx() }).coerceAtLeast(padPx)
                        else (petXPx + petSizePx + with(density) { 6.dp.toPx() }).coerceAtMost(constraints.maxWidth - pillW - padPx)
                        IntOffset(px.roundToInt(), (petYPx + with(density) { 13.dp.toPx() }).roundToInt())
                    }
                    .alpha(smoothAlpha)
                    .widthIn(max = 132.dp)
                    .clip(RoundedCornerShape(50))
                    .background(BotColors.SurfaceTerminal.copy(alpha = 0.80f))
                    .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(50))
                    .clickable { lastTouchMs = System.currentTimeMillis(); expanded = true; onRead() }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(telemetryPillText, fontSize = 9.sp, fontFamily = MonoFontFamily, color = BotColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        // Swipeable speech bubble
        AnimatedVisibility(
            visible = !expanded && !isDragging && bubbleText != null,
            enter = fadeIn() + scaleIn(initialScale = 0.88f),
            exit = fadeOut() + scaleOut(targetScale = 0.88f),
            modifier = Modifier.offset {
                val bubbleEstW = with(density) { 216.dp.toPx() }
                val bx = if (snappedRight) (petXPx - bubbleEstW - with(density) { 8.dp.toPx() }).coerceAtLeast(padPx)
                else (petXPx + petSizePx + with(density) { 8.dp.toPx() }).coerceAtMost(constraints.maxWidth - bubbleEstW - padPx)
                IntOffset(bx.roundToInt(), (petYPx + with(density) { 4.dp.toPx() }).roundToInt())
            }
        ) {
            Column(
                modifier = Modifier
                    .widthIn(min = 148.dp, max = 236.dp)
                    .frostedGlassSurface(accent = accent, cornerRadius = 14)
                    .pointerInput(bubbleText) {
                        var totalDx = 0f
                        detectHorizontalDragGestures(onDragEnd = { if (abs(totalDx) > 48f) onDismissBubble(); totalDx = 0f }) { _, dragAmount -> totalDx += dragAmount }
                    }
                    .clickable { lastTouchMs = System.currentTimeMillis(); expanded = true; onRead() }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(bubbleText.orEmpty(), fontSize = 10.sp, color = BotColors.TextPrimary, fontFamily = MonoFontFamily, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    val pending = approvals.firstOrNull()
                    if (pending != null) {
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(8.dp))
                                .background(BotColors.Profit.copy(alpha = 0.22f))
                                .border(1.dp, BotColors.Profit.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                                .clickable { lastTouchMs = System.currentTimeMillis(); onApproveCard(pending.id); onDismissBubble() }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                                .testTag("ai_bubble_approve"),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Duyệt", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = BotColors.Profit)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(8.dp))
                            .background(BotDesignTokens.AiPrimary.copy(alpha = 0.20f))
                            .border(1.dp, BotDesignTokens.AiSecondary.copy(alpha = 0.60f), RoundedCornerShape(8.dp))
                            .clickable { lastTouchMs = System.currentTimeMillis(); expanded = true; onRead() }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                            .testTag("ai_bubble_open_hub"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Mở Hub", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = BotDesignTokens.AiSecondary)
                    }
                }
            }
        }

        // Expanded Control Hub Bottom Sheet (60% / 92%) or Right Side Panel on wide screens
        val isWide = maxWidth > maxHeight || maxWidth >= 600.dp
        val sheetHeightFraction = if (panelState.isFullHeight || isWide) 0.92f else 0.60f
        if (expanded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.42f))
                    .clickable { expanded = false; lastTouchMs = System.currentTimeMillis() }
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn() + scaleIn(initialScale = 0.94f),
            exit = fadeOut() + scaleOut(targetScale = 0.94f),
            modifier = Modifier
                .align(if (isWide) Alignment.BottomEnd else Alignment.BottomCenter)
                .padding(horizontal = if (isWide) 12.dp else 6.dp, vertical = 6.dp)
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
                onCollapse = { expanded = false; lastTouchMs = System.currentTimeMillis() },
                onHideOverlay = { expanded = false; onHideOverlay() },
                onOpenFullLogs = { expanded = false; onOpenFullLogs() },
                panelState = panelState
            )
        }

        // Drag-to-hide bottom target
        AnimatedVisibility(
            visible = isDragging, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 26.dp)
        ) {
            Box(
                modifier = Modifier.size(if (overDismiss) 60.dp else 52.dp).clip(CircleShape)
                    .background(if (overDismiss) BotColors.Loss.copy(alpha = 0.85f) else BotColors.SurfaceElevated.copy(alpha = 0.82f))
                    .border(1.5.dp, if (overDismiss) Color.White else BotColors.Loss.copy(alpha = 0.7f), CircleShape),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Filled.Close, contentDescription = "Thả để ẩn AI Pet", tint = Color.White, modifier = Modifier.size(24.dp)) }
        }

        // Floating Pet orb with breathing Status Ring & Auto-Fade
        if (!expanded) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(petXPx.roundToInt(), petYPx.roundToInt()) }
                    .size(petSizeDp)
                    .alpha(smoothAlpha)
                    .pointerInput(maxXPx, maxYPx) {
                        detectDragGestures(
                            onDragStart = { isDragging = true; lastTouchMs = System.currentTimeMillis() },
                            onDragCancel = { isDragging = false },
                            onDragEnd = {
                                val shouldHide = hypot(padPx + normX * maxXPx + petSizePx / 2f - dismissCenterX, padPx + normY * maxYPx + petSizePx / 2f - dismissCenterY) < with(density) { 68.dp.toPx() }
                                isDragging = false
                                lastTouchMs = System.currentTimeMillis()
                                if (shouldHide) onHideOverlay() else {
                                    val snapped = if (normX >= 0.5f) 1f else 0f
                                    normX = snapped
                                    onSavePosition(snapped, normY)
                                }
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                normX = (normX + dragAmount.x / maxXPx).coerceIn(0f, 1f)
                                normY = (normY + dragAmount.y / maxYPx).coerceIn(0f, 1f)
                            }
                        )
                    }
                    .clickable { lastTouchMs = System.currentTimeMillis(); expanded = true; onRead() }
                    .testTag("ai_pet_fab")
            ) {
                if (thought.isThinking || approvals.isNotEmpty()) {
                    Box(Modifier.fillMaxSize().scale(pulseScale).alpha(0.32f).clip(CircleShape).background(if (thought.isThinking) BotDesignTokens.AiPrimary else accent))
                }
                Box(
                    modifier = Modifier.fillMaxSize().shadow(12.dp, CircleShape, ambientColor = (if (thought.isThinking) BotDesignTokens.AiPrimary else accent).copy(alpha = 0.50f)).clip(CircleShape)
                        .background(Brush.radialGradient(listOf(BotColors.SurfaceElevated.copy(alpha = 0.94f), BotColors.SurfaceTerminal.copy(alpha = 0.86f))))
                        .border(2.dp, if (thought.isThinking) BotDesignTokens.AiPrimary.copy(alpha = 0.25f) else accent.copy(alpha = 0.92f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (thought.isThinking) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { rotationZ = ringSpin }
                        ) {
                            val strokeW = 3.dp.toPx()
                            drawCircle(
                                brush = Brush.sweepGradient(
                                    listOf(
                                        Color.Transparent,
                                        BotDesignTokens.AiSecondary,
                                        BotDesignTokens.AiPrimary,
                                        Color.Transparent
                                    )
                                ),
                                radius = (size.minDimension - strokeW) / 2f,
                                style = Stroke(width = strokeW)
                            )
                        }
                    }
                    Icon(
                        Icons.Filled.AutoAwesome,
                        contentDescription = "AI Pet — chạm để mở Control Hub",
                        tint = if (thought.isThinking) BotDesignTokens.AiSecondary else accent,
                        modifier = Modifier.size(24.dp)
                    )
                }
                if (unreadCount > 0) {
                    Box(
                        modifier = Modifier.align(Alignment.TopEnd).clip(CircleShape)
                            .background(if (approvals.isNotEmpty()) BotColors.Warning else BotColors.Loss)
                            .border(1.dp, BotColors.Background, CircleShape).padding(horizontal = 5.dp, vertical = 1.dp)
                    ) {
                        Text(if (unreadCount > 9) "9+" else unreadCount.toString(), fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }
        }
    }
}

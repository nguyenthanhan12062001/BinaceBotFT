package com.nexo.binance.ui.overlay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.AiActiveThought
import com.nexo.binance.core.model.AiOverlayMode
import com.nexo.binance.core.model.LogEvent
import kotlinx.coroutines.delay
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
    onSavePosition: (Float, Float) -> Unit,
    onHideOverlay: () -> Unit,
    onOpenFullLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (mode == AiOverlayMode.OFF) return

    val aiLogs = remember(allLogs) { allLogs.filter { it.tag.startsWith("AI") } }
    var lastSeenId by remember { mutableLongStateOf(aiLogs.firstOrNull()?.id ?: 0L) }
    var unreadCount by remember { mutableIntStateOf(0) }
    var bubbleText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(aiLogs.firstOrNull()?.id) {
        val newest = aiLogs.firstOrNull() ?: return@LaunchedEffect
        if (lastSeenId == 0L) {
            lastSeenId = newest.id
            return@LaunchedEffect
        }
        if (newest.id != lastSeenId) {
            lastSeenId = newest.id
            unreadCount = (unreadCount + 1).coerceAtMost(99)
            bubbleText = "[${newest.tag}] ${newest.message}"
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
                    thought = thought,
                    aiLogs = aiLogs,
                    effectiveModeLabel = effectiveModeLabel,
                    unreadCount = unreadCount,
                    onRead = { unreadCount = 0; bubbleText = null },
                    onHideOverlay = onHideOverlay,
                    onOpenFullLogs = onOpenFullLogs
                )
            }
        }
        AiOverlayMode.FLOATING_PET -> {
            FloatingPetCanvas(
                savedPosX = savedPosX,
                savedPosY = savedPosY,
                thought = thought,
                aiLogs = aiLogs,
                effectiveModeLabel = effectiveModeLabel,
                unreadCount = unreadCount,
                bubbleText = bubbleText,
                onRead = { unreadCount = 0; bubbleText = null },
                onSavePosition = onSavePosition,
                onHideOverlay = onHideOverlay,
                onOpenFullLogs = onOpenFullLogs,
                modifier = modifier
            )
        }
    }
}

@Composable
private fun FloatingPetCanvas(
    savedPosX: Float,
    savedPosY: Float,
    thought: AiActiveThought,
    aiLogs: List<LogEvent>,
    effectiveModeLabel: String,
    unreadCount: Int,
    bubbleText: String?,
    onRead: () -> Unit,
    onSavePosition: (Float, Float) -> Unit,
    onHideOverlay: () -> Unit,
    onOpenFullLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    var expanded by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }
    var normX by remember(savedPosX) { mutableFloatStateOf(savedPosX.coerceIn(0f, 1f)) }
    var normY by remember(savedPosY) { mutableFloatStateOf(savedPosY.coerceIn(0f, 1f)) }

    val animX by animateFloatAsState(
        targetValue = normX,
        animationSpec = if (isDragging) tween(0) else spring(dampingRatio = 0.78f, stiffness = 420f),
        label = "pet_x"
    )
    val animY by animateFloatAsState(
        targetValue = normY,
        animationSpec = if (isDragging) tween(0) else spring(dampingRatio = 0.85f, stiffness = 420f),
        label = "pet_y"
    )

    val pulseTransition = rememberInfiniteTransition(label = "pet_pulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (thought.isThinking) 1.12f else 1f,
        animationSpec = infiniteRepeatable(tween(850, easing = LinearEasing), RepeatMode.Reverse),
        label = "pet_scale"
    )
    val accent = toneColor(thought.tone)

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
        val petCenterX = petXPx + petSizePx / 2f
        val petCenterY = petYPx + petSizePx / 2f
        val overDismiss = isDragging && hypot(petCenterX - dismissCenterX, petCenterY - dismissCenterY) < with(density) { 68.dp.toPx() }

        // Speech bubble pops next to the collapsed pet for ~3.6s on new AI events.
        val snappedRight = animX >= 0.5f
        val showBubble = !expanded && !isDragging && bubbleText != null
        AnimatedVisibility(
            visible = showBubble,
            enter = fadeIn() + scaleIn(initialScale = 0.88f),
            exit = fadeOut() + scaleOut(targetScale = 0.88f),
            modifier = Modifier
                .offset {
                    val bubbleEstW = with(density) { 216.dp.toPx() }
                    val bx = if (snappedRight) (petXPx - bubbleEstW - with(density) { 8.dp.toPx() }).coerceAtLeast(padPx)
                    else (petXPx + petSizePx + with(density) { 8.dp.toPx() }).coerceAtMost(constraints.maxWidth - bubbleEstW - padPx)
                    IntOffset(bx.roundToInt(), (petYPx + with(density) { 4.dp.toPx() }).roundToInt())
                }
        ) {
            Row(
                modifier = Modifier
                    .widthIn(min = 120.dp, max = 216.dp)
                    .frostedGlassSurface(accent = accent, cornerRadius = 14)
                    .clickable {
                        expanded = true
                        onRead()
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = bubbleText.orEmpty(),
                    fontSize = 10.sp,
                    color = BotColors.TextPrimary,
                    fontFamily = MonoFontFamily,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 14.sp
                )
            }
        }

        // Expanded frosted-glass floating log panel anchored inside screen bounds.
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn() + scaleIn(initialScale = 0.92f),
            exit = fadeOut() + scaleOut(targetScale = 0.92f),
            modifier = Modifier
                .align(if (normY > 0.5f) Alignment.BottomCenter else Alignment.TopCenter)
                .padding(horizontal = 12.dp, vertical = 14.dp)
        ) {
            AiGlassLogPanel(
                thought = thought,
                aiLogs = aiLogs,
                effectiveModeLabel = effectiveModeLabel,
                maxListHeightDp = 240,
                modifier = Modifier.widthIn(max = 360.dp),
                onCollapse = { expanded = false },
                onHideOverlay = {
                    expanded = false
                    onHideOverlay()
                },
                onOpenFullLogs = {
                    expanded = false
                    onOpenFullLogs()
                }
            )
        }

        // Messenger-style drag-to-hide target at bottom center.
        AnimatedVisibility(
            visible = isDragging,
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 26.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(if (overDismiss) 60.dp else 52.dp)
                    .clip(CircleShape)
                    .background(if (overDismiss) BotColors.Loss.copy(alpha = 0.85f) else BotColors.SurfaceElevated.copy(alpha = 0.82f))
                    .border(1.5.dp, if (overDismiss) Color.White else BotColors.Loss.copy(alpha = 0.7f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.Close, contentDescription = "Thả để ẩn AI Pet", tint = Color.White, modifier = Modifier.size(24.dp))
            }
        }

        // Floating draggable AI Pet orb (52dp meets >=48dp touch target).
        if (!expanded) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(petXPx.roundToInt(), petYPx.roundToInt()) }
                    .size(petSizeDp)
                    .pointerInput(maxXPx, maxYPx) {
                        detectDragGestures(
                            onDragStart = { isDragging = true },
                            onDragCancel = { isDragging = false },
                            onDragEnd = {
                                val endCenterX = padPx + normX * maxXPx + petSizePx / 2f
                                val endCenterY = padPx + normY * maxYPx + petSizePx / 2f
                                val shouldHide = hypot(endCenterX - dismissCenterX, endCenterY - dismissCenterY) < with(density) { 68.dp.toPx() }
                                isDragging = false
                                if (shouldHide) {
                                    onHideOverlay()
                                } else {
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
                    .clickable {
                        expanded = true
                        onRead()
                    }
                    .testTag("ai_pet_fab")
            ) {
                if (thought.isThinking) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .scale(pulseScale)
                            .alpha(0.35f)
                            .clip(CircleShape)
                            .background(accent)
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .shadow(12.dp, CircleShape, ambientColor = accent.copy(alpha = 0.4f))
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                listOf(
                                    BotColors.SurfaceElevated.copy(alpha = 0.90f),
                                    BotColors.SurfaceTerminal.copy(alpha = 0.80f)
                                )
                            )
                        )
                        .border(2.dp, accent.copy(alpha = 0.9f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = "AI Pet — chạm để xem suy luận AI",
                        tint = accent,
                        modifier = Modifier.size(24.dp)
                    )
                }
                if (unreadCount > 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .clip(CircleShape)
                            .background(BotColors.Loss)
                            .border(1.dp, BotColors.Background, CircleShape)
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    ) {
                        Text(
                            text = if (unreadCount > 9) "9+" else unreadCount.toString(),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                } else {
                    Spacer(Modifier.width(0.dp))
                }
            }
        }
    }
}

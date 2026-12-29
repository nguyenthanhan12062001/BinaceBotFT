package com.nexo.binance.ui.overlay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.AiActiveThought
import com.nexo.binance.core.model.AiThoughtTone
import com.nexo.binance.core.model.LogEvent
import com.nexo.binance.core.model.LogLevel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal enum class AiOverlayFilter(val label: String) {
    ALL("Tất cả"),
    TRADES("Lệnh"),
    LEARNING("Học"),
    SYSTEM("Hệ thống");

    fun matches(ev: LogEvent): Boolean = when (this) {
        ALL -> ev.tag.startsWith("AI")
        TRADES -> ev.tag == "AI-ENTRY" || ev.tag == "AI-WATCH"
        LEARNING -> ev.tag == "AI-WIN" || ev.tag == "AI-MEM" || ev.tag == "AI-COACH" || ev.tag == "AI-TUNE"
        SYSTEM -> ev.tag == "AI-NEWS" || ev.tag == "AI-GUARD" || ev.tag == "AI-SHADOW" || ev.tag == "AI"
    }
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

internal fun Modifier.frostedGlassSurface(
    accent: Color,
    cornerRadius: Int = 18
): Modifier {
    val shape = RoundedCornerShape(cornerRadius.dp)
    return this
        .shadow(14.dp, shape, ambientColor = accent.copy(alpha = 0.25f), spotColor = Color.Black.copy(alpha = 0.55f))
        .clip(shape)
        .background(
            Brush.verticalGradient(
                listOf(
                    BotColors.SurfaceElevated.copy(alpha = 0.80f),
                    BotColors.SurfaceTerminal.copy(alpha = 0.72f)
                )
            )
        )
        .border(
            width = 1.dp,
            brush = Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = 0.24f),
                    accent.copy(alpha = 0.30f),
                    Color.White.copy(alpha = 0.08f)
                )
            ),
            shape = shape
        )
}

@Composable
internal fun AiGlassLogPanel(
    thought: AiActiveThought,
    aiLogs: List<LogEvent>,
    effectiveModeLabel: String,
    modifier: Modifier = Modifier,
    maxListHeightDp: Int = 210,
    onCollapse: () -> Unit,
    onHideOverlay: () -> Unit,
    onOpenFullLogs: () -> Unit
) {
    var filter by remember { mutableStateOf(AiOverlayFilter.ALL) }
    var expandedLogId by remember { mutableStateOf<Long?>(null) }
    val filtered = remember(aiLogs, filter) { aiLogs.filter { filter.matches(it) }.take(40) }
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val accent = toneColor(thought.tone)

    Column(
        modifier = modifier
            .frostedGlassSurface(accent = accent, cornerRadius = 18)
            .padding(top = 8.dp, bottom = 10.dp, start = 12.dp, end = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.20f))
                    .border(1.dp, accent.copy(alpha = 0.65f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.AutoAwesome, contentDescription = "AI Pet", tint = accent, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = effectiveModeLabel.ifBlank { "AI Pet" },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                    fontFamily = MonoFontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = thought.labelVi,
                    fontSize = 11.sp,
                    color = BotColors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onOpenFullLogs,
                modifier = Modifier.testTag("ai_overlay_open_logs")
            ) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Mở màn Logs", tint = BotColors.TextSecondary, modifier = Modifier.size(18.dp))
            }
            IconButton(
                onClick = onHideOverlay,
                modifier = Modifier.testTag("ai_overlay_hide")
            ) {
                Icon(Icons.Filled.VisibilityOff, contentDescription = "Ẩn log nổi AI", tint = BotColors.TextMuted, modifier = Modifier.size(18.dp))
            }
            IconButton(
                onClick = onCollapse,
                modifier = Modifier.testTag("ai_overlay_collapse")
            ) {
                Icon(Icons.Filled.Close, contentDescription = "Thu gọn", tint = BotColors.TextPrimary, modifier = Modifier.size(18.dp))
            }
        }

        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AiOverlayFilter.entries.forEach { tab ->
                val active = tab == filter
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(50))
                        .background(if (active) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f))
                        .border(
                            1.dp,
                            if (active) accent.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.14f),
                            RoundedCornerShape(50)
                        )
                        .clickable { filter = tab }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = tab.label,
                        fontSize = 10.sp,
                        fontFamily = MonoFontFamily,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) accent else BotColors.TextSecondary
                    )
                }
            }
        }

        Spacer(Modifier.height(4.dp))
        HorizontalDivider(color = Color.White.copy(alpha = 0.10f))
        Spacer(Modifier.height(6.dp))

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(84.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Chưa có suy luận AI trong mục này",
                    fontSize = 11.sp,
                    color = BotColors.TextMuted,
                    fontFamily = MonoFontFamily
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxListHeightDp.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(filtered, key = { it.id }) { ev ->
                    val col = aiTagColor(ev)
                    val expanded = expandedLogId == ev.id
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = if (expanded) 0.10f else 0.05f))
                            .border(1.dp, col.copy(alpha = if (expanded) 0.45f else 0.16f), RoundedCornerShape(10.dp))
                            .clickable { expandedLogId = if (expanded) null else ev.id }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = timeFmt.format(Date(ev.timestampMs)),
                                fontSize = 9.sp,
                                fontFamily = MonoFontFamily,
                                color = BotColors.TextMuted
                            )
                            Text(
                                text = ev.tag,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = MonoFontFamily,
                                color = col
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = ev.message,
                            fontSize = 11.sp,
                            color = BotColors.TextPrimary,
                            fontFamily = MonoFontFamily,
                            maxLines = if (expanded) Int.MAX_VALUE else 2,
                            overflow = TextOverflow.Ellipsis,
                            lineHeight = 15.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun AiCollapsibleBarOverlay(
    thought: AiActiveThought,
    aiLogs: List<LogEvent>,
    effectiveModeLabel: String,
    unreadCount: Int,
    onRead: () -> Unit,
    onHideOverlay: () -> Unit,
    onOpenFullLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val latest = aiLogs.firstOrNull()
    val accent = toneColor(thought.tone)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut()
        ) {
            AiGlassLogPanel(
                thought = thought,
                aiLogs = aiLogs,
                effectiveModeLabel = effectiveModeLabel,
                maxListHeightDp = 210,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                onCollapse = { expanded = false },
                onHideOverlay = onHideOverlay,
                onOpenFullLogs = onOpenFullLogs
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .frostedGlassSurface(accent = accent, cornerRadius = 14)
                .clickable {
                    expanded = !expanded
                    if (expanded) onRead()
                }
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .testTag("ai_bar_toggle"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(accent)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (thought.isThinking) thought.labelVi else (latest?.let { "[${it.tag}] ${it.message}" } ?: thought.labelVi),
                fontSize = 11.sp,
                color = BotColors.TextPrimary,
                fontFamily = MonoFontFamily,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (unreadCount > 0 && !expanded) {
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(accent.copy(alpha = 0.25f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (unreadCount > 9) "9+" else unreadCount.toString(),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = MonoFontFamily,
                        color = accent
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = if (expanded) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowUp,
                contentDescription = if (expanded) "Thu gọn" else "Mở rộng",
                tint = BotColors.TextSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

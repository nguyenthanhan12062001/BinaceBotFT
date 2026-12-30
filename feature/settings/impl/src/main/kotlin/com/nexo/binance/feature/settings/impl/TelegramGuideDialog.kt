package com.nexo.binance.feature.settings.impl

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.BotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily

private data class TgCommandEntry(
    val command: String,
    val descVi: String,
    val descEn: String
)

private val TELEGRAM_COMMANDS = listOf(
    TgCommandEntry("/start", "Kích hoạt bot & hiện hướng dẫn lệnh", "Activate bot & show command guide"),
    TgCommandEntry("/help", "Xem lại toàn bộ hướng dẫn lệnh trên chat", "Show the full command guide in chat"),
    TgCommandEntry("/status", "Trạng thái bot, Equity, vị thế & lệnh gần nhất", "Bot status, equity, open slots & recent trades"),
    TgCommandEntry("/positions", "Danh sách vị thế mở kèm nút BE / 50% / Đóng", "Open positions with BE / 50% / Close buttons"),
    TgCommandEntry("/pnl", "Thống kê PnL hôm nay, 7 ngày & theo chiến lược", "PnL stats for today, 7 days & by strategy"),
    TgCommandEntry("/skip", "Top lý do bộ lọc bỏ qua kèo gần đây", "Top recent filter skip reasons"),
    TgCommandEntry("/preset <tên>", "Đổi nhanh preset cấu hình (xem danh sách dưới)", "Switch scenario preset (see aliases below)"),
    TgCommandEntry("/pause", "Tạm dừng mở lệnh mới (giữ nguyên SL/TP)", "Pause new entries (keep SL/TP active)"),
    TgCommandEntry("/resume", "Mở lại tín hiệu vào lệnh mới", "Resume new trade entries"),
    TgCommandEntry("/closeall", "Đóng khẩn cấp toàn bộ vị thế đang mở", "Emergency close all open positions")
)

private val TELEGRAM_PRESET_ALIASES = listOf(
    "smart_scalp_5m",
    "smart_overnight",
    "growth_runner",
    "conservative",
    "small_capital",
    "anti_crowd",
    "smart_money",
    "btc_beta"
)

@Composable
internal fun TelegramGuideDialog(
    s: BotStrings,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Kết nối, 1 = Lệnh Chat

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .heightIn(max = 640.dp)
                .testTag("telegram_guide_dialog"),
            shape = RoundedCornerShape(20.dp),
            color = BotColors.SurfaceTerminal,
            border = BorderStroke(1.dp, BotColors.BorderStrong)
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(BotColors.AccentSoft)
                                .border(1.dp, BotColors.Accent.copy(alpha = 0.6f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = null,
                                tint = BotColors.Accent,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Column {
                            Text(
                                text = if (s.isVi) "Hướng dẫn Telegram" else "Telegram Guide",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = BotColors.TextPrimary
                            )
                            Text(
                                text = if (s.isVi) "Kết nối bot & điều khiển trực tiếp qua chat" else "Connect bot & control directly via chat",
                                fontSize = 11.sp,
                                color = BotColors.TextMuted
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("telegram_guide_close_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = if (s.isVi) "Đóng hướng dẫn" else "Close guide",
                            tint = BotColors.TextSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                // Tab switcher (48.dp touch targets)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(BotColors.Background)
                        .border(1.dp, BotColors.Border, RoundedCornerShape(12.dp))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    GuideTabButton(
                        label = if (s.isVi) "1. Kết nối Bot" else "1. Connect Bot",
                        selected = selectedTab == 0,
                        modifier = Modifier.weight(1f).testTag("telegram_guide_tab_setup"),
                        onClick = { selectedTab = 0 }
                    )
                    GuideTabButton(
                        label = if (s.isVi) "2. Lệnh trên Chat" else "2. Chat Commands",
                        selected = selectedTab == 1,
                        modifier = Modifier.weight(1f).testTag("telegram_guide_tab_commands"),
                        onClick = { selectedTab = 1 }
                    )
                }

                Spacer(Modifier.height(12.dp))

                // Scrollable content
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (selectedTab == 0) {
                        TelegramSetupStepsContent(s, context)
                    } else {
                        TelegramCommandsContent(s, context)
                    }
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = BotColors.Border)
                Spacer(Modifier.height(10.dp))

                // Footer actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (selectedTab == 1) {
                        OutlinedButton(
                            onClick = {
                                val text = TELEGRAM_COMMANDS.joinToString("\n") {
                                    "${it.command} — ${if (s.isVi) it.descVi else it.descEn}"
                                }
                                copyToClipboard(context, "BotFT Telegram Commands", text, s.isVi)
                            },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("telegram_guide_copy_all_btn"),
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, BotColors.Cyan.copy(alpha = 0.7f))
                        ) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = null, tint = BotColors.Cyan, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (s.isVi) "Chép danh sách" else "Copy list",
                                fontSize = 12.sp,
                                color = BotColors.Cyan,
                                maxLines = 1
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = { selectedTab = 1 },
                            modifier = Modifier.weight(1f).height(48.dp).testTag("telegram_guide_next_btn"),
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, BotColors.Accent.copy(alpha = 0.7f))
                        ) {
                            Icon(Icons.Filled.Terminal, contentDescription = null, tint = BotColors.Accent, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (s.isVi) "Xem lệnh chat" else "View commands",
                                fontSize = 12.sp,
                                color = BotColors.Accent,
                                maxLines = 1
                            )
                        }
                    }
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f).height(48.dp).testTag("telegram_guide_done_btn"),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BotColors.Profit)
                    ) {
                        Text(
                            text = if (s.isVi) "Đã hiểu" else "Got it",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = BotColors.Background
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideTabButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) BotColors.AccentSoft else BotColors.Background)
            .border(1.dp, if (selected) BotColors.Accent else BotColors.Border.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) BotColors.Accent else BotColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun TelegramSetupStepsContent(s: BotStrings, context: Context) {
    SetupStepCard(
        step = "1",
        title = if (s.isVi) "Tạo Bot Token qua @BotFather" else "Create Bot Token via @BotFather",
        body = if (s.isVi) {
            "Mở Telegram, tìm @BotFather → gửi /newbot → đặt tên hiển thị và username kết thúc bằng 'bot'. Sao chép mã HTTP API Token (dạng 123456789:AAH...)."
        } else {
            "Open Telegram, search @BotFather → send /newbot → choose a name and a username ending in 'bot'. Copy the HTTP API Token (format: 123456789:AAH...)."
        },
        copyLabel = "@BotFather",
        onCopy = { copyToClipboard(context, "BotFather", "@BotFather", s.isVi) }
    )
    SetupStepCard(
        step = "2",
        title = if (s.isVi) "Mở bot vừa tạo & bấm Start" else "Open your new bot & tap Start",
        body = if (s.isVi) {
            "Tìm username bot vừa tạo rồi bấm Start (hoặc gửi tin /start). Bước này bắt buộc để Telegram cho phép bot nhắn tin và nhận lệnh từ bạn."
        } else {
            "Open your new bot chat and tap Start (or send /start). Telegram requires this before a bot can message you or receive commands."
        }
    )
    SetupStepCard(
        step = "3",
        title = if (s.isVi) "Lấy Chat ID cá nhân hoặc nhóm" else "Get your personal or group Chat ID",
        body = if (s.isVi) {
            "Tìm @userinfobot (hoặc @RawDataBot) và bấm Start để lấy dãy số ID. Với nhóm, thêm bot vào nhóm và dùng ID âm (ví dụ -1001234567890)."
        } else {
            "Open @userinfobot (or @RawDataBot) and tap Start to read your numeric ID. For groups, add the bot to the group and use its negative ID (e.g. -1001234567890)."
        },
        copyLabel = "@userinfobot",
        onCopy = { copyToClipboard(context, "userinfobot", "@userinfobot", s.isVi) }
    )
    SetupStepCard(
        step = "4",
        title = if (s.isVi) "Lưu khóa & Kiểm tra kết nối" else "Save credentials & Test connection",
        body = if (s.isVi) {
            "Dán Bot Token và Chat ID vào 2 ô cài đặt → bấm 'Lưu khóa' → bấm 'Test TG'. Nếu thành công, bot sẽ gửi tin chào HTML và tự đăng ký menu lệnh '/'."
        } else {
            "Paste Bot Token and Chat ID into Settings → tap 'Save Keys' → tap 'Test TG'. On success, the bot sends an HTML welcome message and registers the '/' command menu."
        }
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(BotColors.ProfitSoft.copy(alpha = 0.65f))
            .border(1.dp, BotColors.Profit.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(Icons.Filled.Security, contentDescription = null, tint = BotColors.Profit, modifier = Modifier.size(18.dp))
        Text(
            text = if (s.isVi) {
                "Token được mã hóa cục bộ bằng Android Keystore. Bot chỉ phản hồi đúng Chat ID đã cấu hình để tránh người lạ điều khiển."
            } else {
                "Tokens are encrypted locally with Android Keystore. The bot only accepts commands from your configured Chat ID."
            },
            fontSize = 11.sp,
            color = BotColors.TextPrimary
        )
    }
}

@Composable
private fun SetupStepCard(
    step: String,
    title: String,
    body: String,
    copyLabel: String? = null,
    onCopy: (() -> Unit)? = null
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(BotColors.Background)
            .border(1.dp, BotColors.Border, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(BotColors.Accent),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = step,
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = BotColors.Background
                    )
                }
                Text(
                    text = title,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = BotColors.TextPrimary
                )
            }
            if (copyLabel != null && onCopy != null) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(999.dp))
                        .background(BotColors.AccentSoft)
                        .border(1.dp, BotColors.Accent.copy(alpha = 0.5f), RoundedCornerShape(999.dp))
                        .clickable(onClick = onCopy)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = copyLabel,
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = BotColors.Accent
                    )
                }
            }
        }
        Text(
            text = body,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = BotColors.TextSecondary
        )
    }
}

@Composable
private fun TelegramCommandsContent(s: BotStrings, context: Context) {
    Text(
        text = if (s.isVi) "Chạm vào biểu tượng sao chép để lấy nhanh lệnh gửi vào chat bot:" else "Tap copy to grab any command for your bot chat:",
        fontSize = 11.sp,
        color = BotColors.TextMuted
    )

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TELEGRAM_COMMANDS.forEach { entry ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(BotColors.Background)
                    .border(1.dp, BotColors.Border, RoundedCornerShape(10.dp))
                    .padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = entry.command,
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = BotColors.Cyan
                    )
                    Text(
                        text = if (s.isVi) entry.descVi else entry.descEn,
                        fontSize = 11.sp,
                        color = BotColors.TextSecondary
                    )
                }
                IconButton(
                    onClick = { copyToClipboard(context, entry.command, entry.command, s.isVi) }
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = if (s.isVi) "Sao chép ${entry.command}" else "Copy ${entry.command}",
                        tint = BotColors.TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }

    Spacer(Modifier.height(4.dp))
    Text(
        text = if (s.isVi) "Tên preset dùng với /preset (chạm để sao chép):" else "Preset aliases for /preset (tap to copy):",
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = BotColors.TextPrimary
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        TELEGRAM_PRESET_ALIASES.forEach { alias ->
            val cmd = "/preset $alias"
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(999.dp))
                    .background(BotColors.AccentSoft)
                    .border(1.dp, BotColors.Accent.copy(alpha = 0.5f), RoundedCornerShape(999.dp))
                    .clickable { copyToClipboard(context, cmd, cmd, s.isVi) }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Text(
                    text = alias,
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = BotColors.Accent
                )
            }
        }
    }

    Spacer(Modifier.height(4.dp))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(BotColors.Background)
            .border(1.dp, BotColors.Border, RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = if (s.isVi) "Nút bấm tương tác ngay dưới thẻ lệnh:" else "Interactive buttons under alert cards:",
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = BotColors.TextPrimary
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusPill(if (s.isVi) "🛡 Dời BE" else "🛡 Move BE", BotColors.Profit)
            StatusPill(if (s.isVi) "✂️ Chốt 50%" else "✂️ Close 50%", BotColors.Warning)
            StatusPill(if (s.isVi) "🚨 Đóng lệnh" else "🚨 Close", BotColors.Loss)
            StatusPill(if (s.isVi) "✅ Áp dụng Tuner" else "✅ Apply Tuner", BotColors.Cyan)
            StatusPill(if (s.isVi) "🛠 1-Tap Fix" else "🛠 1-Tap Fix", BotColors.Accent)
        }
        Text(
            text = if (s.isVi) {
                "Báo cáo định kỳ êm (Silent Digest) gửi mỗi 2 giờ khi có vị thế mở hoặc 4 giờ khi bot đang chờ kèo."
            } else {
                "Silent Digest sends every 2h while positions are open, or every 4h when idle."
            },
            fontSize = 10.sp,
            color = BotColors.TextMuted
        )
    }
}

private fun copyToClipboard(context: Context, label: String, text: String, isVi: Boolean) {
    val cm = context.getSystemService(ClipboardManager::class.java)
    cm?.setPrimaryClip(ClipData.newPlainText(label, text))
    val msg = if (isVi) "Đã sao chép: $label" else "Copied: $label"
    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
}

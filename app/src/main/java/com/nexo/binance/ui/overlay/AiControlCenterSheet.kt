package com.nexo.binance.ui.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.designsystem.components.ElevatedQuantCard
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.BotDesignTokens
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.*
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.CircleShape
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiControlCenterSheet(
    runtime: BotRuntimeManager,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val cfg by runtime.configState.collectAsState()
    val ovPrefs by runtime.control.overlayPrefs.collectAsState()
    val scorecard by runtime.control.scorecard.snapshot.collectAsState()
    val rules by runtime.control.customRules.collectAsState()
    val memories by runtime.aiMemoriesFlow.collectAsState(initial = emptyList())
    val health by runtime.ai.learningHealth.collectAsState()
    val allLogs by runtime.logsFlow.collectAsState(initial = emptyList())
    val aiTimeline = remember(allLogs) {
        allLogs.filter { it.tag.startsWith("AI") }.take(60)
    }
    val snap by runtime.snapshot.collectAsState()

    var section by remember { mutableIntStateOf(0) }
    var newRuleText by remember { mutableStateOf("") }
    var fallbackKeyText by remember { mutableStateOf("") }
    var fallbackSavedNote by remember { mutableStateOf(if (runtime.control.hasFallbackApiKey()) "Đã lưu key trong Keystore" else "") }
    var consolidateStatus by remember { mutableStateOf("") }

    LaunchedEffect(section) {
        if (section == 4) runtime.ai.refreshLearningHealth()
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = BotColors.Surface,
        contentColor = BotColors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("AI Control Center", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = BotColors.TextPrimary)
                    Text("${snap.aiEffectiveModeLabel} • ${snap.aiDailyQuotaText.ifBlank { "Quota sẵn sàng" }}", fontSize = 11.sp, color = BotColors.Cyan, fontFamily = MonoFontFamily)
                }
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("ai_center_close")) {
                    Icon(Icons.Filled.Close, contentDescription = "Đóng AI Control Center", tint = BotColors.TextPrimary)
                }
            }

            val tabs = listOf("Vòng & LLM", "Timeline", "Scorecard", "Luật & Skill", "Bộ nhớ", "Quant Tools")
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                tabs.forEachIndexed { idx, label ->
                    FilterChip(
                        selected = section == idx,
                        onClick = { section = idx },
                        label = { Text(label, fontSize = 11.sp) },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("ai_center_tab_$idx")
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 20.dp)
            ) {
                when (section) {
                    0 -> item {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            SectionCard("5 Vòng AI Tự Động", BotColors.Cyan) {
                                LoopSwitchRow("Auto News Gate (4h)", cfg.aiAutoNewsGateEnabled) { v -> scope.launch { runtime.prefs.saveConfig(cfg.copy(aiAutoNewsGateEnabled = v)) } }
                                LoopSwitchRow("Pre-Entry Filter", cfg.aiPreEntryFilterEnabled) { v -> scope.launch { runtime.prefs.saveConfig(cfg.copy(aiPreEntryFilterEnabled = v)) } }
                                LoopSwitchRow("Position Watcher (10m)", cfg.aiPositionWatcherEnabled) { v -> scope.launch { runtime.prefs.saveConfig(cfg.copy(aiPositionWatcherEnabled = v)) } }
                                LoopSwitchRow("Regime Auto-Tuner (60m)", cfg.aiAutoTunerEnabled) { v -> scope.launch { runtime.prefs.saveConfig(cfg.copy(aiAutoTunerEnabled = v)) } }
                                LoopSwitchRow("Post-Trade Coach", cfg.aiPostTradeCoachEnabled) { v -> scope.launch { runtime.prefs.saveConfig(cfg.copy(aiPostTradeCoachEnabled = v)) } }
                            }
                            SectionCard("Chế độ & Persona", BotColors.Accent) {
                                LoopSwitchRow("Co-Pilot (AI gợi ý – Người duyệt)", ovPrefs.coPilotMode) { v -> runtime.control.updateOverlayPrefs { it.copy(coPilotMode = v) } }
                                LoopSwitchRow("Async AI Bias Cache (<15m)", ovPrefs.asyncBiasEnabled) { v -> runtime.control.updateOverlayPrefs { it.copy(asyncBiasEnabled = v) } }
                                LoopSwitchRow("Hiện Mini Telemetry Pill", ovPrefs.showTelemetryPill) { v -> runtime.control.updateOverlayPrefs { it.copy(showTelemetryPill = v) } }
                                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    AiPersona.entries.forEach { p ->
                                        FilterChip(selected = ovPrefs.persona == p, onClick = { runtime.control.updateOverlayPrefs { it.copy(persona = p) } }, label = { Text(p.labelVi, fontSize = 10.sp) })
                                    }
                                }
                                Text("Lọc bong bóng Pet:", fontSize = 10.sp, color = BotColors.TextSecondary)
                                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    AiBubbleFilter.entries.forEach { f ->
                                        FilterChip(selected = ovPrefs.bubbleFilter == f, onClick = { runtime.control.updateOverlayPrefs { it.copy(bubbleFilter = f) } }, label = { Text(f.labelVi, fontSize = 10.sp) })
                                    }
                                }
                            }
                            SectionCard("Multi-LLM Fallback & Smart Exec", BotColors.Warning) {
                                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    AiFallbackProvider.entries.forEach { pr ->
                                        FilterChip(selected = ovPrefs.fallbackProvider == pr, onClick = { runtime.control.updateOverlayPrefs { it.copy(fallbackProvider = pr, fallbackModel = pr.defaultModel) } }, label = { Text(pr.label, fontSize = 10.sp) })
                                    }
                                }
                                if (ovPrefs.fallbackProvider != AiFallbackProvider.NONE) {
                                    OutlinedTextField(
                                        value = fallbackKeyText,
                                        onValueChange = { fallbackKeyText = it },
                                        visualTransformation = PasswordVisualTransformation(),
                                        label = { Text("${ovPrefs.fallbackProvider.label} API Key (Keystore)", fontSize = 10.sp) },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Button(onClick = { runtime.control.setFallbackApiKey(fallbackKeyText); fallbackKeyText = ""; fallbackSavedNote = "Đã lưu an toàn trong Keystore" }, modifier = Modifier.minimumInteractiveComponentSize()) {
                                        Text("Lưu Fallback Key", fontSize = 11.sp)
                                    }
                                    if (fallbackSavedNote.isNotBlank()) Text(fallbackSavedNote, fontSize = 10.sp, color = BotColors.Profit)
                                }
                                HorizontalDivider(color = BotColors.Border)
                                LoopSwitchRow("Chasing Limit (bám sổ lệnh)", ovPrefs.chasingLimitEnabled) { v -> runtime.control.updateOverlayPrefs { it.copy(chasingLimitEnabled = v) } }
                                LoopSwitchRow("Equity Curve Trading", ovPrefs.equityCurveTradingEnabled) { v -> runtime.control.updateOverlayPrefs { it.copy(equityCurveTradingEnabled = v) } }
                                LoopSwitchRow("Real Correlation Matrix", ovPrefs.realCorrelationEnabled) { v -> runtime.control.updateOverlayPrefs { it.copy(realCorrelationEnabled = v) } }
                                LoopSwitchRow("Liquidation Distance Guard", ovPrefs.liqGuardEnabled) { v -> runtime.control.updateOverlayPrefs { it.copy(liqGuardEnabled = v) } }
                                LoopSwitchRow("Multi-Target Scaled Exit", ovPrefs.scaledExitEnabled) { v -> runtime.control.updateOverlayPrefs { it.copy(scaledExitEnabled = v) } }
                            }
                        }
                    }

                    1 -> {
                        item {
                            ElevatedQuantCard(
                                borderColor = BotDesignTokens.AiPrimary.copy(alpha = 0.45f),
                                glowColor = BotDesignTokens.AiPrimary.copy(alpha = 0.35f)
                            ) {
                                Text("Nhật ký quyết định AI (Decision Timeline)", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = BotColors.TextPrimary)
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "Hiển thị ${aiTimeline.size} sự kiện AI gần nhất: Pre-Entry, Watcher, Auto-Tuner, News & Coach.",
                                    fontSize = 11.sp,
                                    color = BotColors.TextSecondary
                                )
                            }
                        }
                        if (aiTimeline.isEmpty()) {
                            item {
                                Text(
                                    "Chưa có quyết định AI nào được ghi nhận.",
                                    fontSize = 12.sp,
                                    color = BotColors.TextMuted,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        } else {
                            items(aiTimeline.size, key = { idx -> "${aiTimeline[idx].id}_$idx" }) { idx ->
                                AiTimelineRow(
                                    event = aiTimeline[idx],
                                    isLast = idx == aiTimeline.lastIndex
                                )
                            }
                        }
                    }

                    2 -> item {
                        SectionCard("AI Scorecard: BOT AI vs PURE BOT", if (scorecard.overBlockingWarning) BotColors.Loss else BotColors.Profit) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.05f)).padding(10.dp)) {
                                    Text("Kèo đã chặn", fontSize = 10.sp, color = BotColors.TextSecondary)
                                    Text("${scorecard.blockedCount}", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = BotColors.Cyan, fontFamily = MonoFontFamily)
                                    Text("Đang chờ: ${scorecard.pendingCount}", fontSize = 10.sp, color = BotColors.TextMuted)
                                }
                                Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.05f)).padding(10.dp)) {
                                    Text("AI Net Value", fontSize = 10.sp, color = BotColors.TextSecondary)
                                    Text(String.format(Locale.US, "%+.2f$", scorecard.netValueAddedUsdt), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = if (scorecard.netValueAddedUsdt >= 0) BotColors.Profit else BotColors.Loss, fontFamily = MonoFontFamily)
                                    Text("Chặn đúng ${scorecard.savedCount} • Nhầm ${scorecard.missedCount}", fontSize = 10.sp, color = BotColors.TextMuted)
                                }
                            }
                            Text("Winrate kèo bị AI chặn: ${String.format(Locale.US, "%.1f%%", scorecard.blockedWinRatePct)} • Tiết kiệm ${String.format(Locale.US, "%.2f$", scorecard.savedUsdt)} • Bỏ lỡ ${String.format(Locale.US, "%.2f$", scorecard.missedUsdt)}", fontSize = 11.sp, fontFamily = MonoFontFamily, color = BotColors.TextPrimary)
                            if (scorecard.overBlockingWarning) {
                                Text("⚠ Cảnh báo: AI đang chặn nhầm >55% kèo thắng — cân nhắc hạ về PURE_BOT hoặc chỉ giảm riskScale.", fontSize = 11.sp, color = BotColors.Loss, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    3 -> {
                        item {
                            SectionCard("Thêm luật cá nhân cho AI", BotColors.Accent) {
                                OutlinedTextField(
                                    value = newRuleText,
                                    onValueChange = { newRuleText = it },
                                    placeholder = { Text("Vd: Không vào LONG khi Funding > 0.03%", fontSize = 11.sp) },
                                    modifier = Modifier.fillMaxWidth().testTag("custom_rule_input")
                                )
                                Button(
                                    onClick = { runtime.control.addCustomRule(newRuleText); newRuleText = "" },
                                    modifier = Modifier.minimumInteractiveComponentSize().testTag("custom_rule_add")
                                ) {
                                    Icon(Icons.Filled.Add, contentDescription = "Thêm luật", modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Thêm luật", fontSize = 11.sp)
                                }
                            }
                        }
                        items(rules, key = { it.id }) { rule ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(BotColors.SurfaceElevated).padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Switch(checked = rule.enabled, onCheckedChange = { runtime.control.toggleCustomRule(rule.id) })
                                Spacer(Modifier.width(8.dp))
                                Text(rule.textVi, fontSize = 11.sp, color = BotColors.TextPrimary, modifier = Modifier.weight(1f))
                                IconButton(onClick = { runtime.control.deleteCustomRule(rule.id) }) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Xóa luật", tint = BotColors.TextMuted, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                        item {
                            SectionCard("Skill Pack đang nạp", BotColors.Cyan) {
                                Text("9 skill chuyên biệt (core_risk, news_macro, chart_analysis, pre_entry, position_watch, auto_tuner, post_trade_coach, memory_learning, backtest_quant) + lớp Persona (${ovPrefs.persona.labelVi}) + ${rules.count { it.enabled }} luật cá nhân.", fontSize = 11.sp, color = BotColors.TextSecondary)
                            }
                        }
                    }

                    4 -> {
                        item {
                            AiMemoryHealthCard(
                                health = health,
                                statusNote = consolidateStatus,
                                onConsolidate = {
                                    scope.launch {
                                        val merged = runtime.consolidateAiMemories()
                                        consolidateStatus = if (merged > 0) "Đã tối ưu $merged mục trí nhớ." else "Trí nhớ đang sạch, không có mục trùng."
                                    }
                                }
                            )
                        }
                        if (memories.isEmpty()) {
                            item { Text("Chưa có ký ức AI nào được lưu.", fontSize = 12.sp, color = BotColors.TextMuted, modifier = Modifier.padding(12.dp)) }
                        } else {
                            items(memories, key = { it.id }) { mem ->
                                val isPinned = mem.status == "PINNED"
                                val isVerified = mem.status == "VERIFIED"
                                val isDemoted = mem.status == "DEMOTED"
                                val badgeColor = when {
                                    isPinned -> BotColors.Warning
                                    isVerified -> BotColors.Profit
                                    isDemoted -> BotColors.TextMuted
                                    mem.status == "SHADOW" -> BotColors.Cyan
                                    else -> BotDesignTokens.AiSecondary
                                }
                                val regLabel = remember(mem.metaJson) {
                                    com.nexo.binance.core.data.runtime.AiLearningEngine.readMetaString(mem.metaJson, "regime")
                                }
                                val tagLabel = remember(mem.metaJson) {
                                    com.nexo.binance.core.data.runtime.TradeLessonTag.fromRaw(
                                        com.nexo.binance.core.data.runtime.AiLearningEngine.readMetaString(mem.metaJson, "tag")
                                    )?.labelVi ?: ""
                                }
                                val effConf = remember(mem.confidence, mem.updatedAtMs, isPinned) {
                                    com.nexo.binance.core.data.runtime.AiLearningEngine.decayedConfidence(mem.confidence, mem.updatedAtMs, isPinned = isPinned)
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            when {
                                                isPinned -> BotColors.Warning.copy(alpha = 0.08f)
                                                isVerified -> BotColors.Profit.copy(alpha = 0.06f)
                                                isDemoted -> BotColors.SurfaceElevated.copy(alpha = 0.5f)
                                                else -> BotColors.SurfaceElevated
                                            }
                                        )
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(5.dp))
                                                    .background(badgeColor.copy(alpha = 0.16f))
                                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                                            ) {
                                                Text(
                                                    if (isPinned) "GHIM" else mem.status,
                                                    fontSize = 8.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = badgeColor,
                                                    fontFamily = MonoFontFamily
                                                )
                                            }
                                            Text(
                                                "${mem.category} • ${mem.symbol}/${mem.strategyTag}${if (regLabel.isNotBlank()) " @$regLabel" else ""}",
                                                fontSize = 9.sp,
                                                color = BotColors.Cyan,
                                                fontFamily = MonoFontFamily
                                            )
                                        }
                                        Text(mem.lessonVi, fontSize = 11.sp, color = if (isDemoted) BotColors.TextMuted else BotColors.TextPrimary)
                                        val statsStr = buildString {
                                            append("Độ tin: ${effConf}%")
                                            if (mem.usedCount > 0) append(" • Áp dụng: ${mem.winAfterApplied}/${mem.usedCount}W")
                                            if (mem.hitCount > 1) append(" • Lặp ${mem.hitCount}x")
                                            if (tagLabel.isNotBlank()) append(" • #$tagLabel")
                                        }
                                        Text(statsStr, fontSize = 9.sp, color = BotColors.TextSecondary, fontFamily = MonoFontFamily)
                                    }
                                    IconButton(
                                        onClick = { scope.launch { runtime.pinAiMemory(mem.id, !isPinned) } },
                                        modifier = Modifier.testTag("ai_mem_pin_${mem.id}")
                                    ) {
                                        Icon(
                                            Icons.Filled.PushPin,
                                            contentDescription = if (isPinned) "Bỏ ghim ký ức" else "Ghim ký ức",
                                            tint = if (isPinned) BotColors.Warning else BotColors.TextMuted,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    IconButton(onClick = { scope.launch { runtime.deleteAiMemory(mem.id) } }) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Xóa ký ức", tint = BotColors.TextMuted, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }

                    5 -> item { AiQuantToolsSection(runtime) }
                }
            }
        }
    }
}

@Composable
private fun LoopSwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 12.sp, color = BotColors.TextPrimary, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun AiTimelineRow(event: LogEvent, isLast: Boolean) {
    val msgUp = event.message.uppercase(Locale.US)
    val (badgeText, badgeColor) = when {
        event.level == LogLevel.CRITICAL || "SKIP" in msgUp || "BLOCK" in msgUp || "REJECT" in msgUp || "CLOSE_EARLY" in msgUp || "TỪ CHỐI" in msgUp || "CHẶN" in msgUp ->
            "TỪ CHỐI" to BotColors.Loss
        "PARTIAL" in msgUp || "CHỐT 50%" in msgUp || "TAKE_PARTIAL" in msgUp ->
            "CHỐT 50%" to BotColors.Warning
        "EXTEND" in msgUp || "APPROVE" in msgUp || "DUYỆT" in msgUp || "BOOST" in msgUp ->
            "DUYỆT" to BotColors.Profit
        event.tag.contains("TUNE", ignoreCase = true) ->
            "TUNE" to BotDesignTokens.AiPrimary
        event.tag.contains("WATCH", ignoreCase = true) ->
            "WATCH" to BotDesignTokens.AiSecondary
        event.level == LogLevel.WARN ->
            "LƯU Ý" to BotColors.Warning
        else ->
            event.tag.removePrefix("AI-").take(8) to BotDesignTokens.AiSecondary
    }
    val timeText = remember(event.timestampMs) {
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(event.timestampMs))
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(
            modifier = Modifier.width(16.dp).fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(badgeColor)
                    .border(1.5.dp, BotColors.Surface, CircleShape)
            )
            if (!isLast) {
                Box(
                    modifier = Modifier
                        .width(1.5.dp)
                        .weight(1f)
                        .background(BotDesignTokens.AiPrimary.copy(alpha = 0.28f))
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = 8.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(BotColors.SurfaceElevated)
                .border(1.dp, badgeColor.copy(alpha = 0.30f), RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(badgeColor.copy(alpha = 0.16f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(badgeText, fontSize = 9.sp, fontWeight = FontWeight.Bold, color = badgeColor, fontFamily = MonoFontFamily)
                    }
                    Text(event.tag, fontSize = 10.sp, color = BotColors.TextSecondary, fontFamily = MonoFontFamily)
                }
                Text(timeText, fontSize = 10.sp, color = BotColors.TextMuted, fontFamily = MonoFontFamily)
            }
            Text(event.message, fontSize = 11.sp, color = BotColors.TextPrimary, lineHeight = 15.sp)
        }
    }
}

@Composable
private fun AiMemoryHealthCard(
    health: com.nexo.binance.core.data.runtime.AiLearningHealthSnapshot,
    statusNote: String,
    onConsolidate: () -> Unit
) {
    val borderColor = if (health.isOverconfident) BotColors.Loss else BotColors.Cyan
    SectionCard("Sức khỏe Trí nhớ AI (4 Tầng)", borderColor) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HealthMiniStat("VERIFIED", "${health.verifiedCount}", BotColors.Profit, Modifier.weight(1f))
            HealthMiniStat("SHADOW", "${health.shadowCount}", BotColors.Cyan, Modifier.weight(1f))
            HealthMiniStat("CANDIDATE", "${health.candidateCount}", BotDesignTokens.AiSecondary, Modifier.weight(1f))
            HealthMiniStat("DEMOTED", "${health.demotedCount}", BotColors.TextMuted, Modifier.weight(1f))
        }
        Text(
            "AI đánh giá: ${health.aiEvaluatedCount} thật • ${health.aiTimeoutFallbackCount} fallback/timeout • ${health.activeWeightBuckets} bucket trọng số",
            fontSize = 10.sp,
            color = BotColors.TextSecondary,
            fontFamily = MonoFontFamily
        )
        Text(
            if (health.briefingSampleCount > 0) {
                "Briefing 15p (kiểm 60p): ${health.briefingAccuracyPct.toInt()}% đúng (${health.briefingSampleCount} mẫu) • trọng số ${String.format(Locale.US, "%.2fx", health.briefingWeight)}"
            } else {
                "Briefing 15p: chưa đủ mẫu kiểm chứng 60p"
            },
            fontSize = 10.sp,
            color = BotColors.TextPrimary,
            fontFamily = MonoFontFamily
        )
        val activeBuckets = health.confidenceBuckets.filter { it.total > 0 }
        if (activeBuckets.isNotEmpty()) {
            Text(
                "Hiệu chuẩn độ tự tin: " + activeBuckets.joinToString(" | ") { "${it.label}: ${it.wins}/${it.total} (${it.winRatePct.toInt()}%)" },
                fontSize = 10.sp,
                color = if (health.isOverconfident) BotColors.Loss else BotColors.Profit,
                fontFamily = MonoFontFamily
            )
            if (health.isOverconfident) {
                Text(
                    "Cảnh báo tự tin ảo: AI tự tin ≥70% nhưng thắng <45% — hệ thống đang tự khóa tăng size.",
                    fontSize = 10.sp,
                    color = BotColors.Loss,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        if (health.topFailureTags.isNotEmpty()) {
            Text(
                "Lỗi lặp lại: " + health.topFailureTags.joinToString(", ") { "${it.first.labelVi} (${it.second})" },
                fontSize = 10.sp,
                color = BotColors.Warning
            )
        }
        if (health.topWinTags.isNotEmpty()) {
            Text(
                "Mẫu thắng mạnh: " + health.topWinTags.joinToString(", ") { "${it.first.labelVi} (${it.second})" },
                fontSize = 10.sp,
                color = BotColors.Profit
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                statusNote.ifBlank { "Tự động gộp & làm sạch mỗi 10 lệnh đóng" },
                fontSize = 9.sp,
                color = BotColors.TextMuted,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = onConsolidate,
                modifier = Modifier.minimumInteractiveComponentSize().testTag("ai_mem_consolidate")
            ) {
                Text("Gộp & làm sạch", fontSize = 10.sp)
            }
        }
    }
}

@Composable
private fun HealthMiniStat(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.08f))
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(value, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = color, fontFamily = MonoFontFamily)
        Text(label, fontSize = 8.sp, color = BotColors.TextSecondary, fontFamily = MonoFontFamily)
    }
}

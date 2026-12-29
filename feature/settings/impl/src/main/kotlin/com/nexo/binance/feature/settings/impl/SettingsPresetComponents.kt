package com.nexo.binance.feature.settings.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Balance
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.designsystem.components.ElevatedQuantCard
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.i18n.BotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.BotDesignTokens
import com.nexo.binance.core.model.BotScenarioPreset

internal enum class PresetGroup {
    SAFE_SMALL,
    FLOW_MOMENTUM,
    VOLATILE_LAB
}

internal data class SettingsPresetMeta(
    val preset: BotScenarioPreset,
    val group: PresetGroup,
    val title: String,
    val description: String,
    val timeframeChip: String,
    val icon: ImageVector,
    val accent: Color,
    val badge: String? = null,
    val testTagSuffix: String,
    val frequencyScore: Int = 3,
    val riskScore: Int = 3,
    val sidewayFitScore: Int = 3
)

internal fun settingsPresetMetaList(s: BotStrings): List<SettingsPresetMeta> {
    val vi = s.isVi
    return listOf(
        // Featured Hyper-Scalp (all 3 modes: Paper / Demo / Live)
        SettingsPresetMeta(
            preset = BotScenarioPreset.HYPER_SCALP,
            group = PresetGroup.VOLATILE_LAB,
            title = s.presetHyperScalp,
            description = if (vi) "1m Market, 120 lệnh/ngày, cooldown 3p, chạy cả Paper/Demo/Live."
            else "1m Market, 120 trades/day, 3m cooldown, ready for Paper/Demo/Live.",
            timeframeChip = "1m→5m",
            icon = Icons.Filled.Bolt,
            accent = BotColors.Warning,
            badge = "3 Modes",
            testTagSuffix = "hyper_scalp",
            frequencyScore = 5,
            riskScore = 4,
            sidewayFitScore = 5
        ),
        // Safe & Small Capital
        SettingsPresetMeta(
            preset = BotScenarioPreset.SMALL_CAPITAL,
            group = PresetGroup.SAFE_SMALL,
            title = s.presetSmallCapital,
            description = if (vi) "Tối đa 1 lệnh cùng chiều, CostR thấp, ưu tiên an toàn vốn nhỏ."
            else "Max 1 same-side trade, low CostR, built to protect small accounts.",
            timeframeChip = "15m→1h",
            icon = Icons.Filled.AccountBalanceWallet,
            accent = BotColors.Accent,
            testTagSuffix = "small_capital",
            frequencyScore = 2,
            riskScore = 1,
            sidewayFitScore = 3
        ),
        SettingsPresetMeta(
            preset = BotScenarioPreset.CONSERVATIVE,
            group = PresetGroup.SAFE_SMALL,
            title = s.presetConservative,
            description = if (vi) "Rủi ro 0.25%/lệnh, lọc chặt theo xu hướng BTC."
            else "0.25% risk per trade with strict BTC macro trend alignment.",
            timeframeChip = "15m→1h",
            icon = Icons.Filled.Shield,
            accent = BotColors.Profit,
            testTagSuffix = "conservative",
            frequencyScore = 2,
            riskScore = 1,
            sidewayFitScore = 2
        ),
        SettingsPresetMeta(
            preset = BotScenarioPreset.ACTIVE_OVERNIGHT,
            group = PresetGroup.SAFE_SMALL,
            title = s.presetOvernight,
            description = if (vi) "Cân bằng tần suất và rủi ro để chạy ổn định qua đêm."
            else "Balanced frequency and risk guardrails for steady overnight runs.",
            timeframeChip = "15m→1h",
            icon = Icons.Filled.Schedule,
            accent = BotColors.Cyan,
            testTagSuffix = "overnight",
            frequencyScore = 3,
            riskScore = 2,
            sidewayFitScore = 4
        ),

        // Flow & Momentum
        SettingsPresetMeta(
            preset = BotScenarioPreset.ANTI_CROWD,
            group = PresetGroup.FLOW_MOMENTUM,
            title = s.presetAntiCrowd,
            description = if (vi) "Limit hồi, né số tròn & râu quét, lọc bẫy thanh khoản."
            else "Passive pullback limit, structural SL & sweep-trap filtering.",
            timeframeChip = "30m→4h",
            icon = Icons.Filled.Shield,
            accent = BotColors.Cyan,
            testTagSuffix = "anti_crowd",
            frequencyScore = 2,
            riskScore = 2,
            sidewayFitScore = 5
        ),
        SettingsPresetMeta(
            preset = BotScenarioPreset.SMART_MONEY,
            group = PresetGroup.FLOW_MOMENTUM,
            title = s.presetSmartMoney,
            description = if (vi) "Theo top trader, OI tăng và lực taker trên Binance Futures."
            else "Follows top-trader ratio, rising OI & taker flow on Futures.",
            timeframeChip = "30m→4h",
            icon = Icons.Filled.Balance,
            accent = BotColors.Profit,
            testTagSuffix = "smart_money",
            frequencyScore = 3,
            riskScore = 3,
            sidewayFitScore = 3
        ),
        SettingsPresetMeta(
            preset = BotScenarioPreset.BTC_BETA,
            group = PresetGroup.FLOW_MOMENTUM,
            title = s.presetBtcBeta,
            description = if (vi) "Chọn alt beta ≥1.15 đồng pha BTC, tự giảm size theo beta."
            else "Targets beta ≥1.15 alts aligned with BTC with beta-scaled sizing.",
            timeframeChip = "30m→4h",
            icon = Icons.AutoMirrored.Filled.ShowChart,
            accent = BotColors.Accent,
            testTagSuffix = "btc_beta",
            frequencyScore = 3,
            riskScore = 4,
            sidewayFitScore = 2
        ),
        SettingsPresetMeta(
            preset = BotScenarioPreset.GROWTH_RUNNER,
            group = PresetGroup.FLOW_MOMENTUM,
            title = if (vi) "Tăng trưởng" else "Growth Runner",
            description = if (vi) "Giữ lệnh theo trend lớn với Runner Mode và Free-Roll."
            else "Rides strong trends with Runner Mode and Free-Roll risk scaling.",
            timeframeChip = "15m→1h",
            icon = Icons.Filled.Bolt,
            accent = BotColors.Purple,
            testTagSuffix = "growth_runner",
            frequencyScore = 3,
            riskScore = 4,
            sidewayFitScore = 1
        ),

        // Volatility & Lab
        SettingsPresetMeta(
            preset = BotScenarioPreset.DANGER_HUNTER,
            group = PresetGroup.VOLATILE_LAB,
            title = s.presetDanger,
            description = if (vi) "Mở trần ATR/SL để săn biến động mạnh khung ngắn."
            else "Widens ATR/SL caps to hunt fast volatility breakouts.",
            timeframeChip = "5m→30m",
            icon = Icons.Filled.Warning,
            accent = BotColors.Warning,
            testTagSuffix = "danger",
            frequencyScore = 5,
            riskScore = 5,
            sidewayFitScore = 2
        ),
        SettingsPresetMeta(
            preset = BotScenarioPreset.SCALP_HIGH_WR,
            group = PresetGroup.VOLATILE_LAB,
            title = s.presetScalpHighWr,
            description = if (vi) "Scalp 1m chốt nhanh 0.65R, khuyến nghị thử trên Paper."
            else "Fast 1m scalp with 0.65R BE/TP; test on Paper first.",
            timeframeChip = "1m→5m",
            icon = Icons.Filled.Bolt,
            accent = BotColors.Profit,
            badge = "Paper",
            testTagSuffix = "scalp_high_wr",
            frequencyScore = 5,
            riskScore = 3,
            sidewayFitScore = 4
        )
    )
}

internal fun basicModePresetOrder(): Set<BotScenarioPreset> = setOf(
    BotScenarioPreset.HYPER_SCALP,
    BotScenarioPreset.SMALL_CAPITAL,
    BotScenarioPreset.CONSERVATIVE,
    BotScenarioPreset.ACTIVE_OVERNIGHT,
    BotScenarioPreset.ANTI_CROWD,
    BotScenarioPreset.SMART_MONEY,
    BotScenarioPreset.BTC_BETA
)

@Composable
internal fun SettingsActivePresetBanner(
    s: BotStrings,
    activePreset: BotScenarioPreset?,
    modifier: Modifier = Modifier
) {
    val meta = activePreset?.let { p -> settingsPresetMetaList(s).firstOrNull { it.preset == p } }
    val accent = meta?.accent ?: BotColors.TextSecondary
    val icon = meta?.icon ?: Icons.Filled.Tune
    val title = meta?.title ?: if (s.isVi) "Tùy chỉnh thủ công" else "Custom config"
    val subtitle = meta?.description ?: if (s.isVi) "Bạn đã chỉnh thông số riêng ngoài preset mẫu."
    else "Parameters are customized outside built-in presets."

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (meta != null) accent.copy(alpha = 0.10f) else BotColors.SurfaceTerminal)
            .border(1.dp, if (meta != null) accent.copy(alpha = 0.45f) else BotColors.Border, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp)
            .testTag("active_preset_banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(accent.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (s.isVi) "Đang dùng: $title" else "Active: $title",
                    color = if (meta != null) BotColors.TextPrimary else BotColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                meta?.timeframeChip?.let { tf ->
                    PresetMiniChip(tf, accent)
                }
            }
            Text(
                text = subtitle,
                color = BotColors.TextSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun SettingsPresetListCard(
    s: BotStrings,
    activePreset: BotScenarioPreset?,
    hasPreviousPresetConfig: Boolean,
    onlyPresets: Set<BotScenarioPreset>? = null,
    title: String = s.scenarioPresetsTitle,
    testTagPrefix: String = "preset_",
    onSelect: (BotScenarioPreset) -> Unit,
    onRestorePrevious: () -> Unit
) {
    val allItems = settingsPresetMetaList(s).let { list ->
        if (onlyPresets != null) list.filter { it.preset in onlyPresets } else list
    }

    ElevatedQuantCard(
        borderColor = BotColors.Profit.copy(alpha = 0.38f),
        glowColor = BotColors.Profit.copy(alpha = 0.25f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SettingsSectionHeader(Icons.Filled.Bolt, BotColors.Profit, title)
            Text(
                text = if (s.isVi) "Vuốt ngang →" else "Swipe →",
                color = BotColors.TextMuted,
                fontSize = 10.sp
            )
        }
        Spacer(Modifier.height(8.dp))
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 2.dp)
        ) {
            items(allItems, key = { it.preset.name }) { meta ->
                SettingsPresetCarouselCard(
                    meta = meta,
                    isVi = s.isVi,
                    selected = activePreset == meta.preset,
                    testTag = "$testTagPrefix${meta.testTagSuffix}",
                    onClick = { onSelect(meta.preset) }
                )
            }
        }
        if (hasPreviousPresetConfig) {
            Spacer(Modifier.height(10.dp))
            SettingsPillButton(
                label = s.restorePresetBtn,
                selected = false,
                accent = BotColors.Warning,
                modifier = Modifier.fillMaxWidth(),
                leadingIcon = Icons.Filled.Schedule,
                testTag = "${testTagPrefix}restore_previous"
            ) { onRestorePrevious() }
        }
    }
}

@Composable
private fun SettingsPresetCarouselCard(
    meta: SettingsPresetMeta,
    isVi: Boolean,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val bgBrush = if (selected) {
        Brush.verticalGradient(listOf(meta.accent.copy(alpha = 0.20f), BotColors.SurfaceElevated))
    } else {
        BotDesignTokens.CardGradientBrush
    }
    val borderColor = if (selected) meta.accent else BotColors.BorderStrong.copy(alpha = 0.65f)
    Column(
        modifier = Modifier
            .width(232.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(14.dp))
            .background(bgBrush)
            .border(if (selected) 1.5.dp else 1.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(12.dp)
            .testTag(testTag),
        verticalArrangement = Arrangement.spacedBy(8.dp)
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
                        .size(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(meta.accent.copy(alpha = if (selected) 0.26f else 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = meta.icon,
                        contentDescription = null,
                        tint = meta.accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column {
                    Text(
                        text = meta.title,
                        color = BotColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        PresetMiniChip(meta.timeframeChip, meta.accent)
                        meta.badge?.let { badge ->
                            PresetMiniChip(badge, BotColors.Warning)
                        }
                    }
                }
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "Selected",
                    tint = meta.accent,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        Text(
            text = meta.description,
            color = BotColors.TextSecondary,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            maxLines = 2,
            minLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PresetRatingBar(
                label = if (isVi) "Tần suất lệnh" else "Trade Frequency",
                score = meta.frequencyScore,
                color = BotColors.Accent
            )
            PresetRatingBar(
                label = if (isVi) "Mức độ rủi ro" else "Risk Level",
                score = meta.riskScore,
                color = if (meta.riskScore >= 4) BotColors.Warning else BotColors.Profit
            )
            PresetRatingBar(
                label = if (isVi) "Hợp Sideway" else "Sideway Fit",
                score = meta.sidewayFitScore,
                color = BotDesignTokens.AiSecondary
            )
        }
    }
}

@Composable
private fun PresetRatingBar(
    label: String,
    score: Int,
    color: Color
) {
    val clamped = score.coerceIn(1, 5)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            color = BotColors.TextMuted,
            modifier = Modifier.width(78.dp),
            maxLines = 1
        )
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            for (i in 1..5) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(if (i <= clamped) color else BotColors.BorderStrong.copy(alpha = 0.45f))
                )
            }
        }
    }
}

@Composable
private fun PresetMiniChip(text: String, accent: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(accent.copy(alpha = 0.15f))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Text(
            text = text,
            color = accent,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

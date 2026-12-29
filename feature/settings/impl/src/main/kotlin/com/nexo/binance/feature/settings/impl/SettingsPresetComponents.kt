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
import androidx.compose.foundation.layout.width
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.i18n.BotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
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
    val testTagSuffix: String
)

internal fun settingsPresetMetaList(s: BotStrings): List<SettingsPresetMeta> {
    val vi = s.isVi
    return listOf(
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
            testTagSuffix = "small_capital"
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
            testTagSuffix = "conservative"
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
            testTagSuffix = "overnight"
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
            testTagSuffix = "anti_crowd"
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
            testTagSuffix = "smart_money"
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
            testTagSuffix = "btc_beta"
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
            testTagSuffix = "growth_runner"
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
            testTagSuffix = "danger"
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
            testTagSuffix = "scalp_high_wr"
        )
    )
}

internal fun basicModePresetOrder(): Set<BotScenarioPreset> = setOf(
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
    val groups = listOf(
        PresetGroup.SAFE_SMALL to (if (s.isVi) "An toàn & Vốn nhỏ" else "Safe & Small Capital"),
        PresetGroup.FLOW_MOMENTUM to (if (s.isVi) "Săn sóng & Dòng tiền" else "Flow & Momentum"),
        PresetGroup.VOLATILE_LAB to (if (s.isVi) "Biến động & Thử nghiệm" else "Volatility & Lab")
    )

    QuantCard(borderColor = BotColors.Profit.copy(alpha = 0.40f)) {
        SettingsSectionHeader(Icons.Filled.Bolt, BotColors.Profit, title)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            var renderedAny = false
            groups.forEach { (group, groupLabel) ->
                val items = allItems.filter { it.group == group }
                if (items.isEmpty()) return@forEach
                if (renderedAny) {
                    HorizontalDivider(color = BotColors.Border.copy(alpha = 0.65f), modifier = Modifier.padding(vertical = 2.dp))
                }
                renderedAny = true
                Text(
                    text = groupLabel.uppercase(),
                    color = BotColors.TextMuted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    modifier = Modifier.padding(start = 2.dp, top = 2.dp)
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items.forEach { meta ->
                        SettingsPresetListItem(
                            meta = meta,
                            selected = activePreset == meta.preset,
                            testTag = "$testTagPrefix${meta.testTagSuffix}",
                            onClick = { onSelect(meta.preset) }
                        )
                    }
                }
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
private fun SettingsPresetListItem(
    meta: SettingsPresetMeta,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val bg = if (selected) meta.accent.copy(alpha = 0.14f) else BotColors.SurfaceTerminal
    val border = if (selected) meta.accent else BotColors.Border
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(bg)
            .border(if (selected) 1.5.dp else 1.dp, border, RoundedCornerShape(11.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(meta.accent.copy(alpha = if (selected) 0.24f else 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = meta.icon,
                contentDescription = null,
                tint = meta.accent,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = meta.title,
                    color = if (selected) BotColors.TextPrimary else BotColors.TextPrimary.copy(alpha = 0.92f),
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                PresetMiniChip(meta.timeframeChip, meta.accent)
                meta.badge?.let { badge ->
                    PresetMiniChip(badge, BotColors.Warning)
                }
            }
            Text(
                text = meta.description,
                color = BotColors.TextSecondary,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = "Selected",
                tint = meta.accent,
                modifier = Modifier.size(18.dp)
            )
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

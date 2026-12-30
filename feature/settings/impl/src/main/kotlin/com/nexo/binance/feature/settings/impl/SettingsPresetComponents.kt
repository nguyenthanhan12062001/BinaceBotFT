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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AutoAwesome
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.designsystem.components.ElevatedQuantCard
import com.nexo.binance.core.designsystem.i18n.BotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.BotDesignTokens
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.model.BotScenarioPreset
import com.nexo.binance.feature.settings.api.BotToggle

internal enum class PresetGroup {
    AI_AUTO,
    CORE_PROFILE,
    MODIFIER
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

/**
 * Full metadata list including legacy entries so active banners & stored configs always resolve cleanly.
 */
internal fun settingsPresetMetaList(s: BotStrings): List<SettingsPresetMeta> {
    val vi = s.isVi
    return listOf(
        SettingsPresetMeta(
            preset = BotScenarioPreset.AI_AUTO,
            group = PresetGroup.AI_AUTO,
            title = s.presetAiAuto,
            description = if (vi) "Không khóa preset — AI tự chọn khung, chiến lược & SL/TP qua kiểm chứng OOS."
            else "No fixed preset — AI auto-selects timeframe, strategies & SL/TP via OOS.",
            timeframeChip = "AUTO",
            icon = Icons.Filled.AutoAwesome,
            accent = BotDesignTokens.AiPrimary,
            badge = "OOS",
            testTagSuffix = "ai_auto",
            frequencyScore = 4,
            riskScore = 2,
            sidewayFitScore = 5
        ),
        // 4 Core Profiles
        SettingsPresetMeta(
            preset = BotScenarioPreset.CONSERVATIVE,
            group = PresetGroup.CORE_PROFILE,
            title = s.presetConservative,
            description = if (vi) "Rủi ro 0.25%, giữ vốn nhỏ, lọc chặt."
            else "0.25% risk, protects small capital.",
            timeframeChip = "15m→1h",
            icon = Icons.Filled.Shield,
            accent = BotColors.Profit,
            testTagSuffix = "conservative",
            frequencyScore = 1,
            riskScore = 1,
            sidewayFitScore = 3
        ),
        SettingsPresetMeta(
            preset = BotScenarioPreset.ACTIVE_OVERNIGHT,
            group = PresetGroup.CORE_PROFILE,
            title = if (vi) "Đêm / Sideway" else "Smart Overnight",
            description = if (vi) "15m Maker, SL 2.2 ATR, quét sideway/đêm."
            else "15m Maker, SL 2.2 ATR, night range.",
            timeframeChip = "15m→1h",
            icon = Icons.Filled.Schedule,
            accent = BotColors.Cyan,
            testTagSuffix = "overnight",
            frequencyScore = 3,
            riskScore = 2,
            sidewayFitScore = 4
        ),
        SettingsPresetMeta(
            preset = BotScenarioPreset.GROWTH_RUNNER,
            group = PresetGroup.CORE_PROFILE,
            title = if (vi) "Gồng sóng" else "Trend Runner",
            description = if (vi) "Bắt trend lớn với Runner & Free-Roll."
            else "Rides big trends w/ Runner mode.",
            timeframeChip = "15m→1h",
            icon = Icons.AutoMirrored.Filled.ShowChart,
            accent = BotColors.Purple,
            testTagSuffix = "growth_runner",
            frequencyScore = 3,
            riskScore = 4,
            sidewayFitScore = 1
        ),
        SettingsPresetMeta(
            preset = BotScenarioPreset.HYPER_SCALP,
            group = PresetGroup.CORE_PROFILE,
            title = s.presetHyperScalp,
            description = if (vi) "5m Maker • Rải lệnh DCA 3 nhịp • SL 1.8 ATR."
            else "5m Maker • 3-step Smart Ladder DCA • SL 1.8 ATR.",
            timeframeChip = "5m→30m",
            icon = Icons.Filled.Bolt,
            accent = BotColors.Warning,
            badge = "5m Ladder",
            testTagSuffix = "hyper_scalp",
            frequencyScore = 5,
            riskScore = 3,
            sidewayFitScore = 5
        ),
        SettingsPresetMeta(
            preset = BotScenarioPreset.QUANT_ALPHA,
            group = PresetGroup.CORE_PROFILE,
            title = if (vi) "Alpha Thích Ứng" else "Quant Alpha",
            description = if (vi) "3 tầng + ORB, Pair Spread & Leader RS."
            else "3-layer + ORB, Pair Spread & Leader RS.",
            timeframeChip = "15m→1h",
            icon = Icons.Filled.AutoAwesome,
            accent = BotColors.Cyan,
            badge = "ALPHA",
            testTagSuffix = "quant_alpha",
            frequencyScore = 4,
            riskScore = 2,
            sidewayFitScore = 4
        ),
        // Legacy mappings retained for backward compatibility with saved prefs/banners
        SettingsPresetMeta(
            preset = BotScenarioPreset.SMALL_CAPITAL,
            group = PresetGroup.MODIFIER,
            title = s.presetSmallCapital,
            description = if (vi) "Tối đa 1 lệnh cùng chiều, CostR thấp."
            else "Max 1 same-side trade, low CostR.",
            timeframeChip = "15m→1h",
            icon = Icons.Filled.AccountBalanceWallet,
            accent = BotColors.Accent,
            testTagSuffix = "small_capital",
            frequencyScore = 2,
            riskScore = 1,
            sidewayFitScore = 3
        ),
        SettingsPresetMeta(
            preset = BotScenarioPreset.ANTI_CROWD,
            group = PresetGroup.MODIFIER,
            title = s.presetAntiCrowd,
            description = if (vi) "Limit hồi, né số tròn & râu quét."
            else "Passive limit, avoids stop-hunts.",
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
            group = PresetGroup.MODIFIER,
            title = s.presetSmartMoney,
            description = if (vi) "Theo top trader, OI & lực taker."
            else "Follows top traders, OI & taker flow.",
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
            group = PresetGroup.MODIFIER,
            title = s.presetBtcBeta,
            description = if (vi) "Alt beta ≥1.15 đồng pha BTC."
            else "Targets beta ≥1.15 alts w/ BTC.",
            timeframeChip = "30m→4h",
            icon = Icons.AutoMirrored.Filled.ShowChart,
            accent = BotColors.Accent,
            testTagSuffix = "btc_beta",
            frequencyScore = 3,
            riskScore = 4,
            sidewayFitScore = 2
        ),
        SettingsPresetMeta(
            preset = BotScenarioPreset.DANGER_HUNTER,
            group = PresetGroup.MODIFIER,
            title = s.presetDanger,
            description = if (vi) "Mở trần ATR/SL săn biến động mạnh."
            else "Widens ATR/SL for volatility spikes.",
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
            group = PresetGroup.MODIFIER,
            title = s.presetScalpHighWr,
            description = if (vi) "Scalp 1m chốt nhanh 0.65R (Paper)."
            else "Fast 1m scalp 0.65R BE/TP (Paper).",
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
    BotScenarioPreset.AI_AUTO,
    BotScenarioPreset.CONSERVATIVE,
    BotScenarioPreset.ACTIVE_OVERNIGHT,
    BotScenarioPreset.GROWTH_RUNNER,
    BotScenarioPreset.HYPER_SCALP,
    BotScenarioPreset.QUANT_ALPHA
)

@Composable
internal fun SettingsActivePresetBanner(
    s: BotStrings,
    activePreset: BotScenarioPreset?,
    modifier: Modifier = Modifier
) {
    val meta = activePreset?.let { p -> settingsPresetMetaList(s).firstOrNull { it.preset == p } }
    val isAiAuto = activePreset == BotScenarioPreset.AI_AUTO
    val accent = meta?.accent ?: BotColors.TextSecondary
    val icon = meta?.icon ?: Icons.Filled.Tune
    val title = meta?.title ?: if (s.isVi) "Tùy chỉnh thủ công" else "Custom config"
    val subtitle = meta?.description ?: if (s.isVi) "Bạn đã chỉnh thông số riêng ngoài preset."
    else "Parameters are customized outside presets."

    val bgBrush = if (isAiAuto) {
        Brush.horizontalGradient(
            listOf(BotDesignTokens.AiPrimary.copy(alpha = 0.20f), BotDesignTokens.AiSecondary.copy(alpha = 0.12f))
        )
    } else if (meta != null) {
        Brush.horizontalGradient(listOf(accent.copy(alpha = 0.15f), BotColors.SurfaceTerminal))
    } else {
        Brush.horizontalGradient(listOf(BotColors.SurfaceTerminal, BotColors.SurfaceTerminal))
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bgBrush)
            .border(
                width = 1.dp,
                brush = if (isAiAuto) BotDesignTokens.AiBorderBrush
                else Brush.horizontalGradient(
                    listOf(
                        if (meta != null) accent.copy(alpha = 0.50f) else BotColors.Border,
                        BotColors.Border.copy(alpha = 0.55f)
                    )
                ),
                shape = RoundedCornerShape(14.dp)
            )
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("active_preset_banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.20f))
                .border(1.dp, accent.copy(alpha = 0.45f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (s.isVi) "Đang dùng: $title" else "Active: $title",
                    color = BotColors.TextPrimary,
                    fontSize = 13.sp,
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
    config: BotConfig? = null,
    onToggleModifier: ((BotToggle, Boolean) -> Unit)? = null,
    onSelect: (BotScenarioPreset) -> Unit,
    onRestorePrevious: () -> Unit
) {
    val allMeta = settingsPresetMetaList(s)
    val aiAutoMeta = allMeta.first { it.preset == BotScenarioPreset.AI_AUTO }
    val coreProfiles = allMeta.filter { it.group == PresetGroup.CORE_PROFILE }.let { list ->
        if (onlyPresets != null) list.filter { it.preset in onlyPresets } else list
    }
    val vi = s.isVi

    ElevatedQuantCard(
        borderColor = if (activePreset == BotScenarioPreset.AI_AUTO) BotDesignTokens.AiPrimary.copy(alpha = 0.55f)
        else BotColors.BorderStrong.copy(alpha = 0.75f),
        glowColor = if (activePreset == BotScenarioPreset.AI_AUTO) BotDesignTokens.AiPrimary.copy(alpha = 0.35f)
        else BotColors.Accent.copy(alpha = 0.16f)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val activeCount = if (activePreset != null) "1 ${if (vi) "hồ sơ" else "active"}" else (if (vi) "Tùy chỉnh" else "Custom")
            SettingsSectionHeader(
                icon = Icons.Filled.Tune,
                iconTint = BotColors.Accent,
                title = title,
                trailing = {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(BotColors.SurfaceTerminal)
                            .border(1.dp, BotColors.BorderStrong.copy(alpha = 0.55f), RoundedCornerShape(50))
                            .padding(horizontal = 9.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = activeCount,
                            fontSize = 10.sp,
                            color = BotColors.TextSecondary,
                            fontFamily = MonoFontFamily,
                            maxLines = 1
                        )
                    }
                }
            )

            // 1. Featured AI Auto Hero Card
            AiAutoSpotlightCard(
                meta = aiAutoMeta,
                isVi = vi,
                selected = activePreset == BotScenarioPreset.AI_AUTO,
                testTag = "${testTagPrefix}ai_auto",
                onClick = { onSelect(BotScenarioPreset.AI_AUTO) }
            )

            // 2. Clean 2x2 Core Profile Grid
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (vi) "HOẶC CHỌN 1 TRONG 5 HỒ SƠ" else "OR PICK A CORE PROFILE",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.9.sp,
                    color = BotColors.TextMuted,
                    modifier = Modifier.padding(start = 2.dp)
                )
                coreProfiles.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        pair.forEach { meta ->
                            CoreProfileTile(
                                meta = meta,
                                isVi = vi,
                                selected = activePreset == meta.preset,
                                testTag = "$testTagPrefix${meta.testTagSuffix}",
                                modifier = Modifier.weight(1f),
                                onClick = { onSelect(meta.preset) }
                            )
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }

            // 3. 4 Stackable Modifier Toggle Chips (2x2 grid)
            if (config != null && onToggleModifier != null) {
                val activeModifiers = listOf(
                    config.antiCrowdMode,
                    config.smartMoneyMode,
                    config.btcBetaMode,
                    config.dangerMarketMode
                ).count { it }

                HorizontalDivider(color = BotColors.Border.copy(alpha = 0.65f))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (vi) "BỘ LỌC BỔ SUNG • BẬT KẾT HỢP" else "STACKABLE MODIFIERS",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.9.sp,
                            color = BotColors.TextMuted,
                            modifier = Modifier.padding(start = 2.dp)
                        )
                        if (activeModifiers > 0) {
                            PresetMiniChip(
                                text = if (vi) "$activeModifiers đang bật" else "$activeModifiers on",
                                accent = BotColors.Accent
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ModifierToggleChip(
                            icon = Icons.Filled.Shield,
                            label = "Anti-Crowd",
                            subtitle = if (vi) "Né quét râu" else "Sweep guard",
                            active = config.antiCrowdMode,
                            accent = BotColors.Cyan,
                            testTag = "${testTagPrefix}mod_anti_crowd",
                            modifier = Modifier.weight(1f)
                        ) { onToggleModifier(BotToggle.ANTI_CROWD_MODE, !config.antiCrowdMode) }
                        ModifierToggleChip(
                            icon = Icons.Filled.Balance,
                            label = "Smart Money",
                            subtitle = if (vi) "OI & Taker" else "OI & Taker",
                            active = config.smartMoneyMode,
                            accent = BotColors.Profit,
                            testTag = "${testTagPrefix}mod_smart_money",
                            modifier = Modifier.weight(1f)
                        ) { onToggleModifier(BotToggle.SMART_MONEY_MODE, !config.smartMoneyMode) }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ModifierToggleChip(
                            icon = Icons.AutoMirrored.Filled.ShowChart,
                            label = "BTC Beta",
                            subtitle = if (vi) "Alt đồng pha" else "Alt ≥1.15β",
                            active = config.btcBetaMode,
                            accent = BotColors.Accent,
                            testTag = "${testTagPrefix}mod_btc_beta",
                            modifier = Modifier.weight(1f)
                        ) { onToggleModifier(BotToggle.BTC_BETA_MODE, !config.btcBetaMode) }
                        ModifierToggleChip(
                            icon = Icons.Filled.Warning,
                            label = if (vi) "Biến động mạnh" else "Danger Hunt",
                            subtitle = if (vi) "Mở trần ATR" else "Wide ATR",
                            active = config.dangerMarketMode,
                            accent = BotColors.Warning,
                            testTag = "${testTagPrefix}mod_danger",
                            modifier = Modifier.weight(1f)
                        ) { onToggleModifier(BotToggle.DANGER_MARKET, !config.dangerMarketMode) }
                    }
                }
            }

            if (hasPreviousPresetConfig) {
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
}

@Composable
private fun AiAutoSpotlightCard(
    meta: SettingsPresetMeta,
    isVi: Boolean,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val bgBrush = Brush.horizontalGradient(
        if (selected) {
            listOf(
                BotDesignTokens.AiPrimary.copy(alpha = 0.28f),
                BotDesignTokens.AiSecondary.copy(alpha = 0.16f)
            )
        } else {
            listOf(
                BotDesignTokens.AiPrimary.copy(alpha = 0.12f),
                BotColors.SurfaceTerminal
            )
        }
    )
    val borderBrush = if (selected) {
        BotDesignTokens.AiBorderBrush
    } else {
        Brush.horizontalGradient(
            listOf(
                BotDesignTokens.AiPrimary.copy(alpha = 0.45f),
                BotDesignTokens.AiSecondary.copy(alpha = 0.25f)
            )
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(16.dp))
            .background(bgBrush)
            .border(if (selected) 1.5.dp else 1.dp, borderBrush, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        listOf(
                            BotDesignTokens.AiPrimary.copy(alpha = if (selected) 0.45f else 0.25f),
                            BotDesignTokens.AiSecondary.copy(alpha = if (selected) 0.35f else 0.18f)
                        )
                    )
                )
                .border(1.dp, BotDesignTokens.AiBorderBrush, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = meta.icon,
                contentDescription = meta.title,
                tint = Color.White,
                modifier = Modifier.size(22.dp)
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = meta.title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = BotColors.TextPrimary,
                    maxLines = 1
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(BotDesignTokens.AiPrimary.copy(alpha = 0.26f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (isVi) "KHÔNG PRESET" else "NO PRESET",
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = MonoFontFamily,
                        color = BotDesignTokens.AiSecondary,
                        maxLines = 1
                    )
                }
            }
            Text(
                text = if (isVi) "AI tự chọn khung giờ, chiến lược & SL/TP (kiểm chứng OOS)"
                else "AI auto-picks TF, strategies & SL/TP via OOS checks",
                fontSize = 11.sp,
                lineHeight = 14.sp,
                color = BotColors.TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = "Active",
                tint = BotDesignTokens.AiSecondary,
                modifier = Modifier.size(22.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(BotColors.SurfaceElevated)
                    .border(1.dp, BotDesignTokens.AiPrimary.copy(alpha = 0.55f), RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    text = if (isVi) "Bật" else "Use",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = BotDesignTokens.AiSecondary,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun CoreProfileTile(
    meta: SettingsPresetMeta,
    isVi: Boolean,
    selected: Boolean,
    testTag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bgBrush = if (selected) {
        Brush.verticalGradient(
            listOf(meta.accent.copy(alpha = 0.22f), BotColors.SurfaceElevated)
        )
    } else {
        Brush.verticalGradient(
            listOf(BotColors.SurfaceElevated.copy(alpha = 0.72f), BotColors.SurfaceTerminal)
        )
    }
    val borderColor = if (selected) meta.accent else BotColors.BorderStrong.copy(alpha = 0.48f)

    Column(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 128.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(bgBrush)
            .border(if (selected) 1.5.dp else 1.dp, borderColor, RoundedCornerShape(15.dp))
            .clickable(onClick = onClick)
            .padding(12.dp)
            .testTag(testTag),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(meta.accent.copy(alpha = if (selected) 0.26f else 0.14f))
                        .border(1.dp, meta.accent.copy(alpha = if (selected) 0.55f else 0.24f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = meta.icon,
                        contentDescription = null,
                        tint = meta.accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                if (selected) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = "Selected",
                        tint = meta.accent,
                        modifier = Modifier.size(19.dp)
                    )
                } else {
                    PresetMiniChip(meta.timeframeChip, meta.accent)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = meta.title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = BotColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = meta.description,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    color = BotColors.TextSecondary,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CompactDotMeter(
                label = if (isVi) "Nhanh" else "Pace",
                score = meta.frequencyScore,
                color = meta.accent,
                modifier = Modifier.weight(1f)
            )
            CompactDotMeter(
                label = if (isVi) "Rủi ro" else "Risk",
                score = meta.riskScore,
                color = if (meta.riskScore >= 4) BotColors.Warning else BotColors.Profit,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun CompactDotMeter(
    label: String,
    score: Int,
    color: Color,
    modifier: Modifier = Modifier
) {
    val clamped = score.coerceIn(1, 5)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = label,
            fontSize = 9.sp,
            color = BotColors.TextMuted,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            for (i in 1..5) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(if (i <= clamped) color else BotColors.BorderStrong.copy(alpha = 0.45f))
                )
            }
        }
    }
}

@Composable
private fun ModifierToggleChip(
    icon: ImageVector,
    label: String,
    subtitle: String,
    active: Boolean,
    accent: Color,
    testTag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bg = if (active) accent.copy(alpha = 0.16f) else BotColors.SurfaceTerminal
    val border = if (active) accent.copy(alpha = 0.72f) else BotColors.BorderStrong.copy(alpha = 0.45f)

    Row(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 50.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(if (active) 1.3.dp else 1.dp, border, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(accent.copy(alpha = if (active) 0.25f else 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = if (active) accent else BotColors.TextSecondary, modifier = Modifier.size(15.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                color = if (active) BotColors.TextPrimary else BotColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                fontSize = 9.sp,
                color = if (active) accent else BotColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (active) accent else BotColors.BorderStrong.copy(alpha = 0.55f))
        )
    }
}

@Composable
private fun PresetMiniChip(text: String, accent: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(accent.copy(alpha = 0.16f))
            .border(0.5.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            color = accent,
            fontSize = 9.sp,
            fontFamily = MonoFontFamily,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

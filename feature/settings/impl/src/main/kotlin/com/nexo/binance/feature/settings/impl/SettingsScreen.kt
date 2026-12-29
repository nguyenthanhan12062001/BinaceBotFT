package com.nexo.binance.feature.settings.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.binance.core.designsystem.components.ConfirmActionDialog
import com.nexo.binance.core.designsystem.components.LiveConfirmationDialog
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.feature.settings.api.SettingsTab
import com.nexo.binance.feature.settings.api.SettingsUiEvent

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: (() -> Unit)? = null
) {
    val s = LocalBotStrings.current
    val st = viewModel.state.collectAsStateWithLifecycle().value

    if (st.showLiveDialog) {
        LiveConfirmationDialog(
            onDismiss = { viewModel.onEvent(SettingsUiEvent.DismissLiveDialog) },
            onConfirm = { viewModel.onEvent(SettingsUiEvent.ConfirmLiveMode) }
        )
    }
    if (st.showResetBaselineDialog) {
        ConfirmActionDialog(
            title = s.confirmResetTitle, body = s.confirmResetBody,
            confirmText = s.confirm, confirmColor = BotColors.Warning,
            onDismiss = { viewModel.onEvent(SettingsUiEvent.DismissResetBaseline) },
            onConfirm = { viewModel.onEvent(SettingsUiEvent.ConfirmResetBaseline) }
        )
    }
    if (st.showResetPaperDialog) {
        ConfirmActionDialog(
            title = s.confirmResetPaperTitle, body = s.confirmResetPaperBody,
            confirmText = s.confirm, confirmColor = BotColors.Loss,
            onDismiss = { viewModel.onEvent(SettingsUiEvent.DismissResetPaper) },
            onConfirm = { viewModel.onEvent(SettingsUiEvent.ConfirmResetPaper) }
        )
    }

    val tabs = listOf(
        Triple(SettingsTab.GENERAL, s.tabGeneral, Icons.Filled.Tune),
        Triple(SettingsTab.STRATEGY, s.tabStrategy, Icons.Filled.Bolt),
        Triple(SettingsTab.RISK_AI, s.tabRiskAi, Icons.Filled.Shield),
        Triple(SettingsTab.API_SAFETY, s.tabApiSafety, Icons.Filled.Lock)
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BotColors.Background)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = BotColors.Accent)
                    }
                }
                Text(s.settingsTitle, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
            Icon(Icons.Filled.Settings, contentDescription = null, tint = BotColors.Accent, modifier = Modifier.padding(end = 6.dp).size(22.dp))
        }

        st.statusMessage?.let { msg ->
            QuantCard(
                borderColor = if (st.statusIsError) BotColors.Loss else BotColors.Profit,
                containerColor = if (st.statusIsError) BotColors.LossSoft else BotColors.ProfitSoft
            ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(msg, fontSize = 12.sp, color = if (st.statusIsError) BotColors.Loss else BotColors.Profit, modifier = Modifier.weight(1f))
                    IconButton(onClick = { viewModel.onEvent(SettingsUiEvent.DismissStatus) }) {
                        Icon(Icons.Filled.Close, contentDescription = "Dismiss status", tint = BotColors.TextSecondary, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        val configWarnings = st.config.validateConstraints()
        if (configWarnings.isNotEmpty()) {
            QuantCard(
                borderColor = BotColors.Warning,
                containerColor = BotColors.WarningSoft
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    configWarnings.forEach { warning ->
                        Text("• $warning", fontSize = 12.sp, color = BotColors.Warning)
                    }
                }
            }
        }

        SettingsTabSelector(
            selected = st.selectedTab,
            items = tabs,
            onSelect = { viewModel.onEvent(SettingsUiEvent.SelectTab(it)) }
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when (st.selectedTab) {
                SettingsTab.GENERAL -> SettingsGeneralTab(s = s, st = st, onEvent = viewModel::onEvent)
                SettingsTab.STRATEGY -> SettingsStrategyTab(s = s, st = st, onEvent = viewModel::onEvent)
                SettingsTab.RISK_AI -> SettingsRiskAiTab(s = s, st = st, onEvent = viewModel::onEvent)
                SettingsTab.API_SAFETY -> SettingsApiSafetyTab(s = s, st = st, onEvent = viewModel::onEvent)
            }
            Row(modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                SettingsInlineCheckBadge(s.savedAuto, BotColors.Profit)
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

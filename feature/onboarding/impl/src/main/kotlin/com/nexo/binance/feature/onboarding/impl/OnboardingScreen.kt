package com.nexo.binance.feature.onboarding.impl

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.designsystem.components.QuantCard
import com.nexo.binance.core.designsystem.components.StatusPill
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import com.nexo.binance.feature.onboarding.api.OnboardingEffect
import com.nexo.binance.feature.onboarding.api.OnboardingUiEvent
import com.nexo.binance.feature.onboarding.api.OnboardingUiState
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class OnboardingViewModel(
    private val runtime: BotRuntimeManager
) : ViewModel() {
    private val _state = MutableStateFlow(OnboardingUiState())
    val state: StateFlow<OnboardingUiState> = _state.asStateFlow()

    private val _effects = Channel<OnboardingEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    init {
        viewModelScope.launch {
            runtime.snapshot.collect { snap ->
                _state.update {
                    it.copy(
                        timeSynced = snap.timeSynced,
                        timeOffsetMs = snap.timeOffsetMs
                    )
                }
            }
        }
    }

    fun onEvent(event: OnboardingUiEvent) {
        when (event) {
            is OnboardingUiEvent.RefreshSystemChecks -> _state.update {
                it.copy(
                    notificationGranted = event.notifGranted,
                    batteryUnrestricted = event.batteryUnrestricted
                )
            }
            OnboardingUiEvent.RecheckTimeSync -> viewModelScope.launch {
                _state.update { it.copy(isCheckingTime = true) }
                runtime.syncTimeAndCheckNetwork()
                _state.update { it.copy(isCheckingTime = false) }
            }
            is OnboardingUiEvent.SetRiskAcknowledged -> _state.update {
                it.copy(riskAcknowledged = event.checked)
            }
            OnboardingUiEvent.EnterApp -> viewModelScope.launch {
                runtime.prefs.setOnboardingDone(true)
                _effects.send(OnboardingEffect.NavigateToDashboard)
            }
        }
    }
}

@Composable
fun OnboardingScreen(
    viewModel: OnboardingViewModel,
    onDone: () -> Unit
) {
    val s = LocalBotStrings.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    fun refreshChecks() {
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        val pm = context.getSystemService(PowerManager::class.java)
        val batteryOk = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
        viewModel.onEvent(OnboardingUiEvent.RefreshSystemChecks(notifOk, batteryOk))
    }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshChecks()
    }

    LaunchedEffect(Unit) {
        refreshChecks()
        viewModel.effects.collect { eff ->
            if (eff is OnboardingEffect.NavigateToDashboard) onDone()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF0A161A), BotColors.Background, BotColors.Background)
                )
            )
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(12.dp))
        Box(
            modifier = Modifier
                .size(74.dp)
                .clip(CircleShape)
                .background(BotColors.ProfitSoft),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.VerifiedUser,
                contentDescription = s.setupTitle,
                tint = BotColors.Profit,
                modifier = Modifier.size(40.dp)
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(s.setupTitle, style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text(s.setupSubtitle, style = MaterialTheme.typography.bodyMedium, color = BotColors.TextSecondary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(20.dp))

        PermissionCard(
            icon = Icons.Filled.Notifications,
            iconTint = if (state.notificationGranted) BotColors.Profit else BotColors.Warning,
            title = s.permNotifications,
            desc = s.permNotificationsDesc,
            trailing = {
                if (state.notificationGranted) {
                    StatusPill(s.permGranted, BotColors.Profit)
                } else {
                    Button(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = BotColors.Warning)
                    ) { Text(s.permGrantBtn, color = BotColors.Background, fontSize = 12.sp) }
                }
            }
        )
        Spacer(Modifier.height(12.dp))

        PermissionCard(
            icon = Icons.Filled.BatteryChargingFull,
            iconTint = if (state.batteryUnrestricted) BotColors.Profit else BotColors.Warning,
            title = s.permBattery,
            desc = s.permBatteryDesc,
            trailing = {
                if (state.batteryUnrestricted) {
                    StatusPill(s.permUnrestricted, BotColors.Profit)
                } else {
                    Column(horizontalAlignment = Alignment.End) {
                        Text(s.permBatteryNeeded, fontSize = 10.sp, color = BotColors.Warning, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Button(
                            onClick = {
                                runCatching {
                                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                        data = Uri.parse("package:${context.packageName}")
                                    }
                                    context.startActivity(intent)
                                }.onFailure {
                                    runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = BotColors.Warning)
                        ) { Text(s.permBatteryAction, color = BotColors.Background, fontSize = 11.sp) }
                    }
                }
            }
        )
        Spacer(Modifier.height(12.dp))

        PermissionCard(
            icon = Icons.Filled.Wifi,
            iconTint = BotColors.Accent,
            title = s.permNetwork,
            desc = s.permNetworkDesc,
            trailing = {
                Column(horizontalAlignment = Alignment.End) {
                    StatusPill(
                        label = if (state.timeSynced) s.permTimeSynced else s.permTimePending,
                        color = if (state.timeSynced) BotColors.Profit else BotColors.Accent
                    )
                    if (state.timeSynced) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "${if (state.timeOffsetMs >= 0) "+" else ""}${state.timeOffsetMs}ms",
                            fontSize = 10.sp,
                            fontFamily = MonoFontFamily,
                            color = BotColors.TextSecondary
                        )
                    }
                }
            }
        )
        Spacer(Modifier.height(14.dp))

        QuantCard(
            borderColor = BotColors.Warning.copy(alpha = 0.55f),
            containerColor = BotColors.SurfaceElevated
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Warning, null, tint = BotColors.Warning, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text(s.riskAckTitle, style = MaterialTheme.typography.titleMedium, color = BotColors.Warning)
            }
            Spacer(Modifier.height(6.dp))
            Text(s.riskAckDesc, style = MaterialTheme.typography.bodySmall, color = BotColors.TextSecondary)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = state.riskAcknowledged,
                    onCheckedChange = { viewModel.onEvent(OnboardingUiEvent.SetRiskAcknowledged(it)) },
                    colors = CheckboxDefaults.colors(checkedColor = BotColors.Profit, uncheckedColor = BotColors.TextMuted)
                )
                Text(s.riskAckCheck, style = MaterialTheme.typography.bodySmall, color = BotColors.TextPrimary)
            }
            Spacer(Modifier.height(6.dp))
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                StatusPill(s.defaultPaperPill, BotColors.Accent, BotColors.AccentSoft)
            }
        }

        Spacer(Modifier.height(20.dp))
        Button(
            onClick = { viewModel.onEvent(OnboardingUiEvent.EnterApp) },
            enabled = state.riskAcknowledged,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = BotColors.Profit,
                disabledContainerColor = BotColors.ProfitSoft
            )
        ) {
            Icon(Icons.AutoMirrored.Filled.Login, null, tint = BotColors.Background)
            Spacer(Modifier.width(8.dp))
            Text(s.enterApp, color = BotColors.Background, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = {
                refreshChecks()
                viewModel.onEvent(OnboardingUiEvent.RecheckTimeSync)
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, BotColors.BorderStrong)
        ) {
            Icon(Icons.Filled.Refresh, null, tint = BotColors.TextSecondary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(s.recheckStatus, color = BotColors.TextPrimary)
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun PermissionCard(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    desc: String,
    trailing: @Composable () -> Unit
) {
    QuantCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = iconTint.copy(alpha = 0.14f),
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(22.dp))
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = BotColors.TextPrimary)
                Text(desc, style = MaterialTheme.typography.bodySmall, color = BotColors.TextSecondary)
            }
            trailing()
        }
    }
}

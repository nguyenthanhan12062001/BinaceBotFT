package com.nexo.binance.feature.onboarding.api

object OnboardingRoute {
    const val ROUTE = "onboarding"
}

data class OnboardingUiState(
    val notificationGranted: Boolean = false,
    val batteryUnrestricted: Boolean = false,
    val timeSynced: Boolean = false,
    val timeOffsetMs: Long = 0L,
    val isCheckingTime: Boolean = false,
    val riskAcknowledged: Boolean = false
)

sealed interface OnboardingUiEvent {
    data class RefreshSystemChecks(val notifGranted: Boolean, val batteryUnrestricted: Boolean) : OnboardingUiEvent
    data object RecheckTimeSync : OnboardingUiEvent
    data class SetRiskAcknowledged(val checked: Boolean) : OnboardingUiEvent
    data object EnterApp : OnboardingUiEvent
}

sealed interface OnboardingEffect {
    data object NavigateToDashboard : OnboardingEffect
}

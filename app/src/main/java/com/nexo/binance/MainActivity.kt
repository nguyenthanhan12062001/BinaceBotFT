package com.nexo.binance

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import com.nexo.binance.core.designsystem.i18n.LocalBotStrings
import com.nexo.binance.core.designsystem.i18n.stringsFor
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.BotFTTheme
import com.nexo.binance.core.model.AppLanguage
import com.nexo.binance.core.model.BotConfig
import com.nexo.binance.core.service.BotForegroundService
import com.nexo.binance.ui.overlay.AiControlCenterSheet
import com.nexo.binance.ui.overlay.AiOverlayShellHost
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nexo.binance.feature.backtest.api.BacktestRoute
import com.nexo.binance.feature.backtest.impl.BacktestScreen
import com.nexo.binance.feature.backtest.impl.BacktestViewModel
import com.nexo.binance.feature.chart.api.ChartRoute
import com.nexo.binance.feature.chart.api.ChartUiEvent
import com.nexo.binance.feature.chart.impl.ChartScreen
import com.nexo.binance.feature.chart.impl.ChartViewModel
import com.nexo.binance.feature.dashboard.api.DashboardRoute
import com.nexo.binance.feature.dashboard.impl.DashboardScreen
import com.nexo.binance.feature.dashboard.impl.DashboardViewModel
import com.nexo.binance.feature.history.api.HistoryRoute
import com.nexo.binance.feature.history.impl.HistoryScreen
import com.nexo.binance.feature.history.impl.HistoryViewModel
import com.nexo.binance.feature.logs.api.LogsRoute
import com.nexo.binance.feature.logs.impl.LogsScreen
import com.nexo.binance.feature.logs.impl.LogsViewModel
import com.nexo.binance.feature.onboarding.api.OnboardingRoute
import com.nexo.binance.feature.onboarding.impl.OnboardingScreen
import com.nexo.binance.feature.onboarding.impl.OnboardingViewModel
import com.nexo.binance.feature.positions.api.PositionsRoute
import com.nexo.binance.feature.positions.impl.PositionsScreen
import com.nexo.binance.feature.positions.impl.PositionsViewModel
import com.nexo.binance.feature.settings.api.SettingsRoute
import com.nexo.binance.feature.settings.impl.SettingsScreen
import com.nexo.binance.feature.settings.impl.SettingsViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )

        val runtime = (application as BotApplication).container.runtime

        setContent {
            val language by runtime.languageFlow.collectAsStateWithLifecycle(initialValue = AppLanguage.SYSTEM)
            val onboardingDone by runtime.onboardingDoneFlow.collectAsStateWithLifecycle(initialValue = null)
            val strings = remember(language) { stringsFor(language) }

            BotFTTheme {
                CompositionLocalProvider(LocalBotStrings provides strings) {
                    val done = onboardingDone
                    if (done == null) {
                        Box(modifier = Modifier.fillMaxSize().background(BotColors.Background))
                    } else {
                        BotFTRootShell(
                            runtime = runtime,
                            startOnOnboarding = !done,
                            onServiceToggle = { start ->
                                if (start) {
                                    BotForegroundService.start(this@MainActivity)
                                } else {
                                    BotForegroundService.stop(this@MainActivity)
                                }
                            },
                            onShareText = { filename, content -> sharePlainText(filename, content) }
                        )
                    }
                }
            }
        }
    }

    private fun sharePlainText(filename: String, content: String) {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = if (filename.endsWith(".csv", ignoreCase = true)) "text/csv" else "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, filename)
            putExtra(Intent.EXTRA_TEXT, content)
        }
        startActivity(Intent.createChooser(sendIntent, filename))
    }
}

private inline fun <reified VM : ViewModel> runtimeFactory(
    runtime: BotRuntimeManager,
    crossinline create: (BotRuntimeManager) -> VM
): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = create(runtime) as T
}

@Composable
private fun BotFTRootShell(
    runtime: BotRuntimeManager,
    startOnOnboarding: Boolean,
    onServiceToggle: (Boolean) -> Unit,
    onShareText: (String, String) -> Unit
) {
    val s = LocalBotStrings.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    var showAiCenter by remember { mutableStateOf(false) }
    val chartVm: ChartViewModel = viewModel(factory = runtimeFactory(runtime) { ChartViewModel(it) })
    val cfg by runtime.configFlow.collectAsStateWithLifecycle(initialValue = BotConfig())
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, runtime) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> runtime.setUiVisible(true)
                Lifecycle.Event.ON_STOP -> runtime.setUiVisible(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            runtime.setUiVisible(true)
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runtime.setUiVisible(false)
        }
    }
    LaunchedEffect(currentRoute) { runtime.control.activeScreenName = currentRoute ?: "Dashboard" }
    val startDestination = if (startOnOnboarding) OnboardingRoute.ROUTE else DashboardRoute.ROUTE

    fun navigateTab(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val showBottomBar = currentRoute != null && currentRoute != OnboardingRoute.ROUTE

    Scaffold(
        containerColor = BotColors.Background,
        contentWindowInsets = WindowInsets.statusBars,
        bottomBar = {
            if (showBottomBar) {
                NavigationBar(
                    containerColor = BotColors.Surface,
                    contentColor = BotColors.TextPrimary,
                    tonalElevation = 0.dp,
                    modifier = Modifier.navigationBarsPadding()
                ) {
                    val itemColors = NavigationBarItemDefaults.colors(
                        selectedIconColor = BotColors.Accent,
                        selectedTextColor = BotColors.Accent,
                        unselectedIconColor = BotColors.TextSecondary,
                        unselectedTextColor = BotColors.TextSecondary,
                        indicatorColor = BotColors.Accent.copy(alpha = 0.14f)
                    )

                    NavigationBarItem(
                        selected = currentRoute == DashboardRoute.ROUTE || currentRoute == PositionsRoute.ROUTE,
                        onClick = { navigateTab(DashboardRoute.ROUTE) },
                        icon = { Icon(Icons.Filled.Dashboard, contentDescription = s.navDashboard) },
                        label = { Text(s.navDashboard, fontSize = 11.sp, maxLines = 1) },
                        colors = itemColors,
                        modifier = Modifier.testTag("nav_dashboard")
                    )
                    NavigationBarItem(
                        selected = currentRoute == ChartRoute.ROUTE,
                        onClick = { navigateTab(ChartRoute.ROUTE) },
                        icon = { Icon(Icons.AutoMirrored.Filled.ShowChart, contentDescription = s.navChart) },
                        label = { Text(s.navChart, fontSize = 11.sp, maxLines = 1) },
                        colors = itemColors,
                        modifier = Modifier.testTag("nav_chart")
                    )
                    NavigationBarItem(
                        selected = currentRoute == HistoryRoute.ROUTE || currentRoute == BacktestRoute.ROUTE || currentRoute == LogsRoute.ROUTE,
                        onClick = { navigateTab(HistoryRoute.ROUTE) },
                        icon = { Icon(Icons.Filled.History, contentDescription = s.navHistory) },
                        label = { Text(s.navHistory, fontSize = 11.sp, maxLines = 1) },
                        colors = itemColors,
                        modifier = Modifier.testTag("nav_history")
                    )
                    NavigationBarItem(
                        selected = currentRoute == SettingsRoute.ROUTE,
                        onClick = { navigateTab(SettingsRoute.ROUTE) },
                        icon = { Icon(Icons.Filled.Settings, contentDescription = s.navSettings) },
                        label = { Text(s.navSettings, fontSize = 11.sp, maxLines = 1) },
                        colors = itemColors,
                        modifier = Modifier.testTag("nav_settings")
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(BotColors.Background)
                .padding(innerPadding)
        ) {
            NavHost(
                navController = navController,
                startDestination = startDestination
            ) {
                composable(OnboardingRoute.ROUTE) {
                    val vm: OnboardingViewModel = viewModel(factory = runtimeFactory(runtime) { OnboardingViewModel(it) })
                    OnboardingScreen(
                        viewModel = vm,
                        onDone = {
                            navController.navigate(DashboardRoute.ROUTE) {
                                popUpTo(OnboardingRoute.ROUTE) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    )
                }
                composable(DashboardRoute.ROUTE) {
                    val vm: DashboardViewModel = viewModel(factory = runtimeFactory(runtime) { DashboardViewModel(it) })
                    DashboardScreen(
                        viewModel = vm,
                        onRequestService = onServiceToggle,
                        onOpenPositions = { navigateTab(PositionsRoute.ROUTE) },
                        onOpenLogs = { navigateTab(LogsRoute.ROUTE) },
                        onOpenSettings = { navigateTab(SettingsRoute.ROUTE) },
                        onOpenChart = { sym ->
                            chartVm.onEvent(ChartUiEvent.SelectSymbol(sym))
                            navigateTab(ChartRoute.ROUTE)
                        },
                        onOpenAiCenter = { showAiCenter = true }
                    )
                }
                composable(ChartRoute.ROUTE) {
                    ChartScreen(
                        viewModel = chartVm,
                        onOpenSettings = { navigateTab(SettingsRoute.ROUTE) }
                    )
                }
                composable(PositionsRoute.ROUTE) {
                    val vm: PositionsViewModel = viewModel(factory = runtimeFactory(runtime) { PositionsViewModel(it) })
                    PositionsScreen(viewModel = vm)
                }
                composable(HistoryRoute.ROUTE) {
                    val vm: HistoryViewModel = viewModel(factory = runtimeFactory(runtime) { HistoryViewModel(it) })
                    HistoryScreen(
                        viewModel = vm,
                        onExportText = onShareText,
                        onOpenBacktest = { navigateTab(BacktestRoute.ROUTE) },
                        onOpenLogs = { navigateTab(LogsRoute.ROUTE) }
                    )
                }
                composable(BacktestRoute.ROUTE) {
                    val vm: BacktestViewModel = viewModel(factory = runtimeFactory(runtime) { BacktestViewModel(it) })
                    BacktestScreen(viewModel = vm)
                }
                composable(LogsRoute.ROUTE) {
                    val vm: LogsViewModel = viewModel(factory = runtimeFactory(runtime) { LogsViewModel(it) })
                    LogsScreen(viewModel = vm, onExportText = onShareText)
                }
                composable(SettingsRoute.ROUTE) {
                    val vm: SettingsViewModel = viewModel(factory = runtimeFactory(runtime) { SettingsViewModel(it) })
                    SettingsScreen(
                        viewModel = vm,
                        onOpenPermissions = {
                            navController.navigate(OnboardingRoute.ROUTE) {
                                launchSingleTop = true
                            }
                        }
                    )
                }
            }
            if (showBottomBar && currentRoute != LogsRoute.ROUTE) {
                AiOverlayShellHost(
                    runtime = runtime,
                    cfg = cfg,
                    currentRoute = currentRoute,
                    onOpenControlCenter = { showAiCenter = true },
                    onOpenFullLogs = { navigateTab(LogsRoute.ROUTE) }
                )
            }
        }
    }

    if (showAiCenter) {
        AiControlCenterSheet(runtime = runtime, onDismiss = { showAiCenter = false })
    }
}


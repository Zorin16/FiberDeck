package app.fiberdeck.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fiberdeck.data.OtaCheckResult
import app.fiberdeck.data.ThemeMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FiberDeckApp(
    navRequest: NavRequest? = null,
    onNavConsumed: () -> Unit = {},
    viewModel: FiberViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsState()
    val darkTheme = when (state.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    // Tile/widget deep links.
    LaunchedEffect(navRequest) {
        if (navRequest != null) {
            viewModel.handleNavRequest(navRequest)
            onNavConsumed()
        }
    }
    // App-lock relock timing + stop live polling in background.
    val activity = LocalContext.current as? ComponentActivity
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> viewModel.appWentToBackground()
                Lifecycle.Event.ON_START -> viewModel.appCameToForeground()
                else -> Unit
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }

    FiberDeckTheme(darkTheme = darkTheme) {
        AnimatedContent(
            targetState = state.locked,
            transitionSpec = {
                fadeIn(tween(350)) togetherWith fadeOut(tween(250))
            },
            label = "lock",
        ) { locked ->
            if (locked) {
                LockScreen(onUnlocked = viewModel::unlockApp)
            } else {
                MainContent(state, viewModel)
            }
        }
        UpdateAvailableDialog(state, viewModel)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainContent(state: UiState, viewModel: FiberViewModel) {
    BackHandler(enabled = state.settingsOpen) { viewModel.closeSettings() }
    AnimatedContent(
        targetState = state.settingsOpen,
        transitionSpec = {
            val direction = if (targetState) 1 else -1
            (fadeIn(tween(300)) +
                slideInHorizontally(tween(300)) { direction * it / 6 })
                .togetherWith(
                    fadeOut(tween(200)) +
                        slideOutHorizontally(tween(300)) { -direction * it / 6 },
                )
        },
        label = "settings",
    ) { settingsOpen ->
        if (settingsOpen) {
            SettingsScreen(
                state = state,
                onBack = viewModel::closeSettings,
                onThemeMode = viewModel::setThemeMode,
                onAppLockEnabled = viewModel::setAppLockEnabled,
                onAlertsEnabled = viewModel::setAlertsEnabled,
                onAlertInterval = viewModel::setAlertInterval,
                onNotificationPermissionResult =
                    viewModel::refreshNotificationPermission,
                onScheduleEnabled = { enabled ->
                    viewModel.saveSchedule(
                        state.scheduleConfig.copy(enabled = enabled),
                    )
                },
                onOpenWifiTab = {
                    viewModel.closeSettings()
                    viewModel.selectTab(MainTab.WIFI)
                },
                onPrepareDiagnostics = viewModel::prepareFullDiagnostics,
                onClearActionLog = viewModel::clearActionLog,
                onAutoSendLogs = viewModel::setAutoSendLogs,
                onCheckUpdates = { viewModel.checkForUpdates(manual = true) },
                onDownloadUpdate = viewModel::downloadUpdate,
                onInstallUpdate = viewModel::installUpdate,
                onDismissMessage = viewModel::dismissActionMessage,
            )
        } else {
            MainScaffold(state, viewModel)
        }
    }
}

@Composable
private fun UpdateAvailableDialog(state: UiState, viewModel: FiberViewModel) {
    val update = state.ota.result as? OtaCheckResult.UpdateAvailable
    if (update == null || state.updateBannerDismissed ||
        state.settingsOpen || state.locked
    ) {
        return
    }
    AlertDialog(
        onDismissRequest = viewModel::dismissUpdateBanner,
        title = { Text("FiberDeck ${update.latestVersion} available") },
        text = {
            Text(
                "You have ${update.currentVersion}. Open Settings to " +
                    "download and install the update.",
            )
        },
        confirmButton = {
            Button(onClick = {
                viewModel.dismissUpdateBanner()
                viewModel.openSettings()
            }) { Text("View update") }
        },
        dismissButton = {
            TextButton(onClick = viewModel::dismissUpdateBanner) {
                Text("Later")
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScaffold(state: UiState, viewModel: FiberViewModel) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        AnimatedContent(
            targetState = state.screen,
            transitionSpec = {
                (fadeIn(tween(350)) + slideInHorizontally(tween(350)) { it / 6 })
                    .togetherWith(
                        fadeOut(tween(250)) + slideOutHorizontally(tween(350)) { -it / 6 },
                    )
            },
            label = "screen",
        ) { screen ->
            when (screen) {
                UiState.Screen.LOGIN -> LoginScreen(
                    state = state,
                    onConnect = viewModel::connect,
                    onDismissError = viewModel::clearError,
                    onForgetProfile = viewModel::forgetSavedProfile,
                )
                UiState.Screen.MAIN -> {
                    val detailOpen = state.selectedDevice != null
                    // Back: device detail -> devices list -> dashboard ->
                    // system (exit). Each level has its own handler.
                    BackHandler(enabled = detailOpen) {
                        viewModel.closeDevice()
                    }
                    BackHandler(
                        enabled = !detailOpen && state.tab != MainTab.DASHBOARD,
                    ) {
                        viewModel.selectTab(MainTab.DASHBOARD)
                    }
                    Scaffold(
                        topBar = {
                            TopAppBar(
                                title = {
                                    AnimatedContent(
                                        targetState = if (detailOpen) {
                                            state.selectedMac?.let { mac ->
                                                state.profiles[mac]?.customName
                                            } ?: state.selectedDevice?.displayName
                                                ?: "Device"
                                        } else {
                                            "FiberDeck"
                                        },
                                        transitionSpec = {
                                            fadeIn(tween(250)) togetherWith
                                                fadeOut(tween(150))
                                        },
                                        label = "topBarTitle",
                                    ) { title ->
                                        Column {
                                            Text(
                                                title,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                            )
                                            Text(
                                                if (detailOpen) {
                                                    state.selectedDevice?.macAddress
                                                        ?: state.host
                                                } else {
                                                    state.host
                                                },
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme
                                                    .onSurfaceVariant,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                },
                                navigationIcon = {
                                    AnimatedVisibility(
                                        visible = detailOpen,
                                        enter = fadeIn(tween(250)) +
                                            slideInHorizontally(tween(250)) { -it / 2 },
                                        exit = fadeOut(tween(200)) +
                                            slideOutHorizontally(tween(200)) { -it / 2 },
                                    ) {
                                        IconButton(onClick = viewModel::closeDevice) {
                                            Icon(
                                                Icons.AutoMirrored.Rounded.ArrowBack,
                                                contentDescription = "Back to devices",
                                            )
                                        }
                                    }
                                },
                                actions = {
                                    IconButton(onClick = viewModel::openSettings) {
                                        Icon(
                                            Icons.Rounded.Settings,
                                            contentDescription = "Settings",
                                        )
                                    }
                                    IconButton(
                                        onClick = viewModel::refresh,
                                        enabled = !state.refreshing && !state.connecting,
                                    ) {
                                        if (state.refreshing) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.padding(2.dp),
                                                strokeWidth = 2.5.dp,
                                            )
                                        } else {
                                            Icon(
                                                Icons.Rounded.Refresh,
                                                contentDescription = "Refresh",
                                            )
                                        }
                                    }
                                    IconButton(onClick = viewModel::disconnect) {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.Logout,
                                            contentDescription = "Disconnect",
                                        )
                                    }
                                },
                            )
                        },
                        bottomBar = {
                            AnimatedVisibility(
                                visible = !detailOpen,
                                enter = fadeIn(tween(250)) + expandVertically(tween(250)),
                                exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
                            ) {
                                NavigationBar {
                                    NavigationBarItem(
                                        selected = state.tab == MainTab.DASHBOARD,
                                        onClick = { viewModel.selectTab(MainTab.DASHBOARD) },
                                        icon = {
                                            Icon(
                                                Icons.Rounded.Dashboard,
                                                contentDescription = null,
                                            )
                                        },
                                        label = { Text("Dashboard") },
                                    )
                                    NavigationBarItem(
                                        selected = state.tab == MainTab.DEVICES,
                                        onClick = { viewModel.selectTab(MainTab.DEVICES) },
                                        icon = {
                                            Icon(
                                                Icons.Rounded.Devices,
                                                contentDescription = null,
                                            )
                                        },
                                        label = { Text("Devices") },
                                    )
                                    NavigationBarItem(
                                        selected = state.tab == MainTab.WIFI,
                                        onClick = { viewModel.selectTab(MainTab.WIFI) },
                                        icon = {
                                            Icon(
                                                Icons.Rounded.Wifi,
                                                contentDescription = null,
                                            )
                                        },
                                        label = { Text("Wi-Fi") },
                                    )
                                    NavigationBarItem(
                                        selected = state.tab == MainTab.TRAFFIC,
                                        onClick = { viewModel.selectTab(MainTab.TRAFFIC) },
                                        icon = {
                                            Icon(
                                                Icons.AutoMirrored.Rounded.ShowChart,
                                                contentDescription = null,
                                            )
                                        },
                                        label = { Text("Traffic") },
                                    )
                                    NavigationBarItem(
                                        selected = state.tab == MainTab.ROUTER,
                                        onClick = { viewModel.selectTab(MainTab.ROUTER) },
                                        icon = {
                                            Icon(
                                                Icons.Rounded.Router,
                                                contentDescription = null,
                                            )
                                        },
                                        label = { Text("Router") },
                                    )
                                }
                            }
                        },
                    ) { padding ->
                        Column(
                            Modifier
                                .fillMaxSize()
                                .padding(padding),
                        ) {
                            ErrorBanner(
                                state.error,
                                viewModel::clearError,
                                Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                            )
                            val snapshot = state.snapshot
                            if (snapshot == null) {
                                Box(
                                    Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator()
                                }
                            } else {
                                AnimatedContent(
                                    targetState = detailOpen,
                                    transitionSpec = {
                                        val direction = if (targetState) 1 else -1
                                        (fadeIn(tween(300)) +
                                            slideInHorizontally(tween(300)) {
                                                direction * it / 6
                                            }).togetherWith(
                                            fadeOut(tween(200)) +
                                                slideOutHorizontally(tween(300)) {
                                                    -direction * it / 6
                                                },
                                        )
                                    },
                                    label = "detail",
                                ) { showDetail ->
                                    if (showDetail) {
                                        DeviceDetailScreen(
                                            state = state,
                                            onRefreshControls = viewModel::loadControlState,
                                            onSaveProfile = viewModel::saveDeviceProfile,
                                            onMacBlocked = viewModel::setMacBlocked,
                                            onInternetBlocked = viewModel::setInternetBlocked,
                                            onAddReservation = viewModel::addReservation,
                                            onEditReservation = viewModel::editReservation,
                                            onDeleteReservation = viewModel::deleteReservation,
                                            onWake = viewModel::wakeOnLan,
                                            onDismissMessage = viewModel::dismissActionMessage,
                                        )
                                    } else {
                                        AnimatedContent(
                                            targetState = state.tab,
                                            transitionSpec = {
                                                val direction =
                                                    if (targetState.ordinal >=
                                                        initialState.ordinal
                                                    ) {
                                                        1
                                                    } else {
                                                        -1
                                                    }
                                                (fadeIn(tween(300)) +
                                                    slideInHorizontally(tween(300)) {
                                                        direction * it / 8
                                                    }).togetherWith(
                                                    fadeOut(tween(200)) +
                                                        slideOutHorizontally(tween(300)) {
                                                            -direction * it / 8
                                                        },
                                                )
                                            },
                                            label = "tab",
                                        ) { tab ->
                                            when (tab) {
                                                MainTab.DASHBOARD ->
                                                    DashboardScreen(
                                                        snapshot,
                                                        state.host,
                                                        state.traffic,
                                                        state.dashboardLive,
                                                        viewModel::startDashboardLive,
                                                        viewModel::stopDashboardLive,
                                                    )
                                                MainTab.DEVICES -> DevicesScreen(
                                                    state = state,
                                                    onOpenDevice = viewModel::openDevice,
                                                    onDismissNewDevices =
                                                        viewModel::dismissNewDevices,
                                                    onAlertsEnabled =
                                                        viewModel::setAlertsEnabled,
                                                    onAlertInterval =
                                                        viewModel::setAlertInterval,
                                                    onNotificationPermissionResult =
                                                        viewModel::refreshNotificationPermission,
                                                )
                                                MainTab.WIFI -> WifiScreen(
                                                    state = state,
                                                    onLoadWifi = {
                                                        viewModel.loadWifiState()
                                                    },
                                                    onRefreshWifi = {
                                                        viewModel.loadWifiState(
                                                            force = true,
                                                        )
                                                    },
                                                    onApplySsid =
                                                        viewModel::applySsidChanges,
                                                    onRadioEnabled =
                                                        viewModel::setRadioEnabled,
                                                    onChannel =
                                                        viewModel::setWifiChannel,
                                                    onAdvanced =
                                                        viewModel::setWifiAdvanced,
                                                    onScan = viewModel::scanChannels,
                                                    onParentalEnabled =
                                                        viewModel::setParentalEnabled,
                                                    onSaveSchedule =
                                                        viewModel::saveSchedule,
                                                    onDismissMessage =
                                                        viewModel::dismissActionMessage,
                                                )
                                                MainTab.TRAFFIC -> TrafficScreen(
                                                    state = state,
                                                    onStartPolling =
                                                        viewModel::startTrafficPolling,
                                                    onStopPolling =
                                                        viewModel::stopTrafficPolling,
                                                    onProbe = viewModel::probeTraffic,
                                                    onResume = viewModel::resumeTraffic,
                                                    onSelectCounter =
                                                        viewModel::selectCounter,
                                                    onClearUsage =
                                                        viewModel::clearUsageHistory,
                                                    onStartSpeed =
                                                        viewModel::startSpeedTest,
                                                    onCancelSpeed =
                                                        viewModel::cancelSpeedTest,
                                                    onStartPing = viewModel::startPing,
                                                    onStopPing = viewModel::stopPing,
                                                    onDismissMessage =
                                                        viewModel::dismissActionMessage,
                                                )
                                                MainTab.ROUTER -> RouterScreen(
                                                    state = state,
                                                    onLoadActions = {
                                                        viewModel
                                                            .loadRouterActionsState()
                                                    },
                                                    onRefreshActions = {
                                                        viewModel
                                                            .loadRouterActionsState(
                                                                force = true,
                                                            )
                                                    },
                                                    onReboot = viewModel::rebootRouter,
                                                    onDismissRebootPhase =
                                                        viewModel::dismissRebootPhase,
                                                    onChangeLoginPassword =
                                                        viewModel::changeLoginPassword,
                                                    onUpdateSavedProfilePassword =
                                                        viewModel::
                                                            updateSavedProfilePassword,
                                                    onDismissMessage =
                                                        viewModel::dismissActionMessage,
                                                    rebootConfirmRequested =
                                                        state.rebootConfirmRequested,
                                                    onConsumeRebootConfirm =
                                                        viewModel::consumeRebootConfirm,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

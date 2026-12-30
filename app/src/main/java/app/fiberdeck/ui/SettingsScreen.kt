package app.fiberdeck.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fiberdeck.BuildConfig
import app.fiberdeck.data.ActionLogLogic
import app.fiberdeck.data.AppLock
import app.fiberdeck.data.FeatureHealth
import app.fiberdeck.data.LogUploadConfig
import app.fiberdeck.data.OtaCheckResult
import app.fiberdeck.data.OtaConfig
import app.fiberdeck.data.ThemeMode
import app.fiberdeck.router.PageResult

/**
 * Settings (Batch 4): theme, biometric app lock, background-check
 * toggles (also surfaced where they live), OTA updates, about.
 *
 * Language: English only for now. The UI strings are not yet extracted
 * to resources, so an Urdu toggle would ship half-translated — it is
 * deliberately not offered until it can be done completely.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: UiState,
    onBack: () -> Unit,
    onThemeMode: (ThemeMode) -> Unit,
    onAppLockEnabled: (Boolean) -> Unit,
    onAlertsEnabled: (Boolean) -> Unit,
    onAlertInterval: (Int) -> Unit,
    onNotificationPermissionResult: () -> Unit,
    onScheduleEnabled: (Boolean) -> Unit,
    onOpenWifiTab: () -> Unit,
    onCheckUpdates: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onDismissMessage: () -> Unit = {},
    onPrepareDiagnostics: () -> Unit = {},
    onClearActionLog: () -> Unit = {},
    onAutoSendLogs: (Boolean) -> Unit = {},
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "banner") {
                ActionMessageBanner(
                        state.actionMessage, onDismissMessage,
                        reportText = state.fullDiagnostics,
                    )
            }
            item(key = "appearance") {
                SectionCard("Appearance") {
                    Text(
                        "Theme",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(8.dp))
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        val modes = listOf(
                            ThemeMode.SYSTEM to "System",
                            ThemeMode.LIGHT to "Light",
                            ThemeMode.DARK to "Dark",
                        )
                        modes.forEachIndexed { index, (mode, label) ->
                            SegmentedButton(
                                selected = state.themeMode == mode,
                                onClick = { onThemeMode(mode) },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = index, count = modes.size,
                                ),
                            ) { Text(label) }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Material You dynamic color follows your wallpaper " +
                            "on Android 12+.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item(key = "lock") {
                AppLockCard(state, onAppLockEnabled)
            }
            item(key = "background") {
                BackgroundCard(
                    state = state,
                    onAlertsEnabled = onAlertsEnabled,
                    onAlertInterval = onAlertInterval,
                    onNotificationPermissionResult =
                        onNotificationPermissionResult,
                    onScheduleEnabled = onScheduleEnabled,
                    onOpenWifiTab = onOpenWifiTab,
                )
            }
            item(key = "updates") {
                UpdatesCard(
                    state = state,
                    onCheckUpdates = onCheckUpdates,
                    onDownloadUpdate = onDownloadUpdate,
                    onInstallUpdate = onInstallUpdate,
                )
            }
            item(key = "language") {
                SectionCard("Language") {
                    InfoRow("App language", "English")
                    Text(
                        "An Urdu option is planned, but it will only " +
                            "ship when the whole app can be translated " +
                            "properly — not half-translated.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item(key = "diagnostics") {
                DiagnosticsCard(
                    state = state,
                    onPrepareDiagnostics = onPrepareDiagnostics,
                    onClearActionLog = onClearActionLog,
                    onAutoSendLogs = onAutoSendLogs,
                )
            }
            item(key = "about") {
                SectionCard("About FiberDeck") {
                    InfoRow("Version", BuildConfig.VERSION_NAME)
                    InfoRow(
                        "Router",
                        (state.snapshot?.deviceInfo as? PageResult.Ok)
                            ?.value?.productName ?: "Huawei HG8245",
                    )
                    InfoRow("Gateway", state.host)
                    InfoRow("Updates from", "github.com/${OtaConfig.GITHUB_REPO}")
                    InfoRow("Made by", "Zayn Stark")
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "FiberDeck talks to the router's own web panel " +
                            "on your home network. There is no cloud and " +
                            "no remote access: control works only on " +
                            "home Wi-Fi, by design. The router password " +
                            "is stored encrypted on this phone only.\n\n" +
                            "Features the firmware does not expose are " +
                            "shown as unavailable with the reason — " +
                            "FiberDeck never invents router values.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun AppLockCard(state: UiState, onAppLockEnabled: (Boolean) -> Unit) {
    val context = LocalContext.current
    val availability = remember { AppLock.availability(context) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    SectionCard("App lock") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Biometric app lock",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Off by default. When on, FiberDeck asks for " +
                        "fingerprint/face (or device PIN) on open and " +
                        "after a minute in the background.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = state.appLockEnabled,
                enabled = !busy &&
                    (availability == AppLock.Availability.AVAILABLE ||
                        state.appLockEnabled),
                onCheckedChange = { enabled ->
                    busy = true
                    message = null
                    AppLock.authenticate(
                        context = context,
                        title = if (enabled) {
                            "Turn on app lock"
                        } else {
                            "Turn off app lock"
                        },
                        subtitle = "Confirm it's you",
                    ) { success, error ->
                        busy = false
                        if (success) {
                            onAppLockEnabled(enabled)
                            message = if (enabled) {
                                "App lock on. It applies from the next " +
                                    "time FiberDeck opens or returns " +
                                    "from the background."
                            } else {
                                "App lock off."
                            }
                        } else {
                            message = error
                                ?: "Not confirmed — app lock unchanged."
                        }
                    }
                },
            )
        }
        if (availability != AppLock.Availability.AVAILABLE &&
            !state.appLockEnabled
        ) {
            Spacer(Modifier.height(8.dp))
            Text(
                AppLock.unavailableReason(availability),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(
            visible = message != null,
            enter = fadeIn(tween(300)) + expandVertically(tween(300)),
            exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
        ) {
            Column {
                Spacer(Modifier.height(8.dp))
                Text(
                    message ?: "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun BackgroundCard(
    state: UiState,
    onAlertsEnabled: (Boolean) -> Unit,
    onAlertInterval: (Int) -> Unit,
    onNotificationPermissionResult: () -> Unit,
    onScheduleEnabled: (Boolean) -> Unit,
    onOpenWifiTab: () -> Unit,
) {
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { onNotificationPermissionResult() }

    SectionCard("Background checks") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "New-device alerts",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Periodic background check for never-seen devices " +
                        "(also on the Devices tab). Each check logs in " +
                        "once, which ends any other panel session.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = state.alertsEnabled,
                onCheckedChange = { enabled ->
                    onAlertsEnabled(enabled)
                    if (enabled && !state.notificationsAllowed &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ) {
                        permissionLauncher.launch(
                            Manifest.permission.POST_NOTIFICATIONS,
                        )
                    }
                },
            )
        }
        AnimatedVisibility(
            visible = state.alertsEnabled,
            enter = fadeIn(tween(300)) + expandVertically(tween(300)),
            exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
        ) {
            Column {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(15, 30, 60).forEach { minutes ->
                        FilterChip(
                            selected = state.alertIntervalMinutes == minutes,
                            onClick = { onAlertInterval(minutes) },
                            label = { Text("$minutes min") },
                        )
                    }
                }
                if (!state.notificationsAllowed) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Notifications are not allowed for FiberDeck, " +
                            "so alerts cannot be shown.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "App-side internet schedule",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Blocks selected devices' internet in a daily " +
                        "window, run from this phone (set up on the " +
                        "Wi-Fi tab). Phone must stay on home Wi-Fi.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = state.scheduleConfig.enabled,
                onCheckedChange = onScheduleEnabled,
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onOpenWifiTab) {
            Text("Schedule setup (Wi-Fi tab)")
        }
    }
}

@Composable
private fun UpdatesCard(
    state: UiState,
    onCheckUpdates: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onDismissMessage: () -> Unit = {},
) {
    val ota = state.ota
    SectionCard("App updates") {
        InfoRow("Installed version", BuildConfig.VERSION_NAME)
        AnimatedContent(
            targetState = ota.result,
            transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(180)) },
            label = "otaResult",
        ) { result ->
            Column {
                when (result) {
                    null -> Text(
                        "FiberDeck checks GitHub Releases automatically " +
                            "about once a day, and whenever you tap " +
                            "Check now.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    is OtaCheckResult.UpToDate -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Up to date — latest release is " +
                                "${result.latestVersion}.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    is OtaCheckResult.UpdateAvailable -> Column {
                        Text(
                            "FiberDeck ${result.latestVersion} is " +
                                "available (you have " +
                                "${result.currentVersion}).",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        result.apkSizeBytes?.let { size ->
                            Text(
                                "Download size ${formatBytes(size)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                        result.releaseNotes?.takeIf { it.isNotBlank() }
                            ?.let { notes ->
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    notes.take(600),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                    }
                    is OtaCheckResult.Failed -> Text(
                        result.reason,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = ota.downloading,
            enter = fadeIn(tween(300)) + expandVertically(tween(300)),
            exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
        ) {
            Column {
                Spacer(Modifier.height(12.dp))
                val progress = ota.downloadProgress
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Downloading… ${(progress * 100).toInt()}%",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        }
        AnimatedVisibility(
            visible = ota.message != null,
            enter = fadeIn(tween(300)) + expandVertically(tween(300)),
            exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
        ) {
            Column {
                Spacer(Modifier.height(10.dp))
                Text(
                    ota.message ?: "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onCheckUpdates,
                enabled = !ota.checking && !ota.downloading,
            ) {
                if (ota.checking) {
                    CircularProgressIndicator(
                        Modifier.size(18.dp), strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = null,
                        Modifier.size(18.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(if (ota.checking) "Checking…" else "Check now")
            }
            val update = ota.result as? OtaCheckResult.UpdateAvailable
            if (update != null && ota.downloadedVersion != update.latestVersion) {
                Button(
                    onClick = onDownloadUpdate,
                    enabled = !ota.downloading,
                ) {
                    Icon(
                        Icons.Rounded.Download,
                        contentDescription = null,
                        Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Download")
                }
            }
            if (ota.downloadedVersion != null) {
                Button(onClick = onInstallUpdate) {
                    Icon(
                        Icons.Rounded.InstallMobile,
                        contentDescription = null,
                        Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Install")
                }
            }
        }
    }
}


/**
 * Diagnostics (v1.7.0): per-feature health from the persistent
 * redacted action log, log viewer, one-tap share-sheet report.
 * No server/token — the user picks where the report goes.
 */
@Composable
private fun DiagnosticsCard(
    state: UiState,
    onPrepareDiagnostics: () -> Unit,
    onClearActionLog: () -> Unit,
    onAutoSendLogs: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    SectionCard("Diagnostics") {
        Text(
            "FiberDeck keeps a redacted log of every feature action " +
                "on this phone. If something fails, send one report " +
                "instead of copy-pasting: it carries feature health, " +
                "page recipes and the action log — never passwords, " +
                "cookies, tokens, MAC/IP addresses or Wi-Fi names.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        for (row in ActionLogLogic.health(state.actionLog)) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val (label, color) = when (row.health) {
                    FeatureHealth.WORKING ->
                        "Working" to MaterialTheme.colorScheme.primary
                    FeatureHealth.FAILING ->
                        "Failing" to MaterialTheme.colorScheme.error
                    FeatureHealth.NOT_TESTED ->
                        "Not tested" to
                            MaterialTheme.colorScheme.onSurfaceVariant
                }
                AnimatedContent(
                    targetState = label,
                    transitionSpec = {
                        fadeIn(tween(250)) togetherWith fadeOut(tween(150))
                    },
                    label = "health-${row.feature.name}",
                ) { text ->
                    Text(
                        text,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = color,
                        modifier = Modifier.width(92.dp),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        row.feature.label,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    row.last?.let { last ->
                        Text(
                            "Last: ${last.stage} — ${last.detail.take(90)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Auto-send logs to Muse",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    when {
                        !LogUploadConfig.endpointReady ->
                            "Waiting for the log endpoint to be " +
                                "connected; reports stay on this phone " +
                                "and in the share sheet for now."
                        state.lastLogSentMillis > 0 ->
                            "Last sent " + java.text.SimpleDateFormat(
                                "HH:mm:ss", java.util.Locale.US,
                            ).format(java.util.Date(state.lastLogSentMillis)) +
                                ". Redacted report only, on internet."
                        else ->
                            "Redacted report sent after actions, " +
                                "on internet only. Nothing sent yet."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = state.autoSendLogs,
                onCheckedChange = onAutoSendLogs,
            )
        }
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = {
                onPrepareDiagnostics()
                state.fullDiagnostics?.let { ShareReport.send(context, it) }
            },
            enabled = state.fullDiagnostics != null,
            modifier = Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        ) {
            Text("Send report to Muse")
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    onPrepareDiagnostics()
                    state.fullDiagnostics?.let {
                        clipboard.setText(AnnotatedString(it))
                        copied = true
                    }
                },
                enabled = state.fullDiagnostics != null,
            ) {
                Text(if (copied) "Copied" else "Copy report")
            }
            OutlinedButton(onClick = { showLog = !showLog }) {
                Text(
                    if (showLog) {
                        "Hide log (${state.actionLog.size})"
                    } else {
                        "View log (${state.actionLog.size})"
                    },
                )
            }
            if (state.actionLog.isNotEmpty()) {
                OutlinedButton(onClick = onClearActionLog) {
                    Text("Clear")
                }
            }
        }
        AnimatedVisibility(
            visible = showLog,
            enter = fadeIn(tween(300)) + expandVertically(tween(300)),
            exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
        ) {
            Column(Modifier.padding(top = 10.dp)) {
                if (state.actionLog.isEmpty()) {
                    Text(
                        "Log is empty. Connect and use a feature; " +
                            "results land here automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    state.actionLog.takeLast(50).reversed().forEach { entry ->
                        Text(
                            entry.line(),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = androidx.compose.ui.text.font
                                .FontFamily.Monospace,
                            color = if (entry.ok == false) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

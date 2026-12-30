package app.fiberdeck.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.QrCode
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.fiberdeck.data.QrShare
import app.fiberdeck.data.ScheduleConfig
import app.fiberdeck.data.ScheduleLogic
import app.fiberdeck.data.ScheduledDevice
import app.fiberdeck.data.WifiScan
import app.fiberdeck.router.PageResult
import app.fiberdeck.router.ParentalKind
import app.fiberdeck.router.ParentalState
import app.fiberdeck.router.SsidChanges
import app.fiberdeck.router.SsidConfig
import app.fiberdeck.router.WifiControl
import app.fiberdeck.router.WlanState

/**
 * Wi-Fi tab (Batch 3): radio, main + guest SSID, QR sharing, channel
 * scan with recommendation, advanced settings, parental/schedule.
 * Every value shown is read from the router (or the phone's own scan);
 * unavailable firmware features say so instead of faking controls.
 */
@Composable
fun WifiScreen(
    state: UiState,
    onLoadWifi: () -> Unit,
    onRefreshWifi: () -> Unit,
    onApplySsid: (Int, SsidChanges) -> Unit,
    onRadioEnabled: (Boolean) -> Unit,
    onChannel: (Boolean, Int?) -> Unit,
    onAdvanced: (String?, String?, String?) -> Unit,
    onScan: () -> Unit,
    onParentalEnabled: (String?, Boolean) -> Unit,
    onSaveSchedule: (ScheduleConfig) -> Unit,
    onDismissMessage: () -> Unit,
) {
    LaunchedEffect(Unit) { onLoadWifi() }
    val busy = state.busyAction != null

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "banner") {
            ActionMessageBanner(state.actionMessage, onDismissMessage, state.fullDiagnostics)
        }
        item(key = "header") {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Wi-Fi",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "Read from the router's WLAN pages. Changes are " +
                            "confirmed by reading them back.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onRefreshWifi, enabled = !state.wifiLoading) {
                    if (state.wifiLoading) {
                        CircularProgressIndicator(
                            Modifier.size(22.dp), strokeWidth = 2.5.dp,
                        )
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh Wi-Fi")
                    }
                }
            }
        }

        val wifi = state.wifiState
        when {
            wifi == null -> item(key = "loading") {
                SectionCard("Loading Wi-Fi settings…") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            Modifier.size(20.dp), strokeWidth = 2.5.dp,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "Reading the router's WLAN basic and advanced pages…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            wifi.wlan is PageResult.Unavailable -> item(key = "wlan-unavailable") {
                UnavailableCard("Wi-Fi settings unavailable", wifi.wlan.reason)
            }
            wifi.wlan is PageResult.Unparsed -> item(key = "wlan-unparsed") {
                UnavailableCard("Wi-Fi settings unreadable", wifi.wlan.reason)
            }
            wifi.wlan is PageResult.Ok -> {
                val wlan = wifi.wlan.value
                item(key = "radio") {
                    RadioCard(wlan, busy, onRadioEnabled)
                }
                wlan.ssids.forEach { ssid ->
                    item(key = "ssid-${ssid.index}") {
                        SsidCard(ssid, busy, onApplySsid)
                    }
                }
                if (wlan.guestSsid == null) {
                    item(key = "guest-unavailable") {
                        UnavailableCard(
                            "Guest Wi-Fi unavailable",
                            "This firmware exposes only one SSID instance " +
                                "in its WLAN settings, so there is no " +
                                "second/guest network to configure. " +
                                "FiberDeck will not invent one.",
                        )
                    }
                }
                item(key = "channel") {
                    ChannelCard(state, wlan, busy, onChannel, onScan)
                }
                item(key = "advanced") {
                    AdvancedCard(wlan, busy, onAdvanced)
                }
            }
        }

        if (wifi != null) {
            item(key = "parental") {
                when (val parental = wifi.parental) {
                    is PageResult.Ok -> ParentalCard(
                        parental.value, busy, onParentalEnabled,
                    )
                    is PageResult.Unavailable -> Column(
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        UnavailableCard(
                            "Parental control / schedule not on this router",
                            "No parental control, URL filter, or scheduled " +
                                "Wi-Fi page was found on this firmware " +
                                "(expected on the plain HG8245). FiberDeck " +
                                "cannot fake a router schedule — the " +
                                "app-side fallback below is the honest " +
                                "alternative.",
                        )
                        ScheduleCard(state, onSaveSchedule)
                    }
                    is PageResult.Unparsed -> UnavailableCard(
                        "Parental control unreadable", parental.reason,
                    )
                }
            }
        }
    }
}

// ---- radio ---------------------------------------------------------------------

@Composable
private fun RadioCard(
    wlan: WlanState,
    busy: Boolean,
    onRadioEnabled: (Boolean) -> Unit,
) {
    var confirmOff by remember { mutableStateOf(false) }
    SectionCard("Wi-Fi radio") {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AnimatedContent(
                    targetState = wlan.radioEnabled,
                    transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
                    label = "radioIcon",
                ) { enabled ->
                    Icon(
                        if (enabled == false) Icons.Rounded.WifiOff else Icons.Rounded.Wifi,
                        contentDescription = null,
                        tint = if (enabled == true) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(28.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        when (wlan.radioEnabled) {
                            true -> "Radio is on"
                            false -> "Radio is off"
                            null -> "Radio state not readable"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "2.4 GHz only on the HG8245",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Switch(
                checked = wlan.radioEnabled == true,
                enabled = !busy && wlan.radioEnabled != null,
                onCheckedChange = { checked ->
                    if (checked) onRadioEnabled(true) else confirmOff = true
                },
            )
        }
        if (wlan.radioEnabled == null) {
            Spacer(Modifier.height(8.dp))
            Text(
                "This firmware's WLAN page does not expose a readable " +
                    "radio switch, so FiberDeck will not guess one. Use " +
                    "the router panel (WLAN → WLAN Basic Configuration).",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (confirmOff) {
        AlertDialog(
            onDismissRequest = { confirmOff = false },
            title = { Text("Turn Wi-Fi radio off?") },
            text = {
                Text(
                    "Every Wi-Fi device disconnects immediately, " +
                        "including this phone. FiberDeck cannot turn " +
                        "the radio back on over Wi-Fi — you would need " +
                        "the router panel over a LAN cable or another " +
                        "device, or the router's physical WLAN button " +
                        "if it has one. Only continue if you have one " +
                        "of those ready.",
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmOff = false
                    onRadioEnabled(false)
                }) { Text("Turn radio off") }
            },
            dismissButton = {
                TextButton(onClick = { confirmOff = false }) { Text("Cancel") }
            },
        )
    }
}

// ---- SSID cards ------------------------------------------------------------------

@Composable
private fun SsidCard(
    ssid: SsidConfig,
    busy: Boolean,
    onApplySsid: (Int, SsidChanges) -> Unit,
) {
    var showEdit by remember(ssid.index) { mutableStateOf(false) }
    var showQr by remember(ssid.index) { mutableStateOf(false) }
    var passwordRevealed by remember(ssid.index) { mutableStateOf(false) }

    SectionCard(ssid.label) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                ssid.name ?: "Name not readable",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            StatusChip(
                when (ssid.enabled) {
                    true -> "On"
                    false -> "Off"
                    null -> "State unknown"
                },
                positive = ssid.enabled == true,
            )
        }
        Spacer(Modifier.height(6.dp))
        InfoRow(
            "Broadcast (visible in Wi-Fi list)",
            when (ssid.broadcast) {
                true -> "Yes"
                false -> "Hidden"
                null -> null
            },
        )
        InfoRow("Security", listOfNotNull(ssid.beaconType, ssid.authMode, ssid.encryption)
            .joinToString(" · ").takeIf { it.isNotBlank() })
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 5.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Password",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                AnimatedContent(
                    targetState = passwordRevealed,
                    transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(120)) },
                    label = "passwordReveal",
                ) { revealed ->
                    Text(
                        when {
                            ssid.password == null -> "Not readable"
                            revealed -> ssid.password
                            else -> "••••••••"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (ssid.password != null) {
                    IconButton(
                        onClick = { passwordRevealed = !passwordRevealed },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            if (passwordRevealed) {
                                Icons.Rounded.VisibilityOff
                            } else {
                                Icons.Rounded.Visibility
                            },
                            contentDescription = if (passwordRevealed) {
                                "Hide password"
                            } else {
                                "Reveal password"
                            },
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
        if (ssid.isGuest) {
            Text(
                "This is the router's second SSID used as guest Wi-Fi. " +
                    "The plain HG8245 has no documented client " +
                    "isolation, so guest devices may still reach your " +
                    "home network — do not treat it as fully separate.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
        }
        if (ssid.domain == null) {
            Text(
                "Read-only: this network's settings object could not " +
                    "be identified on this firmware, so FiberDeck " +
                    "cannot edit it safely.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { showEdit = true },
                enabled = !busy && ssid.domain != null,
            ) {
                Icon(Icons.Rounded.Edit, contentDescription = null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Edit")
            }
            OutlinedButton(
                onClick = { showQr = true },
                enabled = ssid.name != null,
            ) {
                Icon(Icons.Rounded.QrCode, contentDescription = null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("QR code")
            }
        }
    }

    if (showEdit) {
        EditSsidDialog(
            ssid = ssid,
            busy = busy,
            onDismiss = { showEdit = false },
            onApply = { changes ->
                showEdit = false
                onApplySsid(ssid.index, changes)
            },
        )
    }
    if (showQr) {
        QrDialog(ssid = ssid, onDismiss = { showQr = false })
    }
}

@Composable
private fun StatusChip(text: String, positive: Boolean) {
    Box(
        Modifier
            .background(
                if (positive) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
                RoundedCornerShape(50),
            )
            .padding(horizontal = 12.dp, vertical = 5.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (positive) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

@Composable
private fun EditSsidDialog(
    ssid: SsidConfig,
    busy: Boolean,
    onDismiss: () -> Unit,
    onApply: (SsidChanges) -> Unit,
) {
    var name by remember(ssid.index) { mutableStateOf(ssid.name.orEmpty()) }
    var password by remember(ssid.index) { mutableStateOf(ssid.password.orEmpty()) }
    var passwordVisible by remember { mutableStateOf(false) }
    var enabled by remember(ssid.index) { mutableStateOf(ssid.enabled ?: true) }
    var broadcast by remember(ssid.index) { mutableStateOf(ssid.broadcast ?: true) }

    val nameChanged = name != (ssid.name ?: "")
    val passwordChanged = password != (ssid.password ?: "")
    val changes = SsidChanges(
        name = name.takeIf { nameChanged },
        password = password.takeIf { passwordChanged },
        enabled = enabled.takeIf { it != ssid.enabled },
        broadcast = broadcast.takeIf { it != ssid.broadcast },
    )
    val nameProblem = if (nameChanged) WifiControl.validateSsidName(name) else null
    val passwordProblem = if (passwordChanged) {
        WifiControl.validateWifiPassword(password)
    } else {
        null
    }
    val passwordWarning = if (passwordChanged && passwordProblem == null) {
        WifiControl.wifiPasswordWarning(password)
    } else {
        null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit ${ssid.label}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Wi-Fi name (SSID)") },
                    singleLine = true,
                    isError = nameProblem != null,
                    supportingText = nameProblem?.let { { Text(it) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Wi-Fi password (8-63 characters)") },
                    singleLine = true,
                    isError = passwordProblem != null,
                    supportingText = (passwordProblem ?: passwordWarning)
                        ?.let { { Text(it) } },
                    visualTransformation = if (passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                if (passwordVisible) {
                                    Icons.Rounded.VisibilityOff
                                } else {
                                    Icons.Rounded.Visibility
                                },
                                contentDescription = if (passwordVisible) {
                                    "Hide password"
                                } else {
                                    "Show password"
                                },
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Network on", style = MaterialTheme.typography.bodyLarge)
                    Switch(
                        checked = enabled,
                        enabled = ssid.enabled != null,
                        onCheckedChange = { enabled = it },
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Broadcast name", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Off = hidden network; devices must type the " +
                                "name manually. Hiding is not security.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = broadcast,
                        enabled = ssid.broadcast != null,
                        onCheckedChange = { broadcast = it },
                    )
                }
                AnimatedVisibility(
                    visible = changes.disconnectsClients,
                    enter = fadeIn(tween(250)) + expandVertically(tween(250)),
                    exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
                ) {
                    Text(
                        "Changing the name or password disconnects every " +
                            "device on this network, including this " +
                            "phone. Afterwards, rejoin " +
                            (if (nameChanged) "\"$name\"" else "this network") +
                            (if (passwordChanged) {
                                " with the new password"
                            } else {
                                ""
                            }) +
                            " in Android Wi-Fi settings, then refresh " +
                            "FiberDeck to verify.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                AnimatedVisibility(
                    visible = changes.enabled == false,
                    enter = fadeIn(tween(250)) + expandVertically(tween(250)),
                    exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
                ) {
                    Text(
                        "Turning this network off disconnects its " +
                            "devices. If this phone is on it, FiberDeck " +
                            "loses the router until you join another " +
                            "network or re-enable it from the panel.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onApply(changes) },
                enabled = !busy && !changes.isEmpty &&
                    nameProblem == null && passwordProblem == null,
            ) {
                Text(
                    if (changes.disconnectsClients) {
                        "Apply — devices will disconnect"
                    } else {
                        "Apply"
                    },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun QrDialog(ssid: SsidConfig, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var revealed by remember { mutableStateOf(false) }
    val openNetwork = listOfNotNull(ssid.beaconType, ssid.authMode)
        .any { it.contains("open", true) || it.equals("None", true) }
    val payload = ssid.name?.let { name ->
        if (openNetwork || ssid.password != null) {
            WifiControl.wifiQrPayload(
                ssid = name,
                password = ssid.password,
                hidden = ssid.broadcast == false,
                openNetwork = openNetwork,
            )
        } else {
            null
        }
    }
    val bitmap = remember(payload) { payload?.let { QrShare.renderQr(it) } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Join ${ssid.name ?: ssid.label}") },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when {
                    payload == null -> Text(
                        "The password for this network could not be " +
                            "read from the router, so FiberDeck cannot " +
                            "build a working QR code. Read it in the " +
                            "router panel (WLAN → WLAN Basic " +
                            "Configuration) instead.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    bitmap == null -> Text(
                        "The QR code could not be rendered on this phone.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    else -> {
                        AnimatedVisibility(
                            visible = true,
                            enter = fadeIn(tween(350)) + expandVertically(tween(350)),
                        ) {
                            Box(
                                Modifier
                                    .background(
                                        MaterialTheme.colorScheme.surface,
                                        RoundedCornerShape(20.dp),
                                    )
                                    .padding(12.dp),
                            ) {
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = "Wi-Fi QR code for ${ssid.name}",
                                    modifier = Modifier.size(240.dp),
                                )
                            }
                        }
                        Text(
                            "Anyone who scans this joins the network — " +
                                "the QR code contains the password. " +
                                "Share it only with people you trust.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (ssid.password != null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                AnimatedContent(
                                    targetState = revealed,
                                    transitionSpec = {
                                        fadeIn(tween(200)) togetherWith fadeOut(tween(120))
                                    },
                                    label = "qrPasswordReveal",
                                ) { shown ->
                                    Text(
                                        if (shown) ssid.password else "Password ••••••••",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                                IconButton(onClick = { revealed = !revealed }) {
                                    Icon(
                                        if (revealed) {
                                            Icons.Rounded.VisibilityOff
                                        } else {
                                            Icons.Rounded.Visibility
                                        },
                                        contentDescription = if (revealed) {
                                            "Hide password"
                                        } else {
                                            "Reveal password"
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (bitmap != null && ssid.name != null) {
                Button(onClick = {
                    QrShare.shareQrImage(context, bitmap, ssid.name)
                }) {
                    Icon(Icons.Rounded.Share, contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Share QR image")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

// ---- channel + scan --------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChannelCard(
    state: UiState,
    wlan: WlanState,
    busy: Boolean,
    onChannel: (Boolean, Int?) -> Unit,
    onScan: () -> Unit,
) {
    var auto by remember(wlan.autoChannel) { mutableStateOf(wlan.autoChannel ?: false) }
    var selected by remember(wlan.channel) { mutableStateOf(wlan.channel ?: 6) }
    var pendingConfirm by remember { mutableStateOf<Pair<Boolean, Int?>?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        if (grants.values.any { it }) onScan()
    }

    SectionCard("Channel") {
        InfoRow(
            "Current",
            when {
                wlan.autoChannel == true ->
                    "Auto${wlan.channel?.let { " (now on $it)" } ?: ""}"
                wlan.channel != null -> "Channel ${wlan.channel} (fixed)"
                else -> null
            },
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Auto-channel", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Router picks the channel itself at startup.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = auto, onCheckedChange = { auto = it })
        }
        AnimatedVisibility(
            visible = !auto,
            enter = fadeIn(tween(250)) + expandVertically(tween(250)),
            exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
        ) {
            Column {
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    (1..13).forEach { channel ->
                        FilterChip(
                            selected = selected == channel,
                            onClick = { selected = channel },
                            label = { Text(channel.toString()) },
                        )
                    }
                }
                Text(
                    "Channels 1, 6 and 11 do not overlap each other; " +
                        "the others overlap both neighbours.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        val channelChanged = auto != (wlan.autoChannel ?: false) ||
            (!auto && selected != wlan.channel)
        Button(
            onClick = { pendingConfirm = auto to if (auto) null else selected },
            enabled = !busy && channelChanged,
        ) {
            Text(if (auto) "Apply auto-channel" else "Apply channel $selected")
        }

        Spacer(Modifier.height(16.dp))
        Text(
            "Nearby networks (phone scan)",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        OutlinedButton(onClick = onScan, enabled = !state.scanning) {
            if (state.scanning) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.5.dp)
                Spacer(Modifier.width(8.dp))
                Text("Scanning…")
            } else {
                Icon(Icons.Rounded.Wifi, contentDescription = null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Scan nearby 2.4 GHz networks")
            }
        }
        ScanOutcomeView(
            outcome = state.scanOutcome,
            wlan = wlan,
            busy = busy,
            onRequestPermission = { permissions ->
                permissionLauncher.launch(permissions.toTypedArray())
            },
            onApplyRecommended = { channel ->
                pendingConfirm = false to channel
            },
        )
    }

    pendingConfirm?.let { (pendingAuto, pendingChannel) ->
        AlertDialog(
            onDismissRequest = { pendingConfirm = null },
            title = {
                Text(
                    if (pendingAuto) {
                        "Switch to auto-channel?"
                    } else {
                        "Move Wi-Fi to channel $pendingChannel?"
                    },
                )
            },
            text = {
                Text(
                    "The radio retunes, so every Wi-Fi device briefly " +
                        "disconnects and reconnects (usually within a " +
                        "few seconds). This phone should rejoin the " +
                        "same network automatically; FiberDeck then " +
                        "reads the channel back to confirm.",
                )
            },
            confirmButton = {
                Button(onClick = {
                    pendingConfirm = null
                    onChannel(pendingAuto, pendingChannel)
                }) { Text("Apply") }
            },
            dismissButton = {
                TextButton(onClick = { pendingConfirm = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun ScanOutcomeView(
    outcome: WifiScan.ScanOutcome?,
    wlan: WlanState,
    busy: Boolean,
    onRequestPermission: (List<String>) -> Unit,
    onApplyRecommended: (Int) -> Unit,
) {
    if (outcome == null) {
        Spacer(Modifier.height(6.dp))
        Text(
            "Scans from this phone to find the clearest channel. " +
                "Results are real nearby networks or an honest " +
                "failure — never invented.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Spacer(Modifier.height(10.dp))
    AnimatedContent(
        targetState = outcome,
        transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(180)) },
        label = "scanOutcome",
    ) { current ->
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (current) {
                is WifiScan.ScanOutcome.PermissionNeeded -> {
                    Text(current.reason, style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = { onRequestPermission(current.permissions) }) {
                        Text("Grant permission and scan")
                    }
                }
                is WifiScan.ScanOutcome.LocationOff ->
                    Text(current.reason, style = MaterialTheme.typography.bodyMedium)
                is WifiScan.ScanOutcome.WifiOff ->
                    Text(current.reason, style = MaterialTheme.typography.bodyMedium)
                is WifiScan.ScanOutcome.Failed ->
                    Text(current.reason, style = MaterialTheme.typography.bodyMedium)
                is WifiScan.ScanOutcome.Throttled -> {
                    Text(current.reason, style = MaterialTheme.typography.bodyMedium)
                    current.cached?.let { cached ->
                        Text(
                            "Showing the last scan Android gave this " +
                                "phone (${cached.ageSeconds}s old):",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ScanResults(cached, wlan, busy, onApplyRecommended)
                    }
                }
                is WifiScan.ScanOutcome.Results -> {
                    if (!current.fresh) {
                        Text(
                            "Last scan from ${current.ageSeconds}s ago:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ScanResults(current, wlan, busy, onApplyRecommended)
                }
            }
        }
    }
}

@Composable
private fun ScanResults(
    results: WifiScan.ScanOutcome.Results,
    wlan: WlanState,
    busy: Boolean,
    onApplyRecommended: (Int) -> Unit,
) {
    val ownSsids = wlan.ssids.mapNotNull { it.name }.toSet()
    val recommendation = remember(results.networks, wlan.channel, ownSsids) {
        WifiControl.recommendChannel(results.networks, wlan.channel, ownSsids)
    }
    if (results.networks.isEmpty()) {
        Text(
            "No 2.4 GHz networks were seen. That usually means a very " +
                "clear radio environment — any of channels 1, 6 or 11 " +
                "should work well.",
            style = MaterialTheme.typography.bodyMedium,
        )
    } else {
        Text(
            "${results.networks.size} nearby network(s)" +
                if (ownSsids.isNotEmpty()) {
                    "; your own (${ownSsids.joinToString(", ")}) excluded " +
                        "from congestion scoring."
                } else {
                    "."
                },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        results.networks.take(15).forEach { network ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        network.ssid.ifBlank { "(hidden network)" },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                    Text(
                        network.bssid,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "ch ${network.channel} · ${network.rssiDbm} dBm",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (results.networks.size > 15) {
            Text(
                "…and ${results.networks.size - 15} weaker network(s).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    Spacer(Modifier.height(6.dp))
    CongestionChart(recommendation.scores, wlan.channel, recommendation.channel)
    Text(
        recommendation.reason,
        style = MaterialTheme.typography.bodyMedium,
    )
    if (!recommendation.stayOnCurrent) {
        Button(
            onClick = { onApplyRecommended(recommendation.channel) },
            enabled = !busy,
        ) {
            Text("Apply channel ${recommendation.channel}")
        }
    }
}

@Composable
private fun CongestionChart(
    scores: Map<Int, Double>,
    currentChannel: Int?,
    recommendedChannel: Int,
) {
    val maxScore = (scores.values.maxOrNull() ?: 0.0).coerceAtLeast(1.0)
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            "Congestion by channel (shorter = clearer)",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        (1..13).forEach { channel ->
            val fraction = ((scores[channel] ?: 0.0) / maxScore).toFloat()
            val animated by animateFloatAsState(
                targetValue = fraction,
                animationSpec = tween(600),
                label = "congestion$channel",
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    channel.toString(),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.width(24.dp),
                )
                Box(
                    Modifier
                        .weight(1f)
                        .height(12.dp)
                        .background(
                            MaterialTheme.colorScheme.surfaceContainerHighest,
                            RoundedCornerShape(6.dp),
                        ),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(animated.coerceIn(0.02f, 1f))
                            .height(12.dp)
                            .background(
                                when {
                                    channel == recommendedChannel ->
                                        MaterialTheme.colorScheme.primary
                                    channel == currentChannel ->
                                        MaterialTheme.colorScheme.tertiary
                                    else -> MaterialTheme.colorScheme.outline
                                },
                                RoundedCornerShape(6.dp),
                            ),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        channel == recommendedChannel &&
                            channel == currentChannel -> "current · best"
                        channel == recommendedChannel -> "best"
                        channel == currentChannel -> "current"
                        else -> ""
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(76.dp),
                )
            }
        }
    }
}

// ---- advanced ----------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AdvancedCard(
    wlan: WlanState,
    busy: Boolean,
    onAdvanced: (String?, String?, String?) -> Unit,
) {
    val hasOptions = wlan.txPowerOptions.isNotEmpty() ||
        wlan.modeOptions.isNotEmpty() || wlan.widthOptions.isNotEmpty()
    val hasValues = wlan.txPower != null || wlan.mode != null || wlan.width != null
    if (!hasOptions && !hasValues) {
        // No advanced page on this firmware: show what wlaninfo
        // actually reports (channel/security/radio) read-only
        // instead of a dead "unavailable" card (v2.2.0).
        val main = wlan.mainSsid
        SectionCard("Advanced (read from router)") {
            InfoRow("Channel", wlan.channel?.toString())
            InfoRow("Radio", when (wlan.radioEnabled) {
                true -> "On"; false -> "Off"; null -> null
            })
            InfoRow("Security", listOfNotNull(
                main?.beaconType, main?.authMode, main?.encryption,
            ).joinToString(" / ").ifEmpty { null })
            InfoRow("TX power", null)
            InfoRow("Wi-Fi mode", null)
            InfoRow("Channel width", null)
            Text(
                "This firmware exposes no WLAN advanced page, so TX " +
                    "power, mode and width cannot be read or changed " +
                    "here. Channel can be changed in the channel card " +
                    "above when the config page is identified.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    var txPower by remember(wlan.txPower) { mutableStateOf(wlan.txPower) }
    var mode by remember(wlan.mode) { mutableStateOf(wlan.mode) }
    var width by remember(wlan.width) { mutableStateOf(wlan.width) }

    SectionCard("Advanced") {
        if (wlan.txPowerOptions.isNotEmpty()) {
            OptionDropdown(
                label = "TX power",
                options = wlan.txPowerOptions,
                selectedValue = txPower,
                onSelect = { txPower = it },
            )
        } else {
            InfoRow("TX power", wlan.txPower)
        }
        if (wlan.modeOptions.isNotEmpty()) {
            OptionDropdown(
                label = "Wi-Fi mode",
                options = wlan.modeOptions,
                selectedValue = mode,
                onSelect = { mode = it },
            )
        } else {
            InfoRow("Wi-Fi mode", wlan.mode)
        }
        if (wlan.widthOptions.isNotEmpty()) {
            OptionDropdown(
                label = "Channel width",
                options = wlan.widthOptions,
                selectedValue = width,
                onSelect = { width = it },
            )
        } else {
            InfoRow("Channel width", wlan.width)
        }
        if (hasOptions) {
            Spacer(Modifier.height(10.dp))
            val changed = txPower != wlan.txPower || mode != wlan.mode ||
                width != wlan.width
            Button(
                onClick = {
                    onAdvanced(
                        txPower.takeIf { it != wlan.txPower },
                        mode.takeIf { it != wlan.mode },
                        width.takeIf { it != wlan.width },
                    )
                },
                enabled = !busy && changed,
            ) { Text("Apply advanced settings") }
            Text(
                "Applying may briefly disconnect Wi-Fi devices while " +
                    "the radio retunes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                "Read-only: the page exposes these values but no " +
                    "identifiable option lists to change them safely.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OptionDropdown(
    label: String,
    options: Map<String, String>,
    selectedValue: String?,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.entries
        .firstOrNull { it.value == selectedValue }?.key ?: selectedValue.orEmpty()
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        OutlinedTextField(
            value = selectedLabel,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier
                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            options.forEach { (optionLabel, value) ->
                DropdownMenuItem(
                    text = { Text(optionLabel) },
                    onClick = {
                        expanded = false
                        onSelect(value)
                    },
                )
            }
        }
    }
}

// ---- parental / schedule ---------------------------------------------------------------

@Composable
private fun ParentalCard(
    parental: ParentalState,
    busy: Boolean,
    onParentalEnabled: (String?, Boolean) -> Unit,
) {
    val title = when (parental.kind) {
        ParentalKind.PARENTAL_CONTROL -> "Parental control (router)"
        ParentalKind.URL_FILTER -> "URL filter (router)"
        ParentalKind.WIFI_SCHEDULE -> "Scheduled Wi-Fi (router)"
    }
    SectionCard(title) {
        Text(
            "Found on this firmware. Templates/rules read from the " +
                "router; toggling one is confirmed by read-back. " +
                "Creating or editing schedules stays in the router " +
                "panel until an on-device capture confirms that format.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        if (parental.templates.isEmpty()) {
            Text(
                "No templates or rules are configured yet.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        parental.templates.forEach { template ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        template.name ?: "Unnamed template",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        when (template.enabled) {
                            true -> "On"
                            false -> "Off"
                            null -> "State not readable"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = template.enabled == true,
                    enabled = !busy && template.enabled != null &&
                        template.domain != null,
                    onCheckedChange = { checked ->
                        onParentalEnabled(template.domain, checked)
                    },
                )
            }
        }
        if (parental.boundMacs.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            InfoRow(
                "Devices bound",
                parental.boundMacs.joinToString(", "),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleCard(
    state: UiState,
    onSaveSchedule: (ScheduleConfig) -> Unit,
) {
    val saved = state.scheduleConfig
    var enabled by remember(saved) { mutableStateOf(saved.enabled) }
    var startMinute by remember(saved) { mutableStateOf(saved.startMinute) }
    var endMinute by remember(saved) { mutableStateOf(saved.endMinute) }
    var daysMask by remember(saved) { mutableStateOf(saved.daysMask) }
    var selectedMacs by remember(saved) {
        mutableStateOf(saved.devices.map { it.macAddress }.toSet())
    }
    var pickingStart by remember { mutableStateOf<Boolean?>(null) }

    val devices = (state.snapshot?.devices as? PageResult.Ok)?.value.orEmpty()
        .filter { it.macAddress != null }
    val draft = ScheduleConfig(
        enabled = enabled,
        startMinute = startMinute,
        endMinute = endMinute,
        daysMask = daysMask,
        devices = devices
            .filter { it.macAddress in selectedMacs }
            .map { device ->
                ScheduledDevice(
                    macAddress = device.macAddress!!,
                    ipAddress = device.ipAddress,
                    name = state.profiles[device.macAddress]?.customName
                        ?: device.displayName,
                )
            } + saved.devices.filter { savedDevice ->
                savedDevice.macAddress in selectedMacs &&
                    devices.none { it.macAddress == savedDevice.macAddress }
            },
    )
    val draftChanged = draft != saved

    SectionCard("App-side schedule (fallback)") {
        Text(
            "Blocks selected devices' internet during a daily window " +
                "using the router's IP filter. This is not a router " +
                "schedule: it runs from this phone, so the phone must " +
                "stay powered and on the home Wi-Fi, with a saved " +
                "router profile. Each change logs in to the router, " +
                "which ends any other panel session. Checks run about " +
                "every 15 minutes, so start/end can lag by that much.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Schedule on", style = MaterialTheme.typography.bodyLarge)
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }
        AnimatedVisibility(
            visible = enabled,
            enter = fadeIn(tween(300)) + expandVertically(tween(300)),
            exit = fadeOut(tween(220)) + shrinkVertically(tween(220)),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { pickingStart = true },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Block from ${ScheduleLogic.formatMinute(startMinute)}")
                    }
                    OutlinedButton(
                        onClick = { pickingStart = false },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Until ${ScheduleLogic.formatMinute(endMinute)}")
                    }
                }
                if (startMinute > endMinute) {
                    Text(
                        "Overnight window: blocks in the evening and " +
                            "restores next morning.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
                        .forEachIndexed { index, label ->
                            val bit = 1 shl index
                            FilterChip(
                                selected = daysMask and bit != 0,
                                onClick = { daysMask = daysMask xor bit },
                                label = { Text(label) },
                            )
                        }
                }
                Text(
                    "Devices to block",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (devices.isEmpty()) {
                    Text(
                        "No devices with MAC addresses in the current " +
                            "router list. Refresh the dashboard first.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                devices.forEach { device ->
                    val mac = device.macAddress!!
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = mac in selectedMacs,
                            onCheckedChange = { checked ->
                                selectedMacs = if (checked) {
                                    selectedMacs + mac
                                } else {
                                    selectedMacs - mac
                                }
                            },
                        )
                        Column {
                            Text(
                                state.profiles[mac]?.customName
                                    ?: device.displayName,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                listOfNotNull(device.ipAddress, mac)
                                    .joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (enabled && !draft.isValid) {
                    Text(
                        "Pick at least one device and one day, and make " +
                            "the start and end times different.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        if (!enabled) {
            Text(
                "Turn the schedule on, pick devices and a time " +
                    "window, then Save. Saving with it off stores " +
                    "the window without applying it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Button(
            onClick = { onSaveSchedule(draft) },
            // Always saveable when valid (v2.2.0): a disabled Save
            // with no explanation read as broken.
            enabled = !enabled || draft.isValid,
        ) { Text(if (draftChanged) "Save schedule" else "Save schedule (saved)") }
    }

    pickingStart?.let { isStart ->
        val initial = if (isStart) startMinute else endMinute
        val timeState = rememberTimePickerState(
            initialHour = initial / 60,
            initialMinute = initial % 60,
        )
        AlertDialog(
            onDismissRequest = { pickingStart = null },
            title = { Text(if (isStart) "Block internet from" else "Restore internet at") },
            text = {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TimePicker(state = timeState)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val minute = timeState.hour * 60 + timeState.minute
                    if (isStart) startMinute = minute else endMinute = minute
                    pickingStart = null
                }) { Text("Set") }
            },
            dismissButton = {
                TextButton(onClick = { pickingStart = null }) { Text("Cancel") }
            },
        )
    }
}

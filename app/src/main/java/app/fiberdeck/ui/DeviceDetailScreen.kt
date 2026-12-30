package app.fiberdeck.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.fiberdeck.data.DeviceIcon
import app.fiberdeck.data.DeviceListLogic
import app.fiberdeck.data.DeviceProfile
import app.fiberdeck.data.EnrichedDevice
import app.fiberdeck.data.HistoryEventType
import app.fiberdeck.data.MacVendor
import app.fiberdeck.router.DhcpReservation
import app.fiberdeck.router.DeviceControlParse
import app.fiberdeck.router.FilterMode
import app.fiberdeck.router.LinkType
import app.fiberdeck.router.PageResult
import app.fiberdeck.router.PanelWrite
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class PendingConfirm {
    MAC_BLOCK, MAC_UNBLOCK, IP_BLOCK, IP_UNBLOCK,
}

@Composable
fun DeviceDetailScreen(
    state: UiState,
    onRefreshControls: () -> Unit,
    onSaveProfile: (DeviceProfile) -> Unit,
    onMacBlocked: (Boolean) -> Unit,
    onInternetBlocked: (Boolean) -> Unit,
    onAddReservation: (String) -> Unit,
    onEditReservation: (DhcpReservation, String) -> Unit,
    onDeleteReservation: (DhcpReservation) -> Unit,
    onWake: () -> Unit,
    onDismissMessage: () -> Unit,
) {
    val device = state.selectedDevice ?: return
    val mac = PanelWrite.normalizeMac(device.macAddress)
    val enriched = remember(device, state.profiles, state.history) {
        DeviceListLogic.enrich(listOf(device), state.profiles, state.history).first()
    }
    var pendingConfirm by remember { mutableStateOf<PendingConfirm?>(null) }
    var pendingDelete by remember { mutableStateOf<DhcpReservation?>(null) }
    var showEditProfile by remember { mutableStateOf(false) }
    val busy = state.busyAction != null

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "message") {
            ActionMessageBanner(state.actionMessage, onDismissMessage, state.fullDiagnostics)
        }
        item(key = "header") {
            DeviceHeader(
                enriched = enriched,
                onEdit = { if (mac != null) showEditProfile = true },
                editEnabled = mac != null,
            )
        }
        item(key = "info") {
            SectionCard("Device") {
                InfoRow("Name from router", device.hostName)
                InfoRow("IP address", device.ipAddress)
                InfoRow("MAC address", mac ?: device.macAddress)
                InfoRow("Vendor (offline lookup)", MacVendor.describe(device.macAddress))
                InfoRow(
                    "Connection",
                    when (device.linkType) {
                        LinkType.WIFI -> device.ssid?.let { "Wi-Fi · $it" } ?: "Wi-Fi"
                        LinkType.LAN -> "LAN cable"
                        LinkType.UNKNOWN -> null
                    },
                )
                InfoRow(
                    "Status",
                    when (device.online) {
                        true -> "Online"
                        false -> "Offline"
                        null -> "Seen (router did not report online state)"
                    },
                )
                InfoRow("Connected for", formatDuration(device.connectedSeconds))
                InfoRow("Signal", device.signalDbm?.let { "$it dBm" })
                if (mac == null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "The router did not report a valid MAC address for " +
                            "this device, so blocking, fixed IP, custom " +
                            "name/icon and history are unavailable for it.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (mac != null) {
            item(key = "controls-header") {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Router controls",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    AnimatedContent(
                        targetState = state.controlLoading,
                        transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) },
                        label = "controlLoading",
                    ) { loading ->
                        if (loading) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                        } else {
                            IconButton(onClick = onRefreshControls, enabled = !busy) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Reload controls")
                            }
                        }
                    }
                }
            }
            item(key = "mac-block") {
                MacBlockCard(
                    state = state,
                    enriched = enriched,
                    busy = busy,
                    onBlock = { pendingConfirm = PendingConfirm.MAC_BLOCK },
                    onUnblock = { pendingConfirm = PendingConfirm.MAC_UNBLOCK },
                )
            }
            item(key = "ip-block") {
                InternetBlockCard(
                    state = state,
                    enriched = enriched,
                    busy = busy,
                    onBlock = { pendingConfirm = PendingConfirm.IP_BLOCK },
                    onUnblock = { pendingConfirm = PendingConfirm.IP_UNBLOCK },
                )
            }
            item(key = "fixed-ip") {
                FixedIpCard(
                    state = state,
                    enriched = enriched,
                    busy = busy,
                    onAdd = onAddReservation,
                    onEdit = onEditReservation,
                    onDelete = { pendingDelete = it },
                )
            }
            item(key = "wol") {
                SectionCard("Wake-on-LAN") {
                    Text(
                        "Sends a magic packet to this device's MAC address. " +
                            "Works only if the device has Wake-on-LAN enabled " +
                            "(usually wired by LAN cable). Sending cannot be " +
                            "confirmed — there is no reply to check.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = onWake,
                        enabled = !busy,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        if (state.busyAction == "wol") {
                            CircularProgressIndicator(
                                Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(10.dp))
                        } else {
                            Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text("Send wake packet")
                    }
                }
            }
            item(key = "history") {
                HistoryCard(state, mac)
            }
        }
    }

    // ---- confirm dialogs: exact effect, before anything is sent ----
    pendingConfirm?.let { pending ->
        val (title, body, confirmLabel) = when (pending) {
            PendingConfirm.MAC_BLOCK -> Triple(
                "Block from Wi-Fi?",
                "${enriched.displayName} ($mac) will be added to the router's " +
                    "WLAN MAC blacklist and the filter turned on if needed. " +
                    "Effect: the device disconnects from Wi-Fi and cannot " +
                    "rejoin until unblocked. It could still connect by LAN " +
                    "cable. If the filter is in whitelist mode, FiberDeck " +
                    "will stop instead of risking disconnecting everything.",
                "Block from Wi-Fi",
            )
            PendingConfirm.MAC_UNBLOCK -> Triple(
                "Allow back on Wi-Fi?",
                "${enriched.displayName} ($mac) will be removed from the " +
                    "WLAN MAC filter list. Effect: it can join Wi-Fi again " +
                    "(it may need to reconnect manually).",
                "Unblock",
            )
            PendingConfirm.IP_BLOCK -> Triple(
                "Block internet only?",
                "FiberDeck will first reserve a fixed IP for " +
                    "${enriched.displayName} so the rule cannot drift to " +
                    "another device, then add an IP filter rule for that " +
                    "address and turn the IP filter on. Effect: the device " +
                    "stays connected to Wi-Fi/LAN (local network still " +
                    "works) but should have no internet. The filter " +
                    "toggle's exact meaning is unverified on this " +
                    "firmware, so check on the device afterwards.",
                "Block internet",
            )
            PendingConfirm.IP_UNBLOCK -> Triple(
                "Restore internet?",
                "The IP filter rule for ${enriched.displayName} will be " +
                    "removed. Effect: internet should work again. Its " +
                    "fixed IP reservation stays in place; delete it " +
                    "separately below if you want a dynamic address.",
                "Restore internet",
            )
        }
        AlertDialog(
            onDismissRequest = { pendingConfirm = null },
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = {
                Button(onClick = {
                    pendingConfirm = null
                    when (pending) {
                        PendingConfirm.MAC_BLOCK -> onMacBlocked(true)
                        PendingConfirm.MAC_UNBLOCK -> onMacBlocked(false)
                        PendingConfirm.IP_BLOCK -> onInternetBlocked(true)
                        PendingConfirm.IP_UNBLOCK -> onInternetBlocked(false)
                    }
                }) { Text(confirmLabel) }
            },
            dismissButton = {
                TextButton(onClick = { pendingConfirm = null }) { Text("Cancel") }
            },
        )
    }

    pendingDelete?.let { reservation ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete fixed IP reservation?") },
            text = {
                Text(
                    "${reservation.ipAddress} for ${reservation.macAddress} " +
                        "will be removed from the router. The device returns " +
                        "to a dynamic address at its next DHCP renewal. If " +
                        "an internet-block rule uses this address, unblock " +
                        "internet first or the rule may later hit a " +
                        "different device.",
                )
            },
            confirmButton = {
                Button(onClick = {
                    pendingDelete = null
                    onDeleteReservation(reservation)
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            },
        )
    }

    if (showEditProfile && mac != null) {
        EditProfileDialog(
            enriched = enriched,
            onDismiss = { showEditProfile = false },
            onSave = { name, icon ->
                showEditProfile = false
                onSaveProfile(
                    DeviceProfile(
                        macAddress = mac,
                        customName = name.takeIf { it.isNotBlank() },
                        icon = icon,
                    ),
                )
            },
        )
    }
}

// ---- header / message ---------------------------------------------------------

@Composable
private fun DeviceHeader(
    enriched: EnrichedDevice,
    onEdit: () -> Unit,
    editEnabled: Boolean,
) {
    val online = enriched.device.online != false
    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = if (online) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
                contentColor = if (online) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(64.dp),
            ) {
                AnimatedContent(
                    targetState = enriched.icon,
                    transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
                    label = "deviceIcon",
                ) { icon ->
                    Icon(
                        icon.imageVector(),
                        contentDescription = null,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                AnimatedContent(
                    targetState = enriched.displayName,
                    transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
                    label = "deviceName",
                ) { name ->
                    Text(
                        name,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                val subtitle = listOfNotNull(
                    enriched.vendor,
                    enriched.device.ipAddress,
                    when {
                        enriched.device.online == true -> "Online"
                        enriched.device.online == false -> "Offline"
                        else -> null
                    },
                ).joinToString("  ·  ")
                if (subtitle.isNotEmpty()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(onClick = onEdit, enabled = editEnabled) {
                Icon(Icons.Rounded.Edit, contentDescription = "Custom name and icon")
            }
        }
    }
}

@Composable
fun ActionMessageBanner(
    message: ActionMessage?,
    onDismiss: () -> Unit,
    reportText: String? = null,
) {
    AnimatedVisibility(
        visible = message != null,
        enter = fadeIn(tween(250)) + expandVertically(tween(250)),
        exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
    ) {
        if (message == null) return@AnimatedVisibility
        val (container, content, icon, heading) = when (message.kind) {
            ActionMessageKind.CONFIRMED -> MessageStyle(
                MaterialTheme.colorScheme.primaryContainer,
                MaterialTheme.colorScheme.onPrimaryContainer,
                Icons.Rounded.CheckCircle,
                "Confirmed by read-back",
            )
            ActionMessageKind.UNCONFIRMED -> MessageStyle(
                MaterialTheme.colorScheme.tertiaryContainer,
                MaterialTheme.colorScheme.onTertiaryContainer,
                Icons.Rounded.HelpOutline,
                "Sent — not confirmed",
            )
            ActionMessageKind.UNAVAILABLE -> MessageStyle(
                MaterialTheme.colorScheme.surfaceContainerHighest,
                MaterialTheme.colorScheme.onSurfaceVariant,
                Icons.Rounded.Info,
                "Unavailable on this firmware",
            )
            ActionMessageKind.FAILED -> MessageStyle(
                MaterialTheme.colorScheme.errorContainer,
                MaterialTheme.colorScheme.onErrorContainer,
                Icons.Rounded.ErrorOutline,
                "Did not apply",
            )
            ActionMessageKind.INFO -> MessageStyle(
                MaterialTheme.colorScheme.secondaryContainer,
                MaterialTheme.colorScheme.onSecondaryContainer,
                Icons.Rounded.Info,
                "Done",
            )
        }
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = container,
            contentColor = content,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        heading,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    AnimatedContent(
                        targetState = message.text,
                        transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
                        label = "actionMessageText",
                    ) { text ->
                        Text(text, style = MaterialTheme.typography.bodyMedium)
                    }
                    // Inline report after a failed/unconfirmed action:
                    // one tap to the share sheet, no copy-pasting.
                    if (reportText != null &&
                        message.kind != ActionMessageKind.CONFIRMED &&
                        message.kind != ActionMessageKind.INFO
                    ) {
                        val context = LocalContext.current
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { ShareReport.send(context, reportText) },
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text("Send report to Muse")
                        }
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Dismiss")
                }
            }
        }
    }
}

private data class MessageStyle(
    val container: Color,
    val content: Color,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val heading: String,
)

// ---- block cards ---------------------------------------------------------------

@Composable
private fun ControlStatePlaceholder(state: UiState): Boolean {
    // Returns true when a placeholder was shown (loading / not loaded yet).
    if (state.controlState != null) return false
    SectionCard("Loading…") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp)
            Spacer(Modifier.width(12.dp))
            Text(
                "Reading the router's filter and reservation pages…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    return true
}


@Composable
private fun RouterConfirmsLine(state: UiState, summary: String) {
    val checked = state.controlState?.checkedAtMillis ?: 0L
    val time = if (checked > 0) {
        " · checked " + SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(checked))
    } else {
        ""
    }
    AnimatedContent(
        targetState = "Router confirms: $summary$time",
        transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
        label = "routerConfirms",
    ) { text ->
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun BlockToggleRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = onToggle, enabled = enabled)
    }
    Spacer(Modifier.height(10.dp))
}

@Composable
private fun MacBlockCard(
    state: UiState,
    enriched: EnrichedDevice,
    busy: Boolean,
    onBlock: () -> Unit,
    onUnblock: () -> Unit,
) {
    if (ControlStatePlaceholder(state)) return
    val mac = enriched.macAddress ?: return
    SectionCard("Block from Wi-Fi — MAC filter") {
        Text(
            "Disconnects this device from Wi-Fi entirely. It cannot rejoin " +
                "until unblocked, but a LAN cable would still work.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        when (val result = state.controlState?.macFilter) {
            null -> Text("Not loaded yet.", style = MaterialTheme.typography.bodyMedium)
            is PageResult.Unavailable -> UnavailableText(result.reason)
            is PageResult.Unparsed -> UnavailableText(result.reason)
            is PageResult.Ok -> {
                val filter = result.value
                val entry = filter.entryFor(mac)
                val status = when {
                    entry == null -> "Not blocked — no MAC filter entry for this device."
                    filter.mode == FilterMode.WHITELIST ->
                        "In the filter list, but the filter is in whitelist " +
                            "mode, where listed devices are allowed. This " +
                            "device is NOT blocked."
                    filter.enabled == false ->
                        "In the filter list, but the filter is off, so the " +
                            "device is not disconnected."
                    filter.enabled == true && filter.mode == FilterMode.BLACKLIST ->
                        "Blocked — in the blacklist and the filter is on."
                    else ->
                        "In the filter list; the filter's on/off or mode " +
                            "could not be read, so blocking is not confirmed."
                }
                AnimatedContent(
                    targetState = status,
                    transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
                    label = "macBlockStatus",
                ) { text ->
                    Text(
                        text,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (enriched.device.linkType == LinkType.LAN) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "This device is on a LAN cable, so a Wi-Fi MAC " +
                            "block would not disconnect it. Use “Block " +
                            "internet only” below instead.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(8.dp))
                RouterConfirmsLine(
                    state,
                    when {
                        entry == null -> "not in MAC filter list"
                        filter.enabled == true && filter.mode == FilterMode.BLACKLIST -> "Wi-Fi blocked"
                        else -> "listed, filter off/mode not confirmed"
                    },
                )
                // Toggle ON only when effectively blocked (listed +
                // filter on + blacklist). Listed-but-off: OFF toggle,
                // Activate primary, Remove secondary (v1.7.0).
                val effective = filter.isEffectivelyBlocked(mac)
                val listedInactive = filter.isListedButInactive(mac)
                if (listedInactive) {
                    Text(
                        "Listed, filter off — tap Activate to turn the " +
                            "block on. Activating will disconnect this " +
                            "device from Wi-Fi.",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                BlockToggleRow(
                    label = "Wi-Fi blocked",
                    checked = effective,
                    enabled = !busy &&
                        enriched.device.linkType != LinkType.LAN,
                    onToggle = { want ->
                        if (want && !effective) onBlock()
                        if (!want && effective) onUnblock()
                    },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    when {
                        entry == null -> Button(
                            onClick = onBlock,
                            enabled = !busy && enriched.device.linkType != LinkType.LAN,
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                        ) {
                            BusyIcon(state.busyAction == "macBlock", Icons.Rounded.WifiOff)
                            Text("Block from Wi-Fi")
                        }
                        listedInactive -> {
                            Button(
                                onClick = onBlock,
                                enabled = !busy && enriched.device.linkType != LinkType.LAN,
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                            ) {
                                BusyIcon(state.busyAction == "macBlock", Icons.Rounded.WifiOff)
                                Text("Activate block")
                            }
                            OutlinedButton(
                                onClick = onUnblock,
                                enabled = !busy,
                                shape = RoundedCornerShape(16.dp),
                            ) {
                                BusyIcon(state.busyAction == "macUnblock", Icons.Rounded.CheckCircle)
                                Text("Remove entry")
                            }
                        }
                        else -> OutlinedButton(
                            onClick = onUnblock,
                            enabled = !busy,
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            BusyIcon(state.busyAction == "macUnblock", Icons.Rounded.CheckCircle)
                            Text("Unblock Wi-Fi")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InternetBlockCard(
    state: UiState,
    enriched: EnrichedDevice,
    busy: Boolean,
    onBlock: () -> Unit,
    onUnblock: () -> Unit,
) {
    if (state.controlState == null) return // placeholder already shown above
    val mac = enriched.macAddress ?: return
    SectionCard("Block internet only — IP filter") {
        Text(
            "The device stays connected to Wi-Fi/LAN and can reach the " +
                "home network, but should have no internet. FiberDeck " +
                "reserves a fixed IP first so the rule sticks to this " +
                "device.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        when (val result = state.controlState?.ipFilter) {
            null -> Text("Not loaded yet.", style = MaterialTheme.typography.bodyMedium)
            is PageResult.Unavailable -> UnavailableText(result.reason)
            is PageResult.Unparsed -> UnavailableText(result.reason)
            is PageResult.Ok -> {
                val filter = result.value
                val reservations =
                    (state.controlState?.reservations as? PageResult.Ok)?.value.orEmpty()
                val reservedIp = reservations
                    .firstOrNull { PanelWrite.macEquals(it.macAddress, mac) }
                    ?.ipAddress
                val targetIp = reservedIp ?: enriched.device.ipAddress
                val rule = targetIp?.let { filter.ruleForIp(it) }
                val status = when {
                    targetIp == null ->
                        "No IP address known for this device yet, so there " +
                            "is nothing to block. Connect it once and refresh."
                    rule == null ->
                        "Internet not blocked — no IP filter rule for $targetIp."
                    filter.enabled == true ->
                        "Internet blocked — rule for $targetIp is in place " +
                            "and the filter reads as on."
                    filter.enabled == false ->
                        "A rule for $targetIp exists, but the IP filter " +
                            "reads as off, so internet may still work."
                    else ->
                        "A rule for $targetIp exists; the filter's on/off " +
                            "state could not be read, so blocking is not " +
                            "confirmed."
                }
                AnimatedContent(
                    targetState = status,
                    transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
                    label = "ipBlockStatus",
                ) { text ->
                    Text(
                        text,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                }
                Spacer(Modifier.height(8.dp))
                RouterConfirmsLine(
                    state,
                    when {
                        rule == null -> "no internet-block rule"
                        filter.enabled == true ->
                            "internet blocked, device stays connected"
                        else -> "rule listed, filter on/off not confirmed"
                    },
                )
                if (reservedIp == null && targetIp != null) {
                    Text(
                        "No fixed IP yet: blocking will first reserve " +
                            "$targetIp for this device, so the rule " +
                            "cannot drift to another device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                val effective = targetIp != null &&
                    filter.isEffectivelyBlocked(targetIp)
                val listedInactive = targetIp != null &&
                    filter.isListedButInactive(targetIp)
                if (listedInactive) {
                    Text(
                        "Rule listed, filter off — tap Activate to " +
                            "turn the internet block on. The device " +
                            "stays connected.",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                BlockToggleRow(
                    label = "Internet blocked (stays connected)",
                    checked = effective,
                    enabled = !busy && targetIp != null,
                    onToggle = { want ->
                        if (want && !effective) onBlock()
                        if (!want && effective) onUnblock()
                    },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    when {
                        rule == null -> Button(
                            onClick = onBlock,
                            enabled = !busy && targetIp != null,
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            BusyIcon(state.busyAction == "ipBlock", Icons.Rounded.Block)
                            Text("Block internet only")
                        }
                        listedInactive -> {
                            Button(
                                onClick = onBlock,
                                enabled = !busy && targetIp != null,
                                shape = RoundedCornerShape(16.dp),
                            ) {
                                BusyIcon(state.busyAction == "ipBlock", Icons.Rounded.Block)
                                Text("Activate block")
                            }
                            OutlinedButton(
                                onClick = onUnblock,
                                enabled = !busy,
                                shape = RoundedCornerShape(16.dp),
                            ) {
                                BusyIcon(state.busyAction == "ipUnblock", Icons.Rounded.CheckCircle)
                                Text("Remove rule")
                            }
                        }
                        else -> OutlinedButton(
                            onClick = onUnblock,
                            enabled = !busy,
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            BusyIcon(state.busyAction == "ipUnblock", Icons.Rounded.CheckCircle)
                            Text("Restore internet")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BusyIcon(
    busy: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
) {
    AnimatedContent(
        targetState = busy,
        transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) },
        label = "busyIcon",
    ) { isBusy ->
        if (isBusy) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
    Spacer(Modifier.width(8.dp))
}

@Composable
private fun UnavailableText(reason: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(
            Icons.Rounded.Info,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            reason,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---- fixed IP --------------------------------------------------------------------

@Composable
private fun FixedIpCard(
    state: UiState,
    enriched: EnrichedDevice,
    busy: Boolean,
    onAdd: (String) -> Unit,
    onEdit: (DhcpReservation, String) -> Unit,
    onDelete: (DhcpReservation) -> Unit,
) {
    if (state.controlState == null) return
    val mac = enriched.macAddress ?: return
    val control = state.controlState
    SectionCard("Fixed IP — DHCP reservation") {
        when (val result = control.reservations) {
            is PageResult.Unavailable -> {
                UnavailableText(
                    result.reason + " Adding a reservation uses the " +
                        "verified panel endpoint and will still be tried " +
                        "with read-back; existing reservations just " +
                        "cannot be listed.",
                )
                Spacer(Modifier.height(12.dp))
                ReservationEditor(
                    state = state,
                    enriched = enriched,
                    existing = null,
                    allReservations = emptyList(),
                    busy = busy,
                    onAdd = onAdd,
                    onEdit = onEdit,
                )
            }
            is PageResult.Unparsed -> UnavailableText(result.reason)
            is PageResult.Ok -> {
                val reservations = result.value
                val existing = reservations.firstOrNull {
                    PanelWrite.macEquals(it.macAddress, mac)
                }
                AnimatedContent(
                    targetState = existing?.ipAddress,
                    transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
                    label = "reservationState",
                ) { reservedIp ->
                    Text(
                        if (reservedIp != null) {
                            "This device always gets $reservedIp from the router."
                        } else {
                            "No fixed IP yet — the router assigns a dynamic " +
                                "address that can change."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                }
                Spacer(Modifier.height(12.dp))
                ReservationEditor(
                    state = state,
                    enriched = enriched,
                    existing = existing,
                    allReservations = reservations,
                    busy = busy,
                    onAdd = onAdd,
                    onEdit = onEdit,
                )
                if (reservations.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "All reservations on the router",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    reservations.forEach { reservation ->
                        val isThis = PanelWrite.macEquals(reservation.macAddress, mac)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    reservation.ipAddress +
                                        if (isThis) "  ·  this device" else "",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isThis) {
                                        FontWeight.SemiBold
                                    } else {
                                        FontWeight.Normal
                                    },
                                )
                                Text(
                                    reservation.macAddress,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = { onDelete(reservation) },
                                enabled = !busy,
                            ) {
                                Icon(
                                    Icons.Rounded.Delete,
                                    contentDescription =
                                        "Delete reservation ${reservation.ipAddress}",
                                )
                            }
                        }
                    }
                }
            }
        }
        val lan = control.lan
        Spacer(Modifier.height(10.dp))
        Text(
            buildString {
                append("LAN ${lan.gatewayIp} / ${lan.effectiveSubnetMask}")
                if (lan.maskAssumed) append(" (mask assumed — panel did not expose it)")
                if (lan.dhcpMinAddress != null && lan.dhcpMaxAddress != null) {
                    append(" · DHCP pool ${lan.dhcpMinAddress}–${lan.dhcpMaxAddress}")
                }
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ReservationEditor(
    state: UiState,
    enriched: EnrichedDevice,
    existing: DhcpReservation?,
    allReservations: List<DhcpReservation>,
    busy: Boolean,
    onAdd: (String) -> Unit,
    onEdit: (DhcpReservation, String) -> Unit,
) {
    val mac = enriched.macAddress ?: return
    var ipText by remember(mac, existing?.ipAddress) {
        mutableStateOf(existing?.ipAddress ?: enriched.device.ipAddress ?: "")
    }
    val lan = state.controlState?.lan
    val trimmed = ipText.trim()
    val validationError = remember(trimmed, lan, allReservations, existing) {
        when {
            trimmed.isEmpty() -> null
            lan == null -> null
            else -> PanelWrite.validateFixedIp(
                trimmed, lan.gatewayIp, lan.effectiveSubnetMask,
            ) ?: DeviceControlParse.reservationConflict(
                allReservations, mac, trimmed, ignoreDomain = existing?.domain,
            )
        }
    }
    val unchanged = existing != null && trimmed == existing.ipAddress
    OutlinedTextField(
        value = ipText,
        onValueChange = { ipText = it },
        label = { Text("Fixed IP address") },
        singleLine = true,
        isError = validationError != null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    )
    AnimatedVisibility(
        visible = validationError != null,
        enter = fadeIn(tween(200)) + expandVertically(tween(200)),
        exit = fadeOut(tween(150)) + shrinkVertically(tween(150)),
    ) {
        Text(
            validationError ?: "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
    Spacer(Modifier.height(10.dp))
    Button(
        onClick = {
            if (existing == null) onAdd(trimmed) else onEdit(existing, trimmed)
        },
        enabled = !busy && trimmed.isNotEmpty() && validationError == null && !unchanged,
        shape = RoundedCornerShape(16.dp),
    ) {
        BusyIcon(
            state.busyAction == "reservationAdd" || state.busyAction == "reservationEdit",
            Icons.Rounded.CheckCircle,
        )
        Text(if (existing == null) "Reserve this IP" else "Change fixed IP")
    }
}

// ---- history -----------------------------------------------------------------------

@Composable
private fun HistoryCard(state: UiState, mac: String) {
    SectionCard("History (recorded by FiberDeck)") {
        val entry = state.history[mac]
        if (entry == null) {
            Text(
                "No history yet. FiberDeck records first-seen and " +
                    "online/offline changes whenever it loads the device " +
                    "list; the router itself keeps no history.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@SectionCard
        }
        InfoRow("First seen by FiberDeck", formatDateTime(entry.firstSeenMillis))
        InfoRow("Last seen", formatDateTime(entry.lastSeenMillis))
        InfoRow("Last online", entry.lastOnlineMillis?.let { formatDateTime(it) })
        InfoRow("Times seen in list loads", entry.timesSeen.toString())
        val events = state.historyEvents
            .filter { PanelWrite.macEquals(it.macAddress, mac) }
            .sortedByDescending { it.atMillis }
            .take(10)
        if (events.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(
                "Recent changes",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(6.dp))
            events.forEach { event ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        when (event.type) {
                            HistoryEventType.FIRST_SEEN -> "First seen"
                            HistoryEventType.ONLINE -> "Came online"
                            HistoryEventType.OFFLINE -> "Went offline"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        formatDateTime(event.atMillis),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Gaps are normal: history only updates when FiberDeck checks " +
                "(app open, or background alerts if you enabled them).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

fun formatDateTime(millis: Long): String =
    SimpleDateFormat("d MMM yyyy, h:mm a", Locale.getDefault()).format(Date(millis))

// ---- custom name / icon dialog -------------------------------------------------------

@Composable
private fun EditProfileDialog(
    enriched: EnrichedDevice,
    onDismiss: () -> Unit,
    onSave: (String, DeviceIcon) -> Unit,
) {
    var name by remember { mutableStateOf(enriched.profile?.customName ?: "") }
    var icon by remember { mutableStateOf(enriched.icon) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Custom name & icon") },
        text = {
            Column {
                Text(
                    "Saved on this phone only, keyed by MAC address. " +
                        "Clear the name to go back to the router's name.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Custom name") },
                    placeholder = { Text(enriched.device.displayName) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(14.dp))
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.height(220.dp),
                ) {
                    items(DeviceIcon.entries) { candidate ->
                        val selected = candidate == icon
                        val scale by animateFloatAsState(
                            targetValue = if (selected) 1.08f else 1f,
                            animationSpec = tween(200),
                            label = "iconScale",
                        )
                        val container by animateColorAsState(
                            targetValue = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                            animationSpec = tween(200),
                            label = "iconColor",
                        )
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = container,
                            border = if (selected) {
                                BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                            } else {
                                null
                            },
                            modifier = Modifier
                                .scale(scale)
                                .clickable { icon = candidate },
                        ) {
                            Column(
                                Modifier.padding(vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Icon(
                                    candidate.imageVector(),
                                    contentDescription = candidate.label(),
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    candidate.label(),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(name.trim(), icon) }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

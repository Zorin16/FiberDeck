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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DevicesOther
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fiberdeck.data.DeviceIcon
import app.fiberdeck.data.DeviceListLogic
import app.fiberdeck.data.DeviceSort
import app.fiberdeck.data.EnrichedDevice
import app.fiberdeck.router.ConnectedDevice
import app.fiberdeck.router.LinkType
import app.fiberdeck.router.PageResult
import app.fiberdeck.router.PanelWrite

@Composable
fun DevicesScreen(
    state: UiState,
    onOpenDevice: (ConnectedDevice) -> Unit,
    onDismissNewDevices: () -> Unit,
    onAlertsEnabled: (Boolean) -> Unit,
    onAlertInterval: (Int) -> Unit,
    onNotificationPermissionResult: () -> Unit,
) {
    val devices = state.snapshot?.devices
    when (devices) {
        null, is PageResult.Unavailable, is PageResult.Unparsed -> {
            val reason = when (devices) {
                is PageResult.Unavailable -> devices.reason
                is PageResult.Unparsed -> devices.reason
                else -> "Connect to the router to load the device list."
            }
            Column(Modifier.fillMaxSize()) {
                AlertsCard(
                    state = state,
                    onAlertsEnabled = onAlertsEnabled,
                    onAlertInterval = onAlertInterval,
                    onNotificationPermissionResult = onNotificationPermissionResult,
                    modifier = Modifier.padding(20.dp),
                )
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    EmptyDevices(reason)
                }
            }
        }
        is PageResult.Ok -> {
            var query by rememberSaveable { mutableStateOf("") }
            var sortName by rememberSaveable { mutableStateOf(DeviceSort.ONLINE_FIRST.name) }
            val sort = runCatching { DeviceSort.valueOf(sortName) }
                .getOrDefault(DeviceSort.ONLINE_FIRST)
            val enriched = remember(devices.value, state.profiles, state.history) {
                DeviceListLogic.enrich(devices.value, state.profiles, state.history)
            }
            val visible = remember(enriched, query, sort) {
                DeviceListLogic.filterSort(enriched, query, sort)
            }
            val online = enriched.count { it.device.online != false }

            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "new-devices") {
                    NewDevicesBanner(state, enriched, onDismissNewDevices)
                }
                item(key = "summary") {
                    AnimatedContent(
                        targetState = "$online of ${enriched.size} devices online",
                        transitionSpec = {
                            fadeIn(tween(300)) togetherWith fadeOut(tween(200))
                        },
                        label = "deviceSummary",
                    ) { text ->
                        Text(
                            text,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                item(key = "search") {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Search name, IP, MAC, vendor…") },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        trailingIcon = {
                            AnimatedVisibility(
                                visible = query.isNotEmpty(),
                                enter = fadeIn(tween(200)),
                                exit = fadeOut(tween(150)),
                            ) {
                                IconButton(onClick = { query = "" }) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item(key = "sort") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val options = listOf(
                            DeviceSort.ONLINE_FIRST to "Online first",
                            DeviceSort.NAME to "Name",
                            DeviceSort.IP_ADDRESS to "IP address",
                            DeviceSort.LAST_SEEN to "Last seen",
                            DeviceSort.VENDOR to "Vendor",
                        )
                        options.forEach { (value, label) ->
                            FilterChip(
                                selected = sort == value,
                                onClick = { sortName = value.name },
                                label = { Text(label) },
                            )
                        }
                    }
                }
                if (visible.isEmpty()) {
                    item(key = "empty") {
                        EmptyDevices(
                            if (enriched.isEmpty()) {
                                "The router reported no devices. If things " +
                                    "are connected, refresh once — some " +
                                    "firmware updates this list lazily."
                            } else {
                                "No devices match “$query”. Try a name, IP " +
                                    "address, MAC address or vendor."
                            },
                        )
                    }
                }
                items(
                    items = visible,
                    key = { it.macAddress ?: it.device.ipAddress ?: it.displayName },
                ) { item ->
                    DeviceRow(
                        enriched = item,
                        state = state,
                        modifier = Modifier.animateItem(tween(350)),
                        onClick = { onOpenDevice(item.device) },
                    )
                }
                item(key = "alerts") {
                    AlertsCard(
                        state = state,
                        onAlertsEnabled = onAlertsEnabled,
                        onAlertInterval = onAlertInterval,
                        onNotificationPermissionResult = onNotificationPermissionResult,
                    )
                }
            }
        }
    }
}

@Composable
private fun NewDevicesBanner(
    state: UiState,
    enriched: List<EnrichedDevice>,
    onDismiss: () -> Unit,
) {
    AnimatedVisibility(
        visible = state.newDeviceMacs.isNotEmpty(),
        enter = fadeIn(tween(300)) + expandVertically(tween(300)),
        exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
    ) {
        val names = state.newDeviceMacs.map { mac ->
            enriched.firstOrNull { PanelWrite.macEquals(it.device.macAddress, mac) }
                ?.displayName ?: mac
        }
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.NotificationsActive,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    if (names.size == 1) {
                        "New device never seen before: ${names.first()}. " +
                            "Tap it below to name or block it."
                    } else {
                        "${names.size} new devices never seen before: " +
                            names.joinToString(", ") + "."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Dismiss")
                }
            }
        }
    }
}

@Composable
private fun AlertsCard(
    state: UiState,
    onAlertsEnabled: (Boolean) -> Unit,
    onAlertInterval: (Int) -> Unit,
    onNotificationPermissionResult: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { onNotificationPermissionResult() }

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "New-device alerts",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "Off by default. When on, FiberDeck checks in the " +
                            "background and notifies you when a never-seen " +
                            "MAC address joins.",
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
                            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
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
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "Check every",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(15, 30, 60).forEach { minutes ->
                            FilterChip(
                                selected = state.alertIntervalMinutes == minutes,
                                onClick = { onAlertInterval(minutes) },
                                label = { Text("$minutes min") },
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Each check logs in once, only on Wi-Fi whose " +
                            "gateway matches your saved router, and never " +
                            "retries a rejected password. Heads-up: the " +
                            "router allows one admin session, so a check " +
                            "will kick anyone using the web panel (and " +
                            "vice versa). If the saved password is " +
                            "rejected, alerts turn themselves off.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    AnimatedVisibility(
                        visible = !state.notificationsAllowed,
                        enter = fadeIn(tween(250)) + expandVertically(tween(250)),
                        exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
                    ) {
                        Column {
                            Spacer(Modifier.height(12.dp))
                            Text(
                                "Notifications are not allowed for " +
                                    "FiberDeck, so new devices will be " +
                                    "recorded in history but no " +
                                    "notification can be shown.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                Spacer(Modifier.height(8.dp))
                                Button(
                                    onClick = {
                                        permissionLauncher.launch(
                                            Manifest.permission.POST_NOTIFICATIONS,
                                        )
                                    },
                                    shape = RoundedCornerShape(16.dp),
                                ) {
                                    Text("Allow notifications")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceRow(
    enriched: EnrichedDevice,
    state: UiState,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val device = enriched.device
    val online = device.online != false
    val mac = enriched.macAddress
    val blockState = app.fiberdeck.router.deviceBlockState(
        mac = mac,
        ip = device.ipAddress,
        macFilter = (state.controlState?.macFilter as? PageResult.Ok)?.value,
        ipFilter = (state.controlState?.ipFilter as? PageResult.Ok)?.value,
    )
    val macBlocked = blockState ==
        app.fiberdeck.router.DeviceBlockState.WIFI_BLOCKED ||
        blockState == app.fiberdeck.router.DeviceBlockState.BOTH
    val ipBlocked = blockState ==
        app.fiberdeck.router.DeviceBlockState.INTERNET_BLOCKED ||
        blockState == app.fiberdeck.router.DeviceBlockState.BOTH
    val listedUnconfirmed = blockState ==
        app.fiberdeck.router.DeviceBlockState.LISTED_UNCONFIRMED

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        modifier = modifier
            .fillMaxWidth()
            .clickable { onClick() },
    ) {
        Row(
            Modifier.padding(16.dp),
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
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    if (enriched.profile != null && enriched.icon != DeviceIcon.OTHER) {
                        enriched.icon.imageVector()
                    } else {
                        when (device.linkType) {
                            LinkType.WIFI -> Icons.Rounded.Wifi
                            LinkType.LAN -> Icons.Rounded.Cable
                            LinkType.UNKNOWN -> Icons.Rounded.DevicesOther
                        }
                    },
                    contentDescription = null,
                    modifier = Modifier.padding(12.dp),
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                AnimatedContent(
                    targetState = enriched.displayName,
                    transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
                    label = "rowName",
                ) { name ->
                    Text(
                        name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
                val details = listOfNotNull(
                    device.ipAddress,
                    device.macAddress,
                    enriched.vendor,
                    when (device.linkType) {
                        LinkType.WIFI -> device.ssid?.let { "Wi-Fi · $it" } ?: "Wi-Fi"
                        LinkType.LAN -> "LAN cable"
                        LinkType.UNKNOWN -> null
                    },
                ).joinToString("  ·  ")
                if (details.isNotEmpty()) {
                    Text(
                        details,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
                val duration = formatDuration(device.connectedSeconds)
                val lease = formatDuration(device.leaseSeconds)
                val usage = listOfNotNull(
                    formatBytes(device.bytesReceived)?.let { "↓ $it" },
                    formatBytes(device.bytesSent)?.let { "↑ $it" },
                ).joinToString("  ")
                val meta = listOfNotNull(
                    duration?.let { "Connected $it" },
                    lease?.let { "Lease $it" },
                    device.signalDbm?.let { "$it dBm" },
                    usage.takeIf { it.isNotEmpty() },
                    enriched.history?.let {
                        "Last seen ${formatDateTime(it.lastSeenMillis)}"
                    },
                ).joinToString("  ·  ")
                if (meta.isNotEmpty()) {
                    Text(
                        meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
                AnimatedVisibility(
                    visible = macBlocked || ipBlocked || listedUnconfirmed,
                    enter = fadeIn(tween(250)) + expandVertically(tween(250)),
                    exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
                ) {
                    Row(
                        Modifier.padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (macBlocked) {
                            BlockBadge("Wi-Fi blocked", Icons.Rounded.WifiOff)
                        }
                        if (ipBlocked) {
                            BlockBadge("Internet blocked", Icons.Rounded.Block)
                        }
                        if (listedUnconfirmed) {
                            BlockBadge(
                                "Block listed — not confirmed on",
                                Icons.Rounded.Block,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            StatusPill(online = online, known = device.online != null)
        }
    }
}

@Composable
private fun BlockBadge(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(5.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun StatusPill(online: Boolean, known: Boolean) {
    Surface(
        shape = RoundedCornerShape(50),
        color = when {
            !known -> MaterialTheme.colorScheme.surfaceContainerHighest
            online -> MaterialTheme.colorScheme.primaryContainer
            else -> MaterialTheme.colorScheme.surfaceContainerHighest
        },
        contentColor = when {
            known && online -> MaterialTheme.colorScheme.onPrimaryContainer
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
    ) {
        AnimatedContent(
            targetState = when {
                !known -> "Seen"
                online -> "Online"
                else -> "Offline"
            },
            transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
            label = "statusPill",
        ) { text ->
            Text(
                text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun EmptyDevices(reason: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                Icons.Rounded.DevicesOther,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(52.dp),
            )
            Spacer(Modifier.height(14.dp))
            Text(
                "No devices to show",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                reason,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

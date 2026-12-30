package app.fiberdeck.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.PublicOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fiberdeck.router.PageResult
import app.fiberdeck.router.RouterSnapshot

@Composable
fun DashboardScreen(
    snapshot: RouterSnapshot,
    host: String,
    traffic: TrafficUiState,
    live: DashboardLiveUiState,
    onStartLive: () -> Unit,
    onStopLive: () -> Unit,
) {
    // Live stats poll only while the dashboard is visible/foreground.
    val context = androidx.compose.ui.platform.LocalContext.current
    val activity = context as? androidx.activity.ComponentActivity
    androidx.compose.runtime.DisposableEffect(activity) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> onStartLive()
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> onStopLive()
                else -> Unit
            }
        }
        activity?.lifecycle?.addObserver(observer)
        if (activity?.lifecycle?.currentState
                ?.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) == true
        ) {
            onStartLive()
        }
        onDispose {
            activity?.lifecycle?.removeObserver(observer)
            onStopLive()
        }
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "hero") { InternetHero(snapshot, host) }
        item(key = "live") { LiveStatsCard(traffic, live) }
        item(key = "optical") {
            when (val optical = snapshot.optical) {
                is PageResult.Ok -> SectionCard("Fiber signal") {
                    OpticalGauge(optical.value, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    InfoRow("Tx optical power", optical.value.txPowerDbm?.let { formatDbm(it) })
                    InfoRow("Working voltage", optical.value.voltageMv?.let { "$it mV" })
                    InfoRow("Bias current", optical.value.biasCurrentMa?.let { "$it mA" })
                    InfoRow("Temperature", optical.value.temperatureC?.let { "$it °C" })
                    InfoRow("Sending status", optical.value.sendingStatus)
                }
                is PageResult.Unavailable -> UnavailableCard("Fiber signal", optical.reason)
                is PageResult.Unparsed -> UnavailableCard("Fiber signal", optical.reason)
            }
        }
        item(key = "wan") {
            when (val wan = snapshot.wan) {
                is PageResult.Ok -> SectionCard("Internet connection") {
                    val connections = wan.value
                    if (connections.isEmpty()) {
                        Text(
                            "The router reported no WAN connections.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    connections.forEachIndexed { index, conn ->
                        if (index > 0) Spacer(Modifier.height(14.dp))
                        Text(
                            conn.name ?: conn.serviceType ?: "WAN connection",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        InfoRow("Status", conn.status)
                        InfoRow("IP address", conn.ipAddress)
                        InfoRow("Gateway", conn.gateway)
                        InfoRow(
                            "DNS",
                            conn.dnsServers.takeIf { it.isNotEmpty() }?.joinToString(", "),
                        )
                        InfoRow("Subnet mask", conn.subnetMask)
                        InfoRow("VLAN / priority", conn.vlanId)
                        InfoRow("Address mode", conn.ipMode)
                        InfoRow("Connected for", formatDuration(conn.uptimeSeconds))
                        InfoRow("Data sent", formatBytes(conn.bytesSent))
                        InfoRow("Data received", formatBytes(conn.bytesReceived))
                        InfoRow("Packets sent", conn.packetsSent?.toString())
                        InfoRow(
                            "Packets received",
                            conn.packetsReceived?.toString(),
                        )
                    }
                }
                is PageResult.Unavailable ->
                    UnavailableCard("Internet connection", wan.reason)
                is PageResult.Unparsed ->
                    UnavailableCard("Internet connection", wan.reason)
            }
        }
        item(key = "device") {
            when (val info = snapshot.deviceInfo) {
                is PageResult.Ok -> SectionCard("Router") {
                    InfoRow("Model", info.value.productName)
                    InfoRow("Description", info.value.description)
                    InfoRow("Serial number", info.value.serialNumber)
                    InfoRow("MAC address", info.value.macAddress)
                    InfoRow("Hardware version", info.value.hardwareVersion)
                    InfoRow("Software version", info.value.softwareVersion)
                    InfoRow("CPU usage", info.value.cpuUsagePercent?.let { "$it%" })
                    InfoRow("Memory usage", info.value.memoryUsagePercent?.let { "$it%" })
                    InfoRow("Uptime", formatDuration(info.value.uptimeSeconds))
                    InfoRow("ONT registration", info.value.ontRegistrationStatus)
                }
                is PageResult.Unavailable -> UnavailableCard("Router", info.reason)
                is PageResult.Unparsed -> UnavailableCard("Router", info.reason)
            }
        }
        if (snapshot.discoveredPages.isNotEmpty()) {
            item(key = "panel") {
                SectionCard("Panel") {
                    InfoRow(
                        "Pages discovered",
                        snapshot.discoveredPages.size.toString(),
                    )
                    Text(
                        "FiberDeck reads the panel's own menu to find the right " +
                            "pages on this firmware, instead of guessing addresses.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun InternetHero(snapshot: RouterSnapshot, host: String) {
    val wan = snapshot.internetWan
    val connected = wan?.isConnected == true
    val wanKnown = snapshot.wan is PageResult.Ok
    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (connected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            contentColor = if (connected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(22.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
                    modifier = Modifier.size(52.dp),
                ) {
                    Icon(
                        if (connected) Icons.Rounded.Public else Icons.Rounded.PublicOff,
                        contentDescription = null,
                        modifier = Modifier.padding(13.dp),
                    )
                }
                Spacer(Modifier.width(16.dp))
                Column {
                    AnimatedContent(
                        targetState = when {
                            connected -> "Internet is up"
                            wanKnown -> "Internet is down"
                            else -> "Internet status unknown"
                        },
                        transitionSpec = {
                            fadeIn(tween(300)) togetherWith fadeOut(tween(200))
                        },
                        label = "internetStatus",
                    ) { text ->
                        Text(
                            text,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Text(
                        when {
                            wan?.ipAddress != null -> "WAN IP ${wan.ipAddress} · panel $host"
                            connected -> "WAN connected · panel $host"
                            wanKnown -> "Panel $host answered; no connected WAN reported"
                            else -> "Connected to panel $host; WAN page not readable yet"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HeroStat(
                    label = "Devices online",
                    value = snapshot.onlineDeviceCount?.toString() ?: "—",
                    modifier = Modifier.weight(1f),
                )
                HeroStat(
                    label = "Fiber Rx",
                    value = (snapshot.optical as? PageResult.Ok)?.value?.rxPowerDbm
                        ?.let { formatDbm(it) } ?: "—",
                    modifier = Modifier.weight(1f),
                )
                HeroStat(
                    label = "Model",
                    value = (snapshot.deviceInfo as? PageResult.Ok)?.value?.productName ?: "—",
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun HeroStat(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
        modifier = modifier,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (label == "Devices online") {
                    Icon(
                        Icons.Rounded.Devices,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                }
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(2.dp))
            AnimatedContent(
                targetState = value,
                transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(200)) },
                label = "heroStat",
            ) { text ->
                Text(
                    text,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Live stats (v1.8.0): download/upload Mbps (+ MB/s) and packet
 * totals/rates from router counters; ping + measured packet loss
 * from real probes. Animated numbers, sparkline, honest labels.
 */
@Composable
private fun LiveStatsCard(traffic: TrafficUiState, live: DashboardLiveUiState) {
    val rates = traffic.liveRates
    val counter = traffic.selected
    val internet = app.fiberdeck.data.LiveStatsLogic.rollingPing(live.internetSamples)
    val gateway = app.fiberdeck.data.LiveStatsLogic.rollingPing(live.gatewaySamples)
    SectionCard("Live internet") {
        AnimatedContent(
            targetState = rates != null,
            transitionSpec = { fadeIn(tween(350)) togetherWith fadeOut(tween(200)) },
            label = "liveStats",
        ) { hasRates ->
            if (!hasRates) {
                Text(
                    when (traffic.status) {
                        TrafficStatus.UNAVAILABLE ->
                            "No traffic counters could be read from the " +
                                "router (Wi-Fi, LAN and PON sources were " +
                                "checked), so live speed cannot be measured."
                        TrafficStatus.SESSION_EXPIRED ->
                            "Router session expired — tap refresh to reconnect; " +
                                "live stats resume after that."
                        else -> "Measuring live speed from router counters…"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        LiveSpeedReadout(
                            label = "Download",
                            mbps = rates?.downMbps,
                            mbpsSecondary = rates?.downMBps,
                            modifier = Modifier.weight(1f),
                        )
                        LiveSpeedReadout(
                            label = "Upload",
                            mbps = rates?.upMbps,
                            mbpsSecondary = rates?.upMBps,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    LiveSparkline(traffic.rateHistory)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        InfoRow(
            "Packets received",
            counter?.rxPackets?.let {
                "${app.fiberdeck.data.LiveStatsLogic.formatCount(it)} · " +
                    app.fiberdeck.data.LiveStatsLogic.formatPps(rates?.downPps)
            },
        )
        InfoRow(
            "Packets sent",
            counter?.txPackets?.let {
                "${app.fiberdeck.data.LiveStatsLogic.formatCount(it)} · " +
                    app.fiberdeck.data.LiveStatsLogic.formatPps(rates?.upPps)
            },
        )
        InfoRow(
            "Ping (internet)",
            if (internet.sent == 0) null else
                "${app.fiberdeck.data.LiveStatsLogic.formatMs(internet.avgMs)} avg · " +
                    "jitter ${app.fiberdeck.data.LiveStatsLogic.formatMs(internet.jitterMs)}",
        )
        InfoRow(
            "Ping (router)",
            if (gateway.sent == 0) null else
                "${app.fiberdeck.data.LiveStatsLogic.formatMs(gateway.avgMs)} avg · " +
                    "jitter ${app.fiberdeck.data.LiveStatsLogic.formatMs(gateway.jitterMs)}",
        )
        InfoRow(
            "Packet loss (measured)",
            if (internet.sent == 0) null else
                "${app.fiberdeck.data.LiveStatsLogic.formatLoss(internet)} " +
                    "(${internet.sent - internet.received}/${internet.sent} probes)",
        )
        if (counter != null && counter.rxBytes == null) {
            Text(
                "This source reports packets only, so packet rate is " +
                    "shown and byte speed is unavailable — it is not " +
                    "estimated from packet counts.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
        }
        Text(
            "Speed and packets come from the router's " +
                "${counter?.label ?: "traffic"} counter" +
                (counter?.sourcePage?.let { " ($it)" } ?: "") +
                ". Loss is measured with " +
                (if (live.internetMethod ==
                        app.fiberdeck.data.PingMethod.TCP_CONNECT
                    ) "TCP-connect" else "ICMP") +
                " ping probes — the router does not report loss itself.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LiveSpeedReadout(
    label: String,
    mbps: Double?,
    mbpsSecondary: Double?,
    modifier: Modifier = Modifier,
) {
    val animated by androidx.compose.animation.core.animateFloatAsState(
        targetValue = (mbps ?: 0.0).toFloat(),
        animationSpec = tween(600),
        label = "liveSpeed",
    )
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    app.fiberdeck.data.LiveStatsLogic.formatMbps(
                        animated.toDouble(),
                    ),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    "Mbps",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            Text(
                app.fiberdeck.data.LiveStatsLogic.formatMBps(mbpsSecondary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LiveSparkline(history: List<RatePoint>) {
    val downColor = MaterialTheme.colorScheme.primary
    val upColor = MaterialTheme.colorScheme.tertiary
    androidx.compose.foundation.Canvas(
        Modifier
            .fillMaxWidth()
            .height(56.dp),
    ) {
        if (history.size < 2) return@Canvas
        val maxBps = history.maxOf { maxOf(it.downBps, it.upBps) }
            .coerceAtLeast(1.0)
        fun points(selector: (RatePoint) -> Double) =
            history.mapIndexed { index, point ->
                androidx.compose.ui.geometry.Offset(
                    x = size.width * index / (history.size - 1),
                    y = size.height -
                        (size.height * (selector(point) / maxBps)).toFloat(),
                )
            }
        for ((selector, color) in listOf(
            ({ p: RatePoint -> p.downBps }) to downColor,
            ({ p: RatePoint -> p.upBps }) to upColor,
        )) {
            val pts = points(selector)
            for (i in 0 until pts.size - 1) {
                drawLine(
                    color = color,
                    start = pts[i],
                    end = pts[i + 1],
                    strokeWidth = 3f,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            }
        }
    }
}

package app.fiberdeck.ui

import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.fiberdeck.data.UsageHistoryLogic
import app.fiberdeck.router.CounterScope
import app.fiberdeck.router.LinkType
import app.fiberdeck.router.PageResult
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/**
 * Traffic tab (Batch 4): live bandwidth from router counters, recorded
 * usage history, phone-side speed test, ping test.
 *
 * Live polling runs only while the Bandwidth segment is visible and
 * the app is foregrounded (DisposableEffect + lifecycle observer);
 * leaving the tab/segment or backgrounding stops it. No background
 * polling, ever.
 */

enum class TrafficSegment { BANDWIDTH, USAGE, SPEED, PING }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrafficScreen(
    state: UiState,
    onStartPolling: () -> Unit,
    onStopPolling: () -> Unit,
    onProbe: () -> Unit,
    onResume: () -> Unit,
    onSelectCounter: (String) -> Unit,
    onClearUsage: () -> Unit,
    onStartSpeed: () -> Unit,
    onCancelSpeed: () -> Unit,
    onStartPing: (String) -> Unit,
    onStopPing: () -> Unit,
    onDismissMessage: () -> Unit,
) {
    var segment by remember { mutableStateOf(TrafficSegment.BANDWIDTH) }
    val context = LocalContext.current
    val activity = context as? ComponentActivity

    DisposableEffect(segment, activity) {
        if (segment != TrafficSegment.BANDWIDTH) {
            onStopPolling()
            return@DisposableEffect onDispose { }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> onStartPolling()
                Lifecycle.Event.ON_PAUSE -> onStopPolling()
                else -> Unit
            }
        }
        activity?.lifecycle?.addObserver(observer)
        if (activity?.lifecycle?.currentState
                ?.isAtLeast(Lifecycle.State.RESUMED) == true
        ) {
            onStartPolling()
        }
        onDispose {
            activity?.lifecycle?.removeObserver(observer)
            onStopPolling()
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "banner") {
            ActionMessageBanner(state.actionMessage, onDismissMessage, state.fullDiagnostics)
        }
        item(key = "header") {
            Column {
                Text(
                    "Traffic",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "Router counters, recorded usage, and this phone's " +
                        "own speed and ping tests.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item(key = "segments") {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                val segments = listOf(
                    TrafficSegment.BANDWIDTH to "Bandwidth",
                    TrafficSegment.USAGE to "Usage",
                    TrafficSegment.SPEED to "Speed",
                    TrafficSegment.PING to "Ping",
                )
                segments.forEachIndexed { index, (value, label) ->
                    SegmentedButton(
                        selected = segment == value,
                        onClick = { segment = value },
                        shape = SegmentedButtonDefaults.itemShape(
                            index = index, count = segments.size,
                        ),
                    ) { Text(label, maxLines = 1) }
                }
            }
        }
        item(key = "segment-content") {
            AnimatedContent(
                targetState = segment,
                transitionSpec = {
                    fadeIn(tween(300)) togetherWith fadeOut(tween(180))
                },
                label = "trafficSegment",
            ) { current ->
                when (current) {
                    TrafficSegment.BANDWIDTH -> BandwidthSection(
                        state = state,
                        onProbe = onProbe,
                        onResume = onResume,
                        onSelectCounter = onSelectCounter,
                    )
                    TrafficSegment.USAGE -> UsageSection(
                        state = state,
                        onSelectCounter = onSelectCounter,
                        onClearUsage = onClearUsage,
                        onProbe = onProbe,
                    )
                    TrafficSegment.SPEED -> SpeedSection(
                        state = state,
                        onStart = onStartSpeed,
                        onCancel = onCancelSpeed,
                    )
                    TrafficSegment.PING -> PingSection(
                        state = state,
                        onStart = onStartPing,
                        onStop = onStopPing,
                    )
                }
            }
        }
    }
}

@Composable
private fun BandwidthSection(
    state: UiState,
    onProbe: () -> Unit,
    onResume: () -> Unit,
    onSelectCounter: (String) -> Unit,
) {
    val traffic = state.traffic
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        AnimatedContent(
            targetState = traffic.status,
            transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(180)) },
            label = "trafficStatus",
        ) { status ->
            when (status) {
                TrafficStatus.IDLE, TrafficStatus.PROBING -> SectionCard(
                    "Live bandwidth",
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            Modifier.size(22.dp), strokeWidth = 2.5.dp,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "Looking for byte counters on the router's " +
                                "status pages…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                TrafficStatus.UNAVAILABLE -> CountersUnavailableCard(
                    state = state, onProbe = onProbe,
                )
                TrafficStatus.SESSION_EXPIRED,
                TrafficStatus.UNREACHABLE,
                TrafficStatus.ERROR,
                -> SectionCard("Live bandwidth stopped") {
                    Text(
                        traffic.message ?: "Live bandwidth is not running.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onResume) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = null,
                            Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Resume")
                    }
                    if (traffic.counters.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "Last read counters are kept below; they are " +
                                "not updating.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                TrafficStatus.LIVE -> LiveBandwidthCard(
                    state = state, onSelectCounter = onSelectCounter,
                )
            }
        }
        if (traffic.status != TrafficStatus.LIVE &&
            traffic.counters.isNotEmpty()
        ) {
            LiveBandwidthCard(state = state, onSelectCounter = onSelectCounter)
        }
        SectionCard("About these numbers") {
            Text(
                "Rates come from the router's own cumulative byte " +
                    "counters, read about every 2 seconds while this " +
                    "screen is open. Polling stops when you leave or " +
                    "background the app — FiberDeck never polls the " +
                    "router in the background for this graph.\n\n" +
                    "This firmware family has no per-device counters, " +
                    "so FiberDeck cannot show one phone's usage inside " +
                    "a shared Wi-Fi network. Where an SSID or LAN-port " +
                    "total exists and exactly one known device uses " +
                    "it, that is labelled as the SSID/port total.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LiveBandwidthCard(
    state: UiState,
    onSelectCounter: (String) -> Unit,
) {
    val traffic = state.traffic
    val selected = traffic.selected
    SectionCard("Live bandwidth") {
        if (traffic.counters.size > 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(traffic.counters, key = { it.id }) { counter ->
                    FilterChip(
                        modifier = Modifier.animateItem(tween(350)),
                        selected = counter.id == selected?.id,
                        onClick = { onSelectCounter(counter.id) },
                        label = { Text(counter.label) },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            RateReadout(
                label = "Download",
                bps = traffic.downBps,
                download = true,
            )
            RateReadout(
                label = "Upload",
                bps = traffic.upBps,
                download = false,
            )
        }
        Spacer(Modifier.height(12.dp))
        RateGraph(traffic.rateHistory, Modifier.fillMaxWidth().height(140.dp))
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (traffic.polling) {
                    "Updating every ~2 s"
                } else {
                    "Not updating"
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            traffic.lastReadAtMillis?.let { at ->
                Text(
                    "Read ${formatClock(at)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (selected != null) {
            Spacer(Modifier.height(12.dp))
            InfoRow("Counter", selected.label)
            InfoRow("Total received", formatBytes(selected.rxBytes))
            InfoRow("Total sent", formatBytes(selected.txBytes))
            selected.rxPackets?.let {
                InfoRow("Packets received", "%,d".format(it))
            }
            selected.txPackets?.let {
                InfoRow("Packets sent", "%,d".format(it))
            }
            attributionNote(state, selected)?.let { note ->
                Spacer(Modifier.height(8.dp))
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (selected.mappingAssumed) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "This page named no counter fields, so download/" +
                        "upload order is assumed from the standard " +
                        "TR-098 layout and could be swapped on this " +
                        "firmware. Totals are still the router's own.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/**
 * Explicitly-labelled attribution: only when exactly one known online
 * device uses the SSID / wired side, and always worded as the
 * SSID/port total — never as measured per-device usage.
 */
private fun attributionNote(
    state: UiState,
    counter: app.fiberdeck.router.TrafficCounter,
): String? {
    val devices = (state.snapshot?.devices as? PageResult.Ok)?.value
        ?: return null
    val online = devices.filter { it.online != false }
    return when (counter.scope) {
        CounterScope.SSID -> {
            val users = online.filter {
                it.ssid.equals(counter.label, ignoreCase = true)
            }
            if (users.size == 1) {
                val device = users.single()
                val name = state.profiles[
                    app.fiberdeck.router.PanelWrite.normalizeMac(device.macAddress)
                ]?.customName ?: device.displayName
                "Only one known device ($name) is on ${counter.label} " +
                    "right now, so this SSID total is effectively " +
                    "theirs at the moment — it is still the SSID " +
                    "counter, not a per-device measurement."
            } else {
                null
            }
        }
        CounterScope.LAN_PORT -> {
            val wired = online.filter { it.linkType == LinkType.LAN }
            if (wired.size == 1) {
                val device = wired.single()
                val name = state.profiles[
                    app.fiberdeck.router.PanelWrite.normalizeMac(device.macAddress)
                ]?.customName ?: device.displayName
                "Only one known wired device ($name) is online, so " +
                    "this ${counter.label} total is effectively " +
                    "theirs at the moment — it is still the port " +
                    "counter, not a per-device measurement."
            } else {
                null
            }
        }
        else -> null
    }
}

@Composable
private fun RateReadout(label: String, bps: Double?, download: Boolean) {
    val animated by animateFloatAsState(
        targetValue = (bps ?: 0.0).toFloat(),
        animationSpec = tween(600),
        label = "rate$label",
    )
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (download) {
                    Icons.Rounded.ArrowDownward
                } else {
                    Icons.Rounded.ArrowUpward
                },
                contentDescription = null,
                tint = if (download) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.tertiary
                },
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedContent(
            targetState = if (bps == null) "—" else formatRate(animated.toDouble()),
            transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(120)) },
            label = "rateValue$label",
        ) { text ->
            Text(
                text,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun RateGraph(history: List<RatePoint>, modifier: Modifier = Modifier) {
    val downColor = MaterialTheme.colorScheme.primary
    val upColor = MaterialTheme.colorScheme.tertiary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val maxValue = history.maxOfOrNull { maxOf(it.downBps, it.upBps) }
        ?.takeIf { it > 0 } ?: 1.0
    val animatedMax by animateFloatAsState(
        targetValue = maxValue.toFloat(),
        animationSpec = tween(600),
        label = "graphMax",
    )
    Canvas(modifier) {
        val width = size.width
        val height = size.height
        // Grid lines at 25/50/75%.
        for (fraction in listOf(0.25f, 0.5f, 0.75f)) {
            drawLine(
                color = gridColor,
                start = Offset(0f, height * fraction),
                end = Offset(width, height * fraction),
                strokeWidth = 1f,
            )
        }
        if (history.size < 2) return@Canvas
        fun points(selector: (RatePoint) -> Double): List<Offset> =
            history.mapIndexed { index, point ->
                Offset(
                    x = width * index / (history.size - 1).coerceAtLeast(1),
                    y = height - (selector(point) / animatedMax)
                        .toFloat().coerceIn(0f, 1f) * (height - 8f) - 4f,
                )
            }
        fun drawSeries(selector: (RatePoint) -> Double, color: androidx.compose.ui.graphics.Color) {
            val pts = points(selector)
            val path = Path().apply {
                moveTo(pts.first().x, pts.first().y)
                pts.drop(1).forEach { lineTo(it.x, it.y) }
            }
            drawPath(path, color, style = Stroke(width = 3f))
            val fill = Path().apply {
                moveTo(pts.first().x, height)
                pts.forEach { lineTo(it.x, it.y) }
                lineTo(pts.last().x, height)
                close()
            }
            drawPath(fill, color.copy(alpha = 0.14f))
            drawCircle(color, radius = 4f, center = pts.last())
        }
        drawSeries({ it.downBps }, downColor)
        drawSeries({ it.upBps }, upColor)
    }
}

@Composable
private fun CountersUnavailableCard(state: UiState, onProbe: () -> Unit) {
    var showChecked by remember { mutableStateOf(false) }
    SectionCard("No traffic counters on this firmware") {
        Text(
            "FiberDeck checked the router's status pages and found no " +
                "WAN, SSID or LAN-port byte counters it can read, so " +
                "live bandwidth and recorded usage cannot be shown. " +
                "Nothing is estimated or invented to fill the gap.\n\n" +
                "This is expected on the plain old HG8245 panel, whose " +
                "status pages show connection state without counters. " +
                "If a firmware update adds packet statistics, use " +
                "Check again. The Speed and Ping tabs still work — " +
                "they measure this phone's own link.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onProbe) {
                Icon(
                    Icons.Rounded.Refresh,
                    contentDescription = null,
                    Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("Check again")
            }
            if (state.traffic.checkedPages.isNotEmpty()) {
                OutlinedButton(onClick = { showChecked = !showChecked }) {
                    Icon(
                        if (showChecked) {
                            Icons.Rounded.ExpandLess
                        } else {
                            Icons.Rounded.ExpandMore
                        },
                        contentDescription = null,
                        Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("What was checked")
                }
            }
        }
        AnimatedVisibility(
            visible = showChecked,
            enter = fadeIn(tween(300)) + expandVertically(tween(300)),
            exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
        ) {
            Column {
                Spacer(Modifier.height(12.dp))
                state.traffic.checkedPages.forEach { checked ->
                    Text(
                        "${checked.path} — ${checked.outcome}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                }
            }
        }
    }
}

// ---- usage history ---------------------------------------------------------

@Composable
private fun UsageSection(
    state: UiState,
    onSelectCounter: (String) -> Unit,
    onClearUsage: () -> Unit,
    onProbe: () -> Unit,
) {
    val samples = state.usageSamples
    val counters = state.traffic.counters
    val counterIds = (counters.map { it.id } + samples.map { it.counterId })
        .distinct()
    var selectedId by remember(counterIds) {
        mutableStateOf(
            state.traffic.selectedCounterId?.takeIf { it in counterIds }
                ?: counterIds.firstOrNull(),
        )
    }
    var confirmClear by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (counterIds.isEmpty()) {
            if (state.traffic.status == TrafficStatus.UNAVAILABLE) {
                CountersUnavailableCard(state = state, onProbe = onProbe)
            } else {
                SectionCard("Data usage history") {
                    Text(
                        "No usage recorded yet. History is built from " +
                            "real router counter reads — open Bandwidth " +
                            "first so FiberDeck can find and read the " +
                            "counters. Days FiberDeck never read the " +
                            "counters stay blank, not zero-filled.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            return@Column
        }
        val counterId = selectedId ?: counterIds.first()
        val label = counters.firstOrNull { it.id == counterId }?.label
            ?: prettifyCounterId(counterId)
        SectionCard("Data usage — $label") {
            if (counterIds.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(counterIds, key = { it }) { id ->
                        FilterChip(
                            selected = id == counterId,
                            onClick = {
                                selectedId = id
                                onSelectCounter(id)
                            },
                            label = {
                                Text(
                                    counters.firstOrNull { it.id == id }?.label
                                        ?: prettifyCounterId(id),
                                )
                            },
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            val zone = ZoneId.systemDefault()
            val daily = UsageHistoryLogic.dailyBuckets(
                samples, counterId, days = 7, zone = zone, today = LocalDate.now(zone),
            )
            val monthly = UsageHistoryLogic.monthlyBuckets(
                samples, counterId, months = 6, zone = zone,
                thisMonth = YearMonth.now(zone),
            )
            val today = daily.lastOrNull()
            val thisMonth = monthly.lastOrNull()
            InfoRow(
                "Today (recorded)",
                today?.let { formatBytes(it.totalBytes) },
            )
            InfoRow(
                "This month (recorded)",
                thisMonth?.let { formatBytes(it.totalBytes) },
            )
            Spacer(Modifier.height(12.dp))
            Text(
                "Last 7 days",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            UsageBars(
                buckets = daily.map {
                    it.label.substring(5) to it.totalBytes
                },
                modifier = Modifier.fillMaxWidth().height(110.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                "Last 6 months",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            UsageBars(
                buckets = monthly.map { it.label to it.totalBytes },
                modifier = Modifier.fillMaxWidth().height(90.dp),
            )
            val unknown = (daily + monthly).sumOf { it.unknownSamples }
            val hasGap = (daily + monthly).any { it.hasGap }
            if (unknown > 0 || hasGap) {
                Spacer(Modifier.height(12.dp))
                Text(
                    buildString {
                        if (hasGap) {
                            append(
                                "Some totals span gaps when FiberDeck " +
                                    "was not reading counters; those bytes " +
                                    "are real but their exact timing is " +
                                    "unknown. ",
                            )
                        }
                        if (unknown > 0) {
                            append(
                                "The counter reset $unknown time(s) " +
                                    "(router reboot), so traffic in those " +
                                    "moments is unknown and not counted.",
                            )
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Recorded on this phone from counter deltas only. " +
                    "Traffic while FiberDeck never read the counters " +
                    "is missing, so treat totals as a floor, not the " +
                    "ISP bill. Oldest samples are dropped after " +
                    "${UsageHistoryLogic.MAX_SAMPLES} entries.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { confirmClear = true }) {
                Icon(
                    Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("Clear history")
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear usage history?") },
            text = {
                Text(
                    "Deletes every recorded usage sample on this phone. " +
                        "Recording restarts from the next counter read. " +
                        "Nothing on the router changes.",
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmClear = false
                    onClearUsage()
                }) { Text("Clear") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun UsageBars(
    buckets: List<Pair<String, Long>>,
    modifier: Modifier = Modifier,
) {
    val barColor = MaterialTheme.colorScheme.primary
    val emptyColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val maxValue = buckets.maxOfOrNull { it.second }?.takeIf { it > 0 } ?: 1L
    val animatedMax by animateFloatAsState(
        targetValue = maxValue.toFloat(),
        animationSpec = tween(700),
        label = "usageMax",
    )
    Column {
        Canvas(modifier) {
            if (buckets.isEmpty()) return@Canvas
            val slot = size.width / buckets.size
            val barWidth = slot * 0.55f
            buckets.forEachIndexed { index, (_, value) ->
                val fraction = (value / animatedMax).coerceIn(0f, 1f)
                val barHeight = (size.height - 6f) * fraction
                val x = slot * index + (slot - barWidth) / 2
                drawRoundRect(
                    color = if (value > 0) barColor else emptyColor,
                    topLeft = Offset(
                        x,
                        size.height - maxOf(barHeight, 4f),
                    ),
                    size = Size(barWidth, maxOf(barHeight, 4f)),
                    cornerRadius = CornerRadius(6f, 6f),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth()) {
            buckets.forEach { (label, value) ->
                Column(
                    Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    Text(
                        if (value > 0) formatBytes(value) ?: "—" else "—",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private fun prettifyCounterId(id: String): String = when {
    id.startsWith("wan:") -> "WAN (${id.removePrefix("wan:")})"
    id.startsWith("ssid:") -> "SSID${id.removePrefix("ssid:")}"
    id.startsWith("lan:") -> "LAN${id.removePrefix("lan:")}"
    else -> id
}

/** Bytes/sec -> human rate. */
fun formatRate(bytesPerSecond: Double?): String {
    if (bytesPerSecond == null || bytesPerSecond < 0) return "—"
    val bits = bytesPerSecond * 8
    return when {
        bits >= 1_000_000 -> "%.1f Mbps".format(bits / 1_000_000)
        bits >= 1_000 -> "%.0f Kbps".format(bits / 1_000)
        else -> "%.0f bps".format(bits)
    }
}

fun formatClock(millis: Long): String =
    java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
        .format(java.util.Date(millis))

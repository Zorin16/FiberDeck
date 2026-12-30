package app.fiberdeck.ui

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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fiberdeck.data.PingLogic
import app.fiberdeck.data.PingMethod
import app.fiberdeck.data.SpeedPhase
import app.fiberdeck.data.SpeedTestLogic
import kotlin.math.log10

/**
 * Speed + ping sections of the Traffic tab (Batch 4). Both measure
 * THIS PHONE's link and say so; neither claims router totals.
 */

@Composable
fun SpeedSection(state: UiState, onStart: () -> Unit, onCancel: () -> Unit) {
    val speed = state.speed
    var confirmStart by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SectionCard("Speed test — this phone") {
            Text(
                "Measures this phone's connection (Wi-Fi + fiber) to " +
                    "Cloudflare's public test servers. It is not the " +
                    "router's total throughput, and other devices " +
                    "using the network will lower the result.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            val progress = speed.progress
            val result = speed.result
            val gaugeMbps = when {
                speed.running -> progress?.currentMbps
                result != null -> result.downloadMbps
                else -> null
            }
            SpeedGauge(
                mbps = gaugeMbps,
                phaseLabel = when {
                    speed.running -> when (progress?.phase) {
                        SpeedPhase.PING -> "Measuring ping…"
                        SpeedPhase.DOWNLOAD -> "Downloading…"
                        SpeedPhase.UPLOAD -> "Uploading…"
                        else -> "Starting…"
                    }
                    result != null -> "Download"
                    else -> "Not run yet"
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            InfoRow(
                "Ping",
                SpeedTestLogic.formatMs(result?.pingMs ?: progress?.pingMs)
                    .takeUnless { it == "—" },
            )
            InfoRow(
                "Jitter",
                SpeedTestLogic.formatMs(result?.jitterMs ?: progress?.jitterMs)
                    .takeUnless { it == "—" },
            )
            InfoRow(
                "Download",
                (result?.downloadMbps ?: progress?.downloadMbps)
                    ?.let { SpeedTestLogic.formatMbps(it) },
            )
            InfoRow(
                "Upload",
                result?.uploadMbps?.let { SpeedTestLogic.formatMbps(it) },
            )
            AnimatedVisibility(
                visible = speed.running,
                enter = fadeIn(tween(300)) + expandVertically(tween(300)),
                exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
            ) {
                Column {
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    progress?.bytesMoved?.takeIf { it > 0 }?.let { moved ->
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Moved ${formatBytes(moved)} so far",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = speed.error != null,
                enter = fadeIn(tween(300)) + expandVertically(tween(300)),
                exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
            ) {
                Column {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        speed.error ?: "",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            AnimatedContent(
                targetState = speed.running,
                transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
                label = "speedButton",
            ) { running ->
                if (running) {
                    OutlinedButton(onClick = onCancel) {
                        Icon(
                            Icons.Rounded.Stop,
                            contentDescription = null,
                            Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Cancel test")
                    }
                } else {
                    Button(onClick = { confirmStart = true }) {
                        Icon(
                            Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (result == null) "Start speed test" else "Run again",
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "Endpoint: speed.cloudflare.com (public, no account). " +
                    "If it is unreachable or changes, the test reports " +
                    "the failure instead of guessing a speed.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (confirmStart) {
        AlertDialog(
            onDismissRequest = { confirmStart = false },
            title = { Text("Start speed test?") },
            text = {
                Text(
                    "This uses real data — roughly 60-90 MB on a fast " +
                        "connection, less on a slow one (the test stops " +
                        "early once it can measure). On a metered or " +
                        "capped plan that counts against your allowance. " +
                        "You can cancel at any time.",
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmStart = false
                    onStart()
                }) { Text("Start") }
            },
            dismissButton = {
                TextButton(onClick = { confirmStart = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun SpeedGauge(
    mbps: Double?,
    phaseLabel: String,
    modifier: Modifier = Modifier,
) {
    // Log scale: 0.1 Mbps at the left stop, 1000 Mbps at the right.
    val fraction = mbps?.takeIf { it > 0 }?.let {
        ((log10(it) + 1) / 4).toFloat().coerceIn(0f, 1f)
    } ?: 0f
    val animated by animateFloatAsState(
        targetValue = fraction,
        animationSpec = tween(500),
        label = "speedGauge",
    )
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val arc = MaterialTheme.colorScheme.primary
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(200.dp)) {
            val stroke = 18.dp.toPx()
            val inset = stroke / 2 + 4.dp.toPx()
            val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
            val topLeft = Offset(inset, inset)
            drawArc(
                color = track,
                startAngle = 135f,
                sweepAngle = 270f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(
                    width = stroke,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                ),
            )
            if (mbps != null) {
                drawArc(
                    color = arc,
                    startAngle = 135f,
                    sweepAngle = 270f * animated,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(
                        width = stroke,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                    ),
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            AnimatedContent(
                targetState = SpeedTestLogic.formatMbps(mbps),
                transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(120)) },
                label = "speedValue",
            ) { text ->
                Text(
                    text,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
            Text(
                phaseLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---- ping ------------------------------------------------------------------

@Composable
fun PingSection(
    state: UiState,
    onStart: (String) -> Unit,
    onStop: () -> Unit,
) {
    val ping = state.ping
    var customHost by remember { mutableStateOf("") }
    var selectedHost by remember(state.host) { mutableStateOf(state.host) }
    val stats = remember(ping.samples) { PingLogic.stats(ping.samples) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SectionCard("Ping test") {
            Text(
                "Sends one ping per second from this phone. Ping the " +
                    "router to check Wi-Fi, or a public host to check " +
                    "the whole path to the internet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = selectedHost == state.host,
                    onClick = { selectedHost = state.host },
                    label = { Text("Router ${state.host}") },
                    enabled = !ping.running,
                )
                FilterChip(
                    selected = selectedHost == "1.1.1.1",
                    onClick = { selectedHost = "1.1.1.1" },
                    label = { Text("1.1.1.1") },
                    enabled = !ping.running,
                )
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = customHost,
                onValueChange = {
                    customHost = it
                    if (it.isNotBlank()) selectedHost = it.trim()
                },
                label = { Text("Custom host or IP") },
                singleLine = true,
                enabled = !ping.running,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            AnimatedContent(
                targetState = ping.running,
                transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) },
                label = "pingButton",
            ) { running ->
                if (running) {
                    OutlinedButton(onClick = onStop) {
                        Icon(
                            Icons.Rounded.Stop,
                            contentDescription = null,
                            Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Stop pinging ${ping.host}")
                    }
                } else {
                    Button(onClick = { onStart(selectedHost) }) {
                        Icon(
                            Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Start ping")
                    }
                }
            }
            AnimatedVisibility(
                visible = ping.method != null || ping.samples.isNotEmpty(),
                enter = fadeIn(tween(300)) + expandVertically(tween(300)),
                exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
            ) {
                Column {
                    Spacer(Modifier.height(16.dp))
                    ping.method?.let { method ->
                        Text(
                            when (method) {
                                PingMethod.ICMP -> "Method: ICMP ping"
                                PingMethod.TCP_CONNECT ->
                                    "Method: TCP connect timing (this " +
                                        "phone has no usable ping binary, " +
                                        "so these are handshake times, " +
                                        "not ICMP)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    PingGraph(
                        samples = ping.samples.map { it.millis },
                        modifier = Modifier.fillMaxWidth().height(120.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    InfoRow(
                        "Sent / received",
                        "${stats.sent} / ${stats.received}",
                    )
                    InfoRow(
                        "Packet loss",
                        if (stats.sent == 0) {
                            null
                        } else {
                            "%.1f%%".format(stats.lossPercent)
                        },
                    )
                    InfoRow("Min", stats.minMs?.let { SpeedTestLogic.formatMs(it) })
                    InfoRow(
                        "Average",
                        stats.avgMs?.let { SpeedTestLogic.formatMs(it) },
                    )
                    InfoRow("Max", stats.maxMs?.let { SpeedTestLogic.formatMs(it) })
                    InfoRow(
                        "Jitter",
                        stats.jitterMs?.let { SpeedTestLogic.formatMs(it) },
                    )
                    ping.samples.lastOrNull()?.let { last ->
                        InfoRow(
                            "Last",
                            last.millis?.let { SpeedTestLogic.formatMs(it) }
                                ?: "no reply",
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = ping.error != null,
                enter = fadeIn(tween(300)) + expandVertically(tween(300)),
                exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
            ) {
                Column {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        ping.error ?: "",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun PingGraph(samples: List<Double?>, modifier: Modifier = Modifier) {
    val lineColor = MaterialTheme.colorScheme.primary
    val lossColor = MaterialTheme.colorScheme.error
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val maxValue = samples.filterNotNull().maxOrNull()?.takeIf { it > 0 } ?: 1.0
    val animatedMax by animateFloatAsState(
        targetValue = maxValue.toFloat(),
        animationSpec = tween(500),
        label = "pingMax",
    )
    Canvas(modifier) {
        val width = size.width
        val height = size.height
        for (fraction in listOf(0.25f, 0.5f, 0.75f)) {
            drawLine(
                color = gridColor,
                start = Offset(0f, height * fraction),
                end = Offset(width, height * fraction),
                strokeWidth = 1f,
            )
        }
        if (samples.isEmpty()) return@Canvas
        val stepX = if (samples.size > 1) {
            width / (samples.size - 1)
        } else {
            width
        }
        var path: Path? = null
        samples.forEachIndexed { index, millis ->
            val x = stepX * index
            if (millis == null) {
                // Loss: red tick at the baseline, break the line.
                drawLine(
                    color = lossColor,
                    start = Offset(x, height - 14f),
                    end = Offset(x, height - 2f),
                    strokeWidth = 3f,
                )
                path?.let {
                    drawPath(it, lineColor, style = Stroke(width = 3f))
                }
                path = null
            } else {
                val y = height -
                    (millis / animatedMax).toFloat().coerceIn(0f, 1f) *
                    (height - 10f) - 5f
                val current = path
                if (current == null) {
                    path = Path().apply { moveTo(x, y) }
                } else {
                    current.lineTo(x, y)
                }
                drawCircle(lineColor, radius = 3f, center = Offset(x, y))
            }
        }
        path?.let { drawPath(it, lineColor, style = Stroke(width = 3f)) }
    }
}

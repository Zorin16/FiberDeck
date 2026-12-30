package app.fiberdeck.data

import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Ping test (Batch 4): router gateway + a public host, live graph,
 * packet loss, start/stop.
 *
 * Preferred method is real ICMP via /system/bin/ping when the device
 * ships it (most do), parsed line by line. When the binary is missing
 * or refuses to run, FiberDeck falls back to TCP-connect timing and
 * labels it as such — a TCP handshake is not ICMP and the UI never
 * pretends otherwise.
 */

enum class PingMethod { ICMP, TCP_CONNECT }

data class PingSample(
    val sequence: Int,
    /** Null = no reply (loss). */
    val millis: Double?,
)

data class PingStats(
    val sent: Int,
    val received: Int,
    val minMs: Double?,
    val avgMs: Double?,
    val maxMs: Double?,
    val jitterMs: Double?,
) {
    val lossPercent: Double
        get() = if (sent == 0) 0.0 else (sent - received) * 100.0 / sent
}

object PingLogic {

    /** Hosts the user can ping: IPv4, IPv6-ish, or a plain hostname. */
    fun isValidHost(host: String): Boolean {
        val trimmed = host.trim()
        if (trimmed.isEmpty() || trimmed.length > 253) return false
        if (trimmed.any { it.isWhitespace() || it in ";|&\$`\"'<>\\" }) return false
        return trimmed.matches(
            Regex("""[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?"""),
        ) && !trimmed.contains("..")
    }

    /**
     * Parses one /system/bin/ping reply line, e.g.
     * `64 bytes from 192.168.100.1: icmp_seq=3 ttl=64 time=1.23 ms`
     * (toybox and iputils variants; `time<1 ms` also handled).
     * Returns sequence to millis, or null for non-reply lines.
     */
    fun parsePingLine(line: String): Pair<Int, Double>? {
        if (!line.contains("bytes from", ignoreCase = true)) return null
        val seq = Regex("""icmp_seq[= ](\d+)""").find(line)
            ?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val time = Regex("""time[=<]([\d.]+)\s*ms""").find(line)
            ?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
        return seq to time
    }

    /** True for timeout / unreachable lines that count as a lost packet. */
    fun isLossLine(line: String): Boolean =
        line.contains("Destination Host Unreachable", ignoreCase = true) ||
            line.contains("Destination Net Unreachable", ignoreCase = true) ||
            line.contains("Request timeout", ignoreCase = true) ||
            line.contains("no answer yet", ignoreCase = true)

    fun stats(samples: List<PingSample>): PingStats {
        val times = samples.mapNotNull { it.millis }
        return PingStats(
            sent = samples.size,
            received = times.size,
            minMs = times.minOrNull(),
            avgMs = times.takeIf { it.isNotEmpty() }?.average(),
            maxMs = times.maxOrNull(),
            jitterMs = if (times.size >= 2) {
                times.zipWithNext { a, b -> abs(b - a) }.average()
            } else {
                null
            },
        )
    }
}

class PingEngine {

    @Volatile
    private var process: Process? = null

    @Volatile
    private var stopped = false

    fun stop() {
        stopped = true
        process?.destroy()
    }

    /**
     * One probe for the live dashboard: ICMP via /system/bin/ping
     * (`-c 1 -W 1`) when available, else TCP-connect timing. Returns
     * the method actually used and millis (null = no reply = loss).
     * A ping binary that cannot run at all falls back to TCP; a real
     * timeout stays an honest ICMP loss.
     */
    suspend fun pingOnce(host: String): Pair<PingMethod, Double?> =
        withContext(Dispatchers.IO) {
            val pingBinary = listOf("/system/bin/ping", "/system/xbin/ping")
                .firstOrNull { File(it).canExecute() }
            if (pingBinary != null) {
                try {
                    val proc = ProcessBuilder(
                        pingBinary, "-n", "-c", "1", "-W", "1", host,
                    ).redirectErrorStream(true).start()
                    val output = proc.inputStream.bufferedReader().readText()
                    proc.waitFor()
                    val reply = output.lineSequence()
                        .mapNotNull { PingLogic.parsePingLine(it) }
                        .firstOrNull()
                    if (reply != null) {
                        return@withContext PingMethod.ICMP to reply.second
                    }
                    if (output.contains("packets transmitted") ||
                        PingLogic.isLossLine(output)
                    ) {
                        return@withContext PingMethod.ICMP to null
                    }
                    // Binary ran but said nothing recognisable: fall
                    // through to TCP, labelled as such.
                } catch (_: Exception) {
                    // Fall through to TCP timing.
                }
            }
            PingMethod.TCP_CONNECT to tcpOnce(host)
        }

    private fun tcpOnce(host: String): Double? {
        val started = System.nanoTime()
        return try {
            try {
                Socket().use { it.connect(InetSocketAddress(host, 443), 1_000) }
            } catch (_: Exception) {
                Socket().use { it.connect(InetSocketAddress(host, 80), 1_000) }
            }
            (System.nanoTime() - started) / 1_000_000.0
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Pings [host] once per second until stopped / cancelled, emitting
     * each sample. Returns the method actually used. ICMP sequence gaps
     * become explicit loss samples so the graph and loss % stay honest.
     */
    suspend fun run(
        host: String,
        onMethod: (PingMethod) -> Unit,
        onSample: (PingSample) -> Unit,
    ): PingMethod = withContext(Dispatchers.IO) {
        stopped = false
        val pingBinary = listOf("/system/bin/ping", "/system/xbin/ping")
            .firstOrNull { File(it).canExecute() }
        if (pingBinary != null) {
            try {
                onMethod(PingMethod.ICMP)
                runIcmp(pingBinary, host, onSample)
                return@withContext PingMethod.ICMP
            } catch (e: Exception) {
                if (stopped || e is kotlinx.coroutines.CancellationException) {
                    throw e
                }
                // Binary exists but would not run (SELinux etc.): fall
                // through to TCP timing, labelled as such.
            }
        }
        onMethod(PingMethod.TCP_CONNECT)
        runTcp(host, onSample)
        PingMethod.TCP_CONNECT
    }

    private suspend fun runIcmp(
        binary: String,
        host: String,
        onSample: (PingSample) -> Unit,
    ) {
        // -n numeric, -i 1 one per second, -W 2 wait 2 s per reply.
        // No -c: runs until Stop destroys the process.
        val proc = ProcessBuilder(binary, "-n", "-i", "1", "-W", "2", host)
            .redirectErrorStream(true)
            .start()
        process = proc
        var expectedSeq: Int? = null
        var emitted = 0
        try {
            proc.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (stopped) break
                    val parsed = PingLogic.parsePingLine(line)
                    if (parsed != null) {
                        val (seq, millis) = parsed
                        // Fill sequence gaps with loss samples.
                        val expected = expectedSeq
                        if (expected != null && seq > expected) {
                            for (missing in expected until seq) {
                                onSample(PingSample(missing, null))
                                emitted++
                            }
                        }
                        onSample(PingSample(seq, millis))
                        emitted++
                        expectedSeq = seq + 1
                    } else if (PingLogic.isLossLine(line)) {
                        val seq = expectedSeq ?: emitted
                        onSample(PingSample(seq, null))
                        emitted++
                        expectedSeq = seq + 1
                    }
                }
            }
        } finally {
            process = null
            runCatching { proc.destroy() }
        }
        if (!stopped && emitted == 0) {
            throw IllegalStateException("ping produced no output")
        }
    }

    private suspend fun runTcp(host: String, onSample: (PingSample) -> Unit) {
        var sequence = 0
        while (!stopped) {
            coroutineContext.ensureActive()
            val started = System.nanoTime()
            val millis = try {
                Socket().use { socket ->
                    // 443 for public hosts; the gateway may only listen
                    // on 80, so try 80 when 443 refuses fast.
                    try {
                        socket.connect(InetSocketAddress(host, 443), 2_000)
                    } catch (_: Exception) {
                        Socket().use { fallback ->
                            fallback.connect(InetSocketAddress(host, 80), 2_000)
                        }
                    }
                }
                (System.nanoTime() - started) / 1_000_000.0
            } catch (_: Exception) {
                null
            }
            onSample(PingSample(sequence++, millis))
            kotlinx.coroutines.delay(1_000)
        }
    }
}

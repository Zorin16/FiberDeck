package app.fiberdeck.data

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Phone-side speed test (Batch 4).
 *
 * This measures THIS PHONE's link to the internet (Wi-Fi + fiber), not
 * the router's total throughput — the UI labels it exactly that way.
 *
 * Endpoint: Cloudflare's public measurement endpoints
 * (https://developers.cloudflare.com/network-quality/reference/measurement-endpoints/),
 * the same ones behind speed.cloudflare.com. No API key or account:
 *  - latency: GET /__down?bytes=0, time to response
 *  - download: GET /__down?bytes=N returns exactly N bytes
 *  - upload: POST /__up?bytes=N accepts N bytes and discards them
 * Parallel streams spread over t0..t3.speed.cloudflare.com per the
 * docs. If Cloudflare changes or blocks these, the test fails with a
 * plain message instead of inventing a result.
 *
 * Data warning: a full run can move roughly 60-90 MB. The UI warns and
 * asks before starting, and Cancel stops transfers immediately.
 */
object SpeedTestLogic {
    const val BASE_HOST = "speed.cloudflare.com"

    fun downloadUrl(bytes: Long, stream: Int = 0): String =
        "https://${hostFor(stream)}/__down?bytes=$bytes"

    fun uploadUrl(bytes: Long, stream: Int = 0): String =
        "https://${hostFor(stream)}/__up?bytes=$bytes"

    fun hostFor(stream: Int): String =
        if (stream <= 0) BASE_HOST else "t${(stream - 1) % 4}.$BASE_HOST"

    fun mbps(bytes: Long, elapsedMillis: Long): Double =
        if (elapsedMillis <= 0 || bytes < 0) {
            0.0
        } else {
            bytes * 8.0 / (elapsedMillis / 1000.0) / 1_000_000.0
        }

    fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }

    /** Mean absolute difference between consecutive samples. */
    fun jitter(values: List<Double>): Double? {
        if (values.size < 2) return null
        return values.zipWithNext { a, b -> abs(b - a) }.average()
    }

    fun formatMbps(mbps: Double?): String = when {
        mbps == null -> "—"
        mbps >= 100 -> "%.0f Mbps".format(mbps)
        mbps >= 10 -> "%.1f Mbps".format(mbps)
        else -> "%.2f Mbps".format(mbps)
    }

    fun formatMs(ms: Double?): String =
        ms?.let { if (it >= 100) "%.0f ms".format(it) else "%.1f ms".format(it) }
            ?: "—"
}

enum class SpeedPhase { PING, DOWNLOAD, UPLOAD, DONE }

data class SpeedProgress(
    val phase: SpeedPhase,
    val currentMbps: Double? = null,
    val pingMs: Double? = null,
    val jitterMs: Double? = null,
    val downloadMbps: Double? = null,
    val uploadMbps: Double? = null,
    val bytesMoved: Long = 0,
)

data class SpeedResult(
    val pingMs: Double?,
    val jitterMs: Double?,
    val downloadMbps: Double?,
    val uploadMbps: Double?,
    val bytesMoved: Long,
)

class SpeedTestEngine {

    private val cancelled = AtomicBoolean(false)
    private val connections =
        java.util.Collections.synchronizedList(mutableListOf<HttpURLConnection>())

    fun cancel() {
        cancelled.set(true)
        synchronized(connections) { connections.forEach { runCatching { it.disconnect() } } }
    }

    private fun open(url: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 20_000
        connection.setRequestProperty("User-Agent", "FiberDeck speed test")
        connection.useCaches = false
        connections.add(connection)
        return connection
    }

    private fun close(connection: HttpURLConnection) {
        connections.remove(connection)
        runCatching { connection.disconnect() }
    }

    /**
     * Runs ping -> download -> upload. [onProgress] fires from IO
     * threads; the caller marshals to UI state. Throws IOException with
     * a user-readable message on endpoint failure, CancellationException
     * when cancelled.
     */
    suspend fun run(onProgress: (SpeedProgress) -> Unit): SpeedResult =
        withContext(Dispatchers.IO) {
            cancelled.set(false)
            var bytesMoved = 0L

            // ---- latency: warm-up + 8 probes --------------------------
            onProgress(SpeedProgress(SpeedPhase.PING))
            val latencies = mutableListOf<Double>()
            repeat(9) { index ->
                checkActive()
                val started = System.nanoTime()
                val connection = open(SpeedTestLogic.downloadUrl(0))
                try {
                    connection.requestMethod = "GET"
                    val code = connection.responseCode
                    connection.inputStream.use { it.readBytes() }
                    if (code !in 200..299) {
                        throw IOException(
                            "Speed test server answered HTTP $code. " +
                                "The public test endpoint may have changed; " +
                                "try again later.",
                        )
                    }
                } finally {
                    close(connection)
                }
                val elapsedMs = (System.nanoTime() - started) / 1_000_000.0
                if (index > 0) latencies.add(elapsedMs) // drop warm-up
                onProgress(
                    SpeedProgress(
                        phase = SpeedPhase.PING,
                        pingMs = SpeedTestLogic.median(latencies),
                        jitterMs = SpeedTestLogic.jitter(latencies),
                    ),
                )
            }
            val ping = SpeedTestLogic.median(latencies)
            val jitter = SpeedTestLogic.jitter(latencies)

            // ---- download: ramp 1 MB -> 10 MB -> 25 MB, 3 streams -----
            val download = transfer(
                phase = SpeedPhase.DOWNLOAD,
                rounds = listOf(1_000_000L, 10_000_000L, 25_000_000L),
                streams = 3,
                ping = ping,
                jitter = jitter,
                onProgress = onProgress,
                move = { bytes, stream, counter -> downloadRound(bytes, stream, counter) },
            )
            bytesMoved += download.second

            // ---- upload: ramp 1 MB -> 5 MB -> 10 MB, 2 streams --------
            val upload = transfer(
                phase = SpeedPhase.UPLOAD,
                rounds = listOf(1_000_000L, 5_000_000L, 10_000_000L),
                streams = 2,
                ping = ping,
                jitter = jitter,
                downloadMbps = download.first,
                onProgress = onProgress,
                move = { bytes, stream, counter -> uploadRound(bytes, stream, counter) },
            )
            bytesMoved += upload.second

            val result = SpeedResult(
                pingMs = ping,
                jitterMs = jitter,
                downloadMbps = download.first,
                uploadMbps = upload.first,
                bytesMoved = bytesMoved,
            )
            onProgress(
                SpeedProgress(
                    phase = SpeedPhase.DONE,
                    pingMs = ping,
                    jitterMs = jitter,
                    downloadMbps = download.first,
                    uploadMbps = upload.first,
                    bytesMoved = bytesMoved,
                ),
            )
            result
        }

    private suspend fun checkActive() {
        coroutineContext.ensureActive()
        if (cancelled.get()) {
            throw kotlinx.coroutines.CancellationException("Speed test cancelled")
        }
    }

    /**
     * Runs ramp rounds until one round takes at least ~2.5 s (enough to
     * measure) or rounds run out. The reported speed is the last
     * (largest) round's, with live progress from the shared counter.
     */
    private suspend fun transfer(
        phase: SpeedPhase,
        rounds: List<Long>,
        streams: Int,
        ping: Double?,
        jitter: Double?,
        downloadMbps: Double? = null,
        onProgress: (SpeedProgress) -> Unit,
        move: suspend (bytes: Long, stream: Int, counter: AtomicLong) -> Unit,
    ): Pair<Double?, Long> {
        var totalMoved = 0L
        var lastMbps: Double? = null
        for (roundBytes in rounds) {
            checkActive()
            val counter = AtomicLong(0)
            val started = System.nanoTime()
            val progressJob: Job = CoroutineScope(Dispatchers.IO).async {
                while (!cancelled.get()) {
                    val elapsedMs = (System.nanoTime() - started) / 1_000_000
                    if (elapsedMs > 150) {
                        onProgress(
                            SpeedProgress(
                                phase = phase,
                                currentMbps = SpeedTestLogic.mbps(
                                    counter.get(), elapsedMs,
                                ),
                                pingMs = ping,
                                jitterMs = jitter,
                                downloadMbps = downloadMbps,
                                bytesMoved = totalMoved + counter.get(),
                            ),
                        )
                    }
                    kotlinx.coroutines.delay(200)
                }
            }
            try {
                coroutineScope {
                    val perStream = roundBytes / streams
                    (0 until streams).map { stream ->
                        async(Dispatchers.IO) { move(perStream, stream, counter) }
                    }.awaitAll()
                }
            } finally {
                progressJob.cancel()
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            totalMoved += counter.get()
            lastMbps = SpeedTestLogic.mbps(counter.get(), elapsedMs)
            onProgress(
                SpeedProgress(
                    phase = phase,
                    currentMbps = lastMbps,
                    pingMs = ping,
                    jitterMs = jitter,
                    downloadMbps = downloadMbps,
                    bytesMoved = totalMoved,
                ),
            )
            // A round that already took long enough measures the link;
            // bigger rounds would only burn more data.
            if (elapsedMs >= 2_500) break
        }
        return lastMbps to totalMoved
    }

    private suspend fun downloadRound(
        bytes: Long,
        stream: Int,
        counter: AtomicLong,
    ) {
        val connection = open(SpeedTestLogic.downloadUrl(bytes, stream))
        try {
            connection.requestMethod = "GET"
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException(
                    "Speed test server answered HTTP $code during download.",
                )
            }
            connection.inputStream.use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    counter.addAndGet(read.toLong())
                }
            }
        } finally {
            close(connection)
        }
    }

    private suspend fun uploadRound(
        bytes: Long,
        stream: Int,
        counter: AtomicLong,
    ) {
        val connection = open(SpeedTestLogic.uploadUrl(bytes, stream))
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/octet-stream")
            connection.setFixedLengthStreamingMode(bytes)
            // Incompressible-ish payload so nothing shrinks it in transit.
            val chunk = ByteArray(64 * 1024) { (it * 31 % 251).toByte() }
            connection.outputStream.use { output ->
                var remaining = bytes
                while (remaining > 0) {
                    checkActive()
                    val write = minOf(chunk.size.toLong(), remaining).toInt()
                    output.write(chunk, 0, write)
                    counter.addAndGet(write.toLong())
                    remaining -= write
                }
                output.flush()
            }
            val code = connection.responseCode
            runCatching { connection.inputStream.use { it.readBytes() } }
            if (code !in 200..299) {
                throw IOException(
                    "Speed test server answered HTTP $code during upload.",
                )
            }
        } finally {
            close(connection)
        }
    }
}

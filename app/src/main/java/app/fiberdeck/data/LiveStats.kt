package app.fiberdeck.data

import app.fiberdeck.router.TrafficCounter
import app.fiberdeck.router.TrafficCounters

/**
 * Live dashboard stats (v1.8.0): download/upload speed and packet
 * rates derived from router byte/packet counter deltas, plus rolling
 * ping/loss statistics from real probes. Pure logic, unit-tested.
 *
 * Packet loss is never read from the router (this firmware does not
 * report it); it is measured from ping probes sent vs replies over a
 * rolling window and labelled as measured in the UI.
 */

data class LiveRates(
    /** Null for packets-only counters (PON): never invented. */
    val downMbps: Double?,
    val upMbps: Double?,
    val downMBps: Double?,
    val upMBps: Double?,
    /** Packets/sec; null when the counter carries no packet counts. */
    val downPps: Double?,
    val upPps: Double?,
)

object LiveStatsLogic {

    /** Rolling window for ping/loss on the dashboard. */
    const val PING_WINDOW = 30

    /**
     * Rates between two reads of the same counter. Null when the
     * interval is unusable or a counter reset (reboot) makes the
     * delta unknowable — the UI keeps the last honest value instead
     * of showing a spike invented from a reset.
     */
    fun rates(
        previous: TrafficCounter,
        current: TrafficCounter,
        elapsedMillis: Long,
    ): LiveRates? {
        if (elapsedMillis !in 300..15_000) return null
        fun rate(before: Long?, after: Long?): Double? {
            if (before == null || after == null) return null
            return TrafficCounters.rateBytesPerSecond(
                TrafficCounters.diff(before, after),
                elapsedMillis,
            )
        }
        val downBytes = rate(previous.rxBytes, current.rxBytes)
        val upBytes = rate(previous.txBytes, current.txBytes)
        val downPps = rate(previous.rxPackets, current.rxPackets)
        val upPps = rate(previous.txPackets, current.txPackets)
        // No honest rate at all (reset / nothing measurable): null.
        // Packets-only counters still yield packet rates with byte
        // speed null — displayed as unavailable, never invented.
        if (downBytes == null && upBytes == null &&
            downPps == null && upPps == null
        ) {
            return null
        }
        // Byte counters exist but a direction reset: no rate at all
        // unless packet rates survive to show honestly.
        val bytesPresent = previous.rxBytes != null &&
            current.rxBytes != null && previous.txBytes != null &&
            current.txBytes != null
        if (bytesPresent && (downBytes == null || upBytes == null) &&
            downPps == null && upPps == null
        ) {
            return null
        }
        // A byte-counter reset with packet rates surviving must not
        // show a half-invented speed: both directions null together.
        val bytesOk = downBytes != null && upBytes != null
        return LiveRates(
            downMbps = if (bytesOk) downBytes!! * 8.0 / 1_000_000.0 else null,
            upMbps = if (bytesOk) upBytes!! * 8.0 / 1_000_000.0 else null,
            downMBps = if (bytesOk) downBytes!! / 1_000_000.0 else null,
            upMBps = if (bytesOk) upBytes!! / 1_000_000.0 else null,
            downPps = downPps,
            upPps = upPps,
        )
    }

    /** Stats over the most recent [window] ping samples. */
    fun rollingPing(
        samples: List<PingSample>,
        window: Int = PING_WINDOW,
    ): PingStats = PingLogic.stats(samples.takeLast(window))

    fun formatMbps(mbps: Double?): String = when {
        mbps == null -> "—"
        mbps >= 100 -> "%.0f".format(mbps)
        mbps >= 10 -> "%.1f".format(mbps)
        else -> "%.2f".format(mbps)
    }

    fun formatMBps(mbps: Double?): String =
        if (mbps == null) "—" else "%.2f MB/s".format(mbps)

    fun formatPps(pps: Double?): String = when {
        pps == null -> "—"
        pps >= 1000 -> "%,.0f pkt/s".format(pps)
        else -> "%.0f pkt/s".format(pps)
    }

    fun formatCount(count: Long?): String =
        if (count == null) "—" else "%,d".format(count)

    fun formatMs(ms: Double?): String =
        if (ms == null) "—" else "%.0f ms".format(ms)

    fun formatLoss(stats: PingStats): String =
        if (stats.sent == 0) "—" else "%.1f%%".format(stats.lossPercent)
}

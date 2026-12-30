package app.fiberdeck.data

import android.content.Context
import android.content.SharedPreferences
import app.fiberdeck.router.CounterProbeResult
import app.fiberdeck.router.TrafficCounter
import app.fiberdeck.router.TrafficCounters
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.YearMonth

/**
 * App-recorded data-usage history (Batch 4).
 *
 * The router only exposes cumulative counters (when it exposes any), so
 * FiberDeck records deltas between real counter reads with timestamps.
 * Rules that keep this honest:
 *  - A sample exists only where two real reads bracket it. Nothing is
 *    interpolated across gaps: a long gap is flagged on the sample that
 *    ends it (its bytes are real, their timing inside the gap is not
 *    known), and a counter reset (router reboot) records an explicit
 *    unknown sample instead of a made-up number.
 *  - History therefore only covers periods when FiberDeck actually
 *    read the counters (Traffic screen open, connect/refresh reads).
 *    The UI says this plainly; a quiet day may mean "not recorded",
 *    not "no traffic".
 */

data class UsageSample(
    val atMillis: Long,
    val counterId: String,
    /** Null = unknown (counter reset between reads). Never shown as 0. */
    val rxDelta: Long?,
    val txDelta: Long?,
    /** True when the previous read was long before this one. */
    val gapBefore: Boolean = false,
)

data class LastCounterRead(
    val counterId: String,
    val label: String,
    val rxBytes: Long,
    val txBytes: Long,
    val atMillis: Long,
)

data class UsageBucket(
    val label: String,
    val rxBytes: Long,
    val txBytes: Long,
    /** Samples in this bucket whose bytes are unknown (resets). */
    val unknownSamples: Int,
    /** True when any sample spanned a recording gap. */
    val hasGap: Boolean,
) {
    val totalBytes: Long get() = rxBytes + txBytes
}

object UsageHistoryLogic {

    /** Reads further apart than this mark the ending sample as gapped. */
    const val GAP_THRESHOLD_MILLIS: Long = 15 * 60 * 1000L

    /** Cap stored samples (oldest dropped first, disclosed in UI). */
    const val MAX_SAMPLES: Int = 4000

    /**
     * Turns one probe result into samples by diffing against the last
     * read of each counter. First-ever read of a counter only sets the
     * baseline (no sample: its cumulative total predates recording).
     * Returns the samples to append plus the new baselines.
     */
    fun record(
        lastReads: Map<String, LastCounterRead>,
        counters: List<TrafficCounter>,
        nowMillis: Long,
    ): Pair<List<UsageSample>, Map<String, LastCounterRead>> {
        val samples = mutableListOf<UsageSample>()
        val updated = lastReads.toMutableMap()
        for (counter in counters) {
            // Packets-only counters carry no bytes to record.
            val rxBytes = counter.rxBytes ?: continue
            val txBytes = counter.txBytes ?: continue
            val previous = lastReads[counter.id]
            updated[counter.id] = LastCounterRead(
                counterId = counter.id,
                label = counter.label,
                rxBytes = rxBytes,
                txBytes = txBytes,
                atMillis = nowMillis,
            )
            if (previous == null) continue
            val rxDiff = TrafficCounters.diff(previous.rxBytes, rxBytes)
            val txDiff = TrafficCounters.diff(previous.txBytes, txBytes)
            val rxDelta = (rxDiff as? TrafficCounters.CounterDiff.Delta)?.bytes
            val txDelta = (txDiff as? TrafficCounters.CounterDiff.Delta)?.bytes
            // Skip pure no-traffic heartbeats so polling every 2 s does
            // not flood history with zeros; a reset always records.
            if (rxDelta == 0L && txDelta == 0L) continue
            samples.add(
                UsageSample(
                    atMillis = nowMillis,
                    counterId = counter.id,
                    rxDelta = rxDelta,
                    txDelta = txDelta,
                    gapBefore = nowMillis - previous.atMillis > GAP_THRESHOLD_MILLIS,
                ),
            )
        }
        return samples to updated
    }

    /**
     * Coalesces samples for the same counter inside the same minute so
     * 2-second polling stays compact without losing bytes. Unknown
     * (reset) samples are never merged away.
     */
    fun coalesce(samples: List<UsageSample>): List<UsageSample> {
        val result = mutableListOf<UsageSample>()
        for (sample in samples.sortedBy { it.atMillis }) {
            val last = result.lastOrNull()
            val mergeable = last != null &&
                last.counterId == sample.counterId &&
                last.rxDelta != null && last.txDelta != null &&
                sample.rxDelta != null && sample.txDelta != null &&
                !sample.gapBefore &&
                sample.atMillis / 60_000 == last.atMillis / 60_000
            if (mergeable) {
                result[result.lastIndex] = last.copy(
                    atMillis = sample.atMillis,
                    rxDelta = last.rxDelta!! + sample.rxDelta!!,
                    txDelta = last.txDelta!! + sample.txDelta!!,
                )
            } else {
                result.add(sample)
            }
        }
        return result
    }

    fun dailyBuckets(
        samples: List<UsageSample>,
        counterId: String,
        days: Int,
        zone: ZoneId,
        today: LocalDate,
    ): List<UsageBucket> {
        val relevant = samples.filter { it.counterId == counterId }
        return (days - 1 downTo 0).map { back ->
            val date = today.minusDays(back.toLong())
            bucket(
                label = date.toString(),
                samples = relevant.filter {
                    Instant.ofEpochMilli(it.atMillis).atZone(zone).toLocalDate() == date
                },
            )
        }
    }

    fun monthlyBuckets(
        samples: List<UsageSample>,
        counterId: String,
        months: Int,
        zone: ZoneId,
        thisMonth: YearMonth,
    ): List<UsageBucket> {
        val relevant = samples.filter { it.counterId == counterId }
        return (months - 1 downTo 0).map { back ->
            val month = thisMonth.minusMonths(back.toLong())
            bucket(
                label = month.toString(),
                samples = relevant.filter {
                    YearMonth.from(Instant.ofEpochMilli(it.atMillis).atZone(zone)) == month
                },
            )
        }
    }

    private fun bucket(label: String, samples: List<UsageSample>): UsageBucket =
        UsageBucket(
            label = label,
            rxBytes = samples.sumOf { it.rxDelta ?: 0L },
            txBytes = samples.sumOf { it.txDelta ?: 0L },
            unknownSamples = samples.count { it.rxDelta == null || it.txDelta == null },
            hasGap = samples.any { it.gapBefore },
        )

    // ---- codec: one sample per line, tab-separated, -1 = unknown --------

    fun encodeSamples(samples: List<UsageSample>): String =
        samples.joinToString("\n") { sample ->
            listOf(
                sample.atMillis.toString(),
                sample.counterId.replace("\t", " ").replace("\n", " "),
                (sample.rxDelta ?: -1L).toString(),
                (sample.txDelta ?: -1L).toString(),
                if (sample.gapBefore) "1" else "0",
            ).joinToString("\t")
        }

    fun decodeSamples(raw: String?): List<UsageSample> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lines().mapNotNull { line ->
            val parts = line.split("\t")
            if (parts.size < 5) return@mapNotNull null
            val at = parts[0].toLongOrNull() ?: return@mapNotNull null
            val rx = parts[2].toLongOrNull() ?: return@mapNotNull null
            val tx = parts[3].toLongOrNull() ?: return@mapNotNull null
            UsageSample(
                atMillis = at,
                counterId = parts[1],
                rxDelta = rx.takeIf { it >= 0 },
                txDelta = tx.takeIf { it >= 0 },
                gapBefore = parts[4] == "1",
            )
        }
    }

    fun encodeLastReads(reads: Map<String, LastCounterRead>): String =
        reads.values.joinToString("\n") { read ->
            listOf(
                read.counterId.replace("\t", " ").replace("\n", " "),
                read.label.replace("\t", " ").replace("\n", " "),
                read.rxBytes.toString(),
                read.txBytes.toString(),
                read.atMillis.toString(),
            ).joinToString("\t")
        }

    fun decodeLastReads(raw: String?): Map<String, LastCounterRead> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.lines().mapNotNull { line ->
            val parts = line.split("\t")
            if (parts.size < 5) return@mapNotNull null
            val rx = parts[2].toLongOrNull() ?: return@mapNotNull null
            val tx = parts[3].toLongOrNull() ?: return@mapNotNull null
            val at = parts[4].toLongOrNull() ?: return@mapNotNull null
            LastCounterRead(parts[0], parts[1], rx, tx, at)
        }.associateBy { it.counterId }
    }
}

/** Persists usage samples + counter baselines on the phone only. */
class UsageStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun samples(): List<UsageSample> =
        UsageHistoryLogic.decodeSamples(prefs.getString(KEY_SAMPLES, null))

    fun lastReads(): Map<String, LastCounterRead> =
        UsageHistoryLogic.decodeLastReads(prefs.getString(KEY_LAST_READS, null))

    /** Records one real counter read; returns how many samples landed. */
    fun record(result: CounterProbeResult): Int {
        if (result.counters.isEmpty()) return 0
        val (newSamples, updatedReads) = UsageHistoryLogic.record(
            lastReads(), result.counters, result.fetchedAtMillis,
        )
        val merged = UsageHistoryLogic.coalesce(samples() + newSamples)
            .takeLast(UsageHistoryLogic.MAX_SAMPLES)
        prefs.edit()
            .putString(KEY_SAMPLES, UsageHistoryLogic.encodeSamples(merged))
            .putString(KEY_LAST_READS, UsageHistoryLogic.encodeLastReads(updatedReads))
            .apply()
        return newSamples.size
    }

    fun clear() {
        prefs.edit().remove(KEY_SAMPLES).remove(KEY_LAST_READS).apply()
    }

    companion object {
        private const val PREFS = "fiberdeck_usage"
        private const val KEY_SAMPLES = "samples"
        private const val KEY_LAST_READS = "last_reads"
    }
}

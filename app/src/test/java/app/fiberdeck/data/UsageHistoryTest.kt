package app.fiberdeck.data

import app.fiberdeck.router.CounterScope
import app.fiberdeck.router.TrafficCounter
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageHistoryTest {

    private fun counter(rx: Long, tx: Long) = TrafficCounter(
        id = "wan:main",
        label = "WAN",
        scope = CounterScope.WAN,
        rxBytes = rx,
        txBytes = tx,
        sourcePage = "/waninfo.asp",
        constructor = "WaninfoStats",
    )

    @Test
    fun firstReadIsBaselineOnly() {
        val (samples, reads) = UsageHistoryLogic.record(
            emptyMap(), listOf(counter(10_000, 5_000)), nowMillis = 1_000,
        )
        assertTrue(samples.isEmpty())
        assertEquals(10_000L, reads["wan:main"]!!.rxBytes)
    }

    @Test
    fun deltaRecordedAndZeroHeartbeatSkipped() {
        val (_, reads) = UsageHistoryLogic.record(
            emptyMap(), listOf(counter(10_000, 5_000)), nowMillis = 1_000,
        )
        val (samples, _) = UsageHistoryLogic.record(
            reads, listOf(counter(12_500, 5_500)), nowMillis = 3_000,
        )
        assertEquals(1, samples.size)
        assertEquals(2_500L, samples.single().rxDelta)
        assertEquals(500L, samples.single().txDelta)
        assertFalse(samples.single().gapBefore)

        val (_, reads2) = UsageHistoryLogic.record(
            reads, listOf(counter(12_500, 5_500)), nowMillis = 3_000,
        )
        val (none, _) = UsageHistoryLogic.record(
            reads2, listOf(counter(12_500, 5_500)), nowMillis = 5_000,
        )
        assertTrue(none.isEmpty())
    }

    @Test
    fun resetRecordsUnknownNotZero() {
        val (_, reads) = UsageHistoryLogic.record(
            emptyMap(), listOf(counter(10_000, 5_000)), nowMillis = 1_000,
        )
        val (samples, _) = UsageHistoryLogic.record(
            reads, listOf(counter(100, 50)), nowMillis = 3_000,
        )
        assertEquals(1, samples.size)
        assertNull(samples.single().rxDelta)
        assertNull(samples.single().txDelta)
    }

    @Test
    fun wrapDeltaRecorded() {
        val (_, reads) = UsageHistoryLogic.record(
            emptyMap(),
            listOf(counter(4_294_967_000L, 5_000)),
            nowMillis = 1_000,
        )
        val (samples, _) = UsageHistoryLogic.record(
            reads, listOf(counter(1_000, 5_100)), nowMillis = 3_000,
        )
        assertEquals(1_296L, samples.single().rxDelta)
        assertEquals(100L, samples.single().txDelta)
    }

    @Test
    fun longGapFlagged() {
        val (_, reads) = UsageHistoryLogic.record(
            emptyMap(), listOf(counter(0, 0)), nowMillis = 0,
        )
        val later = UsageHistoryLogic.GAP_THRESHOLD_MILLIS + 60_000
        val (samples, _) = UsageHistoryLogic.record(
            reads, listOf(counter(1_000, 500)), nowMillis = later,
        )
        assertTrue(samples.single().gapBefore)
    }

    @Test
    fun coalesceMergesSameMinuteOnly() {
        val base = 1_700_000_040_000L // minute-aligned-ish
        val samples = listOf(
            UsageSample(base, "wan:main", 100, 50),
            UsageSample(base + 2_000, "wan:main", 200, 50),
            UsageSample(base + 61_000, "wan:main", 300, 50),
            UsageSample(base + 62_000, "wan:main", null, null),
        )
        val merged = UsageHistoryLogic.coalesce(samples)
        assertEquals(3, merged.size)
        assertEquals(300L, merged[0].rxDelta)
        assertEquals(300L, merged[1].rxDelta)
        assertNull(merged[2].rxDelta)
    }

    @Test
    fun dailyAndMonthlyAggregation() {
        val zone = ZoneId.of("Asia/Karachi")
        val today = LocalDate.of(2026, 12, 30)
        fun at(date: LocalDate, hour: Int): Long =
            date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
        val samples = listOf(
            UsageSample(at(today, 10), "wan:main", 1_000, 500),
            UsageSample(at(today, 12), "wan:main", 2_000, 500),
            UsageSample(at(today.minusDays(1), 10), "wan:main", 4_000, 1_000),
            UsageSample(at(today.minusMonths(1), 10), "wan:main", 8_000, 2_000),
            UsageSample(at(today, 13), "ssid:1", 99_000, 99_000),
            UsageSample(at(today, 14), "wan:main", null, null, gapBefore = true),
        )
        val daily = UsageHistoryLogic.dailyBuckets(
            samples, "wan:main", days = 7, zone = zone, today = today,
        )
        assertEquals(7, daily.size)
        val todayBucket = daily.last()
        assertEquals(3_000L, todayBucket.rxBytes)
        assertEquals(1_000L, todayBucket.txBytes)
        assertEquals(1, todayBucket.unknownSamples)
        assertTrue(todayBucket.hasGap)
        assertEquals(4_000L, daily[daily.size - 2].rxBytes)
        // A day with no recording is empty, not interpolated.
        assertEquals(0L, daily.first().totalBytes)

        val monthly = UsageHistoryLogic.monthlyBuckets(
            samples, "wan:main", months = 6, zone = zone,
            thisMonth = YearMonth.of(2026, 12),
        )
        assertEquals(7_000L, monthly.last().rxBytes)
        assertEquals(8_000L, monthly[monthly.size - 2].rxBytes)
    }

    @Test
    fun codecRoundTrip() {
        val samples = listOf(
            UsageSample(1_000, "wan:2_INTERNET_R_VID_200", 100, 50, false),
            UsageSample(2_000, "ssid:1", null, null, true),
        )
        val decoded = UsageHistoryLogic.decodeSamples(
            UsageHistoryLogic.encodeSamples(samples),
        )
        assertEquals(samples, decoded)
        assertTrue(UsageHistoryLogic.decodeSamples(null).isEmpty())
        assertTrue(UsageHistoryLogic.decodeSamples("garbage").isEmpty())

        val reads = mapOf(
            "wan:main" to LastCounterRead("wan:main", "WAN", 10, 5, 1_000),
        )
        assertEquals(
            reads,
            UsageHistoryLogic.decodeLastReads(
                UsageHistoryLogic.encodeLastReads(reads),
            ),
        )
    }
}

package app.fiberdeck.data

import app.fiberdeck.router.CounterScope
import app.fiberdeck.router.TrafficCounter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveStatsTest {

    private fun counter(
        rxBytes: Long,
        txBytes: Long,
        rxPackets: Long? = null,
        txPackets: Long? = null,
    ) = TrafficCounter(
        id = "ssid:1",
        label = "SSID1",
        scope = CounterScope.SSID,
        rxBytes = rxBytes,
        txBytes = txBytes,
        rxPackets = rxPackets,
        txPackets = txPackets,
        sourcePage = "/html/status/wlaninfo.asp",
        constructor = "stPacketInfo",
    )

    @Test
    fun `rates convert byte deltas to Mbps MBps and packet rates`() {
        // 2 s: +2.5 MB down (10 Mbps), +250 KB up (1 Mbps).
        val rates = LiveStatsLogic.rates(
            counter(1_000_000, 500_000, 1_000, 500),
            counter(3_500_000, 750_000, 3_000, 900),
            elapsedMillis = 2_000,
        )!!
        assertEquals(10.0, rates.downMbps!!, 0.001)
        assertEquals(1.0, rates.upMbps!!, 0.001)
        assertEquals(1.25, rates.downMBps!!, 0.001)
        assertEquals(0.125, rates.upMBps!!, 0.001)
        assertEquals(1_000.0, rates.downPps!!, 0.001)
        assertEquals(200.0, rates.upPps!!, 0.001)
    }

    @Test
    fun `32-bit wrap unwraps instead of spiking or resetting`() {
        val nearWrap = 4_294_967_296L - 1_000_000
        val rates = LiveStatsLogic.rates(
            counter(nearWrap, 0),
            counter(1_500_000, 0),
            elapsedMillis = 2_000,
        )!!
        // Wrapped delta = 2.5 MB over 2 s = 10 Mbps.
        assertEquals(10.0, rates.downMbps!!, 0.001)
    }

    @Test
    fun `counter reset and unusable intervals yield no rate`() {
        assertNull(
            LiveStatsLogic.rates(
                counter(5_000_000, 0),
                counter(10_000, 0),
                elapsedMillis = 2_000,
            ),
        )
        assertNull(
            LiveStatsLogic.rates(
                counter(0, 0),
                counter(1_000, 0),
                elapsedMillis = 100,
            ),
        )
        assertNull(
            LiveStatsLogic.rates(
                counter(0, 0),
                counter(1_000, 0),
                elapsedMillis = 60_000,
            ),
        )
    }

    @Test
    fun `missing packet counters keep packet rates null`() {
        val rates = LiveStatsLogic.rates(
            counter(0, 0),
            counter(2_000_000, 0),
            elapsedMillis = 2_000,
        )!!
        assertNull(rates.downPps)
        assertNull(rates.upPps)
    }

    @Test
    fun `rolling ping loss avg and jitter use last window only`() {
        val old = (1..40).map { PingSample(it, null) }
        val recent = listOf(
            PingSample(41, 10.0),
            PingSample(42, null),
            PingSample(43, 20.0),
            PingSample(44, 30.0),
        )
        val stats = LiveStatsLogic.rollingPing(old + recent, window = 4)
        assertEquals(4, stats.sent)
        assertEquals(3, stats.received)
        assertEquals(25.0, stats.lossPercent, 0.001)
        assertEquals(20.0, stats.avgMs!!, 0.001)
        assertEquals(10.0, stats.jitterMs!!, 0.001)
        assertEquals("25.0%", LiveStatsLogic.formatLoss(stats))
    }

    @Test
    fun `formatting is honest for missing values`() {
        assertEquals("—", LiveStatsLogic.formatMbps(null))
        assertEquals("—", LiveStatsLogic.formatPps(null))
        assertEquals("—", LiveStatsLogic.formatCount(null))
        assertEquals("12.3", LiveStatsLogic.formatMbps(12.34))
        assertEquals("1,234", LiveStatsLogic.formatCount(1234))
    }

    @Test
    fun `packets-only counter yields packet rate and null byte speed`() {
        fun pon(rxPackets: Long, txPackets: Long) = TrafficCounter(
            id = "wan:pon",
            label = "WAN (PON packets)",
            scope = CounterScope.WAN,
            rxBytes = null,
            txBytes = null,
            rxPackets = rxPackets,
            txPackets = txPackets,
            sourcePage = "/html/status/waninfo.asp",
            constructor = "PONPackageInfo",
        )
        val rates = LiveStatsLogic.rates(
            pon(1_000, 500), pon(3_000, 900), elapsedMillis = 2_000,
        )!!
        assertNull(rates.downMbps)
        assertNull(rates.upMbps)
        assertNull(rates.downMBps)
        assertEquals(1_000.0, rates.downPps!!, 0.001)
        assertEquals(200.0, rates.upPps!!, 0.001)
    }
}

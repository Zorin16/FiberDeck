package app.fiberdeck.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedPingTest {

    @Test
    fun cloudflareUrls() {
        assertEquals(
            "https://speed.cloudflare.com/__down?bytes=1000000",
            SpeedTestLogic.downloadUrl(1_000_000),
        )
        assertEquals(
            "https://t0.speed.cloudflare.com/__down?bytes=0",
            SpeedTestLogic.downloadUrl(0, stream = 1),
        )
        assertEquals(
            "https://t1.speed.cloudflare.com/__up?bytes=500",
            SpeedTestLogic.uploadUrl(500, stream = 2),
        )
    }

    @Test
    fun mbpsMath() {
        // 12.5 MB in 1 s = 100 Mbps.
        assertEquals(100.0, SpeedTestLogic.mbps(12_500_000, 1_000), 0.001)
        assertEquals(0.0, SpeedTestLogic.mbps(1_000, 0), 0.001)
        assertEquals("100 Mbps", SpeedTestLogic.formatMbps(100.0))
        assertEquals("12.5 Mbps", SpeedTestLogic.formatMbps(12.5))
        assertEquals("—", SpeedTestLogic.formatMbps(null))
    }

    @Test
    fun medianAndJitter() {
        assertEquals(20.0, SpeedTestLogic.median(listOf(10.0, 30.0, 20.0))!!, 0.001)
        assertEquals(25.0, SpeedTestLogic.median(listOf(10.0, 40.0))!!, 0.001)
        assertNull(SpeedTestLogic.median(emptyList()))
        assertEquals(
            5.0,
            SpeedTestLogic.jitter(listOf(10.0, 15.0, 10.0))!!,
            0.001,
        )
        assertNull(SpeedTestLogic.jitter(listOf(10.0)))
    }

    @Test
    fun pingLineParsing() {
        assertEquals(
            3 to 1.23,
            PingLogic.parsePingLine(
                "64 bytes from 192.168.100.1: icmp_seq=3 ttl=64 time=1.23 ms",
            ),
        )
        assertEquals(
            0 to 12.5,
            PingLogic.parsePingLine(
                "64 bytes from 1.1.1.1: icmp_seq=0 ttl=55 time=12.5 ms",
            ),
        )
        assertEquals(
            1 to 1.0,
            PingLogic.parsePingLine(
                "64 bytes from 192.168.100.1: icmp_seq=1 ttl=64 time<1 ms",
            ),
        )
        assertNull(PingLogic.parsePingLine("PING 1.1.1.1 (1.1.1.1) 56 bytes"))
        assertNull(
            PingLogic.parsePingLine(
                "--- 1.1.1.1 ping statistics ---",
            ),
        )
    }

    @Test
    fun lossLinesAndStats() {
        assertTrue(
            PingLogic.isLossLine(
                "From 192.168.100.1 icmp_seq=2 Destination Host Unreachable",
            ),
        )
        assertFalse(
            PingLogic.isLossLine(
                "64 bytes from 192.168.100.1: icmp_seq=2 ttl=64 time=1 ms",
            ),
        )
        val stats = PingLogic.stats(
            listOf(
                PingSample(0, 10.0),
                PingSample(1, null),
                PingSample(2, 20.0),
                PingSample(3, 30.0),
            ),
        )
        assertEquals(4, stats.sent)
        assertEquals(3, stats.received)
        assertEquals(25.0, stats.lossPercent, 0.001)
        assertEquals(10.0, stats.minMs!!, 0.001)
        assertEquals(20.0, stats.avgMs!!, 0.001)
        assertEquals(30.0, stats.maxMs!!, 0.001)
        assertEquals(10.0, stats.jitterMs!!, 0.001)
    }

    @Test
    fun hostValidation() {
        assertTrue(PingLogic.isValidHost("192.168.100.1"))
        assertTrue(PingLogic.isValidHost("1.1.1.1"))
        assertTrue(PingLogic.isValidHost("example.com"))
        assertFalse(PingLogic.isValidHost(""))
        assertFalse(PingLogic.isValidHost("1.1.1.1; rm -rf /"))
        assertFalse(PingLogic.isValidHost("a b"))
        assertFalse(PingLogic.isValidHost("-bad.com"))
        assertFalse(PingLogic.isValidHost("a..b"))
    }
}

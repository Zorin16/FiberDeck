package app.fiberdeck.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficCountersTest {

    @Test
    fun waninfoStatsWithSignatureMapsByFieldName() {
        val html = """
            <script>
            function WaninfoStats(domain, WanName, BytesSent, BytesReceived,
                PacketsSent, PacketsReceived) {}
            var stats = new Array(new WaninfoStats(
              "InternetGatewayDevice.WANDevice.1.WANConnectionDevice.2.WANPPPConnection.1.Stats",
              "2_INTERNET_R_VID_200", "123456", "9876543", "1000", "2000"), null);
            </script>
        """.trimIndent()
        val counters = TrafficCounters.parsePage("/html/bbsp/waninfo/waninfo.asp", html)
        assertEquals(1, counters.size)
        val counter = counters.single()
        assertEquals(CounterScope.WAN, counter.scope)
        assertEquals("wan:2_INTERNET_R_VID_200", counter.id)
        assertEquals(9_876_543L, counter.rxBytes)
        assertEquals(123_456L, counter.txBytes)
        assertEquals(2_000L, counter.rxPackets)
        assertEquals(1_000L, counter.txPackets)
        assertFalse(counter.mappingAssumed)
    }

    @Test
    fun rxTxNamingAndSsidScope() {
        val html = """
            <script>
            function stPacketInfo(domain, SSID, RxBytes, TxBytes, RxPackets, TxPackets) {}
            var rows = new Array(
              new stPacketInfo("InternetGatewayDevice.LANDevice.1.WLANConfiguration.1.Stats",
                "SSID1", "5000", "3000", "50", "30"),
              new stPacketInfo("InternetGatewayDevice.LANDevice.1.WLANConfiguration.2.Stats",
                "SSID2", "700", "200", "7", "2"), null);
            </script>
        """.trimIndent()
        val counters = TrafficCounters.parsePage("/html/status/wlaninfo.asp", html)
        assertEquals(2, counters.size)
        assertEquals("ssid:1", counters[0].id)
        assertEquals("SSID1", counters[0].label)
        assertEquals(5_000L, counters[0].rxBytes)
        assertEquals(3_000L, counters[0].txBytes)
        assertEquals("ssid:2", counters[1].id)
    }

    @Test
    fun lanPortScopeFromDomain() {
        val html = """
            <script>
            function stEthStats(domain, BytesReceived, BytesSent) {}
            var rows = new Array(new stEthStats(
              "InternetGatewayDevice.LANDevice.1.LANEthernetInterfaceConfig.2.Stats",
              "111", "222"), null);
            </script>
        """.trimIndent()
        val counter = TrafficCounters.parsePage("/html/status/ethinfo.asp", html)
            .single()
        assertEquals(CounterScope.LAN_PORT, counter.scope)
        assertEquals("lan:2", counter.id)
        assertEquals("LAN2", counter.label)
        assertEquals(111L, counter.rxBytes)
        assertEquals(222L, counter.txBytes)
    }

    @Test
    fun knownConstructorWithoutSignatureIsAssumedAndFlagged() {
        val html = """
            <script>
            var stats = new Array(new WaninfoStats(
              "InternetGatewayDevice.WANDevice.1.WANConnectionDevice.1.Stats",
              "2_INTERNET_R_VID_200", "1000", "2000", "10", "20"), null);
            </script>
        """.trimIndent()
        val counter = TrafficCounters.parsePage("/html/bbsp/waninfo/waninfo.asp", html)
            .single()
        assertTrue(counter.mappingAssumed)
        // TR-098 order: BytesSent, BytesReceived, PacketsSent, PacketsReceived.
        assertEquals(2_000L, counter.rxBytes)
        assertEquals(1_000L, counter.txBytes)
    }

    @Test
    fun unknownConstructorWithoutSignatureIsNotGuessed() {
        val html = """
            <script>
            var rows = new Array(new stSomething("domain", "1000", "2000"), null);
            </script>
        """.trimIndent()
        assertTrue(
            TrafficCounters.parsePage("/html/status/waninfo.asp", html).isEmpty(),
        )
    }

    @Test
    fun labelTableFallback() {
        val html = """
            <table>
              <tr><td>Bytes Received:</td><td>4,096,000</td></tr>
              <tr><td>Bytes Sent:</td><td>1,024,000</td></tr>
              <tr><td>Packets Received:</td><td>3000</td></tr>
              <tr><td>Packets Sent:</td><td>2000</td></tr>
            </table>
        """.trimIndent()
        val counter = TrafficCounters.parsePage("/html/status/waninfo.asp", html)
            .single()
        assertEquals(CounterScope.WAN, counter.scope)
        assertEquals(4_096_000L, counter.rxBytes)
        assertEquals(1_024_000L, counter.txBytes)
        assertEquals(3_000L, counter.rxPackets)
    }

    @Test
    fun pageWithoutCountersYieldsNothing() {
        val html = "<html><body><table><tr><td>Status:</td>" +
            "<td>Connected</td></tr></table></body></html>"
        assertTrue(
            TrafficCounters.parsePage("/html/status/waninfo.asp", html).isEmpty(),
        )
    }

    @Test
    fun counterValueParsing() {
        assertEquals(1234L, TrafficCounters.parseCounterValue("1,234"))
        assertEquals(255L, TrafficCounters.parseCounterValue("0xFF"))
        assertNull(TrafficCounters.parseCounterValue("-5"))
        assertNull(TrafficCounters.parseCounterValue("abc"))
        assertNull(TrafficCounters.parseCounterValue(""))
        assertNull(TrafficCounters.parseCounterValue(null))
    }

    @Test
    fun diffForwardAndWrapAndReset() {
        val forward = TrafficCounters.diff(1_000, 2_500)
        assertEquals(
            TrafficCounters.CounterDiff.Delta(1_500, wrapped = false), forward,
        )

        // 32-bit wrap: previous near 4 GiB, current small.
        val wrap = TrafficCounters.diff(4_294_967_000L, 1_000L)
        assertEquals(
            TrafficCounters.CounterDiff.Delta(1_296, wrapped = true), wrap,
        )

        // Backwards from a small value cannot be a wrap: reboot/reset.
        assertEquals(
            TrafficCounters.CounterDiff.Reset,
            TrafficCounters.diff(5_000, 100),
        )

        // 64-bit counter going backwards is a reset, never a wrap.
        assertEquals(
            TrafficCounters.CounterDiff.Reset,
            TrafficCounters.diff(5_000_000_000L, 100),
        )

        // Wrap-shaped but implausibly large delta: reset.
        assertEquals(
            TrafficCounters.CounterDiff.Reset,
            TrafficCounters.diff(3_000_000_000L, 2_900_000_000L),
        )
    }

    @Test
    fun rateCalculation() {
        assertEquals(
            500.0,
            TrafficCounters.rateBytesPerSecond(
                TrafficCounters.CounterDiff.Delta(1_000), 2_000,
            )!!,
            0.001,
        )
        assertNull(
            TrafficCounters.rateBytesPerSecond(
                TrafficCounters.CounterDiff.Reset, 2_000,
            ),
        )
        assertNull(
            TrafficCounters.rateBytesPerSecond(
                TrafficCounters.CounterDiff.Delta(1_000), 0,
            ),
        )
    }
}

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

    @Test
    fun realStPacketInfoShapeWithThisAssignments() {
        val html = """
            <script>
            function stPacketInfo(domain,totalBytesSent,totalPacketsSent,
              totalBytesReceived,totalPacketsReceived)
            { this.domain=domain; this.totalBytesSent=totalBytesSent;
              this.totalPacketsSent=totalPacketsSent;
              this.totalBytesReceived=totalBytesReceived;
              this.totalPacketsReceived=totalPacketsReceived; }
            var p = new stPacketInfo(
              "InternetGatewayDevice.LANDevice.1.WLANConfiguration.1.Stats",
              "1000","10","3000","30");
            </script>
        """.trimIndent()
        val c = TrafficCounters.parsePage("/html/status/wlaninfo.asp", html).single()
        assertEquals(3_000L, c.rxBytes)
        assertEquals(1_000L, c.txBytes)
        assertEquals(30L, c.rxPackets)
        assertEquals(10L, c.txPackets)
        assertEquals("ssid:1", c.id)
    }

    @Test
    fun abbreviatedParamsFallThroughToConfirmedPositionalOrder() {
        // Parameter names carry no counter meaning; this.* names do.
        val html = """
            <script>
            function stPacketInfo(a,b,c,d,e)
            { this.domain=a; this.totalBytesSent=b;
              this.totalPacketsSent=c; this.totalBytesReceived=d;
              this.totalPacketsReceived=e; }
            var p = new stPacketInfo(
              "InternetGatewayDevice.LANDevice.1.WLANConfiguration.1.Stats",
              "1000","10","3000","30");
            function LANStats(a,b,c,d,e)
            { this.domain=a; this.txPackets=b; this.txBytes=c;
              this.rxPackets=d; this.rxBytes=e; }
            var e2 = new LANStats(
              "InternetGatewayDevice.LANDevice.1.LANEthernetInterfaceConfig.2.Stats",
              "11","2000","22","4000");
            </script>
        """.trimIndent()
        val wlan = TrafficCounters.parsePage("/html/status/wlaninfo.asp", html)
            .first { it.constructor == "stPacketInfo" }
        assertEquals(3_000L, wlan.rxBytes)
        assertEquals(1_000L, wlan.txBytes)
        val eth = TrafficCounters.parsePage("/html/status/ethinfo.asp", html)
            .first { it.constructor == "LANStats" }
        assertEquals(4_000L, eth.rxBytes)
        assertEquals(2_000L, eth.txBytes)
        assertEquals(22L, eth.rxPackets)
        assertEquals(11L, eth.txPackets)
    }

    @Test
    fun noSignatureUsesConfirmedPositionalOrdersNotTr098() {
        val wlan = TrafficCounters.parsePage(
            "/html/status/wlaninfo.asp",
            """<script>var p = new stPacketInfo(
              "InternetGatewayDevice.LANDevice.1.WLANConfiguration.1.Stats",
              "1000","10","3000","30");</script>""",
        ).single()
        // BytesSent, PacketsSent, BytesReceived, PacketsReceived.
        assertEquals(3_000L, wlan.rxBytes)
        assertEquals(1_000L, wlan.txBytes)
        assertEquals(30L, wlan.rxPackets)
        assertEquals(10L, wlan.txPackets)
        assertTrue(wlan.mappingAssumed)

        val eth = TrafficCounters.parsePage(
            "/html/status/ethinfo.asp",
            """<script>var e = new LANStats(
              "InternetGatewayDevice.LANDevice.1.LANEthernetInterfaceConfig.1.Stats",
              "11","2000","22","4000");</script>""",
        ).single()
        // txPackets, txBytes, rxPackets, rxBytes.
        assertEquals(4_000L, eth.rxBytes)
        assertEquals(2_000L, eth.txBytes)
        assertEquals(22L, eth.rxPackets)
        assertEquals(11L, eth.txPackets)
    }

    @Test
    fun ponPackageInfoIsPacketsOnlyCounter() {
        val html = """
            <script>
            function PONPackageInfo(x,PacketsSent,PacketsReceived)
            { this.PacketsSent=PacketsSent;
              this.PacketsReceived=PacketsReceived; }
            var p = new PONPackageInfo("x","690371","1814469");
            </script>
        """.trimIndent()
        val c = TrafficCounters.parsePage("/html/status/waninfo.asp", html).single()
        assertEquals(CounterScope.WAN, c.scope)
        assertEquals("wan:pon", c.id)
        assertNull(c.rxBytes)
        assertNull(c.txBytes)
        assertEquals(1_814_469L, c.rxPackets)
        assertEquals(690_371L, c.txPackets)

        // And without any signature/definition on the page.
        val bare = TrafficCounters.parsePage(
            "/html/status/waninfo.asp",
            """<script>var p = new PONPackageInfo("x","100","200");</script>""",
        ).single()
        assertNull(bare.rxBytes)
        assertEquals(200L, bare.rxPackets)
        assertEquals(100L, bare.txPackets)
    }

    @Test
    fun primaryFollowsFallbackOrderAndBytesBeatPackets() {
        fun counter(
            id: String, page: String, scope: CounterScope,
            rx: Long?, tx: Long?,
        ) = TrafficCounter(
            id, id, scope, rx, tx, 1L, 1L, page, "ctor",
        )
        val pon = counter(
            "wan:pon", "/html/status/waninfo.asp", CounterScope.WAN, null, null,
        )
        val eth = counter(
            "lan:1", "/html/status/ethinfo.asp", CounterScope.LAN_PORT, 5L, 5L,
        )
        val wlan = counter(
            "ssid:1", "/html/status/wlaninfo.asp", CounterScope.SSID, 5L, 5L,
        )
        fun primaryOf(vararg cs: TrafficCounter) = CounterProbeResult(
            cs.toList(), emptyList(), emptyList(), 0L,
        ).primary
        assertEquals("ssid:1", primaryOf(pon, eth, wlan)?.id)
        assertEquals("lan:1", primaryOf(pon, eth)?.id)
        assertEquals("wan:pon", primaryOf(pon)?.id)
        assertNull(primaryOf())
        // Fallback chain order is the confirmed page order.
        assertEquals(
            listOf(
                "/html/status/wlaninfo.asp",
                "/html/status/ethinfo.asp",
                "/html/status/waninfo.asp",
            ),
            TrafficCounters.staticCandidates,
        )
    }

    @Test
    fun attemptDetailCarriesEvidenceWithoutValues() {
        val attempt = CounterAttempt(
            "/html/status/wlaninfo.asp", 200, 12_345,
            listOf("stWlan", "stPacketInfo"), 1, "ok",
        )
        val detail = attempt.detail(null)
        assertTrue(detail.contains("page=/html/status/wlaninfo.asp"))
        assertTrue(detail.contains("http=200"))
        assertTrue(detail.contains("bodyBytes=12345"))
        assertTrue(detail.contains("constructors=stWlan,stPacketInfo"))
        assertTrue(detail.contains("counters=1"))
        assertTrue(detail.contains("chosenSource=none"))
    }
}

package app.fiberdeck.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceControlParseTest {

    private val wlanMacFilterHtml = """
        <html><head><title>WLAN MAC Filter Configuration</title></head><body>
        <input type="hidden" id="onttoken" value="tok123">
        <table><tr><td>Enable WLAN MAC Filter:</td><td>Blacklist</td></tr></table>
        <select id="FilterMode">
          <option value="0" selected>Blacklist</option>
          <option value="1">Whitelist</option>
        </select>
        <script>
        function stWlanMacFilter(Domain, SSIDIndex, SourceMACAddress, Enable)
        { this.Domain = Domain; }
        function stMacFilterConfig(Domain, MacFilterEnable, FilterMode)
        { this.Domain = Domain; }
        var MacFilterConfig = new Array(new stMacFilterConfig(
          "InternetGatewayDevice.LANDevice.1.WLANConfiguration.1.X_HW_MacFilter", "1", "0"), null);
        var MacFilterList = new Array(
          new stWlanMacFilter("InternetGatewayDevice.LANDevice.1.WLANConfiguration.1.X_HW_MacFilter.1",
            "1", "AA:BB:CC:DD:EE:FF", "1"),
          new stWlanMacFilter("InternetGatewayDevice.LANDevice.1.WLANConfiguration.1.X_HW_MacFilter.2",
            "1", "11:22:33:44:55:66", "1"),
          null);
        Form.setAction('add.cgi?x=InternetGatewayDevice.LANDevice.1.WLANConfiguration.1.X_HW_MacFilter&RequestFile=html/security/wlanmacfilter.asp');
        </script></body></html>
    """.trimIndent()

    @Test
    fun `wlan mac filter page identified and parsed`() {
        val page = PanelWrite.parsePage("/html/security/wlanmacfilter.asp", wlanMacFilterHtml)
        assertTrue(DeviceControlParse.isWlanMacFilterPage(page))
        assertFalse(DeviceControlParse.isLanMacFilterPage(page))
        val state = DeviceControlParse.parseMacFilter(page)
        assertEquals(true, state.enabled)
        assertEquals(FilterMode.BLACKLIST, state.mode)
        assertEquals(2, state.entries.size)
        assertTrue(state.isBlocked("aa:bb:cc:dd:ee:ff"))
        assertFalse(state.isBlocked("00:11:22:33:44:55"))
        assertEquals("1", state.entryFor("AA:BB:CC:DD:EE:FF")?.ssidIndex)
    }

    @Test
    fun `lan mac filter page is not a wlan mac filter`() {
        val html = """
            <html><body><h1>MAC Filter Configuration</h1>
            <script>
            function stLanMacFilter(Domain, SourceMACAddress)
            { this.Domain = Domain; }
            var list = new Array(new stLanMacFilter(
              "InternetGatewayDevice.X_HW_Security.MacFilter.1", "AA:BB:CC:DD:EE:FF"), null);
            </script></body></html>
        """.trimIndent()
        val page = PanelWrite.parsePage("/html/security/macfilter.asp", html)
        assertFalse(DeviceControlParse.isWlanMacFilterPage(page))
        assertTrue(DeviceControlParse.isLanMacFilterPage(page))
    }

    @Test
    fun `whitelist entries are not reported as blocked`() {
        val html = wlanMacFilterHtml
            .replace("""<option value="0" selected>Blacklist</option>""",
                """<option value="0">Blacklist</option>""")
            .replace("""<option value="1">Whitelist</option>""",
                """<option value="1" selected>Whitelist</option>""")
        val page = PanelWrite.parsePage("/html/security/wlanmacfilter.asp", html)
        val state = DeviceControlParse.parseMacFilter(page)
        assertEquals(FilterMode.WHITELIST, state.mode)
        assertFalse(state.isBlocked("AA:BB:CC:DD:EE:FF"))
    }

    private val ipFilterHtml = """
        <html><body><h1>IP Filter Configuration</h1>
        <input type="hidden" name="hwonttoken" value="tok456">
        <script>
        function stIpFilter(Domain, Enable, Protocol, LanStartIp, LanEndIp, WanStartIp, WanEndIp)
        { this.Domain = Domain; }
        var IpFilterList = new Array(
          new stIpFilter("InternetGatewayDevice.X_HW_Security.IpFilter.1",
            "1", "ALL", "192.168.100.50", "192.168.100.50", "", ""),
          null);
        var IpFilterInRight = 1;
        Form.setAction('set.cgi?x=InternetGatewayDevice.X_HW_Security&RequestFile=html/security/ipincoming.asp');
        Form.addParameter('x.IpFilterInRight', getValue('IpFilterInRight'));
        </script></body></html>
    """.trimIndent()

    @Test
    fun `ip filter page identified and rule parsed`() {
        val page = PanelWrite.parsePage("/html/security/ipincoming.asp", ipFilterHtml)
        assertTrue(DeviceControlParse.isIpFilterPage(page))
        val state = DeviceControlParse.parseIpFilter(page)
        assertEquals(false, state.outgoing)
        assertEquals(true, state.enabled)
        assertEquals(1, state.rules.size)
        assertTrue(state.isBlocked("192.168.100.50"))
        assertFalse(state.isBlocked("192.168.100.51"))
        assertEquals("ALL", state.rules[0].protocol)
    }

    private val dhcpStaticHtml = """
        <html><body><h1>DHCP Static IP Configuration</h1>
        <input type="hidden" id="onttoken" value="tok789">
        <script>
        function stDhcpStatic(Domain, Yiaddr, Chaddr, Enable)
        { this.Domain = Domain; }
        var StaticList = new Array(
          new stDhcpStatic("InternetGatewayDevice.LANDevice.1.LANHostConfigManagement.DHCPStaticAddress.1",
            "192.168.100.50", "AA:BB:CC:DD:EE:FF", "1"),
          new stDhcpStatic("InternetGatewayDevice.LANDevice.1.LANHostConfigManagement.DHCPStaticAddress.2",
            "192.168.100.51", "11:22:33:44:55:66", "1"),
          null);
        </script></body></html>
    """.trimIndent()

    @Test
    fun `dhcp reservations parsed with domains`() {
        val page = PanelWrite.parsePage("/html/lan/dhcpstatic.asp", dhcpStaticHtml)
        assertTrue(DeviceControlParse.isDhcpStaticPage(page))
        val reservations = DeviceControlParse.parseReservations(page)
        assertEquals(2, reservations.size)
        assertEquals("192.168.100.50", reservations[0].ipAddress)
        assertEquals("AA:BB:CC:DD:EE:FF", reservations[0].macAddress)
        assertTrue(reservations[0].domain!!.endsWith("DHCPStaticAddress.1"))
        assertEquals(true, reservations[0].enabled)
    }

    @Test
    fun `reservation conflicts detected both ways`() {
        val existing = listOf(
            DhcpReservation("…DHCPStaticAddress.1", "192.168.100.50", "AA:BB:CC:DD:EE:FF", true),
        )
        // Same MAC, different IP.
        assertTrue(
            DeviceControlParse.reservationConflict(
                existing, "AA:BB:CC:DD:EE:FF", "192.168.100.60",
            )!!.contains("already has a fixed IP"),
        )
        // Same IP, different MAC.
        assertTrue(
            DeviceControlParse.reservationConflict(
                existing, "11:22:33:44:55:66", "192.168.100.50",
            )!!.contains("already reserved"),
        )
        // Identical reservation and editing itself are fine.
        assertNull(
            DeviceControlParse.reservationConflict(
                existing, "AA:BB:CC:DD:EE:FF", "192.168.100.50",
            ),
        )
        assertNull(
            DeviceControlParse.reservationConflict(
                existing, "AA:BB:CC:DD:EE:FF", "192.168.100.60",
                ignoreDomain = "…DHCPStaticAddress.1",
            ),
        )
    }

    @Test
    fun `lan config from constructor fields and labels`() {
        val html = """
            <html><body>
            <table>
              <tr><td>Subnet Mask:</td><td>255.255.255.0</td></tr>
              <tr><td>Start IP Address:</td><td>192.168.100.2</td></tr>
              <tr><td>End IP Address:</td><td>192.168.100.254</td></tr>
            </table>
            <script>
            function stDhcpServer(Domain, SubnetMask, MinAddress, MaxAddress)
            { this.Domain = Domain; }
            var dhcp = new Array(new stDhcpServer(
              "InternetGatewayDevice.LANDevice.1.LANHostConfigManagement",
              "255.255.255.0", "192.168.100.2", "192.168.100.254"), null);
            </script></body></html>
        """.trimIndent()
        val page = PanelWrite.parsePage("/html/lan/dhcpserver.asp", html)
        val lan = DeviceControlParse.parseLanConfig(page, "192.168.100.1")
        assertEquals("255.255.255.0", lan?.subnetMask)
        assertEquals("192.168.100.2", lan?.dhcpMinAddress)
        assertEquals("192.168.100.254", lan?.dhcpMaxAddress)
        assertFalse(lan!!.maskAssumed)
    }

    @Test
    fun `unrelated pages are not identified as control pages`() {
        val page = PanelWrite.parsePage(
            "/html/status/deviceinfo.asp",
            "<html><body><table><tr><td>Product Name:</td><td>HG8245</td></tr></table></body></html>",
        )
        assertFalse(DeviceControlParse.isWlanMacFilterPage(page))
        assertFalse(DeviceControlParse.isIpFilterPage(page))
        assertFalse(DeviceControlParse.isDhcpStaticPage(page))
        assertEquals(0, DeviceControlParse.parseReservations(page).size)
    }

    // ---- v1.6.0: device-confirmed V1R006 shapes --------------------------

    private val v1r006IpHtml = """
        <html><body><h1>IP Filter</h1>
        <select id="FilterPolicy">
          <option value="0" selected>Blacklist</option>
          <option value="1">Whitelist</option>
        </select>
        <script>
        function stPortFilter(domain, ipFilterInRight, ipFilterInPolicy)
        { this.domain = domain; }
        function stFilterIn(Domain, Protocol, SourceIPStart, SourcePortStart,
          DestIPStart, DestPortStart, SourceIPEnd, SourcePortEnd, DestIPEnd,
          DestPortEnd) { this.Domain = Domain; }
        function USERDevice(Domain, IpAddr, MacAddr, HostName)
        { this.Domain = Domain; }
        var PortFilter = new Array(new stPortFilter(
          "InternetGatewayDevice.X_HW_Security", "1", "0"), null);
        var FilterInList = new Array(new stFilterIn(
          "InternetGatewayDevice.X_HW_Security.IpFilterIn.1", "ALL",
          "192.168.100.50", "0", "0.0.0.0", "0",
          "192.168.100.60", "65535", "255.255.255.255", "65535"), null);
        var UserDevs = new Array(new USERDevice(
          "InternetGatewayDevice.LANDevice.1.Hosts.Host.1",
          "192.168.100.50", "AA:BB:CC:DD:EE:FF", "desktop"), null);
        Form.addParameter('x.IpFilterInRight', getCheckVal('EnableIpFilter'));
        Form.addParameter('x.IpFilterInPolicy', getSelectVal('FilterPolicy'));
        </script></body></html>
    """.trimIndent()

    @Test
    fun `v1r006 ip filter parses source range and ignores device rows`() {
        val page = PanelWrite.parsePage("/html/security/ipincoming.asp", v1r006IpHtml)
        val state = DeviceControlParse.parseIpFilter(page)
        assertEquals(1, state.rules.size)
        assertEquals("192.168.100.50", state.rules[0].lanStartIp)
        assertEquals("192.168.100.60", state.rules[0].lanEndIp)
        assertEquals("0.0.0.0", state.rules[0].destStartIp)
        // Covering range counts as blocked, outside does not.
        assertTrue(state.isBlocked("192.168.100.55"))
        assertFalse(state.isBlocked("192.168.100.61"))
        assertEquals(FilterMode.BLACKLIST, state.mode)
    }

    @Test
    fun `ip rule builder sends complete fields`() {
        val page = PanelWrite.parsePage("/html/security/ipincoming.asp", v1r006IpHtml)
        val state = DeviceControlParse.parseIpFilter(page)
        val fields = DeviceControlParse.buildIpRuleFields(
            page, state, "192.168.100.70",
        )!!.toMap()
        assertEquals("192.168.100.70", fields["SourceIPStart"])
        assertEquals("192.168.100.70", fields["SourceIPEnd"])
        assertEquals("0.0.0.0", fields["DestIPStart"])
        assertEquals("255.255.255.255", fields["DestIPEnd"])
        assertEquals("0", fields["SourcePortStart"])
        assertEquals("65535", fields["DestPortEnd"])
        assertEquals("ALL", fields["Protocol"])
    }

    @Test
    fun `badge state combines mac and ip router state`() {
        val macPage = PanelWrite.parsePage(
            "/html/security/wlanmacfilter.asp", wlanMacFilterHtml,
        )
        val macState = DeviceControlParse.parseMacFilter(macPage)
        val ipPage = PanelWrite.parsePage(
            "/html/security/ipincoming.asp", v1r006IpHtml,
        )
        val ipState = DeviceControlParse.parseIpFilter(ipPage)
        assertEquals(
            DeviceBlockState.BOTH,
            deviceBlockState("AA:BB:CC:DD:EE:FF", "192.168.100.55", macState, ipState),
        )
        assertEquals(
            DeviceBlockState.WIFI_BLOCKED,
            deviceBlockState("AA:BB:CC:DD:EE:FF", "192.168.100.99", macState, ipState),
        )
        assertEquals(
            DeviceBlockState.INTERNET_BLOCKED,
            deviceBlockState("00:11:22:33:44:55", "192.168.100.55", macState, ipState),
        )
        assertEquals(
            DeviceBlockState.NONE,
            deviceBlockState("00:11:22:33:44:55", "192.168.100.99", macState, ipState),
        )
        // Listed but filter off -> unconfirmed, never shown as blocked.
        val offMac = macState.copy(enabled = false)
        assertEquals(
            DeviceBlockState.LISTED_UNCONFIRMED,
            deviceBlockState("AA:BB:CC:DD:EE:FF", "192.168.100.99", offMac, ipState),
        )
    }

    @Test
    fun `v1r006 mac filter listed state`() {
        val html = """
            <html><body><script>
            function stMacFilter(domain, MACAddress) { this.domain = domain; }
            var list = new Array(new stMacFilter(
              "InternetGatewayDevice.X_HW_Security.MacFilter.1",
              "AA:BB:CC:DD:EE:FF"), null);
            </script></body></html>
        """.trimIndent()
        val page = PanelWrite.parsePage("/html/security/macfilter.asp", html)
        assertTrue(DeviceControlParse.isWlanMacFilterPage(page))
        val state = DeviceControlParse.parseMacFilter(page)
        assertTrue(state.isListed("aa:bb:cc:dd:ee:ff"))
        assertFalse(state.isListed("00:11:22:33:44:55"))
    }

    @Test
    fun `effective block requires listed plus on plus blacklist`() {
        val entry = MacFilterEntry(
            domain = "InternetGatewayDevice.X_HW_Security.MacFilter.1",
            macAddress = "AA:BB:CC:DD:EE:FF",
            ssidIndex = null,
            fields = emptyMap(),
        )
        val listedOff = MacFilterState(
            pagePath = "/html/security/macfilter.asp",
            enabled = false,
            mode = FilterMode.BLACKLIST,
            entries = listOf(entry),
            configDomain = null,
        )
        // v1.6.0 screenshot state: listed, filter off, device online.
        assertTrue(listedOff.isListed("AA:BB:CC:DD:EE:FF"))
        assertFalse(listedOff.isEffectivelyBlocked("AA:BB:CC:DD:EE:FF"))
        assertTrue(listedOff.isListedButInactive("AA:BB:CC:DD:EE:FF"))

        val effective = listedOff.copy(enabled = true)
        assertTrue(effective.isEffectivelyBlocked("AA:BB:CC:DD:EE:FF"))
        assertFalse(effective.isListedButInactive("AA:BB:CC:DD:EE:FF"))

        val whitelist = effective.copy(mode = FilterMode.WHITELIST)
        assertFalse(whitelist.isEffectivelyBlocked("AA:BB:CC:DD:EE:FF"))
        assertTrue(whitelist.isListedButInactive("AA:BB:CC:DD:EE:FF"))

        val rule = IpFilterRule(
            domain = "InternetGatewayDevice.X_HW_Security.IpFilterIn.1",
            lanStartIp = "192.168.100.55",
            lanEndIp = "192.168.100.55",
            protocol = "ALL",
            enabled = null,
            fields = emptyMap(),
        )
        val ipOff = IpFilterState(
            pagePath = "/html/security/ipincoming.asp",
            outgoing = false,
            enabled = false,
            mode = FilterMode.BLACKLIST,
            rules = listOf(rule),
            configDomain = null,
        )
        assertFalse(ipOff.isEffectivelyBlocked("192.168.100.55"))
        assertTrue(ipOff.isListedButInactive("192.168.100.55"))
        assertTrue(
            ipOff.copy(enabled = true)
                .isEffectivelyBlocked("192.168.100.55"),
        )
    }
}

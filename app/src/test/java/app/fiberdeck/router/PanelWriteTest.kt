package app.fiberdeck.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelWriteTest {

    @Test
    fun `scrapes hidden onttoken regardless of attribute order`() {
        assertEquals(
            "abc123",
            PanelWrite.parseOntToken(
                """<input type="hidden" id="onttoken" value="abc123">""",
            ),
        )
        assertEquals(
            "xyz789",
            PanelWrite.parseOntToken(
                """<input value="xyz789" name="hwonttoken" type="hidden">""",
            ),
        )
        assertEquals(
            "tok42",
            PanelWrite.parseOntToken("""<script>var onttoken = 'tok42';</script>"""),
        )
        assertNull(PanelWrite.parseOntToken("<html><body>no token</body></html>"))
        assertNull(
            PanelWrite.parseOntToken("""<input type="hidden" id="onttoken" value="">"""),
        )
    }

    @Test
    fun `bare token endpoint parsing rejects html`() {
        assertEquals("deadbeef", PanelWrite.parseBareToken("﻿deadbeef\n"))
        assertNull(PanelWrite.parseBareToken("<html>login</html>"))
        assertNull(PanelWrite.parseBareToken(""))
        assertNull(PanelWrite.parseBareToken("two words"))
    }

    @Test
    fun `constructor signatures name row fields`() {
        val html = """
            <script>
            function stMacFilter(Domain, SSIDIndex, SourceMACAddress, Enable)
            { this.Domain = Domain; this.SSIDIndex = SSIDIndex; }
            var list = new Array(
              new stMacFilter("InternetGatewayDevice.LANDevice.1.WLANConfiguration.1.X_HW_MacFilter.1",
                "1","AA:BB:CC:DD:EE:FF","1"),
              null);
            </script>
        """.trimIndent()
        val page = PanelWrite.parsePage("/html/security/wlanmacfilter.asp", html)
        assertEquals(
            listOf("Domain", "SSIDIndex", "SourceMACAddress", "Enable"),
            page.signatures["stMacFilter"],
        )
        assertEquals(1, page.rows.size)
        val row = page.rows[0]
        assertTrue(row.domain!!.endsWith("X_HW_MacFilter.1"))
        assertEquals("AA:BB:CC:DD:EE:FF", row.fields["SourceMACAddress"])
        assertEquals("SourceMACAddress", row.macField()?.first)
    }

    @Test
    fun `cgi actions parsed with x y and request file`() {
        val html = """
            <script>
            Form.setAction('add.cgi?x=InternetGatewayDevice.LANDevice.1.LANHostConfigManagement.DHCPStaticAddress&RequestFile=html/lan/dhcpstatic.asp');
            var url = "set.cgi?x=InternetGatewayDevice.X_HW_Security&RequestFile=html/security/ipincoming.asp";
            var del = 'del.cgi?x=InternetGatewayDevice.LANDevice.1.LANHostConfigManagement.DHCPStaticAddress.2&amp;RequestFile=html/lan/dhcpstatic.asp';
            </script>
        """.trimIndent()
        val actions = PanelWrite.parseCgiActions(html)
        assertEquals(3, actions.size)
        val add = actions.first { it.kind == CgiKind.ADD }
        assertTrue(add.xPath!!.endsWith("DHCPStaticAddress"))
        assertEquals("html/lan/dhcpstatic.asp", add.requestFile)
        val set = actions.first { it.kind == CgiKind.SET }
        assertEquals("InternetGatewayDevice.X_HW_Security", set.xPath)
        val del = actions.first { it.kind == CgiKind.DEL }
        assertTrue(del.xPath!!.endsWith("DHCPStaticAddress.2"))
    }

    @Test
    fun `write field hints from addParameter and assignments`() {
        val html = """
            <script>
            Form.addParameter('x.SourceMACAddress', getValue('MacAddr'));
            Form.addParameter('x.SSIDIndex', getSelectVal('SsidIndex'));
            x.IpFilterInRight = 1;
            if (x.Enable == 1) { }
            </script>
        """.trimIndent()
        val hints = PanelWrite.parseWriteFieldHints(html)
        assertTrue(hints["x.SourceMACAddress"]!!.contains("MacAddr"))
        assertTrue(hints.containsKey("x.SSIDIndex"))
        assertEquals("1", hints["x.IpFilterInRight"])
        assertFalse(hints.containsKey("x.Enable"))
    }

    @Test
    fun `select options map labels to values`() {
        val html = """
            <select id="FilterMode">
              <option value="0">Blacklist</option>
              <option value="1" selected>Whitelist</option>
            </select>
        """.trimIndent()
        val options = PanelWrite.parseSelectOptions(html)
        assertEquals("0", options["blacklist"])
        assertEquals("1", options["whitelist"])
    }

    @Test
    fun `identify field prefers signature then hints and never guesses`() {
        val page = PanelWrite.parsePage(
            "/x.asp",
            "<script>Form.addParameter('x.SourceMACAddress', getValue('MacAddr'));</script>",
        )
        assertEquals(
            "MacAddr",
            PanelWrite.identifyField(page, listOf("Domain", "MacAddr"), "mac"),
        )
        assertEquals(
            "SourceMACAddress",
            PanelWrite.identifyField(page, emptyList(), "mac"),
        )
        assertNull(PanelWrite.identifyField(page, emptyList(), "protocol"))
    }

    @Test
    fun `write request builder shapes panel posts`() {
        val request = PanelWrite.buildWriteRequest(
            pagePath = "/html/security/ipincoming.asp",
            kind = CgiKind.SET,
            xPath = "InternetGatewayDevice.X_HW_Security",
            fields = listOf("IpFilterInRight" to "1"),
            token = "tok123",
        )
        assertEquals(
            "/html/security/set.cgi?x=InternetGatewayDevice.X_HW_Security" +
                "&RequestFile=html%2Fsecurity%2Fipincoming.asp",
            request.path,
        )
        assertEquals("x.IpFilterInRight=1&x.X_HW_Token=tok123", request.body)

        val dhcp = PanelWrite.buildWriteRequest(
            pagePath = "/html/lan/dhcpstatic.asp",
            kind = CgiKind.ADD,
            xPath = "InternetGatewayDevice.LANDevice.1.LANHostConfigManagement.DHCPStaticAddress",
            fields = listOf(
                "Yiaddr" to "192.168.100.50",
                "Chaddr" to "AA:BB:CC:DD:EE:FF",
                "Enable" to "1",
            ),
            token = "tok123",
            actionPathOverride = "/add.cgi",
            includeRequestFile = false,
        )
        assertTrue(dhcp.path.startsWith("/add.cgi?x=InternetGatewayDevice"))
        assertFalse(dhcp.path.contains("RequestFile"))
        assertEquals(
            "x.Yiaddr=192.168.100.50&x.Chaddr=AA%3ABB%3ACC%3ADD%3AEE%3AFF" +
                "&x.Enable=1&x.X_HW_Token=tok123",
            dhcp.body,
        )
    }

    @Test
    fun `parent path strips instance index only`() {
        assertEquals(
            "InternetGatewayDevice.LANDevice.1.LANHostConfigManagement.DHCPStaticAddress",
            PanelWrite.parentPath(
                "InternetGatewayDevice.LANDevice.1.LANHostConfigManagement.DHCPStaticAddress.2",
            ),
        )
        assertNull(PanelWrite.parentPath("InternetGatewayDevice.X_HW_Security"))
    }

    @Test
    fun `mac normalization and equality`() {
        assertEquals("AA:BB:CC:DD:EE:FF", PanelWrite.normalizeMac("aa-bb-cc-dd-ee-ff"))
        assertEquals("AA:BB:CC:DD:EE:FF", PanelWrite.normalizeMac("aabbccddeeff"))
        assertNull(PanelWrite.normalizeMac("AA:BB:CC"))
        assertNull(PanelWrite.normalizeMac("not a mac"))
        assertTrue(PanelWrite.macEquals("aa:bb:cc:dd:ee:ff", "AA-BB-CC-DD-EE-FF"))
        assertFalse(PanelWrite.macEquals("aa:bb:cc:dd:ee:ff", "AA:BB:CC:DD:EE:FE"))
    }

    @Test
    fun `fixed ip validation`() {
        val gateway = "192.168.100.1"
        val mask = "255.255.255.0"
        assertNull(PanelWrite.validateFixedIp("192.168.100.50", gateway, mask))
        assertTrue(
            PanelWrite.validateFixedIp("192.168.100.1", gateway, mask)!!
                .contains("router's own address"),
        )
        assertTrue(
            PanelWrite.validateFixedIp("192.168.1.50", gateway, mask)!!
                .contains("outside the home network"),
        )
        assertTrue(
            PanelWrite.validateFixedIp("192.168.100.0", gateway, mask)!!
                .contains("network address"),
        )
        assertTrue(
            PanelWrite.validateFixedIp("192.168.100.255", gateway, mask)!!
                .contains("broadcast"),
        )
        assertTrue(
            PanelWrite.validateFixedIp("999.1.1.1", gateway, mask)!!
                .contains("valid IPv4"),
        )
        // Wider mask: neighbouring /24 is inside a /16 LAN.
        assertNull(PanelWrite.validateFixedIp("192.168.5.50", gateway, "255.255.0.0"))
    }
}

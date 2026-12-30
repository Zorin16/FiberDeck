package app.fiberdeck.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParsersTest {

    @Test
    fun `extracts USERDevice constructor args in order`() {
        val html = """
            <script>
            var UserDevinfo = new Array(
              new USERDevice("InternetGatewayDevice.LANDevice.1.Hosts.Host.1",
                "192.168.100.5","AA:BB:CC:DD:EE:FF","SSID1","IPv4","DHCP",
                "Online","WLAN","01:02:03","Galaxy Phone","1","0","Phone"),
              null);
            </script>
        """.trimIndent()
        val objects = Parsers.jsObjects(html, "USERDevice")
        assertEquals(1, objects.size)
        val args = objects[0].args
        assertEquals("192.168.100.5", args[1])
        assertEquals("AA:BB:CC:DD:EE:FF", args[2])
        assertEquals("SSID1", args[3])
        assertEquals("Online", args[6])
        assertEquals("Galaxy Phone", args[9])
    }

    @Test
    fun `decodes hex escapes in constructor args`() {
        // Panel escapes '.' as \x2e, ':' as \x3a, '-' as \x2d in strings.
        val html = """new USERDevice("x","192\x2e168\x2e100\x2e5","AA\x3aBB","SSID1")"""
        val args = Parsers.jsObjects(html, "USERDevice")[0].args
        assertEquals("192.168.100.5", args[1])
        assertEquals("AA:BB", args[2])
    }

    @Test
    fun `label values from html table`() {
        val html = """
            <table>
              <tr><td>Product Name:</td><td>HG8245</td></tr>
              <tr><td>RX Optical Power:</td><td>-19.5 dBm</td></tr>
              <tr><td>Working Voltage:</td><td>3300 mV</td></tr>
            </table>
        """.trimIndent()
        val labels = Parsers.labelValues(html)
        assertEquals("HG8245", labels["product name"])
        assertEquals(-19.5, Parsers.parseDouble(labels["rx optical power"])!!, 0.001)
        assertEquals(3300, Parsers.parseInt(labels["working voltage"]))
    }

    @Test
    fun `duration parsing`() {
        assertEquals(3723L, Parsers.parseDurationSeconds("01:02:03"))
        assertEquals(90061L, Parsers.parseDurationSeconds("1 days 01:01:01"))
        assertEquals(300L, Parsers.parseDurationSeconds("300"))
        assertNull(Parsers.parseDurationSeconds("not a duration"))
        assertNull(Parsers.parseDurationSeconds(null))
    }

    @Test
    fun `mac and ip shape helpers`() {
        assertEquals("AA:BB:CC:DD:EE:FF", Parsers.findMac("mac aa-bb-cc-dd-ee-ff end"))
        assertEquals("192.168.100.1", Parsers.findIpv4("gateway 192.168.100.1 mask"))
        assertNull(Parsers.findIpv4("999.999.999.999"))
    }

    @Test
    fun `empty and garbage pages yield no objects`() {
        assertEquals(0, Parsers.jsObjects("<html><body>404</body></html>").size)
        assertEquals(0, Parsers.labelValues("").size)
    }
}

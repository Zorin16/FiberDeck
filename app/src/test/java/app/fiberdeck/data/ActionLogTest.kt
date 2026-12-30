package app.fiberdeck.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionLogTest {

    private fun entry(
        feature: LogFeature,
        ok: Boolean?,
        at: Long = 1_700_000_000_000,
        detail: String = "detail",
    ) = ActionLogEntry(at, feature, ok, "stage", detail)

    @Test
    fun `redaction strips mac ip token password ssid serial`() {
        val raw = "block AA:BB:CC:DD:EE:FF at 192.168.100.3 " +
            "password=hunter2 token=abc123 cookie=tid=xyz " +
            "ssid=HomeWifi serial=1234567890abcdef"
        val redacted = ActionLogLogic.redact(raw)
        assertFalse(redacted.contains("AA:BB"))
        assertFalse(redacted.contains("192.168"))
        assertFalse(redacted.contains("hunter2"))
        assertFalse(redacted.contains("abc123"))
        assertFalse(redacted.contains("HomeWifi"))
        assertTrue(redacted.contains("<mac>"))
        assertTrue(redacted.contains("<ip>"))
        assertTrue(redacted.contains("<redacted>"))
    }

    @Test
    fun `log cap keeps newest within count and size`() {
        val many = (1..1000).map {
            entry(LogFeature.LOGIN, true, at = it.toLong(), detail = "x".repeat(200))
        }
        val capped = ActionLogLogic.cap(many)
        assertTrue(capped.size <= ActionLogLogic.MAX_ENTRIES)
        assertEquals(1000L, capped.last().atMillis)
        assertTrue(
            capped.sumOf { ActionLogLogic.encode(it).length + 1 } <=
                ActionLogLogic.MAX_CHARS,
        )
    }

    @Test
    fun `encode decode round trip with tabs and newlines`() {
        val original = entry(
            LogFeature.DEVICE_BLOCK, false,
            detail = "stage\tfailed\nreason \\ here",
        )
        val decoded = ActionLogLogic.decode(ActionLogLogic.encode(original))
        assertEquals(original, decoded)
    }

    @Test
    fun `health reflects last decisive result per feature`() {
        val entries = listOf(
            entry(LogFeature.LOGIN, true),
            entry(LogFeature.DEVICE_BLOCK, true),
            entry(LogFeature.DEVICE_BLOCK, false),
            entry(LogFeature.WIFI, null),
        )
        val health = ActionLogLogic.health(entries)
            .associateBy { it.feature }
        assertEquals(FeatureHealth.WORKING, health[LogFeature.LOGIN]!!.health)
        assertEquals(
            FeatureHealth.FAILING,
            health[LogFeature.DEVICE_BLOCK]!!.health,
        )
        assertEquals(FeatureHealth.NOT_TESTED, health[LogFeature.WIFI]!!.health)
        assertEquals(FeatureHealth.NOT_TESTED, health[LogFeature.REBOOT]!!.health)
    }

    @Test
    fun `report contains health diagnostics log and no secrets`() {
        val report = ActionLogLogic.report(
            appVersion = "1.7.0",
            diagnostics = "recipe macfilter fn=AddMacFilter token=sekrit",
            entries = listOf(
                entry(
                    LogFeature.DEVICE_BLOCK, false,
                    detail = "AA:BB:CC:DD:EE:FF still listed",
                ),
            ),
        )
        assertTrue(report.contains("feature health"))
        assertTrue(report.contains("Device block/unblock: FAILING"))
        assertTrue(report.contains("action log"))
        assertFalse(report.contains("AA:BB"))
        assertFalse(report.contains("sekrit"))
    }

    @Test
    fun `dashboard presence working only with key values`() {
        val full = DashboardPresence(
            wanIp = true, gateway = true, dns = true, opticalRx = true,
            model = true, devicesOnline = 2, internetUp = true,
        )
        assertTrue(full.working)
        assertTrue(full.detail().contains("devicesOnline=2"))
        assertTrue(full.detail().contains("internetUp=true"))

        // Page loaded but nothing parsed: FAILING, fields named.
        val empty = DashboardPresence(
            wanIp = false, gateway = false, dns = false,
            opticalRx = false, model = false, devicesOnline = null,
            internetUp = null,
        )
        assertFalse(empty.working)
        assertTrue(empty.detail().contains("missing=internetUp,wanIp|opticalRx,devicesOnline"))
        assertTrue(empty.detail().contains("internetUp=unknown"))

        // Optical alone satisfies the wanIp|opticalRx requirement;
        // internet known-down is still a known value.
        val opticalOnly = DashboardPresence(
            wanIp = false, gateway = false, dns = false,
            opticalRx = true, model = false, devicesOnline = 1,
            internetUp = false,
        )
        assertTrue(opticalOnly.working)
    }

    @Test
    fun `wifi and traffic presence semantics`() {
        assertTrue(
            WifiPresence(true, true, true, true, 2).working,
        )
        val noChannel = WifiPresence(true, false, true, true, 1)
        assertFalse(noChannel.working)
        assertTrue(noChannel.detail().contains("missing=channelPresent"))
        assertTrue(noChannel.detail().contains("ssidCount=1"))
        assertFalse(WifiPresence(false, false, false, false, 0).working)

        assertTrue(TrafficPresence(true, true, true).working)
        // Packets-only source still counts as working traffic.
        assertTrue(TrafficPresence(true, false, true).working)
        val none = TrafficPresence(false, false, false)
        assertFalse(none.working)
        assertTrue(none.detail().contains("missing=counterSource"))
    }
}

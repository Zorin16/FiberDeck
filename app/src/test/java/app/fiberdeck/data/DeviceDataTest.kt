package app.fiberdeck.data

import app.fiberdeck.router.ConnectedDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceDataTest {

    private fun device(
        mac: String?,
        ip: String? = "192.168.100.5",
        name: String? = "Phone",
        online: Boolean? = true,
    ) = ConnectedDevice(
        hostName = name,
        ipAddress = ip,
        macAddress = mac,
        online = online,
    )

    @Test
    fun `baseline record does not flag existing devices as new`() {
        val result = DeviceHistoryLogic.recordSnapshot(
            history = emptyMap(),
            previousEvents = emptyList(),
            devices = listOf(device("AA:BB:CC:DD:EE:FF"), device("11:22:33:44:55:66")),
            nowMillis = 1_000L,
            isBaseline = true,
        )
        assertEquals(2, result.history.size)
        assertTrue(result.newMacs.isEmpty())
        assertEquals(2, result.events.count { it.type == HistoryEventType.FIRST_SEEN })
    }

    @Test
    fun `never seen mac after baseline is new and transitions recorded`() {
        val first = DeviceHistoryLogic.recordSnapshot(
            emptyMap(), emptyList(),
            listOf(device("AA:BB:CC:DD:EE:FF")),
            nowMillis = 1_000L, isBaseline = true,
        )
        // Known device goes offline (absent), new device appears.
        val second = DeviceHistoryLogic.recordSnapshot(
            first.history, first.events,
            listOf(device("11:22:33:44:55:66", ip = "192.168.100.6", name = "TV")),
            nowMillis = 2_000L, isBaseline = false,
        )
        assertEquals(listOf("11:22:33:44:55:66"), second.newMacs)
        assertEquals(false, second.history["AA:BB:CC:DD:EE:FF"]?.wasOnline)
        assertTrue(
            second.events.any {
                it.macAddress == "AA:BB:CC:DD:EE:FF" && it.type == HistoryEventType.OFFLINE
            },
        )
        // Known device returns online: ONLINE event, not new.
        val third = DeviceHistoryLogic.recordSnapshot(
            second.history, second.events,
            listOf(
                device("AA:BB:CC:DD:EE:FF"),
                device("11:22:33:44:55:66", ip = "192.168.100.6", name = "TV"),
            ),
            nowMillis = 3_000L, isBaseline = false,
        )
        assertTrue(third.newMacs.isEmpty())
        assertTrue(
            third.events.any {
                it.macAddress == "AA:BB:CC:DD:EE:FF" && it.type == HistoryEventType.ONLINE
            },
        )
        val entry = third.history["AA:BB:CC:DD:EE:FF"]!!
        assertEquals(1_000L, entry.firstSeenMillis)
        assertEquals(3_000L, entry.lastSeenMillis)
        assertEquals(2, entry.timesSeen)
    }

    @Test
    fun `devices without valid mac are ignored by history`() {
        val result = DeviceHistoryLogic.recordSnapshot(
            emptyMap(), emptyList(),
            listOf(device(null), device("garbage")),
            nowMillis = 1_000L, isBaseline = false,
        )
        assertTrue(result.history.isEmpty())
        assertTrue(result.newMacs.isEmpty())
    }

    @Test
    fun `history profile and event codecs round trip`() {
        val profiles = mapOf(
            "AA:BB:CC:DD:EE:FF" to DeviceProfile(
                "AA:BB:CC:DD:EE:FF", "Ali's Phone\t📱", DeviceIcon.PHONE,
            ),
        )
        assertEquals(
            profiles,
            DeviceHistoryLogic.decodeProfiles(DeviceHistoryLogic.encodeProfiles(profiles)),
        )
        val history = mapOf(
            "AA:BB:CC:DD:EE:FF" to DeviceHistoryEntry(
                macAddress = "AA:BB:CC:DD:EE:FF",
                firstSeenMillis = 100L,
                lastSeenMillis = 200L,
                lastOnlineMillis = 200L,
                timesSeen = 3,
                lastIpAddress = "192.168.100.5",
                lastHostName = "Galaxy Phone",
                wasOnline = true,
            ),
        )
        assertEquals(
            history,
            DeviceHistoryLogic.decodeHistory(DeviceHistoryLogic.encodeHistory(history)),
        )
        val events = listOf(
            HistoryEvent("AA:BB:CC:DD:EE:FF", 100L, HistoryEventType.FIRST_SEEN),
            HistoryEvent("AA:BB:CC:DD:EE:FF", 200L, HistoryEventType.OFFLINE),
        )
        assertEquals(
            events,
            DeviceHistoryLogic.decodeEvents(DeviceHistoryLogic.encodeEvents(events)),
        )
        assertTrue(DeviceHistoryLogic.decodeHistory("garbage").isEmpty())
        assertTrue(DeviceHistoryLogic.decodeProfiles(null).isEmpty())
    }

    @Test
    fun `vendor lookup and randomized mac honesty`() {
        assertEquals("Apple", MacVendor.lookup("00:03:93:11:22:33"))
        assertEquals("TP-Link", MacVendor.lookup("50:C7:BF:11:22:33"))
        assertNull(MacVendor.lookup("00:00:00:11:22:33"))
        // Locally administered bit set -> randomized, no vendor claim.
        assertTrue(MacVendor.isRandomized("02:11:22:33:44:55"))
        assertTrue(MacVendor.isRandomized("DA:A1:19:00:00:00"))
        assertNull(MacVendor.lookup("02:11:22:33:44:55"))
        assertTrue(
            MacVendor.describe("02:11:22:33:44:55")!!.contains("Randomized"),
        )
        assertFalse(MacVendor.isRandomized("00:03:93:11:22:33"))
    }

    @Test
    fun `wake on lan magic packet shape`() {
        val packet = WakeOnLan.magicPacket("AA:BB:CC:DD:EE:FF")!!
        assertEquals(102, packet.size)
        assertTrue(packet.take(6).all { it == 0xFF.toByte() })
        val macBytes = listOf(0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0xFF)
            .map { it.toByte() }
        for (repeat in 0 until 16) {
            assertEquals(macBytes, packet.slice(6 + repeat * 6 until 12 + repeat * 6))
        }
        assertNull(WakeOnLan.magicPacket("not-a-mac"))
        assertEquals("192.168.100.255", WakeOnLan.subnetBroadcast("192.168.100.5"))
        assertNull(WakeOnLan.subnetBroadcast("garbage"))
    }

    @Test
    fun `search and sort devices`() {
        val devices = listOf(
            device("00:03:93:11:22:33", ip = "192.168.100.20", name = "iPhone", online = false),
            device("50:C7:BF:11:22:33", ip = "192.168.100.3", name = "Router AP"),
            device("AA:BB:CC:DD:EE:FF", ip = "192.168.100.10", name = "Laptop"),
        )
        val profiles = mapOf(
            "AA:BB:CC:DD:EE:FF" to DeviceProfile(
                "AA:BB:CC:DD:EE:FF", "Work laptop", DeviceIcon.LAPTOP,
            ),
        )
        val enriched = DeviceListLogic.enrich(devices, profiles, emptyMap())
        // Custom name wins for display and search.
        assertEquals(
            listOf("Work laptop"),
            DeviceListLogic.filterSort(enriched, "work", DeviceSort.NAME)
                .map { it.displayName },
        )
        assertEquals(
            listOf("iPhone"),
            DeviceListLogic.filterSort(enriched, "apple", DeviceSort.NAME)
                .map { it.displayName },
        )
        // Online first puts offline iPhone last.
        assertEquals(
            "iPhone",
            DeviceListLogic.filterSort(enriched, "", DeviceSort.ONLINE_FIRST)
                .last().displayName,
        )
        // Numeric IP order, not lexicographic.
        assertEquals(
            listOf("192.168.100.3", "192.168.100.10", "192.168.100.20"),
            DeviceListLogic.filterSort(enriched, "", DeviceSort.IP_ADDRESS)
                .map { it.device.ipAddress },
        )
    }
}

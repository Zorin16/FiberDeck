package app.fiberdeck.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleLogicTest {

    private val device = ScheduledDevice("AA:BB:CC:DD:EE:FF", "192.168.100.50", "Kid tablet")

    @Test
    fun `daytime window`() {
        val config = ScheduleConfig(
            enabled = true,
            startMinute = 9 * 60,
            endMinute = 17 * 60,
            daysMask = 0b0011111, // Mon-Fri
            devices = listOf(device),
        )
        assertTrue(ScheduleLogic.isBlockWindowActive(config, 10 * 60, 1)) // Mon 10:00
        assertFalse(ScheduleLogic.isBlockWindowActive(config, 8 * 60, 1)) // Mon 08:00
        assertFalse(ScheduleLogic.isBlockWindowActive(config, 17 * 60, 1)) // end exclusive
        assertFalse(ScheduleLogic.isBlockWindowActive(config, 10 * 60, 6)) // Sat
    }

    @Test
    fun `overnight window belongs to start day`() {
        val config = ScheduleConfig(
            enabled = true,
            startMinute = 22 * 60,
            endMinute = 7 * 60,
            daysMask = 1 shl 4, // Friday only
            devices = listOf(device),
        )
        assertTrue(ScheduleLogic.isBlockWindowActive(config, 23 * 60, 5)) // Fri 23:00
        assertTrue(ScheduleLogic.isBlockWindowActive(config, 3 * 60, 6)) // Sat 03:00
        assertFalse(ScheduleLogic.isBlockWindowActive(config, 3 * 60, 5)) // Fri 03:00
        assertFalse(ScheduleLogic.isBlockWindowActive(config, 23 * 60, 6)) // Sat 23:00
        assertFalse(ScheduleLogic.isBlockWindowActive(config, 12 * 60, 6)) // Sat noon
    }

    @Test
    fun `disabled or invalid config never blocks`() {
        val base = ScheduleConfig(
            enabled = true, startMinute = 22 * 60, endMinute = 7 * 60,
            devices = listOf(device),
        )
        assertFalse(
            ScheduleLogic.isBlockWindowActive(
                base.copy(enabled = false), 23 * 60, 1,
            ),
        )
        assertFalse(
            ScheduleLogic.isBlockWindowActive(
                base.copy(devices = emptyList()), 23 * 60, 1,
            ),
        )
        assertFalse(
            ScheduleLogic.isBlockWindowActive(
                base.copy(startMinute = base.endMinute), 23 * 60, 1,
            ),
        )
    }

    @Test
    fun `encode decode round trip`() {
        val config = ScheduleConfig(
            enabled = true,
            startMinute = 21 * 60 + 30,
            endMinute = 6 * 60 + 45,
            daysMask = 0b1010101,
            devices = listOf(
                device,
                ScheduledDevice("11:22:33:44:55:66", null, "Phone"),
            ),
        )
        assertEquals(config, ScheduleLogic.decode(ScheduleLogic.encode(config)))
        assertEquals(ScheduleConfig(), ScheduleLogic.decode(null))
        assertEquals(ScheduleConfig(), ScheduleLogic.decode("garbage"))
    }

    @Test
    fun `format minute`() {
        assertEquals("12:00 AM", ScheduleLogic.formatMinute(0))
        assertEquals("7:05 AM", ScheduleLogic.formatMinute(7 * 60 + 5))
        assertEquals("12:30 PM", ScheduleLogic.formatMinute(12 * 60 + 30))
        assertEquals("10:00 PM", ScheduleLogic.formatMinute(22 * 60))
    }
}

package app.fiberdeck.data

/**
 * App-side internet-block schedule (Batch 3 fallback for firmwares
 * without parental control). Pure logic, unit-tested; the Android job
 * that applies it lives in AppSchedule.kt.
 *
 * The schedule blocks selected devices' internet (Batch 2 IP filter)
 * during a daily window. It is NOT a router schedule: it only works
 * while this phone is powered, on the home Wi-Fi, and able to log in —
 * disclosed in the UI before the user enables it. Default off.
 */
data class ScheduledDevice(
    val macAddress: String,
    val ipAddress: String?,
    val name: String,
)

data class ScheduleConfig(
    val enabled: Boolean = false,
    /** Minutes from midnight, local time. */
    val startMinute: Int = 22 * 60,
    val endMinute: Int = 7 * 60,
    /** Bit 0 = Monday … bit 6 = Sunday. Window start day decides. */
    val daysMask: Int = 0b1111111,
    val devices: List<ScheduledDevice> = emptyList(),
) {
    val isValid: Boolean
        get() = startMinute in 0..1439 && endMinute in 0..1439 &&
            startMinute != endMinute && daysMask != 0 && devices.isNotEmpty()
}

object ScheduleLogic {

    /**
     * Is the block window active at [minuteOfDay] on [dayOfWeek]
     * (1 = Monday … 7 = Sunday)? Overnight windows (start > end, e.g.
     * 22:00–07:00) belong to the day they start: Friday 22:00–07:00
     * covers Saturday 03:00 when Friday is selected.
     */
    fun isBlockWindowActive(
        config: ScheduleConfig,
        minuteOfDay: Int,
        dayOfWeek: Int,
    ): Boolean {
        if (!config.enabled || !config.isValid) return false
        fun daySelected(day: Int): Boolean {
            val normalized = ((day - 1) % 7 + 7) % 7 + 1
            return config.daysMask and (1 shl (normalized - 1)) != 0
        }
        return if (config.startMinute < config.endMinute) {
            daySelected(dayOfWeek) &&
                minuteOfDay >= config.startMinute &&
                minuteOfDay < config.endMinute
        } else {
            // Overnight: evening part belongs to today, morning part
            // belongs to yesterday's window.
            (daySelected(dayOfWeek) && minuteOfDay >= config.startMinute) ||
                (daySelected(dayOfWeek - 1) && minuteOfDay < config.endMinute)
        }
    }

    fun formatMinute(minuteOfDay: Int): String {
        val hour24 = (minuteOfDay / 60) % 24
        val minute = minuteOfDay % 60
        val suffix = if (hour24 < 12) "AM" else "PM"
        val hour12 = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }
        return "%d:%02d %s".format(hour12, minute, suffix)
    }

    // ---- persistence encoding (pipe/comma, no JSON dependency) ---------------

    fun encode(config: ScheduleConfig): String {
        val devices = config.devices.joinToString(";") { device ->
            listOf(
                device.macAddress,
                device.ipAddress.orEmpty(),
                device.name.replace(";", " ").replace("|", " "),
            ).joinToString("|")
        }
        return listOf(
            if (config.enabled) "1" else "0",
            config.startMinute.toString(),
            config.endMinute.toString(),
            config.daysMask.toString(),
            devices,
        ).joinToString("\n")
    }

    fun decode(raw: String?): ScheduleConfig {
        if (raw.isNullOrBlank()) return ScheduleConfig()
        val lines = raw.split("\n")
        if (lines.size < 5) return ScheduleConfig()
        val devices = lines[4].split(";").mapNotNull { entry ->
            val parts = entry.split("|")
            if (parts.size < 3 || parts[0].isBlank()) {
                null
            } else {
                ScheduledDevice(
                    macAddress = parts[0],
                    ipAddress = parts[1].takeIf { it.isNotBlank() },
                    name = parts[2],
                )
            }
        }
        return ScheduleConfig(
            enabled = lines[0] == "1",
            startMinute = lines[1].toIntOrNull()?.coerceIn(0, 1439) ?: 22 * 60,
            endMinute = lines[2].toIntOrNull()?.coerceIn(0, 1439) ?: 7 * 60,
            daysMask = lines[3].toIntOrNull()?.and(0b1111111) ?: 0b1111111,
            devices = devices,
        )
    }
}

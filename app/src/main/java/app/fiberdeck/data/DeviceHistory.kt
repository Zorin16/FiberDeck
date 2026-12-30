package app.fiberdeck.data

import app.fiberdeck.router.ConnectedDevice
import app.fiberdeck.router.PanelWrite
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * App-recorded device enrichment + history (Batch 2). The router does
 * not keep a seen-history, so FiberDeck records first-seen / last-seen /
 * online-offline transitions itself, keyed by MAC, whenever it loads the
 * device list (foreground or the opt-in background check). The UI labels
 * this as app-recorded, with gaps while the app was not checking.
 *
 * Pure logic + a simple line codec (no Android / org.json) so it is
 * unit-tested directly; [DeviceStore] persists the encoded strings.
 */

enum class DeviceIcon {
    PHONE, TABLET, LAPTOP, DESKTOP, TV, ROUTER, PRINTER, WATCH,
    SPEAKER, GAME, CAMERA, LIGHT, OTHER,
}

data class DeviceProfile(
    val macAddress: String,
    val customName: String? = null,
    val icon: DeviceIcon = DeviceIcon.OTHER,
)

enum class HistoryEventType { FIRST_SEEN, ONLINE, OFFLINE }

data class HistoryEvent(
    val macAddress: String,
    val atMillis: Long,
    val type: HistoryEventType,
)

data class DeviceHistoryEntry(
    val macAddress: String,
    val firstSeenMillis: Long,
    val lastSeenMillis: Long,
    val lastOnlineMillis: Long?,
    val timesSeen: Int,
    val lastIpAddress: String?,
    val lastHostName: String?,
    /** Online state at the last record; null = never recorded online/offline. */
    val wasOnline: Boolean?,
)

data class RecordResult(
    val history: Map<String, DeviceHistoryEntry>,
    val events: List<HistoryEvent>,
    /** MACs never seen before this snapshot (empty on the baseline record). */
    val newMacs: List<String>,
)

object DeviceHistoryLogic {

    const val MAX_EVENTS = 300

    /**
     * Folds one device-list snapshot into [history].
     *
     * [isBaseline] is true for the very first record ever: every device
     * is first-seen then, but none count as "new" for notifications —
     * otherwise enabling alerts would flood the user with their whole
     * existing network.
     *
     * A device previously online that is now absent from the list (or
     * reported offline) records one OFFLINE transition. Devices without
     * a valid MAC are ignored: history is keyed by MAC.
     */
    fun recordSnapshot(
        history: Map<String, DeviceHistoryEntry>,
        previousEvents: List<HistoryEvent>,
        devices: List<ConnectedDevice>,
        nowMillis: Long,
        isBaseline: Boolean,
    ): RecordResult {
        val updated = LinkedHashMap(history)
        val newEvents = mutableListOf<HistoryEvent>()
        val newMacs = mutableListOf<String>()
        val seenNow = mutableSetOf<String>()

        for (device in devices) {
            val mac = PanelWrite.normalizeMac(device.macAddress) ?: continue
            if (!seenNow.add(mac)) continue
            val online = device.online != false
            val existing = updated[mac]
            if (existing == null) {
                updated[mac] = DeviceHistoryEntry(
                    macAddress = mac,
                    firstSeenMillis = nowMillis,
                    lastSeenMillis = nowMillis,
                    lastOnlineMillis = if (online) nowMillis else null,
                    timesSeen = 1,
                    lastIpAddress = device.ipAddress,
                    lastHostName = device.hostName,
                    wasOnline = online,
                )
                newEvents.add(HistoryEvent(mac, nowMillis, HistoryEventType.FIRST_SEEN))
                if (!isBaseline) newMacs.add(mac)
            } else {
                if (existing.wasOnline == false && online) {
                    newEvents.add(HistoryEvent(mac, nowMillis, HistoryEventType.ONLINE))
                } else if (existing.wasOnline == true && !online) {
                    newEvents.add(HistoryEvent(mac, nowMillis, HistoryEventType.OFFLINE))
                }
                updated[mac] = existing.copy(
                    lastSeenMillis = nowMillis,
                    lastOnlineMillis = if (online) nowMillis else existing.lastOnlineMillis,
                    timesSeen = existing.timesSeen + 1,
                    lastIpAddress = device.ipAddress ?: existing.lastIpAddress,
                    lastHostName = device.hostName ?: existing.lastHostName,
                    wasOnline = online,
                )
            }
        }

        // Previously-online devices missing from this snapshot went offline.
        for ((mac, entry) in history) {
            if (mac !in seenNow && entry.wasOnline == true) {
                updated[mac] = entry.copy(wasOnline = false)
                newEvents.add(HistoryEvent(mac, nowMillis, HistoryEventType.OFFLINE))
            }
        }

        val events = (previousEvents + newEvents)
            .sortedBy { it.atMillis }
            .takeLast(MAX_EVENTS)
        return RecordResult(updated, events, newMacs)
    }

    // ---- codec -------------------------------------------------------------
    // One record per line, tab-separated, free-text fields URL-encoded so
    // names with any characters survive. Versioned by the header line.

    private fun enc(value: String?): String =
        URLEncoder.encode(value ?: "", "UTF-8")

    private fun dec(value: String): String? =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrNull()?.takeIf { it.isNotEmpty() }

    fun encodeProfiles(profiles: Map<String, DeviceProfile>): String =
        profiles.values.joinToString("\n") { profile ->
            listOf(
                profile.macAddress,
                enc(profile.customName),
                profile.icon.name,
            ).joinToString("\t")
        }

    fun decodeProfiles(raw: String?): Map<String, DeviceProfile> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.lineSequence().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 3) return@mapNotNull null
            val mac = PanelWrite.normalizeMac(parts[0]) ?: return@mapNotNull null
            mac to DeviceProfile(
                macAddress = mac,
                customName = dec(parts[1]),
                icon = runCatching { DeviceIcon.valueOf(parts[2]) }
                    .getOrDefault(DeviceIcon.OTHER),
            )
        }.toMap()
    }

    fun encodeHistory(history: Map<String, DeviceHistoryEntry>): String =
        history.values.joinToString("\n") { entry ->
            listOf(
                entry.macAddress,
                entry.firstSeenMillis.toString(),
                entry.lastSeenMillis.toString(),
                (entry.lastOnlineMillis ?: -1L).toString(),
                entry.timesSeen.toString(),
                enc(entry.lastIpAddress),
                enc(entry.lastHostName),
                when (entry.wasOnline) {
                    true -> "1"
                    false -> "0"
                    null -> ""
                },
            ).joinToString("\t")
        }

    fun decodeHistory(raw: String?): Map<String, DeviceHistoryEntry> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.lineSequence().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 8) return@mapNotNull null
            val mac = PanelWrite.normalizeMac(parts[0]) ?: return@mapNotNull null
            val first = parts[1].toLongOrNull() ?: return@mapNotNull null
            val last = parts[2].toLongOrNull() ?: return@mapNotNull null
            mac to DeviceHistoryEntry(
                macAddress = mac,
                firstSeenMillis = first,
                lastSeenMillis = last,
                lastOnlineMillis = parts[3].toLongOrNull()?.takeIf { it >= 0 },
                timesSeen = parts[4].toIntOrNull() ?: 1,
                lastIpAddress = dec(parts[5]),
                lastHostName = dec(parts[6]),
                wasOnline = when (parts[7]) {
                    "1" -> true
                    "0" -> false
                    else -> null
                },
            )
        }.toMap()
    }

    fun encodeEvents(events: List<HistoryEvent>): String =
        events.joinToString("\n") { event ->
            listOf(event.macAddress, event.atMillis.toString(), event.type.name)
                .joinToString("\t")
        }

    fun decodeEvents(raw: String?): List<HistoryEvent> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lineSequence().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 3) return@mapNotNull null
            val mac = PanelWrite.normalizeMac(parts[0]) ?: return@mapNotNull null
            val at = parts[1].toLongOrNull() ?: return@mapNotNull null
            val type = runCatching { HistoryEventType.valueOf(parts[2]) }
                .getOrNull() ?: return@mapNotNull null
            HistoryEvent(mac, at, type)
        }.toList()
    }
}

/** Search + sort for the devices list (pure, unit-tested). */
enum class DeviceSort { ONLINE_FIRST, NAME, IP_ADDRESS, LAST_SEEN, VENDOR }

data class EnrichedDevice(
    val device: ConnectedDevice,
    val profile: DeviceProfile?,
    val history: DeviceHistoryEntry?,
    val vendor: String?,
) {
    val macAddress: String? get() = PanelWrite.normalizeMac(device.macAddress)
    val displayName: String
        get() = profile?.customName?.takeIf { it.isNotBlank() } ?: device.displayName
    val icon: DeviceIcon get() = profile?.icon ?: DeviceIcon.OTHER
}

object DeviceListLogic {

    fun enrich(
        devices: List<ConnectedDevice>,
        profiles: Map<String, DeviceProfile>,
        history: Map<String, DeviceHistoryEntry>,
    ): List<EnrichedDevice> = devices.map { device ->
        val mac = PanelWrite.normalizeMac(device.macAddress)
        EnrichedDevice(
            device = device,
            profile = mac?.let { profiles[it] },
            history = mac?.let { history[it] },
            vendor = MacVendor.lookup(device.macAddress),
        )
    }

    fun filterSort(
        devices: List<EnrichedDevice>,
        query: String,
        sort: DeviceSort,
    ): List<EnrichedDevice> {
        val needle = query.trim().lowercase()
        val filtered = if (needle.isEmpty()) {
            devices
        } else {
            devices.filter { enriched ->
                listOfNotNull(
                    enriched.displayName,
                    enriched.device.hostName,
                    enriched.device.ipAddress,
                    enriched.device.macAddress,
                    enriched.vendor,
                    enriched.device.ssid,
                ).any { it.lowercase().contains(needle) }
            }
        }
        val byName = compareBy<EnrichedDevice> { it.displayName.lowercase() }
        return when (sort) {
            DeviceSort.ONLINE_FIRST -> filtered.sortedWith(
                compareByDescending<EnrichedDevice> { it.device.online != false }
                    .then(byName),
            )
            DeviceSort.NAME -> filtered.sortedWith(byName)
            DeviceSort.IP_ADDRESS -> filtered.sortedWith(
                compareBy<EnrichedDevice> {
                    PanelWrite.ipv4ToLong(it.device.ipAddress) ?: Long.MAX_VALUE
                }.then(byName),
            )
            DeviceSort.LAST_SEEN -> filtered.sortedWith(
                compareByDescending<EnrichedDevice> { it.history?.lastSeenMillis ?: 0L }
                    .then(byName),
            )
            DeviceSort.VENDOR -> filtered.sortedWith(
                compareBy<EnrichedDevice> { it.vendor?.lowercase() ?: "￿" }
                    .then(byName),
            )
        }
    }
}

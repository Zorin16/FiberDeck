package app.fiberdeck.router

/**
 * Traffic-counter discovery and parsing (Batch 4).
 *
 * What the firmware family actually exposes (PROTOCOL.md §3, HIGH):
 * per-device byte counters do NOT exist. Newer firmware counts exact
 * bytes for (1) the whole WAN connection, (2) each Wi-Fi SSID and
 * (3) each LAN port (`WaninfoStats` / `stPacketInfo`-style constructor
 * rows); the plain old HG8245 may expose none of them. FiberDeck
 * therefore probes the panel's own status pages (discovered menu links
 * first, then static candidates), parses constructor rows generically
 * by signature, and identifies counter fields by name. When nothing is
 * found the UI says so and lists what was checked — values are never
 * invented, and an SSID/port total is only ever labelled as that
 * SSID/port total (attributed to a device only in words, when exactly
 * one known device uses it; see the Traffic screen).
 *
 * Everything here is pure so parsing / wrap / diff logic is unit-tested.
 */

enum class CounterScope { WAN, SSID, LAN_PORT, UNKNOWN }

data class TrafficCounter(
    /** Stable id across reads, e.g. "wan:2_INTERNET_R_VID_200", "ssid:1". */
    val id: String,
    /** Human label, e.g. "WAN (2_INTERNET_R_VID_200)", "SSID1", "LAN2". */
    val label: String,
    val scope: CounterScope,
    val rxBytes: Long,
    val txBytes: Long,
    val rxPackets: Long? = null,
    val txPackets: Long? = null,
    /** Panel page the counter was read from. */
    val sourcePage: String,
    /** Constructor the row came from, or "label table". */
    val constructor: String,
    /**
     * True when the page carried no `function Name(...)` signature and
     * the field order had to be assumed (TR-098 Stats order). The UI
     * discloses this; direction could be swapped on such firmware.
     */
    val mappingAssumed: Boolean = false,
)

/** One probed page and what came of it, for the honest unavailable UI. */
data class CheckedPage(val path: String, val outcome: String)

data class CounterProbeResult(
    val counters: List<TrafficCounter>,
    val checkedPages: List<CheckedPage>,
    /** Pages that yielded at least one counter (poll only these). */
    val counterPages: List<String>,
    val fetchedAtMillis: Long,
) {
    val hasCounters: Boolean get() = counters.isNotEmpty()

    /** Preferred counter for the headline graph: WAN, then SSID, then LAN. */
    val primary: TrafficCounter?
        get() = counters.firstOrNull { it.scope == CounterScope.WAN }
            ?: counters.firstOrNull { it.scope == CounterScope.SSID }
            ?: counters.firstOrNull()
}

object TrafficCounters {

    /**
     * Static candidate status pages (LOW confidence paths, family
     * candidates). Discovered menu links are always probed first; these
     * only fill gaps. Bounded so a probe stays a handful of page loads
     * on the single panel session.
     */
    val staticCandidates = listOf(
        "/html/status/waninfo.asp",
        "/html/bbsp/waninfo/waninfo.asp",
        "/html/bbsp/common/waninfo.asp",
        "/html/bbsp/wan/waninfo.asp",
        "/html/bbsp/common/GetWanInfoStats.asp",
        "/html/status/ethinfo.asp",
        "/html/bbsp/ethinfo/ethinfo.asp",
        "/html/status/wlaninfo.asp",
        "/html/bbsp/wlaninfo/wlaninfo.asp",
        "/html/bbsp/common/GetWlanInfoStats.asp",
        "/html/status/packetinfo.asp",
        "/html/bbsp/common/packetinfo.asp",
        "/html/waninfo.asp",
        "/html/status/ethinfo.asp",
        "/html/ethinfo.asp",
        "/html/status/wlaninfo.asp",
        "/html/packetinfo.asp",
    )

    /** Keywords that mark a discovered link as worth probing for counters. */
    val discoveryKeywords = listOf(
        "waninfo", "stat", "packet", "traffic", "ethinfo", "wlaninfo",
        "portinfo", "ssidinfo", "homepage", "home_page",
    )

    private val knownCounterConstructors = listOf(
        "waninfostats", "stpacketinfo", "packetinfo", "wanstats",
        "stwanstats", "trafficstats", "sttraffic", "ethstats",
        "wlanstats", "stethinfo", "stwlaninfo", "lanstats", "ststats",
    )

    /**
     * Parses every counter row identifiable on one panel page.
     * Identification order: signature field names first (authoritative),
     * then — only for known counter constructors without a signature —
     * the TR-098 Stats positional order, flagged [TrafficCounter.mappingAssumed].
     * A label/value table with explicit byte labels is the last resort.
     */
    fun parsePage(path: String, html: String): List<TrafficCounter> {
        val page = PanelWrite.parsePage(path, html)
        val counters = mutableListOf<TrafficCounter>()
        for (row in page.rows) {
            counterFromRow(path, row)?.let { counters.add(it) }
        }
        if (counters.isEmpty()) {
            counterFromLabels(path, page.labelValues)?.let { counters.add(it) }
        }
        return counters.distinctBy { it.id }
    }

    private fun counterFromRow(path: String, row: PanelRow): TrafficCounter? {
        val fields = row.fields
        if (fields.isNotEmpty()) {
            val rx = byteField(fields, rx = true) ?: return null
            val tx = byteField(fields, rx = false) ?: return null
            val (scope, id, label) = identify(row, path)
            return TrafficCounter(
                id = id,
                label = label,
                scope = scope,
                rxBytes = rx,
                txBytes = tx,
                rxPackets = packetField(fields, rx = true),
                txPackets = packetField(fields, rx = false),
                sourcePage = path,
                constructor = row.constructor,
            )
        }
        // No signature: only trust position for constructors known to be
        // counter rows, and say the mapping is assumed.
        if (knownCounterConstructors.none {
                row.constructor.contains(it, ignoreCase = true)
            }
        ) {
            return null
        }
        val numbers = row.args.mapNotNull { arg ->
            arg.trim().takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
                ?.toLongOrNull()
        }
        if (numbers.size < 2) return null
        // TR-098 WAN Stats order: BytesSent, BytesReceived,
        // PacketsSent, PacketsReceived (MEDIUM; disclosed in UI).
        val (scope, id, label) = identify(row, path)
        return TrafficCounter(
            id = id,
            label = label,
            scope = scope,
            rxBytes = numbers[1],
            txBytes = numbers[0],
            rxPackets = numbers.getOrNull(3),
            txPackets = numbers.getOrNull(2),
            sourcePage = path,
            constructor = row.constructor,
            mappingAssumed = true,
        )
    }

    private val rxWords = listOf("rx", "receive", "received", "down", "incoming", "inbyte", "bytesin")
    private val txWords = listOf("tx", "transmit", "sent", "send", "up", "outgoing", "outbyte", "bytesout")

    private fun fieldValue(fields: Map<String, String>, rx: Boolean, kind: String): Long? {
        val words = if (rx) rxWords else txWords
        // Prefer an exact-ish name (BytesReceived / RxBytes / …), then any
        // name containing both a direction word and the kind word. The
        // opposite direction must not also match (e.g. "RxTxBytes").
        val opposite = if (rx) txWords else rxWords
        val candidates = fields.entries.filter { (name, _) ->
            val lower = name.lowercase()
            lower.contains(kind) &&
                words.any { lower.contains(it) } &&
                opposite.none { opp ->
                    // "up" hides inside other words; only treat the short
                    // direction words as blockers at a word-ish boundary.
                    if (opp.length <= 2) {
                        lower.startsWith(opp) || lower.endsWith(opp)
                    } else {
                        lower.contains(opp)
                    }
                }
        }
        val best = candidates.minByOrNull { it.key.length } ?: return null
        return parseCounterValue(best.value)
    }

    private fun byteField(fields: Map<String, String>, rx: Boolean): Long? =
        fieldValue(fields, rx, "byte") ?: fieldValue(fields, rx, "octet")

    private fun packetField(fields: Map<String, String>, rx: Boolean): Long? =
        fieldValue(fields, rx, "packet")

    /** Counter values arrive as plain integers, sometimes quoted/grouped. */
    fun parseCounterValue(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().replace(",", "").replace(" ", "")
        cleaned.toLongOrNull()?.takeIf { it >= 0 }?.let { return it }
        // Hex form seen on some firmware ("0x1A2B3C4D").
        if (cleaned.startsWith("0x", ignoreCase = true)) {
            return cleaned.substring(2).toLongOrNull(16)?.takeIf { it >= 0 }
        }
        return null
    }

    /** Scope + stable id + label from the row's domain / name arguments. */
    private fun identify(
        row: PanelRow,
        path: String,
    ): Triple<CounterScope, String, String> {
        val domain = row.domain.orEmpty()
        val nameArg = row.args.firstOrNull { arg ->
            // The Domain arg itself contains "InternetGatewayDevice",
            // which must not be mistaken for an INTERNET connection name.
            !PanelWrite.looksLikeTreePath(arg) &&
                (arg.contains("INTERNET", true) ||
                    arg.contains("_R_VID_", true) ||
                    arg.contains("TR069", true) ||
                    arg.contains("IPTV", true) ||
                    arg.contains("VOICE", true))
        }
        val ssidArg = row.args.firstOrNull {
            Regex("""(?i)^SSID\s*\d+$""").matches(it.trim())
        }?.trim()?.uppercase()?.replace(" ", "")
        val lanArg = row.args.firstOrNull {
            Regex("""(?i)^(LAN|ETH)\s*\d+$""").matches(it.trim())
        }?.trim()?.uppercase()?.replace(" ", "")
        val wlanIndex = Regex("""WLANConfiguration\.(\d+)""", RegexOption.IGNORE_CASE)
            .find(domain)?.groupValues?.get(1)
        val ethIndex = Regex(
            """LANEthernetInterfaceConfig\.(\d+)""", RegexOption.IGNORE_CASE,
        ).find(domain)?.groupValues?.get(1)
        val wanIndex = Regex(
            """WANConnectionDevice\.(\d+)""", RegexOption.IGNORE_CASE,
        ).find(domain)?.groupValues?.get(1)

        return when {
            wlanIndex != null ->
                Triple(CounterScope.SSID, "ssid:$wlanIndex", "SSID$wlanIndex")
            ssidArg != null -> Triple(
                CounterScope.SSID,
                "ssid:${ssidArg.removePrefix("SSID")}",
                ssidArg,
            )
            ethIndex != null ->
                Triple(CounterScope.LAN_PORT, "lan:$ethIndex", "LAN$ethIndex")
            lanArg != null -> Triple(
                CounterScope.LAN_PORT,
                "lan:${lanArg.filter(Char::isDigit)}",
                lanArg,
            )
            nameArg != null -> Triple(
                CounterScope.WAN,
                "wan:${nameArg.trim()}",
                "WAN (${nameArg.trim()})",
            )
            domain.contains("WAN", ignoreCase = true) || wanIndex != null -> Triple(
                CounterScope.WAN,
                "wan:${wanIndex ?: "main"}",
                if (wanIndex != null) "WAN connection $wanIndex" else "WAN",
            )
            path.contains("wlan", ignoreCase = true) -> Triple(
                CounterScope.SSID, "ssid:page:$path", "Wi-Fi (all SSIDs)",
            )
            path.contains("eth", ignoreCase = true) -> Triple(
                CounterScope.LAN_PORT, "lan:page:$path", "LAN (all ports)",
            )
            path.contains("wan", ignoreCase = true) ->
                Triple(CounterScope.WAN, "wan:main", "WAN")
            else -> Triple(
                CounterScope.UNKNOWN,
                "unknown:${row.constructor}:$path",
                "Router total (${row.constructor})",
            )
        }
    }

    /** Last resort: an explicit byte label table (old red-menu style). */
    private fun counterFromLabels(
        path: String,
        labels: Map<String, String>,
    ): TrafficCounter? {
        fun find(vararg parts: String): Long? {
            for (part in parts) {
                labels.entries.firstOrNull { it.key.contains(part) }
                    ?.let { parseCounterValue(it.value) }
                    ?.let { return it }
            }
            return null
        }
        val rx = find(
            "bytes received", "received bytes", "rx bytes", "downstream bytes",
            "total bytes received", "bytes down",
        ) ?: return null
        val tx = find(
            "bytes sent", "sent bytes", "tx bytes", "upstream bytes",
            "total bytes sent", "bytes up",
        ) ?: return null
        val scope = when {
            path.contains("wlan", true) -> CounterScope.SSID
            path.contains("eth", true) -> CounterScope.LAN_PORT
            else -> CounterScope.WAN
        }
        val label = when (scope) {
            CounterScope.SSID -> "Wi-Fi (all SSIDs)"
            CounterScope.LAN_PORT -> "LAN (all ports)"
            else -> "WAN"
        }
        return TrafficCounter(
            id = "${scope.name.lowercase()}:labels:$path",
            label = label,
            scope = scope,
            rxBytes = rx,
            txBytes = tx,
            rxPackets = find("packets received", "received packets", "rx packets"),
            txPackets = find("packets sent", "sent packets", "tx packets"),
            sourcePage = path,
            constructor = "label table",
        )
    }

    // ---- counter diffing: wrap + reset -----------------------------------

    /** 32-bit counters wrap at 4 GiB on this firmware family (HIGH). */
    const val UINT32_RANGE: Long = 4_294_967_296L

    sealed interface CounterDiff {
        /** Plausible forward delta (wrap already unwrapped). */
        data class Delta(val bytes: Long, val wrapped: Boolean = false) : CounterDiff

        /** Counter went backwards in a way wrap cannot explain: router
         * reboot / counter reset. The bytes in between are unknown. */
        data object Reset : CounterDiff
    }

    /**
     * Diffs one counter. A backwards step is treated as a 32-bit wrap
     * only when the previous value was in the upper half of the 32-bit
     * range and the unwrapped delta is itself below half the range —
     * otherwise it is a reset (reboot), and no delta is claimed.
     * Counters already above 2^32 are 64-bit: any backwards step is a
     * reset.
     */
    fun diff(previous: Long, current: Long): CounterDiff {
        if (current >= previous) return CounterDiff.Delta(current - previous)
        if (previous >= UINT32_RANGE) return CounterDiff.Reset
        val wrappedDelta = (UINT32_RANGE - previous) + current
        return if (previous > UINT32_RANGE / 2 && wrappedDelta < UINT32_RANGE / 2) {
            CounterDiff.Delta(wrappedDelta, wrapped = true)
        } else {
            CounterDiff.Reset
        }
    }

    /** Bytes/sec for a delta over [elapsedMillis]; null when unknowable. */
    fun rateBytesPerSecond(diff: CounterDiff, elapsedMillis: Long): Double? {
        if (elapsedMillis <= 0) return null
        val delta = (diff as? CounterDiff.Delta)?.bytes ?: return null
        return delta * 1000.0 / elapsedMillis
    }
}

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
    /** Null when the source exposes packets only (PONPackageInfo):
     * byte speed is then unavailable, never invented. */
    val rxBytes: Long?,
    val txBytes: Long?,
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

/**
 * One fallback-source attempt during counter discovery (v1.9.0):
 * page, HTTP status, body size, constructor NAMES only, how many
 * counters parsed. Logged verbatim (redacted by construction) so a
 * "counterSource=none" report shows exactly which source failed why.
 */
data class CounterAttempt(
    val page: String,
    val httpCode: Int?,
    val bodyBytes: Int,
    val constructors: List<String>,
    val countersParsed: Int,
    val note: String,
) {
    fun detail(chosen: TrafficCounter?): String =
        "page=$page http=${httpCode ?: "none"} bodyBytes=$bodyBytes " +
            "constructors=${constructors.take(10).joinToString(",").ifEmpty { "none" }} " +
            "counters=$countersParsed note=$note " +
            "chosenSource=${chosen?.sourcePage ?: "none"} " +
            "chosenConstructor=${chosen?.constructor ?: "none"} " +
            "chosenBytes=${chosen?.rxBytes != null} " +
            "chosenPackets=${chosen?.rxPackets != null}"
}

data class CounterProbeResult(
    val counters: List<TrafficCounter>,
    val checkedPages: List<CheckedPage>,
    /** Pages to poll: byte-counter pages when any exist, else the
     * packets-only page. Discovery attempts are not re-polled. */
    val counterPages: List<String>,
    val fetchedAtMillis: Long,
    /** Per-source discovery attempts; empty for known-page poll reads. */
    val attempts: List<CounterAttempt> = emptyList(),
    /** True when this was a full fallback-chain discovery probe. */
    val discovery: Boolean = false,
) {
    val hasCounters: Boolean get() = counters.isNotEmpty()

    /**
     * Chosen counter, fallback order (v1.9.0): wlaninfo stPacketInfo,
     * then ethinfo LANStats, then waninfo PONPackageInfo packets.
     * Byte counters always beat packets-only. Within SSIDs the main
     * SSID (index 1) wins; within LAN ports the busiest port wins
     * (LAN1 is often the unused one).
     */
    val primary: TrafficCounter?
        get() {
            fun sourceRank(c: TrafficCounter): Int = when {
                c.sourcePage.contains("wlaninfo", true) -> 0
                c.sourcePage.contains("ethinfo", true) -> 1
                c.sourcePage.contains("waninfo", true) -> 2
                else -> 3
            }
            return counters.sortedWith(
                compareBy<TrafficCounter> { if (it.rxBytes != null) 0 else 1 }
                    .thenBy { sourceRank(it) }
                    .thenBy { if (it.id == "ssid:1") 0 else 1 }
                    .thenByDescending {
                        if (it.scope == CounterScope.LAN_PORT) {
                            (it.rxBytes ?: 0L) + (it.txBytes ?: 0L)
                        } else {
                            0L
                        }
                    },
            ).firstOrNull()
        }
}

object TrafficCounters {

    /**
     * Static candidate status pages (LOW confidence paths, family
     * candidates). Discovered menu links are always probed first; these
     * only fill gaps. Bounded so a probe stays a handful of page loads
     * on the single panel session.
     */
    /**
     * Device-confirmed counter pages only, in fallback order
     * (v1.9.0): wlaninfo stPacketInfo (bytes+packets), ethinfo
     * LANStats (bytes+packets), waninfo PONPackageInfo (packets
     * only). No guessed candidate probing.
     */
    val staticCandidates = listOf(
        "/html/status/wlaninfo.asp",
        "/html/status/ethinfo.asp",
        "/html/status/waninfo.asp",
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
        "ponpackageinfo",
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
        // The constructor definition's `this.X = param` assignments are
        // the authoritative field names; the parameter names alone may
        // be abbreviated/generic on this firmware, in which case
        // signature-only mapping found no byte fields and the counter
        // silently vanished (v1.9.0 root-cause fix).
        val definitions = Parsers.constructorDefinitions(html)
        val counters = mutableListOf<TrafficCounter>()
        for ((index, rawRow) in page.rows.withIndex()) {
            val defFields = definitions.entries
                .firstOrNull { it.key.equals(rawRow.constructor, true) }
                ?.value
            val row = if (defFields == null) {
                rawRow
            } else {
                val merged = LinkedHashMap(rawRow.fields)
                defFields.forEachIndexed { i, name ->
                    if (name.isNotEmpty()) {
                        rawRow.args.getOrNull(i)?.let { merged[name] = it }
                    }
                }
                rawRow.copy(fields = merged)
            }
            counterFromRow(path, row, index)?.let { counters.add(it) }
        }
        if (counters.isEmpty()) {
            counterFromLabels(path, page.labelValues)?.let { counters.add(it) }
        }
        return counters.distinctBy { it.id }
    }

    private fun counterFromRow(
        path: String,
        row: PanelRow,
        rowIndex: Int = 0,
    ): TrafficCounter? {
        val fields = row.fields
        if (fields.isNotEmpty()) {
            val rxBytes = byteField(fields, rx = true)
            val txBytes = byteField(fields, rx = false)
            val rxPackets = packetField(fields, rx = true)
            val txPackets = packetField(fields, rx = false)
            if (rxBytes != null && txBytes != null) {
                val (scope, id, label) = identify(row, path, rowIndex)
                return TrafficCounter(
                    id = id,
                    label = label,
                    scope = scope,
                    rxBytes = rxBytes,
                    txBytes = txBytes,
                    rxPackets = rxPackets,
                    txPackets = txPackets,
                    sourcePage = path,
                    constructor = row.constructor,
                )
            }
            // Packets-only source (waninfo PONPackageInfo): a real
            // counter for packet rate; byte speed stays unavailable.
            if (rxPackets != null && txPackets != null &&
                knownCounterConstructors.any {
                    row.constructor.contains(it, ignoreCase = true)
                }
            ) {
                val (scope, id, label) = identify(row, path, rowIndex)
                return TrafficCounter(
                    id = id,
                    label = label,
                    scope = scope,
                    rxBytes = null,
                    txBytes = null,
                    rxPackets = rxPackets,
                    txPackets = txPackets,
                    sourcePage = path,
                    constructor = row.constructor,
                )
            }
            // Fields exist but name no counters (abbreviated params):
            // fall through to the confirmed positional mapping instead
            // of dropping the row (v1.9.0).
        }
        if (knownCounterConstructors.none {
                row.constructor.contains(it, ignoreCase = true)
            }
        ) {
            return null
        }
        // Confirmed positional orders on the plain HG8245. A leading
        // non-numeric argument is the domain/placeholder
        // (PONPackageInfo(_,PacketsSent,PacketsReceived)); numeric
        // counter values follow it.
        val offset = if (row.args.firstOrNull()
                ?.let { parseCounterValue(it) } == null
        ) {
            1
        } else {
            0
        }
        fun num(i: Int): Long? =
            row.args.getOrNull(offset + i)?.let { parseCounterValue(it) }
        val name = row.constructor.lowercase()
        val (scope, id, label) = identify(row, path, rowIndex)
        return when {
            // stPacketInfo(domain,totalBytesSent,totalPacketsSent,
            //   totalBytesReceived,totalPacketsReceived)
            name.contains("stpacketinfo") -> {
                val txB = num(0) ?: return null
                val rxB = num(2) ?: return null
                TrafficCounter(
                    id, label, scope, rxB, txB,
                    rxPackets = num(3), txPackets = num(1),
                    sourcePage = path, constructor = row.constructor,
                    mappingAssumed = true,
                )
            }
            // LANStats(domain,txPackets,txBytes,rxPackets,rxBytes)
            name.contains("lanstats") -> {
                val txB = num(1) ?: return null
                val rxB = num(3) ?: return null
                TrafficCounter(
                    id, label, scope, rxB, txB,
                    rxPackets = num(2), txPackets = num(0),
                    sourcePage = path, constructor = row.constructor,
                    mappingAssumed = true,
                )
            }
            // PONPackageInfo(_,PacketsSent,PacketsReceived): packets only.
            name.contains("ponpackage") -> {
                val txP = num(0) ?: return null
                val rxP = num(1) ?: return null
                TrafficCounter(
                    id, label, scope, null, null,
                    rxPackets = rxP, txPackets = txP,
                    sourcePage = path, constructor = row.constructor,
                    mappingAssumed = true,
                )
            }
            else -> {
                val numbers = row.args.drop(offset).mapNotNull {
                    parseCounterValue(it)
                }
                if (numbers.size < 2) return null
                // TR-098 WAN Stats order: BytesSent, BytesReceived,
                // PacketsSent, PacketsReceived (MEDIUM; disclosed).
                TrafficCounter(
                    id, label, scope,
                    rxBytes = numbers[1], txBytes = numbers[0],
                    rxPackets = numbers.getOrNull(3),
                    txPackets = numbers.getOrNull(2),
                    sourcePage = path, constructor = row.constructor,
                    mappingAssumed = true,
                )
            }
        }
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
        val cleaned = raw.trim().trim('\'', '"')
            .replace(",", "").replace(" ", "")
        cleaned.toLongOrNull()?.takeIf { it >= 0 }?.let { return it }
        // Integral decimal form ("12345.0") seen on some firmware.
        cleaned.toDoubleOrNull()
            ?.takeIf { it >= 0 && it == kotlin.math.floor(it) }
            ?.let { return it.toLong() }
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
        rowIndex: Int = 0,
    ): Triple<CounterScope, String, String> {
        if (row.constructor.contains("PONPackage", ignoreCase = true)) {
            return Triple(CounterScope.WAN, "wan:pon", "WAN (PON packets)")
        }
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

package app.fiberdeck.router

/**
 * Device-control state read from panel form pages (Batch 2): WLAN MAC
 * filter, IP filter, DHCP static reservations, LAN config.
 *
 * Interpretation is deliberately conservative (PROTOCOL.md §4): MAC/IP
 * filter wire formats are LOW confidence for the plain HG8245, so state
 * is only reported when a page identifies itself (title text, tree paths,
 * constructor fields) and write fields are only used when the page's own
 * JS names them. Anything else stays null / unavailable with a reason.
 */

enum class FilterMode { BLACKLIST, WHITELIST, HYBRID, UNKNOWN }

data class MacFilterEntry(
    val domain: String?,
    val macAddress: String,
    val ssidIndex: String?,
    val fields: Map<String, String>,
)

data class MacFilterState(
    val pagePath: String,
    /** Null when the page does not expose a readable enable flag. */
    val enabled: Boolean?,
    val mode: FilterMode,
    val entries: List<MacFilterEntry>,
    /** Tree path of the filter config object, when identified. */
    val configDomain: String?,
) {
    fun isBlocked(mac: String): Boolean =
        enabled != false && mode != FilterMode.WHITELIST &&
            entries.any { PanelWrite.macEquals(it.macAddress, mac) }

    /**
     * Effective block (v1.7.0 toggle semantics): listed AND filter
     * confirmed on AND blacklist confirmed. Listed-but-off is NOT
     * blocked — the toggle stays OFF with an Activate action.
     */
    fun isEffectivelyBlocked(mac: String): Boolean =
        isListed(mac) && enabled == true && mode == FilterMode.BLACKLIST

    fun isListedButInactive(mac: String): Boolean =
        isListed(mac) && !isEffectivelyBlocked(mac)

    fun entryFor(mac: String): MacFilterEntry? =
        entries.firstOrNull { PanelWrite.macEquals(it.macAddress, mac) }

    /** In the list, regardless of filter on/off or mode. */
    fun isListed(mac: String): Boolean = entryFor(mac) != null
}

data class IpFilterRule(
    val domain: String?,
    val lanStartIp: String?,
    val lanEndIp: String?,
    val protocol: String?,
    val enabled: Boolean?,
    val fields: Map<String, String>,
    val destStartIp: String? = null,
    val destEndIp: String? = null,
) {
    fun coversIp(ip: String): Boolean {
        val value = PanelWrite.ipv4ToLong(ip) ?: return false
        val start = PanelWrite.ipv4ToLong(lanStartIp) ?: return false
        val end = PanelWrite.ipv4ToLong(lanEndIp) ?: start
        return value in minOf(start, end)..maxOf(start, end)
    }

    fun isExactIpRule(ip: String): Boolean =
        PanelWrite.ipv4ToLong(lanStartIp) == PanelWrite.ipv4ToLong(ip) &&
            (lanEndIp == null || PanelWrite.ipv4ToLong(lanEndIp) == PanelWrite.ipv4ToLong(ip))
}

data class IpFilterState(
    val pagePath: String,
    /** True for the outgoing page, false for incoming, null if unclear. */
    val outgoing: Boolean?,
    val enabled: Boolean?,
    val mode: FilterMode,
    val rules: List<IpFilterRule>,
    val configDomain: String?,
) {
    /** Exact-IP rule preferred; otherwise any rule whose range covers [ip]. */
    fun ruleForIp(ip: String): IpFilterRule? =
        rules.firstOrNull { it.isExactIpRule(ip) && it.enabled != false }
            ?: rules.firstOrNull { it.coversIp(ip) && it.enabled != false }

    fun isBlocked(ip: String): Boolean = enabled != false && ruleForIp(ip) != null

    /** Effective block: rule present AND filter confirmed on. */
    fun isEffectivelyBlocked(ip: String): Boolean =
        ruleForIp(ip) != null && enabled == true

    fun isListedButInactive(ip: String): Boolean =
        ruleForIp(ip) != null && !isEffectivelyBlocked(ip)
}

data class DhcpReservation(
    val domain: String?,
    val ipAddress: String,
    val macAddress: String,
    val enabled: Boolean?,
)

data class LanConfig(
    val gatewayIp: String,
    val subnetMask: String?,
    val dhcpMinAddress: String?,
    val dhcpMaxAddress: String?,
) {
    /** Mask used for validation; /24 is the HG-series default when unread. */
    val effectiveSubnetMask: String get() = subnetMask ?: "255.255.255.0"
    val maskAssumed: Boolean get() = subnetMask == null
}

/** Everything the device detail screen needs from the router, one load. */
data class DeviceControlState(
    val macFilter: PageResult<MacFilterState>,
    val ipFilter: PageResult<IpFilterState>,
    val reservations: PageResult<List<DhcpReservation>>,
    val lan: LanConfig,
    /** When this state was read from the router (epoch millis). */
    val checkedAtMillis: Long = 0L,
)

/** Router-confirmed block state for one device (badge / toggle source). */
enum class DeviceBlockState {
    NONE, WIFI_BLOCKED, INTERNET_BLOCKED, BOTH,
    /** Listed/ruled on the router but filter off/mode unreadable. */
    LISTED_UNCONFIRMED,
}

fun deviceBlockState(
    mac: String?,
    ip: String?,
    macFilter: MacFilterState?,
    ipFilter: IpFilterState?,
): DeviceBlockState {
    // Badge says "blocked" only with router-confirmed on+blacklist;
    // listed-but-unconfirmed gets its own honest badge.
    val wifi = mac != null && macFilter?.isListed(mac) == true &&
        macFilter.enabled == true && macFilter.mode == FilterMode.BLACKLIST
    val internet = ip != null && ipFilter?.ruleForIp(ip) != null &&
        ipFilter.enabled == true
    if (wifi && internet) return DeviceBlockState.BOTH
    if (wifi) return DeviceBlockState.WIFI_BLOCKED
    if (internet) return DeviceBlockState.INTERNET_BLOCKED
    val listed = (mac != null && macFilter?.isListed(mac) == true) ||
        (ip != null && ipFilter?.ruleForIp(ip) != null)
    return if (listed) DeviceBlockState.LISTED_UNCONFIRMED else DeviceBlockState.NONE
}

object DeviceControlParse {

    // ---- shared helpers ----------------------------------------------------

    fun parseBool(raw: String?): Boolean? = when (raw?.trim()?.lowercase()) {
        "1", "true", "enable", "enabled", "on", "yes" -> true
        "0", "false", "disable", "disabled", "off", "no" -> false
        else -> null
    }

    fun parseMode(raw: String?): FilterMode = when {
        raw == null -> FilterMode.UNKNOWN
        raw.contains("black", true) -> FilterMode.BLACKLIST
        raw.contains("white", true) -> FilterMode.WHITELIST
        raw.contains("hybrid", true) -> FilterMode.HYBRID
        else -> FilterMode.UNKNOWN
    }

    /**
     * Mode from any readable source: config-row fields, JS variables, or
     * the selected option in a mode <select>. Numeric-only modes stay
     * UNKNOWN — their mapping varies by firmware and guessing wrong on a
     * whitelist could disconnect every device.
     */
    fun modeFromPage(page: PanelPage, configRow: PanelRow?): FilterMode {
        // Rendered select state is the page's own current value.
        val controls = PanelRecipe.parseControls(page.html)
        PanelRecipe.controlFor(controls, "FilterMode", "Policy", "Mode", "Right")
            ?.let { control ->
                parseMode(control.selectedLabel)
                    .takeIf { it != FilterMode.UNKNOWN }?.let { return it }
                control.currentValue?.let { value ->
                    page.selectOptions.entries
                        .firstOrNull { it.value == value }
                        ?.let { parseMode(it.key) }
                        ?.takeIf { it != FilterMode.UNKNOWN }?.let { return it }
                }
            }
        configRow?.fields?.entries
            ?.firstOrNull { it.key.contains("mode", true) || it.key.contains("right", true) }
            ?.let { parseMode(it.value).takeIf { m -> m != FilterMode.UNKNOWN }?.let { m -> return m } }
        Regex("""(?i)(?:filtermode|mode|right)\s*=\s*["']?(blacklist|whitelist|hybrid)""")
            .find(page.html)?.let { return parseMode(it.groupValues[1]) }
        // Selected <option> in a mode select: the label is the mode.
        Regex("""(?is)<option\b[^>]*\bselected\b[^>]*>([^<]+)</option>""")
            .findAll(page.html)
            .forEach { match ->
                parseMode(match.groupValues[1])
                    .takeIf { it != FilterMode.UNKNOWN }?.let { return it }
            }
        // Config-row numeric policy/right + option value->label mapping
        // (stPortFilter ipFilterInPolicy on V1R006).
        configRow?.fields?.entries
            ?.filter { it.key.contains("policy", true) || it.key.contains("right", true) ||
                it.key.contains("mode", true) }
            ?.forEach { (_, value) ->
                page.selectOptions.entries
                    .firstOrNull { it.value == value.trim() }
                    ?.let { parseMode(it.key).takeIf { m -> m != FilterMode.UNKNOWN }
                        ?.let { m -> return m } }
            }
        // Numeric mode variable + option value->label mapping on the page.
        val numericMode = Regex("""(?i)(?:filtermode|mode|policy)\s*=\s*["']?(\d+)""")
            .find(page.html)?.groupValues?.get(1)
        if (numericMode != null) {
            page.selectOptions.entries
                .firstOrNull { it.value == numericMode }
                ?.let { parseMode(it.key).takeIf { m -> m != FilterMode.UNKNOWN }?.let { m -> return m } }
        }
        if (page.text.contains("blacklist", true) &&
            !page.text.contains("whitelist", true)
        ) {
            // Page mentions only blacklist: still not proof of current
            // mode, so stay UNKNOWN unless a value says otherwise.
            return FilterMode.UNKNOWN
        }
        return FilterMode.UNKNOWN
    }

    fun enabledFromPage(
        page: PanelPage,
        configRow: PanelRow?,
        vararg fieldParts: String,
    ): Boolean? {
        configRow?.fields?.entries
            ?.firstOrNull { (name, _) ->
                fieldParts.any { name.contains(it, ignoreCase = true) }
            }
            ?.let { parseBool(it.value)?.let { v -> return v } }
        // Rendered checkbox/select state beats JS defaults.
        val controls = PanelRecipe.parseControls(page.html)
        PanelRecipe.controlFor(controls, *fieldParts)?.let { control ->
            when {
                control.type.equals("checkbox", true) -> return control.checked
                control.options.isNotEmpty() ->
                    parseBool(control.currentValue)?.let { return it }
            }
        }
        for (part in fieldParts) {
            // Last assignment wins: pages declare a default first, then
            // the server value. Generic "Enable" only as a whole name,
            // so unrelated *Enable vars cannot fake the filter state.
            val pattern = if (part.equals("Enable", true)) {
                Regex("""(?i)(?<![\w.])Enable\s*=\s*["']?([01])\b""")
            } else {
                Regex("""(?i)${Regex.escape(part)}\w*\s*=\s*["']?([01])\b""")
            }
            pattern.findAll(page.html).lastOrNull()
                ?.let { return it.groupValues[1] == "1" }
        }
        // Enable checkbox rendered server-side with/without `checked`.
        Regex("""(?is)<input\b[^>]*\btype\s*=\s*["']checkbox["'][^>]*>""")
            .findAll(page.html)
            .forEach { match ->
                val tag = match.value
                val idOrName = Regex("""(?i)\b(?:id|name)\s*=\s*["']([^"']+)["']""")
                    .findAll(tag).map { it.groupValues[1] }.toList()
                if (idOrName.any { name ->
                        fieldParts.any { name.contains(it, ignoreCase = true) } ||
                            name.contains("enable", ignoreCase = true)
                    }
                ) {
                    return tag.contains("checked", ignoreCase = true)
                }
            }
        return null
    }

    /** Config-object row: domain names the feature, args carry no MAC/IP rule. */
    fun configRow(page: PanelPage, vararg domainParts: String): PanelRow? =
        page.rows.firstOrNull { row ->
            val domain = row.domain ?: return@firstOrNull false
            domainParts.any { domain.contains(it, ignoreCase = true) } &&
                row.macField() == null
        } ?: page.actions
            .firstOrNull { action ->
                action.kind == CgiKind.SET && action.xPath != null &&
                    domainParts.any { action.xPath.contains(it, ignoreCase = true) }
            }
            ?.let { action ->
                PanelRow(
                    constructor = "",
                    domain = action.xPath,
                    args = emptyList(),
                    fields = emptyMap(),
                )
            }

    // ---- WLAN MAC filter -----------------------------------------------------

    /**
     * A page counts as the WLAN MAC filter only when it says so (WLAN /
     * Wi-Fi / SSID + MAC filter) or its tree paths name a WLAN MAC
     * filter. A plain LAN MAC filter page is a different feature (blocks
     * internet, not association) and must not be used for Wi-Fi blocking.
     */
    fun isWlanMacFilterPage(page: PanelPage): Boolean {
        val text = page.text
        val mentionsMacFilter = text.contains("MAC Filter", true) ||
            text.contains("MAC Address Filter", true) ||
            page.rows.any { it.domain?.contains("MacFilter", true) == true } ||
            page.actions.any { it.xPath?.contains("MacFilter", true) == true }
        if (!mentionsMacFilter) return false
        // Confirmed V1R006: /html/security/macfilter.asp with
        // stMacFilter(domain,MACAddress) rows is this firmware's MAC
        // filter page (title may be Chinese, no WLAN wording).
        if (page.path.endsWith("macfilter.asp", true) &&
            page.rows.any { it.constructor.contains("stMacFilter", true) }
        ) {
            return true
        }
        val wlanish = text.contains("WLAN", true) || text.contains("Wi-Fi", true) ||
            text.contains("SSID", true) ||
            page.rows.any {
                it.domain?.contains("WLAN", true) == true ||
                    it.fields.keys.any { k -> k.contains("ssid", true) }
            } ||
            page.actions.any { it.xPath?.contains("WLAN", true) == true }
        return wlanish
    }

    fun isLanMacFilterPage(page: PanelPage): Boolean =
        !isWlanMacFilterPage(page) &&
            (page.text.contains("MAC Filter", true) ||
                page.rows.any { it.domain?.contains("MacFilter", true) == true })

    fun parseMacFilter(page: PanelPage): MacFilterState {
        val entries = page.rows.mapNotNull { row ->
            val mac = row.macField()?.second ?: return@mapNotNull null
            // Skip rows that are clearly something else (device lists etc.)
            // when the page mixes constructors: a filter entry row either
            // lives under a filter tree path or has an SSID-ish field.
            val domain = row.domain.orEmpty()
            val filterish = domain.contains("filter", true) ||
                domain.contains("mac", true) ||
                row.fields.keys.any { it.contains("ssid", true) } ||
                row.constructor.contains("mac", true) ||
                row.constructor.contains("filter", true)
            if (!filterish && page.rows.size > 1) return@mapNotNull null
            MacFilterEntry(
                domain = row.domain,
                macAddress = mac,
                ssidIndex = row.field("ssid"),
                fields = row.fields,
            )
        }.distinctBy { PanelWrite.normalizeMac(it.macAddress) to it.ssidIndex }
        val config = configRow(page, "MacFilter", "MACFilter", "WlanMac", "WLANMac")
        return MacFilterState(
            pagePath = page.path,
            enabled = enabledFromPage(page, config, "MacFilterEnable", "FilterEnable", "Enable"),
            mode = modeFromPage(page, config),
            entries = entries,
            configDomain = config?.domain,
        )
    }

    // ---- IP filter -----------------------------------------------------------

    fun isIpFilterPage(page: PanelPage): Boolean {
        val text = page.text
        return text.contains("IP Filter", true) ||
            page.rows.any {
                it.domain?.contains("IpFilter", true) == true ||
                    it.domain?.contains("IPFilter", true) == true
            } ||
            page.actions.any { it.xPath?.contains("IpFilter", true) == true } ||
            page.writeFieldHints.keys.any {
                it.contains("IpFilterInRight", true) || it.contains("IpFilterOutRight", true)
            } ||
            page.html.contains("IpFilterInRight") || page.html.contains("IpFilterOutRight")
    }

    fun parseIpFilter(page: PanelPage): IpFilterState {
        val outgoing = when {
            page.path.contains("outgoing", true) ||
                page.html.contains("IpFilterOutRight") -> true
            page.path.contains("incoming", true) ||
                page.html.contains("IpFilterInRight") -> false
            page.text.contains("outgoing", true) -> true
            page.text.contains("incoming", true) -> false
            else -> null
        }
        val rules = page.rows.mapNotNull { row ->
            // Config row (stPortFilter) and device rows (USERDevice) are
            // not rules, even though the page mixes them in.
            if (row.constructor.contains("PortFilter", true) ||
                row.constructor.contains("USERDevice", true) ||
                row.fields.keys.any { it.equals("HostName", true) }
            ) {
                return@mapNotNull null
            }
            val ips = row.args.mapNotNull { Parsers.findIpv4(it) }
            if (ips.isEmpty()) return@mapNotNull null
            val domain = row.domain.orEmpty()
            val filterish = domain.contains("filter", true) ||
                row.constructor.contains("filter", true) ||
                row.fields.keys.any {
                    it.contains("SourceIP", true) || it.contains("LanStart", true) ||
                        it.contains("protocol", true)
                }
            if (!filterish) return@mapNotNull null
            // V1R006 stFilterIn(Domain,Protocol,SourceIPStart,
            // SourcePortStart,DestIPStart,DestPortStart,SourceIPEnd,
            // SourcePortEnd,DestIPEnd,DestPortEnd): source = LAN device.
            val lanStart = row.field("SourceIPStart", "LanStart", "LANStart", "StartIp", "LanIp")
                ?.let { Parsers.findIpv4(it) }
                ?: ips.getOrNull(0)
            val lanEnd = row.field("SourceIPEnd", "LanEnd", "LANEnd", "EndIp")
                ?.let { Parsers.findIpv4(it) }
                ?: lanStart
            IpFilterRule(
                domain = row.domain,
                lanStartIp = lanStart,
                lanEndIp = lanEnd,
                protocol = row.field("Protocol"),
                enabled = parseBool(row.field("Enable")),
                fields = row.fields,
                destStartIp = row.field("DestIPStart", "WanStart", "DestIp")
                    ?.let { Parsers.findIpv4(it) },
                destEndIp = row.field("DestIPEnd", "WanEnd")
                    ?.let { Parsers.findIpv4(it) },
            )
        }
        val config = configRow(page, "X_HW_Security", "IpFilter", "IPFilter")
        val toggleField = if (outgoing == true) "IpFilterOutRight" else "IpFilterInRight"
        return IpFilterState(
            pagePath = page.path,
            outgoing = outgoing,
            enabled = enabledFromPage(page, config, toggleField, "IpFilterEnable", "FilterEnable"),
            mode = modeFromPage(page, config),
            rules = rules,
            configDomain = config?.domain,
        )
    }


    /**
     * Complete IP-filter rule fields for exactly [targetIp], built from
     * the page's own signature/hints (V1R006 stFilterIn: Protocol,
     * SourceIPStart/End, SourcePortStart/End, DestIPStart/End,
     * DestPortStart/End). Sending only the source IP (pre-v1.6.0) left
     * dest/port fields unset and the router dropped or neutered the
     * rule. Existing rules are cloned as templates where present;
     * otherwise dest/ports default to "any". Null when the page does
     * not name a source-IP field — never guess.
     */
    fun buildIpRuleFields(
        page: PanelPage,
        state: IpFilterState,
        targetIp: String,
    ): List<Pair<String, String>>? {
        val signatureFields = page.signatures.values
            .firstOrNull { fields -> fields.any { it.contains("SourceIPStart", true) || it.contains("LanStart", true) } }
            ?: page.rows.filter { it.constructor.contains("FilterIn", true) }
                .flatMap { it.fields.keys }.distinct()
                .takeIf { it.isNotEmpty() }
            ?: return null
        val sample = state.rules.firstOrNull()
        fun sampleValue(field: String): String? =
            sample?.fields?.entries
                ?.firstOrNull { it.key.equals(field, true) }?.value
                ?.takeIf { it.isNotBlank() }
        val allProtocol = page.selectOptions.entries
            .firstOrNull { it.key == "all" }?.value
            ?: sample?.protocol?.takeIf { it.isNotBlank() } ?: "ALL"
        val fields = mutableListOf<Pair<String, String>>()
        var sawSource = false
        for (field in signatureFields) {
            if (field.equals("domain", true)) continue
            val value = when {
                field.contains("SourceIPStart", true) ||
                    field.contains("LanStart", true) -> {
                    sawSource = true; targetIp
                }
                field.contains("SourceIPEnd", true) ||
                    field.contains("LanEnd", true) -> targetIp
                field.contains("DestIPStart", true) || field.contains("WanStart", true) ->
                    sampleValue(field) ?: "0.0.0.0"
                field.contains("DestIPEnd", true) || field.contains("WanEnd", true) ->
                    sampleValue(field) ?: "255.255.255.255"
                field.contains("PortStart", true) -> sampleValue(field) ?: "0"
                field.contains("PortEnd", true) -> sampleValue(field) ?: "65535"
                field.contains("Protocol", true) -> allProtocol
                field.contains("Enable", true) -> "1"
                field.contains("Action", true) || field.contains("Mode", true) ->
                    page.selectOptions["blacklist"] ?: sampleValue(field)
                else -> sampleValue(field)
            }
            if (value != null) fields.add(field to value)
        }
        // Hint-only fields the signature missed (enable/action).
        for ((key, _) in page.writeFieldHints) {
            val field = key.substringAfter('.')
            if (fields.any { it.first.equals(field, true) }) continue
            when {
                field.contains("Enable", true) -> fields.add(field to "1")
                field.contains("SourceIPStart", true) -> {
                    sawSource = true; fields.add(field to targetIp)
                }
                field.contains("SourceIPEnd", true) -> fields.add(field to targetIp)
            }
        }
        return if (sawSource) fields else null
    }

    // ---- DHCP static reservations ----------------------------------------------

    fun isDhcpStaticPage(page: PanelPage): Boolean =
        page.rows.any { it.domain?.contains("DHCPStaticAddress", true) == true } ||
            page.actions.any { it.xPath?.contains("DHCPStaticAddress", true) == true } ||
            (page.text.contains("DHCP Static", true) &&
                page.rows.any { it.macField() != null }) ||
            page.signatures.values.any { fields ->
                fields.any { it.equals("Yiaddr", true) } &&
                    fields.any { it.equals("Chaddr", true) }
            }

    fun parseReservations(page: PanelPage): List<DhcpReservation> =
        page.rows.mapNotNull { row ->
            val mac = row.field("Chaddr")?.let { Parsers.findMac(it) }
                ?: row.macField()?.second
                ?: return@mapNotNull null
            val ip = row.field("Yiaddr")?.let { Parsers.findIpv4(it) }
                ?: row.args.firstNotNullOfOrNull { Parsers.findIpv4(it) }
                ?: return@mapNotNull null
            val domain = row.domain.orEmpty()
            val reservationish = domain.contains("DHCPStaticAddress", true) ||
                row.fields.keys.any { it.equals("Yiaddr", true) || it.equals("Chaddr", true) } ||
                row.constructor.contains("static", true) ||
                row.constructor.contains("dhcp", true)
            if (!reservationish) return@mapNotNull null
            DhcpReservation(
                domain = row.domain,
                ipAddress = ip,
                macAddress = mac,
                enabled = parseBool(row.field("Enable")),
            )
        }.distinctBy { PanelWrite.normalizeMac(it.macAddress) to it.ipAddress }

    // ---- LAN config --------------------------------------------------------------

    fun parseLanConfig(page: PanelPage, gatewayIp: String): LanConfig? {
        var mask: String? = null
        var min: String? = null
        var max: String? = null
        for (row in page.rows) {
            mask = mask ?: row.field("SubnetMask")?.let { Parsers.findIpv4(it) }
            min = min ?: row.field("MinAddress")?.let { Parsers.findIpv4(it) }
            max = max ?: row.field("MaxAddress")?.let { Parsers.findIpv4(it) }
        }
        val labels = page.labelValues
        fun label(vararg parts: String): String? {
            for (part in parts) {
                labels.entries.firstOrNull { it.key.contains(part) }
                    ?.let { Parsers.findIpv4(it.value)?.let { ip -> return ip } }
            }
            return null
        }
        mask = mask ?: label("subnet mask")
        min = min ?: label("start ip", "min address", "dhcp start")
        max = max ?: label("end ip", "max address", "dhcp end")
        if (mask == null && min == null && max == null) return null
        return LanConfig(gatewayIp, mask, min, max)
    }

    /** Conflict check for a proposed reservation against existing ones. */
    fun reservationConflict(
        existing: List<DhcpReservation>,
        mac: String,
        ip: String,
        ignoreDomain: String? = null,
    ): String? {
        for (reservation in existing) {
            if (ignoreDomain != null && reservation.domain == ignoreDomain) continue
            if (PanelWrite.macEquals(reservation.macAddress, mac) &&
                reservation.ipAddress != ip
            ) {
                return "This device already has a fixed IP (${reservation.ipAddress}). " +
                    "Edit or delete that reservation first."
            }
            if (reservation.ipAddress == ip &&
                !PanelWrite.macEquals(reservation.macAddress, mac)
            ) {
                return "$ip is already reserved for ${reservation.macAddress}. " +
                    "Pick a different address or delete that reservation first."
            }
        }
        return null
    }
}

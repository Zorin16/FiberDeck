package app.fiberdeck.router

import kotlin.math.abs
import kotlin.math.max

/**
 * Wi-Fi / router-action state read from panel form pages (Batch 3):
 * WLAN basic + advanced, guest SSID, parental/URL-filter/schedule
 * detection, modify-login-password form, reboot page.
 *
 * Same conservative contract as Batch 2 (PROTOCOL.md §4): the WLAN tree
 * (`InternetGatewayDevice.LANDevice.1.WLANConfiguration.<n>`, password at
 * `PreSharedKey.1.KeyPassphrase`) is HIGH confidence, but exact page
 * paths and field spellings on the plain HG8245 are not, so pages must
 * identify themselves and write fields are harvested from each page's
 * own JS (constructor signatures, `addParameter('x.…')` hints, select
 * options). Anything unidentifiable stays null / unavailable — no
 * guessed write is ever built.
 *
 * The panel page exposes the Wi-Fi PreSharedKey in its source. It is
 * held in memory only (for the explicit reveal / QR actions), never
 * logged, never persisted, and redacted from every toString.
 *
 * Everything here is pure (no Android, no network) and unit-tested.
 */

// ---- models ------------------------------------------------------------------

data class SsidConfig(
    /** 1 = main SSID, 2 = guest/second SSID, 3-4 = additional. */
    val index: Int,
    /** Instance tree path from the page row; null = read-only display. */
    val domain: String?,
    val enabled: Boolean?,
    val name: String?,
    val broadcast: Boolean?,
    val beaconType: String?,
    val authMode: String?,
    val encryption: String?,
    /** In-memory only. Never log or persist. */
    val password: String?,
    /** `…WLANConfiguration.<n>.PreSharedKey.1` when the page exposes it. */
    val passwordDomain: String?,
    val channel: Int?,
    val autoChannel: Boolean?,
    /** Raw row fields, kept for write-field identification. No password. */
    val fields: Map<String, String>,
) {
    val isGuest: Boolean get() = index == 2
    val label: String
        get() = when (index) {
            1 -> "Main Wi-Fi"
            2 -> "Guest / second Wi-Fi"
            else -> "Wi-Fi network $index"
        }

    // Redact the password: state objects end up in debug output easily.
    override fun toString(): String =
        "SsidConfig(index=$index, domain=$domain, enabled=$enabled, " +
            "name=$name, broadcast=$broadcast, beaconType=$beaconType, " +
            "authMode=$authMode, encryption=$encryption, " +
            "password=${if (password == null) "null" else "<redacted>"}, " +
            "passwordDomain=$passwordDomain, channel=$channel, " +
            "autoChannel=$autoChannel)"
}

data class WlanState(
    val basicPagePath: String?,
    val advancedPagePath: String?,
    val radioEnabled: Boolean?,
    val ssids: List<SsidConfig>,
    /** Radio-wide channel settings (from advanced page or SSID 1 row). */
    val channel: Int?,
    val autoChannel: Boolean?,
    val txPower: String?,
    val mode: String?,
    val width: String?,
    /** Select options (label -> wire value) when the page exposes them. */
    val txPowerOptions: Map<String, String> = emptyMap(),
    val modeOptions: Map<String, String> = emptyMap(),
    val widthOptions: Map<String, String> = emptyMap(),
) {
    val mainSsid: SsidConfig? get() = ssids.firstOrNull { it.index == 1 }
    val guestSsid: SsidConfig? get() = ssids.firstOrNull { it.index == 2 }
}

/** One user-requested SSID edit; null = leave unchanged. */
data class SsidChanges(
    val name: String? = null,
    val password: String? = null,
    val enabled: Boolean? = null,
    val broadcast: Boolean? = null,
) {
    val isEmpty: Boolean
        get() = name == null && password == null && enabled == null && broadcast == null

    /** True when applying will drop every Wi-Fi client (incl. this phone). */
    val disconnectsClients: Boolean get() = name != null || password != null

    override fun toString(): String =
        "SsidChanges(name=$name, password=${if (password == null) "null" else "<redacted>"}, " +
            "enabled=$enabled, broadcast=$broadcast)"
}

/** A fully identified write, ready for the Batch 2 engine. */
data class WritePlan(
    val pagePath: String,
    val kind: CgiKind,
    val xPath: String,
    val fields: List<Pair<String, String>>,
    val yPath: String? = null,
    val yFields: List<Pair<String, String>> = emptyList(),
) {
    override fun toString(): String =
        "WritePlan(page=$pagePath, kind=$kind, x=$xPath, " +
            "fields=${fields.map { it.first }}, y=$yPath, " +
            "yFields=${yFields.map { it.first }})"
}

sealed interface PlanResult {
    data class Ok(val plan: WritePlan) : PlanResult
    data class Unavailable(val reason: String) : PlanResult
}

enum class ParentalKind { PARENTAL_CONTROL, URL_FILTER, WIFI_SCHEDULE }

data class ParentalTemplate(
    val domain: String?,
    val name: String?,
    val enabled: Boolean?,
    val fields: Map<String, String>,
)

data class ParentalState(
    val pagePath: String,
    val kind: ParentalKind,
    val templates: List<ParentalTemplate>,
    /** MACs bound to a template/rule, when the page lists them. */
    val boundMacs: List<String>,
)

enum class PasswordEncoding { PLAIN, BASE64 }

data class LoginPasswordForm(
    val pagePath: String,
    val xPath: String,
    val oldField: String,
    val newField: String,
    val confirmField: String?,
    val encoding: PasswordEncoding,
    /** Literal extra `x.` fields the page JS sends (e.g. account index). */
    val extraFields: List<Pair<String, String>>,
)

object WifiControl {

    const val RESET_BOARD_PATH =
        "InternetGatewayDevice.X_HW_DEBUG.SMP.DM.ResetBoard"
    private const val LAN_DEVICE_PATH = "InternetGatewayDevice.LANDevice.1"

    // ---- small field helpers -------------------------------------------------

    /** Exact name match first (in priority order), then substring match. */
    fun fieldName(fields: Collection<String>, vararg names: String): String? {
        for (name in names) {
            fields.firstOrNull { it.equals(name, ignoreCase = true) }?.let { return it }
        }
        for (name in names) {
            fields.firstOrNull { it.contains(name, ignoreCase = true) }?.let { return it }
        }
        return null
    }

    private fun rowValue(row: PanelRow, vararg names: String): String? =
        fieldName(row.fields.keys, *names)?.let { row.fields[it] }

    private fun hintField(page: PanelPage, prefix: Char, vararg parts: String): String? {
        for (part in parts) {
            for (key in page.writeFieldHints.keys) {
                if (!key.startsWith("$prefix.")) continue
                val field = key.substringAfter('.')
                if (field.equals(part, ignoreCase = true)) return field
            }
        }
        for (part in parts) {
            for (key in page.writeFieldHints.keys) {
                if (!key.startsWith("$prefix.")) continue
                val field = key.substringAfter('.')
                if (field.contains(part, ignoreCase = true)) return field
            }
        }
        return null
    }

    private val ssidDomainRegex =
        Regex("""(?i)WLANConfiguration\.(\d+)$""")
    private val passwordDomainRegex =
        Regex("""(?i)WLANConfiguration\.(\d+)\.PreSharedKey\.(\d+)$""")

    fun ssidIndexOfDomain(domain: String?): Int? =
        domain?.trim()?.trimEnd('.')?.let {
            ssidDomainRegex.find(it)?.groupValues?.get(1)?.toIntOrNull()
        }

    // ---- page identification ---------------------------------------------------

    private fun hasWlanTree(page: PanelPage): Boolean =
        page.rows.any { it.domain?.contains("WLANConfiguration", true) == true } ||
            page.actions.any { it.xPath?.contains("WLANConfiguration", true) == true } ||
            page.actions.any { it.yPath?.contains("WLANConfiguration", true) == true }

    private fun isMacFilterPage(page: PanelPage): Boolean =
        DeviceControlParse.isWlanMacFilterPage(page) ||
            DeviceControlParse.isLanMacFilterPage(page)

    /**
     * WLAN Basic page: carries SSID rows / PreSharedKey hints, or says
     * "WLAN Basic" with SSID controls. The MAC filter and associated-
     * device status pages are explicitly not this page.
     */
    fun isWlanBasicPage(page: PanelPage): Boolean {
        if (isMacFilterPage(page)) return false
        // The confirmed status page carries WLANConfiguration rows
        // (stWlan/stPacketInfo) but no config controls; identifying
        // it as WLAN Basic blocked the read-only status fallback
        // and could be cached as the basic page (v1.9.0).
        if (page.path.contains("wlaninfo", ignoreCase = true)) return false
        if (page.rows.any {
                it.constructor.contains("stPacketInfo", true) ||
                    it.constructor.contains("stAssociatedDevice", true)
            } && page.writeFieldHints.keys.none {
                it.contains("KeyPassphrase", true) ||
                    it.contains("BeaconType", true)
            }
        ) {
            return false
        }
        val hints = page.writeFieldHints.keys
        val strong = hasWlanTree(page) ||
            hints.any { it.contains("KeyPassphrase", true) } ||
            hints.any { it.contains("BeaconType", true) } ||
            page.rows.any {
                it.constructor.contains("PreSharedKey", true) ||
                    it.fields.keys.any { k -> k.equals("KeyPassphrase", true) }
            }
        if (strong) return true
        val text = page.text
        return (text.contains("WLAN Basic", true) ||
            text.contains("WLAN Configuration", true) ||
            text.contains("Wi-Fi Settings", true)) &&
            text.contains("SSID", true) &&
            !text.contains("Associated Device", true)
    }

    /**
     * WLAN Advanced page: channel / TX power / mode / width controls.
     * A combined basic+advanced page may satisfy both identifications.
     */
    fun isWlanAdvancedPage(page: PanelPage): Boolean {
        if (isMacFilterPage(page)) return false
        val hints = page.writeFieldHints.keys
        val advancedHints = hints.any {
            it.contains("TxPower", true) || it.contains("ChannelBandwidth", true) ||
                it.contains("AutoChannel", true)
        } || page.rows.any { row ->
            row.fields.keys.any {
                it.contains("TxPower", true) || it.contains("ChannelBandwidth", true)
            }
        }
        val text = page.text
        val advancedText = text.contains("WLAN Advanced", true) ||
            (text.contains("Advanced Configuration", true) &&
                (text.contains("WLAN", true) || text.contains("Wi-Fi", true)))
        return advancedHints && (hasWlanTree(page) || text.contains("WLAN", true) ||
            text.contains("Channel", true)) ||
            advancedText && text.contains("Channel", true)
    }

    fun isParentalPage(page: PanelPage): ParentalKind? {
        val text = page.text
        val tree = page.rows.mapNotNull { it.domain } +
            page.actions.mapNotNull { it.xPath }
        return when {
            text.contains("Parental Control", true) ||
                tree.any { it.contains("Parental", true) } ->
                ParentalKind.PARENTAL_CONTROL
            text.contains("URL Filter", true) ||
                tree.any { it.contains("UrlFilter", true) } ->
                ParentalKind.URL_FILTER
            (text.contains("Wi-Fi Schedule", true) ||
                text.contains("WLAN Schedule", true) ||
                text.contains("Scheduled Wi-Fi", true) ||
                text.contains("WiFi Schedule", true)) ||
                tree.any { it.contains("WlanSchedule", true) } ->
                ParentalKind.WIFI_SCHEDULE
            else -> null
        }
    }

    /** System-tools / reboot page: mentions reboot and can carry a token. */
    fun isSystemToolsPage(page: PanelPage): Boolean {
        val text = page.text
        val mentionsReboot = text.contains("Reboot", true) ||
            text.contains("Restart", true) ||
            page.html.contains("ResetBoard", true)
        if (!mentionsReboot) return false
        // A status page that merely mentions reboot in help text is not
        // enough: require the ResetBoard action, a form token, or a
        // system/management-flavoured path.
        return page.html.contains("ResetBoard", true) ||
            page.token != null ||
            page.path.contains("reset", true) ||
            page.path.contains("reboot", true) ||
            page.path.contains("management", true) ||
            page.path.contains("system", true)
    }

    fun isLoginPasswordPage(page: PanelPage): Boolean {
        val text = page.text
        val mentions = text.contains("Modify Login Password", true) ||
            text.contains("Change Login Password", true) ||
            text.contains("Change Password", true) ||
            text.contains("Modify Password", true)
        if (!mentions) return false
        // Must actually carry password inputs or password write hints;
        // a menu page mentioning the feature is not the form.
        return parseInputs(page.html).any { it.type.equals("password", true) } ||
            page.writeFieldHints.keys.any { it.contains("password", true) }
    }

    // ---- HTML form parsing -------------------------------------------------------

    data class PanelInput(
        val id: String?,
        val name: String?,
        val type: String,
        val value: String?,
        val checked: Boolean,
    )

    fun parseInputs(html: String): List<PanelInput> =
        Regex("""(?is)<input\b[^>]*>""").findAll(html).map { match ->
            val tag = match.value
            fun attr(name: String): String? =
                Regex("""(?i)\b$name\s*=\s*["']([^"']*)["']""")
                    .find(tag)?.groupValues?.get(1)
            PanelInput(
                id = attr("id"),
                name = attr("name"),
                type = attr("type") ?: "text",
                value = attr("value"),
                checked = tag.contains("checked", ignoreCase = true),
            )
        }.toList()

    data class PanelSelect(
        val id: String?,
        val name: String?,
        /** Option label -> wire value, in page order. */
        val options: Map<String, String>,
        val selectedValue: String?,
    )

    fun parseSelects(html: String): List<PanelSelect> =
        Regex("""(?is)<select\b([^>]*)>(.*?)</select>""").findAll(html).map { match ->
            val attrs = match.groupValues[1]
            fun attr(name: String): String? =
                Regex("""(?i)\b$name\s*=\s*["']([^"']*)["']""")
                    .find(attrs)?.groupValues?.get(1)
            val options = LinkedHashMap<String, String>()
            var selected: String? = null
            Regex("""(?is)<option\b([^>]*)>([^<]*)</option>""")
                .findAll(match.groupValues[2])
                .forEach { option ->
                    val optionAttrs = option.groupValues[1]
                    val value = Regex("""(?i)\bvalue\s*=\s*["']([^"']*)["']""")
                        .find(optionAttrs)?.groupValues?.get(1)
                        ?: option.groupValues[2].trim()
                    val label = Parsers.stripTags(option.groupValues[2])
                    if (label.isNotEmpty()) options.putIfAbsent(label, value)
                    if (optionAttrs.contains("selected", ignoreCase = true)) {
                        selected = value
                    }
                }
            PanelSelect(attr("id"), attr("name"), options, selected)
        }.toList()

    private fun selectFor(
        page: PanelPage,
        vararg idParts: String,
    ): PanelSelect? = parseSelects(page.html).firstOrNull { select ->
        val key = listOfNotNull(select.id, select.name).joinToString(" ")
        idParts.any { key.contains(it, ignoreCase = true) }
    }

    // ---- WLAN state parsing -------------------------------------------------------

    private fun parseSsidRow(row: PanelRow, index: Int): SsidConfig {
        val name = rowValue(row, "SSID", "SSIDName", "SsidName")
            ?.takeIf { it.isNotBlank() && it != "--" }
        return SsidConfig(
            index = index,
            domain = row.domain,
            enabled = DeviceControlParse.parseBool(
                rowValue(row, "Enable", "SSIDEnable", "WlanEnable"),
            ),
            name = name,
            broadcast = DeviceControlParse.parseBool(
                rowValue(
                    row, "SSIDAdvertisementEnabled", "AdvertisementEnabled",
                    "Broadcast", "SSIDBroadcast",
                ),
            ),
            beaconType = rowValue(row, "BeaconType"),
            authMode = rowValue(
                row, "IEEE11iAuthenticationMode", "WPAAuthenticationMode",
                "AuthenticationMode", "AuthMode",
                // Confirmed stWlan short names (wlaninfo.asp).
                "IEEE11iAuth", "WPAAuth", "BasicAuth", "WPAand11iAuth",
            ),
            encryption = rowValue(
                row, "IEEE11iEncryptionModes", "WPAEncryptionModes",
                "EncryptionModes", "EncryptionMode", "Encryption",
                "IEEE11iEncrypt", "WPAEncrypt", "BasicEncrypt",
                "WPAand11iEncrypt",
            ),
            password = null,
            passwordDomain = null,
            channel = rowValue(row, "Channel")?.toIntOrNull(),
            autoChannel = DeviceControlParse.parseBool(
                rowValue(row, "AutoChannelEnable", "AutoChannel"),
            ),
            fields = row.fields,
        )
    }

    /** SSID rows + password rows from one page, keyed by SSID index. */
    private fun ssidsFromPage(page: PanelPage): Map<Int, SsidConfig> {
        val result = LinkedHashMap<Int, SsidConfig>()
        for (row in page.rows) {
            val index = ssidIndexOfDomain(row.domain) ?: continue
            // A WLANConfiguration row without any SSID-ish field is some
            // other object; only keep rows that look like SSID config.
            val ssidish = row.fields.keys.any {
                it.contains("ssid", true) || it.equals("Enable", true) ||
                    it.contains("BeaconType", true) || it.contains("Channel", true)
            } || row.fields.isEmpty()
            if (!ssidish) continue
            result.putIfAbsent(index, parseSsidRow(row, index))
        }
        // Password rows: …WLANConfiguration.<n>.PreSharedKey.1
        for (row in page.rows) {
            val match = row.domain?.let { passwordDomainRegex.find(it.trim().trimEnd('.')) }
                ?: continue
            val index = match.groupValues[1].toIntOrNull() ?: continue
            val password = rowValue(row, "KeyPassphrase", "PreSharedKey", "Passphrase")
                ?.takeIf { it.isNotEmpty() }
            val existing = result[index]
            if (existing != null) {
                result[index] = existing.copy(
                    password = password ?: existing.password,
                    passwordDomain = row.domain,
                )
            } else {
                // Password known but SSID row missing: still surface the
                // instance so the UI can say what is and is not readable.
                result[index] = SsidConfig(
                    index = index, domain = null, enabled = null, name = null,
                    broadcast = null, beaconType = null, authMode = null,
                    encryption = null, password = password,
                    passwordDomain = row.domain, channel = null,
                    autoChannel = null, fields = emptyMap(),
                )
            }
        }
        return result
    }

    private fun radioEnabledFromPage(page: PanelPage): Boolean? {
        for (row in page.rows) {
            val value = rowValue(
                row, "X_HW_WlanEnable", "WlanEnable", "WLANEnable", "RadioEnable",
            )
            DeviceControlParse.parseBool(value)?.let { return it }
        }
        for (part in listOf("X_HW_WlanEnable", "WlanEnable", "WLANEnable")) {
            Regex("""(?i)${Regex.escape(part)}\s*=\s*["']?([01])\b""")
                .find(page.html)?.let { return it.groupValues[1] == "1" }
        }
        parseInputs(page.html).firstOrNull { input ->
            val key = listOfNotNull(input.id, input.name).joinToString(" ")
            input.type.equals("checkbox", true) &&
                (key.contains("wlanenable", true) || key.contains("radio", true) ||
                    key.equals("EnableWLAN", true) || key.contains("enablewlan", true))
        }?.let { return it.checked }
        return null
    }

    /**
     * Merges basic + advanced pages into one state. Either page may be
     * null (feature-detected absent); SSIDs come from basic first, radio
     * channel settings from advanced first.
     */
    fun parseWlanState(basic: PanelPage?, advanced: PanelPage?): WlanState {
        val merged = LinkedHashMap<Int, SsidConfig>()
        // Advanced first so basic values win, but advanced-only fields
        // (channel etc.) survive the merge below.
        advanced?.let { merged.putAll(ssidsFromPage(it)) }
        basic?.let { page ->
            for ((index, ssid) in ssidsFromPage(page)) {
                val other = merged[index]
                merged[index] = if (other == null) {
                    ssid
                } else {
                    ssid.copy(
                        channel = ssid.channel ?: other.channel,
                        autoChannel = ssid.autoChannel ?: other.autoChannel,
                        password = ssid.password ?: other.password,
                        passwordDomain = ssid.passwordDomain ?: other.passwordDomain,
                        fields = other.fields + ssid.fields,
                    )
                }
            }
        }
        val ssids = merged.values.sortedBy { it.index }
        val main = ssids.firstOrNull { it.index == 1 }

        fun advancedValue(vararg names: String): String? {
            for (page in listOfNotNull(advanced, basic)) {
                for (row in page.rows) {
                    if (ssidIndexOfDomain(row.domain) == 1 ||
                        row.domain?.contains("LANDevice", true) == true
                    ) {
                        rowValue(row, *names)?.takeIf { it.isNotBlank() }
                            ?.let { return it }
                    }
                }
            }
            return null
        }

        val txSelect = advanced?.let { selectFor(it, "txpower", "power") }
            ?: basic?.let { selectFor(it, "txpower", "power") }
        val modeSelect = advanced?.let { selectFor(it, "standard", "mode", "phy") }
            ?: basic?.let { selectFor(it, "standard", "mode", "phy") }
        val widthSelect = advanced?.let { selectFor(it, "bandwidth", "width") }
            ?: basic?.let { selectFor(it, "bandwidth", "width") }

        return WlanState(
            basicPagePath = basic?.path,
            advancedPagePath = advanced?.path,
            radioEnabled = basic?.let { radioEnabledFromPage(it) }
                ?: advanced?.let { radioEnabledFromPage(it) },
            ssids = ssids,
            channel = main?.channel
                ?: advancedValue("Channel")?.toIntOrNull(),
            autoChannel = main?.autoChannel
                ?: DeviceControlParse.parseBool(
                    advancedValue("AutoChannelEnable", "AutoChannel"),
                ),
            txPower = advancedValue("X_HW_TxPower", "TxPower", "TransmitPower")
                ?: txSelect?.selectedValue,
            mode = advancedValue("X_HW_Standard", "Standard", "WlanMode", "PhyMode")
                ?: modeSelect?.selectedValue,
            width = advancedValue("ChannelBandwidth", "Bandwidth")
                ?: widthSelect?.selectedValue,
            txPowerOptions = txSelect?.options.orEmpty(),
            modeOptions = modeSelect?.options.orEmpty(),
            widthOptions = widthSelect?.options.orEmpty(),
        )
    }

    /**
     * Read-only WLAN state from the status page (confirmed V1R006:
     * /html/status/wlaninfo.asp, stWlan(domain,enable,name,ssid,
     * BeaconType,BasicEncrypt,BasicAuth,WPAEncrypt,WPAAuth,
     * IEEE11iEncrypt,IEEE11iAuth,WPAand11iEncrypt,WPAand11iAuth,
     * Channel)). SSIDs carry no domain, so the UI shows them
     * read-only; edits still require the menu-discovered config
     * page. Password is not on this page — QR stays honest about it.
     */
    fun parseWlanStatus(path: String, html: String): WlanState? {
        val page = PanelWrite.parsePage(path, html)
        val ssids = page.rows
            .filter { it.constructor.contains("stWlan", true) }
            .mapIndexedNotNull { order, row ->
                val index = ssidIndexOfDomain(row.domain) ?: (order + 1)
                val name = rowValue(row, "ssid", "SSID", "SSIDName")
                    ?.takeIf { it.isNotBlank() && it != "--" }
                val enabled = DeviceControlParse.parseBool(
                    rowValue(row, "enable", "Enable"),
                )
                if (name == null && enabled == null) {
                    null
                } else {
                    SsidConfig(
                        index = index,
                        domain = null, // status page: read-only
                        enabled = enabled,
                        name = name,
                        broadcast = null,
                        beaconType = rowValue(row, "BeaconType"),
                        authMode = rowValue(
                            row, "IEEE11iAuth", "WPAAuth", "BasicAuth",
                        ),
                        encryption = rowValue(
                            row, "IEEE11iEncrypt", "WPAEncrypt", "BasicEncrypt",
                        ),
                        password = null,
                        passwordDomain = null,
                        channel = rowValue(row, "Channel")?.toIntOrNull()
                            ?.takeIf { it in 1..14 },
                        autoChannel = null,
                        fields = row.fields,
                    )
                }
            }
            .distinctBy { it.index }
            .sortedBy { it.index }
        if (ssids.isEmpty()) return null
        return WlanState(
            basicPagePath = path,
            advancedPagePath = null,
            radioEnabled = ssids.any { it.enabled == true }
                .takeIf { ssids.any { s -> s.enabled != null } },
            ssids = ssids,
            channel = ssids.firstOrNull()?.channel,
            autoChannel = null,
            txPower = null,
            mode = null,
            width = null,
        )
    }

    // ---- write plans ---------------------------------------------------------------

    private fun unavailableFields(what: String): PlanResult.Unavailable =
        PlanResult.Unavailable(
            "FiberDeck found the Wi-Fi page but could not identify the " +
                "$what field in its form on this firmware, so it will not " +
                "guess a write. Use the router panel (WLAN → WLAN Basic/" +
                "Advanced Configuration) for this until an on-device " +
                "capture confirms the page format.",
        )

    /**
     * Builds the SSID edit write from the page's own field names. Only
     * changed fields are sent; the password rides as the `y=` object
     * exactly as the panel JS does (PROTOCOL.md §4).
     */
    fun planSsidWrite(
        page: PanelPage,
        ssid: SsidConfig,
        changes: SsidChanges,
    ): PlanResult {
        if (changes.isEmpty) {
            return PlanResult.Unavailable("Nothing was changed.")
        }
        val domain = ssid.domain
            ?: page.actions.firstOrNull {
                it.kind == CgiKind.SET && ssidIndexOfDomain(it.xPath) == ssid.index
            }?.xPath
            ?: return PlanResult.Unavailable(
                "This Wi-Fi network's settings object could not be " +
                    "identified on this firmware, so FiberDeck cannot edit " +
                    "it safely. Use the router panel (WLAN → WLAN Basic " +
                    "Configuration).",
            )
        val signatureFields = ssid.fields.keys
        val fields = mutableListOf<Pair<String, String>>()

        if (changes.name != null) {
            val field = fieldName(signatureFields, "SSID", "SSIDName")
                ?.takeUnless {
                    it.contains("Advertisement", true) ||
                        it.contains("Enable", true) || it.contains("Index", true)
                }
                ?: hintField(page, 'x', "SSIDName")
                ?: return unavailableFields("SSID name")
            fields.add(field to changes.name)
        }
        if (changes.enabled != null) {
            // Guard: SSIDAdvertisementEnabled contains "Enable" but is
            // the broadcast switch, not the SSID on/off switch.
            val field = fieldName(signatureFields, "Enable", "SSIDEnable")
                ?.takeUnless { it.contains("Advertisement", true) }
                ?: return unavailableFields("SSID on/off")
            fields.add(field to if (changes.enabled) "1" else "0")
        }
        if (changes.broadcast != null) {
            val field = fieldName(
                signatureFields, "SSIDAdvertisementEnabled",
                "AdvertisementEnabled", "SSIDBroadcast", "Broadcast",
            ) ?: hintField(page, 'x', "SSIDAdvertisementEnabled", "Advertisement")
                ?: return unavailableFields("SSID broadcast")
            fields.add(field to if (changes.broadcast) "1" else "0")
        }

        var yPath: String? = null
        var yFields: List<Pair<String, String>> = emptyList()
        if (changes.password != null) {
            val passwordField = hintField(page, 'y', "KeyPassphrase")
                ?: hintField(page, 'x', "KeyPassphrase")
                ?: page.signatures.values.flatten()
                    .firstOrNull { it.equals("KeyPassphrase", true) }
                ?: return unavailableFields("Wi-Fi password")
            // Documented tree (HIGH): password lives under the SSID
            // instance. Prefer the page's own y= action / row domain.
            yPath = ssid.passwordDomain
                ?: page.actions.firstOrNull {
                    it.yPath?.contains("PreSharedKey", true) == true &&
                        it.yPath.contains("WLANConfiguration.${ssid.index}.", true)
                }?.yPath
                ?: "$domain.PreSharedKey.1"
            yFields = listOf(passwordField to changes.password)
        }

        return PlanResult.Ok(
            WritePlan(page.path, CgiKind.SET, domain, fields, yPath, yFields),
        )
    }

    /**
     * Radio master switch. Target is the LANDevice object carrying a
     * WlanEnable-style field (PROTOCOL.md: `…LANDevice.1.X_HW_WlanEnable`,
     * MEDIUM) — only built when the page names that field.
     */
    fun planRadioWrite(page: PanelPage, enabled: Boolean): PlanResult {
        val field = hintField(
            page, 'x', "X_HW_WlanEnable", "WlanEnable", "WLANEnable", "RadioEnable",
        ) ?: page.rows.firstNotNullOfOrNull { row ->
            fieldName(
                row.fields.keys, "X_HW_WlanEnable", "WlanEnable",
                "WLANEnable", "RadioEnable",
            )
        } ?: return PlanResult.Unavailable(
            "FiberDeck could not identify the Wi-Fi radio on/off switch " +
                "on this firmware, so it will not guess a write. Use the " +
                "router panel (WLAN → WLAN Basic Configuration → Enable " +
                "WLAN) instead.",
        )
        val domain = page.rows.firstOrNull { row ->
            row.domain != null &&
                row.fields.keys.any { it.equals(field, true) } &&
                ssidIndexOfDomain(row.domain) == null
        }?.domain
            ?: page.actions.firstOrNull {
                it.kind == CgiKind.SET &&
                    it.xPath?.contains("LANDevice", true) == true &&
                    ssidIndexOfDomain(it.xPath) == null &&
                    !it.xPath.contains("WLANConfiguration", true)
            }?.xPath
            ?: LAN_DEVICE_PATH
        return PlanResult.Ok(
            WritePlan(
                page.path, CgiKind.SET, domain,
                listOf(field to if (enabled) "1" else "0"),
            ),
        )
    }

    /** Channel / auto-channel write on the SSID 1 (radio) object. */
    fun planChannelWrite(
        page: PanelPage,
        wlan: WlanState,
        auto: Boolean,
        channel: Int?,
    ): PlanResult {
        val main = wlan.mainSsid
        val domain = main?.domain
            ?: page.actions.firstOrNull {
                it.kind == CgiKind.SET && ssidIndexOfDomain(it.xPath) == 1
            }?.xPath
            ?: return PlanResult.Unavailable(
                "The Wi-Fi channel settings object could not be " +
                    "identified on this firmware, so FiberDeck cannot " +
                    "change the channel safely. Use the router panel " +
                    "(WLAN → WLAN Advanced Configuration).",
            )
        val signatureFields = main?.fields?.keys.orEmpty()
        val autoField = fieldName(signatureFields, "AutoChannelEnable", "AutoChannel")
            ?: hintField(page, 'x', "AutoChannelEnable", "AutoChannel")
        val channelField = fieldName(signatureFields, "Channel")
            ?.takeUnless { it.contains("Bandwidth", true) || it.contains("Auto", true) }
            ?: hintField(page, 'x', "Channel")
                ?.takeUnless { it.contains("Bandwidth", true) || it.contains("Auto", true) }

        val fields = mutableListOf<Pair<String, String>>()
        if (auto) {
            if (autoField == null) return unavailableFields("auto-channel")
            fields.add(autoField to "1")
        } else {
            if (channel == null || channel !in 1..13) {
                return PlanResult.Unavailable("Pick a channel between 1 and 13.")
            }
            if (channelField == null) return unavailableFields("channel")
            if (autoField != null) fields.add(autoField to "0")
            fields.add(channelField to channel.toString())
        }
        return PlanResult.Ok(WritePlan(page.path, CgiKind.SET, domain, fields))
    }

    /**
     * TX power / mode / width — only when the page exposes identifiable
     * fields; values come from the page's own select options.
     */
    fun planAdvancedWrite(
        page: PanelPage,
        wlan: WlanState,
        txPower: String? = null,
        mode: String? = null,
        width: String? = null,
    ): PlanResult {
        val main = wlan.mainSsid
        val domain = main?.domain
            ?: page.actions.firstOrNull {
                it.kind == CgiKind.SET && ssidIndexOfDomain(it.xPath) == 1
            }?.xPath
            ?: return PlanResult.Unavailable(
                "The advanced Wi-Fi settings object could not be " +
                    "identified on this firmware, so FiberDeck cannot " +
                    "change these safely.",
            )
        val signatureFields = main?.fields?.keys.orEmpty()
        val fields = mutableListOf<Pair<String, String>>()
        if (txPower != null) {
            val field = fieldName(
                signatureFields, "X_HW_TxPower", "TxPower", "TransmitPower",
            ) ?: hintField(page, 'x', "TxPower", "TransmitPower")
                ?: return unavailableFields("TX power")
            fields.add(field to txPower)
        }
        if (mode != null) {
            val field = fieldName(
                signatureFields, "X_HW_Standard", "Standard", "WlanMode", "PhyMode",
            ) ?: hintField(page, 'x', "Standard", "WlanMode", "PhyMode")
                ?: return unavailableFields("Wi-Fi mode")
            fields.add(field to mode)
        }
        if (width != null) {
            val field = fieldName(
                signatureFields, "ChannelBandwidth", "Bandwidth",
            ) ?: hintField(page, 'x', "ChannelBandwidth", "Bandwidth")
                ?: return unavailableFields("channel width")
            fields.add(field to width)
        }
        if (fields.isEmpty()) return PlanResult.Unavailable("Nothing was changed.")
        return PlanResult.Ok(WritePlan(page.path, CgiKind.SET, domain, fields))
    }

    // ---- read-back verification -----------------------------------------------------

    /**
     * Compares requested SSID changes with the read-back state. Password
     * comparison happens in memory only and is never put in a message.
     */
    fun verifySsidChanges(
        after: SsidConfig?,
        changes: SsidChanges,
        ssidLabel: String,
    ): WriteResult {
        if (after == null) {
            return WriteResult.SentButUnconfirmed(
                "The change was sent, but $ssidLabel could not be read " +
                    "back from the router to confirm it. Refresh the " +
                    "Wi-Fi page and check the current settings.",
            )
        }
        val mismatches = mutableListOf<String>()
        val unconfirmed = mutableListOf<String>()
        fun check(what: String, wanted: Any?, actual: Any?) {
            if (wanted == null) return
            when {
                actual == null -> unconfirmed.add(what)
                actual != wanted -> mismatches.add(what)
            }
        }
        check("name", changes.name, after.name)
        check("on/off state", changes.enabled, after.enabled)
        check("broadcast setting", changes.broadcast, after.broadcast)
        if (changes.password != null) {
            when {
                after.password == null -> unconfirmed.add("password")
                after.password != changes.password -> mismatches.add("password")
            }
        }
        return when {
            mismatches.isNotEmpty() -> WriteResult.Failed(
                "The router did not keep the new ${mismatches.joinToString(", ")} " +
                    "for $ssidLabel (read back from the router). Nothing " +
                    "else was changed by FiberDeck.",
            )
            unconfirmed.isNotEmpty() -> WriteResult.SentButUnconfirmed(
                "The change was sent and read back, but the " +
                    "${unconfirmed.joinToString(", ")} could not be " +
                    "confirmed on this firmware. Check $ssidLabel in the " +
                    "router panel before relying on it.",
            )
            else -> WriteResult.Confirmed(
                "$ssidLabel settings were updated and read back from the " +
                    "router exactly as requested.",
            )
        }
    }

    // ---- parental / URL filter / schedule -------------------------------------------

    fun parseParental(page: PanelPage, kind: ParentalKind): ParentalState {
        val templates = page.rows.mapNotNull { row ->
            val domain = row.domain.orEmpty()
            val templateish = domain.contains("Parental", true) ||
                domain.contains("Template", true) ||
                domain.contains("UrlFilter", true) ||
                domain.contains("Schedule", true) ||
                row.constructor.contains("parental", true) ||
                row.constructor.contains("template", true)
            if (!templateish) return@mapNotNull null
            ParentalTemplate(
                domain = row.domain,
                name = rowValue(row, "Name", "TemplateName", "Description")
                    ?.takeIf { it.isNotBlank() },
                enabled = DeviceControlParse.parseBool(rowValue(row, "Enable")),
                fields = row.fields,
            )
        }
        val boundMacs = page.rows.mapNotNull { it.macField()?.second }.distinct()
        return ParentalState(page.path, kind, templates, boundMacs)
    }

    /** Basic schedule/block binding control: template enable toggle. */
    fun planParentalToggle(
        page: PanelPage,
        template: ParentalTemplate,
        enabled: Boolean,
    ): PlanResult {
        val domain = template.domain
            ?: return PlanResult.Unavailable(
                "This schedule/template has no identifiable settings " +
                    "object on this firmware, so FiberDeck cannot toggle " +
                    "it safely. Use the router panel instead.",
            )
        val field = fieldName(template.fields.keys, "Enable")
            ?: hintField(page, 'x', "Enable")
            ?: return PlanResult.Unavailable(
                "FiberDeck could not identify this template's on/off " +
                    "field on this firmware, so it will not guess a write.",
            )
        return PlanResult.Ok(
            WritePlan(
                page.path, CgiKind.SET, domain,
                listOf(field to if (enabled) "1" else "0"),
            ),
        )
    }

    // ---- modify login password ---------------------------------------------------------

    /**
     * Discovers the modify-password form: write field names and value
     * encoding from the page JS. Returns null when fields or encoding
     * cannot be identified — sending a guessed password write could set
     * the login password to an encoded/literal string and lock the user
     * out, so this is deliberately strict.
     */
    fun parseLoginPasswordForm(page: PanelPage): LoginPasswordForm? {
        val hints = page.writeFieldHints.filterKeys { it.startsWith("x.") }
        fun passwordField(vararg parts: String): Pair<String, String>? {
            // Match on field name first, then on the JS right-hand side
            // (which usually names the input element id).
            for (part in parts) {
                hints.entries.firstOrNull { (key, _) ->
                    val field = key.substringAfter('.')
                    field.contains(part, true) &&
                        (field.contains("pass", true) || field.contains("pwd", true))
                }?.let { return it.key.substringAfter('.') to it.value }
            }
            for (part in parts) {
                hints.entries.firstOrNull { (_, rhs) ->
                    rhs.contains(part, true) &&
                        (rhs.contains("pass", true) || rhs.contains("pwd", true))
                }?.let { return it.key.substringAfter('.') to it.value }
            }
            return null
        }
        val old = passwordField("old", "current") ?: return null
        val new = passwordField("new") ?: return null
        if (old.first == new.first) return null
        val confirm = passwordField("confirm", "again", "retype")
            ?.takeIf { it.first != old.first && it.first != new.first }

        fun encodingOf(rhs: String): PasswordEncoding? {
            val lower = rhs.lowercase()
            return when {
                lower.contains("base64") || lower.contains("btoa") ->
                    PasswordEncoding.BASE64
                lower.contains("getvalue") || lower.contains("getelementbyid") ||
                    lower.contains(".value") -> PasswordEncoding.PLAIN
                else -> {
                    // Bare variable: find its assignment in the page JS.
                    val variable = rhs.trim().takeIf {
                        it.matches(Regex("""[A-Za-z_$][\w$]*"""))
                    } ?: return null
                    val assignment = Regex(
                        """(?i)\b${Regex.escape(variable)}\s*=\s*([^;\n]{1,160})""",
                    ).find(page.html)?.groupValues?.get(1)?.lowercase()
                        ?: return null
                    when {
                        assignment.contains("base64") ||
                            assignment.contains("btoa") -> PasswordEncoding.BASE64
                        assignment.contains("getvalue") ||
                            assignment.contains("getelementbyid") ||
                            assignment.contains(".value") -> PasswordEncoding.PLAIN
                        else -> null
                    }
                }
            }
        }
        val encoding = encodingOf(new.second) ?: encodingOf(old.second)
            ?: return null
        // Old and new must agree on encoding when both are readable.
        val oldEncoding = encodingOf(old.second)
        if (oldEncoding != null && oldEncoding != encoding) return null

        val xPath = page.actions
            .filter { it.kind == CgiKind.SET && it.xPath != null }
            .firstOrNull {
                val path = it.xPath!!
                path.contains("User", true) || path.contains("Account", true) ||
                    path.contains("Password", true) || path.contains("Security", true) ||
                    path.contains("X_HW", true)
            }?.xPath
            ?: page.actions.firstOrNull { it.kind == CgiKind.SET }?.xPath
            ?: return null

        // Literal extra fields the page sends alongside (account name /
        // index). Only quoted-string or numeric literals are copied.
        val passwordFields = setOfNotNull(old.first, new.first, confirm?.first)
        val extras = hints.entries.mapNotNull { (key, rhs) ->
            val field = key.substringAfter('.')
            if (field in passwordFields) return@mapNotNull null
            val literal = Regex("""^["']([^"']*)["']$""").find(rhs.trim())
                ?.groupValues?.get(1)
                ?: rhs.trim().takeIf { it.matches(Regex("""-?\d+""")) }
                ?: return@mapNotNull null
            field to literal
        }
        return LoginPasswordForm(
            pagePath = page.path,
            xPath = xPath,
            oldField = old.first,
            newField = new.first,
            confirmField = confirm?.first,
            encoding = encoding,
            extraFields = extras,
        )
    }

    // ---- validation ---------------------------------------------------------------------

    /** SSID name problem, or null. 802.11 SSIDs are 1-32 bytes. */
    fun validateSsidName(name: String): String? {
        val bytes = name.toByteArray(Charsets.UTF_8).size
        return when {
            name.isEmpty() -> "Enter a Wi-Fi name (SSID)."
            bytes > 32 -> "Wi-Fi names are at most 32 bytes; this one is " +
                "$bytes bytes. Shorten it (emoji and non-English letters " +
                "use more than one byte each)."
            name != name.trim() ->
                "Remove the leading/trailing spaces — many devices handle " +
                    "them inconsistently."
            name.any { it.code < 0x20 } -> "The name contains control characters."
            else -> null
        }
    }

    /** WPA passphrase problem, or null. 8-63 characters (WPA standard). */
    fun validateWifiPassword(password: String): String? = when {
        password.length < 8 ->
            "Wi-Fi passwords must be at least 8 characters (WPA rule). " +
                "This one is ${password.length}."
        password.length > 63 ->
            "Wi-Fi passwords are at most 63 characters (WPA rule). " +
                "This one is ${password.length}."
        password.any { it.code < 0x20 } ->
            "The password contains control characters."
        else -> null
    }

    fun wifiPasswordWarning(password: String): String? =
        if (password.any { it.code > 0x7E }) {
            "This password has non-English characters. Some devices " +
                "(TVs, printers, older phones) may refuse it even though " +
                "the router accepts it."
        } else {
            null
        }

    /** Router login password problem, or null. Panel rules are unknown. */
    fun validateLoginPassword(old: String, new: String, confirm: String): String? =
        when {
            old.isEmpty() -> "Enter the current router login password."
            new.isEmpty() -> "Enter a new login password."
            new == old -> "The new password is the same as the current one."
            new != confirm -> "The new password and its confirmation do not match."
            new.length > 64 -> "That password is longer than 64 characters; " +
                "the panel is unlikely to accept it."
            else -> null
        }

    // ---- Wi-Fi QR payload -----------------------------------------------------------------

    /**
     * Standard `WIFI:` QR payload. `\ ; , : "` inside SSID/password are
     * backslash-escaped per the de-facto spec phones implement.
     */
    fun wifiQrPayload(
        ssid: String,
        password: String?,
        hidden: Boolean,
        openNetwork: Boolean = false,
    ): String {
        fun escape(value: String): String = buildString {
            for (c in value) {
                if (c in "\\;,:\u0022") append('\\')
                append(c)
            }
        }
        val type = if (openNetwork || password.isNullOrEmpty()) "nopass" else "WPA"
        return buildString {
            append("WIFI:T:").append(type)
            append(";S:").append(escape(ssid)).append(';')
            if (type != "nopass") {
                append("P:").append(escape(password!!)).append(';')
            }
            if (hidden) append("H:true;")
            append(';')
        }
    }

    // ---- channel scan scoring --------------------------------------------------------------

    data class NearbyNetwork(
        val ssid: String,
        val bssid: String,
        val channel: Int,
        val rssiDbm: Int,
        val widthMhz: Int = 20,
    )

    /** 2.4 GHz frequency (MHz) -> channel 1-14, or null outside the band. */
    fun frequencyToChannel(frequencyMhz: Int): Int? = when {
        frequencyMhz == 2484 -> 14
        frequencyMhz in 2412..2472 && (frequencyMhz - 2412) % 5 == 0 ->
            (frequencyMhz - 2412) / 5 + 1
        frequencyMhz in 2400..2500 -> ((frequencyMhz - 2412) / 5 + 1)
            .coerceIn(1, 13)
        else -> null
    }

    /**
     * Congestion score per channel 1-13 (lower = clearer). Each nearby
     * AP contributes by signal strength, spread over overlapping
     * channels (20 MHz overlaps ±4 channels, 40 MHz wider). The user's
     * own SSIDs are excluded so their own router does not penalize its
     * current channel.
     */
    fun congestionScores(
        networks: List<NearbyNetwork>,
        excludeSsids: Set<String> = emptySet(),
    ): Map<Int, Double> {
        val scores = (1..13).associateWith { 0.0 }.toMutableMap()
        for (network in networks) {
            if (network.ssid in excludeSsids) continue
            if (network.channel !in 1..14) continue
            val strength = ((network.rssiDbm + 100).coerceIn(0, 70) / 10.0)
            val weight = strength * strength
            val radius = if (network.widthMhz >= 40) 9.0 else 5.0
            for (channel in 1..13) {
                val delta = abs(channel - network.channel)
                val overlap = max(0.0, 1.0 - delta / radius)
                if (overlap > 0) {
                    scores[channel] = scores.getValue(channel) + weight * overlap
                }
            }
        }
        return scores
    }

    data class ChannelRecommendation(
        /** Recommended channel, or the current one when staying is best. */
        val channel: Int,
        val stayOnCurrent: Boolean,
        val scores: Map<Int, Double>,
        val reason: String,
    )

    /**
     * Recommends among the non-overlapping channels 1/6/11. If the
     * router already sits on one of them and it is nearly as clear as
     * the best, staying wins — a channel change briefly drops clients.
     */
    fun recommendChannel(
        networks: List<NearbyNetwork>,
        currentChannel: Int?,
        excludeSsids: Set<String> = emptySet(),
    ): ChannelRecommendation {
        val scores = congestionScores(networks, excludeSsids)
        val candidates = listOf(1, 6, 11)
        val best = candidates.minByOrNull { scores.getValue(it) } ?: 1
        val bestScore = scores.getValue(best)
        if (currentChannel != null && currentChannel in candidates) {
            val currentScore = scores.getValue(currentChannel)
            if (currentScore <= bestScore * 1.25 + 1.0) {
                return ChannelRecommendation(
                    channel = currentChannel,
                    stayOnCurrent = true,
                    scores = scores,
                    reason = "Channel $currentChannel is already one of " +
                        "the non-overlapping channels (1/6/11) and is " +
                        "about as clear as the best option here. Staying " +
                        "avoids briefly dropping every Wi-Fi device.",
                )
            }
        }
        val clearestNote = if (bestScore == 0.0) {
            "No nearby networks were seen overlapping it."
        } else {
            "It has the least overlapping signal from nearby networks."
        }
        return ChannelRecommendation(
            channel = best,
            stayOnCurrent = false,
            scores = scores,
            reason = "Channel $best is the clearest of the " +
                "non-overlapping channels (1/6/11). $clearestNote " +
                "Applying it briefly disconnects Wi-Fi devices while " +
                "the radio retunes.",
        )
    }
}

package app.fiberdeck.router

/**
 * Batch 2 device-control operations on [RouterClient].
 *
 * Discovery-driven vs hard-coded (see PROTOCOL.md §4):
 *  - WLAN MAC filter: fully discovery-driven. Page found from menu
 *    links, entry/config fields and add/set/del targets harvested from
 *    the page's own JS. If the page or its MAC field cannot be
 *    identified, the result is [WriteResult.Unavailable] — no guessed
 *    write is ever sent.
 *  - IP filter: page + rule fields discovery-driven (outgoing page
 *    preferred, known incoming page as fallback); the enable toggle
 *    uses the one verified endpoint (`html/security/set.cgi`,
 *    `x=InternetGatewayDevice.X_HW_Security`, `x.IpFilterInRight`) with
 *    its semantics flagged unverified in every result message.
 *  - DHCP static reservation add: verified endpoint
 *    (`POST /add.cgi?x=…DHCPStaticAddress`, `x.Yiaddr/x.Chaddr/x.Enable`).
 *    Edit/delete use the instance Domain from the reservations page.
 *
 * Every write is followed by a read-back fetch of the same page;
 * [WriteResult.Confirmed] is only returned with read-back evidence.
 */

// ---- candidate pages -------------------------------------------------------
// Static entries are firmware-family guesses tried after discovered menu
// links; a page is only used when it identifies itself (see
// DeviceControlParse), so a wrong guess degrades to Unavailable.

private val MAC_FILTER_KEYWORDS = listOf("wlanmac", "macfilter", "mac_filter", "filtermac")
private val MAC_FILTER_STATIC = listOf(
    "/html/security/macfilter.asp", // device-confirmed V1R006
    "/html/bbsp/wlanmacfilter/wlanmacfilter.asp",
    "/html/security/wlanmacfilter.asp",
    "/html/bbsp/macfilter/macfilter.asp",
    "/html/wlanmacfilter.asp",
    "/html/security/wlanmac.asp",
    "/html/amp/wlanmacfilter/wlanmacfilter.asp",
    "/html/ssmp/wlanmacfilter/wlanmacfilter.asp",
)

private val IP_FILTER_KEYWORDS = listOf("ipoutgoing", "ipincoming", "ipfilter", "ip_filter")
private val IP_FILTER_STATIC = listOf(
    "/html/security/ipincoming.asp", // device-confirmed V1R006
    "/html/security/ipoutgoing.asp",
    "/html/security/ipfilter.asp",
    "/html/ipfilter.asp",
    "/html/security/ipoutgoingfilter.asp",
    "/html/bbsp/ipfilter/ipfilter.asp",
    "/html/amp/security/ipoutgoing.asp",
    "/html/ssmp/security/ipoutgoing.asp",
)

private val DHCP_STATIC_KEYWORDS = listOf("dhcpstatic", "staticip", "dhcp_static", "staticaddress")
private val DHCP_STATIC_STATIC = listOf(
    "/html/bbsp/dhcpstatic/dhcpstatic.asp",
    "/html/lan/dhcpstatic.asp",
    "/html/bbsp/lan/dhcpstatic.asp",
    "/html/dhcp/dhcpstatic.asp",
    "/html/dhcpstatic.asp",
    "/html/bbsp/dhcpstatic.asp",
    "/html/lan/dhcpstaticip.asp",
    "/html/amp/dhcpstatic/dhcpstatic.asp",
    "/html/ssmp/dhcpstatic/dhcpstatic.asp",
)

private val DHCP_SERVER_KEYWORDS = listOf("dhcpserver", "dhcp_server")
private val DHCP_SERVER_STATIC = listOf(
    "/html/bbsp/dhcpserver/dhcpserver.asp",
    "/html/lan/dhcpserver.asp",
    "/html/bbsp/lan/dhcpserver.asp",
    "/html/dhcpserver.asp",
    "/html/bbsp/dhcpserver.asp",
    "/html/lan/lanhostconfig.asp",
    "/html/bbsp/lan/lanhostconfig.asp",
    "/html/amp/dhcpserver/dhcpserver.asp",
    "/html/ssmp/dhcpserver/dhcpserver.asp",
    "/html/lan/dhcpserverconfig.asp",
)

private const val DHCP_STATIC_COLLECTION =
    "InternetGatewayDevice.LANDevice.1.LANHostConfigManagement.DHCPStaticAddress"
private const val SECURITY_OBJECT = "InternetGatewayDevice.X_HW_Security"

// ---- page finding ------------------------------------------------------------

internal class FoundPage(val page: PanelPage?, val unavailableReason: String?)

internal fun RouterClient.PanelSession.findPage(
    keywords: List<String>,
    static: List<String>,
    featureName: String,
    identify: (PanelPage) -> Boolean,
    rejectedHint: (PanelPage) -> String? = { null },
): FoundPage {
    ensureDiscovered()
    var sawPage = false
    var hint: String? = null
    // A page that identified itself earlier this session is tried first,
    // so repeat loads do not re-probe every candidate path.
    val known = identifiedPages[featureName]
    val candidates = if (known != null) {
        listOf(known)
    } else {
        candidatesFor(keywords, static).distinct().take(4)
    }
    for (path in candidates) {
        val page = fetchPage(path) ?: continue
        sawPage = true
        if (identify(page)) {
            identifiedPages[featureName] = path
            return FoundPage(page, null)
        }
        if (hint == null) hint = rejectedHint(page)
    }
    val reason = hint ?: if (sawPage) {
        "A $featureName page loaded but FiberDeck could not identify its " +
            "controls on this firmware yet, so it will not guess a write. " +
            "Use the router panel for this until an on-device capture " +
            "confirms the page format."
    } else {
        "This firmware does not expose a $featureName page to this account, " +
            "or FiberDeck could not find it in the panel menu."
    }
    return FoundPage(null, reason)
}

private fun RouterClient.PanelSession.findMacFilterPage(): FoundPage =
    findPage(
        MAC_FILTER_KEYWORDS, MAC_FILTER_STATIC, "WLAN MAC filter",
        identify = { DeviceControlParse.isWlanMacFilterPage(it) },
        rejectedHint = { page ->
            if (DeviceControlParse.isLanMacFilterPage(page)) {
                "Only a LAN MAC filter page was found. That blocks internet " +
                    "access, not Wi-Fi association, so FiberDeck will not use " +
                    "it as a Wi-Fi block. The WLAN MAC filter page " +
                    "(Security → WLAN MAC Filter Configuration) was not " +
                    "identified on this firmware."
            } else {
                null
            }
        },
    )

private fun RouterClient.PanelSession.findIpFilterPage(): FoundPage =
    findPage(
        IP_FILTER_KEYWORDS, IP_FILTER_STATIC, "IP filter",
        identify = { DeviceControlParse.isIpFilterPage(it) },
    )

private fun RouterClient.PanelSession.findDhcpStaticPage(): FoundPage =
    findPage(
        DHCP_STATIC_KEYWORDS, DHCP_STATIC_STATIC, "DHCP static IP",
        identify = { DeviceControlParse.isDhcpStaticPage(it) },
    )

private fun RouterClient.PanelSession.readLanConfig(
    reservationsPage: PanelPage?,
): LanConfig {
    ensureDiscovered()
    for (path in candidatesFor(DHCP_SERVER_KEYWORDS, DHCP_SERVER_STATIC).take(3)) {
        val page = fetchPage(path) ?: continue
        DeviceControlParse.parseLanConfig(page, host)?.let { return it }
    }
    if (reservationsPage != null) {
        DeviceControlParse.parseLanConfig(reservationsPage, host)?.let { return it }
    }
    return LanConfig(host, subnetMask = null, dhcpMinAddress = null, dhcpMaxAddress = null)
}

// ---- load state ----------------------------------------------------------------

/**
 * [light] = Devices-list load: only the two confirmed filter pages
 * (paced, cached paths) for badges; DHCP/LAN probing is skipped so a
 * list refresh never storms the panel. Detail screen uses full load.
 */
suspend fun RouterClient.loadDeviceControlState(
    light: Boolean = false,
): DeviceControlState =
    withPanelSession { session ->
        val macFound = session.findMacFilterPage()
        val ipFound = session.findIpFilterPage()
        val dhcpFound = if (light &&
            session.identifiedPages["DHCP static IP"] == null
        ) {
            FoundPage(null, "Fixed IP reservations load on the device screen.")
        } else {
            session.findDhcpStaticPage()
        }
        DeviceControlState(
            macFilter = macFound.page?.let {
                PageResult.Ok(DeviceControlParse.parseMacFilter(it))
            } ?: PageResult.Unavailable(macFound.unavailableReason!!),
            ipFilter = ipFound.page?.let {
                PageResult.Ok(DeviceControlParse.parseIpFilter(it))
            } ?: PageResult.Unavailable(ipFound.unavailableReason!!),
            reservations = dhcpFound.page?.let {
                PageResult.Ok(DeviceControlParse.parseReservations(it))
            } ?: PageResult.Unavailable(dhcpFound.unavailableReason!!),
            lan = if (light) {
                LanConfig(session.host, null, null, null)
            } else {
                session.readLanConfig(dhcpFound.page)
            },
            checkedAtMillis = System.currentTimeMillis(),
        )
    }

// ---- read-back helper ------------------------------------------------------------

/**
 * Fetches [path] again after a write. Null means read-back was
 * impossible (page gone or session expired after the write was sent) —
 * callers turn that into [WriteResult.SentButUnconfirmed], never success,
 * and never let it bubble up as a session-expired retry of the write.
 */
internal fun RouterClient.PanelSession.readBack(path: String): PanelPage? =
    try {
        fetchPage(path)
    } catch (_: RouterException.SessionExpired) {
        null
    }

internal fun unconfirmedAfterPost(
    outcome: RouterClient.PostOutcome,
    what: String,
): WriteResult.SentButUnconfirmed = WriteResult.SentButUnconfirmed(
    when {
        outcome.sessionExpired ->
            "The $what was sent, but the router session expired before " +
                "FiberDeck could read it back. Refresh and check the " +
                "current state before trying again."
        outcome.ioError ->
            "The connection dropped while sending the $what, and it could " +
                "not be read back. Refresh and check the current state " +
                "before trying again."
        else ->
            "The $what was sent, but FiberDeck could not read the page " +
                "back to confirm it. Refresh and check the current state."
    },
)

// ---- WLAN MAC filter (block = disconnect from Wi-Fi) ------------------------------

suspend fun RouterClient.setMacBlocked(
    macAddress: String,
    ssid: String?,
    blocked: Boolean,
): WriteResult {
    val mac = PanelWrite.normalizeMac(macAddress)
        ?: return WriteResult.Unavailable("This device has no valid MAC address to block.")
    return withPanelSession { session ->
        val found = session.findMacFilterPage()
        val page = found.page
            ?: return@withPanelSession WriteResult.Unavailable(found.unavailableReason!!)
        val state = DeviceControlParse.parseMacFilter(page)
        if (blocked) session.macBlock(page, state, mac, ssid)
        else session.macUnblock(page, state, mac)
    }
}

private fun RouterClient.PanelSession.macBlock(
    page: PanelPage,
    state: MacFilterState,
    mac: String,
    ssid: String?,
): WriteResult {
    val existing = state.entryFor(mac)

    // Whitelist mode would allow only listed devices — adding this MAC
    // would do the opposite of blocking and could kick everything else.
    val needsModeSwitch = state.mode == FilterMode.WHITELIST
    val needsEnable = state.enabled == false
    // Unknown enable/mode: still set them when the page names the
    // fields — a listed entry with the filter off blocks nothing.
    val wantEnable = state.enabled != true
    val wantBlacklist = state.mode != FilterMode.BLACKLIST
    val configFields = DeviceControlParse.configRow(
        page, "MacFilter", "MACFilter", "WlanMac", "WLANMac",
    )?.fields?.keys.orEmpty()
    val enableField = PanelWrite.identifyField(
        page, configFields, "MacFilterEnable", "FilterEnable", "Enable",
    )
    val modeField = PanelWrite.identifyField(page, configFields, "FilterMode", "Mode")
    val blacklistValue = page.selectOptions["blacklist"]
    val configDomain = state.configDomain
        ?: page.action(CgiKind.SET, "MacFilter")?.xPath
        ?: page.action(CgiKind.SET, "Security")?.xPath

    if (needsModeSwitch && (modeField == null || blacklistValue == null || configDomain == null)) {
        return WriteResult.Unavailable(
            "The WLAN MAC filter is in whitelist mode, where listed devices " +
                "are the only ones allowed. FiberDeck could not identify how " +
                "to switch it to blacklist mode safely on this firmware, so " +
                "nothing was changed. Switch the mode in the router panel " +
                "(Security → WLAN MAC Filter Configuration) first — note " +
                "switching mode may clear existing entries.",
        )
    }
    if (needsEnable && (enableField == null || configDomain == null)) {
        return WriteResult.Unavailable(
            "The WLAN MAC filter is currently off and FiberDeck could not " +
                "identify its on/off switch on this firmware, so adding an " +
                "entry would not block anything. Turn it on in the router " +
                "panel (Security → WLAN MAC Filter Configuration) first.",
        )
    }

    var postOutcome: RouterClient.PostOutcome? = null
    if (existing == null) {
        val entrySignatureFields = page.rows
            .filter { it.macField() != null }
            .flatMap { it.fields.keys }
            .toSet()
        val macField = PanelWrite.identifyField(page, entrySignatureFields, "mac")
            ?: return WriteResult.Unavailable(
                "The WLAN MAC filter page was found, but FiberDeck could not " +
                    "identify which field holds the MAC address in its form, " +
                    "so it will not guess a write.",
            )
        val collection = page.action(CgiKind.ADD, "MacFilter")?.xPath
            ?: page.action(CgiKind.ADD, "WLAN")?.xPath
            ?: page.action(CgiKind.ADD, "Filter")?.xPath
            ?: state.entries.firstNotNullOfOrNull { it.domain?.let(PanelWrite::parentPath) }
            ?: return WriteResult.Unavailable(
                "The WLAN MAC filter page was found, but FiberDeck could not " +
                    "identify where new entries are added on this firmware, " +
                    "so it will not guess a write.",
            )
        val fields = mutableListOf(macField to mac)
        PanelWrite.identifyField(page, entrySignatureFields, "ssid")?.let { ssidField ->
            fields.add(ssidField to ssidIndexValue(state, ssid))
        }
        entrySignatureFields.firstOrNull { it.contains("enable", true) }?.let {
            fields.add(it to "1")
        }
        postOutcome = postWrite(page, CgiKind.ADD, collection, fields)
        if (postOutcome.tokenMissing) {
            return WriteResult.Unavailable(
                "The router did not provide a write token for the MAC filter " +
                    "page, so nothing was sent.",
            )
        }
        if (postOutcome.code == 403) {
            return WriteResult.Failed(
                "The router rejected the MAC filter write (HTTP 403 — token " +
                    "or session). Nothing was confirmed changed; reconnect " +
                    "and try once more.",
            )
        }
    }

    if ((wantEnable && enableField != null) ||
        (wantBlacklist && modeField != null && blacklistValue != null)
    ) {
        val fields = mutableListOf<Pair<String, String>>()
        if (wantEnable && enableField != null) fields.add(enableField to "1")
        if (wantBlacklist && modeField != null && blacklistValue != null) {
            fields.add(modeField to blacklistValue)
        }
        val outcome = if (configDomain == null) {
            RouterClient.PostOutcome(code = -1, tokenMissing = true)
        } else {
            postWrite(page, CgiKind.SET, configDomain, fields)
        }
        if (outcome.tokenMissing) {
            return WriteResult.SentButUnconfirmed(
                "The block entry was sent, but no write token was available " +
                    "to turn the MAC filter on. Check the filter state in " +
                    "the router panel.",
            )
        }
        postOutcome = outcome
    }

    val readBackPage = readBack(page.path)
        ?: return unconfirmedAfterPost(
            postOutcome ?: RouterClient.PostOutcome(code = 200),
            "MAC block",
        )
    val after = DeviceControlParse.parseMacFilter(readBackPage)
    val entryPresent = after.entryFor(mac) != null
    recordWriteResult(
        "macBlock read-back: entryPresent=$entryPresent " +
            "enabled=${after.enabled} mode=${after.mode}",
    )
    return when {
        !entryPresent -> WriteResult.Failed(
            "The router did not keep the MAC filter entry for $mac. " +
                "The device is not blocked from Wi-Fi.",
        )
        after.enabled == true && after.mode == FilterMode.BLACKLIST ->
            WriteResult.Confirmed(
                "$mac is in the WLAN MAC blacklist and the filter is on. " +
                    "The device should disconnect from Wi-Fi; it can still " +
                    "connect by LAN cable.",
            )
        after.enabled == false -> WriteResult.SentButUnconfirmed(
            "$mac is in the MAC filter list, but the filter still reads as " +
                "off, so the device may not be disconnected yet. Turn the " +
                "filter on in the router panel.",
        )
        after.mode == FilterMode.WHITELIST -> WriteResult.SentButUnconfirmed(
            "$mac is in the MAC filter list, but the filter reads as " +
                "whitelist mode, which allows listed devices. Check the " +
                "mode in the router panel before relying on this block.",
        )
        else -> WriteResult.SentButUnconfirmed(
            "$mac is in the MAC filter list (read back from the router), " +
                "but the filter's on/off or blacklist mode could not be " +
                "read on this firmware. Confirm the device actually " +
                "disconnects from Wi-Fi.",
        )
    }
}

private fun ssidIndexValue(state: MacFilterState, ssid: String?): String {
    val number = ssid?.let { Regex("""\d+""").find(it)?.value } ?: "1"
    val existingFormat = state.entries.firstNotNullOfOrNull { it.ssidIndex }
    return if (existingFormat?.contains("SSID", true) == true) "SSID$number" else number
}

private fun RouterClient.PanelSession.macUnblock(
    page: PanelPage,
    state: MacFilterState,
    mac: String,
): WriteResult {
    val entry = state.entryFor(mac)
        ?: return WriteResult.Confirmed("$mac is not in the WLAN MAC filter list.")
    val domain = entry.domain
        ?: return WriteResult.Unavailable(
            "The MAC filter entry for $mac has no identifiable instance " +
                "path on this firmware, so FiberDeck cannot delete it " +
                "safely. Remove it in the router panel.",
        )
    val outcome = postWrite(page, CgiKind.DEL, domain)
    if (outcome.tokenMissing) {
        return WriteResult.Unavailable(
            "The router did not provide a write token for the MAC filter " +
                "page, so nothing was sent.",
        )
    }
    if (outcome.code == 403) {
        return WriteResult.Failed(
            "The router rejected the MAC filter delete (HTTP 403 — token " +
                "or session). The entry is still in place as far as " +
                "FiberDeck can tell.",
        )
    }
    val readBackPage = readBack(page.path)
        ?: return unconfirmedAfterPost(outcome, "MAC unblock")
    val after = DeviceControlParse.parseMacFilter(readBackPage)
    recordWriteResult("macUnblock read-back: entryGone=${after.entryFor(mac) == null}")
    return if (after.entryFor(mac) == null) {
        WriteResult.Confirmed(
            "$mac was removed from the WLAN MAC filter list. It can join " +
                "Wi-Fi again (it may need to reconnect manually).",
        )
    } else {
        WriteResult.Failed(
            "The router kept the MAC filter entry for $mac, so it is " +
                "still blocked from Wi-Fi.",
        )
    }
}

// ---- IP filter (block internet, stay connected) -----------------------------------

suspend fun RouterClient.setInternetBlocked(
    macAddress: String,
    deviceIp: String?,
    blocked: Boolean,
): WriteResult {
    val mac = PanelWrite.normalizeMac(macAddress)
        ?: return WriteResult.Unavailable("This device has no valid MAC address.")
    return withPanelSession { session ->
        if (blocked) session.internetBlock(mac, deviceIp)
        else session.internetUnblock(mac, deviceIp)
    }
}

private fun RouterClient.PanelSession.internetBlock(
    mac: String,
    deviceIp: String?,
): WriteResult {
    val ipFound = findIpFilterPage()
    val ipPage = ipFound.page
        ?: return WriteResult.Unavailable(ipFound.unavailableReason!!)
    val ipState = DeviceControlParse.parseIpFilter(ipPage)
    if (ipState.mode == FilterMode.WHITELIST) {
        return WriteResult.Unavailable(
            "The IP filter is in whitelist mode, where only listed traffic " +
                "is allowed. Adding a rule could cut internet for every " +
                "other device, so FiberDeck changed nothing. Switch it to " +
                "blacklist mode in the router panel first.",
        )
    }

    // Step 1 (recipe): static-reserve the device IP so the rule sticks.
    val dhcpFound = findDhcpStaticPage()
    val reservations = dhcpFound.page
        ?.let { DeviceControlParse.parseReservations(it) }
        .orEmpty()
    val existingReservation = reservations.firstOrNull {
        PanelWrite.macEquals(it.macAddress, mac)
    }
    val targetIp = existingReservation?.ipAddress ?: deviceIp
        ?: return WriteResult.Unavailable(
            "This device has no IP address in the router's list and no " +
                "fixed IP reservation, so there is no address to block. " +
                "Connect the device once, refresh, then try again.",
        )
    if (!PanelWrite.isValidIpv4(targetIp)) {
        return WriteResult.Unavailable("The device IP ($targetIp) is not a valid IPv4 address.")
    }
    if (ipState.isBlocked(targetIp)) {
        return WriteResult.Confirmed(
            "An IP filter rule already blocks internet for $targetIp " +
                "(read back from the router). The device stays connected " +
                "to the home network.",
        )
    }
    // A rule may already exist with the filter off/unreadable: then only
    // the enable toggle is needed, never a duplicate rule.
    val existingRule = ipState.ruleForIp(targetIp)
    if (existingReservation == null) {
        val reservationResult = addReservationLocked(dhcpFound.page, mac, targetIp)
        when (reservationResult) {
            is WriteResult.Confirmed -> Unit
            is WriteResult.SentButUnconfirmed -> return WriteResult.SentButUnconfirmed(
                "A fixed IP reservation for $targetIp was sent but could " +
                    "not be confirmed, so the internet block was not " +
                    "applied yet — a rule on an unreserved address could " +
                    "later hit a different device. Refresh and check the " +
                    "reservation, then try again.",
            )
            else -> return WriteResult.Unavailable(
                "Internet blocking first reserves a fixed IP so the rule " +
                    "cannot drift to another device, but that step failed: " +
                    reservationResult.message,
            )
        }
    }

    // Step 2: add the blacklist rule for exactly this IP (skipped when
    // a rule already exists and only the enable toggle is missing).
    val ruleOutcome = if (existingRule != null) {
        RouterClient.PostOutcome(code = 200)
    } else {
        // Step 2: complete rule (source+dest+ports+protocol) from the
        // page's own stFilterIn signature — source-only was dropped.
        val fields = DeviceControlParse.buildIpRuleFields(ipPage, ipState, targetIp)
            ?: return WriteResult.Unavailable(
                "The IP filter page was found and $targetIp is now reserved, but " +
                    "FiberDeck could not identify the rule's LAN IP field on this " +
                    "firmware, so it will not guess the rule write.",
            )
        val collection = ipPage.action(CgiKind.ADD, "IpFilter")?.xPath
            ?: ipPage.action(CgiKind.ADD, "Filter")?.xPath
            ?: ipPage.action(CgiKind.ADD, "Security")?.xPath
            ?: ipState.rules.firstNotNullOfOrNull { it.domain?.let(PanelWrite::parentPath) }
            ?: ipState.configDomain?.let { "$it.IpFilterIn" }
            ?: return WriteResult.Unavailable(
                "The IP filter page was found and $targetIp is now reserved, " +
                    "but FiberDeck could not identify where new rules are " +
                    "added on this firmware, so it will not guess the rule write.",
            )
        postWrite(ipPage, CgiKind.ADD, collection, fields)
    }

    if (ruleOutcome.tokenMissing) {
        return WriteResult.Unavailable(
            "The router did not provide a write token for the IP filter " +
                "page, so the block rule was not sent. $targetIp remains " +
                "reserved as a fixed IP.",
        )
    }
    if (ruleOutcome.code == 403) {
        return WriteResult.Failed(
            "The router rejected the IP filter rule (HTTP 403 — token or " +
                "session). Internet is not blocked for $targetIp.",
        )
    }

    // Step 3: enable the filter via the one verified toggle. Semantics
    // of IpFilterInRight are unverified (PROTOCOL.md), so only flip a
    // readable 0 -> 1, or set 1 on the known incoming page, and say so.
    var toggleNote = ""
    val toggleField = if (ipState.outgoing == true) "IpFilterOutRight" else "IpFilterInRight"
    if (ipState.enabled != true || ipState.mode != FilterMode.BLACKLIST) {
        val toggleFields = mutableListOf(toggleField to "1")
        // Policy/mode field (stPortFilter ipFilterInPolicy): set the
        // page's own blacklist value when identifiable — a rule under
        // whitelist/hybrid policy does not block this device.
        val configFields = DeviceControlParse.configRow(
            ipPage, "X_HW_Security", "IpFilter", "IPFilter",
        )?.fields?.keys.orEmpty()
        val policyField = PanelWrite.identifyField(
            ipPage, configFields, "IpFilterInPolicy", "IpFilterOutPolicy",
            "FilterPolicy", "Policy",
        )
        val blacklistValue = ipPage.selectOptions["blacklist"]
        if (policyField != null && blacklistValue != null &&
            ipState.mode != FilterMode.BLACKLIST
        ) {
            toggleFields.add(policyField to blacklistValue)
        }
        val toggleOutcome = postWrite(
            page = ipPage,
            kind = CgiKind.SET,
            xPath = ipState.configDomain ?: SECURITY_OBJECT,
            fields = toggleFields,
            actionPathOverride = "/html/security/set.cgi",
        )
        toggleNote = if (toggleOutcome.tokenMissing || toggleOutcome.code == 403) {
            " The filter on/off toggle could not be sent, so the rule may " +
                "not be active yet."
        } else {
            " The filter toggle ($toggleField) was set to 1; its exact " +
                "meaning is unverified on this firmware, so confirm on " +
                "the device that internet actually stops."
        }
    }

    val readBackPage = readBack(ipPage.path)
        ?: return unconfirmedAfterPost(ruleOutcome, "internet block")
    val after = DeviceControlParse.parseIpFilter(readBackPage)
    val rulePresent = after.ruleForIp(targetIp) != null
    recordWriteResult(
        "ipBlock read-back: rulePresent=$rulePresent " +
            "enabled=${after.enabled} mode=${after.mode} rules=${after.rules.size}",
    )
    return when {
        !rulePresent -> WriteResult.Failed(
            "The router did not keep an IP filter rule for $targetIp. " +
                "Internet is not blocked. ($targetIp remains reserved.)",
        )
        after.enabled == true -> WriteResult.Confirmed(
            "An IP filter rule for $targetIp is in place and the filter " +
                "reads as on (read back from the router). The device " +
                "stays connected to Wi-Fi/LAN but should have no " +
                "internet.$toggleNote",
        )
        else -> WriteResult.SentButUnconfirmed(
            "An IP filter rule for $targetIp is in place (read back from " +
                "the router), but the filter's on/off state could not be " +
                "confirmed as on, so internet may still work.$toggleNote",
        )
    }
}

private fun RouterClient.PanelSession.internetUnblock(
    mac: String,
    deviceIp: String?,
): WriteResult {
    val ipFound = findIpFilterPage()
    val ipPage = ipFound.page
        ?: return WriteResult.Unavailable(ipFound.unavailableReason!!)
    val ipState = DeviceControlParse.parseIpFilter(ipPage)
    val dhcpFound = findDhcpStaticPage()
    val reservedIp = dhcpFound.page
        ?.let { DeviceControlParse.parseReservations(it) }
        ?.firstOrNull { PanelWrite.macEquals(it.macAddress, mac) }
        ?.ipAddress
    val targetIps = listOfNotNull(reservedIp, deviceIp).distinct()
    if (targetIps.isEmpty()) {
        return WriteResult.Unavailable(
            "This device has no known IP address, so FiberDeck cannot " +
                "find its internet-block rule.",
        )
    }
    val rules = ipState.rules.filter { rule ->
        targetIps.any { rule.isExactIpRule(it) }
    }
    if (rules.isEmpty()) {
        return WriteResult.Confirmed(
            "No IP filter rule blocks ${targetIps.joinToString(" / ")} " +
                "(read from the router).",
        )
    }
    var lastOutcome: RouterClient.PostOutcome? = null
    for (rule in rules) {
        val domain = rule.domain
            ?: return WriteResult.Unavailable(
                "The IP filter rule for ${rule.lanStartIp} has no " +
                    "identifiable instance path, so FiberDeck cannot " +
                    "delete it safely. Remove it in the router panel.",
            )
        val outcome = postWrite(ipPage, CgiKind.DEL, domain)
        if (outcome.tokenMissing) {
            return WriteResult.Unavailable(
                "The router did not provide a write token for the IP " +
                    "filter page, so nothing was sent.",
            )
        }
        if (outcome.code == 403) {
            return WriteResult.Failed(
                "The router rejected the IP filter delete (HTTP 403 — " +
                    "token or session). The rule is still in place as " +
                    "far as FiberDeck can tell.",
            )
        }
        lastOutcome = outcome
    }
    val readBackPage = readBack(ipPage.path)
        ?: return unconfirmedAfterPost(
            lastOutcome ?: RouterClient.PostOutcome(code = 200),
            "internet unblock",
        )
    val after = DeviceControlParse.parseIpFilter(readBackPage)
    val stillBlocked = after.rules.any { rule ->
        targetIps.any { rule.isExactIpRule(it) }
    }
    recordWriteResult("ipUnblock read-back: ruleGone=${!stillBlocked}")
    return if (!stillBlocked) {
        WriteResult.Confirmed(
            "The IP filter rule for ${targetIps.joinToString(" / ")} was " +
                "removed. Internet should work again for this device. " +
                "Its fixed IP reservation was left in place.",
        )
    } else {
        WriteResult.Failed(
            "The router kept the IP filter rule, so internet is still " +
                "blocked for this device.",
        )
    }
}

// ---- DHCP static reservations (fixed IP) -------------------------------------------

suspend fun RouterClient.addDhcpReservation(macAddress: String, ip: String): WriteResult {
    val mac = PanelWrite.normalizeMac(macAddress)
        ?: return WriteResult.Unavailable("This device has no valid MAC address.")
    return withPanelSession { session ->
        val dhcpFound = session.findDhcpStaticPage()
        val lan = session.readLanConfig(dhcpFound.page)
        PanelWrite.validateFixedIp(ip, lan.gatewayIp, lan.effectiveSubnetMask)?.let {
            return@withPanelSession WriteResult.Failed(it)
        }
        val existing = dhcpFound.page
            ?.let { DeviceControlParse.parseReservations(it) }
            .orEmpty()
        existing.firstOrNull {
            PanelWrite.macEquals(it.macAddress, mac) && it.ipAddress == ip
        }?.let {
            return@withPanelSession WriteResult.Confirmed(
                "$ip is already reserved for this device (read from the router).",
            )
        }
        DeviceControlParse.reservationConflict(existing, mac, ip)?.let {
            return@withPanelSession WriteResult.Failed(it)
        }
        session.addReservationLocked(dhcpFound.page, mac, ip)
    }
}

/**
 * Verified add: `POST /add.cgi?x=…DHCPStaticAddress` with
 * `x.Yiaddr/x.Chaddr/x.Enable=1` + token (PROTOCOL.md, HIGH). Token is
 * scraped from the reservations page when found; the write engine's
 * GetRandToken fallback covers pages without a hidden token. When no
 * reservations page could be identified at all, a token still has to
 * come from somewhere real — the DHCP server page is tried as a form
 * page — otherwise nothing is sent.
 */
private fun RouterClient.PanelSession.addReservationLocked(
    dhcpPage: PanelPage?,
    mac: String,
    ip: String,
): WriteResult {
    val tokenPage = dhcpPage ?: run {
        ensureDiscovered()
        candidatesFor(DHCP_SERVER_KEYWORDS, DHCP_SERVER_STATIC)
            .firstNotNullOfOrNull { fetchPage(it) }
    } ?: return WriteResult.Unavailable(
        "FiberDeck could not find a DHCP form page to take a write token " +
            "from, so the fixed IP reservation was not sent.",
    )
    val outcome = postWrite(
        page = tokenPage,
        kind = CgiKind.ADD,
        xPath = DHCP_STATIC_COLLECTION,
        fields = listOf("Yiaddr" to ip, "Chaddr" to mac, "Enable" to "1"),
        actionPathOverride = "/add.cgi",
        includeRequestFile = false,
    )
    if (outcome.tokenMissing) {
        return WriteResult.Unavailable(
            "The router did not provide a write token, so the fixed IP " +
                "reservation was not sent.",
        )
    }
    if (outcome.code == 403) {
        return WriteResult.Failed(
            "The router rejected the fixed IP reservation (HTTP 403 — " +
                "token or session).",
        )
    }
    val readBackPage = dhcpPage?.let { readBack(it.path) }
        ?: try {
            findDhcpStaticPage().page
        } catch (_: RouterException.SessionExpired) {
            null
        }
    if (readBackPage == null) {
        return unconfirmedAfterPost(outcome, "fixed IP reservation")
    }
    val after = DeviceControlParse.parseReservations(readBackPage)
    val present = after.any {
        PanelWrite.macEquals(it.macAddress, mac) && it.ipAddress == ip
    }
    return if (present) {
        WriteResult.Confirmed(
            "$ip is reserved for $mac (read back from the router). The " +
                "device gets this address at its next DHCP renewal or " +
                "reconnect.",
        )
    } else {
        WriteResult.Failed(
            "The router did not keep a reservation of $ip for $mac. " +
                "The address may be outside its DHCP pool or already in use.",
        )
    }
}

suspend fun RouterClient.editDhcpReservation(
    reservation: DhcpReservation,
    newIp: String,
): WriteResult = withPanelSession { session ->
    val dhcpFound = session.findDhcpStaticPage()
    val page = dhcpFound.page
        ?: return@withPanelSession WriteResult.Unavailable(dhcpFound.unavailableReason!!)
    val domain = reservation.domain
        ?: return@withPanelSession WriteResult.Unavailable(
            "This reservation has no identifiable instance path on this " +
                "firmware, so FiberDeck cannot edit it safely.",
        )
    val lan = session.readLanConfig(page)
    PanelWrite.validateFixedIp(newIp, lan.gatewayIp, lan.effectiveSubnetMask)?.let {
        return@withPanelSession WriteResult.Failed(it)
    }
    val existing = DeviceControlParse.parseReservations(page)
    DeviceControlParse.reservationConflict(
        existing, reservation.macAddress, newIp, ignoreDomain = domain,
    )?.let { return@withPanelSession WriteResult.Failed(it) }

    val signatureFields = page.rows
        .filter { it.domain?.contains("DHCPStaticAddress", true) == true }
        .flatMap { it.fields.keys }
        .toSet()
    val ipField = PanelWrite.identifyField(page, signatureFields, "Yiaddr", "IpAddr", "IP")
        ?: "Yiaddr"
    val macField = PanelWrite.identifyField(page, signatureFields, "Chaddr", "Mac")
        ?: "Chaddr"
    val outcome = session.postWrite(
        page = page,
        kind = CgiKind.SET,
        xPath = domain,
        fields = listOf(
            ipField to newIp,
            macField to reservation.macAddress,
            "Enable" to "1",
        ),
    )
    if (outcome.tokenMissing) {
        return@withPanelSession WriteResult.Unavailable(
            "The router did not provide a write token, so the edit was not sent.",
        )
    }
    if (outcome.code == 403) {
        return@withPanelSession WriteResult.Failed(
            "The router rejected the reservation edit (HTTP 403 — token or session).",
        )
    }
    val readBackPage = session.readBack(page.path)
        ?: return@withPanelSession unconfirmedAfterPost(outcome, "fixed IP edit")
    val after = DeviceControlParse.parseReservations(readBackPage)
    val present = after.any {
        PanelWrite.macEquals(it.macAddress, reservation.macAddress) &&
            it.ipAddress == newIp
    }
    if (present) {
        WriteResult.Confirmed(
            "Fixed IP changed to $newIp for ${reservation.macAddress} " +
                "(read back from the router). It applies at the device's " +
                "next DHCP renewal or reconnect.",
        )
    } else {
        WriteResult.Failed(
            "The router did not keep the edited reservation ($newIp). " +
                "Check the current reservation list.",
        )
    }
}

suspend fun RouterClient.deleteDhcpReservation(
    reservation: DhcpReservation,
): WriteResult = withPanelSession { session ->
    val dhcpFound = session.findDhcpStaticPage()
    val page = dhcpFound.page
        ?: return@withPanelSession WriteResult.Unavailable(dhcpFound.unavailableReason!!)
    val domain = reservation.domain
        ?: return@withPanelSession WriteResult.Unavailable(
            "This reservation has no identifiable instance path on this " +
                "firmware, so FiberDeck cannot delete it safely.",
        )
    val existing = DeviceControlParse.parseReservations(page)
    if (existing.none { it.domain == domain }) {
        return@withPanelSession WriteResult.Confirmed(
            "That reservation is already gone (read from the router).",
        )
    }
    val outcome = session.postWrite(page, CgiKind.DEL, domain)
    if (outcome.tokenMissing) {
        return@withPanelSession WriteResult.Unavailable(
            "The router did not provide a write token, so nothing was sent.",
        )
    }
    if (outcome.code == 403) {
        return@withPanelSession WriteResult.Failed(
            "The router rejected the reservation delete (HTTP 403 — token or session).",
        )
    }
    val readBackPage = session.readBack(page.path)
        ?: return@withPanelSession unconfirmedAfterPost(outcome, "fixed IP delete")
    val after = DeviceControlParse.parseReservations(readBackPage)
    if (after.none { it.domain == domain }) {
        WriteResult.Confirmed(
            "Reservation ${reservation.ipAddress} for " +
                "${reservation.macAddress} was deleted (read back from " +
                "the router). The device returns to a dynamic address " +
                "at its next renewal.",
        )
    } else {
        WriteResult.Failed("The router kept that reservation; it was not deleted.")
    }
}

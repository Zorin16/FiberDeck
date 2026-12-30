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

private val DHCP_STATIC_KEYWORDS = listOf("dhcpstatic", "staticip", "dhcp_static", "staticaddress", "dhcp", "lanhostconfig", "lanconfig")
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
    var candidates = if (known != null) {
        listOf(known)
    } else {
        candidatesFor(keywords, static).distinct().take(8)
    }
    var index = 0
    while (index < candidates.size) {
        val path = candidates[index++]
        val page = fetchPage(path) ?: continue
        sawPage = true
        if (identify(page)) {
            identifiedPages[featureName] = path
            return FoundPage(page, null)
        }
        if (hint == null) hint = rejectedHint(page)
        if (path == known) {
            // A cached page that no longer identifies itself was
            // misidentified by an older build (e.g. wlaninfo cached
            // as WLAN Basic): evict it and try the real candidates
            // instead of being stuck on it forever (v1.9.0).
            identifiedPages.remove(featureName)
            candidates = candidates + candidatesFor(keywords, static)
                .distinct().filter { it != known }.take(4)
        }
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
        macFound.page?.let { session.recordRecipePage("macfilter", it) }
        ipFound.page?.let { session.recordRecipePage("ipincoming", it) }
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

// ---- page-recipe write executor (v1.7.0) -------------------------------------
//
// Writes are built from the page's own submit recipe (PanelRecipe),
// never guessed: action template + addParameter fields parsed from the
// page JS, confidence-gated before anything is sent. Each write
// refetches the page first — the hidden write token can rotate per
// page load, so reusing one token for add+enable (pre-v1.7.0) could
// silently neuter the second write.

internal sealed interface RecipeOutcome {
    /** Gate held: nothing was sent; [reason] names the missing pieces. */
    data class Gate(val reason: String) : RecipeOutcome

    data class Posted(
        val outcome: RouterClient.PostOutcome,
        val recipe: SubmitRecipe,
    ) : RecipeOutcome
}

internal fun RouterClient.PanelSession.recordRecipePage(
    label: String,
    page: PanelPage,
) = recordRecipeSummary(label, page)

/**
 * Executes one recipe-proven write at [stage]. [desired] maps a field
 * name to the value FiberDeck wants; other recipe parameters fall
 * back to the page control's current value or the JS literal, exactly
 * as the browser would submit them. [requiredFieldParts] must be
 * present among recipe fields or the gate holds.
 */
internal fun RouterClient.PanelSession.executeRecipeWrite(
    label: String,
    pagePath: String,
    stage: String,
    kind: CgiKind,
    recipeParts: Array<String>,
    vars: Map<String, String> = emptyMap(),
    requiredFieldParts: Array<String> = emptyArray(),
    desired: (String) -> String? = { null },
): RecipeOutcome {
    val page = try {
        fetchPage(pagePath)
    } catch (_: RouterException.SessionExpired) {
        null
    } ?: return RecipeOutcome.Gate(
        "Stage $stage: the $label page could not be reloaded before " +
            "the write (session may have expired), so nothing was sent. " +
            "Refresh and try once more.",
    )
    recordRecipePage(label, page)
    val recipes = PanelRecipe.parseSubmitRecipes(page.html)
    val recipe = PanelRecipe.recipeFor(recipes, kind, *recipeParts)
        ?: return RecipeOutcome.Gate(
            "Stage $stage: FiberDeck could not prove the $label " +
                "${kind.name.lowercase()} submit from the page's own " +
                "JavaScript, so nothing was sent. Send the diagnostics " +
                "report (Settings → Diagnostics → Send to Muse) so the " +
                "page recipe can be read exactly.",
        )
    val missing = recipe.missingPieces(
        requireParameters = kind != CgiKind.DEL,
    ).toMutableList()
    // Any one of the required field spellings proves the field.
    if (requiredFieldParts.isNotEmpty() &&
        requiredFieldParts.none { recipe.hasField(it) }
    ) {
        missing += "${requiredFieldParts.joinToString("/")} field"
    }
    val rawAction = recipe.resolveAction(vars)
    if (rawAction == null) {
        missing += "action variables ${recipe.placeholders.joinToString("/")}"
    }
    if (missing.isNotEmpty() || rawAction == null) {
        return RecipeOutcome.Gate(
            "Stage $stage: the $label page recipe is incomplete " +
                "(missing: ${missing.distinct().joinToString(", ")}), so " +
                "nothing was sent. Send the diagnostics report " +
                "(Settings → Diagnostics → Send to Muse).",
        )
    }
    val controls = PanelRecipe.parseControls(page.html)
    val xFields = mutableListOf<Pair<String, String>>()
    val yFields = mutableListOf<Pair<String, String>>()
    var tokenField = "X_HW_Token"
    for (param in recipe.parameters) {
        if (param.isToken) {
            tokenField = param.field
            continue
        }
        val value = desired(param.field)
            ?: param.controlId?.let { id ->
                controls.firstOrNull {
                    it.key.equals(id, ignoreCase = true)
                }?.currentValue
            }
            ?: param.literalValue
            ?: continue
        if (param.prefix.equals("y", true)) {
            yFields += param.field to value
        } else {
            xFields += param.field to value
        }
    }
    recordWriteResult(
        "$label $stage recipe fn=${recipe.functionName} kind=$kind " +
            "fields=[${(xFields + yFields).joinToString(",") { it.first }}]",
    )
    val outcome = postWrite(
        page = page,
        kind = kind,
        xPath = recipe.xPathTemplate.orEmpty(),
        fields = xFields,
        yFields = yFields,
        tokenField = tokenField,
        rawAction = rawAction,
    )
    return RecipeOutcome.Posted(outcome, recipe)
}

/** Exact stage failure from a posted write, or null when it posted OK. */
internal fun stageFailure(
    stage: String,
    outcome: RouterClient.PostOutcome,
): WriteResult? = when {
    outcome.tokenMissing -> WriteResult.Unavailable(
        "Stage $stage: the router did not provide a write token, so " +
            "nothing was sent.",
    )
    outcome.code == 403 -> WriteResult.Failed(
        "Stage $stage: the router rejected the write (HTTP 403 — " +
            "token or session). Nothing was confirmed changed.",
    )
    outcome.ioError -> WriteResult.Failed(
        "Stage $stage: the connection dropped while sending. Refresh " +
            "and check the current state before trying again.",
    )
    outcome.sessionExpired -> WriteResult.Failed(
        "Stage $stage: the router session expired during the write. " +
            "Refresh and check the current state before trying again.",
    )
    else -> null
}

/** Blacklist option value from the page's own select/controls. */
internal fun blacklistValue(page: PanelPage): String? =
    page.selectOptions["blacklist"]
        ?: PanelRecipe.parseControls(page.html)
            .flatMap { it.options }
            .firstOrNull { it.label.contains("black", true) }?.value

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
    recordRecipePage("macfilter", page)
    if (state.isEffectivelyBlocked(mac)) {
        return WriteResult.Confirmed(
            "This device is already effectively blocked: listed, " +
                "filter on, blacklist (read from the router). It " +
                "should be disconnected from Wi-Fi.",
        )
    }
    // Whitelist mode would allow only listed devices — activating
    // without a proven mode switch could kick everything else.
    val blacklist = blacklistValue(page)
    if (state.mode == FilterMode.WHITELIST && blacklist == null) {
        return WriteResult.Unavailable(
            "Stage set-blacklist: the WLAN MAC filter is in whitelist " +
                "mode and the page does not expose a blacklist option " +
                "FiberDeck can prove, so nothing was changed. Switch " +
                "the mode in the router panel first — note switching " +
                "mode may clear existing entries.",
        )
    }

    // Stage 1: add the entry if absent, via the page's own recipe.
    if (state.entryFor(mac) == null) {
        val ssidValue = ssidIndexValue(state, ssid)
        when (val result = executeRecipeWrite(
            label = "macfilter",
            pagePath = page.path,
            stage = "add-entry",
            kind = CgiKind.ADD,
            recipeParts = arrayOf("MacFilter", "MAC", "Filter"),
            requiredFieldParts = arrayOf("mac"),
            desired = { field ->
                when {
                    field.contains("mac", true) -> mac
                    field.contains("ssid", true) -> ssidValue
                    field.contains("enable", true) -> "1"
                    else -> null
                }
            },
        )) {
            is RecipeOutcome.Gate -> return WriteResult.Unavailable(result.reason)
            is RecipeOutcome.Posted ->
                stageFailure("add-entry", result.outcome)?.let { return it }
        }
        val afterAdd = readBack(page.path)?.let {
            DeviceControlParse.parseMacFilter(it)
        } ?: return WriteResult.SentButUnconfirmed(
            "Stage add-entry was sent, but the page could not be read " +
                "back. Refresh and check the current state.",
        )
        recordWriteResult(
            "macBlock add-entry read-back: listed=${afterAdd.isListed(mac)} " +
                "enabled=${afterAdd.enabled} mode=${afterAdd.mode}",
        )
        if (!afterAdd.isListed(mac)) {
            return WriteResult.Failed(
                "Stage add-entry: the router did not keep the MAC " +
                    "filter entry. The device is not blocked. Send " +
                    "the diagnostics report if this repeats.",
            )
        }
        if (afterAdd.isEffectivelyBlocked(mac)) {
            return WriteResult.Confirmed(
                "Blocked and confirmed by read-back: listed, filter " +
                    "on, blacklist. The device should disconnect " +
                    "from Wi-Fi (LAN cable would still work).",
            )
        }
    }

    // Stage 2: enable + blacklist via the page's config recipe, on a
    // freshly fetched page (fresh token). This is the step that
    // silently failed pre-v1.7.0, leaving a listed-but-off entry.
    when (val result = executeRecipeWrite(
        label = "macfilter",
        pagePath = page.path,
        stage = "enable-filter",
        kind = CgiKind.SET,
        recipeParts = arrayOf("Enable", "Mode", "Policy", "Right", "MacFilter"),
        desired = { field ->
            when {
                field.contains("mode", true) ||
                    field.contains("policy", true) -> blacklist
                field.contains("enable", true) ||
                    field.contains("right", true) -> "1"
                field.contains("mac", true) -> mac
                field.contains("ssid", true) -> ssidIndexValue(state, ssid)
                else -> null
            }
        },
    )) {
        is RecipeOutcome.Gate -> return WriteResult.Unavailable(
            result.reason + " The entry stays listed but inactive " +
                "until the filter is turned on.",
        )
        is RecipeOutcome.Posted ->
            stageFailure("enable-filter", result.outcome)?.let { return it }
    }
    val after = readBack(page.path)?.let {
        DeviceControlParse.parseMacFilter(it)
    } ?: return WriteResult.SentButUnconfirmed(
        "Stage enable-filter was sent, but the page could not be " +
            "read back. Refresh and check the current state.",
    )
    recordWriteResult(
        "macBlock enable-filter read-back: listed=${after.isListed(mac)} " +
            "enabled=${after.enabled} mode=${after.mode}",
    )
    return when {
        after.isEffectivelyBlocked(mac) -> WriteResult.Confirmed(
            "Block activated and confirmed by read-back: listed, " +
                "filter on, blacklist. The device should disconnect " +
                "from Wi-Fi (LAN cable would still work).",
        )
        !after.isListed(mac) -> WriteResult.Failed(
            "Stage enable-filter: the entry is no longer listed after " +
                "the write, so the device is not blocked.",
        )
        after.enabled == false -> WriteResult.Failed(
            "Stage enable-filter: read-back still shows the MAC " +
                "filter off, so the device is listed but NOT " +
                "disconnected. Send the diagnostics report " +
                "(Settings → Diagnostics → Send to Muse) — it now " +
                "carries the page recipe and this write log.",
        )
        after.mode == FilterMode.WHITELIST -> WriteResult.Failed(
            "Stage set-blacklist: read-back still shows whitelist " +
                "mode, which allows listed devices. The device is " +
                "NOT blocked.",
        )
        else -> WriteResult.SentButUnconfirmed(
            "The entry is listed (read back), but filter on/off or " +
                "blacklist mode could not be read on this firmware. " +
                "Confirm the device actually disconnects from Wi-Fi.",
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
    recordRecipePage("macfilter", page)
    val entry = state.entryFor(mac)
        ?: return WriteResult.Confirmed("This device is not in the WLAN MAC filter list.")
    val domain = entry.domain
        ?: return WriteResult.Unavailable(
            "Stage remove-entry: the MAC filter entry has no " +
                "identifiable instance path on this firmware, so " +
                "FiberDeck cannot delete it safely. Remove it in " +
                "the router panel, or send the diagnostics report.",
        )
    val vars = mapOf(
        "domain" to domain,
        "Domain" to domain,
        "instId" to domain,
        "instance" to domain,
        "index" to domain.substringAfterLast('.'),
        "idx" to domain.substringAfterLast('.'),
        "mac" to mac,
        "MacAddr" to mac,
        "MACAddress" to mac,
    )
    when (val result = executeRecipeWrite(
        label = "macfilter",
        pagePath = page.path,
        stage = "remove-entry",
        kind = CgiKind.DEL,
        recipeParts = arrayOf("MacFilter", "MAC", "Filter", "Delete", "Del"),
        vars = vars,
        desired = { field ->
            if (field.contains("mac", true)) mac else null
        },
    )) {
        is RecipeOutcome.Gate -> return WriteResult.Unavailable(result.reason)
        is RecipeOutcome.Posted ->
            stageFailure("remove-entry", result.outcome)?.let { return it }
    }
    val after = readBack(page.path)?.let {
        DeviceControlParse.parseMacFilter(it)
    } ?: return WriteResult.SentButUnconfirmed(
        "Stage remove-entry was sent, but the page could not be read " +
            "back. Refresh and check the current state.",
    )
    recordWriteResult(
        "macUnblock remove-entry read-back: entryGone=${!after.isListed(mac)}",
    )
    return if (!after.isListed(mac)) {
        WriteResult.Confirmed(
            "Removed from the WLAN MAC filter list (confirmed by " +
                "read-back). It can join Wi-Fi again; it may need " +
                "to reconnect manually.",
        )
    } else {
        WriteResult.Failed(
            "Stage remove-entry: read-back shows the entry is still " +
                "listed, so it was not removed. Send the diagnostics " +
                "report (Settings → Diagnostics → Send to Muse).",
        )
    }
}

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
    if (ipState.isEffectivelyBlocked(targetIp)) {
        return WriteResult.Confirmed(
            "Internet is already effectively blocked for this device: " +
                "rule in place and filter on (read from the router). " +
                "It stays connected to the home network.",
        )
    }
    // A rule may already exist with the filter off/unreadable: then only
    // the enable toggle is needed, never a duplicate rule.
    val existingRule = ipState.ruleForIp(targetIp)
    // Reservation is best-effort (v2.2.0): this firmware exposes no
    // DHCP form page, so hard-blocking on it made internet-block
    // impossible. Warn and proceed — the rule follows the current IP.
    var reservationWarning = ""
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
            else -> {
                reservationWarning =
                    " Note: no fixed IP reservation could be made on " +
                    "this firmware (" + reservationResult.message +
                    "), so the rule follows the device's current " +
                    "address $targetIp; if the router later gives it " +
                    "a different address, re-apply the block."
                recordWriteResult(
                    "ipBlock reservation unavailable; proceeding " +
                        "without reservation",
                )
            }
        }
    }

    // Step 2: add the rule via the page's own recipe (complete
    // stFilterIn fields), skipped when a rule already exists.
    recordRecipePage("ipincoming", ipPage)
    if (existingRule == null) {
        val ruleFields = DeviceControlParse.buildIpRuleFields(
            ipPage, ipState, targetIp,
        )?.toMap().orEmpty()
        when (val result = executeRecipeWrite(
            label = "ipincoming",
            pagePath = ipPage.path,
            stage = "add-rule",
            kind = CgiKind.ADD,
            recipeParts = arrayOf("IpFilter", "FilterIn", "SourceIP", "Filter"),
            requiredFieldParts = arrayOf("SourceIP", "LanStart", "StartIp"),
            desired = { field ->
                ruleFields.entries.firstOrNull {
                    it.key.equals(field, true)
                }?.value ?: when {
                    field.contains("SourceIP", true) ||
                        field.contains("LanStart", true) ||
                        field.contains("LanEnd", true) -> targetIp
                    field.contains("enable", true) -> "1"
                    else -> null
                }
            },
        )) {
            is RecipeOutcome.Gate -> return WriteResult.Unavailable(
                result.reason + " The fixed IP reservation stays.",
            )
            is RecipeOutcome.Posted ->
                stageFailure("add-rule", result.outcome)?.let { return it }
        }
        val afterAdd = readBack(ipPage.path)?.let {
            DeviceControlParse.parseIpFilter(it)
        } ?: return WriteResult.SentButUnconfirmed(
            "Stage add-rule was sent, but the page could not be read back.",
        )
        recordWriteResult(
            "ipBlock add-rule read-back: rule=${afterAdd.ruleForIp(targetIp) != null} " +
                "enabled=${afterAdd.enabled} mode=${afterAdd.mode}",
        )
        if (afterAdd.ruleForIp(targetIp) == null) {
            return WriteResult.Failed(
                "Stage add-rule: the router did not keep an IP filter " +
                    "rule for this device. Internet is not blocked. " +
                    "Send the diagnostics report if this repeats.",
            )
        }
        if (afterAdd.isEffectivelyBlocked(targetIp)) {
            return WriteResult.Confirmed(
                "Internet block confirmed by read-back: rule in " +
                    "place and filter on. The device stays connected " +
                    "to Wi-Fi/LAN but should have no internet." +
                    reservationWarning,
            )
        }
    }

    // Step 3: enable + blacklist policy via the page config recipe on
    // a fresh page/token. Fallback: the one verified toggle endpoint
    // (html/security/set.cgi, x.IpFilterInRight) when the page JS
    // recipe cannot be proven — logged either way.
    val blacklist = blacklistValue(ipPage)
    val toggleField =
        if (ipState.outgoing == true) "IpFilterOutRight" else "IpFilterInRight"
    when (val result = executeRecipeWrite(
        label = "ipincoming",
        pagePath = ipPage.path,
        stage = "enable-filter",
        kind = CgiKind.SET,
        recipeParts = arrayOf(
            "IpFilterInRight", "IpFilterOutRight", "Right", "Policy",
            "Enable", "IpFilter",
        ),
        desired = { field ->
            when {
                field.contains("policy", true) ||
                    field.contains("mode", true) -> blacklist
                field.contains("right", true) ||
                    field.contains("enable", true) -> "1"
                else -> null
            }
        },
    )) {
        is RecipeOutcome.Gate -> {
            recordWriteResult(
                "ipincoming enable-filter recipe gate; verified toggle fallback",
            )
            val fresh = try {
                fetchPage(ipPage.path)
            } catch (_: RouterException.SessionExpired) {
                null
            } ?: return WriteResult.Unavailable(result.reason)
            val fields = mutableListOf(toggleField to "1")
            val policyField = PanelWrite.identifyField(
                fresh,
                DeviceControlParse.configRow(
                    fresh, "X_HW_Security", "IpFilter", "IPFilter",
                )?.fields?.keys.orEmpty(),
                "IpFilterInPolicy", "IpFilterOutPolicy", "Policy",
            )
            if (policyField != null && blacklist != null) {
                fields += policyField to blacklist
            }
            val outcome = postWrite(
                page = fresh,
                kind = CgiKind.SET,
                xPath = ipState.configDomain ?: SECURITY_OBJECT,
                fields = fields,
                actionPathOverride = "/html/security/set.cgi",
            )
            stageFailure("enable-filter", outcome)?.let { return it }
        }
        is RecipeOutcome.Posted ->
            stageFailure("enable-filter", result.outcome)?.let { return it }
    }
    val after = readBack(ipPage.path)?.let {
        DeviceControlParse.parseIpFilter(it)
    } ?: return WriteResult.SentButUnconfirmed(
        "Stage enable-filter was sent, but the page could not be read back.",
    )
    recordWriteResult(
        "ipBlock enable-filter read-back: rule=${after.ruleForIp(targetIp) != null} " +
            "enabled=${after.enabled} mode=${after.mode} rules=${after.rules.size}",
    )
    return when {
        after.isEffectivelyBlocked(targetIp) -> WriteResult.Confirmed(
            "Internet block activated and confirmed by read-back: " +
                "rule in place and filter on. The device stays " +
                "connected to Wi-Fi/LAN but should have no internet. " +
                "Confirm on the device that internet actually stops." +
                reservationWarning,
        )
        after.ruleForIp(targetIp) == null -> WriteResult.Failed(
            "Stage enable-filter: the rule is no longer listed after " +
                "the write, so internet is not blocked.",
        )
        after.enabled == false -> WriteResult.Failed(
            "Stage enable-filter: read-back still shows the IP " +
                "filter off, so the rule is listed but internet is " +
                "NOT blocked. Send the diagnostics report " +
                "(Settings → Diagnostics → Send to Muse).",
        )
        else -> WriteResult.SentButUnconfirmed(
            "The rule is listed (read back), but the filter on/off " +
                "state could not be read. Confirm on the device " +
                "whether internet actually stops.",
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
    recordRecipePage("ipincoming", ipPage)
    for (rule in rules) {
        val domain = rule.domain
            ?: return WriteResult.Unavailable(
                "Stage remove-rule: the IP filter rule has no " +
                    "identifiable instance path, so FiberDeck cannot " +
                    "delete it safely. Remove it in the router panel.",
            )
        val vars = mapOf(
            "domain" to domain,
            "Domain" to domain,
            "instId" to domain,
            "instance" to domain,
            "index" to domain.substringAfterLast('.'),
            "idx" to domain.substringAfterLast('.'),
        )
        when (val result = executeRecipeWrite(
            label = "ipincoming",
            pagePath = ipPage.path,
            stage = "remove-rule",
            kind = CgiKind.DEL,
            recipeParts = arrayOf("IpFilter", "FilterIn", "Filter", "Delete", "Del"),
            vars = vars,
        )) {
            is RecipeOutcome.Gate -> return WriteResult.Unavailable(result.reason)
            is RecipeOutcome.Posted ->
                stageFailure("remove-rule", result.outcome)?.let { return it }
        }
    }
    val after = readBack(ipPage.path)?.let {
        DeviceControlParse.parseIpFilter(it)
    } ?: return WriteResult.SentButUnconfirmed(
        "Stage remove-rule was sent, but the page could not be read back.",
    )
    val stillBlocked = after.rules.any { rule ->
        targetIps.any { rule.isExactIpRule(it) }
    }
    recordWriteResult("ipUnblock remove-rule read-back: ruleGone=${!stillBlocked}")
    return if (!stillBlocked) {
        WriteResult.Confirmed(
            "The IP filter rule was removed (confirmed by " +
                "read-back). Internet should work again for this " +
                "device. Its fixed IP reservation was left in place.",
        )
    } else {
        WriteResult.Failed(
            "Stage remove-rule: read-back shows the rule is still " +
                "listed, so internet is still blocked. Send the " +
                "diagnostics report (Settings → Diagnostics → " +
                "Send to Muse).",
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

package app.fiberdeck.router

import android.util.Base64

/**
 * Batch 3 operations on [RouterClient]: Wi-Fi control, guest SSID,
 * channel/advanced settings, parental/schedule detection, reboot, and
 * modify-login-password.
 *
 * Discovery-driven vs hard-coded (see PROTOCOL.md §4):
 *  - WLAN basic/advanced, parental, system-tools and modify-password
 *    pages are found from menu links (ranked by keyword) plus static
 *    firmware-family guesses, and only used when they identify
 *    themselves (WifiControl). Write fields come from each page's own
 *    JS; unidentifiable fields mean [WriteResult.Unavailable], never a
 *    guessed write.
 *  - Documented tree paths are used only as fallbacks anchored in
 *    discovered data: password object = discovered SSID domain +
 *    `PreSharedKey.1` (HIGH), radio object = LANDevice.1 when the page
 *    names a WlanEnable field (MEDIUM), reboot object =
 *    `…X_HW_DEBUG.SMP.DM.ResetBoard` (HIGH) with the token scraped
 *    from the system-tools page (or another identified form page).
 *  - Every write is read back. SSID/password/radio changes drop this
 *    phone off Wi-Fi, so read-back may be impossible; that yields an
 *    honest [WriteResult.SentButUnconfirmed] with rejoin guidance,
 *    never a claimed success. A write POST is never resent.
 *  - The Wi-Fi PreSharedKey and login passwords are never logged or
 *    persisted here; they exist only in memory for the write itself.
 */

data class WifiLoadState(
    val wlan: PageResult<WlanState>,
    val parental: PageResult<ParentalState>,
)

data class RouterActionsState(
    val rebootAvailable: Boolean,
    val rebootReason: String?,
    val loginPasswordAvailable: Boolean,
    val loginPasswordReason: String?,
)

sealed interface RebootResult {
    /** Reboot POST sent exactly once; caller polls for the panel's return. */
    data object Sent : RebootResult
    data class Unavailable(val reason: String) : RebootResult
    data class Failed(val reason: String) : RebootResult
}

// ---- candidate pages ---------------------------------------------------------
// Static entries are firmware-family guesses tried after discovered menu
// links; a page is only used when it identifies itself, so a wrong guess
// degrades to Unavailable.

private val WLAN_BASIC_KEYWORDS = listOf(
    "wlanbasic", "wlan_basic", "basicwlan", "wlanconfig", "wlan", "wifi", "ssid",
)
private val WLAN_BASIC_STATIC = listOf(
    "/html/bbsp/wlanbasic/wlanbasic.asp",
    "/html/wlan/wlanbasic.asp",
    "/html/bbsp/wlan/wlanbasic.asp",
    "/html/wlan/basic.asp",
    "/html/bbsp/wlanbasic/basic.asp",
    "/html/wlanbasic/wlanbasic.asp",
    "/html/wlanbasic.asp",
    "/html/wlan/wlan.asp",
    "/html/bbsp/wlanbasic.asp",
    "/html/amp/wlanbasic/wlanbasic.asp",
    "/html/amp/wlan/wlanbasic.asp",
    "/html/ssmp/wlanbasic/wlanbasic.asp",
    "/html/security/wlanbasic.asp",
    "/html/management/wlanbasic.asp",
    "/html/amp/wlanbasic.asp",
    "/html/wlan/wlanbasicconfig.asp",
    "/html/bbsp/wlanbasic/wlanbasicconfig.asp",
)

private val WLAN_ADVANCED_KEYWORDS = listOf(
    "wlanadvanced", "advancedwlan", "wlanadv", "wlan", "wifi",
)
private val WLAN_ADVANCED_STATIC = listOf(
    "/html/bbsp/wlanadvanced/wlanadvanced.asp",
    "/html/wlan/wlanadvanced.asp",
    "/html/bbsp/wlan/wlanadvanced.asp",
    "/html/wlan/advanced.asp",
    "/html/wlanadvanced/wlanadvanced.asp",
    "/html/wlanadvanced.asp",
    "/html/bbsp/wlanadvanced.asp",
    "/html/amp/wlanadvanced/wlanadvanced.asp",
    "/html/amp/wlan/wlanadvanced.asp",
    "/html/ssmp/wlanadvanced/wlanadvanced.asp",
    "/html/security/wlanadvanced.asp",
    "/html/amp/wlanadvanced.asp",
)

private val PARENTAL_KEYWORDS = listOf(
    "parental", "urlfilter", "url_filter", "wifischedule", "schedule",
)
private val PARENTAL_STATIC = listOf(
    "/html/security/parentalcontrol.asp",
    "/html/bbsp/parental/parentalcontrol.asp",
    "/html/security/urlfilter.asp",
    "/html/bbsp/urlfilter/urlfilter.asp",
    "/html/parentalcontrol.asp",
    "/html/security/parental.asp",
)

private val SYSTEM_TOOLS_KEYWORDS = listOf(
    "reset", "reboot", "restart", "systemtools", "maintain", "management",
)
private val SYSTEM_TOOLS_STATIC = listOf(
    "/html/management/reset.asp",
    "/html/ssmp/management/reset.asp",
    "/html/system/reset.asp",
    "/html/management/reboot.asp",
    "/html/ssmp/reset/reset.asp",
    "/html/management/systemtools.asp",
    "/html/reset.asp",
    "/html/management/restart.asp",
    "/html/ssmp/management/restart.asp",
    "/html/amp/management/reset.asp",
    "/html/management/maintain.asp",
    "/html/ssmp/management/maintain.asp",
    "/html/system/systemtools.asp",
)

private val LOGIN_PASSWORD_KEYWORDS = listOf(
    "modifypassword", "changepassword", "modifylogin", "password", "account",
)
private val LOGIN_PASSWORD_STATIC = listOf(
    "/html/management/modifypassword.asp",
    "/html/ssmp/management/modifypassword.asp",
    "/html/system/modifypassword.asp",
    "/html/ssmp/modifypassword/modifypassword.asp",
    "/html/management/changepassword.asp",
    "/html/modifypassword.asp",
    "/html/ssmp/modifypassword.asp",
    "/html/amp/management/modifypassword.asp",
    "/html/management/account.asp",
    "/html/ssmp/account/account.asp",
)

/** Discovered pages ranked by keyword priority, then static guesses. */
private fun RouterClient.PanelSession.rankedCandidates(
    keywords: List<String>,
    static: List<String>,
): List<String> {
    ensureDiscovered()
    val discovered = discoveredPages
        .mapNotNull { path ->
            val rank = keywords.indexOfFirst { path.contains(it, ignoreCase = true) }
            if (rank < 0) null else rank to path
        }
        .sortedBy { it.first }
        .map { it.second }
    // Menu-discovered first; guesses capped (probe-storm guard).
    // Negative-cached 404 paths are never re-probed (v2.2.0).
    val live = discovered.filterNot { isUnavailable(it) }
    return if (live.isNotEmpty()) live.distinct().take(6)
    else static.filterNot { isUnavailable(it) }.distinct().take(4)
}

private fun RouterClient.PanelSession.findWlanBasicPage(): FoundPage =
    findPage(
        emptyList(), rankedCandidates(WLAN_BASIC_KEYWORDS, WLAN_BASIC_STATIC),
        "WLAN basic",
        identify = { WifiControl.isWlanBasicPage(it) },
    )

private fun RouterClient.PanelSession.findWlanAdvancedPage(): FoundPage =
    findPage(
        emptyList(), rankedCandidates(WLAN_ADVANCED_KEYWORDS, WLAN_ADVANCED_STATIC),
        "WLAN advanced",
        identify = { WifiControl.isWlanAdvancedPage(it) },
    )

private fun RouterClient.PanelSession.findParentalPage(): FoundPage =
    findPage(
        emptyList(), rankedCandidates(PARENTAL_KEYWORDS, PARENTAL_STATIC),
        "parental control",
        identify = { WifiControl.isParentalPage(it) != null },
    )

private fun RouterClient.PanelSession.findSystemToolsPage(): FoundPage =
    findPage(
        emptyList(), rankedCandidates(SYSTEM_TOOLS_KEYWORDS, SYSTEM_TOOLS_STATIC),
        "system tools",
        identify = { WifiControl.isSystemToolsPage(it) },
    )

private fun RouterClient.PanelSession.findLoginPasswordPage(): FoundPage =
    findPage(
        emptyList(),
        rankedCandidates(LOGIN_PASSWORD_KEYWORDS, LOGIN_PASSWORD_STATIC),
        "modify login password",
        identify = { WifiControl.isLoginPasswordPage(it) },
    )

// ---- load state -----------------------------------------------------------------

suspend fun RouterClient.loadWifiState(): WifiLoadState =
    withPanelSession { session ->
        val basic = session.findWlanBasicPage()
        val advanced = session.findWlanAdvancedPage()
        val parental = session.findParentalPage()
        // Read-only status fallback (confirmed V1R006 wlaninfo.asp):
        // SSID/enable/channel/security display even when the config
        // page has not been identified in the menu yet.
        fun statusFallback(): WlanState? =
            session.candidatesFor(
                listOf("wlaninfo"),
                listOf("/html/status/wlaninfo.asp"),
            ).firstNotNullOfOrNull { path ->
                val (code, body) = runCatching { session.fetchRaw(path) }
                    .getOrNull() ?: return@firstNotNullOfOrNull null
                if (code !in 200..299) {
                    null
                } else {
                    WifiControl.parseWlanStatus(path, body)
                }
            }
        // Also fall back when config pages were found but parsed to
        // no SSID/radio values (misidentified or unreadable shape):
        // showing real status values beats an Unparsed dead end.
        val configState = if (basic.page != null || advanced.page != null) {
            WifiControl.parseWlanState(basic.page, advanced.page)
                .takeIf { it.ssids.isNotEmpty() || it.radioEnabled != null }
        } else {
            null
        }
        val statusState = if (configState == null) statusFallback() else null
        val wlan: PageResult<WlanState> = if (configState != null) {
            PageResult.Ok(configState)
        } else if (statusState != null) {
            PageResult.Ok(statusState)
        } else if (basic.page == null && advanced.page == null) {
            PageResult.Unavailable(
                basic.unavailableReason
                    ?: "This firmware does not expose WLAN settings pages " +
                    "to this account, or FiberDeck could not find them in " +
                    "the panel menu.",
            )
        } else {
            run {
                PageResult.Unparsed(
                    "A WLAN page loaded but FiberDeck could not read any " +
                        "SSID or radio state from it on this firmware yet, " +
                        "so it will not guess values or writes. Use the " +
                        "router panel (WLAN menu) until an on-device " +
                        "capture confirms the page format.",
                )
            }
        }
        WifiLoadState(
            wlan = wlan,
            parental = parental.page?.let { page ->
                PageResult.Ok(
                    WifiControl.parseParental(
                        page, WifiControl.isParentalPage(page)!!,
                    ),
                )
            } ?: PageResult.Unavailable(
                parental.unavailableReason
                    ?: "No parental control page was found.",
            ),
        )
    }

suspend fun RouterClient.loadRouterActionsState(): RouterActionsState =
    withPanelSession { session ->
        val tools = session.findSystemToolsPage()
        // Confirmed reset page counts even if identification is
        // inconclusive: reboot recipe/token come from that page.
        val resetPage = tools.page ?: runCatching {
            session.fetchPage("/html/management/reset.asp")
        }.getOrNull()
        val passwordPage = session.findLoginPasswordPage()
        val form = passwordPage.page?.let { WifiControl.parseLoginPasswordForm(it) }
        RouterActionsState(
            rebootAvailable = resetPage != null,
            rebootReason = if (resetPage != null) {
                null
            } else {
                "The system-tools page was not identified; reboot will " +
                    "fall back to a write token from another identified " +
                    "form page if one is available."
            },
            loginPasswordAvailable = form != null,
            loginPasswordReason = when {
                form != null -> null
                passwordPage.page != null ->
                    "A modify-password page was found, but FiberDeck " +
                        "could not identify its form fields or password " +
                        "encoding on this firmware, so it will not guess " +
                        "a write that could lock you out. Change the " +
                        "password in the router panel instead."
                else -> passwordPage.unavailableReason
            },
        )
    }

// ---- write execution helpers -------------------------------------------------------

private fun RouterClient.PanelSession.executePlan(
    page: PanelPage,
    plan: WritePlan,
): RouterClient.PostOutcome = postWrite(
    page = page,
    kind = plan.kind,
    xPath = plan.xPath,
    fields = plan.fields,
    yPath = plan.yPath,
    yFields = plan.yFields,
)

/** Token/403 outcomes mapped once; null means "proceed to read-back". */
private fun earlyWriteResult(
    outcome: RouterClient.PostOutcome,
    what: String,
): WriteResult? = when {
    outcome.tokenMissing -> WriteResult.Unavailable(
        "The router did not provide a write token for the $what page, " +
            "so nothing was sent.",
    )
    outcome.code == 403 -> WriteResult.Failed(
        "The router rejected the $what write (HTTP 403 — token or " +
            "session). Nothing was confirmed changed; reconnect and " +
            "try once more.",
    )
    else -> null
}

/**
 * Read-back after a Wi-Fi write. The radio retune briefly drops the
 * phone, so unreachable reads are retried a few times (reads are safe
 * to repeat; the write itself never is). Session expiry is not
 * retried here — the caller reports unconfirmed with guidance.
 */
private fun RouterClient.PanelSession.readBackWifi(path: String): PanelPage? {
    repeat(3) { attempt ->
        try {
            fetchPage(path)?.let { return it }
            return null
        } catch (_: RouterException.SessionExpired) {
            return null
        } catch (_: RouterException.Unreachable) {
            if (attempt < 2) Thread.sleep(2_000)
        }
    }
    return null
}

private fun disconnectGuidance(changes: SsidChanges, ssidLabel: String): String {
    val newName = changes.name
    return buildString {
        append("All Wi-Fi devices were disconnected by this change. ")
        if (newName != null) {
            append("Rejoin the Wi-Fi network \"$newName\"")
        } else {
            append("Rejoin $ssidLabel")
        }
        if (changes.password != null) {
            append(" with the new password")
        }
        append(", then refresh FiberDeck to verify the settings. ")
        append("Until this phone rejoins, FiberDeck cannot reach the router.")
    }
}

// ---- SSID edit -----------------------------------------------------------------------

suspend fun RouterClient.applySsidChanges(
    index: Int,
    changes: SsidChanges,
): WriteResult {
    WifiControl.validateSsidName(changes.name ?: "x")?.let {
        if (changes.name != null) return WriteResult.Failed(it)
    }
    changes.password?.let { password ->
        WifiControl.validateWifiPassword(password)?.let {
            return WriteResult.Failed(it)
        }
    }
    return withPanelSession { session ->
        val basic = session.findWlanBasicPage()
        val advanced = session.findWlanAdvancedPage()
        if (basic.page == null && advanced.page == null) {
            return@withPanelSession WriteResult.Unavailable(
                basic.unavailableReason
                    ?: "WLAN settings pages were not found on this firmware.",
            )
        }
        val wlan = WifiControl.parseWlanState(basic.page, advanced.page)
        val current = wlan.ssids.firstOrNull { it.index == index }
            ?: return@withPanelSession WriteResult.Unavailable(
                if (index == 2) {
                    "This firmware exposes only one SSID instance, so " +
                        "there is no guest/second Wi-Fi network to " +
                        "configure."
                } else {
                    "Wi-Fi network $index was not found in the router's " +
                        "WLAN settings."
                },
            )
        // Drop no-op fields so an unchanged value never drops clients.
        val effective = SsidChanges(
            name = changes.name?.takeIf { it != current.name },
            password = changes.password?.takeIf { it != current.password },
            enabled = changes.enabled?.takeIf { it != current.enabled },
            broadcast = changes.broadcast?.takeIf { it != current.broadcast },
        )
        if (effective.isEmpty) {
            return@withPanelSession WriteResult.Confirmed(
                "${current.label} already has exactly these settings " +
                    "(read from the router); nothing was sent.",
            )
        }
        // Write from the page that carries this SSID (basic preferred).
        val writePage = listOfNotNull(basic.page, advanced.page)
            .firstOrNull { page ->
                WifiControl.parseWlanState(page, null)
                    .ssids.any { it.index == index }
            } ?: basic.page ?: advanced.page!!
        val plan = when (val result = WifiControl.planSsidWrite(writePage, current, effective)) {
            is PlanResult.Unavailable ->
                return@withPanelSession WriteResult.Unavailable(result.reason)
            is PlanResult.Ok -> result.plan
        }
        val outcome = session.executePlan(writePage, plan)
        earlyWriteResult(outcome, "Wi-Fi settings")?.let {
            return@withPanelSession it
        }
        val readBackPage = session.readBackWifi(writePage.path)
        if (readBackPage == null) {
            return@withPanelSession WriteResult.SentButUnconfirmed(
                buildString {
                    append(
                        "The ${current.label} change was sent, but " +
                            "FiberDeck could not read it back to confirm.",
                    )
                    if (effective.disconnectsClients) {
                        append(' ')
                        append(disconnectGuidance(effective, current.label))
                    } else {
                        append(
                            " Refresh the Wi-Fi page and check the " +
                                "current settings before trying again.",
                        )
                    }
                },
            )
        }
        val after = WifiControl.parseWlanState(readBackPage, null)
            .ssids.firstOrNull { it.index == index }
        val verified = WifiControl.verifySsidChanges(after, effective, current.label)
        if (verified is WriteResult.Confirmed && effective.disconnectsClients) {
            WriteResult.Confirmed(
                verified.detail + " " +
                    disconnectGuidance(effective, current.label),
            )
        } else {
            verified
        }
    }
}

// ---- radio / channel / advanced ---------------------------------------------------------

suspend fun RouterClient.setRadioEnabled(enabled: Boolean): WriteResult =
    withPanelSession { session ->
        val basic = session.findWlanBasicPage()
        val advanced = session.findWlanAdvancedPage()
        if (basic.page == null && advanced.page == null) {
            return@withPanelSession WriteResult.Unavailable(
                basic.unavailableReason
                    ?: "WLAN settings pages were not found on this firmware.",
            )
        }
        val wlan = WifiControl.parseWlanState(basic.page, advanced.page)
        if (wlan.radioEnabled == enabled) {
            return@withPanelSession WriteResult.Confirmed(
                "Wi-Fi radio is already ${if (enabled) "on" else "off"} " +
                    "(read from the router); nothing was sent.",
            )
        }
        var unavailableReason: String? = null
        var writePage: PanelPage? = null
        var plan: WritePlan? = null
        for (page in listOfNotNull(basic.page, advanced.page)) {
            when (val result = WifiControl.planRadioWrite(page, enabled)) {
                is PlanResult.Ok -> {
                    writePage = page
                    plan = result.plan
                    break
                }
                is PlanResult.Unavailable -> unavailableReason = result.reason
            }
        }
        if (writePage == null || plan == null) {
            return@withPanelSession WriteResult.Unavailable(
                unavailableReason ?: "Radio switch not identified.",
            )
        }
        val outcome = session.executePlan(writePage, plan)
        earlyWriteResult(outcome, "Wi-Fi radio")?.let {
            return@withPanelSession it
        }
        val readBackPage = session.readBackWifi(writePage.path)
        val after = readBackPage?.let {
            WifiControl.parseWlanState(it, null).radioEnabled
        }
        when {
            after == enabled -> WriteResult.Confirmed(
                "Wi-Fi radio is now ${if (enabled) "on" else "off"} " +
                    "(read back from the router).",
            )
            readBackPage == null && !enabled -> WriteResult.SentButUnconfirmed(
                "The radio-off command was sent and this phone can no " +
                    "longer reach the router, which is expected if it " +
                    "applied. FiberDeck cannot confirm it over Wi-Fi, " +
                    "and cannot turn the radio back on from here — " +
                    "re-enable Wi-Fi from the router panel over a LAN " +
                    "cable or another device, or with the router's " +
                    "physical WLAN button if it has one.",
            )
            readBackPage == null -> WriteResult.SentButUnconfirmed(
                "The radio-on command was sent but could not be read " +
                    "back. Refresh and check the radio state.",
            )
            after == null -> WriteResult.SentButUnconfirmed(
                "The radio command was sent and the page read back, " +
                    "but the radio state is not readable on this " +
                    "firmware. Check whether Wi-Fi is " +
                    "${if (enabled) "available" else "gone"} on a device.",
            )
            else -> WriteResult.Failed(
                "The router kept the Wi-Fi radio " +
                    "${if (after) "on" else "off"} (read back from the " +
                    "router); the change did not apply.",
            )
        }
    }

suspend fun RouterClient.setWifiChannel(auto: Boolean, channel: Int?): WriteResult =
    withPanelSession { session ->
        val advanced = session.findWlanAdvancedPage()
        val basic = session.findWlanBasicPage()
        if (advanced.page == null && basic.page == null) {
            return@withPanelSession WriteResult.Unavailable(
                advanced.unavailableReason
                    ?: "WLAN settings pages were not found on this firmware.",
            )
        }
        val wlan = WifiControl.parseWlanState(basic.page, advanced.page)
        if (auto && wlan.autoChannel == true) {
            return@withPanelSession WriteResult.Confirmed(
                "Auto-channel is already on (read from the router); " +
                    "nothing was sent.",
            )
        }
        if (!auto && wlan.autoChannel == false && wlan.channel == channel) {
            return@withPanelSession WriteResult.Confirmed(
                "Wi-Fi is already fixed on channel $channel (read from " +
                    "the router); nothing was sent.",
            )
        }
        var unavailableReason: String? = null
        var writePage: PanelPage? = null
        var plan: WritePlan? = null
        for (page in listOfNotNull(advanced.page, basic.page)) {
            when (val result = WifiControl.planChannelWrite(page, wlan, auto, channel)) {
                is PlanResult.Ok -> {
                    writePage = page
                    plan = result.plan
                    break
                }
                is PlanResult.Unavailable -> unavailableReason = result.reason
            }
        }
        if (writePage == null || plan == null) {
            return@withPanelSession WriteResult.Unavailable(
                unavailableReason ?: "Channel controls not identified.",
            )
        }
        val outcome = session.executePlan(writePage, plan)
        earlyWriteResult(outcome, "Wi-Fi channel")?.let {
            return@withPanelSession it
        }
        val readBackPage = session.readBackWifi(writePage.path)
            ?: return@withPanelSession WriteResult.SentButUnconfirmed(
                "The channel change was sent, but FiberDeck could not " +
                    "read it back — the radio retune briefly drops " +
                    "Wi-Fi clients. Once this phone rejoins the " +
                    "network, refresh the Wi-Fi page to verify.",
            )
        val after = WifiControl.parseWlanState(
            if (writePage == advanced.page) null else readBackPage,
            if (writePage == advanced.page) readBackPage else null,
        )
        when {
            auto && after.autoChannel == true -> WriteResult.Confirmed(
                "Auto-channel is on (read back from the router). The " +
                    "router picks the channel itself; Wi-Fi devices " +
                    "briefly reconnected during the retune.",
            )
            !auto && after.channel == channel && after.autoChannel != true ->
                WriteResult.Confirmed(
                    "Wi-Fi channel is now $channel (read back from the " +
                        "router). Devices briefly reconnected during " +
                        "the retune.",
                )
            after.channel == null && after.autoChannel == null ->
                WriteResult.SentButUnconfirmed(
                    "The channel change was sent and the page read " +
                        "back, but the channel state is not readable " +
                        "on this firmware. Check it in the router panel.",
                )
            else -> WriteResult.Failed(
                "The router reports channel ${after.channel ?: "unknown"}" +
                    "${if (after.autoChannel == true) " (auto)" else ""} " +
                    "after the write, so the requested change did not " +
                    "apply as sent.",
            )
        }
    }

suspend fun RouterClient.setWifiAdvanced(
    txPower: String? = null,
    mode: String? = null,
    width: String? = null,
): WriteResult = withPanelSession { session ->
    val advanced = session.findWlanAdvancedPage()
    val basic = session.findWlanBasicPage()
    if (advanced.page == null && basic.page == null) {
        return@withPanelSession WriteResult.Unavailable(
            advanced.unavailableReason
                ?: "WLAN settings pages were not found on this firmware.",
        )
    }
    val wlan = WifiControl.parseWlanState(basic.page, advanced.page)
    var unavailableReason: String? = null
    var writePage: PanelPage? = null
    var plan: WritePlan? = null
    for (page in listOfNotNull(advanced.page, basic.page)) {
        when (val result = WifiControl.planAdvancedWrite(page, wlan, txPower, mode, width)) {
            is PlanResult.Ok -> {
                writePage = page
                plan = result.plan
                break
            }
            is PlanResult.Unavailable -> unavailableReason = result.reason
        }
    }
    if (writePage == null || plan == null) {
        return@withPanelSession WriteResult.Unavailable(
            unavailableReason ?: "Advanced Wi-Fi controls not identified.",
        )
    }
    val outcome = session.executePlan(writePage, plan)
    earlyWriteResult(outcome, "advanced Wi-Fi settings")?.let {
        return@withPanelSession it
    }
    val readBackPage = session.readBackWifi(writePage.path)
        ?: return@withPanelSession WriteResult.SentButUnconfirmed(
            "The advanced Wi-Fi change was sent, but FiberDeck could " +
                "not read it back — the radio may be retuning. Refresh " +
                "the Wi-Fi page once this phone rejoins to verify.",
        )
    val after = WifiControl.parseWlanState(
        if (writePage == advanced.page) null else readBackPage,
        if (writePage == advanced.page) readBackPage else null,
    )
    val mismatches = mutableListOf<String>()
    val unconfirmed = mutableListOf<String>()
    fun check(what: String, wanted: String?, actual: String?) {
        if (wanted == null) return
        when {
            actual == null -> unconfirmed.add(what)
            actual != wanted -> mismatches.add(what)
        }
    }
    check("TX power", txPower, after.txPower)
    check("Wi-Fi mode", mode, after.mode)
    check("channel width", width, after.width)
    when {
        mismatches.isNotEmpty() -> WriteResult.Failed(
            "The router did not keep the new ${mismatches.joinToString(", ")} " +
                "(read back from the router).",
        )
        unconfirmed.isNotEmpty() -> WriteResult.SentButUnconfirmed(
            "The change was sent and read back, but the " +
                "${unconfirmed.joinToString(", ")} could not be " +
                "confirmed on this firmware.",
        )
        else -> WriteResult.Confirmed(
            "Advanced Wi-Fi settings were updated and read back from " +
                "the router exactly as requested.",
        )
    }
}

// ---- parental toggle ---------------------------------------------------------------------

suspend fun RouterClient.setParentalTemplateEnabled(
    templateDomain: String?,
    enabled: Boolean,
): WriteResult = withPanelSession { session ->
    val found = session.findParentalPage()
    val page = found.page
        ?: return@withPanelSession WriteResult.Unavailable(
            found.unavailableReason ?: "No parental control page was found.",
        )
    val kind = WifiControl.isParentalPage(page)!!
    val state = WifiControl.parseParental(page, kind)
    val template = state.templates.firstOrNull { it.domain == templateDomain }
        ?: return@withPanelSession WriteResult.Unavailable(
            "That schedule/template is no longer listed by the router. " +
                "Refresh the Wi-Fi page.",
        )
    if (template.enabled == enabled) {
        return@withPanelSession WriteResult.Confirmed(
            "\"${template.name ?: "Template"}\" is already " +
                "${if (enabled) "on" else "off"} (read from the router).",
        )
    }
    val plan = when (val result = WifiControl.planParentalToggle(page, template, enabled)) {
        is PlanResult.Unavailable ->
            return@withPanelSession WriteResult.Unavailable(result.reason)
        is PlanResult.Ok -> result.plan
    }
    val outcome = session.executePlan(page, plan)
    earlyWriteResult(outcome, "parental control")?.let {
        return@withPanelSession it
    }
    val readBackPage = session.readBack(page.path)
        ?: return@withPanelSession unconfirmedAfterPost(outcome, "parental toggle")
    val after = WifiControl.parseParental(readBackPage, kind)
        .templates.firstOrNull { it.domain == templateDomain }
    when {
        after?.enabled == enabled -> WriteResult.Confirmed(
            "\"${template.name ?: "Template"}\" is now " +
                "${if (enabled) "on" else "off"} (read back from the router).",
        )
        after?.enabled == null -> WriteResult.SentButUnconfirmed(
            "The toggle was sent and the page read back, but the " +
                "template state is not readable on this firmware.",
        )
        else -> WriteResult.Failed(
            "The router kept \"${template.name ?: "Template"}\" " +
                "${if (after.enabled == true) "on" else "off"}; the " +
                "toggle did not apply.",
        )
    }
}

// ---- reboot --------------------------------------------------------------------------------

suspend fun RouterClient.rebootRouter(): RebootResult =
    withPanelSession { session ->
        val tools = session.findSystemToolsPage()
        // Token page: system-tools page preferred; any identified form
        // page can carry the onttoken the reboot POST needs.
        val tokenPage = tools.page
            ?: session.findWlanBasicPage().page
            ?: return@withPanelSession RebootResult.Unavailable(
                "FiberDeck could not find the system-tools page or any " +
                    "form page carrying a write token, so the reboot " +
                    "command was not sent. Reboot from the router panel " +
                    "(System Tools → Reboot) instead.",
            )
        val xPath = tokenPage.actions.firstOrNull {
            it.kind == CgiKind.SET &&
                it.xPath?.contains("ResetBoard", true) == true
        }?.xPath ?: WifiControl.RESET_BOARD_PATH
        // Sent exactly once, whatever happens next: a dropped
        // connection is the expected sign the router is rebooting.
        val outcome = session.postWrite(tokenPage, CgiKind.SET, xPath)
        when {
            outcome.tokenMissing -> RebootResult.Unavailable(
                "The router did not provide a write token, so the " +
                    "reboot command was not sent.",
            )
            outcome.code == 403 -> RebootResult.Failed(
                "The router rejected the reboot command (HTTP 403 — " +
                    "token or session). The router was not rebooted; " +
                    "reconnect and try once more.",
            )
            else -> RebootResult.Sent
        }
    }

// ---- modify login password -------------------------------------------------------------------

/**
 * Sends the password change once. [WriteResult.SentButUnconfirmed]
 * means "sent, verify by logging in with the new password" — the
 * caller performs exactly one verification login and only then
 * updates the stored profile. Passwords are never logged.
 */
suspend fun RouterClient.changeLoginPassword(
    oldPassword: String,
    newPassword: String,
): WriteResult {
    WifiControl.validateLoginPassword(oldPassword, newPassword, newPassword)?.let {
        return WriteResult.Failed(it)
    }
    return withPanelSession { session ->
        val found = session.findLoginPasswordPage()
        val page = found.page
            ?: return@withPanelSession WriteResult.Unavailable(
                found.unavailableReason
                    ?: "The modify-login-password page was not found.",
            )
        val form = WifiControl.parseLoginPasswordForm(page)
            ?: return@withPanelSession WriteResult.Unavailable(
                "A modify-password page was found, but FiberDeck could " +
                    "not identify its form fields or password encoding " +
                    "on this firmware, so it will not guess a write " +
                    "that could lock you out. Change the password in " +
                    "the router panel instead.",
            )
        fun encode(value: String): String = when (form.encoding) {
            PasswordEncoding.PLAIN -> value
            PasswordEncoding.BASE64 -> Base64.encodeToString(
                value.toByteArray(Charsets.UTF_8), Base64.NO_WRAP,
            )
        }
        val fields = form.extraFields +
            (form.oldField to encode(oldPassword)) +
            (form.newField to encode(newPassword)) +
            listOfNotNull(form.confirmField?.let { it to encode(newPassword) })
        val outcome = session.postWrite(page, CgiKind.SET, form.xPath, fields)
        earlyWriteResult(outcome, "login password")?.let {
            return@withPanelSession it
        }
        WriteResult.SentButUnconfirmed(
            "The password change was sent. FiberDeck will now verify " +
                "it with exactly one login using the new password.",
        )
    }
}

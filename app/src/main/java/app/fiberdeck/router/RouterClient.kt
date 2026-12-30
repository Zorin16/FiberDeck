package app.fiberdeck.router

import app.fiberdeck.router.Parsers.find
import app.fiberdeck.router.Parsers.pick
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Client for the HG-series web panel. There is no official API: this
 * replicates the panel's own form submissions (see PROTOCOL.md for sources
 * and confidence levels).
 *
 * Safety rules baked in:
 *  - Exactly one login attempt per explicit call; never retry credentials
 *    in a loop (the panel locks logins after a few failures).
 *  - Token fetch + login POST share one TCP connection, because some
 *    firmware binds the one-time token to the connection that fetched it.
 *  - Every page fetch is feature-detected: a missing page yields
 *    [PageResult.Unavailable], an unrecognized page [PageResult.Unparsed];
 *    neither crashes nor fabricates values.
 *  - Logging in here ends any other panel session for the same account
 *    (single-session panel) — the UI discloses this.
 */
class RouterClient(
    val host: String,
    private val username: String,
    private val password: String,
    private val http: PanelTransport = RouterHttp(host),
    private val loginPacingMs: Long = 700,
    private val retryDelayMs: Long = 800,
    private val requestPacingMs: Long = 250,
    cachedPages: Map<String, String> = emptyMap(),
    private val onPagesIdentified: ((Map<String, String>) -> Unit)? = null,
) {
    /** Panel requests this session (diagnostics; probe-storm guard). */
    @Volatile var panelRequestCount: Int = 0
        private set
    private var lastRequestAtMs: Long = 0

    /** Redacted panel request log: method, path, status, bytes, cookie names. */
    internal val requestLog = mutableListOf<String>()
    /** Session state transitions (login/verify/expire/re-login), redacted. */
    internal val sessionLog = mutableListOf<String>()

    internal fun recordRequest(method: String, path: String, code: Int?, bytes: Int?) {
        requestLog += "$method ${LoginDiagnostics.cleanPath(path)} -> " +
            "HTTP ${code ?: "none"}, ${bytes ?: 0} bytes, " +
            "cookies=[${http.cookieNames().joinToString(",")}]"
        while (requestLog.size > 120) requestLog.removeAt(0)
    }

    private fun recordSession(event: String) {
        sessionLog += event
        while (sessionLog.size > 40) sessionLog.removeAt(0)
    }

    /** Feature name -> confirmed/cached page path (never evicted). */
    internal val identifiedPages = mutableMapOf<String, String>()

    /**
     * Paths that answered 404 this session (negative cache, v2.2.0):
     * unavailable pages are not re-probed on every tab visit — the
     * account.asp 404 loop drove 211 panel requests and repeated
     * re-logins in the v2.1.0 log. Cleared on each login attempt.
     */
    internal val unavailablePaths = mutableSetOf<String>()

    init {
        // Confirmed V1R006 paths + persisted cache: identified once,
        // never lost to a later 404 / session expiry.
        identifiedPages.putAll(CONFIRMED_PAGES)
        identifiedPages.putAll(cachedPages)
    }

    internal fun rememberPage(feature: String, path: String) {
        if (identifiedPages[feature] != path) {
            identifiedPages[feature] = path
            onPagesIdentified?.invoke(identifiedPages.toMap())
        }
    }

    companion object {
        /** Device-confirmed paths on the plain HG8245 V1R006 panel. */
        val CONFIRMED_PAGES: Map<String, String> = mapOf(
            "device information" to "/html/status/deviceinfo.asp",
            "WAN information" to "/html/status/waninfo.asp",
            "optical information" to "/html/status/opticinfo.asp",
            "connected devices" to "/html/status/userdevinfo.asp",
            "wifi status" to "/html/status/wlaninfo.asp",
            "traffic" to "/html/status/wlaninfo.asp",
            "mac filter" to "/html/security/macfilter.asp",
            "WLAN MAC filter" to "/html/security/macfilter.asp",
            "ip filter" to "/html/security/ipincoming.asp",
            "IP filter" to "/html/security/ipincoming.asp",
            "reboot" to "/html/management/reset.asp",
            "system tools" to "/html/management/reset.asp",
            "modify password" to "/html/management/account.asp",
            "modify login password" to "/html/management/account.asp",
        )
        /**
         * Confirmed-listed paths that are simply absent on this
         * firmware: a 404 there is "not present", never session
         * expiry (v2.1.0 log: account.asp 404/47 looped re-login).
         */
        val EXPIRY_EXEMPT_PATHS: Set<String> = setOf(
            "/html/management/account.asp",
        )

        /** True when a 404/47 on [path] means the session is dead. */
        fun isExpiryShape(path: String, code: Int, bytes: Int): Boolean =
            code == 404 && path !in EXPIRY_EXEMPT_PATHS &&
                (bytes == 53 ||
                    (bytes == 47 && path in CONFIRMED_PAGES.values))

        /** Unknown-family probe budget per explicit diagnostics run. */
        const val MAX_PROBE_REQUESTS = 24
    }
    private val mutex = Mutex()

    @Volatile
    var loggedIn: Boolean = false
        private set

    fun close() {
        http.close()
        loggedIn = false
    }

    /**
     * Reachability probe for the reboot wait (Batch 3): one fresh TCP
     * connection, one `GET /`, true when anything HTTP-shaped answers.
     * Never logs in (no credential attempts while the router boots) and
     * never touches the session socket. False covers router still
     * booting, phone not back on home Wi-Fi, and wrong gateway alike —
     * the UI says so instead of guessing which.
     */
    suspend fun probePanel(): Boolean = withContext(Dispatchers.IO) {
        try {
            java.net.Socket().use { socket ->
                socket.connect(java.net.InetSocketAddress(host, 80), 2_000)
                socket.soTimeout = 2_000
                socket.getOutputStream().write(
                    "GET / HTTP/1.0\r\nHost: $host\r\n\r\n"
                        .toByteArray(Charsets.US_ASCII),
                )
                val reader = socket.getInputStream().bufferedReader()
                val firstLine = reader.readLine() ?: return@withContext false
                firstLine.startsWith("HTTP/")
            }
        } catch (_: Exception) {
            false
        }
    }

    // ---- login -----------------------------------------------------------

    suspend fun login() = mutex.withLock {
        withContext(Dispatchers.IO) { loginLocked() }
    }

    /** Attaches copyable diagnostics to a login failure, then throws it. */
    private fun fail(e: RouterException, diag: LoginDiagnostics): Nothing {
        e.diagnostics = diag.render()
        lastLoginDiagnostics = e.diagnostics
        throw e
    }

    /**
     * One login attempt + real-page verification; exactly one silent
     * re-login if verification fails (v1.9.0 log: login "OK" yet every
     * confirmed status page answered 404/47 bytes — the index frameset
     * is served unauthenticated, so it proves nothing). A session that
     * cannot read deviceinfo/waninfo/userdevinfo is reported as a
     * failed login, never as an empty dashboard.
     */
    internal fun loginLocked() {
        // Lockout safety (v2.1.0): exactly ONE credential attempt.
        // A failed verify is reported, never silently retried — the
        // v2.0.0 silent re-login burned a second attempt per Connect.
        // Mid-session expiry callers invoke loginLocked() once, which
        // is their single re-login.
        loginAttemptLocked()
        if (verifySessionLocked()) return
        recordSession("verify failed after login; no retry (lockout safety)")
        loggedIn = false
        val e = RouterException.BadCredentials(
            "session not verified on status pages — if the browser " +
                "panel is logged in, log out there first (one admin " +
                "session at a time), then Connect once",
        )
        e.diagnostics = fullDiagnostics()
        throw e
    }

    private fun verifySessionLocked(): Boolean {
        val checks = listOf(
            "/html/status/deviceinfo.asp" to
                listOf("stDeviceInfo", "ONTInfo"),
            "/html/status/waninfo.asp" to
                listOf("PONPackageInfo", "WanPPP", "dhcpmainst"),
            "/html/status/userdevinfo.asp" to listOf("USERDevice"),
        )
        for ((path, markers) in checks) {
            val response = try {
                fetch(path, closeAfterResponse = true)
            } catch (_: RouterException.SessionExpired) {
                recordSession("verify $path -> session expired shape")
                return false
            } catch (_: RouterException) {
                continue
            }
            if (response.code in 200..299 &&
                markers.any { response.body.contains(it) }
            ) {
                recordSession("verify $path -> OK")
                return true
            }
            if (response.code == 404 &&
                response.bodyBytes.size in listOf(47, 53)
            ) {
                recordSession(
                    "verify $path -> 404/${response.bodyBytes.size} unauthenticated shape",
                )
                return false
            }
        }
        // Inconclusive (other firmware layout): do not burn a second
        // credential attempt on a guess.
        recordSession("verify inconclusive; accepting login")
        return true
    }

    private fun loginAttemptLocked() {
        val diag = LoginDiagnostics()
        // Fresh connection so token + login share one socket.
        http.close()
        http.clearCookies()
        unavailablePaths.clear()
        loggedIn = false
        // Stage 1 (non-fatal): load the login page like a browser does
        // and detect the password scheme. On the plain HG8245 this
        // fetch itself can hang/reset (old single-threaded server), so
        // every pre-login request is sequential, Connection: close,
        // short-timeout, and failure simply falls back to the
        // documented defaults — the one credential attempt still runs.
        var (scheme, loginPagePath) = detectLoginScheme(diag)
        // Detection used throwaway connections; token + login get a
        // fresh socket of their own (token may be connection-bound).
        http.close()
        if (scheme.mode == LoginMode.COOKIE_RID && scheme.embeddedNonce == null) {
            // Nonce lives behind an endpoint the page references:
            // fetch it (non-credential). Failure downgrades to the
            // best-known form submit, still exactly one attempt.
            val nonce = scheme.noncePath?.let { fetchNonce(it, loginPagePath, diag) }
            if (nonce != null) {
                scheme = scheme.copy(embeddedNonce = nonce)
            } else {
                diag.note("nonce unavailable; falling back to form submit")
                scheme = scheme.copy(mode = LoginMode.NO_TOKEN_FORM)
            }
            http.close()
        }
        diag.mode(
            scheme.mode,
            when (scheme.mode) {
                LoginMode.COOKIE_RID -> "old-panel cookie login"
                LoginMode.COOKIE_TID ->
                    "cookie-tid login (MD5 chain cookie + GET login.cgi)"
                LoginMode.TOKEN_FORM -> "token form"
                LoginMode.EMBEDDED_TOKEN_FORM ->
                    "page-embedded GetRandCnt token form"
                LoginMode.NO_TOKEN_FORM ->
                    "no token mechanism detected, submitted without token"
            },
        )
        diag.scheme(
            nonceFound = scheme.embeddedNonce != null,
            tokenField = scheme.tokenField,
            transform = scheme.transform.name,
            actionPath = scheme.loginPath,
            queryKeys = scheme.loginQueryKeys(),
            nonceShape = scheme.getRandCntShape,
            fieldNames = scheme.submitFieldNames,
        )
        diag.note("GetRandCnt definition: ${scheme.getRandCntShape}")
        diag.note(
            "form inputs: " +
                scheme.formInputNames.joinToString(", ").ifEmpty { "none" },
        )
        diag.note(
            "recipe fields: " + scheme.recipeFields.joinToString(", ") {
                "${it.name}:${it.kind}"
            }.ifEmpty { "none" } +
                "; confident: ${scheme.recipeConfident}",
        )
        diag.note("password expression: ${scheme.passwordExprShape}")
        diag.note("stModifyUserInfo: ${scheme.stModifyShape}")
        diag.note(
            "submit calls: " +
                scheme.submitCalls.joinToString(", ").ifEmpty { "none" },
        )
        diag.note(
            "cookie names set by JS: " +
                scheme.cookieNames.joinToString(", ").ifEmpty { "none" },
        )
        diag.note("form: ${scheme.formShape}")
        diag.note(
            "submit method: ${scheme.submitMethod}" +
                if (scheme.urlQueryRecipe) " (location URL recipe)" else "",
        )
        diag.note(
            "interesting literals: " +
                scheme.interestingLiterals.joinToString(" | ")
                    .ifEmpty { "none" },
        )
        if (scheme.cookieRecipeShape.isNotEmpty()) {
            diag.note("cookie recipe: " + scheme.cookieRecipeShape)
        }
        scheme.ambiguityReason?.let { diag.note(it) }
        if (scheme.skeleton.isNotEmpty()) {
            diag.note("--- redacted login JS skeleton ---")
            diag.note(scheme.skeleton)
            diag.note("--- end skeleton ---")
        }
        if (scheme.mode == LoginMode.EMBEDDED_TOKEN_FORM &&
            !scheme.recipeConfident
        ) {
            // v1.0.7 evidence: token sent with a guessed recipe was
            // still rejected and burned an attempt. If the page JS
            // recipe cannot be reconstructed with confidence, send
            // NOTHING — diagnostics above name exactly what is
            // missing (inputs, stModify args, calls, cookies).
            diag.note("no credential attempt sent (recipe ambiguous)")
            fail(RouterException.SchemeNotUnderstood(), diag)
        }
        if (scheme.getRandCntPresent && scheme.embeddedNonce == null &&
            scheme.mode == LoginMode.NO_TOKEN_FORM
        ) {
            // The page clearly has a nonce mechanism we still cannot
            // read. Submitting token-less already failed twice on
            // this firmware and burns lockout attempts — stop here,
            // send nothing, and let diagnostics name the shape.
            diag.note("no credential attempt sent (nonce unreadable)")
            fail(RouterException.SchemeNotUnderstood(), diag)
        }
        if (scheme.mode == LoginMode.COOKIE_TID &&
            (!scheme.recipeConfident || scheme.embeddedNonce == null)
        ) {
            // Cookie-tid panel but the cookie expression or nonce
            // could not be proven from the page: send NOTHING.
            diag.note("no credential attempt sent (cookie-tid recipe ambiguous)")
            fail(RouterException.SchemeNotUnderstood(), diag)
        }
        if (scheme.mode == LoginMode.COOKIE_TID) {
            loginCookieTid(scheme, loginPagePath, diag)
            return
        }
        if (scheme.mode == LoginMode.COOKIE_RID) {
            loginCookieRid(scheme, loginPagePath, diag)
            return
        }
        // Stage 2: one-time token. Non-credential, so one retry after a
        // short delay on a fresh connection is safe. A page-embedded
        // token needs no fetch; a page with no token mechanism (or a
        // token endpoint answering 404, as the plain HG8245 does)
        // submits without token fields instead of failing here.
        var tokenDetail: String? = null
        val token: String? = when {
            scheme.mode == LoginMode.EMBEDDED_TOKEN_FORM -> {
                tokenDetail = "page-embedded GetRandCnt token"
                scheme.embeddedToken
            }
            scheme.embeddedToken != null -> scheme.embeddedToken
            scheme.mode == LoginMode.NO_TOKEN_FORM -> {
                tokenDetail = "no token on login page, submitted without token"
                null
            }
            else -> fetchLoginToken(scheme, loginPagePath, diag).also {
                if (it == null) {
                    tokenDetail = "token endpoint HTTP 404, submitted without token"
                }
            }
        }
        // Captured browser logins carry the pre-login cookie only on
        // the login POST, not on the token fetch.
        if (scheme.preLoginCookie &&
            http.cookieHeader()?.contains("sid=") != true
        ) {
            http.setCookie("Cookie", scheme.preLoginCookieValue())
        }
        // Old panels need a beat between token issue and submit;
        // scripts that rush this get silently rejected.
        if (loginPacingMs > 0) Thread.sleep(loginPacingMs)
        // Stage 3: exactly ONE credential attempt, never retried.
        // Location URL-build recipes ride the query string via GET;
        // form recipes POST (or GET when the form says so).
        val submitMethod = scheme.submitMethod
        val submitTarget = if (submitMethod == "GET") {
            val query = listOfNotNull(
                scheme.loginQuery?.takeIf { it.isNotBlank() },
                scheme.formBody(username, password, token),
            ).joinToString("&")
            "${scheme.loginPath}?$query"
        } else {
            scheme.submitPath()
        }
        val response = try {
            http.request(
                method = submitMethod,
                path = submitTarget,
                headers = panelHeaders(refererPath = loginPagePath) +
                    if (submitMethod == "POST") {
                        mapOf(
                            "Content-Type" to
                                "application/x-www-form-urlencoded",
                        )
                    } else {
                        emptyMap()
                    },
                body = if (submitMethod == "POST") {
                    scheme.formBody(username, password, token)
                        .toByteArray(Charsets.UTF_8)
                } else {
                    null
                },
                retryOnStaleConnection = false,
                readTimeoutMs = 10_000,
            )
        } catch (e: IOException) {
            diag.submit(submitMethod, submitTarget, null, null, failureKind(e))
            fail(
                RouterException.Unreachable(
                    host, e, stage = "login submit", kind = failureKind(e),
                ),
                diag,
            )
        }
        finishLogin(response, tokenDetail, diag, submitMethod, submitTarget)
    }

    /**
     * Old-panel login: set the rid cookie the page JS would set, then
     * navigate GET login.cgi exactly once (window.location.replace).
     */
    private fun loginCookieRid(scheme: LoginScheme, loginPagePath: String, diag: LoginDiagnostics) {
        http.setCookie("Cookie", scheme.ridCookieValue(username, password))
        if (loginPacingMs > 0) Thread.sleep(loginPacingMs)
        val response = try {
            http.request(
                method = "GET",
                path = scheme.submitPath(),
                headers = panelHeaders(refererPath = loginPagePath),
                retryOnStaleConnection = false,
                readTimeoutMs = 10_000,
            )
        } catch (e: IOException) {
            diag.submit("GET", scheme.submitPath(), null, null, failureKind(e))
            fail(
                RouterException.Unreachable(
                    host, e, stage = "login submit", kind = failureKind(e),
                ),
                diag,
            )
        }
        finishLogin(response, "old-panel cookie login", diag, "GET", scheme.submitPath())
    }

    /**
     * Cookie-tid login (user's plain HG8245, skeleton-proven):
     * expire any old cookie, set the tid cookie exactly as the page
     * JS builds it, then GET /login.cgi exactly once — the browser's
     * window.location.replace. The tid cookie stays in the jar as
     * the session cookie for every feature request; router
     * Set-Cookie updates merge into the same jar.
     */
    private fun loginCookieTid(scheme: LoginScheme, loginPagePath: String, diag: LoginDiagnostics) {
        val (name, value) = scheme.tidCookie(username, password) ?: run {
            diag.note("no credential attempt sent (tid cookie unevaluable)")
            fail(RouterException.SchemeNotUnderstood(), diag)
        }
        http.clearCookies()
        http.setCookie(name, value)
        if (loginPacingMs > 0) Thread.sleep(loginPacingMs)
        val response = try {
            http.request(
                method = "GET",
                path = scheme.submitPath(),
                headers = panelHeaders(refererPath = loginPagePath),
                retryOnStaleConnection = false,
                readTimeoutMs = 10_000,
            )
        } catch (e: IOException) {
            diag.submit("GET", scheme.submitPath(), null, null, failureKind(e))
            fail(
                RouterException.Unreachable(
                    host, e, stage = "login submit", kind = failureKind(e),
                ),
                diag,
            )
        }
        finishLogin(response, "cookie-tid login", diag, "GET", scheme.submitPath())
    }

    private fun finishLogin(
        response: HttpResponse,
        detail: String?,
        diag: LoginDiagnostics,
        method: String,
        path: String,
    ) {
        recordRequest(method, path, response.code, response.bodyBytes.size)
        diag.submit(
            method, path, response.code, response.bodyBytes.size,
            LoginDiagnostics.responseShape(
                response.body, response.header("Location"),
            ),
        )
        // Follow same-host redirects like the browser would (plain
        // GETs; the credential request already happened exactly once).
        var current = response
        repeat(3) {
            val location = current.header("Location") ?: return@repeat
            if (current.code !in 300..399 || location.contains("://")) {
                return@repeat
            }
            val target = LoginSchemeDetector.resolvePath(location, path)
            val next = try {
                http.request(
                    "GET", target,
                    headers = panelHeaders(path),
                    retryOnStaleConnection = false,
                    readTimeoutMs = 8_000,
                )
            } catch (e: IOException) {
                diag.note(
                    "redirect follow: GET " +
                        LoginDiagnostics.cleanPath(target) +
                        " -> " + failureKind(e),
                )
                return@repeat
            }
            diag.note(
                "redirect follow: GET " +
                    LoginDiagnostics.cleanPath(target) + " -> HTTP " +
                    next.code + ", " + next.bodyBytes.size + " bytes, " +
                    "shape: " + LoginDiagnostics.responseShape(
                        next.body, next.header("Location"),
                    ),
            )
            current = next
        }
        if (isLoginSuccess(current)) {
            loggedIn = true
            lastLoginDiagnostics = diag.render()
            return
        }
        // v1.0.5 evidence: submit answered 455 bytes titled
        // "Waiting..." — an interstitial that refreshes/redirects
        // after login processing, not a verdict. Declaring rejected
        // there may misjudge a successful login. Follow it (plain
        // GETs, same session cookie, no second credential attempt)
        // and verify the session before deciding.
        if (isWaitingPage(current)) {
            if (followWaiting(current, diag)) {
                loggedIn = true
                lastLoginDiagnostics = diag.render()
                return
            }
        }
        if (!isLoginFailurePage(current) && !isWaitingPage(current) &&
            current.code in 200..299 && current.body.isNotBlank()
        ) {
            // Ambiguous landing (not success shape, not login form,
            // not Waiting): verify the session with landing GETs
            // before declaring rejection.
            if (followWaiting(current, diag)) {
                loggedIn = true
                lastLoginDiagnostics = diag.render()
                return
            }
        }
        parseLockout(current.body)?.let { fail(it, diag) }
        fail(RouterException.BadCredentials(detail), diag)
    }

    /** Login form returned = attempt rejected (LoginTimes counts it). */
    private fun isLoginFailurePage(response: HttpResponse): Boolean {
        val body = response.body
        return body.contains("txt_Password") ||
            (body.contains("PassWord") && body.contains("login.cgi", true))
    }

    private fun isLoginSuccess(response: HttpResponse): Boolean {
        val sid = http.cookieHeader()?.contains("sid=") == true
        val body = response.body
        val location = response.header("Location").orEmpty()
        if (isLoginFailurePage(response) || isWaitingPage(response)) {
            return false
        }
        return sid || body.contains("<frameset", ignoreCase = true) ||
            location.contains("index.asp") ||
            body.contains("index.asp") ||
            body.contains("logout", ignoreCase = true) ||
            body.contains("<frame", ignoreCase = true)
    }

    private fun isWaitingPage(response: HttpResponse): Boolean {
        val title = LoginDiagnostics.pageTitle(response.body)
            ?.trim().orEmpty()
        return title.equals("Waiting...", ignoreCase = true) ||
            title.equals("Waiting", ignoreCase = true) ||
            (response.body.contains("waiting", ignoreCase = true) &&
                LoginSchemeDetector.embeddedLinks(response.body).isNotEmpty() &&
                !response.body.contains("txt_Password"))
    }

    /**
     * Follows a Waiting... interstitial: its meta-refresh / JS /
     * Location target first, then a session-verification fetch of
     * /index.asp. True only when an authenticated shape answers;
     * a login form again means the attempt was rejected.
     */
    /** Meta-refresh delay (seconds) + target from a Waiting page. */
    private fun waitingRefresh(body: String): Pair<Long, String?> {
        val meta = Regex(
            """<meta[^>]+http-equiv\s*=\s*["']?refresh["']?[^>]*content\s*=\s*["']\s*(\d+)\s*(?:;\s*url\s*=\s*([^"';]+))?""",
            RegexOption.IGNORE_CASE,
        ).find(body)
        if (meta != null) {
            return (meta.groupValues[1].toLongOrNull() ?: 0L) to
                meta.groupValues.getOrNull(2)?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { LoginSchemeDetector.resolvePath(it, "/") }
        }
        val jsDelay = Regex(
            """setTimeout\s*\([^,]+,\s*(\d+)\s*\)""",
        ).find(body)?.groupValues?.get(1)?.toLongOrNull()
        return ((jsDelay ?: 0L) / 1_000) to null
    }

    private fun followWaiting(
        first: HttpResponse,
        diag: LoginDiagnostics,
    ): Boolean {
        var current = first
        val landingCandidates = listOf(
            "/index.asp", "/html/index.asp", "/", "/frame.asp",
            "/html/frame.asp", "/html/main.asp", "/main.asp",
        )
        repeat(4) { hop ->
            val (delaySeconds, refreshTarget) = waitingRefresh(current.body)
            val targets = mutableListOf<String>()
            current.header("Location")?.let { location ->
                if (!location.contains("://")) {
                    targets += LoginSchemeDetector.resolvePath(location, "/")
                }
            }
            refreshTarget?.let { targets += it }
            targets += LoginSchemeDetector.embeddedLinks(current.body, "/")
            if (targets.isEmpty()) targets += landingCandidates
            diag.note(
                "waiting refresh: delay ${delaySeconds}s, target " +
                    (targets.firstOrNull()
                        ?.let { LoginDiagnostics.cleanPath(it) } ?: "none"),
            )
            val waitMs = maxOf(
                if (loginPacingMs > 0) 1_500L else 0L,
                minOf(delaySeconds, 10L) * 1_000L,
            )
            if (waitMs > 0) Thread.sleep(waitMs)
            // Empty reply (v1.0.7: GET /index.asp -> empty reply) is
            // the old server still processing: wait, retry the GET
            // once, then try the next landing candidate. All GETs,
            // never a second credential attempt.
            var fetched: HttpResponse? = null
            var target = targets.first()
            for (candidate in targets.distinct()) {
                target = candidate
                var attempt = 0
                while (attempt < 2 && fetched == null) {
                    attempt++
                    try {
                        fetched = http.request(
                            "GET", candidate,
                            headers = panelHeaders("/login.cgi"),
                            retryOnStaleConnection = false,
                            readTimeoutMs = 8_000,
                        )
                    } catch (e: IOException) {
                        diag.note(
                            "waiting follow ${hop + 1}: GET " +
                                "${LoginDiagnostics.cleanPath(candidate)}" +
                                " -> ${failureKind(e)}" +
                                if (attempt == 1) " (retrying)" else "",
                        )
                        http.close()
                        if (attempt == 1 && loginPacingMs > 0) {
                            Thread.sleep(2_000)
                        }
                    }
                }
                if (fetched != null) break
            }
            val next = fetched ?: return false
            diag.note(
                "waiting follow ${hop + 1}: GET " +
                    "${LoginDiagnostics.cleanPath(target)} -> HTTP " +
                    "${next.code}, ${next.bodyBytes.size} bytes, shape: " +
                    LoginDiagnostics.responseShape(
                        next.body, next.header("Location"),
                    ),
            )
            if (isLoginSuccess(next)) return true
            if (next.code in 200..299 && next.body.length > 200 &&
                !isWaitingPage(next) && !isLoginFailurePage(next) &&
                (target.contains("index", true) ||
                    target.contains("frame", true) ||
                    target.contains("main", true))
            ) {
                // Landing page answered with real content and no
                // login form: session is authenticated.
                return true
            }
            if (next.body.contains("txt_Password") ||
                (next.body.contains("PassWord") &&
                    next.body.contains("login.cgi", ignoreCase = true))
            ) {
                return false
            }
            if (!isWaitingPage(next)) {
                // Neither success nor login form: one verification
                // fetch decides (authenticated page vs bounce).
                if (target == "/index.asp") return false
                current = next
                return@repeat
            }
            current = next
        }
        return false
    }

    /**
     * Null when the token endpoint answers 404: this firmware has no
     * token mechanism (plain HG8245, on-device evidence 2026-12-30),
     * so the caller submits without token fields. Other failures
     * still name the token stage and never submit.
     */
    private fun fetchLoginToken(scheme: LoginScheme, loginPagePath: String, diag: LoginDiagnostics): String? {
        var lastError: IOException? = null
        repeat(2) { attempt ->
            try {
                val tokenResponse = http.request(
                    method = "POST",
                    path = scheme.tokenPath,
                    headers = panelHeaders(refererPath = loginPagePath) + mapOf(
                        "Content-Type" to "application/x-www-form-urlencoded",
                        "X-Requested-With" to "XMLHttpRequest",
                    ),
                    body = ByteArray(0),
                    retryOnStaleConnection = false,
                    readTimeoutMs = 8_000,
                )
                diag.fetch(
                    scheme.tokenPath, tokenResponse.code,
                    tokenResponse.bodyBytes.size,
                )
                if (tokenResponse.code == 404) return null
                if (tokenResponse.code !in 200..299) {
                    fail(
                        RouterException.Unreachable(
                            host, stage = "token",
                            kind = "HTTP ${tokenResponse.code}",
                        ),
                        diag,
                    )
                }
                val token = tokenResponse.body
                    .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
                    .trim()
                if (token.isEmpty() || token.contains('<')) {
                    throw RouterException.NotARouterPanel(host)
                }
                return token
            } catch (e: IOException) {
                lastError = e
                http.close()
                if (attempt == 0 && retryDelayMs > 0) Thread.sleep(retryDelayMs)
            }
        }
        diag.fetch(
            scheme.tokenPath, null, null,
            lastError?.let { failureKind(it) } ?: "failed",
        )
        fail(
            RouterException.Unreachable(
                host, lastError, stage = "token",
                kind = lastError?.let { failureKind(it) },
            ),
            diag,
        )
    }

    /**
     * Hunts for the real login page and detects this firmware's login
     * mechanism. v1.0.3 fetched only / and /login.asp, at most 3
     * scripts in tag order, and required nonce + RndSecurityFormat +
     * rid= all together — on the user's plain HG8245 it found none of
     * that and fell back to a token-less form submit, which the
     * router rejected. Now: follow redirects / meta refresh /
     * frameset stubs, try evidence-based candidate paths, fetch up
     * to 8 scripts (login/security names first, relative srcs
     * resolved against the page directory), and record copyable
     * diagnostics for every step. All requests are non-credential,
     * sequential, Connection: close, short-timeout; any failure is
     * non-fatal and the single credential attempt still proceeds
     * with the best-known mode.
     */
    private fun detectLoginScheme(
        diag: LoginDiagnostics,
    ): Pair<LoginScheme, String> {
        fun fetchPage(path: String, referer: String): HttpResponse? {
            return try {
                val response = http.request(
                    "GET", path,
                    headers = panelHeaders(referer),
                    retryOnStaleConnection = false,
                    closeAfterResponse = true,
                    readTimeoutMs = 6_000,
                )
                diag.fetch(path, response.code, response.bodyBytes.size)
                response
            } catch (e: IOException) {
                diag.fetch(path, null, null, failureKind(e))
                null
            }
        }

        val visited = LinkedHashSet<String>()
        val queue = ArrayDeque(listOf("/", "/login.asp", "/html/login.asp", "/index.asp"))
        var page: HttpResponse? = null
        var pagePath = "/"
        var hops = 0
        while (queue.isNotEmpty() && hops < 8) {
            val path = queue.removeFirst()
            if (!visited.add(path)) continue
            hops++
            val response = fetchPage(path, pagePath) ?: continue
            if (response.code !in 200..399) continue
            if (LoginSchemeDetector.looksLikeLoginPage(response.body) ||
                LoginSchemeDetector.markersIn(response.body).isNotEmpty()
            ) {
                page = response
                pagePath = path
                break
            }
            // Stub page: queue where it sends the browser next.
            val next = mutableListOf<String>()
            response.header("Location")?.let { location ->
                if (!location.contains("://")) {
                    next += LoginSchemeDetector.resolvePath(location, path)
                }
            }
            next += LoginSchemeDetector.embeddedLinks(response.body, path)
            diag.note(
                "stub at ${LoginDiagnostics.cleanPath(path)} -> " +
                    if (next.isEmpty()) "no onward link"
                    else next.joinToString(", ") { LoginDiagnostics.cleanPath(it) },
            )
            // Onward links go first; static candidates remain as backup.
            for (candidate in next.asReversed()) queue.addFirst(candidate)
            if (page == null) {
                page = response
                pagePath = path
            }
        }
        val html = page?.body.orEmpty()
        diag.title(LoginDiagnostics.pageTitle(html))
        diag.markers(pagePath, LoginSchemeDetector.markersIn(html))
        if (!LoginSchemeDetector.looksLikeLoginPage(html) &&
            LoginSchemeDetector.markersIn(html).isEmpty()
        ) {
            diag.note("no login page found; using documented defaults")
            return LoginScheme() to pagePath
        }
        val allScripts = LoginSchemeDetector.allScriptSources(html, pagePath)
        diag.note(
            "scripts seen: " +
                if (allScripts.isEmpty()) "none"
                else allScripts.joinToString(", ") {
                    LoginDiagnostics.cleanPath(it)
                },
        )
        val toFetch = LoginSchemeDetector.scriptSources(html, pagePath)
        for (src in allScripts) {
            when {
                src !in toFetch -> diag.note(
                    "script skipped ${LoginDiagnostics.cleanPath(src)}" +
                        " (beyond fetch cap)",
                )
                LoginSchemeDetector.isLibraryScript(src) -> diag.note(
                    "script skipped ${LoginDiagnostics.cleanPath(src)}" +
                        " (library bundle)",
                )
            }
        }
        val scripts = mutableListOf<String>()
        var consecutiveFailures = 0
        var stoppedEarly = false
        for (src in toFetch) {
            if (LoginSchemeDetector.isLibraryScript(src)) continue
            if (stoppedEarly) {
                diag.note(
                    "script skipped ${LoginDiagnostics.cleanPath(src)}" +
                        " (server struggling)",
                )
                continue
            }
            val response = try {
                http.request(
                    "GET", src,
                    headers = panelHeaders(pagePath),
                    retryOnStaleConnection = false,
                    closeAfterResponse = true,
                    readTimeoutMs = 4_000,
                )
            } catch (e: IOException) {
                diag.fetch(src, null, null, failureKind(e))
                null
            }
            if (response == null || response.code !in 200..299) {
                if (response != null) {
                    diag.fetch(src, response.code, response.bodyBytes.size)
                }
                // One bad script is non-fatal; two in a row means the
                // old server is struggling — stop fetching, go login.
                if (++consecutiveFailures >= 2) stoppedEarly = true
                continue
            }
            consecutiveFailures = 0
            diag.fetch(src, response.code, response.bodyBytes.size)
            diag.markers(src, LoginSchemeDetector.markersIn(response.body))
            scripts += response.body
        }
        val allText = (listOf(html) + scripts).joinToString("\n")
        diag.note(
            "inline functions: " +
                LoginSchemeDetector.functionNames(allText)
                    .joinToString(", ").ifEmpty { "none" },
        )
        diag.note(
            "addParameter fields: " +
                LoginSchemeDetector.addParameters(allText)
                    .map { it.first }.distinct()
                    .joinToString(", ").ifEmpty { "none" } +
                "; submit assignment fields: " +
                LoginSchemeDetector.submitAssignments(allText)
                    .map { it.first }.distinct()
                    .joinToString(", ").ifEmpty { "none" },
        )
        return LoginSchemeDetector.detect(html, scripts) to pagePath
    }

    /**
     * Fetches the rid nonce from the endpoint the page JS references
     * (non-credential GET). Returns the bare nonce value only; it is
     * never recorded in diagnostics.
     */
    private fun fetchNonce(
        path: String,
        refererPath: String,
        diag: LoginDiagnostics,
    ): String? {
        val response = try {
            http.request(
                "GET", path,
                headers = panelHeaders(refererPath),
                retryOnStaleConnection = false,
                closeAfterResponse = true,
                readTimeoutMs = 6_000,
            )
        } catch (e: IOException) {
            diag.fetch(path, null, null, failureKind(e))
            return null
        }
        diag.fetch(path, response.code, response.bodyBytes.size)
        if (response.code !in 200..299) return null
        val body = response.body
            .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            .trim()
        // Bare value, or a GetRandCnt() definition like the page's.
        val nonce = Regex("""['"]([A-Za-z0-9+/=_-]{8,})['"]""")
            .find(body)?.groupValues?.get(1)
            ?: body.takeIf { it.matches(Regex("""[A-Za-z0-9+/=_-]{8,}""")) }
        diag.note("nonce endpoint: ${if (nonce != null) "value received" else "no value"}")
        return nonce
    }

    private fun parseLockout(body: String): RouterException.LockedOut? {
        val lockSeconds = Regex("""LockLeftTime\s*=\s*"?(\d+)""")
            .find(body)?.groupValues?.get(1)?.toLongOrNull()
        val lockNum = Regex("""errloginlockNum\s*=\s*"?(\d+)""")
            .find(body)?.groupValues?.get(1)?.toIntOrNull()
        return when {
            lockSeconds != null && lockSeconds > 0 -> RouterException.LockedOut(lockSeconds)
            lockNum != null && lockNum > 0 -> RouterException.LockedOut(null)
            body.contains("locked", ignoreCase = true) &&
                body.contains("login", ignoreCase = true) -> RouterException.LockedOut(null)
            else -> null
        }
    }

    // ---- page fetching ---------------------------------------------------

    private fun panelHeaders(refererPath: String): Map<String, String> = mapOf(
        "Origin" to "http://$host",
        "Referer" to "http://$host$refererPath",
    )

    /** GETs a panel page; throws SessionExpired if bounced to the login page. */
    private fun fetch(path: String, closeAfterResponse: Boolean = false): HttpResponse {
        // Pace requests: the old single-threaded panel dies under a
        // probe storm (v1.4.0 evidence: session lost mid-probe).
        if (requestPacingMs > 0 && lastRequestAtMs > 0) {
            val wait = requestPacingMs -
                (System.currentTimeMillis() - lastRequestAtMs)
            if (wait > 0) Thread.sleep(wait)
        }
        panelRequestCount++
        val response = try {
            http.request(
                "GET", path, headers = panelHeaders("/index.asp"),
                closeAfterResponse = closeAfterResponse,
            )
        } catch (e: IOException) {
            recordRequest("GET", path, null, null)
            throw RouterException.Unreachable(host, e)
        } finally {
            lastRequestAtMs = System.currentTimeMillis()
        }
        recordRequest("GET", path, response.code, response.bodyBytes.size)
        // Session expiry shapes: bounced to login page; the 53-byte
        // 404 once the session is dead; and (v1.9.0 log) a 47-byte
        // 404 on a CONFIRMED page — those pages exist on this
        // firmware, so 47 there means unauthenticated, not missing.
        // 47 on an unconfirmed/guessed path stays "not present".
        if (response.code == 404 &&
            (path !in CONFIRMED_PAGES.values || path in EXPIRY_EXEMPT_PATHS)
        ) {
            unavailablePaths += path
        }
        if (looksLikeLoginPage(response.body) ||
            isExpiryShape(path, response.code, response.bodyBytes.size)
        ) {
            recordSession("expired at $path HTTP ${response.code}/${response.bodyBytes.size}")
            loggedIn = false
            throw RouterException.SessionExpired()
        }
        return response
    }

    private fun looksLikeLoginPage(body: String): Boolean {
        if (body.contains("txt_Password") &&
            body.contains("txt_Username")
        ) {
            return true
        }
        val hasPasswordField = body.contains("PassWord") &&
            (body.contains("login.cgi") || body.contains("GetRandCount"))
        val hasLoginForm = body.contains("login.cgi") && body.contains("UserName")
        return hasPasswordField || hasLoginForm
    }

    /**
     * Tries candidate paths for one feature in order. 404/empty/unparsed
     * moves to the next candidate; session expiry and unreachable abort.
     */
    private fun <T> fetchFirst(
        feature: String,
        candidates: List<String>,
        parse: (String) -> T?,
    ): PageResult<T> {
        var sawPage = false
        for (path in candidates) {
            if (path in unavailablePaths) continue
            val response = fetch(path)
            recordProbe(feature, path, response.body, response.code)
            if (response.code == 404 || response.body.isBlank()) continue
            if (response.code !in 200..299) continue
            sawPage = true
            parse(response.body)?.let {
                rememberPage(feature, path)
                return PageResult.Ok(it)
            }
        }
        return if (sawPage) {
            PageResult.Unparsed(
                "The $feature page loaded but FiberDeck could not read it on this firmware yet.",
            )
        } else {
            PageResult.Unavailable(
                "This firmware does not expose a $feature page to the $username account.",
            )
        }
    }

    // ---- snapshot --------------------------------------------------------

    suspend fun snapshot(): RouterSnapshot = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!loggedIn) loginLocked()
            try {
                val snap = snapshotLocked()
                if (snap.isEmpty()) {
                    // Empty snapshot = dead session in disguise:
                    // one re-login + reload before reporting FAIL.
                    recordSession("empty snapshot; one re-login + reload")
                    loginLocked()
                    snapshotLocked()
                } else {
                    snap
                }
            } catch (_: RouterException.SessionExpired) {
                // Panel idle timeout (~5 min on newer firmware): one re-login.
                loginLocked()
                snapshotLocked()
            }
        }
    }

    /**
     * Runs [block] on the authenticated session, logging in first if
     * needed and re-logging in at most once if the session expired
     * before any write was sent. Write operations must convert a
     * [RouterException.SessionExpired] raised after their POST into a
     * [WriteResult.SentButUnconfirmed] themselves, so this wrapper never
     * resends a write that may already have reached the router.
     */
    internal suspend fun <T> withPanelSession(block: (PanelSession) -> T): T =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                if (!loggedIn) loginLocked()
                try {
                    block(PanelSession())
                } catch (_: RouterException.SessionExpired) {
                    loginLocked()
                    block(PanelSession())
                }
            }
        }

    /**
     * Like [withPanelSession] but never re-logs in after expiry. Used by
     * the live-bandwidth poller (Batch 4): if the single panel session
     * was taken over (browser login) or timed out, polling must stop and
     * say so instead of silently kicking the other session every 2 s.
     * The first call still logs in when there is no session yet.
     */
    internal suspend fun <T> withPanelSessionNoRelogin(
        block: (PanelSession) -> T,
    ): T = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!loggedIn) loginLocked()
            block(PanelSession())
        }
    }

    /**
     * Background new-device check: exactly one login attempt, one device
     * fetch, no re-login retry, session closed afterwards. Returns null
     * when this firmware exposes no readable device list.
     */
    suspend fun devicesOnce(): List<ConnectedDevice>? = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                loginLocked()
                discoveredPages = discoverPages()
                (fetchDevices() as? PageResult.Ok)?.value
            } finally {
                close()
            }
        }
    }

    /** Result of sending one write POST; confirmation is read-back's job. */
    internal data class PostOutcome(
        val code: Int,
        val sessionExpired: Boolean = false,
        val tokenMissing: Boolean = false,
        val ioError: Boolean = false,
        val responseBytes: Int = 0,
    )

    /**
     * Authenticated panel access for the Batch 2 write engine. All calls
     * run on the client's single socket under its mutex.
     */

    /**
     * Redacted per-feature page probe shapes (path, HTTP code, size,
     * title, constructor names) for the one-tap full diagnostics
     * report. Never page values, credentials, cookies or hashes.
     */
    internal val probeLog = mutableListOf<String>()

    /**
     * Redacted write-attempt record for diagnostics: page, CGI kind,
     * field NAMES only (never values — no MAC/IP/token), response
     * status/size, and the caller's read-back verdict.
     */
    internal val writeLog = mutableListOf<String>()

    internal fun recordWrite(line: String) {
        writeLog += line
        while (writeLog.size > 60) writeLog.removeAt(0)
    }

    /**
     * Redacted submit-recipe summaries for the filter pages (v1.7.0):
     * function names, cgi targets, field/control names, enum values.
     * Latest summary per label wins.
     */
    internal val recipeLog = mutableListOf<String>()

    internal fun recordRecipe(label: String, page: PanelPage) {
        recipeLog.removeAll { it.startsWith("recipe $label ") }
        recipeLog += PanelRecipe.summaryLines(label, page)
        while (recipeLog.size > 80) recipeLog.removeAt(0)
    }
    internal var lastLoginDiagnostics: String? = null

    internal fun recordProbe(feature: String, path: String, body: String?, code: Int?) {
        val shape = if (body == null) {
            "no answer"
        } else {
            "HTTP ${code ?: "?"}, ${body.toByteArray(Charsets.UTF_8).size} bytes, " +
                LoginDiagnostics.responseShape(body, null) +
                ", constructors: " + Parsers.jsObjects(body)
                    .map { it.constructor }.distinct().take(8)
                    .joinToString(", ").ifEmpty { "none" }
        }
        val line = "probe $feature ${LoginDiagnostics.cleanPath(path)} -> $shape"
        if (line !in probeLog) probeLog += line
        // Decisive shape for pages that actually loaded: constructor
        // definitions + argument shapes + property shapes, redacted.
        if (body != null && code in 200..299 && body.isNotBlank()) {
            for (shapeLine in Parsers.pageShapeLines(body)) {
                val entry = "  ${LoginDiagnostics.cleanPath(path)} $shapeLine"
                if (entry !in probeLog) probeLog += entry
            }
        }
        while (probeLog.size > 400) probeLog.removeAt(0)
    }

    /**
     * Probes every feature family once (read-only GETs, sequential,
     * bounded) so one diagnostics paste covers Wi-Fi, DHCP, filters,
     * reboot, password and traffic — not just the dashboard pages.
     * Shapes only; see [recordProbe].
     */
    /**
     * Explicit-diagnostics-only probing of UNKNOWN feature families.
     * Confirmed/cached families are never re-probed (v1.4.0: probe-all
     * on Settings open hammered the panel and killed the session).
     * Hard budget of [MAX_PROBE_REQUESTS] paced requests.
     */
    suspend fun probeAllFeaturePages() = mutex.withLock {
        if (!loggedIn) return@withLock
        if (discoveredPages.isEmpty()) discoveredPages = discoverPages()
        val families = linkedMapOf(
            "WLAN basic" to listOf(
                "wlanbasic", "/html/bbsp/wlanbasic/wlanbasic.asp",
                "/html/amp/wlanbasic/wlanbasic.asp",
            ),
            "WLAN advanced" to listOf(
                "wlanadvanced", "/html/bbsp/wlanadvanced/wlanadvanced.asp",
                "/html/amp/wlanadvanced/wlanadvanced.asp",
            ),
            "dhcp server" to listOf(
                "dhcpserver", "/html/bbsp/dhcpserver/dhcpserver.asp",
                "/html/lan/dhcpserver.asp",
            ),
            "DHCP static IP" to listOf(
                "dhcpstatic", "/html/bbsp/dhcpstatic/dhcpstatic.asp",
                "/html/lan/dhcpstatic.asp",
            ),
        )
        var budget = MAX_PROBE_REQUESTS
        for ((feature, static) in families) {
            if (budget <= 0) break
            // Already identified (confirmed/cache/menu): skip entirely.
            val known = identifiedPages[feature] ?: identifiedPages[
                feature.lowercase()
            ]
            if (known != null) continue
            val paths = candidates(static.first(), *static.drop(1).toTypedArray())
            for (path in paths.take(4)) {
                if (budget-- <= 0) break
                val response = runCatching { fetch(path) }.getOrNull()
                    ?: continue
                recordProbe(feature, path, response.body, response.code)
                if (response.code in 200..299 && response.body.isNotBlank()) {
                    rememberPage(feature, path)
                    break
                }
            }
        }
    }

    /** One complete redacted report: login scheme + feature probes. */
    fun fullDiagnostics(): String = buildString {
        appendLine(
            "session: loggedIn=$loggedIn, panel requests=$panelRequestCount, " +
                "cached pages=${identifiedPages.size}",
        )
        appendLine(
            "cookie names: " +
                http.cookieNames().joinToString(", ").ifEmpty { "none" },
        )
        appendLine("--- session transitions ---")
        if (sessionLog.isEmpty()) appendLine("none yet")
        else sessionLog.forEach { appendLine(it) }
        appendLine("--- panel requests (path/status/bytes/cookie names) ---")
        if (requestLog.isEmpty()) appendLine("none yet")
        else requestLog.takeLast(60).forEach { appendLine(it) }
        appendLine(lastLoginDiagnostics ?: "FiberDeck login diagnostics: none yet")
        appendLine("--- feature page probes ---")
        if (probeLog.isEmpty()) {
            appendLine("none yet (connect first, then open each tab once)")
        } else {
            probeLog.forEach { appendLine(it) }
        }
        appendLine("--- write attempts (field names only) ---")
        if (writeLog.isEmpty()) {
            appendLine("none yet")
        } else {
            writeLog.forEach { appendLine(it) }
        }
        appendLine("--- page submit recipes (macfilter/ipincoming) ---")
        if (recipeLog.isEmpty()) {
            appendLine("none yet (open a device first)")
        } else {
            recipeLog.forEach { appendLine(it) }
        }
        appendLine("--- menu discovery ---")
        if (menuTreeLog.isEmpty()) {
            appendLine("none yet")
        } else {
            menuTreeLog.forEach { appendLine(it) }
        }
        appendLine(
            "discovered pages: " +
                discoveredPages.joinToString(", ").ifEmpty { "none" },
        )
        append(
            "identified pages: " + identifiedPages.entries
                .joinToString(", ") { "${it.key}=${it.value}" }
                .ifEmpty { "none" },
        )
    }

    internal inner class PanelSession {
        val host: String get() = this@RouterClient.host
        val discoveredPages: List<String> get() = this@RouterClient.discoveredPages
        val identifiedPages: MutableMap<String, String>
            get() = this@RouterClient.identifiedPages

        fun ensureDiscovered() {
            if (this@RouterClient.discoveredPages.isEmpty()) {
                this@RouterClient.discoveredPages = discoverPages()
            }
        }

        fun candidates(keyword: String, vararg static: String): List<String> =
            this@RouterClient.candidates(keyword, *static)

        /** Candidate paths matching any keyword, discovered first. */
        fun candidatesFor(keywords: List<String>, static: List<String>): List<String> {
            val discovered = this@RouterClient.discoveredPages.filter { path ->
                keywords.any { path.contains(it, ignoreCase = true) }
            }
            return (discovered + static).distinct()
                .filterNot { it in this@RouterClient.unavailablePaths }
        }

        fun isUnavailable(path: String): Boolean =
            path in this@RouterClient.unavailablePaths

        /** Fetches and parses one form page; null when missing/unreadable. */
        fun recordWriteResult(note: String) =
            this@RouterClient.recordWrite("write $note")

        fun recordRecipeSummary(label: String, page: PanelPage) =
            this@RouterClient.recordRecipe(label, page)

        fun fetchPage(path: String): PanelPage? {
            if (isUnavailable(path)) return null
            val response = fetch(path)
            recordProbe("page", path, response.body, response.code)
            if (response.code !in 200..299 || response.body.isBlank()) return null
            return PanelWrite.parsePage(path, response.body)
        }

        /**
         * Raw page fetch with its HTTP code (Batch 4 counter probe needs
         * to distinguish "page not in this firmware" from "page loaded
         * but carries no counters" for the honest unavailable message).
         * Throws SessionExpired / Unreachable like [fetch].
         */
        fun fetchRaw(path: String): Pair<Int, String> {
            val response = fetch(path)
            recordProbe("raw", path, response.body, response.code)
            return response.code to response.body
        }

        /**
         * Sends one write. The token comes from the form page, falling
         * back to the GetRandToken endpoints; with no token nothing is
         * sent ([PostOutcome.tokenMissing]). The POST is never resent on
         * a stale connection — an I/O error is reported and the caller
         * decides from read-back evidence.
         */
        fun postWrite(
            page: PanelPage,
            kind: CgiKind,
            xPath: String,
            fields: List<Pair<String, String>> = emptyList(),
            yPath: String? = null,
            yFields: List<Pair<String, String>> = emptyList(),
            actionPathOverride: String? = null,
            includeRequestFile: Boolean = true,
            tokenField: String = "X_HW_Token",
            rawAction: String? = null,
        ): PostOutcome {
            val fieldNames = (fields.map { "x." + it.first } +
                yFields.map { "y." + it.first }).joinToString(",")
            val token = page.token ?: fetchWriteToken() ?: run {
                recordWrite(
                    "write ${page.path} $kind fields=[$fieldNames] -> no token, not sent",
                )
                return PostOutcome(code = -1, tokenMissing = true)
            }
            val request = PanelWrite.buildWriteRequest(
                pagePath = page.path,
                kind = kind,
                xPath = xPath,
                fields = fields,
                token = token,
                yPath = yPath,
                yFields = yFields,
                actionPathOverride = actionPathOverride,
                includeRequestFile = includeRequestFile,
                tokenField = tokenField,
                rawAction = rawAction,
            )
            val response = try {
                http.request(
                    method = "POST",
                    path = request.path,
                    headers = panelHeaders(page.path) +
                        ("Content-Type" to "application/x-www-form-urlencoded"),
                    body = request.body.toByteArray(Charsets.UTF_8),
                    retryOnStaleConnection = false,
                )
            } catch (_: IOException) {
                http.close()
                recordWrite(
                    "write ${page.path} $kind fields=[$fieldNames] -> IO error",
                )
                return PostOutcome(code = -1, ioError = true)
            }
            val bytes = response.body.toByteArray(Charsets.UTF_8).size
            recordWrite(
                "write ${page.path} $kind fields=[$fieldNames] -> " +
                    "HTTP ${response.code}, $bytes bytes",
            )
            if (looksLikeLoginPage(response.body)) {
                loggedIn = false
                return PostOutcome(
                    code = response.code, sessionExpired = true,
                    responseBytes = bytes,
                )
            }
            return PostOutcome(code = response.code, responseBytes = bytes)
        }

        private fun fetchWriteToken(): String? {
            for (path in PanelWrite.tokenEndpointCandidates) {
                val response = runCatching { fetch(path) }.getOrNull() ?: continue
                if (response.code !in 200..299) continue
                PanelWrite.parseBareToken(response.body)?.let { return it }
            }
            return null
        }
    }

    private fun RouterSnapshot.isEmpty(): Boolean =
        deviceInfo !is PageResult.Ok && wan !is PageResult.Ok &&
            optical !is PageResult.Ok && devices !is PageResult.Ok

    private fun snapshotLocked(): RouterSnapshot {
        if (discoveredPages.isEmpty()) discoveredPages = discoverPages()
        val deviceInfo = fetchDeviceInfo()
        var wan = fetchWan()
        // ONT registered ONLINE is real evidence the fiber link is up;
        // never report "unknown" just because waninfo.asp's WAN table
        // shape was not readable. Label it as derived, not measured.
        val ontOnline = (deviceInfo as? PageResult.Ok)?.value
            ?.ontRegistrationStatus?.contains("online", true) == true
        if (ontOnline && wan !is PageResult.Ok) {
            wan = PageResult.Ok(
                listOf(
                    WanConnection(
                        name = "INTERNET",
                        serviceType = "INTERNET",
                        status = "Connected",
                    ),
                ),
            )
        }
        return RouterSnapshot(
            deviceInfo = deviceInfo,
            wan = wan,
            optical = fetchOptical(),
            devices = fetchDevices(),
            fetchedAtMillis = System.currentTimeMillis(),
            discoveredPages = discoveredPages,
        )
    }

    /**
     * Discovery-driven paths: exact `.asp` locations vary by firmware and
     * are mostly undocumented for the plain HG8245, so harvest the panel's
     * own menu links after login and merge them into candidate lists.
     */
    private var discoveredPages: List<String> = emptyList()

    /** Redacted menu walk (path -> frame/link count) for diagnostics. */
    internal val menuTreeLog = mutableListOf<String>()

    /**
     * Recursive frameset/menu discovery. /index.asp on this panel is a
     * 2242-byte frameset (title HUAWEI); the real menu lives in its
     * frame srcs (top/left/menu), and feature pages hide one level
     * deeper still. Breadth-first, bounded (depth 3, 40 fetches),
     * menu-like pages first. Result is cached for the session and
     * feature pages are identified by path keywords.
     */
    private fun discoverPages(): List<String> {
        val found = LinkedHashSet<String>()
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<Pair<String, Int>>()
        listOf(
            // The menu tree itself (confirmed V1R006): every feature
            // page path lives in this array, not in guessed candidates.
            // Two seeds only — no seed storm on the old server.
            "/js/asp/getMenuArray.asp",
            "/index.asp",
        ).forEach { queue.add(it to 0) }
        var fetches = 0
        while (queue.isNotEmpty() && fetches < 12) {
            val (path, depth) = queue.removeFirst()
            if (!visited.add(path)) continue
            val response = runCatching { fetch(path) }.getOrNull() ?: continue
            fetches++
            if (response.code !in 200..299 || response.body.isBlank()) continue
            val frames = Parsers.frameSources(response.body, path)
            val links = Parsers.harvestAspPaths(response.body, path)
            // Menu trees are often built by an external script; harvest
            // .asp paths from referenced .js files too (bounded).
            val scriptLinks = if (depth < 2) {
                Parsers.scriptSources(response.body, path)
                    .filter { it.endsWith(".js", true) }
                    .filter { !it.contains("jquery", true) }
                    .take(4)
                    .flatMap { script ->
                        if (fetches >= 12 || !visited.add(script)) {
                            emptyList()
                        } else {
                            fetches++
                            runCatching { fetch(script) }.getOrNull()
                                ?.takeIf { it.code in 200..299 }
                                ?.let { Parsers.harvestAspPaths(it.body, script) }
                                ?: emptyList()
                        }
                    }
            } else {
                emptyList()
            }
            val allLinks = (links + scriptLinks).distinct()
            val line = "menu $path -> frames ${frames.size}, links ${links.size}" +
                if (frames.isNotEmpty()) {
                    " [" + frames.joinToString(", ") + "]"
                } else {
                    ""
                }
            if (line !in menuTreeLog) menuTreeLog += line
            found.addAll(frames)
            found.addAll(allLinks)
            if (depth < 4) {
                val next = (frames + allLinks).filter { candidate ->
                    candidate !in visited && isMenuLike(candidate)
                }.distinct()
                // Frames first: they carry the menu tree.
                next.sortedByDescending { it in frames }
                    .forEach { queue.add(it to depth + 1) }
            }
            // One good frameset walk is enough; do not burn the old
            // single-threaded server on every seed once pages are known.
            // Never stop before the menu array itself was fetched.
            if (found.size >= 8 && depth == 0 && frames.isEmpty() &&
                "/js/asp/getMenuArray.asp" in visited
            ) {
                break
            }
        }
        identifyFeaturePages(found)
        return found.toList()
    }

    private fun isMenuLike(path: String): Boolean =
        listOf(
            "menu", "frame", "nav", "top", "left", "index", "main",
            "tree", "home", "status", "advanced", "system", "security",
            "wlan", "lan", "wan", "dhcp", "filter", "management",
            "account", "password", "reset", "amp", "bbsp", "ssmp",
        ).any { path.contains(it, ignoreCase = true) }

    /** Maps discovered paths to features by path keywords. */
    private fun identifyFeaturePages(pages: Set<String>) {
        val rules = listOf(
            "device information" to listOf("deviceinfo", "devinfo"),
            "WAN information" to listOf("waninfo"),
            "optical information" to listOf("opticinfo", "opticalinfo"),
            "connected devices" to listOf("userdevinfo", "lanuserinfo"),
            "wifi basic" to listOf(
                "wlanbasic", "wlanconfig", "basicwlan", "wlancfg",
                "wificonfig", "ssidconfig", "wlan/basic",
            ),
            "wifi advanced" to listOf("wlanadvanced", "advancedwlan", "wlanadv", "wlan/advanced", "advancedconfig"),
            "wifi security" to listOf("wlansecurity", "securitywlan"),
            "wifi status" to listOf("wlaninfo"),
            "mac filter" to listOf("wlanmacfilter", "macfilter"),
            "ip filter" to listOf("ipoutgoing", "ipfilter", "ipincoming"),
            "dhcp static" to listOf("dhcpstatic", "staticaddress", "staticip", "dhcp_static"),
            "dhcp server" to listOf("dhcpserver", "lanhostconfig", "dhcp"),
            "lan" to listOf("lanhost", "lanconfig", "laninfo"),
            "parental" to listOf("parentalcontrol", "parental", "urlfilter", "url_filter", "schedule"),
            "reboot" to listOf("reset", "reboot", "restart"),
            "modify password" to listOf(
                "modifypassword", "changepassword", "account",
            ),
            "traffic" to listOf(
                "traffic", "statistics", "ethinfo", "poninfo", "wlaninfo",
            ),
        )
        for ((feature, keywords) in rules) {
            if (identifiedPages.containsKey(feature)) continue
            pages.firstOrNull { path ->
                keywords.any { path.contains(it, ignoreCase = true) }
            }?.let { rememberPage(feature, it) }
        }
    }

    /** Discovered pages whose path mentions [keyword], then static guesses. */
    private fun candidates(keyword: String, vararg static: String): List<String> {
        val confirmed = identifiedPages.values.filter {
            it.contains(keyword, ignoreCase = true)
        }
        val discovered = discoveredPages.filter {
            it.contains(keyword, ignoreCase = true)
        }.sortedByDescending { it.contains("/status/", ignoreCase = true) }
        val known = (confirmed + discovered).distinct()
        // Known-good path exists: never burn requests on guesses.
        if (known.isNotEmpty()) return known.take(3)
        return static.toList().distinct().take(4)
    }

    // ---- per-feature fetches + mapping -----------------------------------
    // Confirmed on the user's plain HG8245 (2026-12-30 diagnostics):
    //   /html/status/deviceinfo.asp  (ONTUserService, ONTInfo, stDeviceInfo)
    //   /html/status/waninfo.asp     (PONPackageInfo, dhcpmainst, stLanHostInfo)
    //   /html/status/opticinfo.asp   (stOpticInfo)
    //   /html/status/userdevinfo.asp (USERDevice)
    // Status paths go first; discovered menu pages precede static guesses.

    private fun fetchDevices(): PageResult<List<ConnectedDevice>> = fetchFirst(
        feature = "connected devices",
        candidates = candidates(
            "userdev",
            "/html/status/userdevinfo.asp",
            "/html/bbsp/common/GetLanUserDevInfo.asp",
            "/html/bbsp/userdevinfo/userdevinfo.asp",
            "/html/bbsp/common/userdevinfo.asp",
            "/html/userdevinfo.asp",
            "/html/status/lanuserinfo.asp",
            "/html/bbsp/common/lanuserinfo.asp",
        ),
    ) { body -> parseUserDevices(body) }

    internal fun parseUserDevices(body: String): List<ConnectedDevice>? {
        val records = Parsers.jsRecords(body).filter {
            it.constructor.contains("USERDevice", true) ||
                it.constructor.contains("UserDev", true)
        }.ifEmpty {
            Parsers.jsRecords(body).filter { record ->
                record.args.any { Parsers.findMac(it) != null } &&
                    record.args.any { Parsers.findIpv4(it) != null }
            }
        }
        if (records.isEmpty()) return null
        val devices = records.mapNotNull { record ->
            val f = record.fields
            val a = record.args
            fun arg(i: Int): String? =
                Parsers.cleanValue(a.getOrNull(i))
            // Field-mapped first (exact), documented positional order as
            // fallback: Domain, IpAddr, MacAddr, Port, IpType, DevType,
            // DevStatus, PortType, Time, HostName, IPv4Enabled,
            // IPv6Enabled, DeviceType.
            val ip = f.pick("IpAddr", "IPAddress", "IPAddr", "Ip")
                ?.let { Parsers.findIpv4(it) }
                ?: a.firstNotNullOfOrNull { Parsers.findIpv4(it) }
            val mac = f.pick("MacAddr", "MACAddress", "Mac")
                ?.let { Parsers.findMac(it) }
                ?: a.firstNotNullOfOrNull { Parsers.findMac(it) }
            if (ip == null && mac == null) return@mapNotNull null
            val port = f.pick("Port", "Interface", "AccessInterface") ?: arg(3)
            val portType = f.pick("PortType", "AccessType", "LinkType") ?: arg(7)
            val status = f.pick("DevStatus", "Status", "Active", "Online") ?: arg(6)
            val hostName = f.pick("HostName", "DeviceName", "Name") ?: arg(9)
            ConnectedDevice(
                hostName = hostName?.takeUnless {
                    it.equals(ip, true) || it.equals(mac, true)
                },
                ipAddress = ip,
                macAddress = mac,
                linkType = when {
                    port?.contains("SSID", true) == true ||
                        portType?.contains("WLAN", true) == true ||
                        portType?.contains("WIFI", true) == true ||
                        port?.contains("WLAN", true) == true -> LinkType.WIFI
                    port?.contains("LAN", true) == true ||
                        port?.contains("ETH", true) == true ||
                        portType?.contains("ETH", true) == true ||
                        portType?.contains("LAN", true) == true -> LinkType.LAN
                    else -> LinkType.UNKNOWN
                },
                online = status?.let {
                    when {
                        it.contains("offline", true) -> false
                        it.contains("online", true) -> true
                        it == "1" || it.equals("true", true) -> true
                        it == "0" || it.equals("false", true) -> false
                        else -> null
                    }
                },
                connectedSeconds = Parsers.parseDurationSeconds(
                    f.pick("Time", "OnlineTime", "Duration", "LeaseTime") ?: arg(8),
                ),
                ssid = port?.takeIf { it.contains("SSID", true) },
            )
        }
        return devices.ifEmpty { null }
    }

    private fun fetchDeviceInfo(): PageResult<DeviceInfo> = fetchFirst(
        feature = "device information",
        candidates = candidates(
            "deviceinfo",
            "/html/status/deviceinfo.asp",
            "/html/ssmp/deviceinfo/deviceinfo.asp",
            "/html/bbsp/common/deviceinfo.asp",
            "/deviceinfo.asp",
            "/html/deviceinfo.asp",
            "/html/status/devinfo.asp",
            "/html/information/deviceinfo.asp",
            "/html/ssmp/deviceinfo.asp",
        ),
    ) { body -> parseDeviceInfo(body) }

    private fun parseDeviceInfo(body: String): DeviceInfo? {
        val records = Parsers.jsRecords(body).filter {
            it.constructor.contains("DeviceInfo", true) ||
                it.constructor.contains("ONTInfo", true) ||
                it.constructor.contains("ONTUserService", true)
        }
        val merged = LinkedHashMap<String, String>()
        records.forEach { record ->
            record.fields.forEach { (k, v) -> merged.putIfAbsent(k, v) }
        }
        Parsers.propertyAssignments(body).values.forEach { props ->
            props.forEach { (k, v) -> merged.putIfAbsent(k, v) }
        }
        val labels = Parsers.labelValues(body)
        // V1R006 deviceinfo vars: cpuUsed, memUsed, dev_uptime.
        val vars = Parsers.varAssignments(body)
        val allArgs = records.flatMap { it.args }
        val ontSn = Regex("""OntSN\s*=\s*['"]([^'"]+)['"]""")
            .find(body)?.groupValues?.get(1)
        fun pick(vararg names: String): String? = merged.pick(*names)
        val model = pick(
            "ModelName", "ProductClass", "ProductName", "DeviceType",
            "Model", "OntModel", "EquipmentID",
        ) ?: labels.find("product name", "device type", "model")
            ?.let { Parsers.cleanValue(it) }
            ?: allArgs.firstOrNull {
                Parsers.cleanValue(it)?.let { v ->
                    v.contains("HG", true) || v.contains("EchoLife", true)
                } == true
            }?.let { Parsers.cleanValue(it) }
        val software = pick(
            "SoftwareVersion", "FirmwareVersion", "MainSoftwareVersion",
            "Version", "Software",
        ) ?: labels.find("software version", "firmware")
            ?.let { Parsers.cleanValue(it) }
            ?: allArgs.firstOrNull {
                it.contains("V1R", true) || it.contains("V2R", true) ||
                    it.contains("V3R", true) || it.contains("V5R", true)
            }?.let { Parsers.cleanValue(it) }
        val info = DeviceInfo(
            productName = model,
            description = pick("Description", "DeviceDescription")
                ?: labels.find("description")?.let { Parsers.cleanValue(it) },
            serialNumber = pick(
                "SerialNumber", "SerialNo", "SN", "OntSN", "PONSerialNumber",
            ) ?: labels.find("serial number")?.let { Parsers.cleanValue(it) }
                ?: ontSn?.let { Parsers.cleanValue(it) },
            macAddress = pick("MACAddress", "MacAddr", "Mac")
                ?.let { Parsers.findMac(it) }
                ?: labels.find("mac")?.let { Parsers.findMac(it) }
                ?: allArgs.firstNotNullOfOrNull { Parsers.findMac(it) },
            hardwareVersion = pick("HardwareVersion", "Hardware", "BoardVersion")
                ?: labels.find("hardware version")?.let { Parsers.cleanValue(it) },
            softwareVersion = software,
            cpuUsagePercent = Parsers.parseInt(
                pick("CPUUsage", "CpuUsage", "CPU") ?: vars["cpuUsed"]
                    ?: labels.find("cpu usage", "cpu"),
            )?.takeIf { it in 0..100 },
            memoryUsagePercent = Parsers.parseInt(
                pick("MemoryUsage", "MemUsage", "Memory") ?: vars["memUsed"]
                    ?: labels.find("memory usage", "memory"),
            )?.takeIf { it in 0..100 },
            uptimeSeconds = Parsers.parseDurationSeconds(
                pick("UpTime", "Uptime", "RunningTime", "DeviceUpTime")
                    ?: vars["dev_uptime"] ?: vars["uptime"]
                    ?: labels.find("uptime", "running time"),
            ),
            ontRegistrationStatus = pick(
                "RegistrationStatus", "OntStatus", "RegisterStatus", "Status",
            )?.takeIf {
                it.contains("regist", true) || it.contains("online", true) ||
                    it.contains("offline", true) || it == "1" || it == "0"
            } ?: labels.find("registration status", "ont status")
                ?.let { Parsers.cleanValue(it) },
        )
        val anyValue = listOf(
            info.productName, info.serialNumber, info.macAddress,
            info.hardwareVersion, info.softwareVersion,
        ).any { it != null }
        return if (anyValue) info else null
    }

    private fun fetchWan(): PageResult<List<WanConnection>> = fetchFirst(
        feature = "WAN information",
        candidates = candidates(
            "waninfo",
            "/html/status/waninfo.asp",
            "/html/bbsp/waninfo/waninfo.asp",
            "/html/bbsp/common/waninfo.asp",
            "/html/bbsp/wan/waninfo.asp",
            "/html/waninfo.asp",
            "/html/wan/waninfo.asp",
            "/html/status/wan.asp",
        ),
    ) { body -> parseWan(body + externalScriptBodies(body, "/html/status/waninfo.asp")) }

    /**
     * Bodies of external scripts a page references. On V1R006 the WAN
     * data itself lives in /common/ .asp script includes
     * (wan_list.asp, wan_address_acquire.asp, ont_state.asp, …), so
     * .asp includes are fetched too, not just .js. Each is recorded
     * in diagnostics by shape only.
     */
    private fun externalScriptBodies(body: String, basePath: String): String =
        Parsers.scriptSources(body, basePath)
            .filter {
                (it.endsWith(".js", true) || it.endsWith(".asp", true)) &&
                    !it.contains("jquery", true)
            }
            .filter { it.contains("/common/", true) || it.endsWith(".asp", true) }
            .sortedByDescending { it.contains("/common/", true) }
            .take(6)
            .joinToString("\n") { script ->
                val response = runCatching { fetch(script) }.getOrNull()
                if (response != null) {
                    recordProbe("common script", script, response.body, response.code)
                }
                response?.takeIf { it.code in 200..299 }?.body ?: ""
            }

    internal fun parseWan(body: String): List<WanConnection>? {
        val connections = mutableListOf<WanConnection>()
        // 1) Property-assignment objects: CurrentWan.Status = 'Connected'
        //    (the confirmed waninfo.asp shape; its table is document.write
        //    templates referencing CurrentWan.*).
        for ((objName, props) in Parsers.propertyAssignments(body)) {
            val looksWan = objName.contains("Wan", true) ||
                props.keys.any {
                    Parsers.normalizeKey(it) in setOf(
                        "status", "ipv4ipaddress", "ipaddress", "wanname",
                        "servicetype", "connectionstatus",
                    )
                }
            if (!looksWan) continue
            wanFromFields(props)?.let { connections += it }
        }
        // 2) Constructor records with WAN-ish fields (any constructor:
        //    stWan* definitions may not carry "Wan" in the name).
        if (connections.isEmpty()) {
            for (record in Parsers.jsRecords(body)) {
                val fields = record.fields
                val looksWan = record.constructor.contains("Wan", true) ||
                    fields.keys.any {
                        val k = Parsers.normalizeKey(it)
                        k.contains("wan") || k == "connectionstatus" ||
                            k in setOf(
                                "ipv4ipaddress", "ipaddress", "servicetype",
                                "defaultgateway", "vlanid",
                            )
                    }
                if (!looksWan) continue
                wanFromFields(fields)?.let { connections += it }
                    ?: wanFromArgs(record.args)?.let { connections += it }
            }
        }
        // 3) Confirmed V1R006 waninfo.asp shape: dhcpmainst(domain,
        //    enable, _) + PONPackageInfo(_,PacketsSent,PacketsReceived)
        //    + stLanHostInfo(domain,ipaddr,subnetmask). enable=1 on an
        //    INTERNET domain is the WAN-up evidence; the LAN host
        //    address is NOT the WAN IP and is never labelled as such.
        if (connections.isEmpty()) {
            val records = Parsers.jsRecords(body)
            val dhcp = records.firstOrNull {
                it.constructor.contains("dhcpmain", true)
            }
            if (dhcp != null) {
                val domain = dhcp.fields.pick("domain") ?: dhcp.args.getOrNull(0)
                val enable = dhcp.fields.pick("enable", "Enable")
                    ?: dhcp.args.getOrNull(1)
                val pon = records.firstOrNull {
                    it.constructor.contains("PONPackage", true)
                }
                connections += WanConnection(
                    name = domain?.let { Parsers.cleanValue(it) }
                        ?.substringAfterLast('.')
                        ?.takeIf { it.length in 2..80 },
                    serviceType = when {
                        domain?.contains("INTERNET", true) == true -> "INTERNET"
                        domain?.contains("TR069", true) == true -> "TR069"
                        else -> "INTERNET"
                    },
                    status = when (enable?.trim()) {
                        "1", "true", "True" -> "Connected"
                        "0", "false", "False" -> "Disconnected"
                        else -> null
                    },
                    bytesSent = null,
                    bytesReceived = null,
                    packetsSent = Parsers.parseLong(
                        pon?.fields?.pick("PacketsSent")
                            ?: pon?.args?.getOrNull(1),
                    ),
                    packetsReceived = Parsers.parseLong(
                        pon?.fields?.pick("PacketsReceived")
                            ?: pon?.args?.getOrNull(2),
                    ),
                )
            }
        }
        if (connections.isNotEmpty()) {
            // Enrich from every other WAN-ish record/property set in
            // the page + /common script bodies (wan_list.asp carries
            // IP/gateway/DNS/VLAN/uptime/bytes; dhcpmainst only proved
            // the connection is up). Non-null fields win; nothing is
            // invented.
            val extras = mutableListOf<WanConnection>()
            for ((_, props) in Parsers.propertyAssignments(body)) {
                wanFromFields(props)?.let { extras += it }
            }
            for (record in Parsers.jsRecords(body)) {
                // LAN host info is not WAN data; its ipaddr must never
                // be mislabelled as the WAN IP.
                if (record.constructor.contains("LanHost", true) ||
                    record.constructor.contains("dhcpmain", true)
                ) {
                    continue
                }
                wanFromFields(record.fields)?.let { extras += it }
            }
            val vars = Parsers.varAssignments(body)
            val dnsFromVars = Parsers.dnsServersFromVars(vars, body)
            return connections.map { base ->
                var merged = base
                for (extra in extras) merged = mergeWan(merged, extra)
                if (merged.dnsServers.isEmpty() && dnsFromVars.isNotEmpty()) {
                    merged = merged.copy(dnsServers = dnsFromVars)
                }
                merged
            }.distinctBy {
                listOf(it.name, it.ipAddress, it.status).joinToString("|")
            }
        }
        // 4) Visible label table (scripts already stripped by labelValues,
        //    so document.write templates cannot leak in as values).
        val labels = Parsers.labelValues(body)
        val ip = labels.find("ip address")?.let { Parsers.findIpv4(it) }
        val status = labels.find("connection status", "status")
            ?.let { Parsers.cleanValue(it) }
            ?.takeIf {
                it.contains("connect", true) || it.contains("up", true) ||
                    it.contains("down", true)
            }
        if (ip == null && status == null) return null
        return listOf(
            WanConnection(
                name = labels.find("wan name", "connection name")
                    ?.let { Parsers.cleanValue(it) },
                serviceType = labels.find("service type", "service")
                    ?.let { Parsers.cleanValue(it) },
                status = status,
                ipAddress = ip,
                subnetMask = labels.find("subnet mask", "mask")
                    ?.let { Parsers.findIpv4(it) },
                gateway = labels.find("gateway")?.let { Parsers.findIpv4(it) },
                dnsServers = labels.find("dns")
                    ?.let {
                        Regex("""(\d{1,3}\.){3}\d{1,3}""").findAll(it)
                            .map { m -> m.value }.toList()
                    }
                    ?: emptyList(),
                vlanId = labels.find("vlan")?.let { Parsers.cleanValue(it) },
                ipMode = labels.find("ip acquisition", "address mode")
                    ?.let { Parsers.cleanValue(it) },
            ),
        )
    }

    /** Fills null fields of [base] from [extra]; base values win. */
    private fun mergeWan(base: WanConnection, extra: WanConnection): WanConnection =
        base.copy(
            name = base.name ?: extra.name,
            serviceType = base.serviceType ?: extra.serviceType,
            status = when {
                extra.status?.contains("connect", true) == true &&
                    extra.status?.contains("disconnect", true) != true ->
                    extra.status
                else -> base.status ?: extra.status
            },
            ipAddress = base.ipAddress ?: extra.ipAddress,
            subnetMask = base.subnetMask ?: extra.subnetMask,
            gateway = base.gateway ?: extra.gateway,
            dnsServers = base.dnsServers.ifEmpty { extra.dnsServers },
            vlanId = base.vlanId ?: extra.vlanId,
            ipMode = base.ipMode ?: extra.ipMode,
            uptimeSeconds = base.uptimeSeconds ?: extra.uptimeSeconds,
            bytesSent = base.bytesSent ?: extra.bytesSent,
            bytesReceived = base.bytesReceived ?: extra.bytesReceived,
            packetsSent = base.packetsSent ?: extra.packetsSent,
            packetsReceived = base.packetsReceived ?: extra.packetsReceived,
        )

    /** WAN mapping from a field map (record fields or CurrentWan props). */
    private fun wanFromFields(fields: Map<String, String>): WanConnection? {
        fun pick(vararg names: String): String? = fields.pick(*names)
        val status = pick("Status", "ConnectionStatus", "WanStatus", "State")
            ?.takeIf {
                it.contains("connect", true) || it.equals("Up", true) ||
                    it.equals("Down", true) || it.equals("Online", true) ||
                    it.equals("Offline", true)
            }
        val ip = pick(
            "IPv4IPAddress", "IPAddress", "IPAddr", "IPv4Address", "Address",
            "ExternalIPAddress", "WanIPAddress", "IPv4Addr",
        )?.let { Parsers.findIpv4(it) }
        val name = pick("WanName", "Name", "ConnectionName", "ServiceName")
            ?.takeUnless { Parsers.findIpv4(it) == it }
        val hasPackets = pick("PacketsSent", "PacketsReceived") != null
        if (status == null && ip == null && name == null && !hasPackets) {
            return null
        }
        val dnsRaw = listOfNotNull(
            pick(
                "DNSServers", "DnsServers", "DNS", "PrimaryDNS", "DnsServer",
                "DNSServer1", "MainPriDNS", "DnsServerList", "MainDnss",
                "DNSServerList", "IPv4DNSServers", "Dns1", "DNS1",
            ),
            pick(
                "SecondaryDNS", "DnsServer2", "DNSServer2", "MainSecDNS",
                "Dns2", "DNS2",
            ),
        ).joinToString(",")
        val vlan = pick("VLANID", "VlanId", "VLAN", "VID", "X_HW_VLAN", "VlanIDMark")
        val priority = pick("Priority", "VLANPriority", "PBit", "Pri8021", "DefaultPriority")
        return WanConnection(
            name = name,
            serviceType = pick("ServiceType", "Service", "WanType", "ServiceList")
                ?: name?.let {
                    when {
                        it.contains("INTERNET", true) -> "INTERNET"
                        it.contains("TR069", true) -> "TR069"
                        it.contains("IPTV", true) -> "IPTV"
                        it.contains("VOICE", true) -> "VOICE"
                        else -> null
                    }
                },
            status = status,
            ipAddress = ip,
            subnetMask = pick("SubnetMask", "Mask", "IPv4SubnetMask")
                ?.let { Parsers.findIpv4(it) },
            gateway = pick(
                "DefaultGateway", "Gateway", "IPv4Gateway", "GatewayAddress",
            )?.let { Parsers.findIpv4(it) },
            dnsServers = Regex("""(\d{1,3}\.){3}\d{1,3}""").findAll(dnsRaw)
                .map { it.value }.distinct().toList(),
            vlanId = when {
                vlan != null && priority != null -> "$vlan / $priority"
                else -> vlan
            },
            ipMode = pick(
                "AddressingType", "IPMode", "AddressMode", "ConnectionType",
                "IPAcquisition", "Mode",
            )?.takeUnless { Parsers.findIpv4(it) == it },
            uptimeSeconds = Parsers.parseDurationSeconds(
                pick("Uptime", "UpTime", "ConnectedTime", "Duration", "OnlineTime", "ConnectionUpTime"),
            )?.takeIf { it > 0 },
            bytesSent = Parsers.parseLong(
                pick("BytesSent", "TxBytes", "SentBytes", "TotalBytesSent"),
            ),
            bytesReceived = Parsers.parseLong(
                pick("BytesReceived", "RxBytes", "ReceivedBytes", "TotalBytesReceived"),
            ),
            packetsSent = Parsers.parseLong(
                pick("PacketsSent", "TxPackets", "SentPackets"),
            ),
            packetsReceived = Parsers.parseLong(
                pick("PacketsReceived", "RxPackets", "ReceivedPackets"),
            ),
        )
    }

    /** Heuristic WAN mapping: field order varies, so match by shape. */
    private fun wanFromArgs(args: List<String>): WanConnection? {
        val clean = args.mapNotNull { Parsers.cleanValue(it) }
        if (clean.isEmpty()) return null
        val name = clean.firstOrNull {
            it.contains("INTERNET", true) || it.contains("_R_VID_", true) ||
                it.contains("TR069", true) || it.contains("IPTV", true) ||
                it.contains("VOICE", true)
        }
        val status = clean.firstOrNull {
            it.equals("Connected", true) || it.equals("Disconnected", true) ||
                it.equals("Connecting", true)
        }
        val ips = clean.mapNotNull { Parsers.findIpv4(it) }.distinct()
        if (name == null && status == null && ips.isEmpty()) return null
        val service = clean.firstOrNull {
            it in setOf("INTERNET", "TR069", "IPTV", "VOICE", "MANAGEMENT")
        } ?: name?.let {
            when {
                it.contains("INTERNET", true) -> "INTERNET"
                it.contains("TR069", true) -> "TR069"
                it.contains("IPTV", true) -> "IPTV"
                it.contains("VOICE", true) -> "VOICE"
                else -> null
            }
        }
        return WanConnection(
            name = name,
            serviceType = service,
            status = status,
            ipAddress = ips.firstOrNull { !it.startsWith("255.") },
            subnetMask = ips.firstOrNull { it.startsWith("255.") },
            gateway = ips.drop(1).firstOrNull { !it.startsWith("255.") },
            dnsServers = ips.drop(2).filterNot { it.startsWith("255.") },
            vlanId = clean.firstOrNull { it.matches(Regex("""\d{1,4}/\d""")) },
        )
    }

    private fun fetchOptical(): PageResult<OpticalInfo> = fetchFirst(
        feature = "optical information",
        candidates = candidates(
            "optic",
            "/html/status/opticinfo.asp",
            "/html/ssmp/opticinfo/opticinfo.asp",
            "/html/bbsp/common/opticinfo.asp",
            "/html/ssmp/opticalinfo/opticalinfo.asp",
            "/html/opticinfo.asp",
            "/html/status/opticalinfo.asp",
            "/html/ssmp/opticinfo.asp",
        ),
    ) { body -> parseOptical(body) }

    internal fun parseOptical(body: String): OpticalInfo? {
        val merged = LinkedHashMap<String, String>()
        val opticRecords = Parsers.jsRecords(body)
            .filter { it.constructor.contains("Optic", true) }
        opticRecords.forEach { record ->
            record.fields.forEach { (k, v) -> merged.putIfAbsent(k, v) }
        }
        // Positional fallback for the confirmed V1R006 shape:
        // stOpticInfo(domain,transOpticPower,revOpticPower,voltage,
        // temperature,bias,rfRxPower,rfOutputPower).
        opticRecords.firstOrNull()?.args?.let { a ->
            listOf(
                "transOpticPower", "revOpticPower", "voltage",
                "temperature", "bias",
            ).forEachIndexed { i, name ->
                a.getOrNull(i + 1)?.let { merged.putIfAbsent(name, it) }
            }
        }
        Parsers.propertyAssignments(body).values.forEach { props ->
            props.forEach { (k, v) -> merged.putIfAbsent(k, v) }
        }
        val labels = Parsers.labelValues(body)
        fun dbm(raw: String?, range: ClosedFloatingPointRange<Double>): Double? =
            Parsers.parseDouble(raw)?.takeIf { it in range }
        val rx = dbm(
            merged.pick(
                "revOpticPower", "RxPower", "RXPower", "ReceivePower",
                "RxOpticalPower", "RecvOpticPower", "OpticalRxPower",
            )
                ?: labels.find("rx optical power", "receive optical", "rx power"),
            -50.0..0.0,
        )
        val tx = dbm(
            merged.pick(
                "transOpticPower", "TxPower", "TXPower", "TransmitPower",
                "TxOpticalPower", "OpticalTxPower",
            )
                ?: labels.find("tx optical power", "transmit optical", "tx power"),
            -20.0..15.0,
        )
        val voltageRaw = Parsers.parseDouble(
            merged.pick("Voltage", "WorkingVoltage", "SupplyVoltage")
                ?: labels.find("working voltage", "voltage"),
        )
        val biasRaw = Parsers.parseDouble(
            merged.pick("bias", "BiasCurrent", "Bias", "TxBiasCurrent")
                ?: labels.find("bias current", "bias"),
        )
        val tempRaw = Parsers.parseDouble(
            merged.pick("Temperature", "WorkingTemperature", "Temp")
                ?: labels.find("working temperature", "temperature"),
        )
        val info = OpticalInfo(
            txPowerDbm = tx,
            rxPowerDbm = rx,
            // Panel reports mV on some firmware, volts on others.
            voltageMv = voltageRaw?.let {
                if (it in 0.1..10.0) (it * 1000).toInt() else it.toInt()
            }?.takeIf { it in 100..10000 },
            biasCurrentMa = biasRaw?.toInt()?.takeIf { it in 0..200 },
            temperatureC = tempRaw?.toInt()?.takeIf { it in -40..150 },
            sendingStatus = merged.pick("SendingStatus", "OpticalStatus", "Status")
                ?.takeIf {
                    it.contains("normal", true) || it.contains("abnormal", true) ||
                        it.contains("sending", true)
                }
                ?: labels.find("sending status", "optical signal")
                    ?.let { Parsers.cleanValue(it) },
        )
        if (info.rxPowerDbm != null || info.txPowerDbm != null) return info
        // Fallback: bare dBm values anywhere on the page.
        val dbmValues = Regex("""(-?\d+(?:\.\d+)?)\s*dBm""", RegexOption.IGNORE_CASE)
            .findAll(body).mapNotNull { it.groupValues[1].toDoubleOrNull() }
            .toList()
        if (dbmValues.isEmpty()) return null
        return OpticalInfo(
            txPowerDbm = dbmValues.firstOrNull { it in -10.0..10.0 },
            rxPowerDbm = dbmValues.firstOrNull { it in -40.0..-5.0 },
            voltageMv = null, biasCurrentMa = null,
            temperatureC = null, sendingStatus = null,
        )
    }
}

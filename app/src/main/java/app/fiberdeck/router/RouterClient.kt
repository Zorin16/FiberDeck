package app.fiberdeck.router

import app.fiberdeck.router.Parsers.find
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
) {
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

    internal fun loginLocked() {
        val diag = LoginDiagnostics()
        // Fresh connection so token + login share one socket.
        http.close()
        http.clearCookies()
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
    private fun fetch(path: String): HttpResponse {
        val response = try {
            http.request("GET", path, headers = panelHeaders("/index.asp"))
        } catch (e: IOException) {
            throw RouterException.Unreachable(host, e)
        }
        if (looksLikeLoginPage(response.body)) {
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
            val response = fetch(path)
            recordProbe(feature, path, response.body, response.code)
            if (response.code == 404 || response.body.isBlank()) continue
            if (response.code !in 200..299) continue
            sawPage = true
            parse(response.body)?.let { return PageResult.Ok(it) }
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
                snapshotLocked()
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
    )

    /**
     * Authenticated panel access for the Batch 2 write engine. All calls
     * run on the client's single socket under its mutex.
     */
    /** Feature name -> page path that identified itself this session. */
    internal val identifiedPages = mutableMapOf<String, String>()

    /**
     * Redacted per-feature page probe shapes (path, HTTP code, size,
     * title, constructor names) for the one-tap full diagnostics
     * report. Never page values, credentials, cookies or hashes.
     */
    internal val probeLog = mutableListOf<String>()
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
        while (probeLog.size > 120) probeLog.removeAt(0)
    }

    /** One complete redacted report: login scheme + feature probes. */
    fun fullDiagnostics(): String = buildString {
        appendLine(lastLoginDiagnostics ?: "FiberDeck login diagnostics: none yet")
        appendLine("--- feature page probes ---")
        if (probeLog.isEmpty()) {
            appendLine("none yet (connect first, then open each tab once)")
        } else {
            probeLog.forEach { appendLine(it) }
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
        }

        /** Fetches and parses one form page; null when missing/unreadable. */
        fun fetchPage(path: String): PanelPage? {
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
        ): PostOutcome {
            val token = page.token ?: fetchWriteToken()
                ?: return PostOutcome(code = -1, tokenMissing = true)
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
                return PostOutcome(code = -1, ioError = true)
            }
            if (looksLikeLoginPage(response.body)) {
                loggedIn = false
                return PostOutcome(code = response.code, sessionExpired = true)
            }
            return PostOutcome(code = response.code)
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

    private fun snapshotLocked(): RouterSnapshot {
        discoveredPages = discoverPages()
        return RouterSnapshot(
            deviceInfo = fetchDeviceInfo(),
            wan = fetchWan(),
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

    private fun discoverPages(): List<String> {
        val found = LinkedHashSet<String>()
        fun harvest(body: String, basePath: String) {
            Regex("""["']([^"'\s]+\.asp[^"']*)["']""", RegexOption.IGNORE_CASE)
                .findAll(body)
                .forEach { match ->
                    val raw = match.groupValues[1].substringBefore('?').trim()
                    val normalized = when {
                        raw.startsWith("http://") || raw.startsWith("https://") ->
                            "/" + raw.substringAfter("://").substringAfter('/', "")
                        raw.startsWith("/") -> raw
                        raw.startsWith("../") -> {
                            // Resolve ../ against the linking page's directory.
                            var dir = basePath.substringBeforeLast('/', "")
                            var rest = raw
                            while (rest.startsWith("../")) {
                                dir = dir.substringBeforeLast('/', "")
                                rest = rest.removePrefix("../")
                            }
                            "$dir/$rest"
                        }
                        raw.startsWith("html/") -> "/$raw"
                        else -> {
                            val dir = basePath.substringBeforeLast('/', "")
                            if (dir.isEmpty()) "/$raw" else "$dir/$raw"
                        }
                    }
                    if (normalized.length > 5) found.add(normalized)
                }
        }
        for (seed in listOf("/index.asp", "/html/index.asp", "/frame.asp", "/html/frame.asp", "/menu.asp", "/html/menu.asp", "/")) {
            val response = runCatching { fetch(seed) }.getOrNull() ?: continue
            if (response.code !in 200..299) continue
            harvest(response.body, seed)
            if (found.isNotEmpty()) break
        }
        // Second level (Batch 2): config pages hide behind menu/frame
        // pages, so follow a bounded set of those and harvest their links.
        val menuPages = found.filter { path ->
            listOf("menu", "frame", "nav", "top", "left", "index")
                .any { path.contains(it, ignoreCase = true) }
        }.take(10)
        for (menuPath in menuPages) {
            val response = runCatching { fetch(menuPath) }.getOrNull() ?: continue
            if (response.code in 200..299) harvest(response.body, menuPath)
        }
        return found.toList()
    }

    /** Discovered pages whose path mentions [keyword], then static guesses. */
    private fun candidates(keyword: String, vararg static: String): List<String> {
        val discovered = discoveredPages.filter {
            it.contains(keyword, ignoreCase = true)
        }
        return (discovered + static.toList()).distinct()
    }

    // ---- per-feature fetches + mapping -----------------------------------
    // Candidate paths: devices page is HIGH confidence (multiple sources);
    // the rest are firmware-family candidates pending on-device capture.
    // See PROTOCOL.md.

    private fun fetchDevices(): PageResult<List<ConnectedDevice>> {
        // This priming request makes some firmware refresh device state.
        runCatching { fetch("/html/bbsp/common/lanuserinfo.asp") }
            .onFailure { if (it is RouterException.SessionExpired) throw it }
        return fetchFirst(
            feature = "connected devices",
            candidates = candidates(
                "userdev",
                "/html/bbsp/common/GetLanUserDevInfo.asp",
                "/html/bbsp/userdevinfo/userdevinfo.asp",
                "/html/bbsp/common/userdevinfo.asp",
                "/html/status/userdevinfo.asp",
                "/html/userdevinfo.asp",
                "/html/bbsp/common/lanuserinfo.asp",
                "/html/status/lanuserinfo.asp",
            ),
        ) { body -> parseUserDevices(body) }
    }

    private fun parseUserDevices(body: String): List<ConnectedDevice>? {
        val objects = Parsers.jsObjects(body, "USERDevice")
            .ifEmpty { Parsers.jsObjects(body, "UserDev") }
            // Old-panel fallback: any constructor row carrying both a
            // MAC and an IPv4 is a device row, whatever its name.
            .ifEmpty {
                Parsers.jsObjects(body).filter { obj ->
                    obj.args.any { Parsers.findMac(it) != null } &&
                        obj.args.any { Parsers.findIpv4(it) != null }
                }
            }
        if (objects.isEmpty()) return null
        return objects.map { obj ->
            val a = obj.args
            // Documented order (MEDIUM-HIGH): Domain, IpAddr, MacAddr, Port,
            // IpType, DevType, DevStatus, PortType, Time, HostName,
            // IPv4Enabled, IPv6Enabled, DeviceType.
            fun arg(i: Int): String? = a.getOrNull(i)?.takeIf { it.isNotBlank() && it != "--" }
            val port = arg(3)
            val portType = arg(7)
            ConnectedDevice(
                hostName = arg(9),
                ipAddress = arg(1)?.let { Parsers.findIpv4(it) } ?: arg(1),
                macAddress = arg(2)?.let { Parsers.findMac(it) } ?: arg(2),
                linkType = when {
                    port?.contains("SSID", true) == true ||
                        portType?.contains("WLAN", true) == true ||
                        portType?.contains("WIFI", true) == true -> LinkType.WIFI
                    port?.contains("LAN", true) == true ||
                        port?.contains("ETH", true) == true ||
                        portType?.contains("ETH", true) == true -> LinkType.LAN
                    else -> LinkType.UNKNOWN
                },
                online = arg(6)?.let {
                    when {
                        it.contains("online", true) && !it.contains("offline", true) -> true
                        it.contains("offline", true) -> false
                        it == "1" -> true
                        it == "0" -> false
                        else -> null
                    }
                },
                connectedSeconds = Parsers.parseDurationSeconds(arg(8)),
                ssid = port?.takeIf { it.contains("SSID", true) },
            )
        }
    }

    private fun fetchDeviceInfo(): PageResult<DeviceInfo> = fetchFirst(
        feature = "device information",
        candidates = candidates(
            "deviceinfo",
            "/html/ssmp/deviceinfo/deviceinfo.asp",
            "/html/status/deviceinfo.asp",
            "/html/bbsp/common/deviceinfo.asp",
            "/deviceinfo.asp",
            "/html/deviceinfo.asp",
            "/html/status/devinfo.asp",
            "/html/information/deviceinfo.asp",
            "/html/ssmp/deviceinfo.asp",
        ),
    ) { body -> parseDeviceInfo(body) }

    private fun parseDeviceInfo(body: String): DeviceInfo? {
        val labels = Parsers.labelValues(body)
        val ontSn = Regex("""OntSN\s*=\s*['"]([^'"]+)['"]""").find(body)?.groupValues?.get(1)
        val info = DeviceInfo(
            productName = labels.find("product name", "device type", "model"),
            description = labels.find("description"),
            serialNumber = labels.find("serial number", "sn") ?: ontSn,
            macAddress = labels.find("mac")?.let { Parsers.findMac(it) },
            hardwareVersion = labels.find("hardware version"),
            softwareVersion = labels.find("software version", "firmware"),
            cpuUsagePercent = Parsers.parseInt(labels.find("cpu usage", "cpu")),
            memoryUsagePercent = Parsers.parseInt(labels.find("memory usage", "memory")),
            ontRegistrationStatus = labels.find("registration status", "ont status"),
        )
        val anyValue = listOf(
            info.productName, info.serialNumber, info.macAddress,
            info.hardwareVersion, info.softwareVersion,
        ).any { it != null }
        if (anyValue) return info
        // Old-panel st-constructor fallback: shape-pick model/version.
        val obj = Parsers.jsObjects(body).firstOrNull {
            it.constructor.contains("device", true) ||
                it.constructor.contains("ont", true)
        } ?: return null
        val model = obj.args.firstOrNull {
            it.contains("HG", true) || it.contains("EchoLife", true)
        }
        val version = obj.args.firstOrNull {
            it.contains("V1R", true) || it.contains("V2R", true) ||
                it.contains("V3R", true)
        }
        val mac = obj.args.firstNotNullOfOrNull { Parsers.findMac(it) }
        if (model == null && version == null && mac == null) return null
        return DeviceInfo(
            productName = model, description = null, serialNumber = ontSn,
            macAddress = mac, hardwareVersion = null,
            softwareVersion = version, cpuUsagePercent = null,
            memoryUsagePercent = null, ontRegistrationStatus = null,
        )
    }

    private fun fetchWan(): PageResult<List<WanConnection>> = fetchFirst(
        feature = "WAN information",
        candidates = candidates(
            "waninfo",
            "/html/bbsp/waninfo/waninfo.asp",
            "/html/status/waninfo.asp",
            "/html/bbsp/common/waninfo.asp",
            "/html/bbsp/wan/waninfo.asp",
            "/html/waninfo.asp",
            "/html/wan/waninfo.asp",
            "/html/status/wan.asp",
        ),
    ) { body -> parseWan(body) }

    private fun parseWan(body: String): List<WanConnection>? {
        val objects = Parsers.jsObjects(body).filter {
            it.constructor.contains("Wan", ignoreCase = true)
        }
        if (objects.isNotEmpty()) {
            val connections = objects.mapNotNull { obj -> wanFromArgs(obj.args) }
            if (connections.isNotEmpty()) return connections
        }
        // Fallback: single-connection label table (old red-menu panel).
        val labels = Parsers.labelValues(body)
        val ip = labels.find("ip address", "ip")?.let { Parsers.findIpv4(it) }
        val status = labels.find("status", "connection status")
        if (ip == null && status == null) return null
        return listOf(
            WanConnection(
                name = labels.find("wan name", "connection name", "name"),
                serviceType = labels.find("service type", "service"),
                status = status,
                ipAddress = ip,
                subnetMask = labels.find("subnet mask", "mask")?.let { Parsers.findIpv4(it) },
                gateway = labels.find("gateway")?.let { Parsers.findIpv4(it) },
                dnsServers = labels.find("dns")
                    ?.let { Regex("""(\d{1,3}\.){3}\d{1,3}""").findAll(it).map { m -> m.value }.toList() }
                    ?: emptyList(),
                vlanId = labels.find("vlan"),
                ipMode = labels.find("ip acquisition", "address mode", "mode"),
            ),
        )
    }

    /** Heuristic WAN mapping: field order varies by firmware, so match by shape. */
    private fun wanFromArgs(args: List<String>): WanConnection? {
        val clean = args.map { it.trim() }.filter { it.isNotEmpty() && it != "--" }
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
            ipAddress = ips.getOrNull(0),
            subnetMask = ips.firstOrNull { it.startsWith("255.") },
            gateway = ips.getOrNull(1)?.takeUnless { it.startsWith("255.") },
            dnsServers = ips.drop(2).filterNot { it.startsWith("255.") },
            vlanId = clean.firstOrNull { it.matches(Regex("""\d{1,4}/\d""")) },
        )
    }

    private fun fetchOptical(): PageResult<OpticalInfo> = fetchFirst(
        feature = "optical information",
        candidates = candidates(
            "optic",
            "/html/ssmp/opticinfo/opticinfo.asp",
            "/html/status/opticinfo.asp",
            "/html/bbsp/common/opticinfo.asp",
            "/html/ssmp/opticalinfo/opticalinfo.asp",
            "/html/opticinfo.asp",
            "/html/status/opticalinfo.asp",
            "/html/ssmp/opticinfo.asp",
        ),
    ) { body -> parseOptical(body) }

    private fun parseOptical(body: String): OpticalInfo? {
        val labels = Parsers.labelValues(body)
        val info = OpticalInfo(
            txPowerDbm = Parsers.parseDouble(
                labels.find("tx optical power", "transmit optical", "tx power"),
            ),
            rxPowerDbm = Parsers.parseDouble(
                labels.find("rx optical power", "receive optical", "rx power"),
            ),
            voltageMv = Parsers.parseInt(labels.find("working voltage", "voltage")),
            biasCurrentMa = Parsers.parseInt(labels.find("bias current", "bias")),
            temperatureC = Parsers.parseInt(labels.find("working temperature", "temperature")),
            sendingStatus = labels.find("sending status", "optical signal"),
        )
        if (info.rxPowerDbm != null || info.txPowerDbm != null) return info
        // Fallback: bare dBm values in JS constructors/labels.
        val dbm = Regex("""(-?\d+(?:\.\d+)?)\s*dBm""", RegexOption.IGNORE_CASE)
            .findAll(body).mapNotNull { it.groupValues[1].toDoubleOrNull() }
            .toList()
        if (dbm.isEmpty()) return null
        return OpticalInfo(
            txPowerDbm = dbm.firstOrNull { it in -10.0..10.0 },
            rxPowerDbm = dbm.firstOrNull { it in -40.0..-5.0 },
            voltageMv = null, biasCurrentMa = null,
            temperatureC = null, sendingStatus = null,
        )
    }
}

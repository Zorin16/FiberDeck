package app.fiberdeck.router

import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64

/**
 * How the panel's own login page transforms the password before submit.
 * Detected from the unauthenticated login page (and its scripts) so the
 * app makes exactly ONE login attempt, with the scheme this firmware
 * actually uses — wrong guesses count toward the panel lockout, so the
 * app never blind-retries encodings.
 */
enum class PasswordTransform {
    BASE64, MD5_HEX, SHA256_HEX, PLAIN,

    /** `base64encode(hex_md5(password))` — both helpers in the page JS. */
    BASE64_OF_MD5_HEX,

    /** `hex_md5(base64encode(password))`. */
    MD5_HEX_OF_BASE64,
}

/**
 * Which login mechanism this firmware's page actually uses:
 *  - [TOKEN_FORM]: newer panels — POST login.cgi with base64 PassWord
 *    plus a one-time token from /asp/GetRandCount.asp.
 *  - [COOKIE_RID]: old panels (plain HG8245 / HG8010H era, confirmed
 *    on-device 2026-12-30: GetRandCount.asp returns HTTP 404) — the
 *    login page embeds a nonce via `GetRandCnt()`, JS builds a
 *    `Cookie=rid=<sha256 chain>:Language:<lang>:id=-1` cookie from
 *    nonce + username + md5(password), then navigates GET /login.cgi.
 *    No token endpoint exists and no form fields are posted.
 *  - [EMBEDDED_TOKEN_FORM]: the user's plain HG8245 variant,
 *    confirmed by v1.0.4 diagnostics (2026-12-30): login JS is
 *    inline in `/` with `GetRandCnt` + `txt_Username`/`txt_Password`
 *    + `hex_md5` + `base64encode` + `login.cgi`, external
 *    `/js/md5.js` and jquery, and NO `rid=`/`RndSecurityFormat`
 *    markers — so it is not the cookie-rid panel, and the token
 *    endpoint 404s. The nonce `GetRandCnt()` returns is embedded
 *    in the page and rides the form submit as the token field
 *    (`x.X_HW_Token` unless the JS names another), with the
 *    password transform the JS addParameter expression defines.
 *  - [NO_TOKEN_FORM]: page shows a credential form but no token
 *    mechanism at all — submit the form without token fields.
 */
enum class LoginMode { TOKEN_FORM, COOKIE_RID, EMBEDDED_TOKEN_FORM, NO_TOKEN_FORM }

data class LoginScheme(
    val transform: PasswordTransform = PasswordTransform.BASE64,
    val userField: String = "UserName",
    val passwordField: String = "PassWord",
    val languageField: String = "Language",
    val tokenField: String = "x.X_HW_Token",
    val language: String = "english",
    val loginPath: String = "/login.cgi",
    /** Query string from the form action (e.g. RequestFile=…), if any. */
    val loginQuery: String? = null,
    val tokenPath: String = "/asp/GetRandCount.asp",
    /** Page JS sets `Cookie=body:Language:<lang>:id=-1` before submit. */
    val preLoginCookie: Boolean = true,
    val mode: LoginMode = LoginMode.TOKEN_FORM,
    /** Nonce embedded in the page by `GetRandCnt()` (COOKIE_RID). */
    val embeddedNonce: String? = null,
    /** Token value embedded in a hidden field, if the page carries one. */
    val embeddedToken: String? = null,
    /** Endpoint the page JS fetches the rid nonce from, if not embedded. */
    val noncePath: String? = null,
) {
    fun encodePassword(password: String): String = when (transform) {
        PasswordTransform.BASE64 -> base64(password)
        PasswordTransform.MD5_HEX -> digestHex("MD5", password)
        PasswordTransform.SHA256_HEX -> digestHex("SHA-256", password)
        PasswordTransform.PLAIN -> password
        PasswordTransform.BASE64_OF_MD5_HEX ->
            base64(digestHex("MD5", password))
        PasswordTransform.MD5_HEX_OF_BASE64 ->
            digestHex("MD5", base64(password))
    }

    private fun base64(value: String): String =
        Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))

    /** Submit target exactly as the form action names it. */
    fun submitPath(): String =
        if (loginQuery.isNullOrBlank()) loginPath else "$loginPath?$loginQuery"

    /** Query keys only — values never enter diagnostics. */
    fun loginQueryKeys(): List<String> = loginQuery
        ?.split('&')?.map { it.substringBefore('=').trim() }
        ?.filter { it.isNotEmpty() } ?: emptyList()

    /**
     * Form body exactly as the panel form would send it, except base64
     * padding `=` is left raw: proper form parsers accept it in a value,
     * and some old CGI parsers never percent-decode `%3D`, which silently
     * corrupts the padded base64 and rejects a correct password.
     */
    /** [token] null = this firmware has no token; omit the field. */
    fun formBody(username: String, password: String, token: String?): String =
        listOfNotNull(
            userField to username,
            passwordField to encodePassword(password),
            languageField to language,
            token?.let { tokenField to it },
        ).joinToString("&") { (k, v) -> "${formEncode(k)}=${formEncode(v)}" }

    fun preLoginCookieValue(): String = "body:Language:$language:id=-1"

    /**
     * Old-panel login cookie, exactly as the page JS builds it:
     * `rid=` + SHA256(cnt) + SHA256(username+cnt) +
     * SHA256(SHA256(hex_md5(password))+cnt), then
     * `:Language:<lang>:id=-1`. RndSecurityFormat() is SHA-256 hex.
     */
    fun ridCookieValue(username: String, password: String): String {
        val cnt = embeddedNonce.orEmpty()
        val rid = digestHex("SHA-256", cnt) +
            digestHex("SHA-256", username + cnt) +
            digestHex(
                "SHA-256",
                digestHex("SHA-256", digestHex("MD5", password)) + cnt,
            )
        return "rid=$rid:Language:$language:id=-1"
    }

    private fun digestHex(algorithm: String, value: String): String =
        MessageDigest.getInstance(algorithm)
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun formEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("%3D", "=")
}

/**
 * Parses the panel login page (+ any same-host scripts it loads) for the
 * password transform and field names. Defaults match the documented
 * HG-series scheme (base64 PassWord, x.X_HW_Token) when the page does
 * not say otherwise — the plain HG8245 login page ships a base64encode
 * helper, so base64 is the evidence-backed default, not a guess.
 */
object LoginSchemeDetector {

    /** Known login-mechanism markers, for detection + diagnostics. */
    val markerNames = listOf(
        "GetRandCnt", "GetRandCount", "RndSecurityFormat", "rid=",
        "txt_Username", "txt_Password", "hex_md5", "sha256",
        "base64encode", "login.cgi",
    )

    fun markersIn(text: String): List<String> =
        markerNames.filter { text.contains(it, ignoreCase = true) }

    /**
     * Same-host scripts the page loads, resolved against the page's
     * own directory (v1.0.3 wrongly rooted relative srcs, so scripts
     * under /html/... 404ed), login/security-looking names first —
     * the rid construction often lives in an external script that is
     * not among the first few tags. Cap 8, fetched sequentially.
     */
    fun scriptSources(html: String, basePath: String = "/"): List<String> {
        val priority = listOf(
            "login", "security", "md5", "sha", "rand", "encrypt", "auth",
        )
        return Regex("""<script[^>]+src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() && !it.contains("://") }
            .map { resolvePath(it, basePath) }
            .distinct()
            .sortedBy { path ->
                val lower = path.lowercase()
                priority.indexOfFirst { lower.contains(it) }
                    .takeIf { it >= 0 } ?: priority.size
            }
            .take(8)
            .toList()
    }

    /**
     * Where a stub page sends the browser next: frame/iframe src,
     * meta refresh, or a JS location redirect. Old panels often serve
     * a frameset/redirect stub at / with the real login page behind it.
     */
    fun embeddedLinks(html: String, basePath: String = "/"): List<String> {
        val raw = mutableListOf<String>()
        Regex("""<(?:frame|iframe)[^>]+src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html).forEach { raw += it.groupValues[1] }
        Regex(
            """<meta[^>]+http-equiv\s*=\s*["']?refresh["']?[^>]*content\s*=\s*["'][^"']*url\s*=\s*([^"';]+)""",
            RegexOption.IGNORE_CASE,
        ).findAll(html).forEach { raw += it.groupValues[1] }
        Regex(
            """(?:location\.replace|location\.href\s*=|window\.location\s*=)\s*\(?\s*['"]([^'"]+)['"]""",
            RegexOption.IGNORE_CASE,
        ).findAll(html).forEach { raw += it.groupValues[1] }
        return raw.map { it.trim() }
            .filter { it.isNotEmpty() && !it.contains("://") &&
                !it.startsWith("javascript:", ignoreCase = true) }
            .map { resolvePath(it, basePath) }
            .distinct()
    }

    fun resolvePath(raw: String, basePath: String): String {
        val path = raw.substringBefore('#').trim()
        if (path.startsWith("/")) return path
        var dir = basePath.substringBeforeLast('/', "")
        var rest = path
        while (rest.startsWith("../")) {
            dir = dir.substringBeforeLast('/', "")
            rest = rest.removePrefix("../")
        }
        rest = rest.removePrefix("./")
        return if (dir.isEmpty()) "/$rest" else "$dir/$rest"
    }

    fun looksLikeLoginPage(html: String): Boolean {
        val hasPassword = html.contains("PassWord") ||
            html.contains("txt_Password") ||
            Regex("""type\s*=\s*["']?password""", RegexOption.IGNORE_CASE)
                .containsMatchIn(html)
        val hasLoginHint = html.contains("login.cgi", ignoreCase = true) ||
            html.contains("GetRandCount") || html.contains("GetRandCnt") ||
            html.contains("txt_Username") || html.contains("UserName")
        return hasPassword && hasLoginHint
    }

    fun detect(pageHtml: String, scriptBodies: List<String> = emptyList()): LoginScheme {
        val text = (listOf(pageHtml) + scriptBodies).joinToString("\n")
        val language = Regex("""Var_DefaultLang\s*=\s*['"]([^'"]+)['"]""")
            .find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
            ?: Regex("""\bLanguage\s*=\s*['"]([a-zA-Z]+)['"]""")
                .find(text)?.groupValues?.get(1)
            ?: "english"
        val nonce = embeddedNonce(text)
        val noncePath = nonceEndpoint(text)
        val params = addParameters(text)
        // Looser than v1.0.3 (which required nonce + RndSecurityFormat
        // + rid= all present and missed this firmware): a nonce source
        // plus any rid-construction hint, in page or any fetched
        // script, is enough. Marker names vary by firmware build.
        val ridHint = text.contains("rid=", ignoreCase = true) ||
            text.contains("RndSecurityFormat", ignoreCase = true)
        // The user's plain HG8245 (v1.0.4 diagnostics): inline JS with
        // GetRandCnt + txt_Username + hex_md5 + base64encode +
        // login.cgi, no rid markers, token endpoint 404. The embedded
        // GetRandCnt nonce is the form token. Evidence either way:
        // an addParameter whose value is the nonce/cnt variable, or
        // the full marker set of that variant.
        val nonceTokenField = params.firstOrNull { (_, expr) ->
            expr.contains("GetRandCnt", ignoreCase = true) ||
                Regex("""\bcnt\b""").containsMatchIn(expr)
        }?.first
        val embeddedVariant = nonce != null && !ridHint && (
            nonceTokenField != null || (
                text.contains("txt_Username") &&
                    text.contains("login.cgi", ignoreCase = true) &&
                    text.contains("base64encode", ignoreCase = true)
                )
            )
        val mode = when {
            (nonce != null || noncePath != null) && ridHint ->
                LoginMode.COOKIE_RID
            embeddedVariant -> LoginMode.EMBEDDED_TOKEN_FORM
            text.contains("GetRandCount") -> LoginMode.TOKEN_FORM
            else -> LoginMode.NO_TOKEN_FORM
        }
        val action = loginAction(text)
        return LoginScheme(
            transform = detectTransform(text, params),
            userField = paramField(params, "UserName", "Username") ?: "UserName",
            passwordField = paramField(params, "PassWord", "Password") ?: "PassWord",
            languageField = paramField(params, "Language") ?: "Language",
            tokenField = nonceTokenField ?: tokenField(text, params),
            language = language,
            loginPath = action.first,
            loginQuery = action.second,
            tokenPath = tokenPath(text),
            // The captured browser flow always carries this cookie on the
            // login POST; page JS that mentions it confirms, absence in a
            // minified page does not disprove it, and sending it is what
            // the browser does — so it stays on unless the page proves a
            // different cookie scheme.
            preLoginCookie = true,
            mode = mode,
            embeddedNonce = nonce,
            embeddedToken = if (mode == LoginMode.EMBEDDED_TOKEN_FORM) {
                nonce
            } else {
                embeddedToken(text)
            },
            noncePath = noncePath,
        )
    }

    /**
     * Nonce literal variants across old-panel builds: the documented
     * `GetRandCnt() { return '…' }`, a `RandCnt = '…'` assignment, or
     * a hidden rand/nonce input. Values are never logged.
     */
    private fun embeddedNonce(text: String): String? {
        Regex(
            """GetRandC(?:nt|ount)\s*(?:\(\s*\)|=\s*function\s*\(\s*\))\s*\{[^}]{0,80}?return\s*\(?\s*['"]([^'"]+)['"]""",
            RegexOption.IGNORE_CASE,
        ).find(text)?.groupValues?.get(1)?.trim()
            ?.takeIf { it.length >= 8 }?.let { return it }
        Regex(
            """\b(?:RandCnt|RandCount|Nonce)\s*=\s*['"]([A-Za-z0-9+/=_-]{8,})['"]""",
        ).find(text)?.groupValues?.get(1)?.let { return it }
        return Regex(
            """<input[^>]+(?:name|id)\s*=\s*["'][^"']*(?:rand|nonce)[^"']*["'][^>]*>""",
            RegexOption.IGNORE_CASE,
        ).findAll(text).mapNotNull { tag ->
            Regex("""value\s*=\s*["']([^"']+)["']""")
                .find(tag.value)?.groupValues?.get(1)?.trim()
        }.firstOrNull { it.length >= 8 && !it.contains('<') }
    }

    /** Endpoint the page JS fetches the nonce from, if it references one. */
    private fun nonceEndpoint(text: String): String? {
        val raw = Regex(
            """['"]([^'"]*GetRandC(?:nt|ount)[^'"]*\.asp[^'"]*)['"]""",
            RegexOption.IGNORE_CASE,
        ).find(text)?.groupValues?.get(1) ?: return null
        val path = raw.substringBefore('?').trim()
        return if (path.startsWith("/")) path else "/$path"
    }

    /**
     * Every `addParameter('Field', expression)` the login JS builds,
     * in order. The expression is what decides field roles and the
     * password transform — helper presence alone proves nothing
     * (the user's page carries both hex_md5 and base64encode).
     */
    fun addParameters(text: String): List<Pair<String, String>> =
        Regex(
            """(?:addParameter|setParameter)\s*\(\s*['"]([^'"]+)['"]\s*,\s*([^;]{0,200}?)\s*\)\s*;""",
        ).findAll(text)
            .map { it.groupValues[1].trim() to it.groupValues[2].trim() }
            .toList()

    private fun paramField(
        params: List<Pair<String, String>>,
        vararg names: String,
    ): String? = params.firstOrNull { (field, _) ->
        names.any { field.equals(it, ignoreCase = true) }
    }?.first

    private fun detectTransform(
        text: String,
        params: List<Pair<String, String>>,
    ): PasswordTransform {
        // Look at how PassWord is assigned/submitted, not just which
        // helper functions exist somewhere on the page.
        val assignment = params.firstOrNull { (field, _) ->
            field.equals("PassWord", ignoreCase = true) ||
                field.equals("Password", ignoreCase = true)
        }?.second
            ?: Regex("""['"]PassWord['"]\s*[:=]\s*([^,;]{0,120})""")
                .find(text)?.groupValues?.get(1)
        val scope = assignment ?: text
        val base64At = scope.indexOf("base64encode", ignoreCase = true)
        val md5At = Regex("""(?:hex_)?md5\s*\(""", RegexOption.IGNORE_CASE)
            .find(scope)?.range?.first ?: -1
        return when {
            // Both helpers wrap the password: outermost call wins the
            // order — base64encode(hex_md5(x)) vs hex_md5(base64encode(x)).
            base64At >= 0 && md5At >= 0 && assignment != null ->
                if (base64At < md5At) {
                    PasswordTransform.BASE64_OF_MD5_HEX
                } else {
                    PasswordTransform.MD5_HEX_OF_BASE64
                }
            base64At >= 0 -> PasswordTransform.BASE64
            md5At >= 0 -> PasswordTransform.MD5_HEX
            Regex("""sha-?256\s*\(""", RegexOption.IGNORE_CASE).containsMatchIn(scope) ->
                PasswordTransform.SHA256_HEX
            assignment != null &&
                (assignment.contains("getValue", ignoreCase = true) ||
                    assignment.contains("value", ignoreCase = true)) ->
                PasswordTransform.PLAIN
            // No assignment found: fall back to helper presence, then to
            // the documented HG-series default.
            else -> PasswordTransform.BASE64
        }
    }

    /** Hidden token field with a real value baked into the page. */
    private fun embeddedToken(text: String): String? =
        Regex(
            """<input[^>]+(?:name|id)\s*=\s*["'][^"']*[Tt]oken[^"']*["'][^>]*>""",
        ).findAll(text)
            .mapNotNull { tag ->
                Regex("""value\s*=\s*["']([^"']+)["']""")
                    .find(tag.value)?.groupValues?.get(1)?.trim()
            }
            .firstOrNull { it.length >= 8 && !it.contains('<') }

    private fun tokenField(
        text: String,
        params: List<Pair<String, String>>,
    ): String =
        params.firstOrNull { (field, _) ->
            field.contains("Token", ignoreCase = true)
        }?.first?.takeIf { it.isNotBlank() }
            ?: Regex(
                """(?:addParameter|setParameter)\s*\(\s*['"]([^'"]*Token[^'"]*)['"]""",
                RegexOption.IGNORE_CASE,
            ).find(text)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
            ?: "x.X_HW_Token"

    /** Form action path + query exactly as the JS names it. */
    private fun loginAction(text: String): Pair<String, String?> {
        val raw = Regex("""setAction\s*\(\s*['"]([^'"]*login\.cgi[^'"]*)['"]""")
            .find(text)?.groupValues?.get(1)
            ?: Regex("""action\s*=\s*["']([^"']*login\.cgi[^"']*)["']""", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1)
            ?: return "/login.cgi" to null
        val path = raw.substringBefore('?').trim()
        val query = raw.substringAfter('?', "").trim()
            .takeIf { it.isNotEmpty() }
        return (if (path.startsWith("/")) path else "/$path") to query
    }

    private fun tokenPath(text: String): String {
        val raw = Regex("""['"]([^'"]*GetRandCount\.asp[^'"]*)['"]""")
            .find(text)?.groupValues?.get(1) ?: return "/asp/GetRandCount.asp"
        val path = raw.substringBefore('?').trim()
        return if (path.startsWith("/")) path else "/$path"
    }
}

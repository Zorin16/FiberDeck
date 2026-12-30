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

    /** `base64encode(hex_md5(password) + cnt)` — nonce-salted. */
    BASE64_MD5_NONCE,

    /** `base64encode(cnt + hex_md5(password))`. */
    BASE64_NONCE_MD5,

    /** `base64encode(password + cnt)`. */
    BASE64_PASSWORD_NONCE,

    /** `base64encode(cnt + password)`. */
    BASE64_NONCE_PASSWORD,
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
 *  - [COOKIE_TID]: the user's plain HG8245, proven by the v1.0.9
 *    redacted SubmitForm skeleton (2026-12-30): no form element;
 *    SubmitForm expires the old cookie, sets
 *    `Cookie=tid=MD5("" + cnt) + MD5(username + cnt) +
 *    MD5(MD5(password) + cnt) + ":Language:" + Language +
 *    ":id=-1;path=/"` (cnt = GetRandCnt(), 4-digit), then
 *    `window.location.replace('/login.cgi')`. Exactly one
 *    credential-bearing GET; the tid cookie is the session cookie.
 *  - [NO_TOKEN_FORM]: page shows a credential form but no token
 *    mechanism at all — submit the form without token fields.
 */
enum class LoginMode { TOKEN_FORM, COOKIE_RID, COOKIE_TID, EMBEDDED_TOKEN_FORM, NO_TOKEN_FORM }

/** One term of a cookie expression parsed from the page JS. */
sealed interface CookiePart {
    data class Literal(val value: String) : CookiePart
    data object Username : CookiePart
    data object Password : CookiePart
    data object Nonce : CookiePart
    data object Language : CookiePart
    data class Md5(val inner: List<CookiePart>, val uppercase: Boolean = false) : CookiePart
    data class Base64Of(val inner: List<CookiePart>) : CookiePart
}

/** Role of one parsed submit field in the page's own recipe. */
enum class RecipeFieldKind { USERNAME, PASSWORD, LANGUAGE, NONCE, LITERAL, UNKNOWN }

/** One submit field exactly as the login JS constructs it. */
data class RecipeField(
    val name: String,
    val kind: RecipeFieldKind,
    /** Literal value for LITERAL fields; never enters diagnostics. */
    val literal: String? = null,
)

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
    /** Page mentions GetRandCnt (even if nonce extraction failed). */
    val getRandCntPresent: Boolean = false,
    /** Redacted shape of the GetRandCnt definition, for diagnostics. */
    val getRandCntShape: String = "absent",
    /** Submit field names parsed from the page JS (names only). */
    val submitFieldNames: List<String> = emptyList(),
    /** Ordered submit recipe parsed from the page JS, when found. */
    val recipeFields: List<RecipeField> = emptyList(),
    /**
     * True only when the recipe was reconstructed from the page JS
     * itself (username + password expression + token placement +
     * action), not guessed from defaults. Embedded-token mode with
     * an unconfident recipe sends NO credential attempt.
     */
    val recipeConfident: Boolean = false,
    /** Why the recipe is ambiguous, for diagnostics (no values). */
    val ambiguityReason: String? = null,
    /** HTML form input names/ids on the login page (names only). */
    val formInputNames: List<String> = emptyList(),
    /** Cookie names the login JS sets (names only). */
    val cookieNames: List<String> = emptyList(),
    /** Function calls inside SubmitForm, in order (names only). */
    val submitCalls: List<String> = emptyList(),
    /** Password expression shape, e.g. base64encode(hex_md5(pwd)+cnt). */
    val passwordExprShape: String = "unknown",
    /** stModifyUserInfo constructor params + call-site arg kinds. */
    val stModifyShape: String = "absent",
    /** Submit HTTP method the page uses (form method / location GET). */
    val submitMethod: String = "POST",
    /** Recipe rides the URL query (location.href string build). */
    val urlQueryRecipe: Boolean = false,
    /** Form element attrs + input name/id/type, for diagnostics. */
    val formShape: String = "none",
    /** Redacted string literals naming cgi/asp/fields (no values). */
    val interestingLiterals: List<String> = emptyList(),
    /**
     * Redacted SubmitForm/LoadFrame/init source skeleton: structure,
     * identifiers, field names, paths and short literals preserved;
     * digit sequences (nonce) and long quoted strings masked. Router
     * page JS — contains no user credentials.
     */
    val skeleton: String = "",
    /** Parsed cookie-tid expression terms, in page-JS order. */
    val cookieParts: List<CookiePart> = emptyList(),
    /** Cookie recipe shape for diagnostics (placeholders, no values). */
    val cookieRecipeShape: String = "",
) {
    fun encodePassword(password: String): String =
        encodePassword(password, embeddedNonce.orEmpty())

    fun encodePassword(password: String, nonce: String): String =
        when (transform) {
            PasswordTransform.BASE64 -> base64(password)
            PasswordTransform.MD5_HEX -> digestHex("MD5", password)
            PasswordTransform.SHA256_HEX -> digestHex("SHA-256", password)
            PasswordTransform.PLAIN -> password
            PasswordTransform.BASE64_OF_MD5_HEX ->
                base64(digestHex("MD5", password))
            PasswordTransform.MD5_HEX_OF_BASE64 ->
                digestHex("MD5", base64(password))
            PasswordTransform.BASE64_MD5_NONCE ->
                base64(digestHex("MD5", password) + nonce)
            PasswordTransform.BASE64_NONCE_MD5 ->
                base64(nonce + digestHex("MD5", password))
            PasswordTransform.BASE64_PASSWORD_NONCE ->
                base64(password + nonce)
            PasswordTransform.BASE64_NONCE_PASSWORD ->
                base64(nonce + password)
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
    fun formBody(username: String, password: String, token: String?): String {
        // Parsed recipe wins: exact fields, exact order, exactly as
        // the page JS builds the submit. UNKNOWN fields are dropped
        // (their value cannot be reconstructed honestly).
        val usable = recipeFields.filter { it.kind != RecipeFieldKind.UNKNOWN }
        if (usable.any { it.kind == RecipeFieldKind.USERNAME } &&
            usable.any { it.kind == RecipeFieldKind.PASSWORD }
        ) {
            return usable.mapNotNull { field ->
                val value = when (field.kind) {
                    RecipeFieldKind.USERNAME -> username
                    RecipeFieldKind.PASSWORD -> encodePassword(
                        password, embeddedNonce ?: token.orEmpty(),
                    )
                    RecipeFieldKind.LANGUAGE -> language
                    RecipeFieldKind.NONCE -> token ?: embeddedNonce
                    RecipeFieldKind.LITERAL -> field.literal
                    RecipeFieldKind.UNKNOWN -> null
                }
                value?.let { field.name to it }
            }.joinToString("&") { (k, v) ->
                "${formEncode(k)}=${formEncode(v)}"
            }
        }
        return listOfNotNull(
            userField to username,
            passwordField to encodePassword(
                password, embeddedNonce ?: token.orEmpty(),
            ),
            languageField to language,
            token?.let { tokenField to it },
        ).joinToString("&") { (k, v) -> "${formEncode(k)}=${formEncode(v)}" }
    }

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

    /**
     * Cookie-tid login cookie exactly as the page JS builds it,
     * evaluated from the parsed expression tree. Returns cookie
     * name to value (the `;path=/` attribute is not sent), or null
     * when the expression/nonce is unavailable — caller must then
     * send NO credential attempt.
     */
    fun tidCookie(username: String, password: String): Pair<String, String>? {
        val cnt = embeddedNonce ?: return null
        if (cookieParts.isEmpty()) return null
        fun eval(parts: List<CookiePart>): String = parts.joinToString("") { part ->
            when (part) {
                is CookiePart.Literal -> part.value
                CookiePart.Username -> username
                CookiePart.Password -> password
                CookiePart.Nonce -> cnt
                CookiePart.Language -> language
                is CookiePart.Md5 -> digestHex("MD5", eval(part.inner))
                    .let { if (part.uppercase) it.uppercase() else it }
                is CookiePart.Base64Of -> base64(eval(part.inner))
            }
        }
        val pair = eval(cookieParts).substringBefore(';').trim()
        val idx = pair.indexOf('=')
        if (idx <= 0) return null
        return pair.substring(0, idx).trim() to pair.substring(idx + 1).trim()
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
        "base64encode", "login.cgi", "tid=",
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
    /** Every same-host script src on the page, tag order, resolved. */
    fun allScriptSources(html: String, basePath: String = "/"): List<String> =
        Regex("""<script[^>]+src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() && !it.contains("://") }
            .map { resolvePath(it, basePath) }
            .distinct()
            .toList()

    fun scriptSources(html: String, basePath: String = "/"): List<String> {
        val priority = listOf(
            "login", "security", "md5", "sha", "rand", "encrypt", "auth",
        )
        return allScriptSources(html, basePath)
            .sortedBy { path ->
                val lower = path.lowercase()
                priority.indexOfFirst { lower.contains(it) }
                    .takeIf { it >= 0 } ?: priority.size
            }
            .take(12)
    }

    /** Well-known library bundles that never carry login logic. */
    fun isLibraryScript(path: String): Boolean {
        val name = path.substringAfterLast('/').lowercase()
        return listOf(
            "jquery", "bootstrap", "angular", "react", "vue", "zepto",
        ).any { name.contains(it) }
    }

    /** Inline/external function names, for diagnostics (names only). */
    fun functionNames(text: String): List<String> =
        Regex("""function\s+([A-Za-z_$][\w$]*)\s*\(""")
            .findAll(text).map { it.groupValues[1] }
            .distinct().take(24).toList()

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
        val tid = cookieTidRecipe(text, language)
        val tidHint = text.contains("tid=", ignoreCase = true) &&
            text.contains("document.cookie", ignoreCase = true)
        val params = (addParameters(text) + submitAssignments(text) +
            objectLiteralFields(text))
            .distinctBy { it.first.lowercase() }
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
        val nonceTokenField = params.firstOrNull { (field, expr) ->
            !field.equals("PassWord", ignoreCase = true) &&
                !field.equals("Password", ignoreCase = true) &&
                !field.equals("UserName", ignoreCase = true) &&
                !field.equals("Language", ignoreCase = true) &&
                (expr.contains("GetRandCnt", ignoreCase = true) ||
                    Regex("""\bcnt\b""").containsMatchIn(expr))
        }?.first
        var transform = detectTransform(text, params)
        val nonceSalted = transform in setOf(
            PasswordTransform.BASE64_MD5_NONCE,
            PasswordTransform.BASE64_NONCE_MD5,
            PasswordTransform.BASE64_PASSWORD_NONCE,
            PasswordTransform.BASE64_NONCE_PASSWORD,
        )
        val embeddedVariant = nonce != null && !ridHint && (
            nonceTokenField != null || nonceSalted || (
                text.contains("txt_Username") &&
                    text.contains("login.cgi", ignoreCase = true) &&
                    text.contains("base64encode", ignoreCase = true)
                )
            )
        val mode = when {
            tidHint -> LoginMode.COOKIE_TID
            (nonce != null || noncePath != null) && ridHint ->
                LoginMode.COOKIE_RID
            embeddedVariant -> LoginMode.EMBEDDED_TOKEN_FORM
            text.contains("GetRandCount") -> LoginMode.TOKEN_FORM
            else -> LoginMode.NO_TOKEN_FORM
        }
        // ---- recipe reconstruction (v1.0.8, widened v1.0.9) ----
        // v1.0.8 diagnostics: form inputs are ONLY txt_Username +
        // txt_Password, stModifyUserInfo is display data (domain,
        // UserName, UserLevel — no call site), no addParameter, no
        // cookie assignment, recipe fields none. So the submit is
        // built some other way: plain form submit (input name attrs
        // + form action/method, JS only validates/transforms), a
        // form.action assignment, a location.href URL build, or
        // runtime-created hidden inputs. All are parsed now; the
        // confidence gate still requires the recipe be PROVEN.
        val pageForms = forms(pageHtml)
        val loginForm = pageForms.firstOrNull { form ->
            form.inputs.any {
                (it.first ?: it.second ?: "").contains("password", true)
            }
        } ?: pageForms.firstOrNull()
        val location = locationRecipe(text)
        val formActionRaw = loginForm?.action
            ?.takeIf { it.contains("login.cgi", true) }
        val action = when {
            mode == LoginMode.COOKIE_TID ->
                (tid?.loginPath ?: "/login.cgi") to null
            location != null -> location.first to null
            formActionRaw != null -> {
                val path = formActionRaw.substringBefore('?').trim()
                (if (path.startsWith("/")) path else "/$path") to
                    formActionRaw.substringAfter('?', "")
                        .takeIf { it.isNotEmpty() }
            }
            else -> loginAction(text)
        }
        // Element id -> submitted name attribute, so an assignment
        // to txt_Password submits under its name= if it has one.
        val idToName = pageForms.flatMap { it.inputs }
            .mapNotNull { (name, id, _) ->
                if (name != null && id != null) id to name else null
            }.toMap()
        val renamedParams = params.map { (field, expr) ->
            (idToName[field] ?: field) to expr
        }
        var recipe = buildRecipe(text, renamedParams, nonce)
        // Plain-form recipe: named inputs + login.cgi form action.
        // Password transform must still be proven by an assignment
        // expression to the password element (or a salted transform
        // parsed from one); validation-only JS proves nothing.
        val passwordAssigned = renamedParams.any { (field, expr) ->
            field.contains("password", true) &&
                classifyKind(expr, text) == "password-expr"
        }
        if (loginForm != null &&
            recipe.none { it.kind == RecipeFieldKind.USERNAME }
        ) {
            val formRecipe = loginForm.inputs.mapNotNull { (name, id, type) ->
                val field = name ?: return@mapNotNull null
                val kind = when {
                    type.equals("password", true) ||
                        field.contains("password", true) ->
                        if (passwordAssigned) {
                            RecipeFieldKind.PASSWORD
                        } else {
                            RecipeFieldKind.UNKNOWN
                        }
                    field.contains("username", true) ||
                        (id ?: "").contains("username", true) ->
                        RecipeFieldKind.USERNAME
                    field.contains("language", true) ->
                        RecipeFieldKind.LANGUAGE
                    field.contains("token", true) ->
                        RecipeFieldKind.NONCE
                    else -> RecipeFieldKind.UNKNOWN
                }
                RecipeField(field, kind)
            }
            // Merge: JS-parsed fields win, form inputs fill gaps,
            // JS-only fields (created hidden inputs) are kept.
            val merged = (recipe + formRecipe)
                .distinctBy { it.name.lowercase() }
            recipe = merged
        }
        // Location URL-build recipe replaces the field recipe.
        val urlQueryRecipe = location != null &&
            buildRecipe(text, location.second, nonce)
                .any { it.kind == RecipeFieldKind.PASSWORD }
        if (urlQueryRecipe) {
            recipe = buildRecipe(text, location!!.second, nonce)
            // Transform from the URL recipe's password expression,
            // not page-wide defaults.
            transform = detectTransform(text, location.second + params)
        }
        val actionParsed = action.first.contains("login.cgi", true) &&
            (formActionRaw != null || location != null ||
                Regex("""setAction|action\s*=|[$]\.ajax|[$]\.post|url\s*:""")
                    .containsMatchIn(text))
        val submitMethod = when {
            urlQueryRecipe -> "GET"
            loginForm?.method?.uppercase() in setOf("GET", "POST") ->
                loginForm!!.method!!.uppercase()
            else -> "POST"
        }
        val missing = mutableListOf<String>()
        if (recipe.none { it.kind == RecipeFieldKind.USERNAME }) {
            missing += "username field"
        }
        if (recipe.none { it.kind == RecipeFieldKind.PASSWORD }) {
            missing += "password field/transform"
        }
        val tokenPlaced = recipe.any { it.kind == RecipeFieldKind.NONCE } ||
            transform in setOf(
                PasswordTransform.BASE64_MD5_NONCE,
                PasswordTransform.BASE64_NONCE_MD5,
                PasswordTransform.BASE64_PASSWORD_NONCE,
                PasswordTransform.BASE64_NONCE_PASSWORD,
            )
        if (!tokenPlaced) missing += "token placement"
        if (!actionParsed) missing += "login action"
        val confident = if (mode == LoginMode.COOKIE_TID) {
            tid?.confident == true && nonce != null
        } else {
            missing.isEmpty()
        }
        return LoginScheme(
            transform = transform,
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
            getRandCntPresent = text.contains("GetRandCnt", ignoreCase = true),
            getRandCntShape = getRandCntShape(text),
            submitFieldNames = params.map { it.first }.distinct(),
            recipeFields = recipe,
            recipeConfident = confident,
            ambiguityReason = when {
                confident -> null
                mode == LoginMode.COOKIE_TID ->
                    "cookie-tid recipe ambiguous: " +
                        (tid?.reason ?: "cookie expression not parsed") +
                        if (nonce == null) "; nonce unreadable" else ""
                else ->
                    "recipe ambiguous: missing " +
                        missing.joinToString(", ")
            },
            formInputNames = formInputNames(pageHtml),
            cookieNames = (cookieNames(text) +
                listOfNotNull(
                    if (mode == LoginMode.COOKIE_TID) "Cookie" else null,
                )).distinct(),
            submitCalls = submitCalls(text),
            passwordExprShape = if (mode == LoginMode.COOKIE_TID) {
                tid?.shape ?: "unknown"
            } else {
                passwordExprShape(text, renamedParams)
            },
            stModifyShape = stModifyShape(text),
            submitMethod = if (mode == LoginMode.COOKIE_TID) {
                "GET"
            } else {
                submitMethod
            },
            urlQueryRecipe = urlQueryRecipe,
            formShape = formShape(pageHtml, text),
            interestingLiterals = interestingLiterals(text),
            skeleton = skeleton(text),
            cookieParts = tid?.parts ?: emptyList(),
            cookieRecipeShape = tid?.shape ?: "",
        )
    }

    /**
     * Nonce variants across old-panel builds. v1.0.5 diagnostics on
     * the user's plain HG8245: `GetRandCnt` marker present in `/`
     * (13,775 bytes, identical across fetches) yet nonce extraction
     * failed — so the definition is NOT the documented plain
     * `return '…'` literal within a few chars. Now resolved:
     * return-variable (assignment inside the body or anywhere in
     * page+scripts), concatenated literals, numeric literal,
     * `hex_md5('…')`/`base64encode('…')` of a literal, arrow and
     * window-assignment definitions, any rand/cnt/nonce-named
     * assignment, and hidden rand/nonce inputs. Values never logged.
     */
    private fun embeddedNonce(text: String): String? {
        getRandCntBody(text)?.let { body ->
            returnExpression(body)?.let { expr ->
                // v1.0.6 diagnostics: this firmware's GetRandCnt
                // returns a 4-digit NUMBER. The old length>=8 guard
                // rejected it and attempt protection (correctly)
                // sent nothing. A value the definition itself
                // returns is trusted verbatim, any length.
                evalStringExpr(expr, body, text, 0)
                    ?.takeIf { it.isNotEmpty() && !it.contains('<') }
                    ?.let { return it }
            }
        }
        // Arrow definition: GetRandCnt = () => '…' / => ('…' + '…')
        Regex(
            """GetRandC(?:nt|ount)\s*=\s*(?:\(\s*\)|[A-Za-z_$][\w$]*)\s*=>\s*([^;\n]{1,200})""",
            RegexOption.IGNORE_CASE,
        ).find(text)?.groupValues?.get(1)?.let { expr ->
            evalStringExpr(expr, text, text, 0)
                ?.takeIf { it.isNotEmpty() && !it.contains('<') }
                ?.let { return it }
        }
        // Any rand/cnt/nonce-named assignment of a literal/concat.
        Regex(
            """\b([A-Za-z_$][\w$]*(?:rand|cnt|nonce)[\w$]*)\s*=\s*([^;\n]{1,200})""",
            RegexOption.IGNORE_CASE,
        ).findAll(text).forEach { match ->
            evalStringExpr(match.groupValues[2], text, text, 0)
                ?.takeIf { it.length >= 8 && !it.contains('<') }
                ?.let { return it }
        }
        return Regex(
            """<input[^>]+(?:name|id)\s*=\s*["'][^"']*(?:rand|nonce)[^"']*["'][^>]*>""",
            RegexOption.IGNORE_CASE,
        ).findAll(text).mapNotNull { tag ->
            Regex("""value\s*=\s*["']([^"']+)["']""")
                .find(tag.value)?.groupValues?.get(1)?.trim()
        }.firstOrNull { it.length >= 8 && !it.contains('<') }
    }

    private fun getRandCntBody(text: String): String? =
        functionBody(text, "GetRandC(?:nt|ount)")

    /** Body of a named function definition, brace-matched, or null. */
    private fun functionBody(text: String, namePattern: String): String? {
        val def = Regex(
            """(?:function\s+$namePattern\s*\(([^)]*)\)""" +
                """|(?:window\.|var\s+|let\s+|const\s+)?$namePattern\s*=\s*function\s*\(([^)]*)\))""" +
                """\s*[{]""",
            RegexOption.IGNORE_CASE,
        ).find(text) ?: return null
        var depth = 1
        var i = def.range.last + 1
        val start = i
        while (i < text.length && depth > 0) {
            when (text[i]) {
                '{' -> depth++
                '}' -> depth--
            }
            i++
        }
        return text.substring(start, (i - 1).coerceAtLeast(start))
    }

    private fun returnExpression(body: String): String? =
        Regex("""return\s+([^;\n}]{1,240})""")
            .find(body)?.groupValues?.get(1)?.trim()

    /**
     * Shape of the GetRandCnt definition for diagnostics — kind and
     * lengths/names only, never the nonce value.
     */
    fun getRandCntShape(text: String): String {
        val body = getRandCntBody(text)
            ?: return if (text.contains("GetRandCnt", ignoreCase = true)) {
                "called only, not defined in fetched sources"
            } else {
                "absent"
            }
        val expr = returnExpression(body)
            ?: return "defined, no return found"
        val value = evalStringExpr(expr, body, text, 0)
        val kind = when {
            Regex("""^\(?\s*['"]""").containsMatchIn(expr) &&
                expr.contains('+') -> "return concat"
            Regex("""^\(?\s*['"]""").containsMatchIn(expr) ->
                "return literal"
            Regex("""^[A-Za-z_$][\w$]*$""").matches(expr.trim()) ->
                "return variable ${expr.trim()}"
            expr.contains("hex_md5", ignoreCase = true) ->
                "return hex_md5 expression"
            expr.contains("base64encode", ignoreCase = true) ->
                "return base64encode expression"
            Regex("""^\d+$""").matches(expr.trim()) -> "return number"
            else -> "return expression"
        }
        return kind + (value?.let { " len ${it.length}" } ?: " unresolved")
    }

    /**
     * Evaluates the small string-expression subset old-panel JS uses
     * for the nonce: literals, `+` concatenation, variables resolved
     * from assignments (scope first, then whole text), numbers, and
     * hex_md5/base64encode of a resolvable argument. Null when the
     * expression needs real JS execution.
     */
    private fun evalStringExpr(
        rawExpr: String,
        scope: String,
        wholeText: String,
        depth: Int,
    ): String? {
        if (depth > 4) return null
        var expr = rawExpr.trim().removeSuffix(";").trim()
        // Strip one layer of wrapping parentheses.
        if (expr.startsWith("(") && expr.endsWith(")") &&
            matchingParen(expr) == expr.lastIndex
        ) {
            expr = expr.substring(1, expr.lastIndex).trim()
        }
        // Top-level concatenation.
        val parts = splitTopLevelPlus(expr)
        if (parts.size > 1) {
            val values = parts.map {
                evalStringExpr(it, scope, wholeText, depth + 1)
                    ?: return null
            }
            return values.joinToString("")
        }
        Regex("""^'([^']*)'$""").matchEntire(expr)?.let {
            return it.groupValues[1]
        }
        Regex("""^"([^"]*)"$""").matchEntire(expr)?.let {
            return it.groupValues[1]
        }
        if (Regex("""^\d+$""").matches(expr)) return expr
        Regex(
            """^(?:hex_md5|base64encode)\s*\((.*)\)$""",
            RegexOption.IGNORE_CASE,
        ).matchEntire(expr)?.let { match ->
            val inner = evalStringExpr(
                match.groupValues[1], scope, wholeText, depth + 1,
            ) ?: return null
            return if (expr.startsWith("hex_md5", ignoreCase = true)) {
                MessageDigest.getInstance("MD5")
                    .digest(inner.toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
            } else {
                Base64.getEncoder()
                    .encodeToString(inner.toByteArray(Charsets.UTF_8))
            }
        }
        // Bare variable: resolve from assignments, scope then whole.
        if (Regex("""^[A-Za-z_$][\w$]*$""").matches(expr)) {
            for (source in listOf(scope, wholeText)) {
                Regex(
                    """\b${Regex.escape(expr)}\s*=\s*([^;\n]{1,240})""",
                ).findAll(source).forEach { assign ->
                    val rhs = assign.groupValues[1].trim()
                    if (!rhs.contains("GetRandCnt", ignoreCase = true)) {
                        evalStringExpr(rhs, scope, wholeText, depth + 1)
                            ?.let { return it }
                    }
                }
            }
        }
        return null
    }

    private fun matchingParen(expr: String): Int {
        var depth = 0
        var quote: Char? = null
        for (i in expr.indices) {
            val c = expr[i]
            when {
                quote != null -> if (c == quote) quote = null
                c == '\'' || c == '"' -> quote = c
                c == '(' -> depth++
                c == ')' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    private fun splitTopLevelPlus(expr: String): List<String> {
        val parts = mutableListOf<String>()
        var depth = 0
        var quote: Char? = null
        var start = 0
        for (i in expr.indices) {
            val c = expr[i]
            when {
                quote != null -> if (c == quote) quote = null
                c == '\'' || c == '"' -> quote = c
                c == '(' -> depth++
                c == ')' -> depth--
                c == '+' && depth == 0 -> {
                    parts += expr.substring(start, i)
                    start = i + 1
                }
            }
        }
        parts += expr.substring(start)
        return parts.map { it.trim() }.filter { it.isNotEmpty() }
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

    /**
     * Submit fields built without addParameter (v1.0.6 diagnostics:
     * addParameter fields: none, but SubmitForm + stModifyUserInfo +
     * SetDivValue exist). Parses, in order:
     *  - `new stModifyUserInfo(a, b, …)` mapped through the
     *    constructor's `this.<Field> = <param>` assignments;
     *  - `document.getElementById('Field').value = expr` and
     *    `<form>.<Field>.value = expr` hidden-field assignments;
     *  - `SetDivValue('Field', expr)`.
     * Returns field name to value expression, like addParameters.
     */
    fun submitAssignments(text: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        // stModifyUserInfo constructor mapping.
        val ctor = Regex(
            """function\s+stModifyUserInfo\s*\(([^)]*)\)\s*[{]""",
        ).find(text)
        if (ctor != null) {
            val paramNames = ctor.groupValues[1].split(',')
                .map { it.trim() }.filter { it.isNotEmpty() }
            val body = functionBody(text, "stModifyUserInfo").orEmpty()
            val props = Regex(
                """this\.([A-Za-z_$][\w$.]*)\s*=\s*([A-Za-z_$][\w$]*)\s*;""",
            ).findAll(body).map {
                it.groupValues[1] to it.groupValues[2]
            }.toList()
            // Balanced-paren call parsing: args may span lines and
            // contain nested calls/semicolons in strings, which the
            // old [^;]* regex silently missed (v1.0.7 evidence).
            callArguments(text, "new\\s+stModifyUserInfo")
                .forEach { args ->
                    props.forEach { (field, param) ->
                        val idx = paramNames.indexOf(param)
                        if (idx in args.indices) out += field to args[idx]
                    }
                    // No this.<Field> mapping parsed: fall back to
                    // param names themselves as field names.
                    if (props.isEmpty()) {
                        paramNames.forEachIndexed { idx, param ->
                            if (idx in args.indices) out += param to args[idx]
                        }
                    }
                }
        }
        Regex(
            """getElementById\s*\(\s*['"]([^'"]+)['"]\s*\)\s*\.value\s*=\s*([^;\n]{1,200})""",
        ).findAll(text).forEach {
            out += it.groupValues[1].trim() to it.groupValues[2].trim()
        }
        Regex(
            """\b[A-Za-z_$][\w$]*\.([A-Za-z_$][\w$.]*)\.value\s*=\s*([^;\n]{1,200})""",
        ).findAll(text).forEach {
            val field = it.groupValues[1].trim()
            if (!field.startsWith("txt_", ignoreCase = true)) {
                out += field to it.groupValues[2].trim()
            }
        }
        Regex(
            """SetDivValue\s*\(\s*['"]([^'"]+)['"]\s*,\s*([^;]{0,200}?)\)\s*;""",
        ).findAll(text).forEach {
            out += it.groupValues[1].trim() to it.groupValues[2].trim()
        }
        // jQuery: $('#Field').val(expr) / jQuery('#Field').val(expr)
        Regex(
            """\$\s*\(\s*['"]#([\w$.]+)['"]\s*\)\s*\.val\s*\(\s*([^;\n]{1,200}?)\)\s*;""",
        ).findAll(text).forEach {
            out += it.groupValues[1].trim() to it.groupValues[2].trim()
        }
        // querySelector('#Field').value = expr
        Regex(
            """querySelector\s*\(\s*['"]#([\w$.]+)['"]\s*\)\s*\.value\s*=\s*([^;\n]{1,200})""",
        ).findAll(text).forEach {
            out += it.groupValues[1].trim() to it.groupValues[2].trim()
        }
        // Bare known-field assignments inside with(form){...} blocks.
        Regex(
            """(?m)^\s*(UserName|PassWord|Password|Language|x\.X_HW_Token)\.value\s*=\s*([^;\n]{1,200})""",
        ).findAll(text).forEach {
            out += it.groupValues[1].trim() to it.groupValues[2].trim()
        }
        // Element-variable assignments (v1.0.8 diagnostics: no direct
        // getElementById(...).value= on this panel):
        //   var p = document.getElementById('txt_Password');
        //   p.value = base64encode(hex_md5(p.value) + GetRandCnt());
        val elementVars = mutableMapOf<String, String>()
        Regex(
            """\b([A-Za-z_$][\w$]*)\s*=\s*(?:document\.)?getElementById\s*\(\s*['"]([^'"]+)['"]\s*\)""",
        ).findAll(text).forEach {
            elementVars[it.groupValues[1]] = it.groupValues[2]
        }
        Regex(
            """\b([A-Za-z_$][\w$]*)\s*=\s*(?:document\.)?querySelector\s*\(\s*['"]#([\w$.]+)['"]\s*\)""",
        ).findAll(text).forEach {
            elementVars[it.groupValues[1]] = it.groupValues[2]
        }
        for ((variable, elementId) in elementVars) {
            Regex(
                """\b${Regex.escape(variable)}\.value\s*=\s*([^;\n]{1,240})""",
            ).findAll(text).forEach {
                out += elementId to it.groupValues[1].trim()
            }
        }
        // Hidden inputs created at runtime:
        //   var i = document.createElement('input');
        //   i.type = 'hidden'; i.name = 'x.X_HW_Token';
        //   i.value = GetRandCnt(); form.appendChild(i);
        val createdVars = Regex(
            """\b([A-Za-z_$][\w$]*)\s*=\s*(?:document\.)?createElement\s*\(\s*['"]input['"]\s*\)""",
            RegexOption.IGNORE_CASE,
        ).findAll(text).map { it.groupValues[1] }.toSet()
        for (variable in createdVars) {
            val name = Regex(
                """\b${Regex.escape(variable)}\.(?:name|id)\s*=\s*['"]([^'"]+)['"]""",
            ).find(text)?.groupValues?.get(1) ?: continue
            val value = Regex(
                """\b${Regex.escape(variable)}\.value\s*=\s*([^;\n]{1,240})""",
            ).find(text)?.groupValues?.get(1)?.trim() ?: "''"
            out += name to value
            Regex(
                """\b${Regex.escape(variable)}\.setAttribute\s*\(\s*['"]value['"]\s*,\s*([^;\n]{1,240}?)\)\s*;""",
            ).find(text)?.let {
                out += name to it.groupValues[1].trim()
            }
        }
        // Hidden inputs via innerHTML / document.write string markup:
        //   form.innerHTML += '<input type=hidden name=Language value=english>';
        Regex(
            """<input[^>]*>""", RegexOption.IGNORE_CASE,
        ).findAll(text).forEach { tag ->
            val name = Regex(
                """name\s*=\s*["']?([\w$.]+)""", RegexOption.IGNORE_CASE,
            ).find(tag.value)?.groupValues?.get(1) ?: return@forEach
            val value = Regex(
                """value\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE,
            ).find(tag.value)?.groupValues?.get(1) ?: return@forEach
            if (tag.value.contains("hidden", ignoreCase = true)) {
                out += name to "'$value'"
            }
        }
        return out
    }

    // ---- v1.0.8 recipe reconstruction -----------------------------------

    /** HTML form input names/ids (names only, page HTML only). */
    fun formInputNames(html: String): List<String> =
        Regex("""<input[^>]*>""", RegexOption.IGNORE_CASE)
            .findAll(html).mapNotNull { tag ->
                Regex("""(?:name|id)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                    .find(tag.value)?.groupValues?.get(1)?.trim()
            }.filter { it.isNotEmpty() }.distinct().take(24).toList()

    /** Cookie names assigned by page JS (names only). */
    fun cookieNames(text: String): List<String> {
        val names = LinkedHashSet<String>()
        Regex("""document\.cookie\s*=\s*([^;\n]{1,300})""")
            .findAll(text).forEach { assign ->
                Regex("""['"]([A-Za-z_][\w-]*)=[^'"]*['"]""")
                    .findAll(assign.groupValues[1])
                    .forEach { names += it.groupValues[1] }
            }
        return names.take(12).toList()
    }

    /** Function calls inside SubmitForm/Submit, in order (names only). */
    fun submitCalls(text: String): List<String> {
        val body = functionBody(text, "SubmitForm")
            ?: functionBody(text, "Submit") ?: return emptyList()
        return Regex("""([A-Za-z_$][\w$]*)\s*\(""")
            .findAll(body).map { it.groupValues[1] }
            .filter { it !in setOf("if", "for", "while", "return", "function") }
            .take(200).toList()
    }

    /** One HTML form: attrs + inputs (name AND id separately). */
    data class FormInfo(
        val name: String?,
        val id: String?,
        val action: String?,
        val method: String?,
        val onsubmit: String?,
        /** (name, id, type) per input, nulls where absent. */
        val inputs: List<Triple<String?, String?, String?>>,
    )

    fun forms(html: String): List<FormInfo> {
        val out = mutableListOf<FormInfo>()
        Regex(
            """<form\b([^>]*)>(.*?)</form>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        ).findAll(html).forEach { form ->
            val attrs = form.groupValues[1]
            fun attr(name: String): String? = Regex(
                """\b$name\s*=\s*(?:["']([^"']*)["']|([^\s>]+))""",
                RegexOption.IGNORE_CASE,
            ).find(attrs)?.let {
                it.groupValues[1].ifEmpty { it.groupValues[2] }
            }?.trim()?.takeIf { it.isNotEmpty() }
            val inputs = Regex("""<input\b[^>]*>""", RegexOption.IGNORE_CASE)
                .findAll(form.groupValues[2]).map { tag ->
                    fun inputAttr(name: String): String? = Regex(
                        """\b$name\s*=\s*(?:["']([^"']*)["']|([^\s>]+))""",
                        RegexOption.IGNORE_CASE,
                    ).find(tag.value)?.let {
                        it.groupValues[1].ifEmpty { it.groupValues[2] }
                    }?.trim()?.takeIf { it.isNotEmpty() }
                    Triple(
                        inputAttr("name"), inputAttr("id"),
                        inputAttr("type"),
                    )
                }.toList()
            out += FormInfo(
                attr("name"), attr("id"), attr("action"),
                attr("method"), attr("onsubmit"), inputs,
            )
        }
        return out
    }

    /** Form attrs + input name/id/type + onclick handlers, redacted. */
    fun formShape(html: String, text: String): String {
        val formText = forms(html).joinToString(" | ") { form ->
            "form(name=${form.name ?: "-"},id=${form.id ?: "-"}," +
                "action=${form.action?.let { redactLiteral(it) } ?: "-"}," +
                "method=${form.method ?: "-"}," +
                "onsubmit=${form.onsubmit?.let { redactLiteral(it) } ?: "-"})" +
                " inputs[" + form.inputs.joinToString(",") { (n, i, t) ->
                    "name=${n ?: "-"} id=${i ?: "-"} type=${t ?: "-"}"
                } + "]"
        }.ifEmpty { "no form element" }
        val onclick = Regex(
            """onclick\s*=\s*["']\s*(?:return\s+)?([A-Za-z_$][\w$]*)\s*\(""",
            RegexOption.IGNORE_CASE,
        ).findAll(html).map { it.groupValues[1] }.distinct().toList()
        val formSubmitTargets = Regex(
            """([A-Za-z_$][\w$.]*)\.submit\s*\(\s*\)""",
        ).findAll(text).map { it.groupValues[1] }.distinct().toList()
        val actionAssigns = Regex(
            """([A-Za-z_$][\w$.]*)\.action\s*=\s*([^;\n]{1,200})""",
        ).findAll(text).map {
            "${it.groupValues[1]}.action=${shapeOf(it.groupValues[2])}"
        }.distinct().take(8).toList()
        return formText +
            "; onclick: ${onclick.joinToString(",").ifEmpty { "none" }}" +
            "; form.submit targets: " +
            formSubmitTargets.joinToString(",").ifEmpty { "none" } +
            "; action assignments: " +
            actionAssigns.joinToString(" | ").ifEmpty { "none" }
    }

    /**
     * String literals that name the submit machinery (cgi/asp paths,
     * field names), redacted: digit sequences masked, long literals
     * truncated. Short structural literals are the recipe itself.
     */
    fun interestingLiterals(text: String): List<String> {
        val keys = listOf(
            "cgi", ".asp", "UserName", "PassWord", "Token", "Language",
            "txt_Username", "txt_Password", "tid=", "Cookie=", "path=/",
        )
        return stringLiterals(text)
            .filter { it.length in 1..200 && !it.contains('<') }
            .filter { lit -> keys.any { lit.contains(it, true) } }
            .map { redactLiteral(it) }
            .distinct().take(40).toList()
    }

    /** Mask digit runs (nonce) and cap length; keep structure. */
    fun redactLiteral(value: String): String =
        value.replace(Regex("""([?&][\w.]+=)[^'"&\s]+"""), "$1###")
            .replace(Regex("""\d{3,}"""), "###")
            .let { if (it.length > 80) it.take(80) + "…len${it.length}" else it }

    /**
     * Redacted skeleton of the login-touching functions. This is the
     * router's own page JS (no user credentials in it); digit
     * sequences len>=3 (the nonce) and long quoted strings are
     * masked, structure/identifiers/field names/paths/short literals
     * preserved — one paste then contains enough to implement the
     * exact recipe instead of another guessing round.
     */
    fun skeleton(text: String): String {
        val parts = mutableListOf<String>()
        for (name in listOf("SubmitForm", "LoadFrame", "init", "Submit")) {
            val body = functionBody(text, name) ?: continue
            parts += "function $name() {" + redactCode(body) + "}"
            if (parts.size >= 3) break
        }
        return parts.joinToString("\n").take(9_000)
    }

    private fun redactCode(code: String): String {
        // Tokenize literals properly. Regex masking matched ACROSS
        // concatenated literals: v1.0.9's skeleton ate the whole
        // cookie expression ("" + cnt) + MD5(...) + ":" as one
        // 72-char "string". Now each literal is judged alone: long
        // prose (alerts/footer) is masked, code-bearing literals
        // (paths, field names, cookie pieces) stay verbatim.
        val masked = StringBuilder()
        var i = 0
        while (i < code.length) {
            val c = code[i]
            if (c == '\'' || c == '"') {
                val end = literalEnd(code, i)
                if (end > i) {
                    val literal = code.substring(i + 1, end)
                    val codeLike = literal.any { it in "=;:/." } ||
                        literal.contains("cgi", true) ||
                        literal.contains("tid", true)
                    if (literal.length >= 25 && !codeLike) {
                        masked.append("'\u2026len${literal.length}'")
                    } else {
                        masked.append(code.substring(i, end + 1))
                    }
                    i = end + 1
                    continue
                }
            }
            masked.append(c)
            i++
        }
        var out = masked.toString()
        out = out.replace(
            Regex("""([?&][\w.]+=)[^'"&\s]+"""), "$1###",
        )
        out = out.replace(Regex("""\d{3,}"""), "###")
        return out.lines().map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    // ---- cookie-tid recipe (v1.1.0, skeleton-proven) --------------------

    data class CookieTidRecipe(
        val parts: List<CookiePart>,
        val shape: String,
        val confident: Boolean,
        val reason: String?,
        val loginPath: String?,
    )

    /**
     * Parses the cookie-tid login exactly as the page JS writes it:
     * `document.cookie = <expr>` (possibly via a variable) where the
     * expression concatenates literals, MD5()/hex_md5() of username /
     * password / GetRandCnt() nonce, and the Language variable, then
     * navigates to login.cgi. Confident only when tid= literal,
     * username, password-inside-MD5, nonce and the login.cgi
     * navigation are all proven from the page — otherwise the caller
     * sends NO credential attempt.
     */
    fun cookieTidRecipe(text: String, language: String): CookieTidRecipe? {
        if (!text.contains("tid=", ignoreCase = true)) return null
        val loginPath = Regex(
            """(?:window\.)?location(?:\.replace\s*\(|\.href\s*=|\s*=)\s*['"]([^'"]*login\.cgi[^'"]*)['"]""",
            RegexOption.IGNORE_CASE,
        ).find(text)?.groupValues?.get(1)?.let { raw ->
            val path = raw.substringBefore('?').trim()
            if (path.startsWith("/")) path else "/$path"
        }
        // Element variables: var Username = getElementById('txt_Username')
        val elementVars = mutableMapOf<String, String>()
        Regex(
            """\b([A-Za-z_$][\w$]*)\s*=\s*(?:document\.)?getElementById\s*\(\s*['"]([^'"]+)['"]\s*\)""",
        ).findAll(text).forEach {
            elementVars[it.groupValues[1]] = it.groupValues[2]
        }
        // Nonce variables: var cnt = GetRandCnt();
        val nonceVars = Regex(
            """\b([A-Za-z_$][\w$]*)\s*=\s*GetRandC(?:nt|ount)\s*\(\s*\)""",
            RegexOption.IGNORE_CASE,
        ).findAll(text).map { it.groupValues[1] }.toSet()
        val md5Upper = functionBody(text, "MD5")?.let { body ->
            body.contains("toUpperCase", ignoreCase = true)
        } ?: false

        lateinit var parseConcat: (String, Int) -> List<CookiePart>?

        fun parseTerm(raw: String, depth: Int): List<CookiePart>? {
            var term = raw.trim()
            if (term.startsWith("(") && term.endsWith(")") &&
                matchingParen(term) == term.lastIndex
            ) {
                term = term.substring(1, term.lastIndex).trim()
                return parseConcat(term, depth + 1)
            }
            // String literal (either quote, escapes minimal).
            Regex("""^'((?:[^'\\]|\\.)*)'$""").matchEntire(term)?.let {
                return listOf(CookiePart.Literal(unescapeJs(it.groupValues[1])))
            }
            Regex("""^"((?:[^"\\]|\\.)*)"$""").matchEntire(term)?.let {
                return listOf(CookiePart.Literal(unescapeJs(it.groupValues[1])))
            }
            if (Regex("""^-?\d+$""").matches(term)) {
                return listOf(CookiePart.Literal(term))
            }
            // MD5(...) / hex_md5(...) with optional case conversion.
            Regex(
                """^(?:MD5|hex_md5)\s*\((.*)\)\s*(?:\.\s*(toUpperCase|toLowerCase)\s*\(\s*\))?$""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            ).matchEntire(term)?.let { match ->
                val inner = parseConcat(match.groupValues[1], depth + 1)
                    ?: return null
                val upper = when (match.groupValues[2].lowercase()) {
                    "touppercase" -> true
                    "tolowercase" -> false
                    else -> md5Upper
                }
                return listOf(CookiePart.Md5(inner, upper))
            }
            Regex(
                """^base64encode\s*\((.*)\)$""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            ).matchEntire(term)?.let { match ->
                val inner = parseConcat(match.groupValues[1], depth + 1)
                    ?: return null
                return listOf(CookiePart.Base64Of(inner))
            }
            if (Regex(
                    """^GetRandC(?:nt|ount)\s*\(\s*\)$""",
                    RegexOption.IGNORE_CASE,
                ).matches(term)
            ) {
                return listOf(CookiePart.Nonce)
            }
            // getElementById('txt_Username').value
            Regex(
                """^(?:document\.)?getElementById\s*\(\s*['"]([^'"]+)['"]\s*\)\s*(?:\.value)?$""",
            ).matchEntire(term)?.let { match ->
                return when {
                    match.groupValues[1].contains("username", true) ->
                        listOf(CookiePart.Username)
                    match.groupValues[1].contains("password", true) ->
                        listOf(CookiePart.Password)
                    else -> null
                }
            }
            // <elementVar>.value
            Regex("""^([A-Za-z_$][\w$]*)\.value$""").matchEntire(term)
                ?.let { match ->
                    val name = match.groupValues[1]
                    val elementId = elementVars[name]
                    return when {
                        elementId?.contains("username", true) == true ||
                            name.equals("Username", true) ||
                            name.equals("UserName", true) ->
                            listOf(CookiePart.Username)
                        elementId?.contains("password", true) == true ||
                            name.equals("Password", true) ||
                            name.equals("PassWord", true) ->
                            listOf(CookiePart.Password)
                        else -> null
                    }
                }
            // Bare identifier.
            if (Regex("""^[A-Za-z_$][\w$]*$""").matches(term)) {
                when {
                    term in nonceVars ||
                        term.equals("cnt", true) ||
                        term.equals("nonce", true) ->
                        return listOf(CookiePart.Nonce)
                    term.equals("Language", true) ->
                        return listOf(CookiePart.Language)
                    term.equals("username", true) ->
                        return listOf(CookiePart.Username)
                    term.equals("password", true) ->
                        return listOf(CookiePart.Password)
                }
                // Resolve a variable assignment (var x = <expr>;),
                // skipping element lookups handled above.
                val rhs = assignmentRhs(text, term)
                    ?.takeIf {
                        !it.contains("getElementById", true) &&
                            !it.contains("document.cookie", true)
                    } ?: return null
                if (rhs.trim() == term) return null
                return parseConcat(rhs, depth + 1)
            }
            return null
        }

        parseConcat = { expr, depth ->
            if (depth > 6) {
                null
            } else {
                val parts = mutableListOf<CookiePart>()
                var ok = true
                for (term in splitTopLevelPlus(expr)) {
                    val parsed = parseTerm(term, depth)
                    if (parsed == null) {
                        ok = false
                        break
                    }
                    parts += parsed
                }
                if (ok) parts else null
            }
        }

        // Every document.cookie assignment, statement-scanned so a
        // ';' inside a literal (";path=/") does not truncate it.
        val candidates = mutableListOf<List<CookiePart>>()
        var unparsedTid = false
        for (assign in Regex("""document\.cookie\s*=\s*""")
            .findAll(text)) {
            var expr = statementFrom(text, assign.range.last + 1)
                ?: continue
            if (expr.contains("expires", true) ||
                expr.contains("toGMTString", true)
            ) {
                continue // expiring the old cookie, not the login one
            }
            if (Regex("""^[A-Za-z_$][\w$]*$""").matches(expr.trim())) {
                expr = assignmentRhs(text, expr.trim()) ?: continue
            }
            val parts = parseConcat(expr, 0)
            if (parts == null) {
                if (expr.contains("tid=", true)) unparsedTid = true
                continue
            }
            candidates += parts
        }
        val parts = candidates.firstOrNull { candidate ->
            flattenParts(candidate).any {
                it is CookiePart.Literal &&
                    it.value.contains("tid=", ignoreCase = true)
            }
        } ?: return CookieTidRecipe(
            emptyList(), "unparsed", false,
            if (unparsedTid) {
                "tid cookie expression could not be parsed"
            } else {
                "no tid cookie assignment found"
            },
            loginPath,
        )
        val flat = flattenParts(parts)
        val missing = mutableListOf<String>()
        if (flat.none { it == CookiePart.Username }) missing += "username"
        val passwordInMd5 = parts.any { part ->
            part is CookiePart.Md5 &&
                flattenParts(listOf(part)).any { it == CookiePart.Password }
        }
        if (!passwordInMd5) missing += "password inside MD5"
        if (flat.none { it == CookiePart.Nonce }) missing += "nonce"
        if (loginPath == null) missing += "login.cgi navigation"
        return CookieTidRecipe(
            parts = parts,
            shape = cookieShape(parts),
            confident = missing.isEmpty(),
            reason = if (missing.isEmpty()) null else
                "missing " + missing.joinToString(", "),
            loginPath = loginPath,
        )
    }

    private fun flattenParts(parts: List<CookiePart>): List<CookiePart> =
        parts.flatMap { part ->
            when (part) {
                is CookiePart.Md5 -> listOf(part) + flattenParts(part.inner)
                is CookiePart.Base64Of ->
                    listOf(part) + flattenParts(part.inner)
                else -> listOf(part)
            }
        }

    /** Recipe shape with placeholders — never credential/nonce values. */
    fun cookieShape(parts: List<CookiePart>): String =
        parts.joinToString("+") { part ->
            when (part) {
                is CookiePart.Literal ->
                    "'" + part.value.replace(Regex("""\d{3,}"""), "###") + "'"
                CookiePart.Username -> "username"
                CookiePart.Password -> "password"
                CookiePart.Nonce -> "cnt"
                CookiePart.Language -> "Language"
                is CookiePart.Md5 -> "MD5(" + cookieShape(part.inner) + ")"
                is CookiePart.Base64Of ->
                    "base64encode(" + cookieShape(part.inner) + ")"
            }
        }

    private fun unescapeJs(value: String): String = value
        .replace("\\'", "'").replace("\\\"", "\"")
        .replace("\\\\", "\\")

    /**
     * Statement text starting at [start] up to the top-level ';'
     * (quotes and parens respected, so ";path=/" inside a literal
     * does not end the statement).
     */
    private fun statementFrom(text: String, start: Int): String? {
        var depth = 0
        var quote: Char? = null
        var i = start
        while (i < text.length) {
            val c = text[i]
            when {
                quote != null -> {
                    if (c == '\\') i++
                    else if (c == quote) quote = null
                }
                c == '\'' || c == '"' -> quote = c
                c == '(' || c == '[' || c == '{' -> depth++
                c == ')' || c == ']' || c == '}' -> depth--
                c == ';' && depth == 0 ->
                    return text.substring(start, i).trim()
                c == '\n' && depth == 0 &&
                    text.substring(start, i).isNotBlank() &&
                    !text.substring(start, i).trimEnd().endsWith("+") ->
                    return text.substring(start, i).trim()
            }
            i++
        }
        return text.substring(start).trim().takeIf { it.isNotEmpty() }
    }

    /** RHS of the last `var name = ...;` / `name = ...;` assignment. */
    private fun assignmentRhs(text: String, name: String): String? {
        val matches = Regex(
            """(?:var\s+|let\s+|const\s+)?\b${Regex.escape(name)}\s*=(?!=)\s*""",
        ).findAll(text).toList()
        for (match in matches.asReversed()) {
            val rhs = statementFrom(text, match.range.last + 1)
            if (!rhs.isNullOrBlank()) return rhs
        }
        return null
    }

    /**
     * Every string literal in [text], tokenized properly: a quote
     * opens a literal and the SAME quote closes it. Regex scanning
     * matched across concatenated literals (v1.0.9 skeleton ate the
     * cookie expression as one 72-char "string").
     */
    fun stringLiterals(text: String): List<String> {
        val out = mutableListOf<String>()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\'' || c == '"') {
                val end = literalEnd(text, i)
                if (end > i) {
                    out += text.substring(i + 1, end)
                    i = end + 1
                    continue
                }
            }
            i++
        }
        return out
    }

    /** Index of the closing quote of the literal opening at [open]. */
    private fun literalEnd(text: String, open: Int): Int {
        val quote = text[open]
        var i = open + 1
        while (i < text.length) {
            when {
                text[i] == '\\' -> i++
                text[i] == quote -> return i
                text[i] == '\n' -> return -1
            }
            i++
        }
        return -1
    }

    /**
     * location.href / window.location / location.replace URL-build
     * recipe: `'login.cgi?UserName=' + user + '&PassWord=' + pwd…`.
     * Returns (path, ordered fields) or null.
     */
    fun locationRecipe(
        text: String,
    ): Pair<String, List<Pair<String, String>>>? {
        val assignments = Regex(
            """(?:window\.)?location(?:\.href)?\s*=\s*([^;]{1,800})""" +
                """|(?:window\.)?location\.replace\s*\(\s*([^;]{1,800}?)\)\s*;""",
            RegexOption.DOT_MATCHES_ALL,
        ).findAll(text)
        for (assign in assignments) {
            val expr = assign.groupValues[1].ifEmpty { assign.groupValues[2] }
            if (!expr.contains("login.cgi", ignoreCase = true)) continue
            val parts = splitTopLevelPlus(expr)
            // Rebuild a template: literals verbatim, expressions as
            // numbered placeholders we can map back to exprs.
            val exprs = mutableListOf<String>()
            val template = StringBuilder()
            for (part in parts) {
                val literal = Regex("""^['"]([^'"]*)['"]$""")
                    .matchEntire(part.trim())?.groupValues?.get(1)
                if (literal != null) {
                    template.append(literal)
                } else {
                    template.append("\u0001${exprs.size}\u0002")
                    exprs += part.trim()
                }
            }
            val url = template.toString()
            val path = url.substringBefore('?').trim()
            if (!path.contains("login.cgi", ignoreCase = true)) continue
            val query = url.substringAfter('?', "")
            val fields = mutableListOf<Pair<String, String>>()
            for (pair in query.split('&')) {
                val key = pair.substringBefore('=').trim()
                val rawValue = pair.substringAfter('=', "")
                if (key.isEmpty()) continue
                val placeholder = Regex("""\u0001(\d+)\u0002""")
                    .find(rawValue)
                val value = when {
                    placeholder != null ->
                        exprs.getOrNull(placeholder.groupValues[1].toInt())
                            ?: "''"
                    rawValue.isEmpty() -> "''"
                    else -> "'$rawValue'"
                }
                fields += key to value
            }
            if (fields.isNotEmpty()) {
                return (if (path.startsWith("/")) path else "/$path") to fields
            }
        }
        return null
    }

    /** stModifyUserInfo params + call-site arg kinds (no values). */
    fun stModifyShape(text: String): String {
        val ctor = Regex("""function\s+stModifyUserInfo\s*\(([^)]*)\)""")
            .find(text) ?: return "absent"
        val params = ctor.groupValues[1].split(',')
            .map { it.trim() }.filter { it.isNotEmpty() }
        val body = functionBody(text, "stModifyUserInfo").orEmpty()
        val props = Regex("""this\.([A-Za-z_$][\w$.]*)\s*=\s*([A-Za-z_$][\w$]*)""")
            .findAll(body).map { "${it.groupValues[1]}=${it.groupValues[2]}" }
            .toList()
        val callArgs = callArguments(text, "new\\s+stModifyUserInfo")
            .firstOrNull().orEmpty()
        val kinds = callArgs.map { classifyKind(it, text) }
        return "params(${params.joinToString(",")})" +
            " props(${props.joinToString(",").ifEmpty { "none" }})" +
            " callArgs(${kinds.joinToString(",").ifEmpty { "none" }})"
    }

    /** Password expression shape with values abstracted away. */
    fun passwordExprShape(
        text: String,
        params: List<Pair<String, String>>,
    ): String {
        val expr = params.firstOrNull { (field, _) ->
            field.contains("password", true) || field.contains("PassWord")
        }?.second ?: return "unknown"
        return shapeOf(resolveExpr(expr, text))
    }

    private fun shapeOf(expr: String): String {
        var shape = expr.trim()
        shape = shape.replace(
            Regex("""['"][^'"]*['"]"""), "'lit'",
        )
        shape = shape.replace(
            Regex(
                """(?i)(?:document\.)?getElementById\(\s*'lit'\s*\)(?:\.value)?|[\w$.]*txt_Password[\w$.]*|Password\.value|getValue\([^)]*\)""",
            ),
            "pwd",
        )
        shape = shape.replace(
            Regex(
                """(?i)(?:document\.)?getElementById\(\s*'lit'\s*\)(?:\.value)?|[\w$.]*txt_Username[\w$.]*|Username\.value""",
            ),
            "user",
        )
        shape = shape.replace(Regex("""\bcnt\b|GetRandCnt\(\)"""), "cnt")
        return shape.replace(Regex("""\s+"""), " ").take(80)
            .ifEmpty { "unknown" }
    }

    /** Resolve a bare variable to its assignment RHS (one level loop). */
    private fun resolveExpr(expr: String, text: String): String {
        var current = expr.trim()
        repeat(4) {
            if (!Regex("""^[A-Za-z_$][\w$]*$""").matches(current)) {
                return current
            }
            val rhs = Regex(
                """\b${Regex.escape(current)}\s*=\s*([^;\n]{1,240})""",
            ).findAll(text).map { it.groupValues[1].trim() }
                .firstOrNull {
                    // Element reads ARE the value source for
                    // username/password variables; other element
                    // lookups (form objects) are not values.
                    it.contains("txt_Password", true) ||
                        it.contains("txt_Username", true) ||
                        (!it.contains("getElementById", true) &&
                            !it.contains("querySelector", true))
                } ?: return current
            current = rhs
        }
        return current
    }

    /** Classify a submit value expression by what it carries. */
    fun classifyKind(rawExpr: String, text: String): String {
        val expr = resolveExpr(rawExpr, text)
        val lower = expr.lowercase()
        return when {
            lower.contains("txt_password") ||
                Regex("""\bpassword\b""").containsMatchIn(lower) &&
                (lower.contains("value") || lower.contains("md5") ||
                    lower.contains("base64")) ||
                (lower.contains(".value") &&
                    (lower.contains("md5") ||
                        lower.contains("base64encode"))) ->
                "password-expr"
            lower.contains("txt_username") ||
                Regex("""\busername\b""").containsMatchIn(lower) &&
                lower.contains("value") -> "username"
            lower.contains("getrandcnt") ||
                Regex("""\bcnt\b|\bnonce\b|\btoken\b""")
                    .containsMatchIn(lower) -> "nonce"
            lower.contains("language") || lower.contains("english") ->
                "language"
            Regex("""^['"][^'"]*['"]$""").matches(expr.trim()) ->
                "literal-len${expr.trim().length - 2}"
            Regex("""^\d+$""").matches(expr.trim()) -> "number"
            else -> "expr"
        }
    }

    /**
     * Ordered recipe fields from every parsed submit construction.
     * Div* assignments are error-display divs, not submit fields.
     */
    private fun buildRecipe(
        text: String,
        params: List<Pair<String, String>>,
        nonce: String?,
    ): List<RecipeField> {
        val out = mutableListOf<RecipeField>()
        for ((field, expr) in params) {
            if (field.startsWith("Div", ignoreCase = true)) continue
            val resolved = resolveExpr(expr, text)
            val kind = when {
                field.contains("password", true) ||
                    classifyKind(expr, text) == "password-expr" ->
                    RecipeFieldKind.PASSWORD
                field.contains("username", true) ||
                    classifyKind(expr, text) == "username" ->
                    RecipeFieldKind.USERNAME
                field.contains("language", true) ->
                    RecipeFieldKind.LANGUAGE
                field.contains("token", true) ||
                    classifyKind(expr, text) == "nonce" ->
                    RecipeFieldKind.NONCE
                Regex("""^['"]([^'"]*)['"]$""")
                    .matchEntire(resolved.trim()) != null ->
                    RecipeFieldKind.LITERAL
                else -> RecipeFieldKind.UNKNOWN
            }
            val literal = if (kind == RecipeFieldKind.LITERAL) {
                Regex("""^['"]([^'"]*)['"]$""")
                    .matchEntire(resolved.trim())?.groupValues?.get(1)
            } else {
                null
            }
            // A password field whose expression never mentions the
            // password input is not a proven password field.
            val provenKind = if (kind == RecipeFieldKind.PASSWORD &&
                classifyKind(expr, text) != "password-expr" &&
                !resolved.contains("base64encode", true) &&
                !resolved.contains("md5", true)
            ) {
                RecipeFieldKind.UNKNOWN
            } else {
                kind
            }
            out += RecipeField(field, provenKind, literal)
        }
        return out.distinctBy { it.name.lowercase() }
    }

    /**
     * Object-literal submit data: `$.ajax({data:{UserName:…, …}})`,
     * `$.post(url, {…})`, `data: {…}` — field to expression.
     */
    fun objectLiteralFields(text: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        val dataBlocks = mutableListOf<String>()
        Regex("""data\s*:\s*[{]""").findAll(text).forEach { match ->
            balancedBlock(text, match.range.last)?.let { dataBlocks += it }
        }
        Regex("""[$]\.(?:post|get)\s*\(""").findAll(text).forEach { match ->
            val args = callArgumentsAt(text, match.range.last)
            args.getOrNull(1)?.trim()?.takeIf { it.startsWith("{") }
                ?.let { dataBlocks += it.removeSurrounding("{", "}") }
        }
        for (block in dataBlocks) {
            for (entry in splitTopLevelCommas(block)) {
                val colon = topLevelColon(entry)
                if (colon <= 0) continue
                val key = entry.substring(0, colon).trim()
                    .trim('\'', '"')
                val value = entry.substring(colon + 1).trim()
                if (key.isNotEmpty() && value.isNotEmpty()) out += key to value
            }
        }
        return out
    }

    private fun topLevelColon(expr: String): Int {
        var depth = 0
        var quote: Char? = null
        for (i in expr.indices) {
            val c = expr[i]
            when {
                quote != null -> if (c == quote) quote = null
                c == '\'' || c == '"' -> quote = c
                c == '(' || c == '{' || c == '[' -> depth++
                c == ')' || c == '}' || c == ']' -> depth--
                c == ':' && depth == 0 -> return i
            }
        }
        return -1
    }

    /** Contents of the brace block whose opening brace is at [open]. */
    private fun balancedBlock(text: String, open: Int): String? {
        if (open !in text.indices || text[open] != '{') return null
        var depth = 0
        var quote: Char? = null
        for (i in open until text.length) {
            val c = text[i]
            when {
                quote != null -> if (c == quote) quote = null
                c == '\'' || c == '"' -> quote = c
                c == '{' -> depth++
                c == '}' -> {
                    depth--
                    if (depth == 0) return text.substring(open + 1, i)
                }
            }
        }
        return null
    }

    /** Argument lists of every call matching [namePattern]. */
    private fun callArguments(
        text: String,
        namePattern: String,
    ): List<List<String>> =
        Regex("""$namePattern\s*\(""").findAll(text)
            .map { callArgumentsAt(text, it.range.last) }
            .filter { it.isNotEmpty() }
            .toList()

    /** Split the argument list whose opening paren is at [open]. */
    private fun callArgumentsAt(text: String, open: Int): List<String> {
        if (open !in text.indices || text[open] != '(') return emptyList()
        var depth = 0
        var quote: Char? = null
        for (i in open until text.length) {
            val c = text[i]
            when {
                quote != null -> if (c == quote) quote = null
                c == '\'' || c == '"' -> quote = c
                c == '(' -> depth++
                c == ')' -> {
                    depth--
                    if (depth == 0) {
                        return splitTopLevelCommas(
                            text.substring(open + 1, i),
                        ).filter { it.isNotEmpty() }
                    }
                }
            }
        }
        return emptyList()
    }

    private fun splitTopLevelCommas(expr: String): List<String> {
        val parts = mutableListOf<String>()
        var depth = 0
        var quote: Char? = null
        var start = 0
        for (i in expr.indices) {
            val c = expr[i]
            when {
                quote != null -> if (c == quote) quote = null
                c == '\'' || c == '"' -> quote = c
                c == '(' -> depth++
                c == ')' -> depth--
                c == ',' && depth == 0 -> {
                    parts += expr.substring(start, i)
                    start = i + 1
                }
            }
        }
        parts += expr.substring(start)
        return parts.map { it.trim() }
    }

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
            field.contains("password", ignoreCase = true)
        }?.second
            ?: Regex("""['"]PassWord['"]\s*[:=]\s*([^,;]{0,120})""")
                .find(text)?.groupValues?.get(1)
        // PassWord may be assigned a variable computed earlier in
        // SubmitForm (var pwd = base64encode(...); ... = pwd).
        val resolved = assignment?.trim()?.let { expr ->
            if (Regex("""^[A-Za-z_$][\w$]*$""").matches(expr)) {
                Regex(
                    """\b${Regex.escape(expr)}\s*=\s*([^;\n]{1,200})""",
                ).findAll(text).map { it.groupValues[1].trim() }
                    .firstOrNull { !it.contains("getElementById", true) }
                    ?: expr
            } else {
                expr
            }
        }
        val scope = resolved ?: text
        // Nonce-salted variants: base64encode(hex_md5(pwd) + cnt) etc.
        // Only from the actual PassWord expression, never page-wide.
        if (resolved != null &&
            (Regex("""\bcnt\b""").containsMatchIn(assignment) ||
                assignment.contains("GetRandCnt", ignoreCase = true))
        ) {
            val lower = resolved.lowercase()
            val md5At2 = lower.indexOf("md5")
            val cntAt = Regex("""\bcnt\b|getrandcnt""")
                .find(lower)?.range?.first ?: -1
            val pwdAt = lower.indexOf("password")
                .takeIf { it >= 0 } ?: lower.indexOf("getvalue")
            if (lower.contains("base64encode")) {
                return when {
                    md5At2 >= 0 && cntAt > md5At2 ->
                        PasswordTransform.BASE64_MD5_NONCE
                    md5At2 >= 0 -> PasswordTransform.BASE64_NONCE_MD5
                    pwdAt >= 0 && cntAt > pwdAt ->
                        PasswordTransform.BASE64_PASSWORD_NONCE
                    else -> PasswordTransform.BASE64_NONCE_PASSWORD
                }
            }
        }
        val base64At = scope.indexOf("base64encode", ignoreCase = true)
        val md5At = Regex("""(?:hex_)?md5\s*\(""", RegexOption.IGNORE_CASE)
            .find(scope)?.range?.first ?: -1
        return when {
            // Both helpers wrap the password: outermost call wins the
            // order — base64encode(hex_md5(x)) vs hex_md5(base64encode(x)).
            base64At >= 0 && md5At >= 0 && resolved != null ->
                if (base64At < md5At) {
                    PasswordTransform.BASE64_OF_MD5_HEX
                } else {
                    PasswordTransform.MD5_HEX_OF_BASE64
                }
            base64At >= 0 -> PasswordTransform.BASE64
            md5At >= 0 -> PasswordTransform.MD5_HEX
            Regex("""sha-?256\s*\(""", RegexOption.IGNORE_CASE).containsMatchIn(scope) ->
                PasswordTransform.SHA256_HEX
            resolved != null &&
                (resolved.contains("getValue", ignoreCase = true) ||
                    resolved.contains("value", ignoreCase = true)) ->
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
            ?: Regex("""\.action\s*=\s*['"]([^'"]*login\.cgi[^'"]*)['"]""")
                .find(text)?.groupValues?.get(1)
            ?: Regex("""url\s*:\s*['"]([^'"]*login\.cgi[^'"]*)['"]""")
                .find(text)?.groupValues?.get(1)
            ?: Regex("""[$]\.(?:post|get)\s*\(\s*['"]([^'"]*login\.cgi[^'"]*)['"]""")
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

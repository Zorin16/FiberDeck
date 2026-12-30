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
enum class PasswordTransform { BASE64, MD5_HEX, SHA256_HEX, PLAIN }

data class LoginScheme(
    val transform: PasswordTransform = PasswordTransform.BASE64,
    val userField: String = "UserName",
    val passwordField: String = "PassWord",
    val languageField: String = "Language",
    val tokenField: String = "x.X_HW_Token",
    val language: String = "english",
    val loginPath: String = "/login.cgi",
    val tokenPath: String = "/asp/GetRandCount.asp",
    /** Page JS sets `Cookie=body:Language:<lang>:id=-1` before submit. */
    val preLoginCookie: Boolean = true,
) {
    fun encodePassword(password: String): String = when (transform) {
        PasswordTransform.BASE64 ->
            Base64.getEncoder().encodeToString(password.toByteArray(Charsets.UTF_8))
        PasswordTransform.MD5_HEX -> digestHex("MD5", password)
        PasswordTransform.SHA256_HEX -> digestHex("SHA-256", password)
        PasswordTransform.PLAIN -> password
    }

    /**
     * Form body exactly as the panel form would send it, except base64
     * padding `=` is left raw: proper form parsers accept it in a value,
     * and some old CGI parsers never percent-decode `%3D`, which silently
     * corrupts the padded base64 and rejects a correct password.
     */
    fun formBody(username: String, password: String, token: String): String =
        listOf(
            userField to username,
            passwordField to encodePassword(password),
            languageField to language,
            tokenField to token,
        ).joinToString("&") { (k, v) -> "${formEncode(k)}=${formEncode(v)}" }

    fun preLoginCookieValue(): String = "body:Language:$language:id=-1"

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

    fun scriptSources(html: String): List<String> =
        Regex("""<script[^>]+src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html)
            .map { it.groupValues[1] }
            .filter { !it.startsWith("http://") && !it.startsWith("https://") }
            .map { if (it.startsWith("/")) it else "/$it" }
            .distinct()
            .take(6)
            .toList()

    fun looksLikeLoginPage(html: String): Boolean =
        html.contains("PassWord") &&
            (html.contains("login.cgi") || html.contains("GetRandCount"))

    fun detect(pageHtml: String, scriptBodies: List<String> = emptyList()): LoginScheme {
        val text = (listOf(pageHtml) + scriptBodies).joinToString("\n")
        val language = Regex("""Var_DefaultLang\s*=\s*['"]([^'"]+)['"]""")
            .find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
            ?: "english"
        return LoginScheme(
            transform = detectTransform(text),
            userField = addParameterField(text, "UserName") ?: "UserName",
            passwordField = addParameterField(text, "PassWord") ?: "PassWord",
            languageField = addParameterField(text, "Language") ?: "Language",
            tokenField = tokenField(text),
            language = language,
            loginPath = loginPath(text),
            tokenPath = tokenPath(text),
            // The captured browser flow always carries this cookie on the
            // login POST; page JS that mentions it confirms, absence in a
            // minified page does not disprove it, and sending it is what
            // the browser does — so it stays on unless the page proves a
            // different cookie scheme.
            preLoginCookie = true,
        )
    }

    private fun detectTransform(text: String): PasswordTransform {
        // Look at how PassWord is assigned/submitted, not just which
        // helper functions exist somewhere on the page.
        val assignment = Regex(
            """(?:addParameter|setParameter)\s*\(\s*['"]PassWord['"]\s*,\s*([^;]{0,120})""",
        ).find(text)?.groupValues?.get(1)
            ?: Regex("""['"]PassWord['"]\s*[:=]\s*([^,;]{0,120})""")
                .find(text)?.groupValues?.get(1)
        val scope = assignment ?: text
        return when {
            scope.contains("base64encode", ignoreCase = true) ||
                scope.contains("base64Encode", ignoreCase = true) ->
                PasswordTransform.BASE64
            Regex("""\bmd5\s*\(""", RegexOption.IGNORE_CASE).containsMatchIn(scope) ->
                PasswordTransform.MD5_HEX
            Regex("""sha-?256\s*\(""", RegexOption.IGNORE_CASE).containsMatchIn(scope) ->
                PasswordTransform.SHA256_HEX
            assignment != null &&
                (assignment.contains("getValue", ignoreCase = true) ||
                    assignment.contains("value", ignoreCase = true)) ->
                PasswordTransform.PLAIN
            // No assignment found: fall back to helper presence, then to
            // the documented HG-series default.
            text.contains("base64encode", ignoreCase = true) ->
                PasswordTransform.BASE64
            else -> PasswordTransform.BASE64
        }
    }

    private fun addParameterField(text: String, expected: String): String? =
        Regex(
            """(?:addParameter|setParameter)\s*\(\s*['"](${Regex.escape(expected)})['"]""",
            RegexOption.IGNORE_CASE,
        ).find(text)?.groupValues?.get(1)

    private fun tokenField(text: String): String =
        Regex(
            """(?:addParameter|setParameter)\s*\(\s*['"]([^'"]*Token[^'"]*)['"]""",
            RegexOption.IGNORE_CASE,
        ).find(text)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
            ?: "x.X_HW_Token"

    private fun loginPath(text: String): String {
        val raw = Regex("""setAction\s*\(\s*['"]([^'"]*login\.cgi[^'"]*)['"]""")
            .find(text)?.groupValues?.get(1)
            ?: Regex("""action\s*=\s*["']([^"']*login\.cgi[^"']*)["']""", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1)
            ?: return "/login.cgi"
        val path = raw.substringBefore('?').trim()
        return if (path.startsWith("/")) path else "/$path"
    }

    private fun tokenPath(text: String): String {
        val raw = Regex("""['"]([^'"]*GetRandCount\.asp[^'"]*)['"]""")
            .find(text)?.groupValues?.get(1) ?: return "/asp/GetRandCount.asp"
        val path = raw.substringBefore('?').trim()
        return if (path.startsWith("/")) path else "/$path"
    }
}

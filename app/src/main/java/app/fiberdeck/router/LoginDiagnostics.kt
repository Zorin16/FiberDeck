package app.fiberdeck.router

/**
 * Plain-text record of one login attempt's detection path, copyable
 * from the login error so a failure screenshot/paste is decisive
 * instead of another guessing round.
 *
 * Redaction rule: this NEVER records username, password, cookie
 * values, nonce/token values, or hashes — only paths (query strings
 * stripped, they can carry tokens), HTTP codes, byte sizes, the page
 * title, script names, which known markers were found where, the
 * chosen mode, and the submit response shape.
 */
class LoginDiagnostics {
    private val lines = mutableListOf<String>()

    fun fetch(path: String, code: Int?, bytes: Int?, failure: String? = null) {
        val clean = cleanPath(path)
        lines += when {
            failure != null -> "fetch $clean -> failed ($failure)"
            else -> "fetch $clean -> HTTP $code, ${bytes ?: 0} bytes"
        }
    }

    fun note(text: String) {
        lines += text
    }

    fun title(rawTitle: String?) {
        val clean = rawTitle
            ?.replace(Regex("""<[^>]*>"""), " ")
            ?.replace(Regex("""\s+"""), " ")
            ?.trim()
            ?.take(80)
            ?.takeIf { it.isNotEmpty() }
        lines += "page title: ${clean ?: "(none)"}"
    }

    fun markers(source: String, found: List<String>) {
        lines += "markers in ${cleanPath(source)}: " +
            if (found.isEmpty()) "none" else found.joinToString(", ")
    }

    fun mode(mode: LoginMode, detail: String) {
        lines += "chosen mode: $mode ($detail)"
    }

    /**
     * Detection summary: nonce presence (never its value), token
     * field name, password transform, form action path and query
     * KEYS only (values can carry tokens).
     */
    fun scheme(
        nonceFound: Boolean,
        tokenField: String,
        transform: String,
        actionPath: String,
        queryKeys: List<String>,
        nonceShape: String = "",
        fieldNames: List<String> = emptyList(),
    ) {
        lines += "scheme: GetRandCnt nonce ${if (nonceFound) "found" else "not found"}" +
            (if (nonceShape.isNotEmpty()) " ($nonceShape)" else "") +
            ", token field $tokenField, password transform $transform" +
            ", fields ${fieldNames.joinToString(",").ifEmpty { "none parsed" }}" +
            ", form action ${cleanPath(actionPath)}" +
            if (queryKeys.isEmpty()) "" else " query keys ${queryKeys.joinToString(",")}"
    }

    fun submit(method: String, path: String, code: Int?, bytes: Int?, shape: String) {
        lines += "submit $method ${cleanPath(path)} -> " +
            (code?.let { "HTTP $it, ${bytes ?: 0} bytes" } ?: "no response") +
            ", shape: $shape"
    }

    fun render(): String =
        (listOf("FiberDeck login diagnostics") + lines).joinToString("\n")

    companion object {
        /** Path only — query strings can carry tokens, never record them. */
        fun cleanPath(path: String): String =
            path.substringBefore('?').substringBefore('#')
                .ifBlank { "/" }

        fun pageTitle(html: String): String? =
            Regex("""<title[^>]*>(.*?)</title>""", setOf(
                RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL,
            )).find(html)?.groupValues?.get(1)

        /** Response shape from structural markers only, never body text. */
        fun responseShape(body: String, location: String?): String {
            val parts = mutableListOf<String>()
            if (body.contains("<frameset", ignoreCase = true)) parts += "frameset"
            if (body.contains("index.asp", ignoreCase = true)) parts += "index.asp"
            if (location?.contains("index.asp", ignoreCase = true) == true) {
                parts += "redirect index.asp"
            }
            if (body.contains("txt_Password") || body.contains("PassWord")) {
                parts += "login form again"
            }
            if (body.isBlank()) parts += "empty body"
            val shape = if (parts.isEmpty()) "unrecognized" else parts.joinToString("+")
            // Title + first-line KIND only: the raw first line of a
            // re-rendered login page can carry the fresh nonce.
            val title = pageTitle(body)
                ?.replace(Regex("""<[^>]*>"""), " ")
                ?.replace(Regex("""\s+"""), " ")?.trim()?.take(60)
                ?.takeIf { it.isNotEmpty() }
            val firstLine = body.lineSequence()
                .firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            val firstKind = when {
                firstLine.startsWith("<html", true) ||
                    firstLine.startsWith("<!DOCTYPE", true) -> "html"
                firstLine.startsWith("<script", true) -> "script"
                firstLine.startsWith("var ", true) -> "var"
                firstLine.startsWith("<frameset", true) -> "frameset"
                firstLine.isEmpty() -> "none"
                else -> "other"
            }
            return shape + ", first line: $firstKind" +
                (title?.let { ", title: $it" } ?: "")
        }
    }
}

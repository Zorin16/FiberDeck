package app.fiberdeck.router

/**
 * Defensive parsers for HG-series panel pages.
 *
 * The panel renders data two ways, depending on firmware generation:
 *  1. JavaScript constructor arrays, e.g.
 *     `var userDevices = new Array(new stUserDevInfo("...","..."), null);`
 *  2. Plain HTML label/value tables filled server-side.
 *
 * Both are extracted generically here; per-page mapping functions then pick
 * fields by position and by content heuristics (MAC/IP shapes, known
 * keywords). Anything unrecognized stays null so the UI can show an honest
 * "not provided by this firmware" state instead of a wrong value.
 */
object Parsers {

    data class JsObject(val constructor: String, val args: List<String>)

    private val constructorRegex =
        Regex("""new\s+([A-Za-z_$][\w$]*)\s*\(([^()]*(?:\([^()]*\)[^()]*)*)\)""")

    /**
     * All `new Name("a","b",...)` objects in the page, in order. Panel data
     * nests objects inside `new Array(new USERDevice(...), null)`, so each
     * match's argument text is scanned recursively for nested constructors.
     */
    fun jsObjects(html: String): List<JsObject> {
        val result = mutableListOf<JsObject>()
        fun scan(text: String) {
            for (match in constructorRegex.findAll(text)) {
                val name = match.groupValues[1]
                val argText = match.groupValues[2]
                if (name != "Array" && name != "Object" && name != "Date") {
                    result.add(JsObject(name, splitArgs(argText)))
                }
                if (argText.contains("new ")) scan(argText)
            }
        }
        scan(html)
        return result
    }

    fun jsObjects(html: String, constructorContains: String): List<JsObject> =
        jsObjects(html).filter { it.constructor.contains(constructorContains, ignoreCase = true) }

    /** Splits a JS argument list honoring single/double quotes and escapes. */
    fun splitArgs(raw: String): List<String> {
        val args = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when {
                quote != null -> when {
                    c == '\\' && i + 1 < raw.length -> {
                        current.append(unescapeChar(raw[i + 1], raw, i))
                        i += if (raw[i + 1] == 'x' || raw[i + 1] == 'u') {
                            if (raw[i + 1] == 'x') 3 else 5
                        } else 1
                    }
                    c == quote -> quote = null
                    else -> current.append(c)
                }
                c == '"' || c == '\'' -> quote = c
                c == ',' -> {
                    args.add(current.toString().trim())
                    current.clear()
                }
                else -> current.append(c)
            }
            i++
        }
        val last = current.toString().trim()
        if (last.isNotEmpty() || args.isNotEmpty()) args.add(last)
        return args.map { it.trim() }
    }

    private fun unescapeChar(c: Char, raw: String, slashIndex: Int): Char = when (c) {
        'n' -> '\n'
        'r' -> '\r'
        't' -> '\t'
        'x' -> raw.substring(slashIndex + 2, minOf(slashIndex + 4, raw.length))
            .toIntOrNull(16)?.toChar() ?: 'x'
        'u' -> raw.substring(slashIndex + 2, minOf(slashIndex + 6, raw.length))
            .toIntOrNull(16)?.toChar() ?: 'u'
        else -> c
    }

    private val tagRegex = Regex("""<[^>]+>""")
    private val scriptRegex = Regex("""(?is)<script.*?</script>""")
    private val styleRegex = Regex("""(?is)<style.*?</style>""")

    fun stripTags(html: String): String =
        html.replace(scriptRegex, " ")
            .replace(styleRegex, " ")
            .replace(tagRegex, " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace(Regex("""\s+"""), " ")
            .trim()

    /**
     * Label -> value pairs from HTML tables: consecutive <td> cells where a
     * cell looks like a label (ends with ':' or matches a known phrase) and
     * the next cell holds its value.
     */
    fun labelValues(html: String): Map<String, String> {
        val cells = Regex("""(?is)<td[^>]*>(.*?)</td>""")
            .findAll(html)
            .map { stripTags(it.groupValues[1]) }
            .filter { it.isNotEmpty() }
            .toList()
        val result = LinkedHashMap<String, String>()
        var i = 0
        while (i < cells.size - 1) {
            val label = cells[i].trimEnd(':').trim()
            val value = cells[i + 1].trim()
            if (label.length in 2..60 && value.isNotEmpty() &&
                label.any { it.isLetter() } && !label.contains("  ")
            ) {
                result.putIfAbsent(label.lowercase(), value)
                i += 2
            } else {
                i++
            }
        }
        return result
    }

    fun Map<String, String>.find(vararg labelParts: String): String? {
        for (part in labelParts) {
            entries.firstOrNull { it.key.contains(part.lowercase()) }?.let { return it.value }
        }
        return null
    }

    // ---- content-shape helpers -------------------------------------------

    private val macRegex = Regex("""(?i)\b([0-9a-f]{2}[:-]){5}[0-9a-f]{2}\b""")
    private val ipv4Regex = Regex("""\b(\d{1,3}\.){3}\d{1,3}\b""")

    fun findMac(text: String): String? =
        macRegex.find(text)?.value?.uppercase()?.replace('-', ':')

    fun findIpv4(text: String): String? =
        ipv4Regex.findAll(text).map { it.value }
            .firstOrNull { ip -> ip.split('.').all { (it.toIntOrNull() ?: 999) in 0..255 } }

    fun parseDouble(text: String?): Double? =
        text?.let { Regex("""-?\d+(\.\d+)?""").find(it)?.value?.toDoubleOrNull() }

    fun parseLong(text: String?): Long? =
        text?.replace(",", "")?.let { Regex("""-?\d+""").find(it)?.value?.toLongOrNull() }

    fun parseInt(text: String?): Int? = parseLong(text)?.toInt()

    /** "1 days 02:03:04" / "02:03:04" / plain seconds -> seconds. */
    fun parseDurationSeconds(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        val trimmed = text.trim()
        trimmed.toLongOrNull()?.let { return it }
        var total = 0L
        var matched = false
        Regex("""(\d+)\s*(?:days?|d)\b""", RegexOption.IGNORE_CASE).find(trimmed)?.let {
            total += it.groupValues[1].toLong() * 86_400; matched = true
        }
        Regex("""(\d+)\s*(?:hours?|h)\b""", RegexOption.IGNORE_CASE).find(trimmed)?.let {
            total += it.groupValues[1].toLong() * 3_600; matched = true
        }
        Regex("""(\d+)\s*(?:minutes?|mins?|m)\b""", RegexOption.IGNORE_CASE).find(trimmed)?.let {
            total += it.groupValues[1].toLong() * 60; matched = true
        }
        Regex("""(\d+):(\d{2}):(\d{2})""").find(trimmed)?.let {
            total += it.groupValues[1].toLong() * 3_600 +
                it.groupValues[2].toLong() * 60 + it.groupValues[3].toLong()
            matched = true
        } ?: Regex("""(\d+):(\d{2})\b""").find(trimmed)?.let {
            total += it.groupValues[1].toLong() * 60 + it.groupValues[2].toLong()
            matched = true
        }
        return if (matched) total else null
    }
}

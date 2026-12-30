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

    /** A constructor call mapped through its `function stX(...)` definition. */
    data class JsRecord(
        val constructor: String,
        val args: List<String>,
        val fields: Map<String, String>,
    )

    private val constructorCallRegex =
        Regex("""\bnew\s+([A-Za-z_$][\w$]*)\s*\(""")

    /** Balanced `(...)` body starting at [openIndex] (the '('), quote-aware. */
    fun balancedBody(text: String, openIndex: Int): String? =
        balancedBody(text, openIndex, '(', ')')

    fun balancedBody(text: String, openIndex: Int, open: Char, close: Char): String? {
        if (openIndex !in text.indices || text[openIndex] != open) return null
        var depth = 0
        var quote: Char? = null
        var i = openIndex
        while (i < text.length) {
            val c = text[i]
            when {
                quote != null -> when {
                    c == '\\' -> i++
                    c == quote -> quote = null
                }
                c == '"' || c == '\'' -> quote = c
                c == open -> depth++
                c == close -> {
                    depth--
                    if (depth == 0) return text.substring(openIndex + 1, i)
                }
            }
            i++
        }
        return null
    }

    /**
     * All `new Name("a","b",...)` objects in the page, in order, with
     * balanced-paren argument extraction (nested calls and quoted parens
     * survive). `new Array(...)` wrappers are skipped but their nested
     * data constructors are still found by the linear scan.
     */
    fun jsObjects(html: String): List<JsObject> {
        val result = mutableListOf<JsObject>()
        for (match in constructorCallRegex.findAll(html)) {
            val name = match.groupValues[1]
            if (name == "Array" || name == "Object" || name == "Date") continue
            val open = match.range.last
            val argText = balancedBody(html, open) ?: continue
            result.add(JsObject(name, splitArgs(argText)))
        }
        return result
    }

    /**
     * Constructor definitions: `function stX(a,b,c){ this.A=a; this.B=c; }`
     * -> "stX" to field names in argument order (index = argument index,
     * "" when that argument is not stored on `this`). Old-panel pages carry
     * these definitions inline, which is what makes field mapping exact
     * instead of positional guessing.
     */
    fun constructorDefinitions(html: String): Map<String, List<String>> {
        val result = LinkedHashMap<String, List<String>>()
        val defRegex = Regex("""function\s+([A-Za-z_$][\w$]*)\s*\(([^)]*)\)\s*[{]""")
        for (match in defRegex.findAll(html)) {
            val name = match.groupValues[1]
            val params = match.groupValues[2].split(',').map { it.trim() }
                .filter { it.isNotEmpty() }
            val body = balancedBody(html, match.range.last, '{', '}') ?: continue
            val fields = MutableList(params.size) { "" }
            var anyThis = false
            Regex("""this\.([A-Za-z_$][\w$]*)\s*=\s*([A-Za-z_$][\w$]*)""")
                .findAll(body).forEach { assign ->
                    val index = params.indexOf(assign.groupValues[2])
                    if (index >= 0) {
                        fields[index] = assign.groupValues[1]
                        anyThis = true
                    }
                }
            if (anyThis) result.putIfAbsent(name, fields)
        }
        return result
    }

    /** Constructor calls with fields mapped via [constructorDefinitions]. */
    fun jsRecords(html: String): List<JsRecord> {
        val definitions = constructorDefinitions(html)
        return jsObjects(html).map { obj ->
            val fieldNames = definitions[obj.constructor].orEmpty()
            val fields = LinkedHashMap<String, String>()
            obj.args.forEachIndexed { index, value ->
                val field = fieldNames.getOrNull(index)
                if (!field.isNullOrEmpty()) fields.putIfAbsent(field, value)
            }
            JsRecord(obj.constructor, obj.args, fields)
        }
    }

    fun normalizeKey(key: String): String =
        key.lowercase().filter { it.isLetterOrDigit() }

    /**
     * Field lookup by normalized name: exact match first, then a field
     * whose normalized name contains the wanted name. Values pass
     * [cleanValue], so raw JS template fragments never surface.
     */
    fun Map<String, String>.pick(vararg names: String): String? {
        for (name in names) {
            val wanted = normalizeKey(name)
            entries.firstOrNull { normalizeKey(it.key) == wanted }
                ?.let { cleanValue(it.value)?.let { v -> return v } }
        }
        for (name in names) {
            val wanted = normalizeKey(name)
            if (wanted.length < 3) continue
            entries.firstOrNull { normalizeKey(it.key).contains(wanted) }
                ?.let { cleanValue(it.value)?.let { v -> return v } }
        }
        return null
    }

    /**
     * A value safe to show a user, or null. Rejects the JS template
     * fragments old panels embed in document.write tables
     * (`'+CurrentWan.Status+'`, `'+ChangeLanguageWanStatus(...)+'`),
     * code punctuation, and empty placeholders.
     */
    fun cleanValue(raw: String?): String? {
        val value = raw?.trim()?.trim('\'', '"')?.trim() ?: return null
        if (value.isEmpty() || value == "--" || value == "-" ||
            value.equals("null", true) || value.equals("undefined", true) ||
            value.equals("NaN", true)
        ) {
            return null
        }
        val codeMarkers = listOf(
            "'+", "+'", "\"+", "+\"", "CurrentWan", "ChangeLanguage",
            "document.", "window.", "function", "getElementById",
            "innerHTML", "this.", "var ", "return ",
        )
        if (codeMarkers.any { value.contains(it) }) return null
        if (value.startsWith("+") || value.endsWith("+")) return null
        if (value.any { it == '<' || it == '>' || it == '{' || it == '}' || it == ';' }) {
            return null
        }
        if (value.contains('(') && value.contains(')')) return null
        return value
    }

    fun isDisplayable(raw: String?): Boolean = cleanValue(raw) != null

    /**
     * Object property data: `CurrentWan.Status = 'Connected';` assignments
     * and `var CurrentWan = {Status: 'Connected', ...}` literals, grouped
     * by object name. This is how waninfo.asp carries WAN state.
     */
    fun propertyAssignments(html: String): Map<String, Map<String, String>> {
        val result = LinkedHashMap<String, LinkedHashMap<String, String>>()
        fun put(obj: String, prop: String, value: String) {
            result.getOrPut(obj) { LinkedHashMap() }.putIfAbsent(prop, value)
        }
        Regex(
            """\b([A-Za-z_$][\w$]*)(?:\[\d+\])?\.([A-Za-z_$][\w$]*)\s*=\s*'([^']*)'""",
        ).findAll(html).forEach { put(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
        Regex(
            """\b([A-Za-z_$][\w$]*)(?:\[\d+\])?\.([A-Za-z_$][\w$]*)\s*=\s*"([^"]*)"""",
        ).findAll(html).forEach { put(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
        Regex(
            """\b([A-Za-z_$][\w$]*)(?:\[\d+\])?\.([A-Za-z_$][\w$]*)\s*=\s*(-?\d+(?:\.\d+)?)\s*;""",
        ).findAll(html).forEach { put(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
        // Object literals: var Name = { Key: 'v', Key2: 3 };
        val literalRegex = Regex("""\b(?:var\s+)?([A-Za-z_$][\w$]*)\s*=\s*[{]""")
        for (match in literalRegex.findAll(html)) {
            val body = balancedBody(html, match.range.last, '{', '}') ?: continue
            if (!body.contains(':')) continue
            for (pair in splitTopLevel(body)) {
                val key = pair.substringBefore(':').trim().trim('\'', '"')
                val rawValue = pair.substringAfter(':', "").trim()
                if (key.isEmpty() || !key.all { it.isLetterOrDigit() || it == '_' || it == '$' }) {
                    continue
                }
                val value = rawValue.trim('\'', '"')
                if (value != rawValue || rawValue.matches(Regex("""-?\d+(\.\d+)?"""))) {
                    put(match.groupValues[1], key, value)
                }
            }
        }
        return result
    }

    /** Splits on top-level commas, respecting quotes and nesting. */
    fun splitTopLevel(raw: String): List<String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var depth = 0
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when {
                quote != null -> {
                    current.append(c)
                    if (c == '\\' && i + 1 < raw.length) {
                        current.append(raw[i + 1]); i++
                    } else if (c == quote) quote = null
                }
                c == '"' || c == '\'' -> { quote = c; current.append(c) }
                c == '(' || c == '{' || c == '[' -> { depth++; current.append(c) }
                c == ')' || c == '}' || c == ']' -> { depth--; current.append(c) }
                c == ',' && depth == 0 -> {
                    parts.add(current.toString()); current.clear()
                }
                else -> current.append(c)
            }
            i++
        }
        if (current.isNotBlank()) parts.add(current.toString())
        return parts.map { it.trim() }.filter { it.isNotEmpty() }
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
        // Script/style first: old panels build tables inside
        // document.write('...<td>'+CurrentWan.Status+'</td>...'), and
        // those template cells are code, not values.
        val visible = html.replace(scriptRegex, " ").replace(styleRegex, " ")
        val cells = Regex("""(?is)<td[^>]*>(.*?)</td>""")
            .findAll(visible)
            .map { stripTags(it.groupValues[1]) }
            .filter { it.isNotEmpty() }
            .toList()
        val result = LinkedHashMap<String, String>()
        var i = 0
        while (i < cells.size - 1) {
            val label = cells[i].trimEnd(':').trim()
            val value = cells[i + 1].trim()
            if (label.length in 2..60 && cleanValue(value) != null &&
                cleanValue(label) != null &&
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

    /**
     * Plain variable assignments: `var cpuUsed = '12';`, `memUsed = 34;`,
     * `var MainDnss = new Array('1.1.1.1','8.8.8.8');` (array values are
     * joined with commas). Old-panel status pages carry CPU/memory/
     * uptime and DNS lists this way (deviceinfo/waninfo vars).
     */
    fun varAssignments(html: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        Regex(
            """\b(?:var\s+)?([A-Za-z_$][\w$]*)\s*=\s*'([^']*)'\s*;""",
        ).findAll(html).forEach { result.putIfAbsent(it.groupValues[1], it.groupValues[2]) }
        Regex(
            """\b(?:var\s+)?([A-Za-z_$][\w$]*)\s*=\s*"([^"]*)"\s*;""",
        ).findAll(html).forEach { result.putIfAbsent(it.groupValues[1], it.groupValues[2]) }
        Regex(
            """\b(?:var\s+)?([A-Za-z_$][\w$]*)\s*=\s*(-?\d+(?:\.\d+)?)\s*;""",
        ).findAll(html).forEach { result.putIfAbsent(it.groupValues[1], it.groupValues[2]) }
        // new Array('a','b') and ['a','b'] forms (v2.2.0: the bracket
        // form previously required a '(' after '[', so MainDnss in
        // bracket form never parsed and DNS stayed empty).
        Regex(
            """\b(?:var\s+)?([A-Za-z_$][\w$]*)\s*=\s*(?:new\s+Array\s*\(([^)]*)\)|\[([^\]]*)\])""",
        ).findAll(html).forEach { match ->
            val values = splitArgs(match.groupValues[2].ifEmpty { match.groupValues[3] })
                .map { it.trim().trim('\'', '"') }
                .filter { it.isNotEmpty() && it != "null" }
            if (values.isNotEmpty()) {
                result.putIfAbsent(match.groupValues[1], values.joinToString(","))
            }
        }
        Regex(
            """\b([A-Za-z_$][\w$]*)\[\d+\]\s*=\s*['"]([^'"]*)['"]""",
        ).findAll(html).forEach { match ->
            val name = match.groupValues[1]
            val value = match.groupValues[2]
            val existing = result[name]
            result[name] = if (existing.isNullOrEmpty()) value
            else "$existing,$value"
        }
        return result
    }

    /**
     * DNS servers from page variables: MainDnss/DnsServerList in any
     * assignment shape (string, Array, bracket list, indexed), plus a
     * direct scan for those names in the raw body as a last resort.
     */
    fun dnsServersFromVars(vars: Map<String, String>, body: String): List<String> {
        val names = listOf(
            "MainDnss", "MainDns", "DNSServers", "DnsServers",
            "DnsServerList", "dnss", "DnsServer", "DNSServer",
            "MainPriDNS", "MainSecDNS",
        )
        val fromVars = names.flatMap { name ->
            vars[name]?.let { findAllIpv4(it) }.orEmpty()
        }
        if (fromVars.isNotEmpty()) return fromVars.distinct()
        return names.flatMap { name ->
            Regex(
                """\b""" + Regex.escape(name) +
                    """\b[^;]{0,200}""",
            ).findAll(body).flatMap { findAllIpv4(it.value) }
        }.distinct()
    }

    fun findAllIpv4(text: String): List<String> =
        ipv4Regex.findAll(text).map { it.value }
            .filter { ip -> ip.split('.').all { it.toIntOrNull() in 0..255 } }
            .distinct().toList()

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

    // ---- menu / frameset discovery ---------------------------------------

    /** Resolves a panel-relative reference against the linking page. */
    fun resolvePath(raw: String, basePath: String): String? {
        val clean = raw.substringBefore('?').substringBefore('#').trim()
        if (clean.isEmpty() || clean.startsWith("javascript:", true) ||
            clean.startsWith("mailto:", true) || clean == "#"
        ) {
            return null
        }
        val normalized = when {
            clean.startsWith("http://") || clean.startsWith("https://") ->
                "/" + clean.substringAfter("://").substringAfter('/', "")
            clean.startsWith("/") -> clean
            clean.startsWith("../") || clean.startsWith("./") -> {
                var dir = basePath.substringBeforeLast('/', "")
                var rest = clean
                while (rest.startsWith("../") || rest.startsWith("./")) {
                    if (rest.startsWith("../")) dir = dir.substringBeforeLast('/', "")
                    rest = rest.substring(3)
                }
                if (dir.isEmpty()) "/$rest" else "$dir/$rest"
            }
            clean.startsWith("html/") -> "/$clean"
            else -> {
                val dir = basePath.substringBeforeLast('/', "")
                if (dir.isEmpty()) "/$clean" else "$dir/$clean"
            }
        }
        return normalized.takeIf { it.length > 5 && it.contains('.') }
    }

    /** Every quoted `.asp` path in the page (menu arrays, onclick, href). */
    fun harvestAspPaths(html: String, basePath: String): List<String> {
        val quoted = Regex(
            """["']([^"'\s]+\.asp[^"']*)["']""", RegexOption.IGNORE_CASE,
        ).findAll(html).map { it.groupValues[1] }
        // Unquoted href/src attributes: <a href=../wlan/wlanbasic.asp>
        val unquoted = Regex(
            """(?is)\b(?:href|src|action)\s*=\s*([^\s>"']+\.asp[^\s>"']*)""",
        ).findAll(html).map { it.groupValues[1] }
        // Bare tokens in menu arrays: [.., html/wlan/wlanbasic.asp, ..]
        val bare = Regex(
            """(?i)([A-Za-z0-9_./-]+\.asp)(?:\\?[^\\s"',\\]]*)?""",
        ).findAll(html).map { it.groupValues[1] }
        return (quoted + unquoted + bare)
            .mapNotNull { resolvePath(it, basePath) }
            .distinct()
            .toList()
    }

    /** Frame/iframe srcs — the old panel's index.asp is a frameset. */
    fun frameSources(html: String, basePath: String): List<String> =
        Regex(
            """(?is)<(?:frame|iframe)[^>]*\bsrc\s*=\s*(?:["']([^"']+)["']|([^\s>]+))""",
        ).findAll(html)
            .mapNotNull {
                resolvePath(
                    it.groupValues[1].ifEmpty { it.groupValues[2] }, basePath,
                )
            }
            .distinct()
            .toList()

    /** External script srcs (menu/WAN data may live in a .js file). */
    fun scriptSources(html: String, basePath: String): List<String> =
        Regex(
            """(?is)<script[^>]*\bsrc\s*=\s*(?:["']([^"']+)["']|([^\s>]+))""",
        ).findAll(html)
            .mapNotNull {
                resolvePath(
                    it.groupValues[1].ifEmpty { it.groupValues[2] }, basePath,
                )
            }
            .distinct()
            .toList()

    // ---- redacted diagnostics shapes --------------------------------------

    private val safeEnums = setOf(
        "connected", "disconnected", "connecting", "online", "offline",
        "internet", "tr069", "iptv", "voice", "management", "wlan",
        "wifi", "lan", "ethernet", "dhcp", "static", "pppoe", "ipoe",
        "yes", "no", "true", "false", "enable", "disable", "enabled",
        "disabled", "ipv4", "ipv6", "up", "down", "ok", "normal",
        "registered", "unregistered", "english", "chinese",
    )

    /**
     * Shape of one argument for diagnostics: type/length only, values
     * redacted except a small safe-enum list. Never leaks serials, MACs,
     * IPs, SSIDs, host names or credentials.
     */
    fun argShape(value: String): String {
        val v = value.trim()
        return when {
            v.isEmpty() -> "empty"
            v.equals("null", true) -> "null"
            findMac(v) != null && v.length <= 20 -> "mac"
            findIpv4(v) == v -> "ipv4"
            v.matches(Regex("""-?\d+""")) -> "int(${v.length})"
            v.matches(Regex("""-?\d+\.\d+""")) -> "num(${v.length})"
            v.lowercase() in safeEnums -> "enum:$v"
            v.matches(Regex("""(?i)ssid\d*""")) -> "enum:$v"
            v.contains("INTERNET", true) || v.contains("TR069", true) ->
                "wanname(${v.length})"
            else -> "str(${v.length})"
        }
    }

    /**
     * Decisive redacted shape of a feature page: constructor definitions
     * (field names in argument order), first call's argument shapes per
     * constructor, and object-property assignment shapes.
     */
    fun pageShapeLines(html: String, maxLines: Int = 20): List<String> {
        val lines = mutableListOf<String>()
        val scripts = scriptSources(html, "/index.asp")
        if (scripts.isNotEmpty()) {
            lines += "scripts " + scripts.take(10).joinToString(",")
        }
        val varNames = Regex("""\bvar\s+([A-Za-z_$][\w$]*)\s*=""")
            .findAll(html).map { it.groupValues[1] }.distinct().take(24)
            .toList()
        if (varNames.isNotEmpty()) {
            lines += "vars " + varNames.joinToString(",")
        }
        val definitions = constructorDefinitions(html)
        for ((name, fields) in definitions.entries.take(6)) {
            lines += "def $name(${fields.joinToString(",") { it.ifEmpty { "_" } }})"
        }
        val seen = mutableSetOf<String>()
        for (obj in jsObjects(html)) {
            if (!seen.add(obj.constructor)) continue
            lines += "call ${obj.constructor}(" +
                obj.args.joinToString(",") { argShape(it) } + ")"
            if (lines.size >= maxLines) break
        }
        if (lines.size < maxLines) {
            for ((obj, props) in propertyAssignments(html).entries.take(4)) {
                if (props.isEmpty()) continue
                lines += "props $obj{" + props.entries.take(16).joinToString(",") {
                    "${it.key}:${argShape(it.value)}"
                } + "}"
                if (lines.size >= maxLines) break
            }
        }
        return lines.take(maxLines)
    }
}

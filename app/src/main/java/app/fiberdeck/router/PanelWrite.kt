package app.fiberdeck.router

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Generic HG-panel write engine primitives (Batch 2).
 *
 * The panel is a thin layer over a TR-098 tree: form pages embed a hidden
 * `onttoken`, JS constructor rows whose first argument is the instance
 * tree path ("Domain"), and `add.cgi` / `set.cgi` / `del.cgi` action
 * strings in the page JS. Writes POST `x.<Field>=<value>` plus
 * `x.X_HW_Token=<token>` and do NOT signal success — the response is just
 * the form page again. Every write in FiberDeck is therefore confirmed by
 * reading the page back; see [WriteResult].
 *
 * Everything in this file is pure (no Android, no network) so the parsers
 * and request builders are unit-tested directly. See PROTOCOL.md §4 for
 * sources and confidence levels: the write mechanism is HIGH confidence,
 * exact page paths / field names for MAC & IP filters are LOW, which is
 * why field names are harvested from each page's own JS (constructor
 * signatures, `addParameter('x.Field', …)` hints, select options) and a
 * feature reports [WriteResult.Unavailable] instead of guessing a write
 * when its fields cannot be identified.
 */

/** Outcome of one panel write, always backed by a read-back attempt. */
sealed interface WriteResult {
    /** Read-back evidence shows the change is in place. */
    data class Confirmed(val detail: String) : WriteResult

    /**
     * The write was sent but read-back could not prove it landed (page
     * unreadable afterwards, session expired, enable state not readable).
     * Never presented to the user as success.
     */
    data class SentButUnconfirmed(val detail: String) : WriteResult

    /** The feature/fields could not be identified on this firmware; nothing was sent. */
    data class Unavailable(val reason: String) : WriteResult

    /** The write was attempted and read-back (or the panel) shows it did not apply. */
    data class Failed(val reason: String) : WriteResult

    val message: String
        get() = when (this) {
            is Confirmed -> detail
            is SentButUnconfirmed -> detail
            is Unavailable -> reason
            is Failed -> reason
        }
}

enum class CgiKind { ADD, SET, DEL }

/** One `add.cgi?x=…&y=…&RequestFile=…` action string found in page JS. */
data class CgiAction(
    val kind: CgiKind,
    /** Raw action text as found (may be truncated where JS concatenates). */
    val raw: String,
    val xPath: String?,
    val yPath: String?,
    val requestFile: String?,
)

/** One constructor row from a form page, fields named by its signature. */
data class PanelRow(
    val constructor: String,
    /** First argument when it looks like a TR-098 tree instance path. */
    val domain: String?,
    val args: List<String>,
    /** Signature field name -> value, when a `function Name(a,b,…)` exists. */
    val fields: Map<String, String>,
) {
    fun field(vararg nameParts: String): String? {
        for (part in nameParts) {
            fields.entries.firstOrNull {
                it.key.contains(part, ignoreCase = true)
            }?.let { return it.value }
        }
        return null
    }

    /** Field whose name contains [part] and whose value looks like a MAC. */
    fun macField(): Pair<String, String>? =
        fields.entries.firstOrNull {
            it.key.contains("mac", ignoreCase = true) && Parsers.findMac(it.value) != null
        }?.let { it.key to Parsers.findMac(it.value)!! }
            ?: args.firstNotNullOfOrNull { Parsers.findMac(it) }?.let { "" to it }
}

/** A fetched form page, pre-parsed for the write engine. */
data class PanelPage(
    val path: String,
    val html: String,
    val token: String?,
    val signatures: Map<String, List<String>>,
    val rows: List<PanelRow>,
    val actions: List<CgiAction>,
    /** `x.Field` / `y.Field` name -> JS right-hand side, from page JS. */
    val writeFieldHints: Map<String, String>,
    /** Select option label (lowercase) -> option value. */
    val selectOptions: Map<String, String>,
    val labelValues: Map<String, String>,
) {
    fun action(kind: CgiKind, xPathContains: String? = null): CgiAction? =
        actions.firstOrNull {
            it.kind == kind &&
                (xPathContains == null ||
                    it.xPath?.contains(xPathContains, ignoreCase = true) == true)
        }

    /** Visible text of the page (scripts stripped), for identification. */
    val text: String by lazy { Parsers.stripTags(html) }
}

object PanelWrite {

    // ---- token -----------------------------------------------------------

    /**
     * Scrapes the hidden write token (`onttoken` / `hwonttoken`) from a
     * form page. Handles attribute order both ways and the JS-variable
     * form some firmware uses. Returns null when absent — callers must
     * then try the GetRandToken endpoints or report unavailable; a write
     * is never sent tokenless.
     */
    fun parseOntToken(html: String): String? {
        val inputTags = Regex("""(?is)<input\b[^>]*>""").findAll(html)
        for (tag in inputTags) {
            val text = tag.value
            val idOrName = Regex("""(?i)\b(?:id|name)\s*=\s*["']([^"']+)["']""")
                .findAll(text).map { it.groupValues[1] }.toList()
            if (idOrName.any { it.equals("onttoken", true) || it.equals("hwonttoken", true) }) {
                Regex("""(?i)\bvalue\s*=\s*["']([^"']*)["']""").find(text)
                    ?.groupValues?.get(1)?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        Regex("""(?i)\b(?:onttoken|hwonttoken)\s*=\s*["']([A-Za-z0-9+/=_-]{4,})["']""")
            .find(html)?.groupValues?.get(1)?.let { return it }
        return null
    }

    /** Token endpoints tried when a form page carries no hidden token. */
    val tokenEndpointCandidates = listOf(
        "/html/ssmp/common/GetRandToken.asp",
        "/asp/GetRandToken.asp",
        "/GetRandToken.asp",
    )

    /** A GetRandToken response is a bare token; HTML means it is not one. */
    fun parseBareToken(body: String): String? {
        val cleaned = body.trimStart('\uFEFF', ' ', '\t', '\r', '\n').trim()
        if (cleaned.isEmpty() || cleaned.contains('<') || cleaned.contains(' ')) return null
        if (cleaned.length > 256) return null
        return cleaned
    }

    // ---- page structure --------------------------------------------------

    /** `function Name(field1, field2, …)` declarations naming row fields. */
    fun parseSignatures(html: String): Map<String, List<String>> {
        val result = LinkedHashMap<String, List<String>>()
        Regex("""function\s+([A-Za-z_$][\w$]*)\s*\(([^)]*)\)""")
            .findAll(html)
            .forEach { match ->
                val name = match.groupValues[1]
                val params = match.groupValues[2].split(',')
                    .map { it.trim() }
                    .filter { it.matches(Regex("""[A-Za-z_$][\w$]*""")) }
                if (params.isNotEmpty()) result.putIfAbsent(name, params)
            }
        return result
    }

    fun looksLikeTreePath(value: String): Boolean =
        value.contains("InternetGatewayDevice", ignoreCase = true) ||
            Regex("""^[\w-]+(\.[\w-]+)+$""").matches(value.trim()) &&
            value.any { it.isDigit() }

    fun parseRows(html: String, signatures: Map<String, List<String>>): List<PanelRow> =
        Parsers.jsObjects(html).map { obj ->
            val signature = signatures.entries
                .firstOrNull { it.key.equals(obj.constructor, ignoreCase = true) }?.value
            val fields = if (signature != null) {
                signature.mapIndexedNotNull { i, name ->
                    obj.args.getOrNull(i)?.let { name to it }
                }.toMap()
            } else {
                emptyMap()
            }
            PanelRow(
                constructor = obj.constructor,
                domain = obj.args.firstOrNull()?.takeIf { looksLikeTreePath(it) },
                args = obj.args,
                fields = fields,
            )
        }

    /** All `add/set/del.cgi?…` action strings in the page JS. */
    fun parseCgiActions(html: String): List<CgiAction> {
        val decoded = html.replace("&amp;", "&")
        return Regex("""(?i)\b(add|set|del)\.cgi\?([^"'\s<>\\]+)""")
            .findAll(decoded)
            .map { match ->
                val kind = when (match.groupValues[1].lowercase()) {
                    "add" -> CgiKind.ADD
                    "del" -> CgiKind.DEL
                    else -> CgiKind.SET
                }
                val query = match.groupValues[2]
                val params = query.split('&').mapNotNull { pair ->
                    val eq = pair.indexOf('=')
                    if (eq <= 0) null else pair.substring(0, eq) to
                        runCatching {
                            URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                        }.getOrDefault(pair.substring(eq + 1))
                }.toMap()
                CgiAction(
                    kind = kind,
                    raw = "${match.groupValues[1].lowercase()}.cgi?$query",
                    // JS concatenation can truncate the path mid-value
                    // ("…DHCPStaticAddress." + index); keep only values
                    // that still look like complete tree paths.
                    xPath = params["x"]?.takeIf { looksLikeTreePath(it) },
                    yPath = params["y"]?.takeIf { looksLikeTreePath(it) },
                    requestFile = params["RequestFile"]?.takeIf { it.endsWith(".asp", true) },
                )
            }
            .distinctBy { it.raw }
            .toList()
    }

    /**
     * Field-name hints from page JS write code:
     * `Form.addParameter('x.SourceMACAddress', getValue('MacAddr'))`,
     * `x.Enable = 1`, `y.KeyPassphrase = …`. The right-hand side tells us
     * what the field means (mac / ssid / ip / protocol / enable / mode…)
     * without guessing field names.
     */
    fun parseWriteFieldHints(html: String): Map<String, String> {
        val hints = LinkedHashMap<String, String>()
        Regex("""['"]([xy])\.([A-Za-z_][\w]*)['"]\s*,\s*([^);]{1,120})""")
            .findAll(html)
            .forEach { match ->
                hints.putIfAbsent(
                    "${match.groupValues[1]}.${match.groupValues[2]}",
                    match.groupValues[3].trim(),
                )
            }
        Regex("""\b([xy])\.([A-Za-z_][\w]*)\s*=\s*([^;\n]{1,120})""")
            .findAll(html)
            .forEach { match ->
                // Skip comparisons (==) and the token field itself.
                if (match.groupValues[3].startsWith("=")) return@forEach
                if (match.groupValues[2].equals("X_HW_Token", true)) return@forEach
                hints.putIfAbsent(
                    "${match.groupValues[1]}.${match.groupValues[2]}",
                    match.groupValues[3].trim(),
                )
            }
        return hints
    }

    /** `<option value="1">Blacklist</option>` label -> value, page-wide. */
    fun parseSelectOptions(html: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        Regex("""(?is)<option\b[^>]*\bvalue\s*=\s*["']([^"']*)["'][^>]*>([^<]+)</option>""")
            .findAll(html)
            .forEach { match ->
                val label = Parsers.stripTags(match.groupValues[2]).lowercase()
                if (label.isNotEmpty()) result.putIfAbsent(label, match.groupValues[1])
            }
        return result
    }

    fun parsePage(path: String, html: String): PanelPage {
        val signatures = parseSignatures(html)
        return PanelPage(
            path = path,
            html = html,
            token = parseOntToken(html),
            signatures = signatures,
            rows = parseRows(html, signatures),
            actions = parseCgiActions(html),
            writeFieldHints = parseWriteFieldHints(html),
            selectOptions = parseSelectOptions(html),
            labelValues = Parsers.labelValues(html),
        )
    }

    // ---- field identification --------------------------------------------

    /**
     * Finds the write field (bare name, without `x.`) whose meaning matches
     * [meaningParts], looking at signature field names first, then at the
     * JS right-hand sides in [PanelPage.writeFieldHints]. Returns null
     * when nothing identifies the field — callers must not guess.
     */
    fun identifyField(
        page: PanelPage,
        signatureFields: Collection<String>,
        vararg meaningParts: String,
    ): String? {
        // Meaning parts are in priority order (e.g. LanStart before the
        // generic StartIp, so WanStartIp never wins over LanStartIp).
        for (part in meaningParts) {
            signatureFields.firstOrNull { name ->
                name.contains(part, ignoreCase = true)
            }?.let { return it }
        }
        // Hint keys are x.Field / y.Field; match on field name or RHS.
        for (part in meaningParts) {
            for ((key, _) in page.writeFieldHints) {
                val field = key.substringAfter('.')
                if (field.contains(part, ignoreCase = true)) return field
            }
        }
        for (part in meaningParts) {
            for ((key, rhs) in page.writeFieldHints) {
                if (rhs.contains(part, ignoreCase = true)) {
                    return key.substringAfter('.')
                }
            }
        }
        return null
    }

    // ---- request building --------------------------------------------------

    data class WriteRequest(val path: String, val body: String)

    fun formEncode(fields: List<Pair<String, String>>): String =
        fields.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }

    /** Directory of a panel page path: `/html/security/ipincoming.asp` -> `/html/security`. */
    fun pageDirectory(pagePath: String): String =
        pagePath.substringBeforeLast('/', "").ifEmpty { "" }

    /**
     * Builds one panel write: `POST <dir>/<kind>.cgi?x=<tree>&RequestFile=<page>`
     * with `x.<Field>` body fields plus the token. [actionPathOverride]
     * carries a verified absolute endpoint (e.g. the DHCP reservation
     * `/add.cgi`) instead of the page-relative one.
     */
    fun buildWriteRequest(
        pagePath: String,
        kind: CgiKind,
        xPath: String,
        fields: List<Pair<String, String>>,
        token: String,
        yPath: String? = null,
        yFields: List<Pair<String, String>> = emptyList(),
        actionPathOverride: String? = null,
        includeRequestFile: Boolean = true,
        /** Token body field from the page recipe (default X_HW_Token). */
        tokenField: String = "X_HW_Token",
        /**
         * Verbatim action (path+query) resolved from the page's own
         * submit recipe; overrides base/query construction entirely.
         */
        rawAction: String? = null,
    ): WriteRequest {
        val bodyFields = fields.map { (k, v) -> "x.$k" to v } +
            yFields.map { (k, v) -> "y.$k" to v } +
            ("x.$tokenField" to token)
        if (rawAction != null) {
            val path = when {
                rawAction.startsWith("/") -> rawAction
                rawAction.startsWith("http", true) ->
                    rawAction.substringAfter("://").substringAfter('/', "/")
                        .let { if (it.startsWith("/")) it else "/$it" }
                else -> "${pageDirectory(pagePath)}/$rawAction"
            }
            return WriteRequest(path = path, body = formEncode(bodyFields))
        }
        val cgi = when (kind) {
            CgiKind.ADD -> "add.cgi"
            CgiKind.SET -> "set.cgi"
            CgiKind.DEL -> "del.cgi"
        }
        val base = actionPathOverride ?: "${pageDirectory(pagePath)}/$cgi"
        val query = StringBuilder()
        query.append("?x=").append(URLEncoder.encode(xPath, "UTF-8"))
        if (yPath != null) query.append("&y=").append(URLEncoder.encode(yPath, "UTF-8"))
        if (includeRequestFile) {
            query.append("&RequestFile=")
                .append(URLEncoder.encode(pagePath.removePrefix("/"), "UTF-8"))
        }
        return WriteRequest(path = base + query, body = formEncode(bodyFields))
    }

    /** Parent collection of an instance path: `….DHCPStaticAddress.2` -> `….DHCPStaticAddress`. */
    fun parentPath(domain: String): String? {
        val trimmed = domain.trim().trimEnd('.')
        val last = trimmed.substringAfterLast('.', "")
        if (!last.all { it.isDigit() } || last.isEmpty()) return null
        return trimmed.substringBeforeLast('.').takeIf { it.isNotEmpty() }
    }

    // ---- MAC / IPv4 helpers ------------------------------------------------

    /** Canonical `AA:BB:CC:DD:EE:FF`, or null when not a MAC. */
    fun normalizeMac(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val hex = raw.trim().replace("-", "").replace(":", "").replace(".", "")
        if (hex.length != 12 || hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) {
            return null
        }
        return hex.uppercase().chunked(2).joinToString(":")
    }

    fun macEquals(a: String?, b: String?): Boolean {
        val na = normalizeMac(a) ?: return false
        val nb = normalizeMac(b) ?: return false
        return na == nb
    }

    /** Dotted IPv4 -> 32-bit value, or null. */
    fun ipv4ToLong(ip: String?): Long? {
        val parts = ip?.trim()?.split('.') ?: return null
        if (parts.size != 4) return null
        var value = 0L
        for (part in parts) {
            if (part.isEmpty() || part.any { !it.isDigit() }) return null
            val octet = part.toIntOrNull() ?: return null
            if (octet !in 0..255) return null
            value = (value shl 8) or octet.toLong()
        }
        return value
    }

    fun isValidIpv4(ip: String?): Boolean = ipv4ToLong(ip) != null

    /**
     * Validates a fixed-IP choice. Returns a user-facing problem string,
     * or null when [ip] is usable: valid IPv4, inside the LAN subnet
     * ([gateway] + [subnetMask], /24 assumed by callers when the panel
     * does not expose the mask), not the gateway, not network/broadcast.
     */
    fun validateFixedIp(ip: String, gateway: String, subnetMask: String): String? {
        val ipValue = ipv4ToLong(ip) ?: return "Enter a valid IPv4 address, like 192.168.100.50."
        val gatewayValue = ipv4ToLong(gateway)
            ?: return "The router address is not a valid IPv4 address."
        val maskValue = ipv4ToLong(subnetMask)
            ?: return "The LAN subnet mask could not be read."
        if (ipValue == gatewayValue) {
            return "That is the router's own address ($gateway). Pick a different address."
        }
        if ((ipValue and maskValue) != (gatewayValue and maskValue)) {
            return "$ip is outside the home network ($gateway / $subnetMask). " +
                "Fixed IPs must be inside the LAN subnet."
        }
        val hostBits = ipValue and maskValue.inv() and 0xFFFFFFFFL
        val allHostBits = maskValue.inv() and 0xFFFFFFFFL
        if (hostBits == 0L) return "$ip is the network address and cannot be assigned to a device."
        if (hostBits == allHostBits) return "$ip is the broadcast address and cannot be assigned to a device."
        return null
    }
}

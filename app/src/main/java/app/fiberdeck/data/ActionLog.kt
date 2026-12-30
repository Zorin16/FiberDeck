package app.fiberdeck.data

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persistent redacted action log (v1.7.0): every feature action
 * records timestamp, feature, ok/fail, stage/reason so the user can
 * send one report instead of copy-pasting diagnostics after each
 * failure. Redaction happens at record time — no password, cookie,
 * token, MAC, IP, SSID or serial values ever reach storage or the
 * shared report. The app has no server: sharing is the Android
 * share sheet only.
 */

enum class LogFeature(val label: String) {
    LOGIN("Login"),
    DASHBOARD("Dashboard"),
    DEVICE_BLOCK("Device block/unblock"),
    WIFI("Wi-Fi"),
    TRAFFIC("Traffic / bandwidth"),
    REBOOT("Reboot"),
    OTA("App update (OTA)"),
    SPEED_PING("Speed / ping"),
}

data class ActionLogEntry(
    val atMillis: Long,
    val feature: LogFeature,
    /** True ok, false failed, null informational/unconfirmed. */
    val ok: Boolean?,
    val stage: String,
    val detail: String,
) {
    fun line(): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            .format(Date(atMillis))
        val verdict = when (ok) {
            true -> "OK"
            false -> "FAIL"
            null -> "INFO"
        }
        return "$time [${feature.label}] $verdict $stage — $detail"
    }
}

enum class FeatureHealth { WORKING, FAILING, NOT_TESTED }

data class FeatureHealthRow(
    val feature: LogFeature,
    val health: FeatureHealth,
    val last: ActionLogEntry?,
)


/**
 * Value-presence verdicts (v1.9.0): a feature logs OK/WORKING only
 * when its key values were actually present, not merely because a
 * page loaded. Details carry booleans/counts only — never values
 * (no IP/SSID/MAC/password). Missing key fields are named so the
 * uploaded log says exactly what did not parse.
 */
data class DashboardPresence(
    val wanIp: Boolean,
    val gateway: Boolean,
    val dns: Boolean,
    val opticalRx: Boolean,
    val model: Boolean,
    val devicesOnline: Int?,
    /** Null = internet state unknown (not read), not "down". */
    val internetUp: Boolean?,
) {
    val missing: List<String> = buildList {
        if (internetUp == null) add("internetUp")
        if (!wanIp && !opticalRx) add("wanIp|opticalRx")
        if (devicesOnline == null) add("devicesOnline")
    }
    val working: Boolean get() = missing.isEmpty()
    fun detail(): String =
        "wanIp=$wanIp gateway=$gateway dns=$dns opticalRx=$opticalRx " +
            "model=$model devicesOnline=${devicesOnline ?: "unknown"} " +
            "internetUp=${internetUp ?: "unknown"}" +
            if (missing.isEmpty()) "" else " missing=${missing.joinToString(",")}"
}

data class WifiPresence(
    val ssidPresent: Boolean,
    val channelPresent: Boolean,
    val securityPresent: Boolean,
    val enabledKnown: Boolean,
    val ssidCount: Int,
) {
    val missing: List<String> = buildList {
        if (!ssidPresent) add("ssidPresent")
        if (!channelPresent) add("channelPresent")
    }
    val working: Boolean get() = missing.isEmpty()
    fun detail(): String =
        "ssidPresent=$ssidPresent channelPresent=$channelPresent " +
            "securityPresent=$securityPresent enabledKnown=$enabledKnown " +
            "ssidCount=$ssidCount" +
            if (missing.isEmpty()) "" else " missing=${missing.joinToString(",")}"
}

data class TrafficPresence(
    val counterChosen: Boolean,
    val byteCounters: Boolean,
    val packetCounters: Boolean,
) {
    val missing: List<String> =
        if (counterChosen) emptyList() else listOf("counterSource")
    val working: Boolean get() = counterChosen
    fun detail(): String =
        "counterChosen=$counterChosen byteCounters=$byteCounters " +
            "packetCounters=$packetCounters" +
            if (missing.isEmpty()) "" else " missing=${missing.joinToString(",")}"
}

object ActionLogLogic {
    const val MAX_ENTRIES = 300
    const val MAX_CHARS = 128_000

    /** Newest kept; capped by count and total stored size. */
    fun cap(entries: List<ActionLogEntry>): List<ActionLogEntry> {
        var result = entries.takeLast(MAX_ENTRIES)
        while (result.isNotEmpty() &&
            result.sumOf { encode(it).length + 1 } > MAX_CHARS
        ) {
            result = result.drop(1)
        }
        return result
    }

    fun health(entries: List<ActionLogEntry>): List<FeatureHealthRow> =
        LogFeature.entries.map { feature ->
            val last = entries.lastOrNull { it.feature == feature }
            val lastDecisive = entries.lastOrNull {
                it.feature == feature && it.ok != null
            }
            FeatureHealthRow(
                feature = feature,
                health = when (lastDecisive?.ok) {
                    true -> FeatureHealth.WORKING
                    false -> FeatureHealth.FAILING
                    null -> FeatureHealth.NOT_TESTED
                },
                last = last,
            )
        }

    // ---- redaction ---------------------------------------------------------

    private val macPattern =
        Regex("""(?i)\b[0-9a-f]{2}([:-][0-9a-f]{2}){5}\b""")
    private val ipv4Pattern =
        Regex("""\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b""")
    private val secretAssignPattern = Regex(
        """(?i)\b(password|passwd|pwd|cookie|token|onttoken|tid|ssid|serial|psk|key)\b(\s*[:=]\s*)(\S+)""",
    )
    private val longSecretPattern =
        Regex("""\b[A-Za-z0-9+/=_-]{32,}\b""")

    /**
     * Strips anything that must never leave the phone. Applied to
     * every detail string before storage and again to the whole
     * report before sharing (defence in depth).
     */
    fun redact(text: String): String {
        var out = text
        out = secretAssignPattern.replace(out) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}<redacted>"
        }
        out = macPattern.replace(out, "<mac>")
        out = ipv4Pattern.replace(out, "<ip>")
        out = longSecretPattern.replace(out, "<redacted>")
        return out
    }

    // ---- storage encoding (pure, testable) -----------------------------------

    fun encode(entry: ActionLogEntry): String = listOf(
        entry.atMillis.toString(),
        entry.feature.name,
        when (entry.ok) {
            true -> "1"
            false -> "0"
            null -> "-"
        },
        escape(entry.stage),
        escape(entry.detail),
    ).joinToString("\t")

    fun decode(line: String): ActionLogEntry? {
        val parts = line.split('\t')
        if (parts.size != 5) return null
        return ActionLogEntry(
            atMillis = parts[0].toLongOrNull() ?: return null,
            feature = runCatching { LogFeature.valueOf(parts[1]) }
                .getOrNull() ?: return null,
            ok = when (parts[2]) {
                "1" -> true
                "0" -> false
                else -> null
            },
            stage = unescape(parts[3]),
            detail = unescape(parts[4]),
        )
    }

    private fun escape(text: String): String = text
        .replace("\\", "\\\\")
        .replace("\t", "\\t")
        .replace("\n", "\\n")
        .replace("\r", "\\r")

    private fun unescape(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            if (text[i] == '\\' && i + 1 < text.length) {
                when (text[i + 1]) {
                    't' -> out.append('\t')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    '\\' -> out.append('\\')
                    else -> out.append(text[i + 1])
                }
                i += 2
            } else {
                out.append(text[i])
                i++
            }
        }
        return out.toString()
    }

    /** Full shareable report: health + diagnostics + action log. */
    fun report(
        appVersion: String,
        diagnostics: String?,
        entries: List<ActionLogEntry>,
    ): String = buildString {
        appendLine("FiberDeck report (redacted — no password/cookie/token/MAC/IP/SSID/serial)")
        appendLine("app version: $appVersion")
        appendLine(
            "generated: " + SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", Locale.US,
            ).format(Date()),
        )
        appendLine("--- feature health ---")
        for (row in health(entries)) {
            val last = row.last?.let {
                "last ${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(it.atMillis))} ${it.stage}"
            } ?: "never run"
            appendLine("${row.feature.label}: ${row.health.name} ($last)")
        }
        appendLine("--- diagnostics ---")
        appendLine(diagnostics?.takeIf { it.isNotBlank() } ?: "none yet (connect first)")
        appendLine("--- action log (newest last) ---")
        if (entries.isEmpty()) {
            appendLine("empty")
        } else {
            entries.forEach { appendLine(it.line()) }
        }
    }.let { redact(it) }
}

/** SharedPreferences-backed store; entries survive app restarts. */
class ActionLogStore(context: Context) {
    private val prefs =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun entries(): List<ActionLogEntry> =
        prefs.getString(KEY_ENTRIES, null)
            ?.lineSequence()
            ?.mapNotNull { ActionLogLogic.decode(it) }
            ?.toList()
            .orEmpty()

    fun record(
        feature: LogFeature,
        ok: Boolean?,
        stage: String,
        detail: String,
    ): List<ActionLogEntry> {
        val entry = ActionLogEntry(
            atMillis = System.currentTimeMillis(),
            feature = feature,
            ok = ok,
            stage = ActionLogLogic.redact(stage).take(120),
            detail = ActionLogLogic.redact(detail).take(500),
        )
        val capped = ActionLogLogic.cap(entries() + entry)
        prefs.edit()
            .putString(
                KEY_ENTRIES,
                capped.joinToString("\n") { ActionLogLogic.encode(it) },
            )
            .apply()
        return capped
    }

    fun clear() {
        prefs.edit().remove(KEY_ENTRIES).apply()
    }

    companion object {
        private const val PREFS = "fiberdeck_action_log"
        private const val KEY_ENTRIES = "entries"
    }
}

package app.fiberdeck.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Last-known router snapshot for the home-screen widget (Batch 4).
 *
 * The widget NEVER logs in to the router: the panel allows one admin
 * session, so a widget refresh would kick the app (or the browser)
 * out. Instead the app saves this snapshot whenever it refreshes, and
 * the widget renders it with an honest "updated …" timestamp.
 */
data class WidgetSnapshot(
    val internetConnected: Boolean?,
    val devicesOnline: Int?,
    val rxPowerDbm: Double?,
    val host: String?,
    val updatedAtMillis: Long,
) {
    fun isStale(nowMillis: Long): Boolean =
        nowMillis - updatedAtMillis > STALE_AFTER_MILLIS

    companion object {
        const val STALE_AFTER_MILLIS: Long = 60 * 60 * 1000L
    }
}

object WidgetSnapshotLogic {

    /** Compact key=value codec; pure and unit-tested. */
    fun encode(snapshot: WidgetSnapshot): String = listOf(
        "internet" to when (snapshot.internetConnected) {
            true -> "1"
            false -> "0"
            null -> ""
        },
        "devices" to (snapshot.devicesOnline?.toString() ?: ""),
        "rx" to (snapshot.rxPowerDbm?.toString() ?: ""),
        "host" to (snapshot.host ?: ""),
        "at" to snapshot.updatedAtMillis.toString(),
    ).joinToString(";") { (key, value) ->
        "$key=${value.replace(";", " ").replace("=", " ")}"
    }

    fun decode(raw: String?): WidgetSnapshot? {
        if (raw.isNullOrBlank()) return null
        val map = raw.split(";").mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq <= 0) null else part.substring(0, eq) to part.substring(eq + 1)
        }.toMap()
        val at = map["at"]?.toLongOrNull() ?: return null
        return WidgetSnapshot(
            internetConnected = when (map["internet"]) {
                "1" -> true
                "0" -> false
                else -> null
            },
            devicesOnline = map["devices"]?.toIntOrNull(),
            rxPowerDbm = map["rx"]?.toDoubleOrNull(),
            host = map["host"]?.takeIf { it.isNotBlank() },
            updatedAtMillis = at,
        )
    }

    /** "Updated 14:32" / "Updated 14:32 · stale" style label. */
    fun updatedLabel(snapshot: WidgetSnapshot?, nowMillis: Long): String {
        if (snapshot == null) return "Open FiberDeck to load router status"
        val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
            .format(java.util.Date(snapshot.updatedAtMillis))
        val dayMillis = 24 * 60 * 60 * 1000L
        val prefix = if (nowMillis - snapshot.updatedAtMillis > dayMillis) {
            val date = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.US)
                .format(java.util.Date(snapshot.updatedAtMillis))
            "Updated $date"
        } else {
            "Updated $time"
        }
        return if (snapshot.isStale(nowMillis)) "$prefix · may be stale" else prefix
    }
}

class WidgetSnapshotStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun save(snapshot: WidgetSnapshot) {
        prefs.edit()
            .putString(KEY_SNAPSHOT, WidgetSnapshotLogic.encode(snapshot))
            .apply()
    }

    fun load(): WidgetSnapshot? =
        WidgetSnapshotLogic.decode(prefs.getString(KEY_SNAPSHOT, null))

    companion object {
        private const val PREFS = "fiberdeck_widget"
        private const val KEY_SNAPSHOT = "snapshot"
    }
}

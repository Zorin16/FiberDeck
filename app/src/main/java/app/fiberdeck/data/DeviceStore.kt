package app.fiberdeck.data

import android.content.Context
import android.content.SharedPreferences
import app.fiberdeck.router.ConnectedDevice

/**
 * Local persistence for device enrichment, app-recorded history, and the
 * opt-in new-device alert settings. Everything stays on the phone;
 * backups are disabled in the manifest.
 */
class DeviceStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun profiles(): Map<String, DeviceProfile> =
        DeviceHistoryLogic.decodeProfiles(prefs.getString(KEY_PROFILES, null))

    fun saveProfile(profile: DeviceProfile) {
        val updated = profiles().toMutableMap()
        if (profile.customName.isNullOrBlank() && profile.icon == DeviceIcon.OTHER) {
            updated.remove(profile.macAddress)
        } else {
            updated[profile.macAddress] = profile
        }
        prefs.edit()
            .putString(KEY_PROFILES, DeviceHistoryLogic.encodeProfiles(updated))
            .apply()
    }

    fun history(): Map<String, DeviceHistoryEntry> =
        DeviceHistoryLogic.decodeHistory(prefs.getString(KEY_HISTORY, null))

    fun events(): List<HistoryEvent> =
        DeviceHistoryLogic.decodeEvents(prefs.getString(KEY_EVENTS, null))

    /** True until the first device snapshot has ever been recorded. */
    fun isHistoryBaselinePending(): Boolean =
        !prefs.getBoolean(KEY_HISTORY_STARTED, false)

    /**
     * Records one snapshot and persists it. Returns MACs that are new
     * (never seen before), excluding the baseline record.
     */
    fun recordSnapshot(devices: List<ConnectedDevice>): RecordResult {
        val result = DeviceHistoryLogic.recordSnapshot(
            history = history(),
            previousEvents = events(),
            devices = devices,
            nowMillis = System.currentTimeMillis(),
            isBaseline = isHistoryBaselinePending(),
        )
        prefs.edit()
            .putString(KEY_HISTORY, DeviceHistoryLogic.encodeHistory(result.history))
            .putString(KEY_EVENTS, DeviceHistoryLogic.encodeEvents(result.events))
            .putBoolean(KEY_HISTORY_STARTED, true)
            .apply()
        return result
    }

    // ---- new-device alerts (opt-in, default off) ---------------------------

    var alertsEnabled: Boolean
        get() = prefs.getBoolean(KEY_ALERTS_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_ALERTS_ENABLED, value).apply()

    /** Background check interval in minutes; JobScheduler floor is 15. */
    var alertIntervalMinutes: Int
        get() = prefs.getInt(KEY_ALERT_INTERVAL, 30).coerceAtLeast(15)
        set(value) = prefs.edit()
            .putInt(KEY_ALERT_INTERVAL, value.coerceAtLeast(15)).apply()

    companion object {
        private const val PREFS = "fiberdeck_devices"
        private const val KEY_PROFILES = "profiles"
        private const val KEY_HISTORY = "history"
        private const val KEY_EVENTS = "events"
        private const val KEY_HISTORY_STARTED = "history_started"
        private const val KEY_ALERTS_ENABLED = "new_device_alerts_enabled"
        private const val KEY_ALERT_INTERVAL = "new_device_alert_interval_min"
    }
}

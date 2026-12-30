package app.fiberdeck.data

import android.content.Context
import android.content.SharedPreferences

/** App appearance choice (Batch 4 settings). */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * Local app settings (Batch 4): theme, biometric app lock, OTA check
 * throttle. Router credentials live in [CredentialStore], never here.
 */
class SettingsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var themeMode: ThemeMode
        get() = runCatching {
            ThemeMode.valueOf(prefs.getString(KEY_THEME, null) ?: "SYSTEM")
        }.getOrDefault(ThemeMode.SYSTEM)
        set(value) = prefs.edit().putString(KEY_THEME, value.name).apply()

    /** Optional biometric app lock; default off (SPEC). */
    var appLockEnabled: Boolean
        get() = prefs.getBoolean(KEY_APP_LOCK, false)
        set(value) = prefs.edit().putBoolean(KEY_APP_LOCK, value).apply()

    /** Last automatic OTA check (throttle: once per day). */
    var lastOtaCheckMillis: Long
        get() = prefs.getLong(KEY_LAST_OTA_CHECK, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_OTA_CHECK, value).apply()

    companion object {
        private const val PREFS = "fiberdeck_settings"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_APP_LOCK = "app_lock_enabled"
        private const val KEY_LAST_OTA_CHECK = "last_ota_check_millis"
    }
}

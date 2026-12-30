package app.fiberdeck

import android.content.Intent

/**
 * Deep-link extras understood by MainActivity (Batch 4): the Quick
 * Settings tiles and widget open the app to a specific tab, or to the
 * reboot confirmation. A tile NEVER reboots directly — it only opens
 * the app at the confirm dialog, where the user still decides.
 */
object AppNavigation {
    const val EXTRA_TAB = "app.fiberdeck.extra.TAB"
    const val EXTRA_REBOOT_CONFIRM = "app.fiberdeck.extra.REBOOT_CONFIRM"

    const val TAB_DASHBOARD = "dashboard"
    const val TAB_TRAFFIC = "traffic"
    const val TAB_ROUTER = "router"

    fun intent(
        context: android.content.Context,
        tab: String? = null,
        rebootConfirm: Boolean = false,
    ): Intent = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        if (tab != null) putExtra(EXTRA_TAB, tab)
        if (rebootConfirm) putExtra(EXTRA_REBOOT_CONFIRM, true)
    }
}

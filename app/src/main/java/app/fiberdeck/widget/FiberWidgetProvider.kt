package app.fiberdeck.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.fiberdeck.MainActivity
import app.fiberdeck.R
import app.fiberdeck.data.WidgetSnapshotLogic
import app.fiberdeck.data.WidgetSnapshotStore

/**
 * Home-screen widget (Batch 4): internet status, devices online, fiber
 * Rx — from the app's last saved snapshot only. It never logs in to
 * the router (single panel session; a widget login would kick the app
 * or browser out), and it always shows when the snapshot was taken.
 * Tapping opens FiberDeck. The system also re-renders it periodically
 * (widget info updatePeriodMillis) so the stale label stays truthful.
 */
class FiberWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        for (id in appWidgetIds) {
            appWidgetManager.updateAppWidget(id, buildViews(context))
        }
    }

    companion object {
        /** Called by the app after every successful router refresh. */
        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(
                ComponentName(context, FiberWidgetProvider::class.java),
            )
            if (ids.isEmpty()) return
            val views = buildViews(context)
            for (id in ids) manager.updateAppWidget(id, views)
        }

        private fun buildViews(context: Context): RemoteViews {
            val snapshot = WidgetSnapshotStore(context).load()
            val views = RemoteViews(context.packageName, R.layout.widget_fiberdeck)
            views.setTextViewText(
                R.id.widget_status,
                when (snapshot?.internetConnected) {
                    true -> "Internet connected"
                    false -> "Internet disconnected"
                    null -> "Router status unknown"
                },
            )
            views.setTextViewText(
                R.id.widget_devices,
                snapshot?.devicesOnline?.let { "$it device(s) online" }
                    ?: "Devices: —",
            )
            views.setTextViewText(
                R.id.widget_rx,
                snapshot?.rxPowerDbm?.let { "Fiber Rx %.1f dBm".format(it) }
                    ?: "Fiber Rx: —",
            )
            views.setTextViewText(
                R.id.widget_updated,
                WidgetSnapshotLogic.updatedLabel(
                    snapshot, System.currentTimeMillis(),
                ),
            )
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pending = PendingIntent.getActivity(
                context, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_root, pending)
            return views
        }
    }
}

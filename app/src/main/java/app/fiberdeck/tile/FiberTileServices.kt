package app.fiberdeck.tile

import android.app.PendingIntent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.fiberdeck.AppNavigation
import app.fiberdeck.R

/**
 * Quick Settings tiles (Batch 4).
 *
 * - [FiberTileService]: opens FiberDeck at the dashboard.
 * - [FiberRebootTileService]: opens FiberDeck at the Router tab's
 *   reboot confirmation. It never reboots from the tile itself — the
 *   user still confirms in the app, and if the app is not connected
 *   yet the confirm simply waits until it is.
 */
abstract class BaseFiberTileService : TileService() {

    protected abstract val tileLabel: String
    protected abstract val tileSubtitle: String
    protected abstract fun openIntent(): android.content.Intent

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            label = tileLabel
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                subtitle = tileSubtitle
            }
            icon = Icon.createWithResource(this@BaseFiberTileService, R.drawable.ic_tile)
            state = Tile.STATE_INACTIVE
            updateTile()
        }
    }

    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val intent = openIntent()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pending = PendingIntent.getActivity(
                this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}

class FiberTileService : BaseFiberTileService() {
    override val tileLabel: String = "FiberDeck"
    override val tileSubtitle: String = "Router dashboard"
    override fun openIntent(): android.content.Intent =
        AppNavigation.intent(this, tab = AppNavigation.TAB_DASHBOARD)
}

class FiberRebootTileService : BaseFiberTileService() {
    override val tileLabel: String = "Reboot router"
    override val tileSubtitle: String = "Opens confirmation"
    override fun openIntent(): android.content.Intent =
        AppNavigation.intent(
            this,
            tab = AppNavigation.TAB_ROUTER,
            rebootConfirm = true,
        )
}

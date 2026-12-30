package app.fiberdeck.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.fiberdeck.MainActivity
import app.fiberdeck.R
import app.fiberdeck.router.PanelWrite
import app.fiberdeck.router.RouterClient
import app.fiberdeck.router.RouterException
import kotlinx.coroutines.runBlocking

/**
 * Opt-in background new-device check (Batch 2). Default OFF.
 *
 * Low-resource contract:
 *  - JobScheduler periodic job, minimum 15 minutes, persisted.
 *  - Runs only on Wi-Fi whose gateway matches the saved router profile;
 *    otherwise it exits without touching the network.
 *  - Exactly ONE login attempt per run ([RouterClient.devicesOnce] has
 *    no re-login retry), so it can never credential-loop into the
 *    panel's login lockout. If the saved password is rejected, alerts
 *    turn themselves off and the user is told why.
 *  - Logging in ends any other panel session (single-session router) —
 *    disclosed in the alerts UI before the user enables this.
 */
object NewDeviceAlerts {

    private const val JOB_ID = 4711
    private const val CHANNEL_ID = "new_devices"
    private const val CHANNEL_ALERTS_ID = "fiberdeck_alerts"

    fun schedule(context: Context) {
        val store = DeviceStore(context)
        if (!store.alertsEnabled) {
            cancel(context)
            return
        }
        val scheduler =
            context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        val intervalMs = store.alertIntervalMinutes * 60_000L
        val job = JobInfo.Builder(
            JOB_ID,
            ComponentName(context, NewDeviceCheckService::class.java),
        )
            .setPeriodic(intervalMs, 5 * 60_000L)
            .setPersisted(true)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .build()
        scheduler.schedule(job)
    }

    fun cancel(context: Context) {
        val scheduler =
            context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        scheduler.cancel(JOB_ID)
    }

    fun notificationsAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun ensureChannels(context: Context) {
        val manager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID, "New devices", NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "A device never seen before joined the home network"
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ALERTS_ID, "FiberDeck alerts", NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Problems with background checks, like a rejected password"
            },
        )
    }

    private fun openAppIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    // Permission checked by notificationsAllowed() above the notify call.
    @android.annotation.SuppressLint("MissingPermission")
    fun notifyNewDevice(context: Context, title: String, body: String, mac: String) {
        if (!notificationsAllowed(context)) return
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openAppIntent(context))
            .setAutoCancel(true)
            .build()
        runCatching {
            NotificationManagerCompat.from(context)
                .notify(mac.hashCode(), notification)
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    fun notifyAlertsPaused(context: Context, reason: String) {
        if (!notificationsAllowed(context)) return
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERTS_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("New-device alerts paused")
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setContentIntent(openAppIntent(context))
            .setAutoCancel(true)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(JOB_ID, notification)
        }
    }
}

class NewDeviceCheckService : JobService() {

    @Volatile
    private var worker: Thread? = null

    override fun onStartJob(params: JobParameters): Boolean {
        worker = Thread {
            try {
                runCheck(applicationContext)
            } catch (_: Exception) {
                // A background check must never crash the app; the next
                // scheduled run (or opening the app) records history.
            } finally {
                jobFinished(params, false)
            }
        }.apply { start() }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        worker?.interrupt()
        return false
    }

    private fun runCheck(context: Context) {
        val deviceStore = DeviceStore(context)
        if (!deviceStore.alertsEnabled) return
        val profile = CredentialStore(context).lastProfile() ?: return

        // Only on home Wi-Fi: gateway must match the saved router.
        val network = Gateway.detect(context)
        if (!network.onWifi || network.gatewayIp != profile.host) return

        val client = RouterClient(profile.host, profile.username, profile.password)
        val devices = try {
            runBlocking { client.devicesOnce() }
        } catch (e: RouterException.BadCredentials) {
            pauseAlerts(
                context, deviceStore,
                "The saved router password was rejected, so FiberDeck " +
                    "stopped background checks instead of retrying (the " +
                    "router locks logins after repeated failures). Open " +
                    "FiberDeck and connect with the current password, " +
                    "then turn alerts back on.",
            )
            return
        } catch (e: RouterException.LockedOut) {
            pauseAlerts(
                context, deviceStore,
                "Router login is temporarily locked, so FiberDeck stopped " +
                    "background checks. Open FiberDeck after a minute and " +
                    "turn alerts back on if you still want them.",
            )
            return
        } catch (_: RouterException) {
            // Unreachable / not a panel / expired: stay quiet, next run retries.
            return
        }
        if (devices.isNullOrEmpty()) return

        val result = deviceStore.recordSnapshot(devices)
        if (result.newMacs.isEmpty()) return
        val profiles = deviceStore.profiles()
        for (mac in result.newMacs) {
            val device = devices.firstOrNull {
                PanelWrite.macEquals(it.macAddress, mac)
            }
            val name = profiles[mac]?.customName
                ?: device?.hostName?.takeIf { it.isNotBlank() }
                ?: MacVendor.lookup(mac)?.let { "$it device" }
                ?: "Unknown device"
            val details = listOfNotNull(device?.ipAddress, mac).joinToString(" · ")
            NewDeviceAlerts.notifyNewDevice(
                context,
                title = "New device on your network",
                body = "$name joined the home network ($details). " +
                    "Open FiberDeck to see it, name it, or block it.",
                mac = mac,
            )
        }
    }

    private fun pauseAlerts(context: Context, store: DeviceStore, reason: String) {
        store.alertsEnabled = false
        NewDeviceAlerts.cancel(context)
        NewDeviceAlerts.notifyAlertsPaused(context, reason)
    }
}

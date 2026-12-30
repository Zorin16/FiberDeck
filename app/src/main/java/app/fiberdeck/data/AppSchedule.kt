package app.fiberdeck.data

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
import android.content.SharedPreferences
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.fiberdeck.MainActivity
import app.fiberdeck.R
import app.fiberdeck.router.RouterClient
import app.fiberdeck.router.RouterException
import app.fiberdeck.router.WriteResult
import app.fiberdeck.router.setInternetBlocked
import java.util.Calendar
import kotlinx.coroutines.runBlocking

/**
 * App-side schedule job (Batch 3 fallback when the firmware has no
 * parental control / scheduled Wi-Fi). Default OFF, opt-in only.
 *
 * Safety/resource contract, same as the new-device check:
 *  - JobScheduler periodic job (15-minute floor), persisted.
 *  - Exits without touching the network unless a change is actually
 *    due, this phone is on the home Wi-Fi (gateway matches the saved
 *    profile), and a saved profile exists.
 *  - Applying a change logs in once — which ends any other panel
 *    session (single-session router). Disclosed in the UI.
 *  - Rejected/locked credentials disable the schedule and notify,
 *    instead of retrying into the panel's login lockout.
 *  - Blocks use the Batch 2 IP-filter internet block (device stays
 *    connected, no internet). If this phone is off, away, or the app
 *    is force-stopped, the schedule simply does not run — it is not a
 *    router schedule and the UI says so plainly.
 */
class ScheduleStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var config: ScheduleConfig
        get() = ScheduleLogic.decode(prefs.getString(KEY_CONFIG, null))
        set(value) = prefs.edit()
            .putString(KEY_CONFIG, ScheduleLogic.encode(value)).apply()

    /** MAC -> IP for blocks this schedule has confirmed applying. */
    fun appliedBlocks(): Map<String, String?> =
        prefs.getString(KEY_APPLIED, "").orEmpty()
            .split(";").mapNotNull { entry ->
                val parts = entry.split("|")
                if (parts.size < 2 || parts[0].isBlank()) {
                    null
                } else {
                    parts[0] to parts[1].takeIf { it.isNotBlank() }
                }
            }.toMap()

    fun saveAppliedBlocks(applied: Map<String, String?>) {
        prefs.edit().putString(
            KEY_APPLIED,
            applied.entries.joinToString(";") { "${it.key}|${it.value.orEmpty()}" },
        ).apply()
    }

    companion object {
        private const val PREFS = "fiberdeck_schedule"
        private const val KEY_CONFIG = "config"
        private const val KEY_APPLIED = "applied_blocks"
    }
}

object AppSchedule {

    private const val JOB_ID = 4712
    private const val CHANNEL_ID = "fiberdeck_alerts"

    fun schedule(context: Context) {
        val store = ScheduleStore(context)
        if (!store.config.enabled) {
            cancel(context)
            return
        }
        val scheduler =
            context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        val job = JobInfo.Builder(
            JOB_ID,
            ComponentName(context, AppScheduleService::class.java),
        )
            .setPeriodic(15 * 60_000L, 5 * 60_000L)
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

    // Permission checked by NewDeviceAlerts.notificationsAllowed() below.
    @android.annotation.SuppressLint("MissingPermission")
    fun notify(context: Context, title: String, body: String) {
        if (!NewDeviceAlerts.notificationsAllowed(context)) return
        val manager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID, "FiberDeck alerts", NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Problems with background checks, like a rejected password"
            },
        )
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context, JOB_ID, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(JOB_ID, notification)
        }
    }
}

class AppScheduleService : JobService() {

    @Volatile
    private var worker: Thread? = null

    override fun onStartJob(params: JobParameters): Boolean {
        worker = Thread {
            try {
                runSchedule(applicationContext)
            } catch (_: Exception) {
                // A background job must never crash the app; the next
                // run (or opening the app) reconciles the state.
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

    private fun runSchedule(context: Context) {
        val store = ScheduleStore(context)
        val config = store.config
        if (!config.enabled || !config.isValid) return
        val profile = CredentialStore(context).lastProfile() ?: return

        val now = Calendar.getInstance()
        val minuteOfDay = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        // Calendar: Sunday=1..Saturday=7 -> Monday=1..Sunday=7.
        val dayOfWeek = ((now.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1
        val desiredBlocked =
            ScheduleLogic.isBlockWindowActive(config, minuteOfDay, dayOfWeek)

        val applied = store.appliedBlocks().toMutableMap()
        // Changes due: configured devices entering/leaving the window,
        // plus stale blocks for devices removed from the schedule.
        val toBlock = if (desiredBlocked) {
            config.devices.filter { it.macAddress !in applied }
        } else {
            emptyList()
        }
        val toUnblock = if (!desiredBlocked) {
            applied.entries.map { (mac, ip) ->
                ScheduledDevice(
                    mac, ip,
                    config.devices.firstOrNull { it.macAddress == mac }?.name ?: mac,
                )
            }
        } else {
            applied.entries
                .filter { (mac, _) -> config.devices.none { it.macAddress == mac } }
                .map { (mac, ip) -> ScheduledDevice(mac, ip, mac) }
        }
        if (toBlock.isEmpty() && toUnblock.isEmpty()) return

        // Only on home Wi-Fi: gateway must match the saved router.
        val network = Gateway.detect(context)
        if (!network.onWifi || network.gatewayIp != profile.host) return

        val client = RouterClient(profile.host, profile.username, profile.password)
        try {
            runBlocking {
                for (device in toBlock) {
                    val result =
                        client.setInternetBlocked(device.macAddress, device.ipAddress, true)
                    if (result is WriteResult.Confirmed) {
                        applied[device.macAddress] = device.ipAddress
                    }
                }
                for (device in toUnblock) {
                    val result =
                        client.setInternetBlocked(device.macAddress, device.ipAddress, false)
                    if (result is WriteResult.Confirmed) {
                        applied.remove(device.macAddress)
                    }
                }
            }
        } catch (e: RouterException.BadCredentials) {
            pauseSchedule(
                context, store,
                "The saved router password was rejected, so FiberDeck " +
                    "turned the app-side schedule off instead of " +
                    "retrying (the router locks logins after repeated " +
                    "failures). Any internet blocks already applied " +
                    "stay until you remove them in FiberDeck. Connect " +
                    "with the current password, then turn the schedule " +
                    "back on if you still want it.",
            )
            return
        } catch (e: RouterException.LockedOut) {
            pauseSchedule(
                context, store,
                "Router login is temporarily locked, so FiberDeck " +
                    "turned the app-side schedule off. Open FiberDeck " +
                    "after a minute and turn it back on if you still " +
                    "want it.",
            )
            return
        } catch (_: RouterException) {
            // Unreachable / expired: stay quiet, next run reconciles.
            return
        } finally {
            client.close()
            store.saveAppliedBlocks(applied)
        }

        val blockedNames = toBlock.filter { it.macAddress in applied }
            .map { it.name }
        val unblockedNames = toUnblock.filter { it.macAddress !in applied }
            .map { it.name }
        if (blockedNames.isNotEmpty()) {
            AppSchedule.notify(
                context,
                "Schedule: internet paused",
                "Internet is now blocked for ${blockedNames.joinToString(", ")} " +
                    "until ${ScheduleLogic.formatMinute(config.endMinute)} " +
                    "(app-side schedule).",
            )
        }
        if (unblockedNames.isNotEmpty()) {
            AppSchedule.notify(
                context,
                "Schedule: internet restored",
                "Internet block removed for ${unblockedNames.joinToString(", ")} " +
                    "(app-side schedule).",
            )
        }
    }

    private fun pauseSchedule(context: Context, store: ScheduleStore, reason: String) {
        store.config = store.config.copy(enabled = false)
        AppSchedule.cancel(context)
        AppSchedule.notify(context, "App-side schedule paused", reason)
    }
}

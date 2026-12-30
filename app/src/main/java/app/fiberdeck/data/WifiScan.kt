package app.fiberdeck.data

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.fiberdeck.router.WifiControl
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Phone-side 2.4 GHz channel scan (Batch 3). This reads the phone's own
 * Wi-Fi radio — it never touches the router — so results are real scan
 * data or an honest failure state, never invented networks.
 *
 * Android rules handled explicitly:
 *  - API 33+: NEARBY_WIFI_DEVICES (declared neverForLocation) or fine
 *    location grants scan results.
 *  - API 29-32: fine location permission AND location services on.
 *  - API 26-28: coarse or fine location.
 *  - Scan throttling: foreground apps get ~4 scans per 2 minutes;
 *    startScan() returning false surfaces as [ScanOutcome.Throttled]
 *    with the last cached results labelled by age when available.
 */
object WifiScan {

    sealed interface ScanOutcome {
        data class Results(
            val networks: List<WifiControl.NearbyNetwork>,
            /** Age of the newest result; >~10s means cached, not fresh. */
            val ageSeconds: Long,
            val fresh: Boolean,
        ) : ScanOutcome

        /** Permission missing; [permissions] are what to request. */
        data class PermissionNeeded(val permissions: List<String>, val reason: String) :
            ScanOutcome

        data class LocationOff(val reason: String) : ScanOutcome
        data class WifiOff(val reason: String) : ScanOutcome
        data class Throttled(
            val reason: String,
            val cached: Results?,
        ) : ScanOutcome

        data class Failed(val reason: String) : ScanOutcome
    }

    /** Permissions to request for scan results on this Android version. */
    fun requiredPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            // Android requires fine and coarse to be requested together.
            listOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            )
        }

    fun hasScanPermission(context: Context): Boolean {
        fun granted(permission: String): Boolean =
            ContextCompat.checkSelfPermission(context, permission) ==
                PackageManager.PERMISSION_GRANTED
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                granted(Manifest.permission.NEARBY_WIFI_DEVICES) ||
                    granted(Manifest.permission.ACCESS_FINE_LOCATION)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                granted(Manifest.permission.ACCESS_FINE_LOCATION)
            else ->
                granted(Manifest.permission.ACCESS_FINE_LOCATION) ||
                    granted(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }

    private fun locationServicesOn(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
        // With NEARBY_WIFI_DEVICES (neverForLocation) on API 33+, scan
        // results do not need location services.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.NEARBY_WIFI_DEVICES,
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            return true
        }
        val manager =
            context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                ?: return true
        return runCatching { manager.isLocationEnabled }.getOrDefault(true)
    }

    private fun permissionReason(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            "Android requires the Nearby Wi-Fi permission before an app " +
                "can see nearby network names and channels. FiberDeck " +
                "uses it only for this channel scan, on this phone."
        } else {
            "Android requires location permission before an app can see " +
                "nearby Wi-Fi networks (they can reveal where you are). " +
                "FiberDeck uses it only for this channel scan, on this " +
                "phone, and never records your location."
        }

    private fun toNetworks(results: List<ScanResult>): List<WifiControl.NearbyNetwork> =
        results.mapNotNull { result ->
            val channel = WifiControl.frequencyToChannel(result.frequency)
                ?: return@mapNotNull null
            // 2.4 GHz only: the HG8245 has no 5 GHz radio to tune.
            if (result.frequency !in 2400..2500) return@mapNotNull null
            val width = when (result.channelWidth) {
                ScanResult.CHANNEL_WIDTH_40MHZ -> 40
                ScanResult.CHANNEL_WIDTH_80MHZ,
                ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ,
                ScanResult.CHANNEL_WIDTH_160MHZ -> 80
                else -> 20
            }
            @Suppress("DEPRECATION")
            val ssid = result.SSID.orEmpty()
            WifiControl.NearbyNetwork(
                ssid = ssid,
                bssid = result.BSSID.orEmpty(),
                channel = channel,
                rssiDbm = result.level,
                widthMhz = width,
            )
        }.sortedByDescending { it.rssiDbm }

    private fun resultsAgeSeconds(results: List<ScanResult>): Long {
        val newestMicros = results.maxOfOrNull { it.timestamp } ?: return 0
        val ageMicros = SystemClock.elapsedRealtime() * 1_000 - newestMicros
        return (ageMicros / 1_000_000).coerceAtLeast(0)
    }

    /**
     * Runs one scan and waits for the results broadcast (max ~15s).
     * Cached results are returned labelled when a fresh scan is
     * throttled; nothing is fabricated when Android refuses.
     */
    suspend fun scan(context: Context): ScanOutcome {
        if (!hasScanPermission(context)) {
            return ScanOutcome.PermissionNeeded(
                requiredPermissions(), permissionReason(),
            )
        }
        if (!locationServicesOn(context)) {
            return ScanOutcome.LocationOff(
                "Location services are off, and Android withholds Wi-Fi " +
                    "scan results without them on this version. Turn " +
                    "Location on in system settings, then scan again. " +
                    "FiberDeck does not record your location.",
            )
        }
        val wifi = context.applicationContext
            .getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return ScanOutcome.Failed("This phone has no Wi-Fi service.")
        if (!wifi.isWifiEnabled) {
            return ScanOutcome.WifiOff(
                "Wi-Fi is off on this phone, so it cannot scan nearby " +
                    "networks. Turn Wi-Fi on, then scan again.",
            )
        }

        @Suppress("MissingPermission")
        fun cached(): ScanOutcome.Results? = runCatching {
            val results = wifi.scanResults.orEmpty()
            if (results.isEmpty()) {
                null
            } else {
                ScanOutcome.Results(
                    networks = toNetworks(results),
                    ageSeconds = resultsAgeSeconds(results),
                    fresh = false,
                )
            }
        }.getOrNull()

        val outcome = withTimeoutOrNull(15_000) {
            suspendCancellableCoroutine<ScanOutcome> { continuation ->
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context, intent: Intent) {
                        runCatching { context.unregisterReceiver(this) }
                        val success = intent.getBooleanExtra(
                            WifiManager.EXTRA_RESULTS_UPDATED, false,
                        )
                        if (!continuation.isActive) return
                        if (success) {
                            @Suppress("MissingPermission")
                            val results = runCatching {
                                wifi.scanResults.orEmpty()
                            }.getOrDefault(emptyList())
                            continuation.resume(
                                ScanOutcome.Results(
                                    networks = toNetworks(results),
                                    ageSeconds = resultsAgeSeconds(results),
                                    fresh = true,
                                ),
                            )
                        } else {
                            continuation.resume(
                                ScanOutcome.Throttled(
                                    "Android throttled the scan (apps get " +
                                        "about 4 scans per 2 minutes) or " +
                                        "the scan failed. Wait a minute " +
                                        "and try again.",
                                    cached(),
                                ),
                            )
                        }
                    }
                }
                val filter = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    context.registerReceiver(receiver, filter)
                }
                continuation.invokeOnCancellation {
                    runCatching { context.unregisterReceiver(receiver) }
                }
                @Suppress("DEPRECATION", "MissingPermission")
                val started = runCatching { wifi.startScan() }.getOrDefault(false)
                if (!started) {
                    runCatching { context.unregisterReceiver(receiver) }
                    if (continuation.isActive) {
                        continuation.resume(
                            ScanOutcome.Throttled(
                                "Android refused to start a scan — usually " +
                                    "the scan throttle (about 4 scans per " +
                                    "2 minutes per app). Wait a minute " +
                                    "and try again.",
                                cached(),
                            ),
                        )
                    }
                }
            }
        }
        return outcome ?: cached()?.let {
            ScanOutcome.Throttled(
                "The fresh scan did not finish within 15 seconds; " +
                    "showing the last scan Android gave this phone.",
                it,
            )
        } ?: ScanOutcome.Failed(
            "The Wi-Fi scan did not finish within 15 seconds. Try again; " +
                "if it keeps failing, toggle Wi-Fi off and on.",
        )
    }
}

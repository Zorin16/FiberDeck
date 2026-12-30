package app.fiberdeck.router

/**
 * Typed view of what the HG8245 panel exposes. Every field is nullable:
 * firmware variants differ, and a missing value must surface in the UI as
 * honestly unavailable — never as a made-up number.
 */

data class DeviceInfo(
    val productName: String? = null,
    val description: String? = null,
    val serialNumber: String? = null,
    val macAddress: String? = null,
    val hardwareVersion: String? = null,
    val softwareVersion: String? = null,
    val cpuUsagePercent: Int? = null,
    val memoryUsagePercent: Int? = null,
    val uptimeSeconds: Long? = null,
    val ontRegistrationStatus: String? = null,
)

data class WanConnection(
    val name: String? = null,
    val serviceType: String? = null,
    val status: String? = null,
    val ipAddress: String? = null,
    val subnetMask: String? = null,
    val gateway: String? = null,
    val dnsServers: List<String> = emptyList(),
    val vlanId: String? = null,
    val ipMode: String? = null,
    val uptimeSeconds: Long? = null,
    val bytesSent: Long? = null,
    val bytesReceived: Long? = null,
    val packetsSent: Long? = null,
    val packetsReceived: Long? = null,
) {
    val isConnected: Boolean
        get() {
            val s = status ?: return false
            if (s.contains("disconnect", true) ||
                s.contains("offline", true)
            ) {
                return false
            }
            // WanPPP reports Connected; some objects report ONLINE/Up.
            return s.contains("connect", true) ||
                s.equals("ONLINE", true) || s.equals("Up", true)
        }

    val isInternet: Boolean
        get() = serviceType?.contains("INTERNET", ignoreCase = true) == true ||
            name?.contains("INTERNET", ignoreCase = true) == true
}

data class OpticalInfo(
    val txPowerDbm: Double? = null,
    val rxPowerDbm: Double? = null,
    val voltageMv: Int? = null,
    val biasCurrentMa: Int? = null,
    val temperatureC: Int? = null,
    val sendingStatus: String? = null,
) {
    /** Reference range printed by the panel itself: -27 to -8 dBm (Class B+). */
    val rxHealth: RxHealth
        get() = when {
            rxPowerDbm == null -> RxHealth.UNKNOWN
            rxPowerDbm < -27.0 -> RxHealth.WEAK
            rxPowerDbm < -25.0 -> RxHealth.BORDERLINE
            rxPowerDbm <= -8.0 -> RxHealth.GOOD
            else -> RxHealth.STRONG
        }

    enum class RxHealth { UNKNOWN, WEAK, BORDERLINE, GOOD, STRONG }
}

enum class LinkType { WIFI, LAN, UNKNOWN }

data class ConnectedDevice(
    val hostName: String? = null,
    val ipAddress: String? = null,
    val macAddress: String? = null,
    val linkType: LinkType = LinkType.UNKNOWN,
    val online: Boolean? = null,
    val connectedSeconds: Long? = null,
    val leaseSeconds: Long? = null,
    val ssid: String? = null,
    val signalDbm: Int? = null,
    val bytesSent: Long? = null,
    val bytesReceived: Long? = null,
) {
    val displayName: String
        get() = hostName?.takeIf { it.isNotBlank() && it != "--" }
            ?: ipAddress
            ?: macAddress
            ?: "Unknown device"
}

/** Result of probing one panel page: feature detection, never a crash. */
sealed interface PageResult<out T> {
    data class Ok<T>(val value: T) : PageResult<T>
    /** Page missing / not in this firmware or account level. */
    data class Unavailable(val reason: String) : PageResult<Nothing>
    /** Page loaded but nothing recognizable could be parsed from it. */
    data class Unparsed(val reason: String) : PageResult<Nothing>
}

data class RouterSnapshot(
    val deviceInfo: PageResult<DeviceInfo>,
    val wan: PageResult<List<WanConnection>>,
    val optical: PageResult<OpticalInfo>,
    val devices: PageResult<List<ConnectedDevice>>,
    val fetchedAtMillis: Long,
    /** `.asp` page paths harvested from the panel menu after login. */
    val discoveredPages: List<String> = emptyList(),
) {
    val internetWan: WanConnection?
        get() = (wan as? PageResult.Ok)?.value?.let { list ->
            list.firstOrNull { it.isInternet && it.isConnected }
                ?: list.firstOrNull { it.isInternet }
                ?: list.firstOrNull { it.isConnected }
        }

    val onlineDeviceCount: Int?
        get() = (devices as? PageResult.Ok)?.value?.count { it.online != false }
}

/** Typed failures so the UI can say exactly what went wrong. */
sealed class RouterException(message: String) : Exception(message) {
    /**
     * Copyable login diagnostics (paths/codes/markers/mode only —
     * never credentials, cookies, nonce or hashes), attached by
     * RouterClient when a login attempt fails.
     */
    var diagnostics: String? = null

    /**
     * Gateway did not answer. [stage] names the step that failed
     * ("login page load", "token", "login submit", …) and [kind] the
     * failure shape ("timed out", "connection reset", "HTTP 404", …) so
     * a screenshot is decisive. Neither ever carries credentials/tokens.
     */
    class Unreachable(
        val host: String,
        cause: Throwable? = null,
        val stage: String? = null,
        val kind: String? = null,
    ) : RouterException(
        "Router at $host did not answer" +
            (stage?.let { " during $it" } ?: "") +
            (kind?.let { " ($it)" } ?: ""),
    ) { init { initCause(cause) } }

    /**
     * Panel answered but rejected the username/password. [detail]
     * names the login path taken (e.g. token endpoint 404, submitted
     * without token) so a screenshot distinguishes a wrong password
     * from a scheme mismatch. Never carries credentials/tokens.
     */
    class BadCredentials(val detail: String? = null) :
        RouterException("Username or password rejected by the router")

    /** Panel locked logins after repeated failures; carries wait seconds if known. */
    class LockedOut(val waitSeconds: Long?) :
        RouterException("Router login is temporarily locked")

    /** Session expired mid-use; caller should log in again once. */
    class SessionExpired : RouterException("Router session expired")

    /** Something answered, but it does not look like an HG-series panel. */
    class NotARouterPanel(val host: String) :
        RouterException("$host does not look like a Huawei HG panel")

    class HttpError(val code: Int, val path: String) :
        RouterException("Router returned HTTP $code for $path")

    /**
     * The login page clearly carries a mechanism the app could not
     * read (e.g. `GetRandCnt` present but its nonce not extractable).
     * Raised BEFORE any credential attempt is sent, so a detection
     * miss never burns one of the few attempts before lockout; the
     * attached diagnostics say exactly what shape was seen.
     */
    class SchemeNotUnderstood :
        RouterException("Login scheme not understood; no attempt sent")
}

/** Plain-language failure shape for diagnostics; never includes payloads. */
fun failureKind(e: Throwable): String = when (e) {
    is java.net.SocketTimeoutException -> "timed out"
    is java.net.ConnectException -> "connection refused"
    is java.net.UnknownHostException -> "address not found"
    is java.net.SocketException ->
        if (e.message?.contains("reset", ignoreCase = true) == true) {
            "connection reset"
        } else {
            "connection closed"
        }
    is java.io.EOFException -> "empty reply"
    is java.io.IOException ->
        if (e.message?.contains("Empty response", ignoreCase = true) == true) {
            "empty reply"
        } else {
            "network error"
        }
    else -> "network error"
}

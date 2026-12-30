package app.fiberdeck.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address

object Gateway {

    const val DEFAULT_HOST = "192.168.100.1"

    data class NetworkState(
        val onWifi: Boolean,
        val gatewayIp: String?,
        val ssid: String?,
    )

    /**
     * Best-effort gateway detection from the active Wi-Fi network's routes.
     * Returns nulls when Android withholds the info; the login screen then
     * falls back to the HG-series default and lets the user edit it.
     */
    fun detect(context: Context): NetworkState {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return NetworkState(false, null, null)
        val caps = cm.getNetworkCapabilities(network)
        val onWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val link = cm.getLinkProperties(network)
        val gateway = link?.routes
            ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
            ?.gateway?.hostAddress
            ?: if (android.os.Build.VERSION.SDK_INT >=
                android.os.Build.VERSION_CODES.R
            ) {
                link?.dhcpServerAddress?.hostAddress
            } else {
                null
            }
        return NetworkState(onWifi = onWifi, gatewayIp = gateway, ssid = null)
    }

    fun isPrivateIp(host: String): Boolean {
        val parts = host.trim().split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4 || parts.any { it !in 0..255 }) return false
        return parts[0] == 10 ||
            (parts[0] == 172 && parts[1] in 16..31) ||
            (parts[0] == 192 && parts[1] == 168)
    }
}

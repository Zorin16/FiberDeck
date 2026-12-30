package app.fiberdeck.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.HttpURLConnection
import java.net.URL

/**
 * Live log upload to the user's own Cloudflare Worker (v1.7.0,
 * explicitly requested). The app POSTs the same redacted report the
 * share sheet sends — action log + feature health + diagnostics —
 * after feature actions and on backgrounding, debounced, only when
 * validated internet is available, with a retry queue when offline.
 * Strict redaction applies before anything leaves the phone.
 *
 * ENDPOINT is a single constant: replace the placeholder subdomain
 * with the deployed Worker's exact URL (one line). While the
 * placeholder is in place, uploads are skipped and Settings says so.
 */
object LogUploadConfig {
    const val ENDPOINT =
        "https://fiberdeck-logs.PLACEHOLDER.workers.dev/log"
    const val WRITE_KEY = "2aac781ef7e3f694456564098103096150a89917af03e1da"

    val endpointReady: Boolean get() = !ENDPOINT.contains("PLACEHOLDER")
}

object LogUploader {

    /** True only with validated internet (not router LAN-only). */
    fun hasInternet(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
            ?: return false
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /**
     * POSTs [report] (already redacted; redacted again here) to the
     * Worker. Returns true on HTTP 2xx. Blocking — call off-main.
     */
    fun upload(report: String): Boolean {
        if (!LogUploadConfig.endpointReady) return false
        val body = ActionLogLogic.redact(report)
            .toByteArray(Charsets.UTF_8)
        val connection = (URL(LogUploadConfig.ENDPOINT)
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 10_000
            doOutput = true
            setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            setRequestProperty("x-write-key", LogUploadConfig.WRITE_KEY)
        }
        return try {
            connection.outputStream.use { it.write(body) }
            connection.responseCode in 200..299
        } catch (_: Exception) {
            false
        } finally {
            connection.disconnect()
        }
    }
}

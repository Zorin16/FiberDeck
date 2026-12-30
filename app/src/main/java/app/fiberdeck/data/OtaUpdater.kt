package app.fiberdeck.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import app.fiberdeck.BuildConfig
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * In-app OTA updater (Batch 4 code; the GitHub repo itself lands in
 * Batch 5). Checks the latest GitHub Release, compares its `v<version>`
 * tag with [BuildConfig.VERSION_NAME], downloads the
 * `FiberDeck-v<version>.apk` asset with progress, and hands it to the
 * system installer via FileProvider.
 *
 * Honesty rules (BitChord lesson): a failed check is reported as
 * failed — never as "up to date". Rate-limited API responses fall back
 * to the releases/latest redirect. Until the repo exists, checks fail
 * with a plain "no release found yet" message.
 */
object OtaConfig {
    /**
     * The one place the release repo is named. If Batch 5 publishes
     * under a different name, change this constant only.
     */
    const val GITHUB_REPO = "Zorin16/FiberDeck"

    fun assetName(version: String): String = "FiberDeck-v$version.apk"

    fun apiLatestUrl(): String =
        "https://api.github.com/repos/$GITHUB_REPO/releases/latest"

    fun webLatestUrl(): String = "https://github.com/$GITHUB_REPO/releases/latest"

    fun assetDownloadUrl(tag: String): String {
        val version = tag.removePrefix("v").removePrefix("V")
        return "https://github.com/$GITHUB_REPO/releases/download/$tag/" +
            assetName(version)
    }
}

sealed interface OtaCheckResult {
    data class UpToDate(val currentVersion: String, val latestVersion: String) :
        OtaCheckResult

    data class UpdateAvailable(
        val currentVersion: String,
        val latestVersion: String,
        val apkUrl: String,
        val apkSizeBytes: Long?,
        val releaseNotes: String?,
    ) : OtaCheckResult

    /** Check did not complete; [reason] is user-readable. */
    data class Failed(val reason: String) : OtaCheckResult
}

object OtaLogic {

    /** "v1.2.3" / "1.2.3" -> [1,2,3]; null when not a plain version. */
    fun parseVersion(raw: String?): List<Int>? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
            .substringBefore("-").substringBefore("+")
        val parts = cleaned.split(".")
        if (parts.isEmpty() || parts.size > 4) return null
        val numbers = parts.map { part ->
            if (part.isEmpty() || part.any { !it.isDigit() }) return null
            part.toIntOrNull() ?: return null
        }
        return numbers
    }

    /** Negative / zero / positive like Comparable; unparseable = null. */
    fun compareVersions(a: String, b: String): Int? {
        val left = parseVersion(a) ?: return null
        val right = parseVersion(b) ?: return null
        val size = maxOf(left.size, right.size)
        for (index in 0 until size) {
            val diff = left.getOrElse(index) { 0 } - right.getOrElse(index) { 0 }
            if (diff != 0) return diff
        }
        return 0
    }

    fun isUpdateAvailable(current: String, latest: String): Boolean =
        (compareVersions(latest, current) ?: 0) > 0

    data class ReleaseInfo(
        val tag: String,
        val version: String,
        val apkUrl: String?,
        val apkSizeBytes: Long?,
        val notes: String?,
    )

    /**
     * Minimal, dependency-free extraction from the GitHub Releases API
     * JSON: tag_name, the FiberDeck APK asset's download URL + size,
     * and the release body. Pure so it is unit-tested; malformed input
     * yields null rather than a guess.
     */
    fun parseReleaseJson(json: String): ReleaseInfo? {
        val tag = Regex(""""tag_name"\s*:\s*"([^"]+)"""")
            .find(json)?.groupValues?.get(1) ?: return null
        val version = tag.removePrefix("v").removePrefix("V")
        if (parseVersion(version) == null) return null
        val expectedAsset = OtaConfig.assetName(version)
        var apkUrl: String? = null
        var apkSize: Long? = null
        // Each asset object carries name, size and browser_download_url;
        // find the object that names our APK and read its fields.
        val assetNameRegex = Regex(""""name"\s*:\s*"([^"]+\.apk)"""")
        for (match in assetNameRegex.findAll(json)) {
            if (match.groupValues[1] != expectedAsset) continue
            val window = json.substring(
                match.range.first,
                minOf(json.length, match.range.first + 4000),
            )
            apkUrl = Regex(""""browser_download_url"\s*:\s*"([^"]+)"""")
                .find(window)?.groupValues?.get(1)
            apkSize = Regex(""""size"\s*:\s*(\d+)""")
                .find(window)?.groupValues?.get(1)?.toLongOrNull()
            break
        }
        val notes = Regex(""""body"\s*:\s*"((?:[^"\\]|\\.)*)"""")
            .find(json)?.groupValues?.get(1)
            ?.let { unescapeJson(it) }
            ?.takeIf { it.isNotBlank() }
        return ReleaseInfo(tag, version, apkUrl, apkSize, notes)
    }

    /** Tag from a releases/latest redirect Location header. */
    fun tagFromRedirect(location: String?): String? {
        if (location.isNullOrBlank()) return null
        val tag = location.substringAfter("/releases/tag/", "")
            .substringBefore("/").substringBefore("?").trim()
        if (tag.isEmpty() || parseVersion(tag) == null) return null
        return tag
    }

    private fun unescapeJson(raw: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (raw[i + 1]) {
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    '"' -> out.append('"')
                    '\\' -> out.append('\\')
                    '/' -> out.append('/')
                    'u' -> {
                        val hex = raw.substring(
                            i + 2, minOf(i + 6, raw.length),
                        )
                        hex.toIntOrNull(16)?.let { out.append(it.toChar()) }
                        i += 4
                    }
                    else -> out.append(raw[i + 1])
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString().trim()
    }
}

class OtaUpdater(private val context: Context) {

    private fun open(url: String, followRedirects: Boolean = true): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 20_000
        connection.instanceFollowRedirects = followRedirects
        connection.setRequestProperty("User-Agent", "FiberDeck/${BuildConfig.VERSION_NAME}")
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        return connection
    }

    suspend fun check(): OtaCheckResult = withContext(Dispatchers.IO) {
        val current = BuildConfig.VERSION_NAME
        try {
            val connection = open(OtaConfig.apiLatestUrl())
            val code = connection.responseCode
            when {
                code == 200 -> {
                    val json = connection.inputStream.bufferedReader()
                        .use { it.readText() }
                    val release = OtaLogic.parseReleaseJson(json)
                        ?: return@withContext OtaCheckResult.Failed(
                            "GitHub answered, but the latest release could " +
                                "not be read. FiberDeck cannot confirm " +
                                "whether an update exists.",
                        )
                    resultFor(current, release)
                }
                code == 403 || code == 429 -> checkViaRedirect(current)
                code == 404 -> OtaCheckResult.Failed(
                    "No FiberDeck release found on GitHub yet " +
                        "(${OtaConfig.GITHUB_REPO}). Updates will appear " +
                        "here once the first release is published; until " +
                        "then FiberDeck cannot confirm you are up to date.",
                )
                else -> OtaCheckResult.Failed(
                    "Update check failed: GitHub answered HTTP $code. " +
                        "FiberDeck cannot confirm whether an update exists.",
                )
            }
        } catch (e: IOException) {
            OtaCheckResult.Failed(
                "Update check failed: ${e.message ?: "network error"}. " +
                    "Check the internet connection and try again — " +
                    "FiberDeck cannot confirm whether an update exists.",
            )
        }
    }

    /** Rate-limit fallback: read the tag off the web redirect. */
    private fun checkViaRedirect(current: String): OtaCheckResult {
        return try {
            val connection = open(OtaConfig.webLatestUrl(), followRedirects = false)
            val code = connection.responseCode
            val location = connection.getHeaderField("Location")
            val tag = OtaLogic.tagFromRedirect(location)
            when {
                code in 300..399 && tag != null -> {
                    val version = tag.removePrefix("v").removePrefix("V")
                    resultFor(
                        current,
                        OtaLogic.ReleaseInfo(
                            tag = tag,
                            version = version,
                            apkUrl = OtaConfig.assetDownloadUrl(tag),
                            apkSizeBytes = null,
                            notes = null,
                        ),
                    )
                }
                code == 404 -> OtaCheckResult.Failed(
                    "No FiberDeck release found on GitHub yet " +
                        "(${OtaConfig.GITHUB_REPO}).",
                )
                else -> OtaCheckResult.Failed(
                    "Update check was rate-limited by GitHub and the " +
                        "fallback could not read the latest release " +
                        "(HTTP $code). Try again in a while.",
                )
            }
        } catch (e: IOException) {
            OtaCheckResult.Failed(
                "Update check was rate-limited by GitHub and the " +
                    "fallback failed (${e.message ?: "network error"}).",
            )
        }
    }

    private fun resultFor(current: String, release: OtaLogic.ReleaseInfo): OtaCheckResult {
        if (!OtaLogic.isUpdateAvailable(current, release.version)) {
            return OtaCheckResult.UpToDate(current, release.version)
        }
        val apkUrl = release.apkUrl ?: return OtaCheckResult.Failed(
            "FiberDeck ${release.version} is released, but its APK asset " +
                "(${OtaConfig.assetName(release.version)}) was not found " +
                "in the release, so it cannot be installed from here.",
        )
        return OtaCheckResult.UpdateAvailable(
            currentVersion = current,
            latestVersion = release.version,
            apkUrl = apkUrl,
            apkSizeBytes = release.apkSizeBytes,
            releaseNotes = release.notes,
        )
    }

    /**
     * Downloads the APK into app cache with progress (0..1, or null
     * when the server gives no length). Returns the file. The caller
     * then calls [installIntent] after the install-permission check.
     */
    suspend fun download(
        update: OtaCheckResult.UpdateAvailable,
        onProgress: (Float?) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, OtaConfig.assetName(update.latestVersion))
        val temp = File(dir, target.name + ".part")
        val connection = open(update.apkUrl)
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("Download failed: server answered HTTP $code.")
            }
            val total = connection.contentLengthLong.takeIf { it > 0 }
                ?: update.apkSizeBytes
            var moved = 0L
            connection.inputStream.use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        moved += read
                        onProgress(total?.let { (moved.toFloat() / it).coerceIn(0f, 1f) })
                    }
                }
            }
            if (total != null && moved < total) {
                throw IOException(
                    "Download stopped early ($moved of $total bytes). Try again.",
                )
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            target
        } catch (e: Exception) {
            temp.delete()
            throw e
        } finally {
            connection.disconnect()
        }
    }

    /** True when Android will let FiberDeck hand APKs to the installer. */
    fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()

    /** Settings page where the user grants "install unknown apps". */
    fun installPermissionIntent(): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun installIntent(apk: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apk,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}

package app.fiberdeck.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * One-tap "Send to Muse": Android share sheet with the full redacted
 * report as text plus a .txt file attachment. FiberDeck has no
 * server and no token — the user picks where it goes (chat app,
 * mail, …). Nothing is uploaded by the app itself.
 */
object ShareReport {

    fun send(context: Context, report: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "FiberDeck report")
            putExtra(Intent.EXTRA_TEXT, report)
            runCatching {
                val dir = File(context.cacheDir, "reports").apply { mkdirs() }
                val file = File(dir, "fiberdeck-report.txt")
                file.writeText(report)
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file,
                )
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        context.startActivity(
            Intent.createChooser(intent, "Send FiberDeck report to Muse"),
        )
    }
}

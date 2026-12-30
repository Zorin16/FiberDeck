package app.fiberdeck.data

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.File
import java.io.FileOutputStream

/**
 * Wi-Fi QR rendering + sharing (Batch 3). The QR encodes the SSID and
 * password (that is its purpose), so it is only built when the user
 * explicitly opens the QR dialog, kept in memory / app cache for the
 * share sheet, and never logged. ZXing core is the one added
 * dependency; R8 strips everything except the QR writer path.
 */
object QrShare {

    /** Renders [payload] as a square black-on-white QR bitmap. */
    fun renderQr(payload: String, sizePx: Int = 720): Bitmap? = runCatching {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 2,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        val matrix = QRCodeWriter().encode(
            payload, BarcodeFormat.QR_CODE, sizePx, sizePx, hints,
        )
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        for (x in 0 until sizePx) {
            for (y in 0 until sizePx) {
                bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
            }
        }
        bitmap
    }.getOrNull()

    /**
     * Shares the QR image through the Android share sheet. The PNG
     * lives in app cache (FileProvider) and contains the encoded
     * password — the dialog warns about exactly that before sharing.
     */
    fun shareQrImage(context: Context, bitmap: Bitmap, ssid: String): Boolean =
        runCatching {
            val dir = File(context.cacheDir, "qr").apply { mkdirs() }
            // One rolling file: no growing pile of password-bearing PNGs.
            val file = File(dir, "wifi-qr.png")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            val uri = FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", file,
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Wi-Fi QR code for $ssid")
                putExtra(
                    Intent.EXTRA_TEXT,
                    "Scan to join Wi-Fi \"$ssid\". Anyone with this " +
                        "image can join the network.",
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(intent, "Share Wi-Fi QR code")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        }.getOrDefault(false)
}

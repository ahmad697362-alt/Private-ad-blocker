package app.pwhs.blockads.ui.browser.download

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.JavascriptInterface
import android.widget.Toast
import app.pwhs.blockads.R
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Saves blob: and data: downloads, which DownloadManager cannot fetch.
 * The page can only trigger a save with a one-time token that the app handed to its own script,
 * so a website cannot drop files into Downloads by itself.
 */
class BlobDownloadBridge(context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pending = ConcurrentHashMap<String, String>()

    fun expect(fileName: String): String {
        val token = UUID.randomUUID().toString()
        pending[token] = fileName
        return token
    }

    @JavascriptInterface
    fun saveDataUrl(token: String, dataUrl: String) {
        val fileName = pending.remove(token) ?: return
        writeDataUrl(dataUrl, fileName)
    }

    @JavascriptInterface
    fun fail(token: String) {
        val fileName = pending.remove(token) ?: return
        toast(appContext.getString(R.string.browser_download_failed, fileName))
    }

    fun saveDataUrlAsync(dataUrl: String, fileName: String) {
        Thread { writeDataUrl(dataUrl, fileName) }.start()
    }

    private fun writeDataUrl(dataUrl: String, fileName: String) {
        val result = runCatching {
            val comma = dataUrl.indexOf(',')
            require(dataUrl.startsWith("data:") && comma > 0) { "Not a data URL" }
            val header = dataUrl.substring(5, comma)
            val payload = dataUrl.substring(comma + 1)
            val bytes = if (header.endsWith(";base64")) {
                Base64.decode(payload, Base64.DEFAULT)
            } else {
                Uri.decode(payload).toByteArray()
            }
            val mimeType = header.substringBefore(';').ifBlank { "application/octet-stream" }
            DownloadsWriter.save(appContext, fileName, mimeType, bytes)
        }
        result.onFailure { Timber.e(it, "Saving download failed") }
        toast(
            if (result.isSuccess) {
                appContext.getString(R.string.browser_download_saved, fileName)
            } else {
                appContext.getString(R.string.browser_download_failed, fileName)
            }
        )
    }

    private fun toast(message: String) {
        mainHandler.post { Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show() }
    }

    companion object {
        const val JS_NAME = "__saafDownload"
    }
}

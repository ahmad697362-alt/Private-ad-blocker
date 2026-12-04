package app.pwhs.blockads.ui.browser.download

import android.app.DownloadManager
import android.content.Context
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.Toast
import androidx.core.net.toUri
import app.pwhs.blockads.R
import app.pwhs.blockads.ui.browser.extractFileName
import org.json.JSONObject
import timber.log.Timber

/** Sends every download from the browser straight to the Downloads folder. */
class BrowserDownloader(private val blobBridge: BlobDownloadBridge) {

    fun start(
        webView: WebView,
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        val context = webView.context
        val fileName = extractFileName(url, contentDisposition, mimeType)
        val referer = webView.url
        val begin: () -> Unit = {
            when {
                url.startsWith("blob:") -> fetchBlob(webView, url, fileName)
                url.startsWith("data:") -> blobBridge.saveDataUrlAsync(url, fileName)
                else -> enqueue(context, url, fileName, userAgent, mimeType, referer)
            }
        }
        val host = context.findStoragePermissionHost()
        if (host != null) host.withStoragePermission(begin) else begin()
    }

    private fun enqueue(
        context: Context,
        url: String,
        fileName: String,
        userAgent: String?,
        mimeType: String?,
        referer: String?
    ) {
        val appContext = context.applicationContext
        try {
            val request = DownloadManager.Request(url.toUri()).apply {
                setTitle(fileName)
                setDescription(appContext.getString(R.string.browser_download_desc, fileName))
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                if (!mimeType.isNullOrBlank()) setMimeType(mimeType)
                if (!userAgent.isNullOrBlank()) addRequestHeader("User-Agent", userAgent)
                if (!referer.isNullOrBlank()) addRequestHeader("Referer", referer)
                val cookie = CookieManager.getInstance().getCookie(url)
                if (!cookie.isNullOrBlank()) addRequestHeader("Cookie", cookie)
            }
            val manager = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val downloadId = manager.enqueue(request)
            // The browser shows a progress card for this download (see DownloadProgressBanner).
            DownloadTracker.track(appContext, downloadId, fileName)
        } catch (e: Exception) {
            Timber.e(e, "DownloadManager failed for url: %s", url)
            toast(appContext, appContext.getString(R.string.browser_download_failed, fileName))
        }
    }

    private fun fetchBlob(webView: WebView, blobUrl: String, fileName: String) {
        val token = blobBridge.expect(fileName)
        val bridge = BlobDownloadBridge.JS_NAME
        val script = """
            (function() {
                var token = ${JSONObject.quote(token)};
                var xhr = new XMLHttpRequest();
                xhr.open('GET', ${JSONObject.quote(blobUrl)}, true);
                xhr.responseType = 'blob';
                xhr.onload = function() {
                    if (xhr.status !== 200 && xhr.status !== 0) { $bridge.fail(token); return; }
                    var reader = new FileReader();
                    reader.onloadend = function() { $bridge.saveDataUrl(token, reader.result); };
                    reader.readAsDataURL(xhr.response);
                };
                xhr.onerror = function() { $bridge.fail(token); };
                xhr.send();
            })();
        """.trimIndent()
        webView.evaluateJavascript(script, null)
        toast(webView.context.applicationContext, webView.context.getString(R.string.browser_download_started, fileName))
    }

    private fun toast(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}

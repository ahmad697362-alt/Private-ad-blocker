package app.pwhs.blockads.update

import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import app.pwhs.blockads.BuildConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File
import java.lang.ref.WeakReference

/**
 * Asks the Saaf update panel (see [UpdateConfig]: update.json of the latest GitHub release) which version is current.
 * A popup is shown only when the panel's versionCode is higher than the installed one,
 * so phones that already updated are never bothered again.
 */
class PanelUpdateController(
    private val context: Context,
    private val httpClient: HttpClient,
    private val prefs: UpdatePreferencesStore,
) : AppUpdateController {

    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    override val state: StateFlow<UpdateState> = _state.asStateFlow()
    override val supportsInAppUpdate: Boolean = true
    override val supportsChannelSelection: Boolean = false

    private var lastReleasePageUrl: String = ""

    // The download is owned by the system DownloadManager and watched from here, not from a screen,
    // so it keeps going while the user uses the app (or leaves it) and resumes after a bad network.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloadPrefs = context.getSharedPreferences(DOWNLOAD_PREFS, Context.MODE_PRIVATE)
    private val checkPrefs = context.getSharedPreferences(CHECK_PREFS, Context.MODE_PRIVATE)
    private var watchJob: Job? = null
    @Volatile
    private var backgroundMode = false
    private var activityRef: WeakReference<Activity>? = null
    @Volatile
    private var lastCheckFinishedAt = 0L

    override suspend fun checkForUpdate(channel: UpdateChannel, manual: Boolean) {
        if (!UpdateConfig.isConfigured) {
            _state.value = if (manual) {
                UpdateState.Error("The update server is not set up yet")
            } else {
                UpdateState.Idle
            }
            return
        }
        // An update that is downloading or ready to install is never interrupted by a new check.
        if (updateInProgress()) return
        // The app asks at process start and again when the screen opens; do not ask twice in a row.
        if (!manual && lastCheckFinishedAt != 0L &&
            System.currentTimeMillis() - lastCheckFinishedAt < RECHECK_GAP_MS
        ) return

        // Show the popup at once from what the last check found; the network is asked again below.
        // Without this the popup would wait for the (slow) request to GitHub on every app start.
        val cached: PanelRelease? = if (manual) null else readCachedRelease()
        val shownFromCache = cached != null && applyRelease(cached, manual = false)
        if (!shownFromCache) _state.value = UpdateState.Checking

        var body: String? = null
        val release: PanelRelease? = runCatching {
            withContext<PanelRelease?>(Dispatchers.IO) {
                val response = httpClient.get(UpdateConfig.UPDATE_API_URL) {
                    header(HttpHeaders.Accept, "application/json")
                    header(HttpHeaders.UserAgent, "Saaf-Android/${BuildConfig.VERSION_NAME}")
                }
                // 404 = no release has been published yet.
                if (response.status.value == 404) return@withContext null
                if (!response.status.isSuccess()) {
                    error("Update server returned HTTP ${response.status.value}")
                }
                val text = response.bodyAsText()
                body = text
                parseRelease(text)
            }
        }.getOrElse { error ->
            Timber.w(error, "Update check failed")
            if (updateInProgress()) return
            if (!shownFromCache) {
                _state.value = if (manual) {
                    UpdateState.Error(error.message ?: "Unable to check for updates")
                } else {
                    UpdateState.Idle
                }
            }
            return
        }

        writeCachedRelease(body)
        lastCheckFinishedAt = System.currentTimeMillis()
        scope.launch { runCatching { prefs.setLastUpdateCheckMs(System.currentTimeMillis()) } }

        if (updateInProgress()) return
        applyRelease(release, manual)
    }

    private fun updateInProgress(): Boolean {
        val current = _state.value
        return current is UpdateState.Downloading || current is UpdateState.Downloaded
    }

    /**
     * Turns a release into the state to show. Returns true when the "update available" popup is
     * the result.
     */
    private suspend fun applyRelease(release: PanelRelease?, manual: Boolean): Boolean {
        if (release == null) {
            _state.value = if (manual) UpdateState.UpToDate else UpdateState.Idle
            return false
        }

        if (release.versionCode <= installedVersionCode()) {
            _state.value = if (manual) UpdateState.UpToDate else UpdateState.Idle
            return false
        }

        val apk = pickApk(release)
        if (apk == null) {
            _state.value = if (manual) {
                UpdateState.Error("No compatible APK found for ${release.versionName}")
            } else {
                UpdateState.Idle
            }
            return false
        }

        val skipKey = release.versionCode.toString()
        if (!manual && !release.force && prefs.getSkippedUpdateVersion() == skipKey) {
            _state.value = UpdateState.Idle
            return false
        }

        lastReleasePageUrl = apk.url
        _state.value = UpdateState.Available(
            UpdateInfo(
                versionName = release.versionName.ifBlank { skipKey },
                tagName = skipKey,
                changelog = release.notes,
                downloadUrl = apk.url,
                assetName = "saaf-$skipKey.apk",
                assetSizeBytes = apk.size,
                // Fixed value so the same release found twice gives an equal state (no popup flicker).
                publishedAtMillis = 0L,
                isImmediate = release.force,
                releasePageUrl = apk.url,
            )
        )
        return true
    }

    private fun readCachedRelease(): PanelRelease? {
        val text = checkPrefs.getString(KEY_RELEASE_JSON, null) ?: return null
        return runCatching { parseRelease(text) }.getOrNull()
    }

    /** Remembers the last update.json (null = no release exists, forget the old one). */
    private fun writeCachedRelease(body: String?) {
        checkPrefs.edit().apply {
            if (body == null) remove(KEY_RELEASE_JSON) else putString(KEY_RELEASE_JSON, body)
        }.apply()
    }

    /** update.json is published with every release and holds exactly a [PanelRelease]. */
    private fun parseRelease(body: String): PanelRelease =
        json.decodeFromString<PanelRelease>(body)

    private fun installedVersionCode(): Long = runCatching {
        PackageInfoCompat.getLongVersionCode(
            context.packageManager.getPackageInfo(context.packageName, 0)
        )
    }.getOrDefault(0L)

    /** Prefers the build made for this phone's CPU, then the universal one. */
    private fun pickApk(release: PanelRelease): PanelApk? {
        for (abi in Build.SUPPORTED_ABIS) {
            release.apks[abi]?.let { return it }
        }
        return release.apks["universal"]
    }

    override suspend fun startUpdate(activity: Activity) {
        val current = _state.value
        if (current is UpdateState.Downloaded) {
            installApk(activity, File(current.filePath))
            return
        }
        val info = (current as? UpdateState.Available)?.info ?: return
        lastReleasePageUrl = info.releasePageUrl
        activityRef = WeakReference(activity)
        backgroundMode = false

        val dir = downloadDir()
        val target = File(dir, info.assetName)

        // 1. The file is already complete (an earlier download finished while the app was closed).
        if (info.assetSizeBytes > 0L && target.isFile && target.length() == info.assetSizeBytes) {
            clearStoredDownload()
            _state.value = UpdateState.Downloaded(target.absolutePath)
            installApk(activity, target)
            return
        }

        // 2. A download of this very version is still running: follow it instead of starting over.
        val storedId = storedDownloadId(info.tagName)
        if (storedId != null) {
            val snapshot = runCatching { queryDownload(storedId) }.getOrNull()
            if (snapshot != null && snapshot.isRunning()) {
                _state.value = UpdateState.Downloading(
                    progress = snapshot.progress(info.assetSizeBytes),
                    downloadedBytes = snapshot.downloadedBytes,
                    totalBytes = snapshot.totalOr(info.assetSizeBytes),
                )
                watchDownload(storedId, target, info.assetSizeBytes)
                return
            }
            runCatching { downloadManager().remove(storedId) }
            clearStoredDownload()
        }

        // 3. Fresh download by the system downloader.
        cleanupOldApks(dir)
        val enqueued = runCatching {
            val request = DownloadManager.Request(info.downloadUrl.toUri()).apply {
                setTitle("Saaf ${info.versionName}")
                setDescription("Saaf update")
                setMimeType("application/vnd.android.package-archive")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setAllowedOverMetered(true)
                setAllowedOverRoaming(true)
                addRequestHeader("User-Agent", "Saaf-Android/${BuildConfig.VERSION_NAME}")
                setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, info.assetName)
            }
            downloadManager().enqueue(request)
        }
        val id = enqueued.getOrNull()
        if (id == null) {
            Timber.w(enqueued.exceptionOrNull(), "System downloader unavailable, downloading inside the app")
            downloadInsideApp(activity, info)
            return
        }
        storeDownload(id, info.tagName)
        _state.value = UpdateState.Downloading(
            progress = 0f,
            downloadedBytes = 0L,
            totalBytes = info.assetSizeBytes,
        )
        watchDownload(id, target, info.assetSizeBytes)
    }

    /** Follows a DownloadManager download until it finishes, fails or is removed by the user. */
    private fun watchDownload(id: Long, target: File, expectedSize: Long) {
        watchJob?.cancel()
        watchJob = scope.launch {
            while (true) {
                val result = runCatching { queryDownload(id) }
                if (result.isFailure) {
                    delay(POLL_MS)
                    continue
                }
                val snapshot = result.getOrNull()
                if (snapshot == null) {
                    // Removed from the notification or the system Downloads list.
                    clearStoredDownload()
                    _state.value = UpdateState.Idle
                    return@launch
                }
                when (snapshot.status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        clearStoredDownload()
                        val file = snapshot.localPath?.let { File(it) }?.takeIf { it.isFile } ?: target
                        _state.value = UpdateState.Downloaded(file.absolutePath)
                        if (!backgroundMode) {
                            // The user waited on the progress dialog: open the installer right away.
                            activityRef?.get()?.let { activity ->
                                activity.runOnUiThread { installApk(activity, file) }
                            }
                        }
                        return@launch
                    }
                    DownloadManager.STATUS_FAILED -> {
                        clearStoredDownload()
                        _state.value = UpdateState.Error("Download failed (code ${snapshot.reason})")
                        return@launch
                    }
                    else -> {
                        if (!backgroundMode) {
                            _state.value = UpdateState.Downloading(
                                progress = snapshot.progress(expectedSize),
                                downloadedBytes = snapshot.downloadedBytes,
                                totalBytes = snapshot.totalOr(expectedSize),
                            )
                        }
                    }
                }
                delay(POLL_MS)
            }
        }
    }

    /**
     * Fallback when the system downloader cannot be used. Uses its own client: the shared one gives
     * every request only 60 seconds, which is too short for an APK on a slow connection.
     */
    private suspend fun downloadInsideApp(activity: Activity, info: UpdateInfo) {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        cleanupOldApks(updatesDir)
        val targetFile = File(updatesDir, info.assetName)
        val client = HttpClient(CIO) {
            install(HttpTimeout) {
                requestTimeoutMillis = Long.MAX_VALUE
                connectTimeoutMillis = 30_000
                socketTimeoutMillis = 120_000
            }
        }

        runCatching {
            withContext(Dispatchers.IO) {
                client.prepareGet(info.downloadUrl) {
                    header(HttpHeaders.UserAgent, "Saaf-Android/${BuildConfig.VERSION_NAME}")
                }.execute { response ->
                    if (!response.status.isSuccess()) {
                        error("Download failed with HTTP ${response.status.value}")
                    }
                    val totalBytes = response.contentLength() ?: info.assetSizeBytes
                    val channel = response.bodyAsChannel()
                    val buffer = ByteArray(64 * 1024)
                    var downloaded = 0L

                    targetFile.outputStream().use { output ->
                        while (!channel.isClosedForRead) {
                            val bytesRead = channel.readAvailable(buffer)
                            if (bytesRead <= 0) break
                            output.write(buffer, 0, bytesRead)
                            downloaded += bytesRead
                            val progress = if (totalBytes > 0L) {
                                (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                            } else {
                                0f
                            }
                            if (!backgroundMode) {
                                _state.value = UpdateState.Downloading(
                                    progress = progress,
                                    downloadedBytes = downloaded,
                                    totalBytes = totalBytes,
                                )
                            }
                        }
                    }
                }
            }
        }.onSuccess {
            _state.value = UpdateState.Downloaded(targetFile.absolutePath)
            if (!backgroundMode) installApk(activity, targetFile)
        }.onFailure { error ->
            Timber.e(error, "APK download failed")
            targetFile.delete()
            _state.value = UpdateState.Error(error.message ?: "APK download failed")
        }
        client.close()
    }

    private fun downloadManager(): DownloadManager =
        context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    private fun downloadDir(): File =
        (context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(context.cacheDir, "updates"))
            .apply { mkdirs() }

    private data class DownloadSnapshot(
        val status: Int,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val reason: Int,
        val localPath: String?,
    ) {
        fun isRunning(): Boolean =
            status == DownloadManager.STATUS_PENDING ||
                status == DownloadManager.STATUS_RUNNING ||
                status == DownloadManager.STATUS_PAUSED

        fun totalOr(fallback: Long): Long = if (totalBytes > 0L) totalBytes else fallback

        fun progress(fallbackTotal: Long): Float {
            val total = totalOr(fallbackTotal)
            return if (total > 0L) (downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
        }
    }

    /** null = the system no longer knows this download (it was removed). */
    private fun queryDownload(id: Long): DownloadSnapshot? {
        val cursor = downloadManager().query(DownloadManager.Query().setFilterById(id)) ?: return null
        return cursor.use { c ->
            if (!c.moveToFirst()) {
                null
            } else {
                val localUri = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))
                DownloadSnapshot(
                    status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                    downloadedBytes = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                    totalBytes = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)),
                    reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)),
                    localPath = localUri?.let { runCatching { it.toUri().path }.getOrNull() },
                )
            }
        }
    }

    private fun storedDownloadId(tag: String): Long? {
        if (downloadPrefs.getString(KEY_TAG, null) != tag) return null
        val id = downloadPrefs.getLong(KEY_ID, -1L)
        return if (id >= 0L) id else null
    }

    private fun storeDownload(id: Long, tag: String) {
        downloadPrefs.edit().putLong(KEY_ID, id).putString(KEY_TAG, tag).apply()
    }

    private fun clearStoredDownload() {
        downloadPrefs.edit().clear().apply()
    }

    override fun completeUpdate() = Unit

    override suspend fun dismissUpdate(skipVersion: Boolean) {
        val current = _state.value
        if (current is UpdateState.Downloading) {
            // "Keep using the app": the download goes on, the dialog goes away.
            backgroundMode = true
        }
        if (skipVersion && current is UpdateState.Available) {
            prefs.setSkippedUpdateVersion(current.info.tagName)
        }
        _state.value = UpdateState.Idle
    }

    override fun resetState() {
        _state.value = UpdateState.Idle
    }

    private fun installApk(activity: Activity, file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                "package:${context.packageName}".toUri(),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { activity.startActivity(settingsIntent) }
            return
        }

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            activity.startActivity(installIntent)
        }.onFailure { error ->
            Timber.w(error, "Package installer unavailable, falling back to browser")
            if (lastReleasePageUrl.isNotBlank()) {
                runCatching {
                    activity.startActivity(
                        Intent(Intent.ACTION_VIEW, lastReleasePageUrl.toUri())
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }
    }

    private fun cleanupOldApks(dir: File) {
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(".apk")) {
                file.delete()
            }
        }
    }

    private companion object {
        const val DOWNLOAD_PREFS = "saaf_update_download"
        const val CHECK_PREFS = "saaf_update_check"
        const val KEY_RELEASE_JSON = "release_json"
        const val KEY_ID = "download_id"
        const val KEY_TAG = "download_tag"
        const val POLL_MS = 500L
        const val RECHECK_GAP_MS = 30_000L
    }
}

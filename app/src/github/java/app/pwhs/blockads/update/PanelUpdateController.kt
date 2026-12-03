package app.pwhs.blockads.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import app.pwhs.blockads.BuildConfig
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import timber.log.Timber
import java.io.File

/**
 * Asks the Saaf update panel (see [UpdateConfig], stored in Firestore) which version is current.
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

    override suspend fun checkForUpdate(channel: UpdateChannel, manual: Boolean) {
        if (!UpdateConfig.isConfigured) {
            _state.value = if (manual) {
                UpdateState.Error("The update server is not set up yet")
            } else {
                UpdateState.Idle
            }
            return
        }

        _state.value = UpdateState.Checking
        val release: PanelRelease? = runCatching {
            withContext<PanelRelease?>(Dispatchers.IO) {
                val response = httpClient.get(UpdateConfig.UPDATE_API_URL) {
                    header(HttpHeaders.Accept, "application/json")
                    header(HttpHeaders.UserAgent, "Saaf-Android/${BuildConfig.VERSION_NAME}")
                }
                // 404 = nothing is published (or the popup was switched off in the panel).
                if (response.status.value == 404) return@withContext null
                if (!response.status.isSuccess()) {
                    error("Update server returned HTTP ${response.status.value}")
                }
                parseRelease(response.bodyAsText())
            }
        }.getOrElse { error ->
            Timber.w(error, "Update check failed")
            _state.value = if (manual) {
                UpdateState.Error(error.message ?: "Unable to check for updates")
            } else {
                UpdateState.Idle
            }
            return
        }

        prefs.setLastUpdateCheckMs(System.currentTimeMillis())

        if (release == null) {
            _state.value = if (manual) UpdateState.UpToDate else UpdateState.Idle
            return
        }

        if (release.versionCode <= installedVersionCode()) {
            _state.value = if (manual) UpdateState.UpToDate else UpdateState.Idle
            return
        }

        val apk = pickApk(release)
        if (apk == null) {
            _state.value = if (manual) {
                UpdateState.Error("No compatible APK found for ${release.versionName}")
            } else {
                UpdateState.Idle
            }
            return
        }

        val skipKey = release.versionCode.toString()
        if (!manual && !release.force && prefs.getSkippedUpdateVersion() == skipKey) {
            _state.value = UpdateState.Idle
            return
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
                publishedAtMillis = System.currentTimeMillis(),
                isImmediate = release.force,
                releasePageUrl = apk.url,
            )
        )
    }

    /**
     * Firestore's REST answer looks like {"fields":{"json":{"stringValue":"{...release...}"}}}.
     * The release itself is the JSON text inside "json".
     */
    private fun parseRelease(body: String): PanelRelease {
        val text = json.parseToJsonElement(body).jsonObject["fields"]?.jsonObject
            ?.get("json")?.jsonObject
            ?.get("stringValue")?.jsonPrimitive?.content
            ?: error("The update data is incomplete")
        return json.decodeFromString<PanelRelease>(text)
    }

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

        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        cleanupOldApks(updatesDir)
        val targetFile = File(updatesDir, info.assetName)

        runCatching {
            withContext(Dispatchers.IO) {
                httpClient.prepareGet(info.downloadUrl) {
                    header(HttpHeaders.UserAgent, "Saaf-Android/${BuildConfig.VERSION_NAME}")
                }.execute { response ->
                    if (!response.status.isSuccess()) {
                        error("Download failed with HTTP ${response.status.value}")
                    }
                    val totalBytes = response.contentLength() ?: info.assetSizeBytes
                    val channel = response.bodyAsChannel()
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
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
                            _state.value = UpdateState.Downloading(
                                progress = progress,
                                downloadedBytes = downloaded,
                                totalBytes = totalBytes,
                            )
                        }
                    }
                }
            }
        }.onSuccess {
            _state.value = UpdateState.Downloaded(targetFile.absolutePath)
            installApk(activity, targetFile)
        }.onFailure { error ->
            Timber.e(error, "APK download failed")
            targetFile.delete()
            _state.value = UpdateState.Error(error.message ?: "APK download failed")
        }
    }

    override fun completeUpdate() = Unit

    override suspend fun dismissUpdate(skipVersion: Boolean) {
        val current = _state.value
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
}

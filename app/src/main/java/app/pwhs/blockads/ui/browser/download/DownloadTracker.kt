package app.pwhs.blockads.ui.browser.download

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap

enum class DownloadPhase { Running, Done, Failed }

/** One download as the browser shows it: name, how far it is and how fast it goes. */
data class DownloadItem(
    val id: Long,
    val name: String,
    val phase: DownloadPhase = DownloadPhase.Running,
    val downloadedBytes: Long = 0L,
    /** -1 when the server did not say how big the file is. */
    val totalBytes: Long = -1L,
    val bytesPerSecond: Long = 0L,
    /** True while the system downloader waits for a network or a retry. */
    val waiting: Boolean = false,
) {
    /** 0..1, or -1 when the size is unknown. */
    val progress: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else -1f
}

/**
 * Watches the downloads the browser started with the system DownloadManager and publishes their
 * progress, so the browser can show a progress card like Chrome does, even when the phone hides the
 * system download notification.
 */
object DownloadTracker {

    private const val POLL_MS = 600L
    private const val RESULT_VISIBLE_MS = 8_000L

    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items: StateFlow<List<DownloadItem>> = _items.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val lastSample = ConcurrentHashMap<Long, Pair<Long, Long>>() // id -> (bytes, uptime ms)
    private var pollJob: Job? = null

    @Synchronized
    fun track(context: Context, id: Long, name: String) {
        val app = context.applicationContext
        _items.update { list -> list.filterNot { it.id == id } + DownloadItem(id = id, name = name) }
        if (pollJob?.isActive != true) {
            pollJob = scope.launch { pollLoop(app) }
        }
        wake.trySend(Unit)
    }

    fun cancel(context: Context, id: Long) {
        runCatching { manager(context).remove(id) }
            .onFailure { Timber.w(it, "Could not cancel download %d", id) }
        lastSample.remove(id)
        dismiss(id)
    }

    fun dismiss(id: Long) {
        _items.update { list -> list.filterNot { it.id == id } }
    }

    /** Opens the finished file; falls back to the system Downloads list. */
    fun open(context: Context, id: Long) {
        val app = context.applicationContext
        val opened = runCatching {
            val manager = manager(app)
            val uri = manager.getUriForDownloadedFile(id) ?: error("no uri")
            val mime = manager.getMimeTypeForDownloadedFile(id) ?: "*/*"
            val view = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            app.startActivity(view)
        }.isSuccess
        if (!opened) {
            runCatching {
                app.startActivity(
                    Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        dismiss(id)
    }

    private fun manager(context: Context): DownloadManager =
        context.applicationContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    private suspend fun pollLoop(context: Context) {
        val manager = manager(context)
        while (true) {
            val running = _items.value.filter { it.phase == DownloadPhase.Running }
            if (running.isEmpty()) {
                // Nothing to watch: sleep until the next download is added.
                wake.receive()
                continue
            }
            runCatching { refresh(manager, running) }
                .onFailure { Timber.w(it, "Download progress query failed") }
            delay(POLL_MS)
        }
    }

    private fun refresh(manager: DownloadManager, running: List<DownloadItem>) {
        val ids = running.map { it.id }.toLongArray()
        val now = SystemClock.elapsedRealtime()
        val found = HashMap<Long, DownloadItem>()

        manager.query(DownloadManager.Query().setFilterById(*ids))?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val statusCol = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            val doneCol = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val totalCol = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val old = running.firstOrNull { it.id == id } ?: continue
                val status = cursor.getInt(statusCol)
                val downloaded = cursor.getLong(doneCol).coerceAtLeast(0L)
                val total = cursor.getLong(totalCol)

                val phase = when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> DownloadPhase.Done
                    DownloadManager.STATUS_FAILED -> DownloadPhase.Failed
                    else -> DownloadPhase.Running
                }

                var speed = old.bytesPerSecond
                val previous = lastSample[id]
                if (previous != null && now > previous.second && phase == DownloadPhase.Running) {
                    val instant = (downloaded - previous.first).coerceAtLeast(0L) * 1000L / (now - previous.second)
                    // Smooth the number so it does not jump around.
                    speed = if (old.bytesPerSecond > 0L) (old.bytesPerSecond * 6 + instant * 4) / 10 else instant
                }
                lastSample[id] = downloaded to now

                found[id] = old.copy(
                    phase = phase,
                    downloadedBytes = if (phase == DownloadPhase.Done && total > 0L) total else downloaded,
                    totalBytes = total,
                    bytesPerSecond = if (phase == DownloadPhase.Running) speed else 0L,
                    waiting = status == DownloadManager.STATUS_PAUSED || status == DownloadManager.STATUS_PENDING,
                )
            }
        }

        val finished = found.values.filter { it.phase != DownloadPhase.Running }.map { it.id }
        // A download missing from the query was removed by the user (for example from the notification).
        val gone = ids.filter { it !in found.keys }.toSet()

        _items.update { list ->
            list.mapNotNull { item ->
                when {
                    item.id in gone -> null
                    else -> found[item.id] ?: item
                }
            }
        }
        gone.forEach { lastSample.remove(it) }
        finished.forEach { id ->
            lastSample.remove(id)
            scope.launch {
                delay(RESULT_VISIBLE_MS)
                dismiss(id)
            }
        }
    }
}

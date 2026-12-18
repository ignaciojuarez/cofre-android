package com.ignacio.cofre.ui.downloads

import android.net.ConnectivityManager
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ignacio.cofre.AppGraph
import com.ignacio.cofre.kit.downloads.DownloadItem
import com.ignacio.cofre.kit.downloads.DownloadProgress
import com.ignacio.cofre.kit.downloads.DownloadQueue
import com.ignacio.cofre.kit.downloads.DownloadSummary
import com.ignacio.cofre.work
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A mod, pack or modpack install that downloads through its own staged queue (so a failure rolls back), shown here
 * beside the global queue. [progress] is null while it waits its turn (the folder's lock) or plans.
 */
@Immutable
data class InstallActivity(val id: String, val title: String, val progress: DownloadProgress? = null) {
    val queued: Boolean get() = progress == null || progress.items.isEmpty()
    val fraction: Float? get() = progress?.takeIf { it.totalBytes > 0 }?.let { (it.bytes.toFloat() / it.totalBytes).coerceIn(0f, 1f) }
}

/**
 * The download queue as screen state: the Play strip and the Downloads sheet. Running happens in the app scope;
 * pausing cancels that run (the queue keeps partial files and resumes them).
 */
class Downloads(private val graph: AppGraph) {
    private val queue: DownloadQueue get() = graph.downloads

    var summary by mutableStateOf(DownloadSummary(emptyList()))
        private set
    var bytesPerSecond by mutableStateOf(0L)
        private set
    var running by mutableStateOf(false)
        private set
    /** Big downloads waiting on mobile data that the user hasn't answered yet. */
    var asking by mutableStateOf<List<DownloadItem>>(emptyList())
        private set
    var error by mutableStateOf<String?>(null)
    /** Installs in progress or waiting, newest last. */
    var installs by mutableStateOf<List<InstallActivity>>(emptyList())
        private set
    private val installLock = Any()
    private var job: Job? = null

    init {
        graph.scope.launch {
            queue.progress.collect { progress ->
                summary = DownloadSummary(progress.items)
                bytesPerSecond = progress.bytesPerSecond
            }
        }
        // Files left queued when Cofre last closed carry on, as they would have.
        if (graph.autoStartDownloads && queue.progress.value.items.any { it.state == DownloadItem.State.Queued }) start()
    }

    fun metered(): Boolean =
        !graph.settings.value.allowMetered &&
            graph.context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true

    fun start() {
        if (job?.isActive == true) return
        // A paused run may still be unwinding and holding the queue; the next run waits for it.
        val paused = job
        running = true
        error = null
        job = graph.work({ error = it; running = false }) {
            paused?.join()
            val result = withContext(graph.io) { queue.run(metered()) }
            if (result is DownloadQueue.Result.NeedsMeteredApproval) {
                asking = summary.items.filter { it.id in result.ids }
            }
            running = false
        }
    }

    fun pause() {
        job?.cancel()
        running = false
    }

    fun retry(id: String) {
        queue.retry(id)
        start()
    }

    fun cancel(id: String) = queue.cancel(id)

    /** "Download now" on mobile data. */
    fun allowMetered() {
        val ids = asking.map { it.id }
        asking = emptyList()
        pause()
        ids.forEach { queue.retry(it, allowMetered = true) }
        start()
    }

    /** "Wait for Wi-Fi": the ask doesn't come back for these. */
    fun waitForWifi() {
        asking = emptyList()
    }

    /** Shows (or moves along) install [id]; safe from any thread. */
    fun track(id: String, title: String, progress: DownloadProgress?) = synchronized(installLock) {
        val next = InstallActivity(id, title, progress)
        installs = if (installs.any { it.id == id }) installs.map { if (it.id == id) next else it } else installs + next
    }

    /** Install [id] finished, failed or was rolled back. */
    fun finish(id: String) = synchronized(installLock) {
        installs = installs.filterNot { it.id == id }
    }
}

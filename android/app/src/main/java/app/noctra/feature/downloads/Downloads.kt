package app.noctra.feature.downloads

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.noctra.NoctraApplication
import app.noctra.core.Chapter
import app.noctra.core.CoreException
import app.noctra.core.LibraryUpdateResult
import app.noctra.data.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** Where a chapter's download stands, for the details screen. */
sealed interface DownloadState {
    data object Queued : DownloadState
    data class Running(val done: Int, val total: Int) : DownloadState
    data object Failed : DownloadState
}

/**
 * Offline downloads. Chapters wait in a [DownloadQueue] that the user can see, reorder
 * and pause; one WorkManager worker takes them from the top, one at a time, so the
 * queue survives the app closing and is polite to sites. The core stores the files;
 * downloaded chapters open without a network.
 */
object Downloads {
    /** Unique work name of the queue worker. The old one-request-per-chapter chain used "downloads". */
    private const val WORK = "download-queue"
    private const val LEGACY_WORK = "downloads"
    private const val KEY_CHAPTER = "chapter"
    private const val MAX_ATTEMPTS = 3

    @Volatile private var queue: DownloadQueue? = null

    /** The app's download queue, loaded from disk on first use. */
    fun queue(context: Context): DownloadQueue =
        queue ?: synchronized(this) {
            queue ?: DownloadQueue(context.applicationContext.filesDir.resolve("download_queue.json")).also { queue = it }
        }

    /** Queues [chapters] of [mangaTitle]; with [wifiOnly] they wait for Wi-Fi whatever the global setting says. */
    fun enqueue(context: Context, mangaTitle: String, chapters: List<Chapter>, wifiOnly: Boolean = false): Int {
        val added = queue(context).add(
            chapters.filter { !it.downloaded }.map {
                QueuedDownload(it.id, it.mangaId, mangaTitle, it.title, wifiOnly = wifiOnly)
            },
        )
        start(context)
        return added
    }

    /**
     * Queues the new chapters a library update found for series being read, when the
     * user turned auto-download on. Returns how many were queued.
     */
    fun autoDownload(context: Context, result: LibraryUpdateResult): Int {
        val settings = (context.applicationContext as NoctraApplication).container.settings
        if (!settings.autoDownloadNew.value) return 0
        val titles = result.updates.associate { it.mangaId to it.title }
        val chapters = result.toDownload.filter { !it.downloaded }
        if (chapters.isEmpty()) return 0
        val wifiOnly = settings.autoDownloadOnlyOnWifi.value
        queue(context).add(
            chapters.map { QueuedDownload(it.id, it.mangaId, titles[it.mangaId].orEmpty(), it.title, wifiOnly = wifiOnly) },
        )
        start(context)
        return chapters.size
    }

    /** Removes every queued download of a series. */
    fun cancel(context: Context, mangaId: Long) = queue(context).removeSeries(mangaId)

    fun setPaused(context: Context, paused: Boolean) {
        queue(context).setPaused(paused)
        if (paused) DownloadNotification.cancel(context) else start(context)
    }

    /**
     * Makes sure a worker will run for what's waiting: right away on any network when
     * a chapter may use mobile data, else once Wi-Fi is back. Call after every change
     * that can add work (adding, resuming, retrying, turning Wi-Fi only off).
     */
    fun start(context: Context) {
        val queue = queue(context)
        val wifiOnly = (context.applicationContext as NoctraApplication).container.settings.downloadOnlyOnWifi.value
        if (queue.state.value.paused || queue.state.value.waiting.isEmpty()) return
        val network = when {
            queue.waitingForAnyNetwork(wifiOnly) -> NetworkType.CONNECTED
            else -> NetworkType.UNMETERED
        }
        val request = OneTimeWorkRequestBuilder<QueueWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(network)
                    .setRequiresStorageNotLow(true)
                    .build(),
            )
            .build()
        // Appending, not keeping: a worker that is just finishing could miss what was added.
        // Each worker drains the queue, so an extra one finds nothing and ends at once.
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** Queued, running and failed downloads of a series, by chapter id. Finished ones drop out. */
    fun states(context: Context, mangaId: Long): Flow<Map<Long, DownloadState>> {
        val queue = queue(context)
        return combine(queue.state, queue.progress) { state, progress ->
            buildMap {
                for (item in state.items) {
                    if (item.mangaId != mangaId) continue
                    put(
                        item.chapterId,
                        when {
                            item.failed -> DownloadState.Failed
                            progress?.chapterId == item.chapterId -> DownloadState.Running(progress.done, progress.total)
                            else -> DownloadState.Queued
                        },
                    )
                }
            }
        }.distinctUntilChanged()
    }

    internal fun onUnmeteredNetwork(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** Downloads chapters from the top of the queue until it's empty, paused or only waits for Wi-Fi. */
    class QueueWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            val container = (applicationContext as NoctraApplication).container
            val core = container.core
            val queue = queue(applicationContext)
            var retryLater = false
            try {
                while (!isStopped) {
                    val item = queue.next(onUnmeteredNetwork(applicationContext), container.settings.downloadOnlyOnWifi.value) ?: break
                    showProgress(item, null)
                    try {
                        val pages = core.chapterPages(item.chapterId)
                        queue.setProgress(DownloadProgress(item.chapterId, 0, pages.size))
                        var stopped = false
                        for ((i, page) in pages.withIndex()) {
                            // Paused, removed or another chapter moved above it: stop between pages.
                            // Saved pages are kept, so the chapter picks up where it left off.
                            if (isStopped || queue.next(onUnmeteredNetwork(applicationContext), container.settings.downloadOnlyOnWifi.value)?.chapterId != item.chapterId) {
                                stopped = true
                                break
                            }
                            core.downloadPage(item.chapterId, page)
                            queue.setProgress(DownloadProgress(item.chapterId, i + 1, pages.size))
                            showProgress(item, DownloadProgress(item.chapterId, i + 1, pages.size))
                        }
                        if (!stopped) {
                            core.finishDownload(item.chapterId, pages)
                            queue.finished(item.chapterId)
                        }
                    } catch (e: CoreException.Network) {
                        // Without a network every chapter would fail: wait for WorkManager to retry.
                        if (!queue.networkError(item.chapterId, e.userMessage(), MAX_ATTEMPTS)) {
                            retryLater = true
                            break
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        queue.markFailed(item.chapterId, e.userMessage())
                    } finally {
                        queue.setProgress(null)
                    }
                }
            } finally {
                DownloadNotification.cancel(applicationContext)
            }
            if (retryLater) return Result.retry()
            // Chapters left that need Wi-Fi: wait for it in a new worker.
            if (!isStopped) start(applicationContext)
            return Result.success()
        }

        private suspend fun showProgress(item: QueuedDownload, progress: DownloadProgress?) {
            val queue = queue(applicationContext)
            val notification = DownloadNotification.build(applicationContext, item, progress, queue.state.value.waiting.size)
            if (!DownloadNotification.allowed(applicationContext)) return
            // A foreground worker isn't cut off after ten minutes. Android 12+ refuses it when
            // the queue started in the background (auto-download): carry on without.
            runCatching {
                setForeground(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        ForegroundInfo(DownloadNotification.ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                    } else {
                        ForegroundInfo(DownloadNotification.ID, notification)
                    },
                )
            }.onFailure { DownloadNotification.show(applicationContext, notification) }
        }
    }

    /**
     * Requests queued by versions before the download queue, one per chapter. The first
     * one to run moves every chapter still waiting in the old chain into the queue.
     */
    @Deprecated("Kept so downloads queued before an update aren't lost")
    class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            val core = (applicationContext as NoctraApplication).container.core
            val work = WorkManager.getInstance(applicationContext)
            val waiting = runCatching { work.getWorkInfosForUniqueWork(LEGACY_WORK).get() }.getOrDefault(emptyList())
                .filter { !it.state.isFinished }
                .mapNotNull { info -> info.tags.firstNotNullOfOrNull { it.removePrefix("chapter:").takeIf { s -> s != it }?.toLongOrNull() } }
            val ids = (listOf(inputData.getLong(KEY_CHAPTER, -1)) + waiting).filter { it >= 0 }.distinct()
            val titles = mutableMapOf<Long, String>()
            val items = ids.mapNotNull { id ->
                runCatching {
                    val chapter = core.chapter(id)
                    if (chapter.downloaded) return@runCatching null
                    val title = titles.getOrPut(chapter.mangaId) {
                        runCatching { core.manga(chapter.mangaId).manga.title }.getOrDefault("")
                    }
                    QueuedDownload(chapter.id, chapter.mangaId, title, chapter.title)
                }.getOrNull()
            }
            queue(applicationContext).add(items)
            start(applicationContext)
            // Last: this cancels the old chain, this worker included.
            work.cancelUniqueWork(LEGACY_WORK)
            return Result.success()
        }
    }
}

package app.noctra.feature.downloads

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.noctra.NoctraApplication
import app.noctra.core.Chapter
import app.noctra.core.CoreException
import app.noctra.core.LibraryUpdateResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Where a chapter's download stands, for the details screen. */
sealed interface DownloadState {
    data object Queued : DownloadState
    data class Running(val done: Int, val total: Int) : DownloadState
    data object Failed : DownloadState
}

/**
 * Offline downloads. Chapters download one at a time through a single
 * WorkManager chain, so they survive the app closing and are polite to sites.
 * The core stores the files; downloaded chapters open without a network.
 */
object Downloads {
    private const val QUEUE = "downloads"
    private const val KEY_CHAPTER = "chapter"
    private const val KEY_DONE = "done"
    private const val KEY_TOTAL = "total"
    private const val KEY_FAILED = "failed"
    private const val TAG = "download"

    private fun chapterTag(id: Long) = "chapter:$id"
    private fun mangaTag(id: Long) = "manga:$id"

    /** Queues [chapters]; with [wifiOnly] they wait for Wi-Fi whatever the global setting says. */
    fun enqueue(context: Context, chapters: List<Chapter>, wifiOnly: Boolean = false) {
        val container = (context.applicationContext as NoctraApplication).container
        val waitForWifi = wifiOnly || container.settings.downloadOnlyOnWifi.value
        val work = WorkManager.getInstance(context)
        for (chapter in chapters.filter { !it.downloaded }) {
            val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setInputData(workDataOf(KEY_CHAPTER to chapter.id))
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(if (waitForWifi) NetworkType.UNMETERED else NetworkType.CONNECTED)
                        .setRequiresStorageNotLow(true)
                        .build(),
                )
                .addTag(TAG)
                .addTag(chapterTag(chapter.id))
                .addTag(mangaTag(chapter.mangaId))
                .build()
            work.enqueueUniqueWork(QUEUE, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }

    /**
     * Queues the new chapters a library update found for series being read, when the
     * user turned auto-download on. Returns how many were queued.
     */
    fun autoDownload(context: Context, result: LibraryUpdateResult): Int {
        val settings = (context.applicationContext as NoctraApplication).container.settings
        if (!settings.autoDownloadNew.value) return 0
        val chapters = result.toDownload.filter { !it.downloaded }
        if (chapters.isNotEmpty()) enqueue(context, chapters, wifiOnly = settings.autoDownloadOnlyOnWifi.value)
        return chapters.size
    }

    /** Cancels every queued download of a series. */
    fun cancel(context: Context, mangaId: Long) {
        WorkManager.getInstance(context).cancelAllWorkByTag(mangaTag(mangaId))
    }

    /** Pending and running downloads of a series, by chapter id. Finished ones drop out. */
    fun states(context: Context, mangaId: Long): Flow<Map<Long, DownloadState>> =
        WorkManager.getInstance(context).getWorkInfosByTagFlow(mangaTag(mangaId)).map { infos ->
            buildMap {
                for (info in infos) {
                    val id = info.tags.firstNotNullOfOrNull { it.removePrefix("chapter:").takeIf { s -> s != it }?.toLongOrNull() } ?: continue
                    val state = when (info.state) {
                        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> DownloadState.Queued
                        WorkInfo.State.RUNNING -> DownloadState.Running(info.progress.getInt(KEY_DONE, 0), info.progress.getInt(KEY_TOTAL, 0))
                        WorkInfo.State.SUCCEEDED -> if (info.outputData.getBoolean(KEY_FAILED, false)) DownloadState.Failed else null
                        WorkInfo.State.FAILED -> DownloadState.Failed
                        WorkInfo.State.CANCELLED -> null
                    }
                    if (state != null) put(id, state)
                }
            }
        }

    class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            val core = (applicationContext as NoctraApplication).container.core
            val chapterId = inputData.getLong(KEY_CHAPTER, -1)
            return try {
                val pages = core.chapterPages(chapterId)
                setProgress(workDataOf(KEY_DONE to 0, KEY_TOTAL to pages.size))
                pages.forEachIndexed { i, page ->
                    core.downloadPage(chapterId, page)
                    setProgress(workDataOf(KEY_DONE to i + 1, KEY_TOTAL to pages.size))
                }
                core.finishDownload(chapterId, pages)
                Result.success()
            } catch (e: CoreException.Network) {
                if (runAttemptCount < 3) Result.retry() else failed()
            } catch (e: Exception) {
                failed()
            }
        }

        // Reported as success so one bad chapter does not cancel the rest of the queue.
        private fun failed() = Result.success(workDataOf(KEY_FAILED to true))
    }
}

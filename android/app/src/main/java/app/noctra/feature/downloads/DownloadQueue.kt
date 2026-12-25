package app.noctra.feature.downloads

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** One chapter waiting in the download queue. */
@Serializable
data class QueuedDownload(
    val chapterId: Long,
    val mangaId: Long,
    val mangaTitle: String,
    val chapterTitle: String,
    /** Waits for Wi-Fi even when the global setting doesn't (auto-downloads). */
    val wifiOnly: Boolean = false,
    /** Gave up after errors; stays listed until retried or removed. */
    val failed: Boolean = false,
    val error: String? = null,
    /** Network errors in a row, so a flaky site gets a few tries before failing. */
    val attempts: Int = 0,
)

@Serializable
data class QueueState(
    val items: List<QueuedDownload> = emptyList(),
    val paused: Boolean = false,
) {
    val waiting: List<QueuedDownload> get() = items.filter { !it.failed }
    val failedCount: Int get() = items.count { it.failed }
}

/** Pages saved so far of the chapter being downloaded. */
data class DownloadProgress(val chapterId: Long, val done: Int, val total: Int)

/**
 * The ordered list of chapters to download, kept in [file] so it survives the app
 * closing. The worker takes chapters from the top; the downloads screen reorders,
 * pauses and edits it. Plain Kotlin, so it's tested on the JVM.
 */
class DownloadQueue(private val file: File?) {
    private val _state = MutableStateFlow(load())
    val state: StateFlow<QueueState> = _state.asStateFlow()

    private val _progress = MutableStateFlow<DownloadProgress?>(null)
    val progress: StateFlow<DownloadProgress?> = _progress.asStateFlow()

    /**
     * Adds [downloads] at the bottom. A chapter already queued keeps its place; a failed
     * one is reset so it is tried again. Returns how many were added or retried.
     */
    fun add(downloads: List<QueuedDownload>): Int {
        var changed = 0
        edit { state ->
            val items = state.items.toMutableList()
            for (d in downloads) {
                val at = items.indexOfFirst { it.chapterId == d.chapterId }
                when {
                    at < 0 -> { items += d.copy(failed = false, error = null, attempts = 0); changed++ }
                    items[at].failed -> { items[at] = items[at].copy(failed = false, error = null, attempts = 0); changed++ }
                }
            }
            state.copy(items = items)
        }
        return changed
    }

    fun remove(chapterIds: Collection<Long>) {
        val ids = chapterIds.toSet()
        edit { it.copy(items = it.items.filterNot { d -> d.chapterId in ids }) }
    }

    fun removeSeries(mangaId: Long) = edit { it.copy(items = it.items.filterNot { d -> d.mangaId == mangaId }) }

    fun clear() = edit { it.copy(items = emptyList()) }

    fun clearFailed() = edit { it.copy(items = it.items.filterNot { d -> d.failed }) }

    fun retryFailed() = edit { s ->
        s.copy(items = s.items.map { if (it.failed) it.copy(failed = false, error = null, attempts = 0) else it })
    }

    /** Moves the item at [from] to [to] (indexes into [QueueState.items]). */
    fun move(from: Int, to: Int) = edit { s ->
        if (from !in s.items.indices || to !in s.items.indices || from == to) return@edit s
        val items = s.items.toMutableList()
        items.add(to, items.removeAt(from))
        s.copy(items = items)
    }

    /**
     * Puts the queue in the order of [chapterIds] (a drag on the downloads screen).
     * Chapters it doesn't name, such as ones added meanwhile, keep their order at the end.
     */
    fun reorder(chapterIds: List<Long>) = edit { s ->
        val rank = chapterIds.withIndex().associate { (i, id) -> id to i }
        s.copy(items = s.items.sortedBy { rank[it.chapterId] ?: Int.MAX_VALUE })
    }

    fun moveToTop(chapterId: Long) = moveTo(chapterId, top = true)

    fun moveToBottom(chapterId: Long) = moveTo(chapterId, top = false)

    /** Moves every chapter of a series to the top, keeping their order. */
    fun moveSeriesToTop(mangaId: Long) = edit { s ->
        val (series, rest) = s.items.partition { it.mangaId == mangaId }
        s.copy(items = series + rest)
    }

    private fun moveTo(chapterId: Long, top: Boolean) = edit { s ->
        val from = s.items.indexOfFirst { it.chapterId == chapterId }
        if (from < 0) return@edit s
        val items = s.items.toMutableList()
        val item = items.removeAt(from)
        items.add(if (top) 0 else items.size, item)
        s.copy(items = items)
    }

    fun setPaused(paused: Boolean) = edit { it.copy(paused = paused) }

    /**
     * The chapter to download next: the first one that hasn't failed and may use the
     * current network. Null while paused.
     */
    fun next(onUnmetered: Boolean, wifiOnly: Boolean): QueuedDownload? {
        val s = _state.value
        if (s.paused) return null
        return s.items.firstOrNull { !it.failed && (onUnmetered || !(wifiOnly || it.wifiOnly)) }
    }

    /** Whether chapters are waiting that need Wi-Fi ([wifiOnly] is the global setting). */
    fun waitingForWifi(wifiOnly: Boolean): Boolean = _state.value.waiting.any { wifiOnly || it.wifiOnly }

    /** Whether chapters are waiting that may use any network. */
    fun waitingForAnyNetwork(wifiOnly: Boolean): Boolean = !wifiOnly && _state.value.waiting.any { !it.wifiOnly }

    fun finished(chapterId: Long) {
        remove(listOf(chapterId))
        _progress.update { if (it?.chapterId == chapterId) null else it }
    }

    /** Counts a network error; after [maxAttempts] in a row the chapter is marked failed. Returns whether it failed. */
    fun networkError(chapterId: Long, message: String?, maxAttempts: Int): Boolean {
        var gaveUp = false
        edit { s ->
            s.copy(items = s.items.map {
                if (it.chapterId != chapterId) return@map it
                val attempts = it.attempts + 1
                gaveUp = attempts >= maxAttempts
                it.copy(attempts = attempts, failed = gaveUp, error = if (gaveUp) message else it.error)
            })
        }
        return gaveUp
    }

    fun markFailed(chapterId: Long, message: String?) = edit { s ->
        s.copy(items = s.items.map { if (it.chapterId == chapterId) it.copy(failed = true, error = message) else it })
    }

    fun setProgress(progress: DownloadProgress?) {
        _progress.value = progress
    }

    private inline fun edit(crossinline change: (QueueState) -> QueueState) {
        synchronized(this) {
            val before = _state.value
            val after = change(before)
            if (after != before) {
                _state.value = after
                save(after)
            }
        }
    }

    private fun load(): QueueState = runCatching {
        file?.takeIf { it.isFile }?.readText()?.let { json.decodeFromString(QueueState.serializer(), it) }
    }.getOrNull() ?: QueueState()

    private fun save(state: QueueState) {
        val file = file ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(QueueState.serializer(), state))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}

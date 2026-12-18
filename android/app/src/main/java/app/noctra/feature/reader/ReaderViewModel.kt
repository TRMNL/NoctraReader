package app.noctra.feature.reader

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import android.util.LruCache
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.noctra.AppContainer
import app.noctra.core.Chapter
import app.noctra.core.PageBookmark
import app.noctra.core.MangaWithChapters
import app.noctra.core.PageRef
import app.noctra.data.Loadable
import app.noctra.data.ReaderMode
import app.noctra.data.io
import app.noctra.data.ioDispatcher
import app.noctra.data.userMessage
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ReaderState(
    val chapter: Chapter? = null,
    val mangaTitle: String = "",
    /** The series' cover, for tinting the menu with its colour. */
    val coverUrl: String? = null,
    val sourceId: String? = null,
    val pages: Loadable<List<PageRef>> = Loadable.Loading,
    val current: Int = 0,
    /** First page on screen; below [current] while two pages are shown side by side. */
    val firstShown: Int = 0,
    /** Older chapter (previous in reading order). */
    val previousId: Long? = null,
    /** Newer chapter (next in reading order). */
    val nextId: Long? = null,
    /** Page to open at, from saved progress. */
    val startPage: Int = 0,
    /** Reading mode picked for this series; null uses the default from Settings. */
    val seriesMode: ReaderMode? = null,
    /** Bookmarked pages of this chapter. */
    val pageBookmarks: List<PageBookmark> = emptyList(),
)

/** @param startAt page to open at (0-based), or -1 to resume where the reader left off. */
class ReaderViewModel(private val container: AppContainer, private val chapterId: Long, private val startAt: Int = -1) : ViewModel() {
    private val core get() = container.core
    private val _state = MutableStateFlow(ReaderState())
    val state = _state.asStateFlow()

    /** Decoded pages, bounded by bitmap memory (sized to the device). */
    private val memory = container.settings.readerMemory.value.factor
    private val cache = object : LruCache<Int, PageImage>((decodedCacheBytes(container.context) * memory).toInt()) {
        override fun sizeOf(key: Int, value: PageImage) = value.bytes
    }
    /** Downloaded (still compressed) pages: small, so many more of them fit. */
    private val encoded = object : LruCache<Int, ByteArray>((ENCODED_CACHE_BYTES * memory).toInt()) {
        override fun sizeOf(key: Int, value: ByteArray) = value.size
    }
    private val inFlight = HashMap<Int, Deferred<PageImage>>()
    private val downloads = HashMap<Int, Deferred<ByteArray>>()

    /** Two decodes at a time: enough to stay ahead, without starving the UI thread of CPU. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val decodeDispatcher = Dispatchers.Default.limitedParallelism(2)

    private val _jumps = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    /** Page jumps requested from the overlay slider. */
    val jumps = _jumps.asSharedFlow()

    private val _widePages = MutableStateFlow<Set<Int>>(emptySet())
    /** Pages found to be wider than tall (already a two-page spread), as they load. */
    val widePages = _widePages.asStateFlow()

    fun jumpTo(index: Int) {
        _jumps.tryEmit(index)
    }
    private var markedRead = false
    private var preloadedNext = false

    // Reading stats: time counts while the reader is in front, with long idle gaps cut short.
    private var activeSince: Long? = null
    private var pendingMs = 0L
    private var pendingPages = 0
    private var lastPage = -1
    private var finishedThisVisit = false

    init {
        viewModelScope.launch {
            runCatching {
                io {
                    val chapter = core.chapter(chapterId)
                    val manga = core.manga(chapter.mangaId)
                    val seriesMode = container.settings.seriesReaderMode(chapter.mangaId)
                    Loaded(chapter, manga, manga.chapters.indexOfFirst { it.id == chapterId }, seriesMode)
                }
            }.onSuccess { (chapter, manga, i, seriesMode) ->
                val start = when {
                    startAt >= 0 -> startAt
                    chapter.read -> 0
                    else -> chapter.lastPage.toInt()
                }
                // Chapters are stored newest first.
                _state.update {
                    it.copy(
                        chapter = chapter,
                        mangaTitle = manga.manga.title,
                        coverUrl = manga.manga.coverUrl,
                        sourceId = manga.manga.sourceId,
                        nextId = manga.chapters.getOrNull(i - 1)?.id,
                        previousId = manga.chapters.getOrNull(i + 1)?.id,
                        startPage = start,
                        current = start,
                        firstShown = start,
                        seriesMode = seriesMode,
                    )
                }
                markedRead = chapter.read
                loadPages()
                loadPageBookmarks()
            }.onFailure { e -> _state.update { it.copy(pages = Loadable.Failed(e)) } }
        }
    }

    fun loadPages() {
        _state.update { it.copy(pages = Loadable.Loading) }
        viewModelScope.launch {
            val result = runCatching { core.chapterPages(chapterId) }
            _state.update { it.copy(pages = result.fold({ p -> Loadable.Ready(p) }, { e -> Loadable.Failed(e) })) }
        }
    }

    /** Loads (or returns cached) page [index], decoded for a [width]-pixel viewport. */
    suspend fun page(index: Int, width: Int): PageImage {
        cache.get(index)?.let { return it }
        val job = synchronized(inFlight) {
            inFlight.getOrPut(index) {
                viewModelScope.async {
                    val bytes = download(index)
                    val trim = container.settings.trimBorders.value
                    withContext(decodeDispatcher) {
                        PageDecoder.decode(
                            bytes,
                            targetWidth = width,
                            contentBounds = if (trim) { rgba, w, h -> core.contentBounds(rgba, w.toUInt(), h.toUInt()) } else null,
                        )
                    }.also {
                        cache.put(index, it)
                        if (it.aspectRatio > WIDE_PAGE_RATIO) _widePages.update { wide -> wide + index }
                    }
                }
            }
        }
        return try {
            job.await()
        } finally {
            synchronized(inFlight) { inFlight.remove(index) }
        }
    }

    /** The compressed bytes of page [index], downloaded once. */
    private suspend fun download(index: Int): ByteArray {
        encoded.get(index)?.let { return it }
        val pages = (_state.value.pages as? Loadable.Ready)?.value ?: error("pages not loaded")
        val job = synchronized(downloads) {
            downloads.getOrPut(index) {
                viewModelScope.async { core.pageBytes(pages[index]).also { encoded.put(index, it) } }
            }
        }
        return try {
            job.await()
        } finally {
            synchronized(downloads) { downloads.remove(index) }
        }
    }

    /**
     * Called when the visible page changes: saves progress, prefetches, marks read at the end.
     * With two pages on screen, [index] is the later one and [firstShown] the earlier.
     */
    fun onPageChanged(index: Int, width: Int, firstShown: Int = index) {
        val pages = (_state.value.pages as? Loadable.Ready)?.value ?: return
        _state.update { it.copy(current = index, firstShown = firstShown) }
        tick()
        if (lastPage >= 0 && index != lastPage) pendingPages++
        lastPage = index
        if (index >= pages.lastIndex && !finishedThisVisit) {
            finishedThisVisit = true
            flushStats(finished = true)
        }
        viewModelScope.launch {
            io { core.setProgress(chapterId, index.toUInt()) }
            // Incognito leaves chapters as they were: no history, no read mark, no tracker update.
            if (index >= pages.lastIndex && !markedRead && !container.settings.incognito.value) {
                markedRead = true
                io { core.setChaptersRead(listOf(chapterId), true) }
            }
        }
        if (index >= pages.lastIndex - NEXT_CHAPTER_LEAD && container.settings.preloadNextChapter.value) preloadNextChapter()
        // Stay ahead of the reader: download several pages, decode the next couple.
        for (ahead in 1..downloadAhead()) {
            val i = index + ahead
            if (i > pages.lastIndex) break
            viewModelScope.launch {
                runCatching { if (ahead <= DECODE_AHEAD) page(i, width) else download(i) }
            }
        }
    }

    /**
     * Near the end of a chapter, fetch the next one's page list and first
     * pages, so "Next chapter" opens instantly (both are cached by the core).
     */
    private fun preloadNextChapter() {
        val next = _state.value.nextId ?: return
        if (preloadedNext) return
        preloadedNext = true
        viewModelScope.launch {
            runCatching { core.chapterPages(next).take(downloadAhead()).forEach { core.pageBytes(it) } }
        }
    }

    /** Pages loaded ahead of the reader, as set in Advanced: fewer with the data saver on, in case they're not read. */
    private fun downloadAhead(): Int {
        val chosen = container.settings.pagesAhead.value.coerceIn(1, MAX_AHEAD)
        return if (container.dataSaver.active.value) minOf(chosen, DATA_SAVER_AHEAD) else chosen
    }

    /** Sets the reading mode for this series only; null goes back to the default. */
    fun setSeriesMode(mode: ReaderMode?) {
        val mangaId = _state.value.chapter?.mangaId ?: return
        _state.update { it.copy(seriesMode = mode) }
        container.settings.setSeriesReaderMode(mangaId, mode)
    }

    /** Bookmarks (or un-bookmarks) the open chapter. */
    fun toggleBookmark() {
        val chapter = _state.value.chapter ?: return
        val bookmarked = !chapter.bookmarked
        _state.update { it.copy(chapter = chapter.copy(bookmarked = bookmarked)) }
        viewModelScope.launch { runCatching { io { core.setBookmarked(chapterId, bookmarked) } } }
        container.messages.show(if (bookmarked) "Chapter bookmarked" else "Bookmark removed")
    }

    private fun loadPageBookmarks() {
        viewModelScope.launch {
            runCatching { io { core.chapterPageBookmarks(chapterId) } }
                .onSuccess { list -> _state.update { it.copy(pageBookmarks = list) } }
        }
    }

    /** Bookmarks [page], or changes the note of its bookmark. */
    fun savePageBookmark(page: Int, note: String) {
        val existed = _state.value.pageBookmarks.any { it.page.toInt() == page }
        viewModelScope.launch {
            runCatching { io { core.savePageBookmark(chapterId, page.toUInt(), note) } }
                .onSuccess { container.messages.show(if (existed) "Note saved" else "Page ${page + 1} bookmarked") }
                .onFailure { container.messages.show(it.userMessage()) }
            loadPageBookmarks()
        }
    }

    fun deletePageBookmark(bookmark: PageBookmark) {
        viewModelScope.launch {
            runCatching { io { core.deletePageBookmark(bookmark.id) } }
            container.messages.show("Page bookmark removed")
            loadPageBookmarks()
        }
    }

    /** Called when the reader comes to the front ([visible]) or leaves it. */
    fun onReaderVisible(visible: Boolean) {
        if (visible) {
            activeSince = SystemClock.elapsedRealtime()
        } else {
            tick()
            activeSince = null
            flushStats()
        }
    }

    /** Adds the time since the last activity, at most [IDLE_CAP_MS]. */
    private fun tick() {
        val since = activeSince ?: return
        val now = SystemClock.elapsedRealtime()
        pendingMs += (now - since).coerceIn(0L, IDLE_CAP_MS)
        activeSince = now
    }

    /** Saves the reading time and pages so far (and whether the chapter was finished). */
    private fun flushStats(finished: Boolean = false) {
        val seconds = (pendingMs / 1000).toInt()
        val pages = pendingPages
        pendingMs -= seconds * 1000L
        pendingPages = 0
        if (seconds == 0 && pages == 0 && !finished) return
        container.scope.launch(ioDispatcher) {
            runCatching { core.recordReading(chapterId, seconds.toUInt(), pages.toUInt(), finished) }
        }
    }

    override fun onCleared() {
        tick()
        activeSince = null
        flushStats()
        cache.evictAll()
        encoded.evictAll()
        // Deleted on the way out, not at the last page, so scrolling back still works.
        if (markedRead && _state.value.chapter?.downloaded == true && container.settings.deleteAfterReading.value) {
            container.scope.launch(ioDispatcher) { runCatching { core.deleteDownloads(listOf(chapterId)) } }
        }
    }

    private data class Loaded(val chapter: Chapter, val manga: MangaWithChapters, val index: Int, val seriesMode: ReaderMode?)

    private companion object {
        const val ENCODED_CACHE_BYTES = 48 * 1024 * 1024
        const val MAX_AHEAD = 20
        const val DATA_SAVER_AHEAD = 2
        const val DECODE_AHEAD = 2
        /** Width over height above which a page counts as a double page and is shown alone. */
        const val WIDE_PAGE_RATIO = 1.1f
        const val NEXT_CHAPTER_LEAD = 3
        /** Longest gap between page turns counted as reading. */
        const val IDLE_CAP_MS = 3 * 60 * 1000L

        /** About 1/16 of the device's RAM, between 96 and 384 MiB. */
        fun decodedCacheBytes(context: Context): Int {
            val info = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
            val mib = 1024L * 1024
            return (info.totalMem / 16).coerceIn(96 * mib, 384 * mib).toInt()
        }
    }
}

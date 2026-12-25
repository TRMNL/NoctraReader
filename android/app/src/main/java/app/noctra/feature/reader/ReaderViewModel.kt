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
    /**
     * Chapters loaded in the webtoon strip, oldest first. Scrolling past the end of
     * one runs on into the next; the open chapter and the ones either side are kept.
     */
    val strip: List<StripChapter> = emptyList(),
)

/** A chapter in the webtoon strip, with its neighbours (older [previous], newer [next]). */
data class StripChapter(
    val chapter: Chapter,
    val pages: Loadable<List<PageRef>>,
    val previous: Chapter?,
    val next: Chapter?,
)

/** The source answered, but its list of pages for the chapter was empty. */
internal class NoPagesException : Exception("The source didn't send any pages for this chapter. Try again in a moment.")

/** A page of one chapter: the reader can hold pages of several chapters at once. */
private data class PageKey(val chapterId: Long, val index: Int)

/** @param startAt page to open at (0-based), or -1 to resume where the reader left off. */
class ReaderViewModel(private val container: AppContainer, openedChapterId: Long, startAt: Int = -1) : ViewModel() {
    /** The chapter on screen; changes as the webtoon strip runs on into another chapter. */
    private var chapterId = openedChapterId
    /** The series' chapters, newest first. */
    private var chapters: List<Chapter> = emptyList()
    /** Page lists of the chapters loaded so far. */
    private val pageLists = HashMap<Long, List<PageRef>>()
    private val core get() = container.core
    private val _state = MutableStateFlow(ReaderState())
    val state = _state.asStateFlow()

    /** Decoded pages, bounded by bitmap memory (sized to the device). */
    private val memory = container.settings.readerMemory.value.factor
    private val cache = object : LruCache<PageKey, PageImage>((decodedCacheBytes(container.context) * memory).toInt()) {
        override fun sizeOf(key: PageKey, value: PageImage) = value.bytes
    }
    /** Downloaded (still compressed) pages: small, so many more of them fit. */
    private val encoded = object : LruCache<PageKey, ByteArray>((ENCODED_CACHE_BYTES * memory).toInt()) {
        override fun sizeOf(key: PageKey, value: ByteArray) = value.size
    }
    /** Width over height of every page loaded so far, kept after the page itself leaves [cache]. */
    private val aspectRatios = HashMap<PageKey, Float>()
    private val inFlight = HashMap<PageKey, Deferred<PageImage>>()
    private val downloads = HashMap<PageKey, Deferred<ByteArray>>()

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
    /** Chapters that are read: already, or marked as the reader reached their end. */
    private val readIds = HashSet<Long>()
    private val markedRead get() = chapterId in readIds
    /** Downloaded chapters left after reading them, deleted when the reader closes (if set to). */
    private val leftRead = LinkedHashSet<Long>()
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
                    val chapter = core.chapter(openedChapterId)
                    val manga = core.manga(chapter.mangaId)
                    val seriesMode = container.settings.seriesReaderMode(chapter.mangaId)
                    Loaded(chapter, manga, manga.chapters.indexOfFirst { it.id == openedChapterId }, seriesMode)
                }
            }.onSuccess { (chapter, manga, i, seriesMode) ->
                val start = when {
                    startAt >= 0 -> startAt
                    chapter.read -> 0
                    else -> chapter.lastPage.toInt()
                }
                // Chapters are stored newest first.
                chapters = manga.chapters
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
                        strip = listOf(stripEntry(chapter, Loadable.Loading)),
                    )
                }
                if (chapter.read) readIds += chapter.id
                loadPages()
                loadPageBookmarks()
            }.onFailure { e -> _state.update { it.copy(pages = Loadable.Failed(e)) } }
        }
    }

    /** Loads the open chapter's page list (again, after an error). */
    fun loadPages() = loadChapterPages(chapterId)

    /** Loads the page list of [id], the open chapter or one in the strip. */
    private fun loadChapterPages(id: Long) {
        setPages(id, Loadable.Loading)
        viewModelScope.launch {
            // A chapter with no pages is a failure too. Shown as an empty chapter, the webtoon
            // strip would run straight on into the next one without the reader doing anything.
            val result = runCatching { core.chapterPages(id).ifEmpty { throw NoPagesException() } }
            result.onSuccess { pageLists[id] = it }
            setPages(id, result.fold({ p -> Loadable.Ready(p) }, { e -> Loadable.Failed(e) }))
        }
    }

    private fun setPages(id: Long, pages: Loadable<List<PageRef>>) = _state.update { s ->
        s.copy(
            pages = if (id == chapterId) pages else s.pages,
            strip = s.strip.map { if (it.chapter.id == id) it.copy(pages = pages) else it },
        )
    }

    private fun stripEntry(chapter: Chapter, pages: Loadable<List<PageRef>>): StripChapter {
        val i = chapters.indexOfFirst { it.id == chapter.id }
        return StripChapter(
            chapter = chapter,
            pages = pages,
            previous = if (i < 0) null else chapters.getOrNull(i + 1),
            next = if (i < 0) null else chapters.getOrNull(i - 1),
        )
    }

    /**
     * Adds the chapter after [from] ([forward]) or before it, as the reader scrolls near it.
     * Does nothing unless [from] is that end of the strip and has loaded.
     */
    fun extendStrip(from: Long, forward: Boolean) {
        val strip = _state.value.strip
        val edge = (if (forward) strip.lastOrNull() else strip.firstOrNull()) ?: return
        if (edge.chapter.id != from || edge.pages !is Loadable.Ready) return
        val neighbour = (if (forward) edge.next else edge.previous) ?: return
        val entry = stripEntry(neighbour, Loadable.Loading)
        _state.update { s -> s.copy(strip = if (forward) s.strip + entry else listOf(entry) + s.strip) }
        loadChapterPages(neighbour.id)
    }

    /** Tries again to load a chapter in the strip that failed. */
    fun retryStrip(id: Long) = loadChapterPages(id)

    /** Page [index] of chapter [chapter] if it is in memory, without loading it. */
    fun cachedPage(chapter: Long, index: Int): PageImage? = cache.get(PageKey(chapter, index))

    /** Width over height of page [index] of chapter [chapter], or null if it never loaded. */
    fun pageAspectRatio(chapter: Long, index: Int): Float? = aspectRatios[PageKey(chapter, index)]

    /** Loads (or returns cached) page [index] of the open chapter. */
    suspend fun page(index: Int, width: Int): PageImage = page(chapterId, index, width)

    /** Loads (or returns cached) page [index] of chapter [chapter], decoded for a [width]-pixel viewport. */
    suspend fun page(chapter: Long, index: Int, width: Int): PageImage {
        val key = PageKey(chapter, index)
        cache.get(key)?.let { return it }
        val job = synchronized(inFlight) {
            inFlight.getOrPut(key) {
                viewModelScope.async {
                    val bytes = download(key)
                    val trim = container.settings.trimBorders.value
                    withContext(decodeDispatcher) {
                        PageDecoder.decode(
                            bytes,
                            targetWidth = width,
                            contentBounds = if (trim) { rgba, w, h -> core.contentBounds(rgba, w.toUInt(), h.toUInt()) } else null,
                        )
                    }.also {
                        cache.put(key, it)
                        aspectRatios[key] = it.aspectRatio
                        if (it.aspectRatio > WIDE_PAGE_RATIO && chapter == chapterId) _widePages.update { wide -> wide + index }
                    }
                }
            }
        }
        return try {
            job.await()
        } finally {
            synchronized(inFlight) { inFlight.remove(key) }
        }
    }

    /**
     * The page as the source sent it (full size, not trimmed), and a file name for it,
     * for saving, sharing or setting as wallpaper.
     */
    suspend fun pageFile(chapter: Long, index: Int): Pair<ByteArray, String> {
        val s = _state.value
        val title = s.strip.firstOrNull { it.chapter.id == chapter }?.chapter?.title
            ?: s.chapter?.takeIf { it.id == chapter }?.title.orEmpty()
        return download(PageKey(chapter, index)) to pageFileName(s.mangaTitle, title, index)
    }

    /** The compressed bytes of a page, downloaded once. */
    private suspend fun download(key: PageKey): ByteArray {
        encoded.get(key)?.let { return it }
        val pages = pageLists[key.chapterId] ?: error("pages not loaded")
        val job = synchronized(downloads) {
            downloads.getOrPut(key) {
                viewModelScope.async { core.pageBytes(pages[key.index]).also { encoded.put(key, it) } }
            }
        }
        return try {
            job.await()
        } finally {
            synchronized(downloads) { downloads.remove(key) }
        }
    }

    /**
     * Called when the webtoon strip shows page [index] of chapter [chapter] at the top:
     * moves the reader on to that chapter if it is another one, and loads the next
     * chapter into the strip as the end of the last one nears.
     */
    fun onStripPageChanged(chapter: Long, index: Int, width: Int) {
        if (chapter != chapterId) switchTo(chapter)
        if (chapter != chapterId) return
        onPageChanged(index, width)
        val pages = pageLists[chapter] ?: return
        if (index >= pages.lastIndex - NEXT_CHAPTER_LEAD) extendStrip(chapter, forward = true)
    }

    /** Makes [id], a loaded chapter in the strip, the open one. */
    private fun switchTo(id: Long) {
        val entry = _state.value.strip.firstOrNull { it.chapter.id == id } ?: return
        if (entry.pages !is Loadable.Ready) return
        // The time and pages so far count for the chapter being left.
        tick()
        flushStats()
        if (markedRead && _state.value.chapter?.downloaded == true) leftRead += chapterId
        chapterId = id
        if (entry.chapter.read) readIds += id
        preloadedNext = false
        finishedThisVisit = false
        lastPage = -1
        _widePages.value = emptySet()
        _state.update { s ->
            val at = s.strip.indexOfFirst { it.chapter.id == id }
            s.copy(
                chapter = entry.chapter,
                pages = entry.pages,
                current = 0,
                firstShown = 0,
                previousId = entry.previous?.id,
                nextId = entry.next?.id,
                pageBookmarks = emptyList(),
                // Chapters two or more away are dropped, to free their memory; scrolling back loads them again.
                strip = s.strip.filterIndexed { i, _ -> i in at - 1..at + 1 },
            )
        }
        loadPageBookmarks()
    }

    /**
     * Called when the visible page changes: saves progress, prefetches, marks read at the end.
     * With two pages on screen, [index] is the later one and [firstShown] the earlier.
     */
    fun onPageChanged(index: Int, width: Int, firstShown: Int = index) {
        val pages = (_state.value.pages as? Loadable.Ready)?.value ?: return
        val chapterId = this.chapterId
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
            if (index >= pages.lastIndex && chapterId !in readIds && !container.settings.incognito.value) {
                readIds += chapterId
                io { core.setChaptersRead(listOf(chapterId), true) }
            }
        }
        if (index >= pages.lastIndex - NEXT_CHAPTER_LEAD && container.settings.preloadNextChapter.value) preloadNextChapter()
        // Stay ahead of the reader: download several pages, decode the next couple.
        for (ahead in 1..downloadAhead()) {
            val i = index + ahead
            if (i > pages.lastIndex) break
            viewModelScope.launch {
                runCatching { if (ahead <= DECODE_AHEAD) page(chapterId, i, width) else download(PageKey(chapterId, i)) }
            }
        }
    }

    /**
     * Near the end of a chapter, fetch the next one's page list and first
     * pages, so the next chapter opens instantly (both are cached by the core).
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
        val updated = chapter.copy(bookmarked = bookmarked)
        _state.update { s ->
            s.copy(chapter = updated, strip = s.strip.map { if (it.chapter.id == chapter.id) it.copy(chapter = updated) else it })
        }
        viewModelScope.launch { runCatching { io { core.setBookmarked(chapter.id, bookmarked) } } }
        container.messages.show(if (bookmarked) "Chapter bookmarked" else "Bookmark removed")
    }

    private fun loadPageBookmarks() {
        val chapterId = this.chapterId
        viewModelScope.launch {
            runCatching { io { core.chapterPageBookmarks(chapterId) } }
                .onSuccess { list -> if (chapterId == this@ReaderViewModel.chapterId) _state.update { it.copy(pageBookmarks = list) } }
        }
    }

    /** Bookmarks [page], or changes the note of its bookmark. */
    fun savePageBookmark(page: Int, note: String) {
        val existed = _state.value.pageBookmarks.any { it.page.toInt() == page }
        val chapterId = this.chapterId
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
        val chapterId = this.chapterId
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
        if (markedRead && _state.value.chapter?.downloaded == true) leftRead += chapterId
        if (leftRead.isNotEmpty() && container.settings.deleteAfterReading.value) {
            val ids = leftRead.toList()
            container.scope.launch(ioDispatcher) { runCatching { core.deleteDownloads(ids) } }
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

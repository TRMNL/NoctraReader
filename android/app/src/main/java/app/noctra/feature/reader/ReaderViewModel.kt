package app.noctra.feature.reader

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.noctra.AppContainer
import app.noctra.core.Chapter
import app.noctra.core.PageRef
import app.noctra.core.PageRenderOptions
import app.noctra.core.RenderedPage
import app.noctra.data.Loadable
import app.noctra.data.io
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

/** A page ready to draw: vertically stacked tiles (tall strips are split by the core). */
class PageImage(val width: Int, val height: Int, val tiles: List<ImageBitmap>, val bytes: Int) {
    val aspectRatio: Float get() = width.toFloat() / height.coerceAtLeast(1)
}

data class ReaderState(
    val chapter: Chapter? = null,
    val mangaTitle: String = "",
    val pages: Loadable<List<PageRef>> = Loadable.Loading,
    val current: Int = 0,
    /** Older chapter (previous in reading order). */
    val previousId: Long? = null,
    /** Newer chapter (next in reading order). */
    val nextId: Long? = null,
    /** Page to open at, from saved progress. */
    val startPage: Int = 0,
)

class ReaderViewModel(private val container: AppContainer, private val chapterId: Long) : ViewModel() {
    private val core get() = container.core
    private val _state = MutableStateFlow(ReaderState())
    val state = _state.asStateFlow()

    /** Decoded pages, bounded by bitmap memory. */
    private val cache = object : LruCache<Int, PageImage>(CACHE_BYTES) {
        override fun sizeOf(key: Int, value: PageImage) = value.bytes
    }
    private val inFlight = HashMap<Int, Deferred<PageImage>>()

    private val _jumps = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    /** Page jumps requested from the overlay slider. */
    val jumps = _jumps.asSharedFlow()

    fun jumpTo(index: Int) {
        _jumps.tryEmit(index)
    }
    private var markedRead = false

    init {
        viewModelScope.launch {
            runCatching {
                io {
                    val chapter = core.chapter(chapterId)
                    val manga = core.manga(chapter.mangaId)
                    Triple(chapter, manga, manga.chapters.indexOfFirst { it.id == chapterId })
                }
            }.onSuccess { (chapter, manga, i) ->
                // Chapters are stored newest first.
                _state.update {
                    it.copy(
                        chapter = chapter,
                        mangaTitle = manga.manga.title,
                        nextId = manga.chapters.getOrNull(i - 1)?.id,
                        previousId = manga.chapters.getOrNull(i + 1)?.id,
                        startPage = if (chapter.read) 0 else chapter.lastPage.toInt(),
                    )
                }
                markedRead = chapter.read
                loadPages()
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

    /** Loads (or returns cached) page [index], rendered for [width] pixels. */
    suspend fun page(index: Int, width: Int): PageImage {
        cache.get(index)?.let { return it }
        val pages = (_state.value.pages as? Loadable.Ready)?.value ?: error("pages not loaded")
        val job = synchronized(inFlight) {
            inFlight.getOrPut(index) {
                viewModelScope.async {
                    val trim = container.settings.trimBorders.value
                    val rendered = core.renderPage(
                        pages[index],
                        PageRenderOptions(targetWidth = width.toUInt(), trimBorders = trim, maxTileHeight = 2048u),
                    )
                    toImage(rendered).also { cache.put(index, it) }
                }
            }
        }
        return try {
            job.await()
        } finally {
            synchronized(inFlight) { inFlight.remove(index) }
        }
    }

    /** Called when the visible page changes: saves progress, prefetches, marks read at the end. */
    fun onPageChanged(index: Int, width: Int) {
        val pages = (_state.value.pages as? Loadable.Ready)?.value ?: return
        _state.update { it.copy(current = index) }
        viewModelScope.launch {
            io { core.setProgress(chapterId, index.toUInt()) }
            if (index >= pages.lastIndex && !markedRead) {
                markedRead = true
                io { core.setChaptersRead(listOf(chapterId), true) }
            }
        }
        // Prefetch the next pages so scrolling never waits.
        for (ahead in 1..PREFETCH) {
            val i = index + ahead
            if (i <= pages.lastIndex && cache.get(i) == null) viewModelScope.launch { runCatching { page(i, width) } }
        }
    }

    private suspend fun toImage(page: RenderedPage): PageImage = withContext(Dispatchers.Default) {
        var bytes = 0
        val tiles = page.tiles.map { tile ->
            val bitmap = Bitmap.createBitmap(tile.width.toInt(), tile.height.toInt(), Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(tile.pixels))
            bytes += bitmap.allocationByteCount
            bitmap.asImageBitmap()
        }
        PageImage(page.width.toInt(), page.height.toInt(), tiles, bytes)
    }

    override fun onCleared() {
        cache.evictAll()
    }

    private companion object {
        const val CACHE_BYTES = 160 * 1024 * 1024
        const val PREFETCH = 3
    }
}

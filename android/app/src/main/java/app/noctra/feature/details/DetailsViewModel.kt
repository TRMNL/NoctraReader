package app.noctra.feature.details

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.noctra.AppContainer
import app.noctra.core.Category
import app.noctra.core.Chapter
import app.noctra.core.LibraryDuplicate
import app.noctra.core.MangaWithChapters
import app.noctra.core.PageBookmark
import app.noctra.core.ReleaseForecast
import app.noctra.data.io
import app.noctra.data.userMessage
import app.noctra.feature.downloads.Downloads
import app.noctra.ui.components.migratedMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DetailsState(
    val data: MangaWithChapters? = null,
    val refreshing: Boolean = false,
    val error: Throwable? = null,
    /** Chapter "Continue reading" opens. */
    val next: Chapter? = null,
    /** Newest first by default, as sources list them. */
    val newestFirst: Boolean = true,
    /** Every library category, and the ones this series is in. */
    val categories: List<Category> = emptyList(),
    val mangaCategories: Set<Long> = emptySet(),
    /** Show the category picker (after adding to the library, or from the menu). */
    val pickingCategories: Boolean = false,
    /** When the next chapter will probably come out, if there's a pattern to go on. */
    val forecast: ReleaseForecast? = null,
    /** Bookmarked pages, in reading order. */
    val pageBookmarks: List<PageBookmark> = emptyList(),
    /** The same series already in the library from another source, found when adding this one. */
    val duplicate: LibraryDuplicate? = null,
)

class DetailsViewModel(private val container: AppContainer, val mangaId: Long) : ViewModel() {
    private val core get() = container.core
    private val _state = MutableStateFlow(DetailsState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            loadLocal()
            val local = _state.value.data
            // First visit (or never fetched): load from the source right away.
            if (local == null || local.manga.detailsFetchedAt == null || local.chapters.isEmpty()) refresh()
        }
    }

    /** Re-reads local state, e.g. after returning from the reader. */
    fun loadLocal() {
        viewModelScope.launch {
            runCatching { io { core.manga(mangaId) to core.nextChapter(mangaId) } }
                .onSuccess { (data, next) -> _state.update { it.copy(data = data, next = next) } }
                .onFailure { e -> _state.update { it.copy(error = e) } }
            runCatching { io { core.categories() to core.mangaCategories(mangaId).toSet() } }
                .onSuccess { (all, mine) -> _state.update { it.copy(categories = all, mangaCategories = mine) } }
            runCatching { io { core.pageBookmarks(mangaId) } }
                .onSuccess { list -> _state.update { it.copy(pageBookmarks = list) } }
            loadForecast()
        }
    }

    fun refresh() {
        if (_state.value.refreshing) return
        viewModelScope.launch {
            _state.update { it.copy(refreshing = true, error = null) }
            runCatching { core.refreshManga(mangaId) }
                .onSuccess { data ->
                    val next = io { core.nextChapter(mangaId) }
                    _state.update { it.copy(data = data, next = next, refreshing = false) }
                    loadForecast()
                }
                .onFailure { e -> _state.update { it.copy(refreshing = false, error = e) } }
        }
    }

    private suspend fun loadForecast() {
        runCatching { io { core.releaseForecast(mangaId) } }
            .onSuccess { forecast -> _state.update { it.copy(forecast = forecast) } }
    }

    fun toggleLibrary() {
        val inLibrary = _state.value.data?.manga?.inLibrary ?: return
        if (inLibrary) {
            mutate {
                core.setInLibrary(mangaId, false)
                container.messages.show("Removed from library")
            }
            return
        }
        // Already in the library from another source? Offer to migrate instead.
        viewModelScope.launch {
            val duplicate = runCatching { io { core.libraryDuplicates(mangaId) } }.getOrNull()?.firstOrNull()
            if (duplicate != null) _state.update { it.copy(duplicate = duplicate) } else addToLibrary()
        }
    }

    /** Adds this series, even if it is in the library from another source. */
    fun addToLibrary() = mutate {
        _state.update { it.copy(duplicate = null) }
        core.setInLibrary(mangaId, true)
        container.messages.show("Added to library")
        // Newly added: offer to put it on a shelf straight away.
        if (core.categories().isNotEmpty()) _state.update { it.copy(pickingCategories = true) }
    }

    fun dismissDuplicate() = _state.update { it.copy(duplicate = null) }

    /** Moves the library entry found by [toggleLibrary] to this series. */
    suspend fun migrateHere() {
        val from = _state.value.duplicate ?: return
        runCatching { core.migrateMangaInto(from.manga.id, mangaId, false) }
            .onSuccess { container.messages.show(migratedMessage(it)) }
            .onFailure { container.messages.show(it.userMessage()) }
        _state.update { it.copy(duplicate = null) }
        loadLocal()
    }

    fun showCategories(show: Boolean) = _state.update { it.copy(pickingCategories = show) }

    fun setCategories(categoryIds: Set<Long>) {
        _state.update { it.copy(pickingCategories = false) }
        mutate { core.setMangaCategories(listOf(mangaId), categoryIds.toList()) }
    }

    fun createCategory(name: String) = mutate { core.createCategory(name) }

    /** Queued and running downloads of this series, by chapter id. */
    val downloads = Downloads.states(container.context, mangaId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    init {
        // A finished download changes the chapter's `downloaded` flag: re-read when the queue shrinks.
        viewModelScope.launch {
            var previous = emptySet<Long>()
            downloads.collect { now ->
                if ((previous - now.keys).isNotEmpty()) loadLocal()
                previous = now.keys
            }
        }
    }

    fun download(chapters: List<Chapter>) {
        val todo = chapters.filter { !it.downloaded }
        if (todo.isEmpty()) return
        Downloads.enqueue(container.context, _state.value.data?.manga?.title.orEmpty(), todo)
        container.messages.show(if (todo.size == 1) "Downloading ${todo[0].title}" else "Downloading ${todo.size} chapters")
    }

    /** The next [count] unread chapters, oldest first. */
    fun downloadNextUnread(count: Int) {
        val unread = _state.value.data?.chapters?.asReversed()?.filter { !it.read } ?: return
        download(unread.take(count))
    }

    fun cancelDownloads() = Downloads.cancel(container.context, mangaId)

    fun deleteDownloads(chapters: List<Chapter>) = mutate {
        core.deleteDownloads(chapters.filter { it.downloaded }.map { it.id })
    }

    fun setRead(chapters: List<Chapter>, read: Boolean) = mutate { core.setChaptersRead(chapters.map { it.id }, read) }
    fun markPreviousRead(chapter: Chapter) = mutate { core.markPreviousRead(chapter.id) }
    fun toggleBookmark(chapter: Chapter) = mutate { core.setBookmarked(chapter.id, !chapter.bookmarked) }
    fun deletePageBookmark(bookmark: PageBookmark) = mutate { core.deletePageBookmark(bookmark.id) }
    fun toggleOrder() = _state.update { it.copy(newestFirst = !it.newestFirst) }

    /** Runs a local (database-only) change off the main thread, then re-reads state. */
    private fun mutate(action: () -> Unit) {
        viewModelScope.launch {
            runCatching { io(action) }
                .onFailure { container.messages.show(it.userMessage()) }
            loadLocal()
        }
    }
}

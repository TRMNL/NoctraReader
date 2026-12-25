package app.noctra.feature.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.noctra.AppContainer
import app.noctra.core.FilterSelection
import app.noctra.core.LibraryDuplicate
import app.noctra.core.Listing
import app.noctra.core.MangaCard
import app.noctra.core.SourceFilter
import app.noctra.data.LOCAL_SOURCE_ID
import app.noctra.data.io
import app.noctra.data.userMessage
import app.noctra.ui.components.migratedMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the source screen is showing. */
sealed interface BrowseMode {
    data class List(val listing: Listing) : BrowseMode
    /** A text search, a filtered listing (blank query), or both. */
    data class Search(val query: String, val filters: kotlin.collections.List<FilterSelection> = emptyList()) : BrowseMode
}

data class BrowseState(
    val mode: BrowseMode = BrowseMode.List(Listing.POPULAR),
    val items: List<MangaCard> = emptyList(),
    val page: UInt = 0u,
    val hasNext: Boolean = true,
    val loading: Boolean = false,
    val error: Throwable? = null,
    /** The source's search filters; empty when it has none or they haven't loaded. */
    val filters: List<SourceFilter> = emptyList(),
    /** A long-pressed series that is already in the library from another source. */
    val duplicate: PendingDuplicate? = null,
    /** The site's address, for "Open site"; null until loaded and for Local files. */
    val siteUrl: String? = null,
)

/** The series being added ([card], local id [mangaId]) and the library entry it matches. */
data class PendingDuplicate(val card: MangaCard, val mangaId: Long, val existing: LibraryDuplicate)

/** [initialQuery], when not blank, starts with a search instead of the popular list. */
class SourceViewModel(
    private val container: AppContainer,
    private val sourceId: String,
    initialQuery: String = "",
) : ViewModel() {
    private val core get() = container.core
    private val _state = MutableStateFlow(
        BrowseState(mode = initialQuery.trim().takeIf { it.isNotEmpty() }?.let { BrowseMode.Search(it) } ?: BrowseMode.List(Listing.POPULAR)),
    )
    val state = _state.asStateFlow()
    private var job: Job? = null

    init {
        loadMore()
        loadFilters()
        loadSiteUrl()
    }

    private fun loadSiteUrl() {
        viewModelScope.launch {
            val url = runCatching { io { core.sources() } }.getOrNull()
                ?.firstOrNull { it.id == sourceId && it.id != LOCAL_SOURCE_ID }
                ?.baseUrl?.takeIf { it.startsWith("http") }
            _state.update { it.copy(siteUrl = url) }
        }
    }

    private fun loadFilters() {
        viewModelScope.launch {
            runCatching { core.sourceFilters(sourceId) }
                .onSuccess { filters -> _state.update { it.copy(filters = filters) } }
            // No filters on failure: the source still browses and searches.
        }
    }

    fun setMode(mode: BrowseMode) {
        if (mode == _state.value.mode && _state.value.items.isNotEmpty()) return
        job?.cancel()
        _state.value = BrowseState(mode = mode, filters = _state.value.filters)
        loadMore()
    }

    fun retry() {
        _state.update { it.copy(error = null) }
        loadMore()
    }

    /** Loads the next page; no-op while loading, after an error, or at the end. */
    fun loadMore() {
        val s = _state.value
        if (s.loading || !s.hasNext || s.error != null) return
        _state.update { it.copy(loading = true) }
        job = viewModelScope.launch {
            val next = s.page + 1u
            runCatching {
                when (val mode = s.mode) {
                    is BrowseMode.List -> core.browse(sourceId, mode.listing, next)
                    is BrowseMode.Search ->
                        if (mode.filters.isEmpty()) core.search(sourceId, mode.query, next)
                        else core.filteredSearch(sourceId, mode.query, mode.filters, next)
                }
            }.onSuccess { page ->
                _state.update { cur ->
                    val known = cur.items.mapTo(HashSet()) { it.key }
                    cur.copy(
                        items = cur.items + page.items.filter { it.key !in known },
                        page = next,
                        hasNext = page.hasNext && page.items.isNotEmpty(),
                        loading = false,
                    )
                }
            }.onFailure { e ->
                _state.update { it.copy(loading = false, error = e) }
            }
        }
    }

    /** Resolves a card to its local record; returns the manga id to open. */
    suspend fun open(card: MangaCard): Long = io { core.openManga(card) }.id

    /** Long-press shortcut: add or remove from the library without opening. */
    fun toggleLibrary(card: MangaCard) {
        viewModelScope.launch {
            runCatching {
                val manga = io { core.openManga(card) }
                if (!card.inLibrary) {
                    // Already in the library from another source? Offer to migrate instead.
                    val duplicate = io { core.libraryDuplicates(manga.id) }.firstOrNull()
                    if (duplicate != null) {
                        _state.update { it.copy(duplicate = PendingDuplicate(card, manga.id, duplicate)) }
                        return@launch
                    }
                }
                setInLibrary(card, manga.id, !card.inLibrary)
            }.onFailure { container.messages.showError(it, _state.value.siteUrl) }
        }
    }

    /** Adds the long-pressed series even though it is in the library from another source. */
    fun addDuplicateAnyway() {
        val pending = _state.value.duplicate ?: return
        _state.update { it.copy(duplicate = null) }
        viewModelScope.launch {
            runCatching { setInLibrary(pending.card, pending.mangaId, true) }
                .onFailure { container.messages.show(it.userMessage()) }
        }
    }

    /** Moves the matching library entry to the long-pressed series. */
    suspend fun migrateDuplicate() {
        val pending = _state.value.duplicate ?: return
        runCatching { core.migrateMangaInto(pending.existing.manga.id, pending.mangaId, false) }
            .onSuccess { r ->
                markInLibrary(pending.card, true)
                container.messages.show(migratedMessage(r))
            }
            .onFailure { container.messages.show(it.userMessage()) }
        _state.update { it.copy(duplicate = null) }
    }

    fun dismissDuplicate() = _state.update { it.copy(duplicate = null) }

    private suspend fun setInLibrary(card: MangaCard, mangaId: Long, inLibrary: Boolean) {
        val manga = io { core.setInLibrary(mangaId, inLibrary) }
        markInLibrary(card, manga.inLibrary)
        container.messages.show(if (manga.inLibrary) "Added \"${card.title}\" to library" else "Removed from library")
    }

    private fun markInLibrary(card: MangaCard, inLibrary: Boolean) = _state.update { s ->
        s.copy(items = s.items.map { if (it.key == card.key) it.copy(inLibrary = inLibrary) else it })
    }
}

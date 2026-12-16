package app.noctra.feature.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.noctra.AppContainer
import app.noctra.core.Listing
import app.noctra.core.MangaCard
import app.noctra.data.io
import app.noctra.data.userMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the source screen is showing. */
sealed interface BrowseMode {
    data class List(val listing: Listing) : BrowseMode
    data class Search(val query: String) : BrowseMode
}

data class BrowseState(
    val mode: BrowseMode = BrowseMode.List(Listing.POPULAR),
    val items: List<MangaCard> = emptyList(),
    val page: UInt = 0u,
    val hasNext: Boolean = true,
    val loading: Boolean = false,
    val error: Throwable? = null,
)

class SourceViewModel(private val container: AppContainer, private val sourceId: String) : ViewModel() {
    private val core get() = container.core
    private val _state = MutableStateFlow(BrowseState())
    val state = _state.asStateFlow()
    private var job: Job? = null

    init { loadMore() }

    fun setMode(mode: BrowseMode) {
        if (mode == _state.value.mode && _state.value.items.isNotEmpty()) return
        job?.cancel()
        _state.value = BrowseState(mode = mode)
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
                    is BrowseMode.Search -> core.search(sourceId, mode.query, next)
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
                io { core.setInLibrary(manga.id, !card.inLibrary) }
            }.onSuccess { manga ->
                _state.update { s ->
                    s.copy(items = s.items.map { if (it.key == card.key) it.copy(inLibrary = manga.inLibrary) else it })
                }
                container.messages.show(if (manga.inLibrary) "Added \"${card.title}\" to library" else "Removed from library")
            }.onFailure { container.messages.show(it.userMessage()) }
        }
    }
}

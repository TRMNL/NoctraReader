package app.noctra.feature.details

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.noctra.AppContainer
import app.noctra.core.Chapter
import app.noctra.core.MangaWithChapters
import app.noctra.data.io
import app.noctra.data.userMessage
import kotlinx.coroutines.flow.MutableStateFlow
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
                }
                .onFailure { e -> _state.update { it.copy(refreshing = false, error = e) } }
        }
    }

    fun toggleLibrary() = mutate {
        val inLibrary = _state.value.data?.manga?.inLibrary ?: return@mutate
        core.setInLibrary(mangaId, !inLibrary)
        container.messages.show(if (inLibrary) "Removed from library" else "Added to library")
    }

    fun setRead(chapters: List<Chapter>, read: Boolean) = mutate { core.setChaptersRead(chapters.map { it.id }, read) }
    fun markPreviousRead(chapter: Chapter) = mutate { core.markPreviousRead(chapter.id) }
    fun toggleBookmark(chapter: Chapter) = mutate { core.setBookmarked(chapter.id, !chapter.bookmarked) }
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

package app.noctra.feature.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.noctra.AppContainer
import app.noctra.core.LibraryItem
import app.noctra.core.LibrarySort
import app.noctra.data.Loadable
import app.noctra.data.io
import app.noctra.data.userMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

/** Library tabs, worked out from reading progress. */
enum class LibraryFilter(val label: String) {
    All("All"),
    Reading("Reading"),
    Planned("Planned"),
    CaughtUp("Caught up");

    fun matches(item: LibraryItem): Boolean {
        val started = item.lastReadAt != null || item.unreadCount < item.totalChapters
        return when (this) {
            All -> true
            Reading -> started && item.unreadCount > 0u
            Planned -> !started
            CaughtUp -> item.totalChapters > 0u && item.unreadCount == 0u
        }
    }
}

/** The "Continue reading" card: the chapter to open next. */
data class ContinueReading(
    val mangaId: Long,
    val sourceId: String,
    val title: String,
    val coverUrl: String?,
    val chapterId: Long,
    val chapterTitle: String,
    /** 1-based page to resume at; 0 when the chapter has not been started. */
    val page: Int,
    /** 0 when unknown. */
    val pageCount: Int,
)

@OptIn(ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
class LibraryViewModel(private val container: AppContainer) : ViewModel() {
    private val core get() = container.core

    private val _query = MutableStateFlow("")
    val query = _query.asStateFlow()

    private val _sort = MutableStateFlow(LibrarySort.LAST_READ)
    val sort = _sort.asStateFlow()

    private val reloads = MutableStateFlow(0)

    private val _filter = MutableStateFlow(LibraryFilter.All)
    val filter = _filter.asStateFlow()

    private val _continueReading = MutableStateFlow<ContinueReading?>(null)
    val continueReading = _continueReading.asStateFlow()

    private val _updating = MutableStateFlow(false)
    val updating = _updating.asStateFlow()

    val items: StateFlow<Loadable<List<LibraryItem>>> =
        combine(_query.debounce(150.milliseconds), _sort, reloads) { q, s, _ -> q to s }
            .mapLatest { (q, s) ->
                runCatching { io { core.library(s, q.ifBlank { null }) } }
                    .fold({ Loadable.Ready(it) }, { Loadable.Failed(it) })
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Loadable.Loading)

    fun setQuery(q: String) { _query.value = q }
    fun setSort(s: LibrarySort) { _sort.value = s }
    fun setFilter(f: LibraryFilter) { _filter.value = f }

    fun reload() {
        reloads.value++
        viewModelScope.launch { _continueReading.value = runCatching { io { loadContinueReading() } }.getOrNull() }
    }

    /** The last series read: its open chapter, or the next one if that was finished. */
    private fun loadContinueReading(): ContinueReading? {
        val last = core.history(1u).firstOrNull() ?: return null
        if (!last.chapterRead) {
            return ContinueReading(
                last.mangaId, last.sourceId, last.mangaTitle, last.coverUrl, last.chapterId, last.chapterTitle,
                page = last.lastPage.toInt() + 1, pageCount = last.pageCount.toInt(),
            )
        }
        val next = core.nextChapter(last.mangaId) ?: return null
        return ContinueReading(
            last.mangaId, last.sourceId, last.mangaTitle, last.coverUrl, next.id, next.title,
            page = if (next.lastPage > 0u) next.lastPage.toInt() + 1 else 0, pageCount = next.pageCount.toInt(),
        )
    }

    /** Checks every library entry for new chapters. */
    fun updateLibrary() {
        if (_updating.value) return
        viewModelScope.launch {
            _updating.value = true
            runCatching { core.updateLibrary() }
                .onSuccess { r ->
                    val failed = if (r.failed.isEmpty()) "" else " · ${r.failed.size} failed"
                    container.messages.show(
                        when (r.newChapters) {
                            0u -> "No new chapters$failed"
                            1u -> "1 new chapter$failed"
                            else -> "${r.newChapters} new chapters$failed"
                        },
                    )
                }
                .onFailure { container.messages.show(it.userMessage()) }
            _updating.value = false
            reload()
        }
    }
}

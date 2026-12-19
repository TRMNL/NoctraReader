package app.noctra.feature.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.noctra.AppContainer
import app.noctra.core.Category
import app.noctra.core.LibraryItem
import app.noctra.core.LibrarySort
import app.noctra.core.NoctraCore
import app.noctra.data.Loadable
import app.noctra.data.io
import app.noctra.data.userMessage
import app.noctra.feature.downloads.Downloads
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds

/** Library tab showing every series. Category tabs use the category's id. */
const val ALL_TAB = -1L

/** Library tab for series with new chapters from the last updates. */
const val NEW_TAB = -2L

/** Library tab for series in no category. Category ids start at 1. */
const val UNCATEGORIZED_TAB = 0L

/** Reading-progress filter in the library menu, worked out from reading progress. */
enum class LibraryFilter(val label: String) {
    All("Any progress"),
    Reading("In progress"),
    Planned("Not started"),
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

/** Category names that count as "Plan to read", compared without case, spaces or dashes. */
private val PLAN_TO_READ_NAMES = setOf("plantoread", "toread", "planned", "readlater", "backlog")

private fun normalName(name: String) = name.lowercase().filter { it.isLetterOrDigit() }

/** The user's "Plan to read" category, if they made one. */
fun planToReadCategory(categories: List<Category>): Category? =
    categories.firstOrNull { normalName(it.name) == "plantoread" }
        ?: categories.firstOrNull { normalName(it.name) in PLAN_TO_READ_NAMES }

/**
 * Series "Surprise me" picks from: the "Plan to read" category when there is one,
 * otherwise every series not started yet.
 */
fun surprisePool(all: List<LibraryItem>, categories: List<Category>): List<LibraryItem> {
    val plan = planToReadCategory(categories)
    return if (plan != null) all.filter { plan.id in it.categoryIds } else all.filter(LibraryFilter.Planned::matches)
}

/** A random series from [pool], not [lastPick] again unless it is the only one. */
fun pickSurprise(pool: List<LibraryItem>, lastPick: Long?, random: Random = Random): LibraryItem? {
    val choices = pool.filter { it.mangaId != lastPick }.ifEmpty { pool }
    return choices.randomOrNull(random)
}

/** Drops series that have no chapters, for the "Hide series with no chapters" setting. */
internal fun withoutEmpty(items: List<LibraryItem>): List<LibraryItem> = items.filter { it.totalChapters > 0u }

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

    private val _tab = MutableStateFlow(ALL_TAB)
    /** [ALL_TAB], [NEW_TAB], [UNCATEGORIZED_TAB] or a category id. */
    val tab = _tab.asStateFlow()

    private val _categories = MutableStateFlow<List<Category>>(emptyList())
    val categories = _categories.asStateFlow()

    /** Series picked with a long press, to put in categories together. */
    private val _selected = MutableStateFlow<Set<Long>>(emptySet())
    val selected = _selected.asStateFlow()

    private val _continueReading = MutableStateFlow<ContinueReading?>(null)
    val continueReading = _continueReading.asStateFlow()

    private val _updating = MutableStateFlow(false)
    val updating = _updating.asStateFlow()

    val items: StateFlow<Loadable<List<LibraryItem>>> =
        combine(_query.debounce(150.milliseconds), _sort, reloads, container.settings.hideNoChapters.flow) { q, s, _, hide ->
            Triple(q, s, hide)
        }
            .mapLatest { (q, s, hide) ->
                runCatching { io { core.library(s, q.ifBlank { null }) } }
                    .map { all -> if (hide) withoutEmpty(all) else all }
                    .fold({ Loadable.Ready(it) }, { Loadable.Failed(it) })
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Loadable.Loading)

    fun setQuery(q: String) { _query.value = q }
    fun setSort(s: LibrarySort) { _sort.value = s }
    fun setFilter(f: LibraryFilter) { _filter.value = f }
    fun setTab(t: Long) { _tab.value = t }

    fun toggleSelected(mangaId: Long) = _selected.update { if (mangaId in it) it - mangaId else it + mangaId }
    fun selectAll(mangaIds: Collection<Long>) = _selected.update { it + mangaIds }
    fun clearSelection() { _selected.value = emptySet() }

    fun reload() {
        reloads.value++
        loadCategories()
        viewModelScope.launch { _continueReading.value = runCatching { io { core.continueReading() } }.getOrNull() }
    }

    private fun loadCategories() {
        viewModelScope.launch { runCatching { io { core.categories() } }.onSuccess { _categories.value = it } }
    }

    /** Runs a category change off the main thread, then re-reads the library. */
    private fun changeCategories(action: () -> Unit) {
        viewModelScope.launch {
            runCatching { io(action) }.onFailure { container.messages.show(it.userMessage()) }
            reload()
        }
    }

    fun createCategory(name: String) = changeCategories { core.createCategory(name) }
    fun renameCategory(category: Category, name: String) = changeCategories { core.renameCategory(category.id, name) }

    fun deleteCategory(category: Category) = changeCategories {
        core.deleteCategory(category.id)
        if (_tab.value == category.id) _tab.value = ALL_TAB
    }

    fun moveCategory(category: Category, up: Boolean) = changeCategories {
        val ids = _categories.value.map { it.id }.toMutableList()
        val from = ids.indexOf(category.id)
        val to = if (up) from - 1 else from + 1
        if (from < 0 || to !in ids.indices) return@changeCategories
        ids.add(to, ids.removeAt(from))
        core.reorderCategories(ids)
    }

    /** Puts the selected series in exactly [categoryIds], then leaves selection. */
    fun setSelectedCategories(categoryIds: Set<Long>) {
        val mangaIds = _selected.value.toList()
        clearSelection()
        changeCategories {
            core.setMangaCategories(mangaIds, categoryIds.toList())
            container.messages.show(if (mangaIds.size == 1) "Categories saved" else "Categories saved for ${mangaIds.size} series")
        }
    }

    private var lastSurprise: Long? = null

    /**
     * Picks a random series from "Plan to read" (or, with no such category, from series
     * not started yet) and opens it. Says so when there is nothing to pick.
     */
    fun surpriseMe(onOpenManga: (Long) -> Unit) {
        val all = (items.value as? Loadable.Ready)?.value ?: return
        val plan = planToReadCategory(_categories.value)
        val pick = pickSurprise(surprisePool(all, _categories.value), lastSurprise)
        if (pick == null) {
            container.messages.show(
                if (plan != null) "\"${plan.name}\" is empty. Add some series to it first."
                else "Nothing to pick: every series has been started. Make a \"Plan to read\" category to choose from.",
            )
            return
        }
        lastSurprise = pick.mangaId
        container.messages.show("Surprise! ${pick.title}")
        onOpenManga(pick.mangaId)
    }

    /** Checks every library entry for new chapters. */
    fun updateLibrary() {
        if (_updating.value) return
        viewModelScope.launch {
            _updating.value = true
            runCatching { core.updateLibrary(container.settings.updateSkipCompleted.value) }
                .onSuccess { r ->
                    val queued = Downloads.autoDownload(container.context, r)
                    val downloading = if (queued == 0) "" else " · $queued downloading"
                    val failed = if (r.failed.isEmpty()) "" else " · ${r.failed.size} failed"
                    val skipped = if (r.skipped == 0u) "" else " · ${r.skipped} completed skipped"
                    container.messages.show(
                        when (r.newChapters) {
                            0u -> "No new chapters"
                            1u -> "1 new chapter"
                            else -> "${r.newChapters} new chapters"
                        } + downloading + failed + skipped,
                    )
                    // Show what arrived: jump to the New tab when there is something in it.
                    if (r.newChapters > 0u) _tab.value = NEW_TAB
                }
                .onFailure { container.messages.show(it.userMessage()) }
            _updating.value = false
            reload()
        }
    }
}

/** The last series read: its open chapter, or the next one if that was finished. Blocking. */
fun NoctraCore.continueReading(): ContinueReading? {
    val last = history(1u).firstOrNull() ?: return null
    if (!last.chapterRead) {
        return ContinueReading(
            last.mangaId, last.sourceId, last.mangaTitle, last.coverUrl, last.chapterId, last.chapterTitle,
            page = last.lastPage.toInt() + 1, pageCount = last.pageCount.toInt(),
        )
    }
    val next = nextChapter(last.mangaId) ?: return null
    return ContinueReading(
        last.mangaId, last.sourceId, last.mangaTitle, last.coverUrl, next.id, next.title,
        page = if (next.lastPage > 0u) next.lastPage.toInt() + 1 else 0, pageCount = next.pageCount.toInt(),
    )
}

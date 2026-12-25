package app.noctra.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Casino
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.core.Category
import app.noctra.core.LibraryItem
import app.noctra.core.LibrarySort
import app.noctra.feature.sync.OnSynced
import app.noctra.data.CoreImage
import app.noctra.data.LibraryDisplay
import app.noctra.data.Loadable
import app.noctra.ui.components.CoverGrid
import app.noctra.ui.components.EmptyState
import app.noctra.ui.components.ErrorState
import app.noctra.ui.components.LoadingState
import app.noctra.ui.components.MangaRow
import app.noctra.ui.components.MangaTile
import app.noctra.ui.components.TopBarInsets
import app.noctra.ui.navigation.appContainer
import app.noctra.ui.navigation.noctraViewModel
import coil3.compose.AsyncImage

private val sortLabels = mapOf(
    LibrarySort.LAST_READ to "Last read",
    LibrarySort.LATEST_CHAPTER to "Latest chapter",
    LibrarySort.UNREAD to "Unread count",
    LibrarySort.TITLE to "Title",
    LibrarySort.DATE_ADDED to "Date added",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onOpenManga: (Long) -> Unit,
    onRead: (Long) -> Unit,
    onBrowse: () -> Unit,
    /** Searches every source for the library search text. */
    onSearchAll: (String) -> Unit = {},
) {
    val vm = noctraViewModel { LibraryViewModel(it) }
    val settings = appContainer().settings
    val unreadOnly by settings.unreadOnly.flow.collectAsStateWithLifecycle()
    val items by vm.items.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val sort by vm.sort.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val tab by vm.tab.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val continueReading by vm.continueReading.collectAsStateWithLifecycle()
    val updating by vm.updating.collectAsStateWithLifecycle()
    var searching by rememberSaveable { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var editingCategories by rememberSaveable { mutableStateOf(false) }
    var pickingCategories by rememberSaveable { mutableStateOf(false) }
    val selecting = selected.isNotEmpty()
    val scroll = TopAppBarDefaults.enterAlwaysScrollBehavior()
    val all = (items as? Loadable.Ready)?.value.orEmpty()
    // A deleted category's tab (or an emptied Uncategorized) falls back to All.
    val currentTab = tab.takeIf { t ->
        when (t) {
            ALL_TAB -> true
            NEW_TAB -> true
            UNCATEGORIZED_TAB -> categories.isNotEmpty() && all.any { it.categoryIds.isEmpty() }
            else -> categories.any { it.id == t }
        }
    } ?: ALL_TAB
    val visible = remember(all, currentTab, filter, unreadOnly) { visibleItems(all, currentTab, filter, unreadOnly) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.reload() }
    OnSynced { vm.reload() }
    BackHandler(enabled = selecting) { vm.clearSelection() }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            if (selecting) SelectionBar(
                count = selected.size,
                onCancel = vm::clearSelection,
                onSelectAll = { vm.selectAll(visible.map { it.mangaId }) },
                onSetCategories = { pickingCategories = true },
            ) else {
            TopAppBar(
                windowInsets = TopBarInsets,
                scrollBehavior = scroll,
                navigationIcon = {
                    if (searching) {
                        IconButton(onClick = { searching = false; vm.setQuery("") }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close search")
                        }
                    }
                },
                title = {
                    if (searching) {
                        TextField(
                            value = query,
                            onValueChange = vm::setQuery,
                            placeholder = { Text("Search library") },
                            singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                            ),
                            trailingIcon = {
                                if (query.isNotEmpty()) {
                                    IconButton(onClick = { vm.setQuery("") }) { Icon(Icons.Default.Close, "Clear") }
                                }
                            },
                        )
                    } else {
                        Text("Library", style = MaterialTheme.typography.headlineMedium)
                    }
                },
                actions = {
                    if (!searching) IconButton(onClick = { searching = true }) { Icon(Icons.Default.Search, "Search") }
                    Box {
                        IconButton(onClick = { sortMenu = true }) { Icon(Icons.Outlined.Tune, "Sort and filter") }
                        DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                            MenuHeading("Sort by")
                            sortLabels.forEach { (value, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = { vm.setSort(value); sortMenu = false },
                                    trailingIcon = { if (value == sort) Icon(Icons.Default.Check, null) },
                                )
                            }
                            HorizontalDivider()
                            MenuHeading("Show")
                            LibraryFilter.entries.forEach { f ->
                                DropdownMenuItem(
                                    text = { Text(f.label) },
                                    onClick = { vm.setFilter(f); sortMenu = false },
                                    trailingIcon = { if (f == filter) Icon(Icons.Default.Check, null) },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Unread only") },
                                onClick = { settings.unreadOnly.set(!unreadOnly); sortMenu = false },
                                trailingIcon = { Checkbox(checked = unreadOnly, onCheckedChange = null) },
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Edit categories") },
                                onClick = { editingCategories = true; sortMenu = false },
                                trailingIcon = { Icon(Icons.Outlined.Folder, null) },
                            )
                            DropdownMenuItem(
                                text = { Text("Surprise me") },
                                onClick = { sortMenu = false; vm.surpriseMe(onOpenManga) },
                                trailingIcon = { Icon(Icons.Outlined.Casino, null) },
                            )
                            DropdownMenuItem(
                                text = { Text("Check for new chapters") },
                                onClick = { vm.updateLibrary(); sortMenu = false },
                                enabled = !updating,
                                trailingIcon = { Icon(Icons.Default.Refresh, null) },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background,
                ),
            )
            }
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = updating,
            onRefresh = vm::updateLibrary,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            when (val state = items) {
                Loadable.Loading -> LoadingState()
                is Loadable.Failed -> ErrorState(state.error, onRetry = vm::reload, onOpenWebView = {})
                is Loadable.Ready -> when {
                    state.value.isEmpty() && query.isNotBlank() -> EmptyState(
                        Icons.Default.Search,
                        "No matches",
                        "Nothing in your library matches \"$query\".",
                        action = { Button(onClick = { onSearchAll(query.trim()) }) { Text("Search all sources") } },
                    )
                    state.value.isEmpty() -> EmptyState(
                        Icons.Outlined.CollectionsBookmark,
                        "Your library is empty",
                        "Find a series in Browse and add it to your library to follow new chapters.",
                        action = { Button(onClick = onBrowse) { Text("Browse sources") } },
                    )
                    else -> LibraryContent(
                        all = state.value,
                        items = visible,
                        categories = categories,
                        tab = currentTab,
                        onTab = vm::setTab,
                        filter = filter,
                        selected = selected,
                        continueReading = continueReading.takeIf { !searching && !selecting },
                        onClick = { item -> if (selecting) vm.toggleSelected(item.mangaId) else onOpenManga(item.mangaId) },
                        onLongClick = { item -> vm.toggleSelected(item.mangaId) },
                        onRead = onRead,
                        onOpenManga = onOpenManga,
                    )
                }
            }
        }
    }

    if (editingCategories) {
        EditCategoriesDialog(
            categories = categories,
            onCreate = vm::createCategory,
            onRename = vm::renameCategory,
            onDelete = vm::deleteCategory,
            onMove = vm::moveCategory,
            onDismiss = { editingCategories = false },
        )
    }
    if (pickingCategories && selecting) {
        // Ticked to start with: the categories every selected series is already in.
        val initial = remember(selected, all) {
            all.filter { it.mangaId in selected }
                .map { it.categoryIds.toSet() }
                .reduceOrNull { a, b -> a intersect b }
                .orEmpty()
        }
        CategoryPickerDialog(
            title = if (selected.size == 1) "Categories" else "Categories for ${selected.size} series",
            categories = categories,
            initial = initial,
            onConfirm = { vm.setSelectedCategories(it); pickingCategories = false },
            onCreate = vm::createCategory,
            onDismiss = { pickingCategories = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionBar(count: Int, onCancel: () -> Unit, onSelectAll: () -> Unit, onSetCategories: () -> Unit) {
    TopAppBar(
        windowInsets = TopBarInsets,
        navigationIcon = { IconButton(onClick = onCancel) { Icon(Icons.Default.Close, "Cancel selection") } },
        title = { Text("$count selected") },
        actions = {
            IconButton(onClick = onSelectAll) { Icon(Icons.Outlined.SelectAll, "Select all") }
            IconButton(onClick = onSetCategories) { Icon(Icons.Outlined.Folder, "Set categories") }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    )
}

@Composable
private fun MenuHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
    )
}

private fun inTab(item: LibraryItem, tab: Long): Boolean = when (tab) {
    ALL_TAB -> true
    NEW_TAB -> item.newCount > 0u
    UNCATEGORIZED_TAB -> item.categoryIds.isEmpty()
    else -> tab in item.categoryIds
}

private fun visibleItems(all: List<LibraryItem>, tab: Long, filter: LibraryFilter, unreadOnly: Boolean): List<LibraryItem> =
    all.filter { inTab(it, tab) && filter.matches(it) && (!unreadOnly || it.unreadCount > 0u) }

/** One library tab: All, a category, or Uncategorized. */
private data class LibraryTab(val id: Long, val label: String, val count: Int)

/** Continue-reading card, category tabs and the library in the layout chosen in settings. */
@Composable
private fun LibraryContent(
    all: List<LibraryItem>,
    items: List<LibraryItem>,
    categories: List<Category>,
    tab: Long,
    onTab: (Long) -> Unit,
    filter: LibraryFilter,
    selected: Set<Long>,
    continueReading: ContinueReading?,
    onClick: (LibraryItem) -> Unit,
    onLongClick: (LibraryItem) -> Unit,
    onRead: (Long) -> Unit,
    onOpenManga: (Long) -> Unit,
) {
    val settings = appContainer().settings
    val display by settings.libraryDisplay.flow.collectAsStateWithLifecycle()
    val columns by settings.libraryColumns.flow.collectAsStateWithLifecycle()
    val badges by settings.unreadBadges.flow.collectAsStateWithLifecycle()
    val newBadges by settings.newBadges.flow.collectAsStateWithLifecycle()
    val unreadOnly by settings.unreadOnly.flow.collectAsStateWithLifecycle()
    val spotlight = app.noctra.ui.theme.LocalThemeLayout.current.spotlightLibrary
    val tabs = remember(all, categories, tab) {
        buildList {
            add(LibraryTab(ALL_TAB, "All", all.size))
            // New shows while something is new, and stays while open so it doesn't vanish under you.
            val fresh = all.count { it.newCount > 0u }
            if (fresh > 0 || tab == NEW_TAB) add(LibraryTab(NEW_TAB, "New", fresh))
            categories.forEach { c -> add(LibraryTab(c.id, c.name, all.count { c.id in it.categoryIds })) }
            val loose = all.count { it.categoryIds.isEmpty() }
            if (categories.isNotEmpty() && loose > 0) add(LibraryTab(UNCATEGORIZED_TAB, "Uncategorized", loose))
        }
    }
    val badge = { item: LibraryItem -> item.unreadCount.takeIf { badges && it > 0u }?.toString() }
    val selectedBorder = Modifier.border(3.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium)
    val newBadge = { item: LibraryItem -> item.newCount.takeIf { newBadges && it > 0u }?.let { "$it new" } }

    val header: @Composable () -> Unit = {
        Column {
            continueReading?.takeIf { spotlight }?.let { ContinueReadingCard(it, onRead = { onRead(it.chapterId) }, onOpen = { onOpenManga(it.mangaId) }) }
            if (tabs.size > 1) CategoryTabs(tabs, tab, onTab)
        }
    }
    val empty: @Composable () -> Unit = {
        val category = categories.firstOrNull { it.id == tab }
        val (title, text) = when {
            unreadOnly -> "All caught up" to "No series here with unread chapters. Turn off \"Unread only\" to see everything."
            tab == NEW_TAB -> "No new chapters" to "Chapters found when your library is checked for updates show up here until you read them."
            filter == LibraryFilter.Reading -> "Nothing in progress" to "Series you have started and not finished show up here."
            filter == LibraryFilter.Planned -> "Nothing unstarted" to "Series you have added but not started show up here."
            filter == LibraryFilter.CaughtUp -> "Nothing caught up yet" to "Series where you have read every chapter show up here."
            category != null -> "Nothing in ${category.name}" to "Long-press series in All to select them, then put them in this category."
            else -> "Nothing here" to ""
        }
        EmptyState(Icons.Outlined.CollectionsBookmark, title, text, modifier = Modifier.height(320.dp))
    }

    when (display) {
        LibraryDisplay.List -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "header") { header() }
            if (items.isEmpty()) item(key = "empty") { empty() }
            items(items, key = { it.mangaId }) { item ->
                MangaRow(
                    title = item.title,
                    coverUrl = item.coverUrl,
                    sourceId = item.sourceId,
                    subtitle = progressLabel(item),
                    badge = badge(item),
                    onClick = { onClick(item) },
                    onLongClick = { onLongClick(item) },
                    selected = item.mangaId in selected,
                    newBadge = newBadge(item),
                )
            }
        }
        LibraryDisplay.CompactGrid, LibraryDisplay.ComfortableGrid -> CoverGrid(
            columns = columns,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
        ) {
            fullWidth("header") { header() }
            if (items.isEmpty()) fullWidth("empty") { empty() }
            items(items, key = { it.mangaId }) { item ->
                MangaTile(
                    title = item.title,
                    coverUrl = item.coverUrl,
                    sourceId = item.sourceId,
                    badge = badge(item),
                    newBadge = newBadge(item),
                    titleBelow = display == LibraryDisplay.ComfortableGrid,
                    onClick = { onClick(item) },
                    onLongClick = { onLongClick(item) },
                    modifier = if (item.mangaId in selected) selectedBorder else Modifier,
                )
            }
        }
    }
}

private fun LazyGridScope.fullWidth(key: String, content: @Composable () -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }

private fun progressLabel(item: LibraryItem): String = when {
    item.totalChapters == 0u -> "No chapters yet"
    item.unreadCount == 0u -> "Caught up · ${item.totalChapters} chapters"
    else -> "${item.unreadCount} unread of ${item.totalChapters}"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CategoryTabs(tabs: List<LibraryTab>, selected: Long, onSelect: (Long) -> Unit) {
    PrimaryScrollableTabRow(
        selectedTabIndex = tabs.indexOfFirst { it.id == selected }.coerceAtLeast(0),
        edgePadding = 4.dp,
        containerColor = Color.Transparent,
        divider = { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)) },
        modifier = Modifier.padding(bottom = 12.dp),
    ) {
        tabs.forEach { t ->
            val active = t.id == selected
            Tab(
                selected = active,
                onClick = { onSelect(t.id) },
                selectedContentColor = MaterialTheme.colorScheme.onBackground,
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t.label, style = MaterialTheme.typography.titleSmall, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                        if (t.count > 0) {
                            Text(
                                "${t.count}",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }
                },
            )
        }
    }
}

/** Big cover-art card that resumes the last series read. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ContinueReadingCard(item: ContinueReading, onRead: () -> Unit, onOpen: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.large,
        color = scheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp).height(208.dp),
        onClick = onOpen,
    ) {
        Box {
            AsyncImage(
                model = item.coverUrl?.let { CoreImage(it, item.sourceId) },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.05f), 0.45f to Color.Black.copy(alpha = 0.25f), 1f to Color.Black.copy(alpha = 0.9f)),
                ),
            )
            Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (item.page > 0) "CONTINUE READING" else "UP NEXT",
                        style = MaterialTheme.typography.labelMedium,
                        letterSpacing = 1.5.sp,
                        color = Color.White.copy(alpha = 0.85f),
                    )
                    Text(
                        item.title,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val where = buildString {
                        // "Chapter 320: Long Name" -> "Chapter 320", so the page fits.
                        append(if (item.page > 0) item.chapterTitle.substringBefore(':') else item.chapterTitle)
                        if (item.page > 0) append(if (item.pageCount > 0) "  ·  Page ${item.page} of ${item.pageCount}" else "  ·  Page ${item.page}")
                    }
                    Text(where, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (item.page > 0 && item.pageCount > 0) {
                        LinearProgressIndicator(
                            progress = { item.page.toFloat() / item.pageCount },
                            color = scheme.primary,
                            trackColor = Color.White.copy(alpha = 0.25f),
                            drawStopIndicator = {},
                            modifier = Modifier.padding(top = 10.dp, end = 24.dp).fillMaxWidth().height(4.dp).clip(CircleShape),
                        )
                    }
                }
                Box(
                    Modifier.size(56.dp).clip(CircleShape).background(scheme.primary).clickable(onClick = onRead),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Default.PlayArrow, "Read", tint = scheme.onPrimary, modifier = Modifier.size(32.dp)) }
            }
        }
    }
}

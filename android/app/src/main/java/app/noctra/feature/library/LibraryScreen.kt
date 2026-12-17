package app.noctra.feature.library

import app.noctra.ui.components.TopBarInsets
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.outlined.CollectionsBookmark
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
import app.noctra.core.LibraryItem
import app.noctra.core.LibrarySort
import app.noctra.data.CoreImage
import app.noctra.data.LibraryDisplay
import app.noctra.data.Loadable
import app.noctra.ui.components.CoverGrid
import app.noctra.ui.components.EmptyState
import app.noctra.ui.components.ErrorState
import app.noctra.ui.components.LoadingState
import app.noctra.ui.components.MangaRow
import app.noctra.ui.components.MangaTile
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
fun LibraryScreen(onOpenManga: (Long) -> Unit, onRead: (Long) -> Unit, onBrowse: () -> Unit) {
    val vm = noctraViewModel { LibraryViewModel(it) }
    val settings = appContainer().settings
    val unreadOnly by settings.unreadOnly.flow.collectAsStateWithLifecycle()
    val items by vm.items.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val sort by vm.sort.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val continueReading by vm.continueReading.collectAsStateWithLifecycle()
    val updating by vm.updating.collectAsStateWithLifecycle()
    var searching by rememberSaveable { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    val scroll = TopAppBarDefaults.enterAlwaysScrollBehavior()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.reload() }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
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
                            sortLabels.forEach { (value, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = { vm.setSort(value); sortMenu = false },
                                    trailingIcon = { if (value == sort) Icon(Icons.Default.Check, null) },
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Unread only") },
                                onClick = { settings.unreadOnly.set(!unreadOnly); sortMenu = false },
                                trailingIcon = { Checkbox(checked = unreadOnly, onCheckedChange = null) },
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
                    )
                    state.value.isEmpty() -> EmptyState(
                        Icons.Outlined.CollectionsBookmark,
                        "Your library is empty",
                        "Find a series in Browse and add it to your library to follow new chapters.",
                        action = { Button(onClick = onBrowse) { Text("Browse sources") } },
                    )
                    else -> LibraryContent(
                        all = state.value,
                        filter = filter,
                        onFilter = vm::setFilter,
                        continueReading = continueReading.takeIf { !searching },
                        onOpenManga = onOpenManga,
                        onRead = onRead,
                    )
                }
            }
        }
    }
}

/** Continue-reading card, tabs and the library in the layout chosen in settings. */
@Composable
private fun LibraryContent(
    all: List<LibraryItem>,
    filter: LibraryFilter,
    onFilter: (LibraryFilter) -> Unit,
    continueReading: ContinueReading?,
    onOpenManga: (Long) -> Unit,
    onRead: (Long) -> Unit,
) {
    val settings = appContainer().settings
    val display by settings.libraryDisplay.flow.collectAsStateWithLifecycle()
    val columns by settings.libraryColumns.flow.collectAsStateWithLifecycle()
    val badges by settings.unreadBadges.flow.collectAsStateWithLifecycle()
    val newBadges by settings.newBadges.flow.collectAsStateWithLifecycle()
    val unreadOnly by settings.unreadOnly.flow.collectAsStateWithLifecycle()
    val spotlight = app.noctra.ui.theme.LocalThemeLayout.current.spotlightLibrary
    val counts = remember(all) { LibraryFilter.entries.associateWith { f -> all.count(f::matches) } }
    val items = remember(all, filter, unreadOnly) {
        all.filter { filter.matches(it) && (!unreadOnly || it.unreadCount > 0u) }
    }
    val badge = { item: LibraryItem -> item.unreadCount.takeIf { badges && it > 0u }?.toString() }
    val newBadge = { item: LibraryItem -> item.newCount.takeIf { newBadges && it > 0u }?.let { "$it new" } }

    val header: @Composable () -> Unit = {
        Column {
            continueReading?.takeIf { spotlight }?.let { ContinueReadingCard(it, onRead = { onRead(it.chapterId) }, onOpen = { onOpenManga(it.mangaId) }) }
            FilterTabs(filter, counts, onFilter)
        }
    }
    val empty: @Composable () -> Unit = {
        val (title, text) = when {
            unreadOnly -> "All caught up" to "No series here with unread chapters. Turn off \"Unread only\" to see everything."
            filter == LibraryFilter.New -> "No new chapters" to "Chapters found when your library is checked for updates show up here until you read them."
            filter == LibraryFilter.Reading -> "Nothing in progress" to "Series you have started and not finished show up here."
            filter == LibraryFilter.Planned -> "Nothing planned" to "Series you have added but not started show up here."
            filter == LibraryFilter.CaughtUp -> "Nothing caught up yet" to "Series where you have read every chapter show up here."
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
                    newBadge = newBadge(item),
                    onClick = { onOpenManga(item.mangaId) },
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
                    onClick = { onOpenManga(item.mangaId) },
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
private fun FilterTabs(selected: LibraryFilter, counts: Map<LibraryFilter, Int>, onSelect: (LibraryFilter) -> Unit) {
    PrimaryScrollableTabRow(
        selectedTabIndex = selected.ordinal,
        edgePadding = 4.dp,
        containerColor = Color.Transparent,
        divider = { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)) },
        modifier = Modifier.padding(bottom = 12.dp),
    ) {
        LibraryFilter.entries.forEach { f ->
            val active = f == selected
            Tab(
                selected = active,
                onClick = { onSelect(f) },
                selectedContentColor = MaterialTheme.colorScheme.onBackground,
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(f.label, style = MaterialTheme.typography.titleSmall, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                        val n = counts[f] ?: 0
                        if (n > 0) {
                            Text(
                                "$n",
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

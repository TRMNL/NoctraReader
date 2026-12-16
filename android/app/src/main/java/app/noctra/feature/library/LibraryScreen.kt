package app.noctra.feature.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.core.LibraryItem
import app.noctra.core.LibrarySort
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

private val sortLabels = mapOf(
    LibrarySort.LAST_READ to "Last read",
    LibrarySort.LATEST_CHAPTER to "Latest chapter",
    LibrarySort.UNREAD to "Unread count",
    LibrarySort.TITLE to "Title",
    LibrarySort.DATE_ADDED to "Date added",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(onOpenManga: (Long) -> Unit, onBrowse: () -> Unit) {
    val vm = noctraViewModel { LibraryViewModel(it) }
    val settings = appContainer().settings
    val unreadOnly by settings.unreadOnly.flow.collectAsStateWithLifecycle()
    val items by vm.items.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val sort by vm.sort.collectAsStateWithLifecycle()
    val updating by vm.updating.collectAsStateWithLifecycle()
    var searching by rememberSaveable { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    val scroll = TopAppBarDefaults.enterAlwaysScrollBehavior()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.reload() }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            TopAppBar(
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
                        Text("Library")
                    }
                },
                actions = {
                    if (!searching) IconButton(onClick = { searching = true }) { Icon(Icons.Default.Search, "Search") }
                    Box {
                        IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Sort") }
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
                        }
                    }
                    IconButton(onClick = vm::updateLibrary, enabled = !updating) {
                        Icon(Icons.Default.Refresh, "Check for new chapters")
                    }
                },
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
                    else -> LibraryItems(state.value, onOpenManga)
                }
            }
        }
    }
}

/** The library in the layout chosen in settings. */
@Composable
private fun LibraryItems(items: List<LibraryItem>, onOpenManga: (Long) -> Unit) {
    val settings = appContainer().settings
    val display by settings.libraryDisplay.flow.collectAsStateWithLifecycle()
    val columns by settings.libraryColumns.flow.collectAsStateWithLifecycle()
    val badges by settings.unreadBadges.flow.collectAsStateWithLifecycle()
    val unreadOnly by settings.unreadOnly.flow.collectAsStateWithLifecycle()
    val items = if (unreadOnly) items.filter { it.unreadCount > 0u } else items
    if (items.isEmpty()) {
        EmptyState(Icons.Outlined.CollectionsBookmark, "All caught up", "No series with unread chapters. Turn off the \"Unread only\" filter to see everything.")
        return
    }
    val badge = { item: LibraryItem -> item.unreadCount.takeIf { badges && it > 0u }?.toString() }
    when (display) {
        LibraryDisplay.List -> LazyColumn(Modifier.fillMaxSize()) {
            items(items, key = { it.mangaId }) { item ->
                MangaRow(
                    title = item.title,
                    coverUrl = item.coverUrl,
                    sourceId = item.sourceId,
                    badge = badge(item),
                    onClick = { onOpenManga(item.mangaId) },
                )
            }
        }
        LibraryDisplay.CompactGrid, LibraryDisplay.ComfortableGrid -> CoverGrid(columns = columns) {
            items(items, key = { it.mangaId }) { item ->
                MangaTile(
                    title = item.title,
                    coverUrl = item.coverUrl,
                    sourceId = item.sourceId,
                    badge = badge(item),
                    titleBelow = display == LibraryDisplay.ComfortableGrid,
                    onClick = { onOpenManga(item.mangaId) },
                )
            }
        }
    }
}

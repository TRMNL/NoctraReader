package app.noctra.feature.browse

import app.noctra.data.LOCAL_SOURCE_ID
import app.noctra.ui.components.TopBarInsets
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.AssistChip
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.core.FilterSelection
import app.noctra.data.BrowseCardSize
import app.noctra.core.Listing
import app.noctra.data.userMessage
import app.noctra.ui.components.CoverGrid
import app.noctra.ui.components.DuplicateDialog
import app.noctra.ui.components.EmptyState
import app.noctra.ui.components.ErrorState
import app.noctra.ui.components.LoadingState
import app.noctra.ui.components.BrowseCard
import app.noctra.ui.navigation.appContainer
import app.noctra.ui.navigation.noctraViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceScreen(
    sourceId: String,
    sourceName: String,
    onBack: () -> Unit,
    onOpenManga: (Long) -> Unit,
    onOpenWebView: (String) -> Unit,
    /** Opens the source already searching for this, as from global search. */
    initialQuery: String = "",
) {
    val vm = noctraViewModel(key = "$sourceId:$initialQuery") { SourceViewModel(it, sourceId, initialQuery) }
    val state by vm.state.collectAsStateWithLifecycle()
    val messages = appContainer().messages
    val scope = rememberCoroutineScope()
    var searchOpen by rememberSaveable { mutableStateOf(initialQuery.isNotBlank()) }
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var filtersOpen by remember { mutableStateOf(false) }
    val appliedFilters = (state.mode as? BrowseMode.Search)?.filters.orEmpty()
    // Filters and text search combine; with neither, the source's popular list shows.
    fun runSearch(text: String, filters: List<FilterSelection>) {
        vm.setMode(
            if (text.isBlank() && filters.isEmpty()) BrowseMode.List(Listing.POPULAR)
            else BrowseMode.Search(text.trim(), filters),
        )
    }
    val grid = rememberLazyGridState()
    val settings = appContainer().settings
    val cardSize by settings.browseCardSize.flow.collectAsStateWithLifecycle()
    var sizeMenu by remember { mutableStateOf(false) }

    // Infinite scroll: fetch the next page when the last rows come into view.
    val nearEnd by remember {
        derivedStateOf {
            val last = grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= grid.layoutInfo.totalItemsCount - 6
        }
    }
    LaunchedEffect(nearEnd, state.items.size) { if (nearEnd) vm.loadMore() }

    Scaffold(
        topBar = {
            TopAppBar(
                windowInsets = TopBarInsets,
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    if (searchOpen) {
                        TextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text("Search $sourceName") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                if (query.isNotBlank() || appliedFilters.isNotEmpty()) runSearch(query, appliedFilters)
                            }),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text(sourceName)
                    }
                },
                actions = {
                    if (searchOpen) {
                        IconButton(onClick = {
                            searchOpen = false
                            query = ""
                            vm.setMode(BrowseMode.List(Listing.POPULAR))
                        }) { Icon(Icons.Default.Close, "Close search") }
                    } else {
                        IconButton(onClick = { searchOpen = true }) { Icon(Icons.Default.Search, "Search") }
                    }
                    state.siteUrl?.let { url ->
                        IconButton(onClick = { onOpenWebView(url) }) { Icon(Icons.Outlined.OpenInBrowser, "Open site") }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            ) {
                // Card size sits first, at the top left, so it's easy to find.
                Box {
                    AssistChip(
                        onClick = { sizeMenu = true },
                        leadingIcon = { Icon(Icons.Outlined.GridView, null, Modifier.size(18.dp)) },
                        trailingIcon = { Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp)) },
                        label = { Text(cardSize.label) },
                    )
                    DropdownMenu(expanded = sizeMenu, onDismissRequest = { sizeMenu = false }) {
                        Text(
                            "Card size",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                        BrowseCardSize.entries.forEach { size ->
                            DropdownMenuItem(
                                text = { Text(size.label) },
                                onClick = {
                                    settings.browseCardSize.set(size)
                                    sizeMenu = false
                                },
                                trailingIcon = { if (size == cardSize) Icon(Icons.Default.Check, null) },
                            )
                        }
                    }
                }
                if (!searchOpen) {
                    val labels = if (sourceId == LOCAL_SOURCE_ID) "A–Z" to "Recently changed" else "Popular" to "Latest"
                    listOf(Listing.POPULAR to labels.first, Listing.LATEST to labels.second).forEach { (listing, label) ->
                        FilterChip(
                            selected = state.mode == BrowseMode.List(listing),
                            onClick = { vm.setMode(BrowseMode.List(listing)) },
                            label = { Text(label) },
                        )
                    }
                }
                if (state.filters.isNotEmpty()) {
                    FilterChip(
                        selected = appliedFilters.isNotEmpty(),
                        onClick = { filtersOpen = true },
                        leadingIcon = { Icon(Icons.Default.Tune, null) },
                        label = { Text(if (appliedFilters.isEmpty()) "Filters" else "Filters · ${appliedFilters.size}") },
                    )
                }
            }
            if (filtersOpen) {
                SourceFilterSheet(
                    filters = state.filters,
                    applied = appliedFilters,
                    onApply = { chosen ->
                        filtersOpen = false
                        runSearch(if (searchOpen) query else "", chosen)
                    },
                    onDismiss = { filtersOpen = false },
                )
            }

            val error = state.error
            when {
                state.items.isEmpty() && error != null ->
                    ErrorState(error, onRetry = vm::retry, onOpenWebView = onOpenWebView)
                state.items.isEmpty() && state.loading -> LoadingState()
                state.items.isEmpty() && !state.hasNext -> EmptyState(
                    Icons.Outlined.SearchOff,
                    "Nothing found",
                    when {
                        appliedFilters.isNotEmpty() -> "Try other filters."
                        state.mode is BrowseMode.Search -> "Try a different title."
                        sourceId == LOCAL_SOURCE_ID ->
                            "Put each series in its own folder inside the chosen folder, with CBZ, CBR, EPUB or PDF files or folders of images as chapters."
                        else -> "This source returned no titles."
                    },
                )
                else -> CoverGrid(
                    state = grid,
                    minCellWidth = cardSize.minWidth.dp,
                    spacing = if (cardSize == BrowseCardSize.Large) 14.dp else 10.dp,
                    contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 14.dp),
                ) {
                    items(state.items, key = { it.key }) { card ->
                        BrowseCard(
                            title = card.title,
                            coverUrl = card.coverUrl,
                            sourceId = card.sourceId,
                            inLibrary = card.inLibrary,
                            large = cardSize == BrowseCardSize.Large,
                            onClick = {
                                scope.launch {
                                    runCatching { vm.open(card) }
                                        .onSuccess(onOpenManga)
                                        .onFailure { messages.show(it.userMessage()) }
                                }
                            },
                            onLongClick = { vm.toggleLibrary(card) },
                        )
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            when {
                                state.loading -> CircularProgressIndicator()
                                error != null -> TextButton(onClick = vm::retry) { Text("Couldn't load more. Retry") }
                            }
                        }
                    }
                }
            }
        }
    }

    state.duplicate?.let { pending ->
        DuplicateDialog(
            existing = pending.existing,
            onMigrate = vm::migrateDuplicate,
            onAddAnyway = vm::addDuplicateAnyway,
            onDismiss = vm::dismissDuplicate,
        )
    }
}

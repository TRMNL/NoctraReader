package app.noctra.feature.browse

import app.noctra.ui.components.TopBarInsets
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.noctra.AppContainer
import app.noctra.core.MangaCard
import app.noctra.core.SourceItem
import app.noctra.data.Loadable
import app.noctra.data.io
import app.noctra.data.userMessage
import app.noctra.ui.components.MangaTile
import app.noctra.ui.navigation.noctraViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** One source's results in a global search. */
data class SourceResults(val source: SourceItem, val results: Loadable<List<MangaCard>>)

/** Searches every installed source at once; each row fills in as its source answers. */
class GlobalSearchViewModel(private val container: AppContainer) : ViewModel() {
    private val core get() = container.core
    private val _rows = MutableStateFlow<List<SourceResults>>(emptyList())
    val rows = _rows.asStateFlow()
    private var job: Job? = null

    fun search(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        job?.cancel()
        job = viewModelScope.launch {
            val sources = runCatching { io { core.sources() } }.getOrDefault(emptyList())
            _rows.value = sources.map { SourceResults(it, Loadable.Loading) }
            // A few at a time: many sources share hosts and rate limits.
            val permits = Semaphore(PARALLEL_SOURCES)
            sources.forEach { source ->
                launch {
                    val result = permits.withPermit { runCatching { core.search(source.id, q, 1u).items } }
                    val loaded = result.fold({ Loadable.Ready(it) }, { Loadable.Failed(it) })
                    _rows.update { rows -> rows.map { if (it.source.id == source.id) it.copy(results = loaded) else it } }
                }
            }
        }
    }

    suspend fun open(card: MangaCard): Long = io { core.openManga(card) }.id

    /** Moves [fromMangaId] to [card]; returns the new series' id, or null after showing the error. */
    suspend fun migrate(fromMangaId: Long, card: MangaCard, keepOld: Boolean): Long? =
        runCatching { core.migrateManga(fromMangaId, card, keepOld) }
            .onSuccess { r ->
                val progress = r.chaptersMatched + r.chaptersMarkedRead
                val tracks = if (r.tracksMoved > 0u) ", tracking kept" else ""
                container.messages.show("Migrated: progress kept for $progress chapters$tracks")
            }
            .onFailure { container.messages.show(it.userMessage()) }
            .getOrNull()?.mangaId

    private companion object {
        const val PARALLEL_SOURCES = 3
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlobalSearchScreen(
    onBack: () -> Unit,
    onOpenManga: (Long) -> Unit,
    /** Set to pick a new source for this series instead of opening results. */
    migrateFrom: Long? = null,
    initialQuery: String = "",
) {
    val vm = noctraViewModel(key = "search:$migrateFrom") { GlobalSearchViewModel(it) }
    val rows by vm.rows.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    val focus = remember { FocusRequester() }
    var target by remember { mutableStateOf<Pair<MangaCard, String>?>(null) }
    LaunchedEffect(Unit) {
        if (rows.isEmpty()) {
            if (query.isNotBlank()) vm.search(query) else focus.requestFocus()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                windowInsets = TopBarInsets,
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    TextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text(if (migrateFrom != null) "Find it on another source" else "Search all sources") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { vm.search(query) }),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        trailingIcon = {
                            if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Clear") }
                        },
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                },
                actions = { IconButton(onClick = { vm.search(query) }) { Icon(Icons.Default.Search, "Search") } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 16.dp)) {
            items(rows, key = { it.source.id }) { row ->
                Text(
                    row.source.name,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                )
                when (val results = row.results) {
                    Loadable.Loading -> Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    is Loadable.Failed -> Message(results.error.userMessage())
                    is Loadable.Ready -> if (results.value.isEmpty()) {
                        Message("No results")
                    } else {
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(results.value, key = { it.key }) { card ->
                                MangaTile(
                                    title = card.title,
                                    coverUrl = card.coverUrl,
                                    sourceId = card.sourceId,
                                    dimmed = card.inLibrary,
                                    titleBelow = true,
                                    onClick = {
                                        if (migrateFrom != null) {
                                            target = card to row.source.name
                                        } else {
                                            scope.launch { runCatching { vm.open(card) }.onSuccess(onOpenManga) }
                                        }
                                    },
                                    modifier = Modifier.width(112.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val picked = target
    if (migrateFrom != null && picked != null) {
        MigrateDialog(
            card = picked.first,
            sourceName = picked.second,
            onDismiss = { target = null },
            onMigrate = { keepOld -> vm.migrate(migrateFrom, picked.first, keepOld)?.let(onOpenManga) },
        )
    }
}

/** Confirms a migration; stays open, with a spinner, until it finishes. */
@Composable
private fun MigrateDialog(card: MangaCard, sourceName: String, onDismiss: () -> Unit, onMigrate: suspend (keepOld: Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    var keepOld by rememberSaveable { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text("Migrate to $sourceName?") },
        text = {
            Column {
                Text(
                    "\"${card.title}\" takes this series' place in your library, with your read chapters, " +
                        "reading position, history and tracking.",
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp).clickable(enabled = !working) { keepOld = !keepOld },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = keepOld, onCheckedChange = null, enabled = !working)
                    Text("Keep the old one in the library too", modifier = Modifier.padding(start = 12.dp))
                }
            }
        },
        confirmButton = {
            if (working) {
                CircularProgressIndicator(Modifier.padding(8.dp).width(24.dp).height(24.dp), strokeWidth = 2.dp)
            } else {
                TextButton(onClick = {
                    working = true
                    scope.launch {
                        onMigrate(keepOld)
                        working = false
                        onDismiss()
                    }
                }) { Text("Migrate") }
            }
        },
        dismissButton = { if (!working) TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Message(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

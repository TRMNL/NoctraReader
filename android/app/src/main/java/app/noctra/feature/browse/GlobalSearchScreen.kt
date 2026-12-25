package app.noctra.feature.browse

import app.noctra.ui.components.migratedMessage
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
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlin.coroutines.cancellation.CancellationException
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.noctra.data.verifyUrl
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

/** Which rows global search shows: only [withResults], and only these [languages] (empty = all). */
data class GlobalSearchFilter(val withResults: Boolean = false, val languages: Set<String> = emptySet())

/** Searches every installed source at once; each row fills in as its source answers. */
class GlobalSearchViewModel(private val container: AppContainer) : ViewModel() {
    private val core get() = container.core
    private val _rows = MutableStateFlow<List<SourceResults>>(emptyList())
    val rows = _rows.asStateFlow()
    private val _filter = MutableStateFlow(GlobalSearchFilter())
    val filter = _filter.asStateFlow()
    private var job: Job? = null
    private var searched = ""
    // A few at a time: many sources share hosts and rate limits.
    private val permits = Semaphore(PARALLEL_SOURCES)

    fun search(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        job?.cancel()
        searched = q
        job = viewModelScope.launch {
            val sources = runCatching { io { core.sources() } }.getOrDefault(emptyList())
            _rows.value = sources.map { SourceResults(it, Loadable.Loading) }
            // A language picked for an earlier search may not be installed any more.
            val langs = sources.map { it.lang }.toSet()
            _filter.update { it.copy(languages = it.languages intersect langs) }
            sources.forEach { source -> launch { searchOne(source, q) } }
        }
    }

    /** Searches [sourceId] again, after it failed. */
    fun retry(sourceId: String) {
        val source = _rows.value.firstOrNull { it.source.id == sourceId }?.source ?: return
        setResults(sourceId, Loadable.Loading)
        val q = searched
        viewModelScope.launch { searchOne(source, q) }
    }

    private suspend fun searchOne(source: SourceItem, q: String) {
        val result = permits.withPermit { runCatching { core.search(source.id, q, 1u).items } }
        // A newer search has taken over these rows.
        if (q != searched || result.exceptionOrNull() is CancellationException) return
        setResults(source.id, result.fold({ Loadable.Ready(it) }, { Loadable.Failed(it) }))
    }

    private fun setResults(sourceId: String, results: Loadable<List<MangaCard>>) {
        _rows.update { rows -> rows.map { if (it.source.id == sourceId) it.copy(results = results) else it } }
    }

    fun setWithResults(on: Boolean) = _filter.update { it.copy(withResults = on) }

    fun toggleLanguage(lang: String) = _filter.update {
        it.copy(languages = if (lang in it.languages) it.languages - lang else it.languages + lang)
    }

    suspend fun open(card: MangaCard): Long = io { core.openManga(card) }.id

    /** Moves [fromMangaId] to [card]; returns the new series' id, or null after showing the error. */
    suspend fun migrate(fromMangaId: Long, card: MangaCard, keepOld: Boolean): Long? =
        runCatching { core.migrateManga(fromMangaId, card, keepOld) }
            .onSuccess { container.messages.show(migratedMessage(it)) }
            .onFailure { container.messages.show(it.userMessage()) }
            .getOrNull()?.mangaId

    private companion object {
        const val PARALLEL_SOURCES = 5
    }
}

/** Sources with results first, then those still searching, then no results, then errors. */
internal fun orderRows(rows: List<SourceResults>, filter: GlobalSearchFilter): List<SourceResults> =
    rows.filter { row ->
        (filter.languages.isEmpty() || row.source.lang in filter.languages) &&
            (!filter.withResults || (row.results as? Loadable.Ready)?.value?.isNotEmpty() == true)
    }.sortedBy { row ->
        when (val r = row.results) {
            is Loadable.Ready -> if (r.value.isNotEmpty()) 0 else 2
            Loadable.Loading -> 1
            is Loadable.Failed -> 3
        }
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlobalSearchScreen(
    onBack: () -> Unit,
    onOpenManga: (Long) -> Unit,
    /** Opens one source's own search for the query, to see more than its first page. */
    onOpenSource: (SourceItem, String) -> Unit = { _, _ -> },
    /** Set to pick a new source for this series instead of opening results. */
    migrateFrom: Long? = null,
    initialQuery: String = "",
    /** Opens a site in the app's browser, to pass a Cloudflare check. */
    onOpenWebView: (String) -> Unit = {},
) {
    val vm = noctraViewModel(key = "search:$migrateFrom:$initialQuery") { GlobalSearchViewModel(it) }
    // The source whose site was opened to pass a browser check; searched again on return.
    var verifying by rememberSaveable { mutableStateOf<String?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        verifying?.let(vm::retry)
        verifying = null
    }
    val rows by vm.rows.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    // The text the rows below are for; the field may have been edited since.
    var searched by rememberSaveable { mutableStateOf(initialQuery.trim()) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var target by remember { mutableStateOf<Pair<MangaCard, String>?>(null) }
    fun runSearch() {
        if (query.isBlank()) return
        searched = query.trim()
        keyboard?.hide()
        vm.search(query)
    }
    LaunchedEffect(Unit) {
        if (rows.isEmpty()) {
            if (query.isNotBlank()) runSearch() else focus.requestFocus()
        }
    }
    val shown = remember(rows, filter) { orderRows(rows, filter) }
    val done = rows.count { it.results !is Loadable.Loading }
    val withResults = rows.count { (it.results as? Loadable.Ready)?.value?.isNotEmpty() == true }
    val languages = remember(rows) { rows.map { it.source.lang }.distinct().sorted() }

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
                        keyboardActions = KeyboardActions(onSearch = { runSearch() }),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        trailingIcon = {
                            if (query.isNotEmpty()) IconButton(onClick = { query = ""; focus.requestFocus() }) { Icon(Icons.Default.Close, "Clear") }
                        },
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                },
                actions = { IconButton(onClick = { runSearch() }) { Icon(Icons.Default.Search, "Search") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (rows.isNotEmpty()) {
                if (done < rows.size) {
                    LinearProgressIndicator(progress = { done.toFloat() / rows.size }, modifier = Modifier.fillMaxWidth())
                }
                Text(
                    if (done < rows.size) "Searching ${rows.size} sources · $done done · $withResults with results"
                    else "Found in $withResults of ${rows.size} sources",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        FilterChip(
                            selected = filter.withResults,
                            onClick = { vm.setWithResults(!filter.withResults) },
                            label = { Text("Has results") },
                        )
                    }
                    if (languages.size > 1) {
                        items(languages, key = { "lang:$it" }) { lang ->
                            FilterChip(
                                selected = lang in filter.languages,
                                onClick = { vm.toggleLanguage(lang) },
                                label = { Text(languageName(lang)) },
                            )
                        }
                    }
                }
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                if (rows.isNotEmpty() && shown.isEmpty()) {
                    item {
                        Message(if (done < rows.size) "Still searching..." else "No source matches these filters.")
                    }
                }
                items(shown, key = { it.source.id }) { row ->
                    Column(Modifier.animateItem()) {
                        SourceHeader(
                            row = row,
                            // In migration, tapping results picks the new source, so the header doesn't leave.
                            onOpen = if (migrateFrom == null && searched.isNotEmpty()) {
                                { onOpenSource(row.source, searched) }
                            } else {
                                null
                            },
                        )
                        when (val results = row.results) {
                            Loadable.Loading -> Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                            is Loadable.Failed -> Row(
                                Modifier.fillMaxWidth().padding(end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.weight(1f)) { Message(results.error.userMessage()) }
                                results.error.verifyUrl(row.source.baseUrl)?.let { url ->
                                    TextButton(onClick = { verifying = row.source.id; onOpenWebView(url) }) { Text("Verify") }
                                }
                                TextButton(onClick = { vm.retry(row.source.id) }) { Text("Retry") }
                            }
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
                                            badge = if (card.inLibrary) "In library" else null,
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

/** A source's name, language and result count; tapping it ([onOpen]) opens that source's own search. */
@Composable
private fun SourceHeader(row: SourceResults, onOpen: (() -> Unit)?) {
    val count = (row.results as? Loadable.Ready)?.value?.size
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier)
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(row.source.name, style = MaterialTheme.typography.titleMedium)
            Text(
                buildString {
                    append(row.source.lang.uppercase())
                    if (count != null && count > 0) append(" · ").append(if (count == 1) "1 result" else "$count results")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onOpen != null) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = "Open in ${row.source.name}",
                modifier = Modifier.padding(8.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "en" → "English"; codes Android doesn't know stay as they are, upper-cased. */
private fun languageName(code: String): String {
    if (code.isBlank() || code == "all" || code == "multi") return "Multi"
    val name = java.util.Locale.forLanguageTag(code).getDisplayLanguage(java.util.Locale.getDefault())
    return name.takeIf { it.isNotBlank() && !it.equals(code, ignoreCase = true) }
        ?.replaceFirstChar { it.titlecase(java.util.Locale.getDefault()) }
        ?: code.uppercase()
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

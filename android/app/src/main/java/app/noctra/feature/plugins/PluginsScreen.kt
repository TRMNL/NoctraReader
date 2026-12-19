package app.noctra.feature.plugins

import app.noctra.ui.components.TopBarInsets
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.core.PluginListing
import app.noctra.core.PluginRepo
import app.noctra.data.CoreImage
import app.noctra.data.Loadable
import app.noctra.extensions.ExtensionSettingsActivity
import app.noctra.ui.components.EmptyState
import app.noctra.ui.components.ErrorState
import app.noctra.ui.components.LoadingState
import app.noctra.ui.components.SectionHeader
import app.noctra.ui.navigation.appContainer
import app.noctra.ui.navigation.noctraViewModel
import coil3.compose.AsyncImage

/** The plugin list, shown as the Plugins tab of Browse, which passes its [tabs]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginsScreen(tabs: @Composable () -> Unit = {}) {
    val vm = noctraViewModel { PluginsViewModel(it) }
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val repos by vm.repos.collectAsStateWithLifecycle()
    val installedIds by vm.installed.collectAsStateWithLifecycle()
    val removing by vm.removing.collectAsStateWithLifecycle()
    val withSettings by vm.withSettings.collectAsStateWithLifecycle()
    var showRepos by rememberSaveable { mutableStateOf(false) }
    // Selection mode for removing several plugins at once: from the menu, or a long press
    // on an installed plugin.
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    fun stopSelecting() { selecting = false; selected = emptySet() }
    val toggle: (PluginListing) -> Unit = { p -> selected = if (p.id in selected) selected - p.id else selected + p.id }
    val startSelecting: (PluginListing) -> Unit = { p -> selecting = true; selected = selected + p.id }
    BackHandler(enabled = selecting) { stopSelecting() }
    var query by rememberSaveable { mutableStateOf("") }
    // The last language picked is kept between visits.
    val settings = appContainer().settings
    val savedLanguage by settings.pluginLanguage.flow.collectAsStateWithLifecycle()
    var readableOnly by rememberSaveable { mutableStateOf(true) }
    val context = LocalContext.current
    val openSite: (PluginListing) -> Unit = { plugin ->
        plugin.homeUrl?.let { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) } }
    }
    val openSettings: ((PluginListing) -> Unit) = { plugin ->
        context.startActivity(ExtensionSettingsActivity.intent(context, PluginsViewModel.packageOf(plugin), plugin.name))
    }
    val actions = RowActions(vm::install, vm::uninstall, openSite, openSettings, withSettings)

    Scaffold(
        topBar = {
            Column {
                if (selecting) {
                    TopAppBar(
                        windowInsets = TopBarInsets,
                        navigationIcon = { IconButton(onClick = ::stopSelecting) { Icon(Icons.Default.Close, "Cancel") } },
                        title = { Text(if (selected.isEmpty()) "Select plugins" else "${selected.size} selected") },
                        actions = {
                            val allSelected = installedIds.isNotEmpty() && selected.containsAll(installedIds)
                            IconButton(onClick = { selected = if (allSelected) emptySet() else installedIds.toSet() }) {
                                Icon(Icons.Outlined.SelectAll, if (allSelected) "Select none" else "Select all")
                            }
                            IconButton(enabled = selected.isNotEmpty(), onClick = { confirmRemove = true }) {
                                Icon(Icons.Outlined.Delete, "Remove selected")
                            }
                        },
                    )
                } else {
                    TopAppBar(
                        windowInsets = TopBarInsets,
                        title = { Text("Browse") },
                        actions = {
                            IconButton(onClick = { showRepos = true }) { Icon(Icons.Outlined.Hub, "Repositories") }
                            if (removing) {
                                CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
                            } else if (installedIds.isNotEmpty()) {
                                Box {
                                    IconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.MoreVert, "More") }
                                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                        DropdownMenuItem(
                                            text = { Text("Remove plugins") },
                                            leadingIcon = { Icon(Icons.Outlined.DeleteSweep, null) },
                                            onClick = { menuOpen = false; selecting = true },
                                        )
                                    }
                                }
                            }
                        },
                    )
                }
                if (!selecting) tabs()
            }
        },
    ) { padding ->
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = vm::refresh, modifier = Modifier.fillMaxSize().padding(padding)) {
            when (val state = catalog) {
                Loadable.Loading -> LoadingState()
                is Loadable.Failed -> ErrorState(state.error, onRetry = vm::refresh, onOpenWebView = {})
                is Loadable.Ready -> {
                    val all = state.value.plugins
                    // Extension lists such as Keiyoushi's add thousands of sites: search, language
                    // and "readable only" keep the list usable.
                    // English first, then the rest alphabetically.
                    val languages = remember(all) {
                        all.map { it.lang }.distinct().sortedWith(compareBy<String> { it != "en" }.thenBy { it })
                    }
                    // A saved language that no longer has sources shows everything.
                    val language = savedLanguage.takeIf { it.isNotEmpty() && it in languages }
                    val hasUnreadable = remember(all) { all.any { it.isBrowserOnly() } }
                    val plugins = remember(all, query, language, readableOnly) {
                        all.filter { p ->
                            (query.isBlank() || p.name.contains(query.trim(), ignoreCase = true) ||
                                p.description?.contains(query.trim(), ignoreCase = true) == true) &&
                                (language == null || p.lang == language) &&
                                (!readableOnly || !p.isBrowserOnly() || p.installedVersion != null)
                        }
                    }
                    val updates = plugins.filter { it.hasUpdate }
                    val installed = plugins.filter { it.installedVersion != null && !it.hasUpdate }
                    val available = plugins.filter { it.installedVersion == null }
                    if (all.isEmpty() && state.value.errors.isEmpty()) {
                        EmptyState(
                            Icons.Outlined.Extension,
                            "No plugins available",
                            "Add a plugin repository to see the sources it offers.",
                            action = { Button(onClick = { showRepos = true }) { Text("Manage repositories") } },
                        )
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            if (all.size > SEARCH_THRESHOLD) {
                                item(key = "filters") {
                                    CatalogFilters(
                                        query = query,
                                        onQuery = { query = it },
                                        languages = languages,
                                        language = language,
                                        onLanguage = { settings.pluginLanguage.set(it.orEmpty()) },
                                        showReadableToggle = hasUnreadable,
                                        readableOnly = readableOnly,
                                        onReadableOnly = { readableOnly = it },
                                    )
                                }
                            }
                            items(state.value.errors, key = { "err:" + it.repoUrl }) { err ->
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                                ) {
                                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Outlined.WarningAmber, null)
                                        Column(Modifier.padding(start = 12.dp)) {
                                            Text("Couldn't load a repository", style = MaterialTheme.typography.titleSmall)
                                            Text(err.repoUrl, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(err.message, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                            val selection = if (selecting) Selection(selected, toggle) else null
                            section("Updates", updates, busy, actions, selection, startSelecting)
                            section("Installed", installed, busy, actions, selection, startSelecting)
                            // Only installed plugins can be picked, so the rest hide while selecting.
                            if (!selecting) section("Available", available, busy, actions, null, startSelecting)
                            if (plugins.isEmpty() && all.isNotEmpty()) {
                                item(key = "no-matches") {
                                    Text(
                                        "Nothing matches. Try another search or language.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.padding(24.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmRemove) {
        val count = selected.size
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            icon = { Icon(Icons.Outlined.DeleteSweep, null) },
            title = { Text(if (count == 1) "Remove 1 plugin?" else "Remove $count plugins?") },
            text = {
                Text(
                    "Series in your library from ${if (count == 1) "it" else "them"} stay, but can't load new chapters " +
                        "until you install ${if (count == 1) "it" else "them"} again. Your repositories are kept.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    vm.uninstallSelected(selected)
                    stopSelecting()
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }

    if (showRepos) {
        ReposDialog(repos = repos, onAdd = vm::addRepo, onRemove = vm::removeRepo, onDismiss = { showRepos = false })
    }
}

/** What a row's buttons do. */
private class RowActions(
    val install: (PluginListing) -> Unit,
    val uninstall: (PluginListing) -> Unit,
    val openSite: (PluginListing) -> Unit,
    val openSettings: (PluginListing) -> Unit,
    /** Listing ids of installed extensions with settings. */
    val withSettings: Set<String>,
)

private fun androidx.compose.foundation.lazy.LazyListScope.section(
    title: String,
    plugins: List<PluginListing>,
    busy: Set<String>,
    actions: RowActions,
    selection: Selection?,
    onStartSelecting: (PluginListing) -> Unit,
) {
    if (plugins.isEmpty()) return
    item(key = "header:$title") { SectionHeader(title) }
    items(plugins, key = { "$title:${it.repoUrl}:${it.id}" }) { plugin ->
        PluginRow(plugin, plugin.id in busy, actions, selection, onStartSelecting)
    }
}

/** The plugins picked for removal, while the list is in selection mode. */
private class Selection(val ids: Set<String>, val onToggle: (PluginListing) -> Unit)

/** A site from an extension list that Noctra has no reader for: it can only be opened in the browser. */
private fun PluginListing.isBrowserOnly() = homeUrl != null && reader == null && !extension

/** Past this many entries the list gets a search field and filters. */
private const val SEARCH_THRESHOLD = 12

@Composable
private fun CatalogFilters(
    query: String,
    onQuery: (String) -> Unit,
    languages: List<String>,
    language: String?,
    onLanguage: (String?) -> Unit,
    showReadableToggle: Boolean,
    readableOnly: Boolean,
    onReadableOnly: (Boolean) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = onQuery,
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            placeholder = { Text("Search sources") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            var menu by remember { mutableStateOf(false) }
            Box {
                FilterChip(
                    selected = language != null,
                    onClick = { menu = true },
                    leadingIcon = { Icon(Icons.Outlined.Language, null, Modifier.size(18.dp)) },
                    label = { Text(language?.uppercase() ?: "All languages") },
                )
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("All languages") }, onClick = { onLanguage(null); menu = false })
                    languages.forEach { lang ->
                        DropdownMenuItem(text = { Text(lang.uppercase()) }, onClick = { onLanguage(lang); menu = false })
                    }
                }
            }
            if (showReadableToggle) {
                FilterChip(
                    selected = readableOnly,
                    onClick = { onReadableOnly(!readableOnly) },
                    label = { Text("Readable in Noctra") },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PluginRow(
    plugin: PluginListing,
    busy: Boolean,
    actions: RowActions,
    selection: Selection? = null,
    onStartSelecting: (PluginListing) -> Unit = {},
) {
    val onInstall = actions.install
    val onUninstall = actions.uninstall
    val onOpenSite = actions.openSite
    val installed = plugin.installedVersion != null
    val version = when {
        plugin.hasUpdate -> "v${plugin.installedVersion} → v${plugin.version}"
        plugin.installedVersion != null -> "v${plugin.installedVersion}"
        plugin.version.isEmpty() -> null
        else -> "v${plugin.version}"
    }
    val rowModifier = when {
        selection != null && installed -> Modifier.clickable { selection.onToggle(plugin) }
        installed && !busy -> Modifier.combinedClickable(onClick = {}, onLongClick = { onStartSelecting(plugin) })
        else -> Modifier
    }
    ListItem(
        modifier = rowModifier,
        leadingContent = { PluginIcon(plugin.iconUrl, Modifier.size(44.dp).clip(MaterialTheme.shapes.small)) },
        headlineContent = { Text(plugin.name) },
        supportingContent = {
            Column {
                Text(
                    buildString {
                        append(plugin.lang.uppercase())
                        version?.let { append(" · ").append(it) }
                        if (plugin.nsfw) append(" · 18+")
                    },
                )
                plugin.description?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall) }
                when {
                    plugin.extension -> Text(
                        "Extension from ${plugin.repoName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    plugin.reader != null -> Text(
                        "From ${plugin.repoName}, read with Noctra's ${plugin.reader} reader",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    plugin.isBrowserOnly() -> Text(
                        "From ${plugin.repoName}. Noctra can't read this site yet, so it opens in your browser",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!plugin.compatible) {
                    Text(
                        if (plugin.extension) "Built for another extension version" else "Needs a newer app version",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        trailingContent = {
            Box(contentAlignment = Alignment.Center) {
                when {
                    selection != null && installed ->
                        Checkbox(checked = plugin.id in selection.ids, onCheckedChange = { selection.onToggle(plugin) })
                    busy -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    !plugin.compatible -> {}
                    plugin.isBrowserOnly() && plugin.installedVersion == null ->
                        OutlinedButton(onClick = { onOpenSite(plugin) }) {
                            Icon(Icons.Outlined.OpenInBrowser, null, Modifier.size(18.dp))
                            Text("Open", Modifier.padding(start = 6.dp))
                        }
                    plugin.hasUpdate -> Button(onClick = { onInstall(plugin) }) { Text("Update") }
                    plugin.installedVersion != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        if (plugin.id in actions.withSettings) {
                            IconButton(onClick = { actions.openSettings(plugin) }) { Icon(Icons.Outlined.Settings, "Settings") }
                        }
                        OutlinedButton(onClick = { onUninstall(plugin) }) { Text("Remove") }
                    }
                    else -> FilledTonalButton(onClick = { onInstall(plugin) }) { Text("Install") }
                }
            }
        },
    )
}

@Composable
fun PluginIcon(url: String?, modifier: Modifier = Modifier) {
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
        if (url != null) {
            AsyncImage(model = CoreImage(url), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Outlined.Extension, null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun ReposDialog(
    repos: List<PluginRepo>,
    onAdd: (String) -> Unit,
    onRemove: (PluginRepo) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Plugin repositories") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (repos.isEmpty()) Text("No repositories yet.", style = MaterialTheme.typography.bodyMedium)
                repos.forEach { repo ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(repo.name, style = MaterialTheme.typography.titleSmall)
                            Text(repo.url, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { onRemove(repo) }) { Icon(Icons.Default.Delete, "Remove ${repo.name}") }
                    }
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("GitHub owner/repo or index URL") },
                    supportingText = {
                        Text(
                            "Mihon extension lists work too, such as github.com/keiyoushi/extensions. " +
                                "Extensions run on your phone, so only add lists you trust.",
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = input.isNotBlank(), onClick = { onAdd(input.trim()); input = "" }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

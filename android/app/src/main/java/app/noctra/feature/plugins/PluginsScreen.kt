package app.noctra.feature.plugins

import app.noctra.ui.components.TopBarInsets
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.key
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
fun PluginsScreen(tabs: @Composable () -> Unit = {}, onOpenWebView: (String) -> Unit = {}) {
    val vm = noctraViewModel { PluginsViewModel(it) }
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val repos by vm.repos.collectAsStateWithLifecycle()
    var showRepos by rememberSaveable { mutableStateOf(false) }
    // Counts how often "Make a plugin" was opened, so each time starts fresh.
    var makerOpened by rememberSaveable { mutableStateOf(0) }
    var showMaker by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    // The last language picked is kept between visits.
    val settings = appContainer().settings
    val savedLanguage by settings.pluginLanguage.flow.collectAsStateWithLifecycle()
    var readableOnly by rememberSaveable { mutableStateOf(true) }
    val context = LocalContext.current
    val openSite: (PluginListing) -> Unit = { plugin ->
        plugin.homeUrl?.let { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) } }
    }
    // A made plugin goes out as its plugin file; the friend pastes it into "Make a plugin".
    val share: (PluginListing) -> Unit = { plugin ->
        vm.share(plugin) { file ->
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "${plugin.name} plugin for Noctra")
                putExtra(Intent.EXTRA_TEXT, file)
            }
            runCatching { context.startActivity(Intent.createChooser(send, "Share ${plugin.name}")) }
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    windowInsets = TopBarInsets,
                    title = { Text("Browse") },
                    actions = {
                        IconButton(onClick = { makerOpened++; showMaker = true }) { Icon(Icons.Outlined.Build, "Make a plugin") }
                        IconButton(onClick = { showRepos = true }) { Icon(Icons.Outlined.Hub, "Repositories") }
                    },
                )
                tabs()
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
                            action = {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { showRepos = true }) { Text("Manage repositories") }
                                    OutlinedButton(onClick = { makerOpened++; showMaker = true }) { Text("Make a plugin") }
                                }
                            },
                        )
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            item(key = "maker") { MakerCard(onClick = { makerOpened++; showMaker = true }) }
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
                            section("Updates", updates, busy, vm::install, vm::uninstall, openSite, share)
                            section("Installed", installed, busy, vm::install, vm::uninstall, openSite, share)
                            section("Available", available, busy, vm::install, vm::uninstall, openSite, share)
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

    if (showMaker) {
        key(makerOpened) {
            MakePluginDialog(onDismiss = { showMaker = false }, onOpenSite = { showMaker = false; onOpenWebView(it) }, onAdded = vm::refresh)
        }
    }

    if (showRepos) {
        ReposDialog(repos = repos, onAdd = vm::addRepo, onRemove = vm::removeRepo, onDismiss = { showRepos = false })
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.section(
    title: String,
    plugins: List<PluginListing>,
    busy: Set<String>,
    onInstall: (PluginListing) -> Unit,
    onUninstall: (PluginListing) -> Unit,
    onOpenSite: (PluginListing) -> Unit,
    onShare: (PluginListing) -> Unit,
) {
    if (plugins.isEmpty()) return
    item(key = "header:$title") { SectionHeader(title) }
    items(plugins, key = { "$title:${it.repoUrl}:${it.id}" }) { plugin ->
        PluginRow(plugin, plugin.id in busy, onInstall, onUninstall, onOpenSite, onShare)
    }
}

/** A plugin made in the app with "Make a plugin". */
private fun PluginListing.isMade() = repoUrl.startsWith("made:")

/** The way in to "Make a plugin", at the top of the plugin list. */
@Composable
private fun MakerCard(onClick: () -> Unit) {
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Build, null)
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text("Make a plugin", style = MaterialTheme.typography.titleSmall)
                Text("Type a website's address and Noctra makes the plugin for you.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** A site from an extension list that Noctra has no reader for: it can only be opened in the browser. */
private fun PluginListing.isBrowserOnly() = homeUrl != null && reader == null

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

@Composable
private fun PluginRow(
    plugin: PluginListing,
    busy: Boolean,
    onInstall: (PluginListing) -> Unit,
    onUninstall: (PluginListing) -> Unit,
    onOpenSite: (PluginListing) -> Unit,
    onShare: (PluginListing) -> Unit,
) {
    val version = when {
        plugin.hasUpdate -> "v${plugin.installedVersion} → v${plugin.version}"
        plugin.installedVersion != null -> "v${plugin.installedVersion}"
        plugin.version.isEmpty() -> null
        else -> "v${plugin.version}"
    }
    ListItem(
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
                    plugin.isMade() -> Text(
                        "Made by you. Tap share to send it to a friend",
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
                    Text("Needs a newer app version", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        trailingContent = {
            Box(contentAlignment = Alignment.Center) {
                when {
                    busy -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    !plugin.compatible -> {}
                    plugin.isBrowserOnly() && plugin.installedVersion == null ->
                        OutlinedButton(onClick = { onOpenSite(plugin) }) {
                            Icon(Icons.Outlined.OpenInBrowser, null, Modifier.size(18.dp))
                            Text("Open", Modifier.padding(start = 6.dp))
                        }
                    plugin.hasUpdate -> Button(onClick = { onInstall(plugin) }) { Text("Update") }
                    plugin.installedVersion != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        if (plugin.isMade()) IconButton(onClick = { onShare(plugin) }) { Icon(Icons.Outlined.Share, "Share ${plugin.name}") }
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
                    supportingText = { Text("Mihon extension lists work too, such as github.com/keiyoushi/extensions") },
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

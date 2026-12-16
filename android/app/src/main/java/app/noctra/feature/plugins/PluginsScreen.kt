package app.noctra.feature.plugins

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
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
import app.noctra.ui.navigation.noctraViewModel
import coil3.compose.AsyncImage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginsScreen() {
    val vm = noctraViewModel { PluginsViewModel(it) }
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val repos by vm.repos.collectAsStateWithLifecycle()
    var showRepos by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Plugins") },
                actions = { IconButton(onClick = { showRepos = true }) { Icon(Icons.Outlined.Hub, "Repositories") } },
            )
        },
    ) { padding ->
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = vm::refresh, modifier = Modifier.fillMaxSize().padding(padding)) {
            when (val state = catalog) {
                Loadable.Loading -> LoadingState()
                is Loadable.Failed -> ErrorState(state.error, onRetry = vm::refresh, onOpenWebView = {})
                is Loadable.Ready -> {
                    val plugins = state.value.plugins
                    val updates = plugins.filter { it.hasUpdate }
                    val installed = plugins.filter { it.installedVersion != null && !it.hasUpdate }
                    val available = plugins.filter { it.installedVersion == null }
                    if (plugins.isEmpty() && state.value.errors.isEmpty()) {
                        EmptyState(
                            Icons.Outlined.Extension,
                            "No plugins available",
                            "Add a plugin repository to see the sources it offers.",
                            action = { Button(onClick = { showRepos = true }) { Text("Manage repositories") } },
                        )
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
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
                            section("Updates", updates, busy, vm::install, vm::uninstall)
                            section("Installed", installed, busy, vm::install, vm::uninstall)
                            section("Available", available, busy, vm::install, vm::uninstall)
                        }
                    }
                }
            }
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
) {
    if (plugins.isEmpty()) return
    item(key = "header:$title") { SectionHeader(title) }
    items(plugins, key = { "$title:${it.repoUrl}:${it.id}" }) { plugin ->
        PluginRow(plugin, plugin.id in busy, onInstall, onUninstall)
    }
}

@Composable
private fun PluginRow(
    plugin: PluginListing,
    busy: Boolean,
    onInstall: (PluginListing) -> Unit,
    onUninstall: (PluginListing) -> Unit,
) {
    val version = when {
        plugin.hasUpdate -> "v${plugin.installedVersion} → v${plugin.version}"
        plugin.installedVersion != null -> "v${plugin.installedVersion}"
        else -> "v${plugin.version}"
    }
    ListItem(
        leadingContent = { PluginIcon(plugin.iconUrl, Modifier.size(44.dp).clip(MaterialTheme.shapes.small)) },
        headlineContent = { Text(plugin.name) },
        supportingContent = {
            Column {
                Text(
                    buildString {
                        append(plugin.lang.uppercase()).append(" · ").append(version)
                        if (plugin.nsfw) append(" · 18+")
                    },
                )
                plugin.description?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall) }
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
                    plugin.hasUpdate -> Button(onClick = { onInstall(plugin) }) { Text("Update") }
                    plugin.installedVersion != null -> OutlinedButton(onClick = { onUninstall(plugin) }) { Text("Remove") }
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

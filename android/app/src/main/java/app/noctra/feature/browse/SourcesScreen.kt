package app.noctra.feature.browse

import app.noctra.ui.components.TopBarInsets
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.noctra.core.SourceItem
import app.noctra.data.Loadable
import app.noctra.data.io
import app.noctra.ui.components.EmptyState
import app.noctra.ui.components.ErrorState
import app.noctra.ui.components.LoadingState
import app.noctra.ui.navigation.appContainer
import app.noctra.feature.plugins.PluginIcon

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourcesScreen(
    onOpenSource: (SourceItem) -> Unit,
    onGetPlugins: () -> Unit,
    onSearchAll: () -> Unit,
    tabs: @Composable () -> Unit = {},
) {
    val core = appContainer().core
    var sources by remember { mutableStateOf<Loadable<List<SourceItem>>>(Loadable.Loading) }
    var reloads by remember { mutableStateOf(0) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { reloads++ }
    LaunchedEffect(reloads) {
        sources = runCatching { io { core.sources() } }.fold({ Loadable.Ready(it) }, { Loadable.Failed(it) })
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    windowInsets = TopBarInsets,
                    title = { Text("Browse") },
                    actions = {
                        if ((sources as? Loadable.Ready)?.value?.isNotEmpty() == true) {
                            IconButton(onClick = onSearchAll) { Icon(Icons.Default.Search, "Search all sources") }
                        }
                    },
                )
                tabs()
            }
        },
    ) { padding ->
        when (val state = sources) {
            Loadable.Loading -> LoadingState(Modifier.padding(padding))
            is Loadable.Failed -> ErrorState(state.error, onRetry = { reloads++ }, onOpenWebView = {}, modifier = Modifier.padding(padding))
            is Loadable.Ready -> if (state.value.isEmpty()) {
                EmptyState(
                    Icons.Outlined.Extension,
                    "No sources installed",
                    "Sources come from plugins. Install one to start browsing.",
                    modifier = Modifier.padding(padding),
                    action = { Button(onClick = onGetPlugins) { Text("Get plugins") } },
                )
            } else {
                LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                    items(state.value, key = { it.id }) { source ->
                        ListItem(
                            headlineContent = { Text(source.name) },
                            supportingContent = { Text("${source.lang.uppercase()} · v${source.version}") },
                            leadingContent = {
                                PluginIcon(source.iconUrl, Modifier.size(40.dp).clip(androidx.compose.material3.MaterialTheme.shapes.small))
                            },
                            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                            modifier = Modifier.clickable { onOpenSource(source) },
                        )
                    }
                }
            }
        }
    }
}

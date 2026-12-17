package app.noctra.feature.themes

import app.noctra.ui.components.TopBarInsets
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.BuildConfig
import app.noctra.core.ThemeListing
import app.noctra.data.Loadable
import app.noctra.data.ThemeMode
import app.noctra.data.userMessage
import app.noctra.ui.components.SectionHeader
import app.noctra.ui.navigation.appContainer
import app.noctra.ui.navigation.noctraViewModel
import app.noctra.ui.theme.AppTheme
import app.noctra.ui.theme.isDarkTheme

private val GUIDE_URL = "https://github.com/${BuildConfig.THEME_REPO}#make-a-theme-in-5-minutes"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemesScreen(onBack: () -> Unit) {
    val vm = noctraViewModel { ThemesViewModel(it) }
    val container = appContainer()
    val context = LocalContext.current
    val settings = container.settings
    val installed by vm.installed.collectAsStateWithLifecycle()
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val selectedId by settings.themeId.flow.collectAsStateWithLifecycle()
    val mode by settings.themeMode.flow.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var showRepos by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<AppTheme?>(null) }

    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.openInputStream(uri)!!.use { it.bufferedReader().readText() } }
                .onSuccess(vm::import)
                .onFailure { container.messages.show(it.userMessage()) }
        }
    }
    val openGuide = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GUIDE_URL))) }

    Scaffold(
        topBar = {
            TopAppBar(
                windowInsets = TopBarInsets,
                title = { Text("Themes") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = { importFile.launch(arrayOf("application/json", "text/plain", "*/*")) }) {
                        Icon(Icons.Outlined.FileOpen, "Import from file")
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Import from file") }, onClick = {
                                menu = false
                                importFile.launch(arrayOf("application/json", "text/plain", "*/*"))
                            })
                            DropdownMenuItem(text = { Text("Repositories") }, onClick = { menu = false; showRepos = true })
                            DropdownMenuItem(text = { Text("How to make a theme") }, onClick = { menu = false; openGuide() })
                        }
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 24.dp)) {
            item(key = "mode") {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    ThemeMode.entries.forEachIndexed { i, m ->
                        SegmentedButton(
                            selected = m == mode,
                            onClick = { settings.themeMode.set(m) },
                            shape = SegmentedButtonDefaults.itemShape(i, ThemeMode.entries.size),
                        ) { Text(if (m == ThemeMode.System) "System" else m.label) }
                    }
                }
            }
            item(key = "installed-header") { SectionHeader("Your themes") }
            item(key = "installed") {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(installed, key = { it.id }) { theme ->
                        ThemeCard(
                            theme = theme,
                            selected = theme.id == selectedId,
                            darkMode = isDarkTheme(mode, theme),
                            onClick = { vm.select(theme) },
                            onLongClick = if (theme.builtin) null else ({ removing = theme }),
                        )
                    }
                }
            }
            item(key = "store-header") { SectionHeader("Get themes") }
            when (val state = catalog) {
                Loadable.Loading -> item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                is Loadable.Failed -> item(key = "failed") { Message(state.error.userMessage(), onRetry = vm::refresh) }
                is Loadable.Ready -> {
                    state.value.errors.forEach { e ->
                        item(key = "error:${e.repoUrl}") { Message("${e.repoUrl}\n${e.message}", onRetry = vm::refresh) }
                    }
                    if (state.value.themes.isEmpty() && state.value.errors.isEmpty()) {
                        item(key = "empty") { Message("No theme repositories yet. Add one from the ⋮ menu.") }
                    }
                    items(state.value.themes, key = { "${it.repoUrl}|${it.id}" }) { listing ->
                        StoreRow(listing, installing = listing.id in busy, onInstall = { vm.install(listing) }, onApply = {
                            installed.firstOrNull { it.id == listing.id }?.let(vm::select)
                        })
                    }
                }
            }
            item(key = "make") {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Make your own", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "A theme is one small JSON file of colors. Start from the template, import it here to try it, then share it with a pull request.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = openGuide) { Text("Theme guide") }
                            FilledTonalButton(onClick = { importFile.launch(arrayOf("application/json", "text/plain", "*/*")) }) { Text("Import file") }
                        }
                    }
                }
            }
        }
    }

    removing?.let { theme ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${theme.name}?") },
            text = { Text(if (theme.source == "local") "It was imported from a file; import it again to get it back." else "You can install it again from Get themes.") },
            confirmButton = { TextButton(onClick = { vm.uninstall(theme); removing = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
    if (showRepos) RepositoriesDialog(vm, onDismiss = { showRepos = false })
}

/** A miniature of the app drawn in the theme's own colors. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ThemeCard(theme: AppTheme, selected: Boolean, darkMode: Boolean, onClick: () -> Unit, onLongClick: (() -> Unit)?) {
    val c = theme.scheme(darkMode)
    val corner = (theme.cornerRadius / 2).dp
    Column(Modifier.width(116.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(0.58f)
                .clip(RoundedCornerShape(16.dp))
                .border(
                    width = if (selected) 3.dp else 1.dp,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    shape = RoundedCornerShape(16.dp),
                )
                .background(c.background)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        ) {
            Column(Modifier.padding(10.dp)) {
                Box(Modifier.width(44.dp).height(7.dp).clip(CircleShape).background(c.onBackground))
                Spacer(Modifier.height(8.dp))
                if (theme.layout.spotlightLibrary) {
                    // Continue-reading card with a progress bar.
                    Box(Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(corner)).background(c.surfaceContainerHigh)) {
                        Box(Modifier.align(Alignment.BottomStart).padding(6.dp).width(40.dp).height(3.dp).clip(CircleShape).background(c.primary))
                        Box(Modifier.align(Alignment.CenterEnd).padding(6.dp).size(12.dp).clip(CircleShape).background(c.primary))
                    }
                    Spacer(Modifier.height(8.dp))
                }
                repeat(2) {
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.padding(bottom = 5.dp)) {
                        repeat(3) { i ->
                            Box(Modifier.weight(1f).aspectRatio(0.7f).clip(RoundedCornerShape(corner / 2)).background(if (i == 1) c.secondaryContainer else c.surfaceContainerHighest)) {
                                if (i == 0) Box(Modifier.align(Alignment.TopEnd).padding(2.dp).size(6.dp).clip(CircleShape).background(c.primary))
                            }
                        }
                    }
                }
            }
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(c.surfaceContainer).padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                repeat(4) { i -> Box(Modifier.size(8.dp).clip(CircleShape).background(if (i == 0) c.primary else c.onSurfaceVariant.copy(alpha = 0.5f))) }
            }
            if (selected) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(6.dp).size(20.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Default.Check, "Selected", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onPrimary) }
            }
        }
        Text(theme.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        Text(
            when {
                theme.light == null -> "Dark only"
                theme.dark == null -> "Light only"
                theme.builtin -> "Built in"
                theme.source == "local" -> "Imported"
                else -> theme.author.ifBlank { "Dark and light" }
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun StoreRow(listing: ThemeListing, installing: Boolean, onInstall: () -> Unit, onApply: () -> Unit) {
    ListItem(
        leadingContent = {
            Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
                listing.preview.take(3).reversed().forEach { hex ->
                    Box(
                        Modifier.size(26.dp).clip(CircleShape)
                            .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
                            .background(Color(android.graphics.Color.parseColor(hex))),
                    )
                }
            }
        },
        headlineContent = { Text(listing.name) },
        supportingContent = {
            Text(
                listOf(listing.author, listing.description).filter { it.isNotBlank() }.joinToString(" · "),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = {
            when {
                installing -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                listing.hasUpdate -> FilledTonalButton(onClick = onInstall) { Text("Update") }
                listing.installedVersion != null -> TextButton(onClick = onApply) { Text("Apply") }
                else -> FilledTonalButton(onClick = onInstall) { Text("Get") }
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@Composable
private fun Message(text: String, onRetry: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onRetry != null) TextButton(onClick = onRetry, contentPadding = PaddingValues(0.dp)) { Text("Retry") }
    }
}

@Composable
private fun RepositoriesDialog(vm: ThemesViewModel, onDismiss: () -> Unit) {
    val repos by vm.repos.collectAsStateWithLifecycle()
    var input by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Theme repositories") },
        text = {
            Column {
                repos.forEach { repo ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(repo.name, style = MaterialTheme.typography.bodyLarge)
                            Text(repo.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { vm.removeRepo(repo.url) }) { Icon(Icons.Default.Close, "Remove") }
                    }
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("GitHub owner/repo or index URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.addRepo(input.trim()); input = "" }, enabled = input.isNotBlank()) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

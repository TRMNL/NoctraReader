package app.noctra.feature.details

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.core.Chapter
import app.noctra.core.Manga
import app.noctra.core.MangaStatus
import app.noctra.data.CoreImage
import app.noctra.feature.tracking.TrackingSheet
import app.noctra.ui.components.ErrorState
import app.noctra.ui.components.LoadingState
import app.noctra.ui.components.MangaCover
import app.noctra.ui.navigation.noctraViewModel
import coil3.compose.AsyncImage
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailsScreen(
    mangaId: Long,
    onBack: () -> Unit,
    onRead: (Long) -> Unit,
    onOpenWebView: (String) -> Unit,
) {
    val vm = noctraViewModel(key = "details:$mangaId") { DetailsViewModel(it, mangaId) }
    val state by vm.state.collectAsStateWithLifecycle()
    var showTracking by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.loadLocal() }

    val data = state.data
    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    data?.manga?.url?.let { url ->
                        IconButton(onClick = { onOpenWebView(url) }) { Icon(Icons.Outlined.Public, "Open in browser") }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
        floatingActionButton = {
            val next = state.next
            if (next != null) {
                val started = data?.chapters?.any { it.read || it.lastPage > 0u } == true
                ExtendedFloatingActionButton(
                    onClick = { onRead(next.id) },
                    icon = { Icon(Icons.Default.PlayArrow, null) },
                    text = { Text(if (started) "Continue" else "Start reading") },
                )
            }
        },
    ) { padding ->
        when {
            data == null && state.error != null ->
                ErrorState(state.error!!, onRetry = vm::refresh, onOpenWebView = onOpenWebView, modifier = Modifier.padding(padding))
            data == null -> LoadingState(Modifier.padding(padding))
            else -> PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = vm::refresh, modifier = Modifier.fillMaxSize()) {
                val chapters = if (state.newestFirst) data.chapters else data.chapters.asReversed()
                LazyColumn(Modifier.fillMaxSize()) {
                    item(key = "header") { Header(data.manga, topPadding = padding.calculateTopPadding()) }
                    item(key = "actions") {
                        Actions(
                            manga = data.manga,
                            onToggleLibrary = vm::toggleLibrary,
                            onTracking = { showTracking = true },
                        )
                    }
                    item(key = "about") { About(data.manga) }
                    state.error?.let { error ->
                        item(key = "error") {
                            ErrorState(error, onRetry = vm::refresh, onOpenWebView = onOpenWebView, modifier = Modifier.heightIn(min = 260.dp))
                        }
                    }
                    item(key = "chapters-header") {
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${data.chapters.size} chapters", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            IconButton(onClick = vm::toggleOrder) { Icon(Icons.Outlined.SwapVert, "Reverse order") }
                        }
                    }
                    items(chapters, key = { it.id }) { chapter ->
                        ChapterRow(
                            chapter = chapter,
                            onClick = { onRead(chapter.id) },
                            onSetRead = { vm.setRead(listOf(chapter), it) },
                            onMarkPrevious = { vm.markPreviousRead(chapter) },
                            onBookmark = { vm.toggleBookmark(chapter) },
                        )
                    }
                    item(key = "fab-space") { Box(Modifier.height(96.dp)) }
                }
            }
        }
    }

    if (showTracking && data != null) {
        TrackingSheet(manga = data.manga, onDismiss = { showTracking = false })
    }
}

@Composable
private fun Header(manga: Manga, topPadding: androidx.compose.ui.unit.Dp) {
    Box(Modifier.fillMaxWidth()) {
        // Blurred cover backdrop fading into the background.
        AsyncImage(
            model = manga.coverUrl?.let { CoreImage(it, manga.sourceId) },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize().blur(24.dp).alpha(0.35f),
        )
        Box(
            Modifier.matchParentSize().background(
                Brush.verticalGradient(listOf(Color.Transparent, MaterialTheme.colorScheme.background)),
            ),
        )
        Row(Modifier.padding(start = 16.dp, end = 16.dp, top = topPadding + 8.dp, bottom = 16.dp)) {
            MangaCover(manga.coverUrl, manga.sourceId, manga.title, Modifier.width(112.dp))
            Column(Modifier.padding(start = 16.dp).align(Alignment.Bottom)) {
                Text(manga.title, style = MaterialTheme.typography.titleLarge, maxLines = 4, overflow = TextOverflow.Ellipsis)
                val people = (manga.authors + manga.artists).distinct().joinToString()
                if (people.isNotEmpty()) {
                    Text(people, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                }
                Text(
                    "${statusLabel(manga.status)} · ${manga.sourceId}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun Actions(manga: Manga, onToggleLibrary: () -> Unit, onTracking: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        ActionButton(
            icon = if (manga.inLibrary) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
            label = if (manga.inLibrary) "In library" else "Add to library",
            highlighted = manga.inLibrary,
            onClick = onToggleLibrary,
        )
        ActionButton(icon = Icons.Outlined.Sync, label = "Tracking", highlighted = false, onClick = onTracking)
    }
}

@Composable
private fun ActionButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, highlighted: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val tint = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            Icon(icon, null, tint = tint)
            Text(label, style = MaterialTheme.typography.labelMedium, color = tint, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun About(manga: Manga) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp).animateContentSize()) {
        manga.description?.let { text ->
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (expanded) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.combinedClickable(onClick = { expanded = !expanded }),
            )
        }
        if (manga.genres.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                manga.genres.forEach { AssistChip(onClick = {}, label = { Text(it) }) }
            }
        }
    }
}

@Composable
private fun ChapterRow(
    chapter: Chapter,
    onClick: () -> Unit,
    onSetRead: (Boolean) -> Unit,
    onMarkPrevious: () -> Unit,
    onBookmark: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Box {
        ListItem(
            headlineContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (chapter.bookmarked) {
                        Icon(Icons.Default.Bookmark, "Bookmarked", Modifier.size(16.dp).padding(end = 4.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                    Text(chapter.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
            supportingContent = {
                val parts = buildList {
                    chapter.uploadedAt?.let { add(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it * 1000))) }
                    if (!chapter.read && chapter.lastPage > 0u) add("Page ${chapter.lastPage + 1u}")
                }
                if (parts.isNotEmpty()) Text(parts.joinToString(" · "))
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier
                .alpha(if (chapter.read) 0.45f else 1f)
                .combinedClickable(onClick = onClick, onLongClick = { menu = true }),
        )
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(if (chapter.read) "Mark as unread" else "Mark as read") }, onClick = { onSetRead(!chapter.read); menu = false })
            DropdownMenuItem(text = { Text("Mark previous as read") }, onClick = { onMarkPrevious(); menu = false })
            DropdownMenuItem(text = { Text(if (chapter.bookmarked) "Remove bookmark" else "Bookmark") }, onClick = { onBookmark(); menu = false })
        }
    }
}

private fun statusLabel(status: MangaStatus) = when (status) {
    MangaStatus.ONGOING -> "Ongoing"
    MangaStatus.COMPLETED -> "Completed"
    MangaStatus.HIATUS -> "On hiatus"
    MangaStatus.CANCELLED -> "Cancelled"
    MangaStatus.UNKNOWN -> "Unknown status"
}

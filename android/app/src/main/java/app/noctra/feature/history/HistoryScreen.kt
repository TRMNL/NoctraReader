package app.noctra.feature.history

import app.noctra.feature.sync.OnSynced
import app.noctra.ui.components.TopBarInsets
import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.noctra.core.HistoryItem
import app.noctra.data.Loadable
import app.noctra.data.io
import app.noctra.ui.components.EmptyState
import app.noctra.ui.components.ErrorState
import app.noctra.ui.components.LoadingState
import app.noctra.ui.components.MangaCover
import app.noctra.ui.components.SectionHeader
import app.noctra.ui.navigation.appContainer
import kotlinx.coroutines.launch

/** Recently read series, newest first, grouped by day. Tapping one resumes reading. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(onOpenManga: (Long) -> Unit, onRead: (chapterId: Long) -> Unit, onOpenStats: () -> Unit) {
    val core = appContainer().core
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<Loadable<List<HistoryItem>>>(Loadable.Loading) }
    var reloads by remember { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { reloads++ }
    OnSynced { reloads++ }
    LaunchedEffect(reloads) {
        items = runCatching { io { core.history(LIMIT) } }.fold({ Loadable.Ready(it) }, { Loadable.Failed(it) })
    }
    val clear: (Long?) -> Unit = { mangaId ->
        scope.launch {
            io { core.clearHistory(mangaId) }
            reloads++
        }
    }
    // A finished chapter resumes at the next unread one, if there is one.
    val resume: (HistoryItem) -> Unit = { item ->
        scope.launch {
            val target = if (item.chapterRead) io { core.nextChapter(item.mangaId) }?.id else item.chapterId
            if (target != null) onRead(target) else onOpenManga(item.mangaId)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                windowInsets = TopBarInsets,
                title = { Text("History") },
                actions = {
                    IconButton(onClick = onOpenStats) { Icon(Icons.Outlined.Insights, "Reading stats") }
                    if ((items as? Loadable.Ready)?.value?.isNotEmpty() == true) {
                        IconButton(onClick = { confirmClear = true }) { Icon(Icons.Outlined.DeleteSweep, "Clear history") }
                    }
                },
            )
        },
    ) { padding ->
        when (val state = items) {
            Loadable.Loading -> LoadingState(Modifier.padding(padding))
            is Loadable.Failed -> ErrorState(state.error, onRetry = { reloads++ }, onOpenWebView = {}, modifier = Modifier.padding(padding))
            is Loadable.Ready -> if (state.value.isEmpty()) {
                EmptyState(
                    Icons.Outlined.History,
                    "Nothing read yet",
                    "Series you read show up here, so you can pick up where you left off.",
                    modifier = Modifier.padding(padding),
                )
            } else {
                LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                    state.value.groupBy { dayLabel(context, it.readAt) }.forEach { (day, entries) ->
                        item(key = "day:$day") { SectionHeader(day) }
                        items(entries, key = { it.mangaId }) { item ->
                            HistoryRow(item, onResume = { resume(item) }, onOpenManga = { onOpenManga(item.mangaId) }, onRemove = { clear(item.mangaId) })
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear history?") },
            text = { Text("Your reading progress and read chapters are kept.") },
            confirmButton = { TextButton(onClick = { clear(null); confirmClear = false }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun HistoryRow(item: HistoryItem, onResume: () -> Unit, onOpenManga: () -> Unit, onRemove: () -> Unit) {
    val progress = when {
        item.chapterRead -> "Finished"
        item.lastPage > 0u -> "Page ${item.lastPage + 1u}"
        else -> "Started"
    }
    val time = DateUtils.formatDateTime(LocalContext.current, item.readAt * 1000, DateUtils.FORMAT_SHOW_TIME)
    ListItem(
        leadingContent = {
            MangaCover(item.coverUrl, item.sourceId, contentDescription = item.mangaTitle, modifier = Modifier.width(48.dp).clickable(onClick = onOpenManga))
        },
        headlineContent = { Text(item.mangaTitle, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text("${item.chapterTitle} · $progress · $time", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        trailingContent = { IconButton(onClick = onRemove) { Icon(Icons.Outlined.DeleteOutline, "Remove from history") } },
        modifier = Modifier.clickable(onClick = onResume),
    )
}

/** "Today", "Yesterday", or the date. */
private fun dayLabel(context: Context, epochSeconds: Long): String {
    val millis = epochSeconds * 1000
    return when {
        DateUtils.isToday(millis) -> "Today"
        DateUtils.isToday(millis + DateUtils.DAY_IN_MILLIS) -> "Yesterday"
        else -> DateUtils.formatDateTime(context, millis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
    }
}

private const val LIMIT = 200u

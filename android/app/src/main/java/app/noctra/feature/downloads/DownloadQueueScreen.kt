package app.noctra.feature.downloads

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.Badge
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.ui.components.EmptyState
import app.noctra.ui.components.TopBarInsets
import app.noctra.ui.navigation.appContainer

/**
 * The download queue: what's downloading and what's next. Drag the handle to reorder,
 * pause and resume everything, and choose whether downloads wait for Wi-Fi.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadQueueScreen(onBack: () -> Unit, onOpenManga: (Long) -> Unit) {
    val context = LocalContext.current
    val settings = appContainer().settings
    val queue = remember { Downloads.queue(context) }
    val state by queue.state.collectAsStateWithLifecycle()
    val progress by queue.progress.collectAsStateWithLifecycle()
    val wifiOnly by settings.downloadOnlyOnWifi.flow.collectAsStateWithLifecycle()
    val network = rememberNetworkState()
    var menu by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                windowInsets = TopBarInsets,
                title = {
                    Column {
                        Text("Download queue")
                        if (state.items.isNotEmpty()) {
                            Text(
                                queueSummary(state),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    if (state.items.isNotEmpty()) {
                        IconButton(onClick = { Downloads.setPaused(context, !state.paused) }) {
                            if (state.paused) Icon(Icons.Default.PlayArrow, "Resume downloads") else Icon(Icons.Default.Pause, "Pause downloads")
                        }
                    }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("Only on Wi-Fi") },
                            trailingIcon = { Checkbox(checked = wifiOnly, onCheckedChange = null) },
                            onClick = {
                                settings.downloadOnlyOnWifi.set(!wifiOnly)
                                Downloads.start(context)
                            },
                        )
                        if (state.failedCount > 0) {
                            DropdownMenuItem(text = { Text("Retry failed") }, onClick = {
                                menu = false
                                queue.retryFailed()
                                Downloads.start(context)
                            })
                            DropdownMenuItem(text = { Text("Remove failed") }, onClick = { menu = false; queue.clearFailed() })
                        }
                        if (state.items.isNotEmpty()) {
                            DropdownMenuItem(text = { Text("Cancel all") }, onClick = { menu = false; queue.clear() })
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (state.items.isEmpty()) {
                EmptyState(
                    Icons.Outlined.Download,
                    "Nothing to download",
                    "Chapters you download from a series page wait here, in order.",
                )
                return@Column
            }
            QueueStatus(state, wifiOnly, network, onResume = { Downloads.setPaused(context, false) })
            QueueList(
                state = state,
                progress = progress,
                onOpenManga = onOpenManga,
                onReorder = { ids -> queue.reorder(ids); Downloads.start(context) },
                onMoveToTop = { queue.moveToTop(it); Downloads.start(context) },
                onMoveToBottom = queue::moveToBottom,
                onMoveSeriesToTop = { queue.moveSeriesToTop(it); Downloads.start(context) },
                onRetry = { item -> queue.add(listOf(item)); Downloads.start(context) },
                onRemove = { queue.remove(listOf(it)) },
                onRemoveSeries = queue::removeSeries,
            )
        }
    }
}

private fun queueSummary(state: QueueState): String = buildString {
    val waiting = state.waiting.size
    append(if (waiting == 1) "1 chapter" else "$waiting chapters")
    if (state.failedCount > 0) append(" · ${state.failedCount} failed")
    if (state.paused) append(" · paused")
}

/** Network the queue can use right now. */
private data class NetworkState(val connected: Boolean, val unmetered: Boolean)

@Composable
private fun rememberNetworkState(): NetworkState {
    val context = LocalContext.current
    var state by remember { mutableStateOf(NetworkState(connected = true, unmetered = Downloads.onUnmeteredNetwork(context))) }
    DisposableEffect(context) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        fun refresh() {
            val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
            state = NetworkState(
                connected = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true,
                unmetered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true,
            )
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refresh()
            override fun onLost(network: Network) = refresh()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refresh()
        }
        refresh()
        runCatching { cm?.registerDefaultNetworkCallback(callback) }
        onDispose { runCatching { cm?.unregisterNetworkCallback(callback) } }
    }
    return state
}

/** Why the queue isn't moving, when it isn't. */
@Composable
private fun QueueStatus(state: QueueState, wifiOnly: Boolean, network: NetworkState, onResume: () -> Unit) {
    val waiting = state.waiting
    val (icon, text) = when {
        waiting.isEmpty() -> return
        state.paused -> Icons.Default.Pause to "Paused. Tap to resume."
        !network.connected -> Icons.Outlined.WifiOff to "Waiting for a connection"
        !network.unmetered && waiting.all { wifiOnly || it.wifiOnly } -> Icons.Outlined.WifiOff to "Waiting for Wi-Fi"
        else -> return
    }
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth().then(if (state.paused) Modifier.clickable(onClick = onResume) else Modifier),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
            Spacer(Modifier.size(12.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

@Composable
private fun QueueList(
    state: QueueState,
    progress: DownloadProgress?,
    onOpenManga: (Long) -> Unit,
    onReorder: (List<Long>) -> Unit,
    onMoveToTop: (Long) -> Unit,
    onMoveToBottom: (Long) -> Unit,
    onMoveSeriesToTop: (Long) -> Unit,
    onRetry: (QueuedDownload) -> Unit,
    onRemove: (Long) -> Unit,
    onRemoveSeries: (Long) -> Unit,
) {
    val list = rememberLazyListState()
    val byId = state.items.associateBy { it.chapterId }
    // The order on screen. Follows the queue, except while a row is being dragged.
    val order = remember { mutableStateListOf<Long>() }
    val drag = remember { DragState() }
    LaunchedEffect(state.items) {
        if (drag.chapterId == null) {
            order.clear()
            order.addAll(state.items.map { it.chapterId })
        }
    }
    // Only rows still in the queue (one can finish mid-drag).
    val rows = order.mapNotNull { byId[it] }

    LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
        itemsIndexed(rows, key = { _, item -> item.chapterId }) { index, item ->
            val dragging = drag.chapterId == item.chapterId
            QueueRow(
                item = item,
                position = index + 1,
                progress = progress?.takeIf { it.chapterId == item.chapterId },
                dragging = dragging,
                handle = Modifier.pointerInput(item.chapterId) {
                    detectDragGestures(
                        onDragStart = { drag.start(item.chapterId) },
                        onDrag = { change, amount ->
                            change.consume()
                            drag.by(amount.y, order, list)
                        },
                        onDragEnd = { drag.end()?.let { onReorder(order.toList()) } },
                        onDragCancel = { drag.end()?.let { onReorder(order.toList()) } },
                    )
                },
                onOpenManga = { onOpenManga(item.mangaId) },
                onMoveToTop = { onMoveToTop(item.chapterId) },
                onMoveToBottom = { onMoveToBottom(item.chapterId) },
                onMoveSeriesToTop = { onMoveSeriesToTop(item.mangaId) },
                onRetry = { onRetry(item) },
                onRemove = { onRemove(item.chapterId) },
                onRemoveSeries = { onRemoveSeries(item.mangaId) },
                modifier = if (dragging) {
                    Modifier.zIndex(1f).graphicsLayer { translationY = drag.offset }
                } else {
                    Modifier.animateItem()
                },
            )
            HorizontalDivider()
        }
    }
}

/** The row being dragged and how far it is from its slot. */
private class DragState {
    var chapterId by mutableStateOf<Long?>(null)
        private set
    var offset by mutableFloatStateOf(0f)
        private set

    fun start(id: Long) {
        chapterId = id
        offset = 0f
    }

    /** Moves the row by [dy]; past half of a neighbour, the two swap places in [order]. */
    fun by(dy: Float, order: SnapshotStateList<Long>, list: LazyListState) {
        val id = chapterId ?: return
        offset += dy
        val at = order.indexOf(id)
        if (at < 0) return
        val visible = list.layoutInfo.visibleItemsInfo
        if (offset > 0 && at < order.lastIndex) {
            val next = visible.firstOrNull { it.index == at + 1 } ?: return
            if (offset > next.size / 2f) {
                order.add(at + 1, order.removeAt(at))
                offset -= next.size
            }
        } else if (offset < 0 && at > 0) {
            val previous = visible.firstOrNull { it.index == at - 1 } ?: return
            if (-offset > previous.size / 2f) {
                order.add(at - 1, order.removeAt(at))
                offset += previous.size
            }
        }
    }

    /** Ends the drag; returns the row that was dragged, if any. */
    fun end(): Long? = chapterId.also {
        chapterId = null
        offset = 0f
    }
}

@Composable
private fun QueueRow(
    item: QueuedDownload,
    position: Int,
    progress: DownloadProgress?,
    dragging: Boolean,
    handle: Modifier,
    onOpenManga: () -> Unit,
    onMoveToTop: () -> Unit,
    onMoveToBottom: () -> Unit,
    onMoveSeriesToTop: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
    onRemoveSeries: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Surface(modifier, tonalElevation = if (dragging) 6.dp else 0.dp, shadowElevation = if (dragging) 6.dp else 0.dp) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = if (dragging) scheme.surfaceContainerHigh else scheme.surface),
            leadingContent = {
                Icon(Icons.Default.DragHandle, "Drag to reorder", handle.padding(4.dp), tint = scheme.onSurfaceVariant)
            },
            overlineContent = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        item.mangaTitle.ifBlank { "#$position" },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.wifiOnly) Badge(containerColor = scheme.surfaceVariant) { Text("Wi-Fi") }
                }
            },
            headlineContent = { Text(item.chapterTitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                when {
                    item.failed -> Text(item.error ?: "Download failed", color = scheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    progress != null -> Column {
                        Text(if (progress.total > 0) "Page ${progress.done} of ${progress.total}" else "Starting…")
                        Spacer(Modifier.height(6.dp))
                        if (progress.total > 0) {
                            LinearProgressIndicator(progress = { progress.done.toFloat() / progress.total }, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                    else -> {}
                }
            },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (item.failed) {
                        IconButton(onClick = onRetry) { Icon(Icons.Default.ErrorOutline, "Retry", tint = scheme.error) }
                    }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Options") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Move to top") }, onClick = { menu = false; onMoveToTop() })
                        DropdownMenuItem(text = { Text("Move to bottom") }, onClick = { menu = false; onMoveToBottom() })
                        DropdownMenuItem(text = { Text("Move series to top") }, onClick = { menu = false; onMoveSeriesToTop() })
                        DropdownMenuItem(text = { Text("Open series") }, onClick = { menu = false; onOpenManga() })
                        DropdownMenuItem(text = { Text("Cancel") }, onClick = { menu = false; onRemove() })
                        DropdownMenuItem(text = { Text("Cancel series") }, onClick = { menu = false; onRemoveSeries() })
                    }
                }
            },
        )
    }
}

/** "Download queue" on the More screen, with how many chapters are waiting. */
@Composable
fun DownloadQueueItem(onOpen: () -> Unit) {
    val context = LocalContext.current
    val queue = remember { Downloads.queue(context) }
    val state by queue.state.collectAsStateWithLifecycle()
    val waiting = state.waiting.size
    ListItem(
        leadingContent = { Icon(Icons.Outlined.Download, null, tint = MaterialTheme.colorScheme.primary) },
        headlineContent = { Text("Download queue") },
        supportingContent = {
            Text(
                when {
                    waiting == 0 && state.failedCount > 0 -> "${state.failedCount} failed"
                    waiting == 0 -> "Nothing queued"
                    state.paused -> "$waiting waiting · paused"
                    else -> "$waiting downloading"
                },
            )
        },
        modifier = Modifier.clickable(onClick = onOpen),
    )
}

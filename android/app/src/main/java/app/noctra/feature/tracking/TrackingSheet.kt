package app.noctra.feature.tracking

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.core.Manga
import app.noctra.core.Track
import app.noctra.core.TrackStatus
import app.noctra.data.io
import app.noctra.ui.components.MangaCover
import app.noctra.ui.navigation.appContainer
import app.noctra.ui.navigation.noctraViewModel
import kotlinx.coroutines.launch

private val statusLabels = linkedMapOf(
    TrackStatus.READING to "Reading",
    TrackStatus.PLAN_TO_READ to "Plan to read",
    TrackStatus.COMPLETED to "Completed",
    TrackStatus.ON_HOLD to "On hold",
    TrackStatus.DROPPED to "Dropped",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackingSheet(manga: Manga, onDismiss: () -> Unit) {
    val container = appContainer()
    var services by remember { mutableStateOf<List<String>?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { services = io { container.core.trackers() } }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            val available = services
            when {
                available == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 16.dp))
                available.isEmpty() -> {
                    Text("Tracking", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "No tracker is configured in this build. Set a MyAnimeList or AniList client ID (see the README) and rebuild.",
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                }
                else -> {
                    val service = selected?.takeIf { it in available } ?: available.first()
                    if (available.size == 1) {
                        Text(TrackerLogin.displayName(service), style = MaterialTheme.typography.titleLarge)
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            available.forEach { s ->
                                FilterChip(
                                    selected = s == service,
                                    onClick = { selected = s },
                                    label = { Text(TrackerLogin.displayName(s)) },
                                )
                            }
                        }
                    }
                    key(service) { TrackerPane(manga, service) }
                }
            }
        }
    }
}

@Composable
private fun TrackerPane(manga: Manga, service: String) {
    val vm = noctraViewModel(key = "tracking:${manga.id}:$service") { TrackingViewModel(it, manga, service) }
    val state by vm.state.collectAsStateWithLifecycle()
    val container = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val name = TrackerLogin.displayName(service)

    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
    val track = state.track
    when {
        !state.loaded -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 16.dp))
        !state.configured -> Text(
            "$name isn't configured in this build. Set its client ID (see the README) and rebuild.",
            modifier = Modifier.padding(vertical = 16.dp),
        )
        state.account == null -> Column(Modifier.padding(vertical = 16.dp)) {
            Text("Sign in to sync your reading progress automatically.")
            Button(
                onClick = { scope.launch { TrackerLogin.start(context, container, service) } },
                modifier = Modifier.padding(top = 12.dp),
            ) { Text("Sign in to $name") }
        }
        track != null -> TrackEditor(
            track = track,
            serviceName = name,
            onStatus = { vm.update(status = it) },
            onScore = { vm.update(score = it) },
            onChapters = { vm.update(chapters = it) },
            onOpen = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(track.remoteUrl))) },
            onRemove = vm::unbind,
        )
        else -> {
            OutlinedTextField(
                value = state.query,
                onValueChange = vm::search,
                label = { Text("Search $name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            if (state.searching) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(state.results, key = { it.remoteId }) { result ->
                    ListItem(
                        leadingContent = { MangaCover(result.coverUrl, null, result.title, Modifier.width(48.dp)) },
                        headlineContent = { Text(result.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            Text(
                                listOfNotNull(
                                    result.mediaType?.replaceFirstChar { it.uppercase() },
                                    result.totalChapters?.let { "$it ch." },
                                    result.score?.let { "★ %.2f".format(it) },
                                ).joinToString(" · "),
                            )
                        },
                        modifier = Modifier.clickable { vm.bind(result) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackEditor(
    track: Track,
    serviceName: String,
    onStatus: (TrackStatus) -> Unit,
    onScore: (UInt) -> Unit,
    onChapters: (UInt) -> Unit,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(track.title, style = MaterialTheme.typography.titleMedium)

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            statusLabels.entries.take(3).forEach { (status, label) ->
                FilterChip(selected = track.status == status, onClick = { onStatus(status) }, label = { Text(label) })
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            statusLabels.entries.drop(3).forEach { (status, label) ->
                FilterChip(selected = track.status == status, onClick = { onStatus(status) }, label = { Text(label) })
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Chapters", modifier = Modifier.weight(1f))
            IconButton(onClick = { if (track.chaptersRead > 0u) onChapters(track.chaptersRead - 1u) }) { Icon(Icons.Default.Remove, "Fewer") }
            Text("${track.chaptersRead} / ${track.totalChapters?.toString() ?: "?"}", style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = { onChapters(track.chaptersRead + 1u) }) { Icon(Icons.Default.Add, "More") }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Score", modifier = Modifier.weight(1f))
            var open by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { open = true }) { Text(if (track.score == 0u) "–" else "${track.score} / 10") }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    (10 downTo 0).forEach { s ->
                        DropdownMenuItem(text = { Text(if (s == 0) "No score" else "$s") }, onClick = { onScore(s.toUInt()); open = false })
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onOpen) { Text("Open on $serviceName") }
            TextButton(onClick = onRemove) { Text("Stop tracking") }
        }
    }
}

package app.noctra.feature.details

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import app.noctra.feature.sync.OnSynced
import app.noctra.ui.components.DuplicateDialog
import app.noctra.ui.components.statusBarSpace
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkAdded
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.ListItem
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.core.Chapter
import app.noctra.core.Manga
import app.noctra.core.ForecastConfidence
import app.noctra.core.MangaStatus
import app.noctra.core.PageBookmark
import app.noctra.core.ReleaseForecast
import app.noctra.data.CoreImage
import app.noctra.data.LOCAL_SOURCE_ID
import app.noctra.feature.downloads.DownloadState
import app.noctra.feature.library.CategoryPickerDialog
import app.noctra.feature.tracking.TrackingSheet
import app.noctra.ui.components.ErrorState
import app.noctra.ui.components.rememberSiteUrl
import app.noctra.ui.components.LoadingState
import app.noctra.ui.navigation.noctraViewModel
import androidx.compose.ui.draw.blur
import app.noctra.ui.components.MangaCover
import app.noctra.ui.theme.LocalThemeLayout
import coil3.compose.AsyncImage
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailsScreen(
    mangaId: Long,
    onBack: () -> Unit,
    onRead: (Long) -> Unit,
    onReadAt: (chapterId: Long, page: Int) -> Unit,
    onOpenWebView: (String) -> Unit,
    onMigrate: (mangaId: Long, title: String) -> Unit,
    onOpenDownloads: () -> Unit = {},
) {
    val vm = noctraViewModel(key = "details:$mangaId") { DetailsViewModel(it, mangaId) }
    val state by vm.state.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    var showTracking by rememberSaveable { mutableStateOf(false) }
    var showPageBookmarks by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.loadLocal() }
    OnSynced { vm.loadLocal() }
    val list = rememberLazyListState()
    // The bar gets a background once the cover has scrolled away.
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 0 } }

    val banner = LocalThemeLayout.current.bannerDetails
    val data = state.data
    // Where "Verify in browser" goes when a failure looks like a Cloudflare check.
    val siteUrl = data?.manga?.url?.takeIf { it.startsWith("http") } ?: rememberSiteUrl(data?.manga?.sourceId)
    Scaffold(contentWindowInsets = WindowInsets(0)) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            // Tablets and open foldables: the series info on the left, its chapters on the right.
            val wide = maxWidth >= TWO_COLUMN_WIDTH
            when {
                data == null && state.error != null ->
                    ErrorState(state.error!!, onRetry = vm::refresh, onOpenWebView = onOpenWebView, siteUrl = siteUrl, modifier = Modifier.statusBarSpace().padding(top = 56.dp))
                data == null -> LoadingState()
                else -> PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = vm::refresh, modifier = Modifier.fillMaxSize()) {
                    val chapters = if (state.newestFirst) data.chapters else data.chapters.asReversed()
                    // The series' info, above the chapters (or beside them on wide screens).
                    val header: @Composable () -> Unit = {
                        Column {
                            if (banner) Hero(data.manga) else ClassicHeader(data.manga)
                            Actions(
                                next = state.next,
                                started = data.chapters.any { it.read || it.lastPage > 0u },
                                onRead = onRead,
                                onDownloadNext = vm::downloadNextUnread,
                                onDownloadAll = { vm.download(data.chapters) },
                                canDownload = data.manga.sourceId != LOCAL_SOURCE_ID,
                                onTracking = { showTracking = true },
                            )
                            state.error?.let { error ->
                                ErrorState(error, onRetry = vm::refresh, onOpenWebView = onOpenWebView, siteUrl = siteUrl, modifier = Modifier.heightIn(min = 260.dp))
                            }
                            if (state.pageBookmarks.isNotEmpty()) {
                                PageBookmarksRow(state.pageBookmarks, onClick = { showPageBookmarks = true })
                            }
                        }
                    }
                    val chapterItems: LazyListScope.() -> Unit = {
                        item(key = "chapters-header") {
                            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Chapters", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                Text(
                                    "${data.chapters.size}",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 8.dp).weight(1f),
                                )
                                IconButton(onClick = vm::toggleOrder) { Icon(Icons.Outlined.SwapVert, "Reverse order") }
                            }
                        }
                        state.forecast?.let { forecast ->
                            item(key = "forecast") { ForecastRow(forecast) }
                        }
                        items(chapters, key = { it.id }) { chapter ->
                            ChapterRow(
                                chapter = chapter,
                                download = downloads[chapter.id],
                                canDownload = data.manga.sourceId != LOCAL_SOURCE_ID,
                                onClick = { onRead(chapter.id) },
                                onDownload = { vm.download(listOf(chapter)) },
                                onDeleteDownload = { vm.deleteDownloads(listOf(chapter)) },
                                onSetRead = { vm.setRead(listOf(chapter), it) },
                                onMarkPrevious = { vm.markPreviousRead(chapter) },
                                onBookmark = { vm.toggleBookmark(chapter) },
                            )
                        }
                        item(key = "end-space") { Spacer(Modifier.height(32.dp)) }
                    }
                    if (wide) {
                        Row(Modifier.fillMaxSize()) {
                            Column(Modifier.weight(0.42f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                                header()
                                Spacer(Modifier.height(32.dp))
                            }
                            LazyColumn(
                                Modifier.weight(0.58f).fillMaxHeight().statusBarSpace().padding(top = 56.dp),
                                state = list,
                                content = chapterItems,
                            )
                        }
                    } else {
                        LazyColumn(Modifier.fillMaxSize(), state = list) {
                            item(key = "header") { header() }
                            chapterItems()
                        }
                    }
                }
            }
            TopButtons(
                manga = data?.manga,
                // Side by side, the chapters start below the bar, so it can stay clear.
                solid = scrolled && !wide,
                plain = !banner,
                onBack = onBack,
                onToggleLibrary = vm::toggleLibrary,
                onOpenWebView = onOpenWebView,
                onTracking = { showTracking = true },
                onCategories = { vm.showCategories(true) },
                onMigrate = { data?.manga?.let { onMigrate(it.id, it.title) } },
                hasDownloads = data?.chapters?.any { it.downloaded } == true,
                downloading = downloads.isNotEmpty(),
                onMarkAllRead = { data?.let { vm.setRead(it.chapters, true) } },
                onDeleteDownloads = { data?.let { vm.deleteDownloads(it.chapters) } },
                onCancelDownloads = vm::cancelDownloads,
                onOpenDownloads = onOpenDownloads,
            )
        }
    }

    if (showPageBookmarks && state.pageBookmarks.isNotEmpty()) {
        PageBookmarksSheet(
            bookmarks = state.pageBookmarks,
            onOpen = { b -> showPageBookmarks = false; onReadAt(b.chapterId, b.page.toInt()) },
            onDelete = vm::deletePageBookmark,
            onDismiss = { showPageBookmarks = false },
        )
    }
    if (showTracking && data != null) {
        TrackingSheet(manga = data.manga, onDismiss = { showTracking = false })
    }
    state.duplicate?.let { existing ->
        DuplicateDialog(
            existing = existing,
            onMigrate = vm::migrateHere,
            onAddAnyway = vm::addToLibrary,
            onDismiss = vm::dismissDuplicate,
        )
    }
    if (state.pickingCategories && data?.manga?.inLibrary == true) {
        CategoryPickerDialog(
            title = "Categories",
            categories = state.categories,
            initial = state.mangaCategories,
            onConfirm = vm::setCategories,
            onCreate = vm::createCategory,
            onDismiss = { vm.showCategories(false) },
        )
    }
}

/** Back, library and overflow buttons floating over the cover. */
/** Wide enough for the series info and its chapters side by side. */
private val TWO_COLUMN_WIDTH = 720.dp

@Composable
private fun TopButtons(
    manga: Manga?,
    solid: Boolean,
    /** Plain icons instead of dark circles, when there is no cover art behind them. */
    plain: Boolean,
    onBack: () -> Unit,
    onToggleLibrary: () -> Unit,
    onOpenWebView: (String) -> Unit,
    onTracking: () -> Unit,
    onCategories: () -> Unit,
    onMigrate: () -> Unit,
    hasDownloads: Boolean,
    downloading: Boolean,
    onMarkAllRead: () -> Unit,
    onDeleteDownloads: () -> Unit,
    onCancelDownloads: () -> Unit,
    onOpenDownloads: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val tint = if (plain) MaterialTheme.colorScheme.onSurface else Color.White
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (solid) MaterialTheme.colorScheme.surfaceContainer else Color.Transparent)
            .statusBarSpace()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", onBack, tint, plain)
        if (solid && manga != null) {
            Text(
                manga.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        if (manga != null) {
            RoundButton(
                if (manga.inLibrary) Icons.Outlined.BookmarkAdded else Icons.Outlined.BookmarkAdd,
                if (manga.inLibrary) "Remove from library" else "Add to library",
                onToggleLibrary,
                tint = if (manga.inLibrary) MaterialTheme.colorScheme.primary else tint,
                plain = plain,
            )
            Spacer(Modifier.width(8.dp))
            Box {
                RoundButton(Icons.Default.MoreVert, "More", onClick = { menu = true }, tint = tint, plain = plain)
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (manga.inLibrary) DropdownMenuItem(text = { Text("Categories") }, onClick = { menu = false; onCategories() })
                    DropdownMenuItem(text = { Text("Tracking") }, onClick = { menu = false; onTracking() })
                    DropdownMenuItem(text = { Text("Migrate to another source") }, onClick = { menu = false; onMigrate() })
                    manga.url?.let { url ->
                        DropdownMenuItem(text = { Text("Open in browser") }, onClick = { menu = false; onOpenWebView(url) })
                    }
                    DropdownMenuItem(text = { Text("Mark all as read") }, onClick = { menu = false; onMarkAllRead() })
                    if (downloading) {
                        DropdownMenuItem(text = { Text("Download queue") }, onClick = { menu = false; onOpenDownloads() })
                        DropdownMenuItem(text = { Text("Cancel downloads") }, onClick = { menu = false; onCancelDownloads() })
                    }
                    if (hasDownloads) DropdownMenuItem(text = { Text("Delete downloads") }, onClick = { menu = false; onDeleteDownloads() })
                }
            }
        }
    }
}

@Composable
private fun RoundButton(icon: ImageVector, description: String, onClick: () -> Unit, tint: Color = Color.White, plain: Boolean = false) {
    Surface(onClick = onClick, shape = CircleShape, color = if (plain) Color.Transparent else Color.Black.copy(alpha = 0.45f), modifier = Modifier.size(44.dp)) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, description, tint = tint) }
    }
}

/** Full-width cover art fading into the page, with the title over it. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun Hero(manga: Manga) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().heightIn(min = 440.dp)) {
        AsyncImage(
            model = manga.coverUrl?.let { CoreImage(it, manga.sourceId) },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alignment = Alignment.TopCenter,
            modifier = Modifier.matchParentSize(),
        )
        Box(
            Modifier.matchParentSize().background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.35f),
                    0.25f to Color.Transparent,
                    0.55f to scheme.background.copy(alpha = 0.55f),
                    0.8f to scheme.background,
                ),
            ),
        )
        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 20.dp).padding(top = 240.dp)) {
            Text(manga.title, style = MaterialTheme.typography.headlineLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                val people = (manga.authors + manga.artists).distinct().joinToString()
                if (people.isNotEmpty()) {
                    Text(people, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Text("  •  ", color = scheme.onSurfaceVariant)
                }
                Box(Modifier.size(8.dp).clip(CircleShape).background(statusColor(manga.status)))
                Text(statusLabel(manga.status), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp))
            }
            GenresAndAbout(manga)
        }
    }
}

/** Small cover beside the title over a soft blurred backdrop: the standard look. */
@Composable
private fun ClassicHeader(manga: Manga) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth()) {
        AsyncImage(
            model = manga.coverUrl?.let { CoreImage(it, manga.sourceId) },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize().blur(24.dp).alpha(0.3f),
        )
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent, scheme.background))))
        Column(Modifier.statusBarSpace().padding(start = 16.dp, end = 16.dp, top = 64.dp)) {
            Row {
                MangaCover(manga.coverUrl, manga.sourceId, manga.title, Modifier.width(112.dp))
                Column(Modifier.padding(start = 16.dp).align(Alignment.Bottom)) {
                    Text(manga.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    val people = (manga.authors + manga.artists).distinct().joinToString()
                    if (people.isNotEmpty()) {
                        Text(people, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(statusColor(manga.status)))
                        Text(statusLabel(manga.status), style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp))
                    }
                }
            }
            GenresAndAbout(manga)
        }
    }
}

/** Genre chips and the description, which expands on tap. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun GenresAndAbout(manga: Manga) {
    val scheme = MaterialTheme.colorScheme
    Column {
        if (manga.genres.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 12.dp)) {
                manga.genres.forEach { genre ->
                    Text(
                        genre,
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSecondaryContainer,
                        modifier = Modifier.clip(MaterialTheme.shapes.small).background(scheme.secondaryContainer).padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }
        manga.description?.let { text ->
            var expanded by rememberSaveable { mutableStateOf(false) }
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(top = 12.dp)
                    .animateContentSize()
                    .combinedClickable(onClick = { expanded = !expanded }),
            )
        }
    }
}

@Composable
private fun statusColor(status: MangaStatus): Color = when (status) {
    MangaStatus.ONGOING -> MaterialTheme.colorScheme.tertiary
    MangaStatus.COMPLETED -> MaterialTheme.colorScheme.primary
    MangaStatus.HIATUS -> Color(0xFFE0A030)
    MangaStatus.CANCELLED -> MaterialTheme.colorScheme.error
    MangaStatus.UNKNOWN -> MaterialTheme.colorScheme.outline
}

@Composable
private fun Actions(
    next: Chapter?,
    started: Boolean,
    onRead: (Long) -> Unit,
    onDownloadNext: (Int) -> Unit,
    onDownloadAll: () -> Unit,
    canDownload: Boolean,
    onTracking: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(
            onClick = { next?.let { onRead(it.id) } },
            enabled = next != null,
            shape = MaterialTheme.shapes.medium,
            contentPadding = ButtonDefaults.ContentPadding,
            modifier = Modifier.weight(1f).height(52.dp),
        ) {
            Icon(Icons.Default.PlayArrow, null)
            Text(
                when {
                    next == null -> "All caught up"
                    started -> "Resume ${next.title.substringBefore(':')}"
                    else -> "Start reading"
                },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        // Local files are already on the phone: nothing to download.
        if (canDownload) {
            Spacer(Modifier.width(10.dp))
            Box {
                FilledTonalIconButton(onClick = { menu = true }, modifier = Modifier.size(52.dp), shape = MaterialTheme.shapes.medium) {
                    Icon(Icons.Outlined.Download, "Download")
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Next chapter") }, onClick = { menu = false; onDownloadNext(1) })
                    DropdownMenuItem(text = { Text("Next 5 chapters") }, onClick = { menu = false; onDownloadNext(5) })
                    DropdownMenuItem(text = { Text("All unread") }, onClick = { menu = false; onDownloadNext(Int.MAX_VALUE) })
                    DropdownMenuItem(text = { Text("Everything") }, onClick = { menu = false; onDownloadAll() })
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        FilledTonalIconButton(onClick = onTracking, modifier = Modifier.size(52.dp), shape = MaterialTheme.shapes.medium) {
            Icon(Icons.Outlined.Sync, "Tracking")
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChapterRow(
    chapter: Chapter,
    download: DownloadState?,
    canDownload: Boolean,
    onClick: () -> Unit,
    onDownload: () -> Unit,
    onDeleteDownload: () -> Unit,
    onSetRead: (Boolean) -> Unit,
    onMarkPrevious: () -> Unit,
    onBookmark: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val inProgress = !chapter.read && chapter.lastPage > 0u
    Box {
        Column(Modifier.padding(horizontal = 12.dp)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(if (inProgress) scheme.surfaceContainer else Color.Transparent)
                    .combinedClickable(onClick = onClick, onLongClick = { menu = true })
                    .alpha(if (chapter.read) 0.5f else 1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Accent bar on the chapter being read.
                Box(Modifier.width(3.dp).height(64.dp).background(if (inProgress) scheme.primary else Color.Transparent))
                Column(Modifier.weight(1f).padding(start = 9.dp, top = 10.dp, bottom = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (chapter.bookmarked) {
                            Icon(Icons.Default.Bookmark, "Bookmarked", Modifier.size(16.dp).padding(end = 4.dp), tint = scheme.primary)
                        }
                        Text(chapter.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                        chapter.uploadedAt?.let {
                            Text(
                                DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it * 1000)),
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        if (inProgress) {
                            Spacer(Modifier.weight(1f))
                            val page = chapter.lastPage.toInt() + 1
                            val total = chapter.pageCount.toInt()
                            Text(
                                if (total > 0) "$page / $total pages" else "Page $page",
                                style = MaterialTheme.typography.labelMedium,
                                color = scheme.primary,
                            )
                        }
                    }
                    if (inProgress && chapter.pageCount > 0u) {
                        LinearProgressIndicator(
                            progress = { (chapter.lastPage.toFloat() + 1f) / chapter.pageCount.toFloat() },
                            color = scheme.primary,
                            trackColor = scheme.surfaceContainerHighest,
                            drawStopIndicator = {},
                            modifier = Modifier.padding(top = 6.dp).fillMaxWidth().height(3.dp).clip(CircleShape),
                        )
                    }
                }
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    when {
                        download is DownloadState.Running -> CircularProgressIndicator(
                            progress = { if (download.total > 0) download.done.toFloat() / download.total else 0f },
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.5.dp,
                        )
                        download is DownloadState.Queued -> Icon(Icons.Outlined.Schedule, "Queued", tint = scheme.onSurfaceVariant)
                        download is DownloadState.Failed -> IconButton(onClick = onDownload) { Icon(Icons.Default.ErrorOutline, "Download failed, retry", tint = scheme.error) }
                        chapter.downloaded -> IconButton(onClick = { menu = true }) { Icon(Icons.Default.CheckCircle, "Downloaded", tint = scheme.primary) }
                        chapter.read -> Icon(Icons.Default.Check, "Read", tint = scheme.onSurfaceVariant)
                        canDownload -> IconButton(onClick = onDownload) { Icon(Icons.Outlined.Download, "Download", tint = scheme.onSurfaceVariant) }
                    }
                }
            }
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.4f))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(if (chapter.read) "Mark as unread" else "Mark as read") }, onClick = { onSetRead(!chapter.read); menu = false })
            DropdownMenuItem(text = { Text("Mark previous as read") }, onClick = { onMarkPrevious(); menu = false })
            DropdownMenuItem(text = { Text(if (chapter.bookmarked) "Remove bookmark" else "Bookmark") }, onClick = { onBookmark(); menu = false })
            if (chapter.downloaded) {
                DropdownMenuItem(text = { Text("Delete download") }, onClick = { onDeleteDownload(); menu = false })
            } else if (download == null && canDownload) {
                DropdownMenuItem(text = { Text("Download") }, onClick = { onDownload(); menu = false })
            }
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

/** "Next chapter expected around …", from the series' release rhythm. */
@Composable
private fun ForecastRow(forecast: ReleaseForecast) {
    val scheme = MaterialTheme.colorScheme
    val day = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(forecast.expectedAt * 1000))
    val every = forecast.intervalDays.let { d ->
        when {
            d < 1.5 -> "daily"
            d in 6.5..7.5 -> "weekly"
            d in 13.0..15.0 -> "every two weeks"
            d in 27.0..32.0 -> "monthly"
            d == Math.rint(d) -> "every ${d.toInt()} days"
            else -> "every %.1f days".format(d)
        }
    }
    val (title, detail) = when {
        forecast.onBreak -> {
            val weeks = ((System.currentTimeMillis() / 1000 - forecast.lastReleaseAt) / (7 * 86_400)).coerceAtLeast(1)
            "Probably on a break" to "No new chapter for $weeks ${if (weeks == 1L) "week" else "weeks"}. It used to come out $every."
        }
        forecast.overdue -> "Next chapter is running late" to "It was due around $day. Chapters usually come out $every."
        else -> {
            val hedge = if (forecast.confidence == ForecastConfidence.LOW) "Roughly expected" else "Next chapter expected"
            "$hedge around $day" to "Chapters usually come out $every."
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(scheme.surfaceContainerHigh)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Schedule, null, tint = if (forecast.overdue) scheme.tertiary else scheme.primary)
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
    }
}

/** "Page bookmarks · 3", with the newest note as a preview. */
@Composable
private fun PageBookmarksRow(bookmarks: List<PageBookmark>, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val latest = bookmarks.maxBy { it.createdAt }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(scheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.BookmarkAdded, null, tint = scheme.primary)
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text("Page bookmarks  ·  ${bookmarks.size}", style = MaterialTheme.typography.titleSmall)
            Text(
                latest.note.ifBlank { "${latest.chapterTitle}, page ${latest.page.toInt() + 1}" },
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PageBookmarksSheet(
    bookmarks: List<PageBookmark>,
    onOpen: (PageBookmark) -> Unit,
    onDelete: (PageBookmark) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text("Page bookmarks", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, bottom = 8.dp))
        LazyColumn(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            items(bookmarks, key = { it.id }) { b ->
                ListItem(
                    headlineContent = { Text("${b.chapterTitle}  ·  page ${b.page.toInt() + 1}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = b.note.takeIf { it.isNotBlank() }?.let { note -> { Text(note, maxLines = 3, overflow = TextOverflow.Ellipsis) } },
                    trailingContent = {
                        IconButton(onClick = { onDelete(b) }) { Icon(Icons.Outlined.Delete, "Remove bookmark", tint = scheme.onSurfaceVariant) }
                    },
                    modifier = Modifier.clickable { onOpen(b) },
                )
            }
        }
    }
}

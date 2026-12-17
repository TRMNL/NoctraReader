package app.noctra.feature.reader

import app.noctra.ui.components.TopBarInsets
import android.app.Activity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.FitScreen
import androidx.compose.material.icons.outlined.Padding
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.ViewDay
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import app.noctra.data.PageScale
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.automirrored.outlined.ChromeReaderMode
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.data.Loadable
import app.noctra.data.ReaderBackground
import app.noctra.data.ReaderMode
import app.noctra.data.TapZones
import app.noctra.ui.components.ErrorState
import app.noctra.ui.navigation.appContainer
import app.noctra.ui.navigation.noctraViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    chapterId: Long,
    onBack: () -> Unit,
    onOpenChapter: (Long) -> Unit,
    onOpenWebView: (String) -> Unit,
) {
    val vm = noctraViewModel(key = "reader:$chapterId") { ReaderViewModel(it, chapterId) }
    val state by vm.state.collectAsStateWithLifecycle()
    val settings = appContainer().settings
    val mode by settings.readerMode.flow.collectAsStateWithLifecycle()
    val keepOn by settings.keepScreenOn.flow.collectAsStateWithLifecycle()
    val fullscreen by settings.fullscreen.flow.collectAsStateWithLifecycle()
    val showPageNumber by settings.showPageNumber.flow.collectAsStateWithLifecycle()
    val background by settings.readerBackground.flow.collectAsStateWithLifecycle()
    val tapZones by settings.tapZones.flow.collectAsStateWithLifecycle()
    val sidePadding by settings.webtoonSidePadding.flow.collectAsStateWithLifecycle()
    val pageScale by settings.pageScale.flow.collectAsStateWithLifecycle()
    var overlay by rememberSaveable { mutableStateOf(false) }
    val containerWidth = LocalWindowInfo.current.containerSize.width
    val pageColor = when (background) {
        ReaderBackground.Black -> Color.Black
        ReaderBackground.Gray -> Color(0xFF2B2B2B)
        ReaderBackground.White -> Color.White
    }
    val onPage = if (background == ReaderBackground.White) Color.Black else Color.White

    ImmersiveMode(hideBars = fullscreen && !overlay, keepScreenOn = keepOn)
    DisposableEffect(Unit) {
        ReaderKeys.onReaderShown()
        onDispose { ReaderKeys.onReaderHidden() }
    }

    Box(Modifier.fillMaxSize().background(pageColor)) {
        when (val pages = state.pages) {
            Loadable.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            is Loadable.Failed -> Surface(Modifier.fillMaxSize()) {
                ErrorState(pages.error, onRetry = vm::loadPages, onOpenWebView = onOpenWebView)
            }
            is Loadable.Ready -> {
                val count = pages.value.size
                val end: @Composable () -> Unit = {
                    ChapterEnd(nextId = state.nextId, onOpenChapter = onOpenChapter, onBack = onBack, textColor = onPage)
                }
                when (mode) {
                    ReaderMode.Webtoon -> {
                        // Side padding narrows the pages, so they are decoded smaller too.
                        val width = (containerWidth * (100 - 2 * sidePadding) / 100).coerceAtLeast(480)
                        WebtoonReader(
                            vm, count, state.startPage, width,
                            sidePaddingPercent = sidePadding,
                            tapZones = tapZones,
                            onTapCenter = { overlay = !overlay },
                            end = end,
                        )
                    }
                    ReaderMode.PagedLtr, ReaderMode.PagedRtl -> PagedReader(
                        vm, count, state.startPage, containerWidth.coerceAtLeast(480),
                        rtl = mode == ReaderMode.PagedRtl,
                        tapZones = tapZones,
                        scale = pageScale,
                        onTapCenter = { overlay = !overlay },
                        end = end,
                    )
                }
                if (showPageNumber && !overlay && count > 0) {
                    Text(
                        "${(state.current + 1).coerceAtMost(count)} / $count",
                        color = onPage.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 8.dp)
                            .background(pageColor.copy(alpha = 0.55f), MaterialTheme.shapes.small)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }

        AnimatedVisibility(overlay, enter = fadeIn(), exit = fadeOut()) {
            ReaderOverlay(
                state = state,
                mode = mode,
                scale = pageScale,
                sidePadding = sidePadding,
                onMode = settings.readerMode::set,
                onScale = settings.pageScale::set,
                onSidePadding = settings.webtoonSidePadding::set,
                onBookmark = vm::toggleBookmark,
                onBack = onBack,
                onOpenChapter = onOpenChapter,
                onJump = vm::jumpTo,
            )
        }
    }
}

@Composable
private fun WebtoonReader(
    vm: ReaderViewModel,
    count: Int,
    startPage: Int,
    width: Int,
    sidePaddingPercent: Int,
    tapZones: TapZones,
    onTapCenter: () -> Unit,
    end: @Composable () -> Unit,
) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = startPage.coerceIn(0, count - 1))
    val scope = rememberCoroutineScope()
    val scrollBy: (Boolean) -> Unit = { forward ->
        scope.launch {
            val step = list.layoutInfo.viewportSize.height * SCROLL_FRACTION
            list.animateScrollBy(if (forward) step else -step)
        }
    }
    LaunchedEffect(list) {
        snapshotFlow { list.firstVisibleItemIndex }.distinctUntilChanged().collect { i ->
            if (i < count) vm.onPageChanged(i, width)
        }
    }
    LaunchedEffect(list) { vm.jumps.collect { list.scrollToItem(it) } }
    LaunchedEffect(list) { ReaderKeys.turns.collect(scrollBy) }
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize().pointerInput(tapZones) {
            detectTapGestures(onTap = { pos ->
                // Top and bottom thirds scroll; the middle shows the menu.
                val third = size.height / 3f
                val zone = when {
                    pos.y < third -> false
                    pos.y > 2 * third -> true
                    else -> null
                }
                when {
                    tapZones == TapZones.Off || zone == null -> onTapCenter()
                    else -> scrollBy(zone != (tapZones == TapZones.Inverted))
                }
            })
        },
    ) {
        items(count, key = { it }) { index ->
            Box(Modifier.fillMaxWidth().padding(horizontal = (LocalConfiguration.current.screenWidthDp * sidePaddingPercent / 100).dp)) {
                PageView(vm, index, width, fitHeight = false)
            }
        }
        item(key = "end") { end() }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PagedReader(
    vm: ReaderViewModel,
    count: Int,
    startPage: Int,
    width: Int,
    rtl: Boolean,
    tapZones: TapZones,
    scale: PageScale,
    onTapCenter: () -> Unit,
    end: @Composable () -> Unit,
) {
    val pager = rememberPagerState(initialPage = startPage.coerceIn(0, count - 1)) { count + 1 }
    val scope = rememberCoroutineScope()
    val turn: (Boolean) -> Unit = { forward ->
        scope.launch {
            val target = pager.currentPage + if (forward) 1 else -1
            if (target in 0..count) pager.animateScrollToPage(target)
        }
    }
    LaunchedEffect(pager) { ReaderKeys.turns.collect(turn) }
    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage }.distinctUntilChanged().collect { i ->
            if (i < count) vm.onPageChanged(i, width)
        }
    }
    LaunchedEffect(pager) { vm.jumps.collect { pager.scrollToPage(it) } }
    HorizontalPager(state = pager, reverseLayout = rtl, beyondViewportPageCount = 1, modifier = Modifier.fillMaxSize()) { index ->
        if (index == count) {
            end()
        } else {
            ZoomablePage(
                onTapEdge = { forward ->
                    when (tapZones) {
                        TapZones.Default -> turn(forward)
                        TapZones.Inverted -> turn(!forward)
                        TapZones.Off -> onTapCenter()
                    }
                },
                onTapCenter = onTapCenter,
                rtl = rtl,
            ) {
                if (scale == PageScale.FitWidth) {
                    // Tall pages scroll down; sideways swipes still turn the page.
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { PageView(vm, index, width, fitHeight = false) }
                } else {
                    PageView(vm, index, width, fitHeight = true)
                }
            }
        }
    }
}

/** Pinch and double-tap zoom; panning is enabled only while zoomed so page swipes keep working. */
@Composable
private fun ZoomablePage(
    onTapEdge: (forward: Boolean) -> Unit,
    onTapCenter: () -> Unit,
    rtl: Boolean,
    content: @Composable () -> Unit,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 5f)
        offset = if (scale == 1f) Offset.Zero else offset + pan
    }
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(rtl) {
                detectTapGestures(
                    onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f },
                    onTap = { pos ->
                        val third = size.width / 3f
                        when {
                            scale > 1f -> onTapCenter()
                            pos.x < third -> onTapEdge(rtl)
                            pos.x > 2 * third -> onTapEdge(!rtl)
                            else -> onTapCenter()
                        }
                    },
                )
            }
            .transformable(transform, canPan = { scale > 1f }),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y)) {
            content()
        }
    }
}

@Composable
private fun PageView(vm: ReaderViewModel, index: Int, width: Int, fitHeight: Boolean) {
    var attempt by remember { mutableIntStateOf(0) }
    val page by produceState<Loadable<PageImage>>(Loadable.Loading, index, attempt) {
        value = runCatching { vm.page(index, width) }.fold({ Loadable.Ready(it) }, { Loadable.Failed(it) })
    }
    when (val p = page) {
        Loadable.Loading -> Box(Modifier.fillMaxWidth().height(560.dp), contentAlignment = Alignment.Center) {
            Text("${index + 1}", style = MaterialTheme.typography.displaySmall, color = Color.White.copy(alpha = 0.3f))
        }
        is Loadable.Failed -> Box(Modifier.fillMaxWidth().height(420.dp)) {
            Surface(color = Color.Black) {
                ErrorState(p.error, onRetry = { attempt++ }, onOpenWebView = {})
            }
        }
        is Loadable.Ready -> {
            val image = p.value
            val sizing = if (fitHeight) {
                Modifier.aspectRatio(image.aspectRatio, matchHeightConstraintsFirst = true)
            } else {
                Modifier.fillMaxWidth().aspectRatio(image.aspectRatio)
            }
            Column(sizing) {
                image.tiles.forEach { tile ->
                    Image(
                        bitmap = tile,
                        contentDescription = if (tile === image.tiles.first()) "Page ${index + 1}" else null,
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth().aspectRatio(tile.width.toFloat() / tile.height),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChapterEnd(nextId: Long?, onOpenChapter: (Long) -> Unit, onBack: () -> Unit, textColor: Color) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 64.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
        Text("End of chapter", color = textColor, style = MaterialTheme.typography.titleMedium)
        if (nextId != null) {
            Button(onClick = { onOpenChapter(nextId) }) { Text("Next chapter") }
        } else {
            Text("You're all caught up.", color = textColor.copy(alpha = 0.7f))
            FilledTonalButton(onClick = onBack) { Text("Back to details") }
        }
    }
}

private fun ReaderMode.short() = when (this) {
    ReaderMode.Webtoon -> "Webtoon"
    ReaderMode.PagedLtr -> "Left to right"
    ReaderMode.PagedRtl -> "Right to left"
}

private val WEBTOON_PADDINGS = listOf(0, 5, 10, 15, 20, 25)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderOverlay(
    state: ReaderState,
    mode: ReaderMode,
    scale: PageScale,
    sidePadding: Int,
    onMode: (ReaderMode) -> Unit,
    onScale: (PageScale) -> Unit,
    onSidePadding: (Int) -> Unit,
    onBookmark: () -> Unit,
    onBack: () -> Unit,
    onOpenChapter: (Long) -> Unit,
    onJump: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val barColor = scheme.surfaceContainer.copy(alpha = 0.96f)
    var settingsOpen by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        TopAppBar(
            windowInsets = TopBarInsets,
            colors = TopAppBarDefaults.topAppBarColors(containerColor = barColor),
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            title = {
                Column {
                    Text(state.mangaTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(state.chapter?.title.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            },
            actions = {
                val bookmarked = state.chapter?.bookmarked == true
                IconButton(onClick = onBookmark) {
                    Icon(
                        if (bookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                        if (bookmarked) "Remove bookmark" else "Bookmark chapter",
                        tint = if (bookmarked) scheme.primary else LocalContentColor.current,
                    )
                }
                IconButton(onClick = { settingsOpen = true }) { Icon(Icons.Outlined.Settings, "Reader settings") }
            },
            modifier = Modifier.align(Alignment.TopCenter),
        )
        val total = (state.pages as? Loadable.Ready)?.value?.size ?: 0
        Surface(color = barColor, modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            Column(Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                // Follows the reader, except while the user is dragging it.
                var dragging by remember { mutableStateOf<Float?>(null) }
                val shown = dragging?.toInt() ?: state.current
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { state.previousId?.let(onOpenChapter) }, enabled = state.previousId != null) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous chapter")
                    }
                    Text(
                        "${(shown + 1).coerceAtMost(total)} / $total",
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { state.nextId?.let(onOpenChapter) }, enabled = state.nextId != null) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next chapter")
                    }
                }
                Slider(
                    value = (dragging ?: state.current.toFloat()).coerceIn(0f, (total - 1).coerceAtLeast(0).toFloat()),
                    onValueChange = { dragging = it },
                    onValueChangeFinished = { dragging?.let { onJump(it.toInt()) }; dragging = null },
                    valueRange = 0f..(total - 1).coerceAtLeast(1).toFloat(),
                    enabled = total > 1,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(48.dp)) {
                    QuickButton(
                        icon = if (mode == ReaderMode.Webtoon) Icons.Outlined.ViewDay else Icons.Outlined.SwapHoriz,
                        label = mode.short(),
                        onClick = { onMode(ReaderMode.entries[(mode.ordinal + 1) % ReaderMode.entries.size]) },
                        modifier = Modifier.weight(1f),
                    )
                    VerticalDivider(Modifier.height(24.dp), color = scheme.outlineVariant)
                    if (mode == ReaderMode.Webtoon) {
                        QuickButton(
                            icon = Icons.Outlined.Padding,
                            label = if (sidePadding == 0) "No padding" else "Padding $sidePadding%",
                            onClick = { onSidePadding(WEBTOON_PADDINGS[(WEBTOON_PADDINGS.indexOf(sidePadding) + 1) % WEBTOON_PADDINGS.size]) },
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        QuickButton(
                            icon = if (scale == PageScale.FitWidth) Icons.Outlined.FitScreen else Icons.Outlined.CropFree,
                            label = scale.label,
                            onClick = { onScale(PageScale.entries[(scale.ordinal + 1) % PageScale.entries.size]) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
    if (settingsOpen) ReaderSettingsSheet(onDismiss = { settingsOpen = false })
}

@Composable
private fun QuickButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(onClick = onClick, modifier = modifier, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
        Icon(icon, null, Modifier.size(20.dp))
        Text(label, modifier = Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The reader settings that matter mid-chapter, without leaving the page. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ReaderSettingsSheet(onDismiss: () -> Unit) {
    val settings = appContainer().settings
    val mode by settings.readerMode.flow.collectAsStateWithLifecycle()
    val scale by settings.pageScale.flow.collectAsStateWithLifecycle()
    val background by settings.readerBackground.flow.collectAsStateWithLifecycle()
    val tapZones by settings.tapZones.flow.collectAsStateWithLifecycle()
    val pageNumber by settings.showPageNumber.flow.collectAsStateWithLifecycle()
    val fullscreen by settings.fullscreen.flow.collectAsStateWithLifecycle()
    val trim by settings.trimBorders.flow.collectAsStateWithLifecycle()
    val keepOn by settings.keepScreenOn.flow.collectAsStateWithLifecycle()

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            @Composable
            fun <T> Choices(title: String, options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.forEach { o -> FilterChip(selected = o == selected, onClick = { onSelect(o) }, label = { Text(label(o)) }) }
                }
            }
            @Composable
            fun Toggle(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
                Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Switch(checked = checked, onCheckedChange = onChange)
                }
            }
            Choices("Reading mode", ReaderMode.entries, mode, { it.short() }, settings.readerMode::set)
            if (mode != ReaderMode.Webtoon) Choices("Page scale", PageScale.entries, scale, { it.label }, settings.pageScale::set)
            Choices("Background", ReaderBackground.entries, background, { it.label }, settings.readerBackground::set)
            Choices("Tap zones", TapZones.entries, tapZones, { if (it == TapZones.Off) "Off" else if (it == TapZones.Inverted) "Inverted" else "Normal" }, settings.tapZones::set)
            Spacer(Modifier.height(8.dp))
            Toggle("Show page number", pageNumber, settings.showPageNumber::set)
            Toggle("Fullscreen", fullscreen, settings.fullscreen::set)
            Toggle("Trim page margins", trim, settings.trimBorders::set)
            Toggle("Keep screen on", keepOn, settings.keepScreenOn::set)
        }
    }
}

/** Hides the system bars while reading and optionally keeps the screen on. */
@Composable
private fun ImmersiveMode(hideBars: Boolean, keepScreenOn: Boolean) {
    val view = LocalView.current
    DisposableEffect(hideBars, keepScreenOn) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (hideBars) controller?.hide(WindowInsetsCompat.Type.systemBars()) else controller?.show(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = keepScreenOn
        onDispose {
            controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            controller?.show(WindowInsetsCompat.Type.systemBars())
            view.keepScreenOn = false
        }
    }
}

/** How far one tap or volume key scrolls a webtoon, as a fraction of the screen. */
private const val SCROLL_FRACTION = 0.75f

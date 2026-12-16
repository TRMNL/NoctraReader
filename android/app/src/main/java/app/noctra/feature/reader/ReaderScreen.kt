package app.noctra.feature.reader

import android.app.Activity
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
                onMode = settings.readerMode::set,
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
            ) { PageView(vm, index, width, fitHeight = true) }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderOverlay(
    state: ReaderState,
    mode: ReaderMode,
    onMode: (ReaderMode) -> Unit,
    onBack: () -> Unit,
    onOpenChapter: (Long) -> Unit,
    onJump: (Int) -> Unit,
) {
    val barColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.94f)
    Box(Modifier.fillMaxSize()) {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(containerColor = barColor),
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            title = {
                Column {
                    Text(state.chapter?.title.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    Text(state.mangaTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
            },
            actions = {
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.AutoMirrored.Outlined.ChromeReaderMode, "Reading mode") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        ReaderMode.entries.forEach { m ->
                            DropdownMenuItem(
                                text = { Text(m.label) },
                                onClick = { onMode(m); menu = false },
                                trailingIcon = { if (m == mode) Icon(Icons.Default.Check, null) },
                            )
                        }
                    }
                }
            },
            modifier = Modifier.align(Alignment.TopCenter),
        )
        val total = (state.pages as? Loadable.Ready)?.value?.size ?: 0
        Surface(color = barColor, modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            Row(
                Modifier.navigationBarsPadding().padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { state.previousId?.let(onOpenChapter) }, enabled = state.previousId != null) {
                    Icon(Icons.Default.SkipPrevious, "Previous chapter")
                }
                // Follows the reader, except while the user is dragging it.
                var dragging by remember { mutableStateOf<Float?>(null) }
                val shown = dragging?.toInt() ?: state.current
                Text("${(shown + 1).coerceAtMost(total)} / $total", style = MaterialTheme.typography.labelLarge)
                Slider(
                    value = (dragging ?: state.current.toFloat()).coerceIn(0f, (total - 1).coerceAtLeast(0).toFloat()),
                    onValueChange = { dragging = it },
                    onValueChangeFinished = { dragging?.let { onJump(it.toInt()) }; dragging = null },
                    valueRange = 0f..(total - 1).coerceAtLeast(1).toFloat(),
                    enabled = total > 1,
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                )
                IconButton(onClick = { state.nextId?.let(onOpenChapter) }, enabled = state.nextId != null) {
                    Icon(Icons.Default.SkipNext, "Next chapter")
                }
            }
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
            controller?.show(WindowInsetsCompat.Type.systemBars())
            view.keepScreenOn = false
        }
    }
}

/** How far one tap or volume key scrolls a webtoon, as a fraction of the screen. */
private const val SCROLL_FRACTION = 0.75f

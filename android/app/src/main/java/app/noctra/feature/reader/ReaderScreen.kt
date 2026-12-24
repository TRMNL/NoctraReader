package app.noctra.feature.reader

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import kotlin.math.abs
import app.noctra.ui.theme.CoverColors
import app.noctra.ui.components.TopBarInsets
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.ViewTreeObserver
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.rememberUpdatedState
import app.noctra.core.Chapter
import app.noctra.data.userMessage
import app.noctra.data.verifyUrl
import app.noctra.ui.components.rememberSiteUrl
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
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.outlined.BookmarkAdd
import app.noctra.core.PageBookmark
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import app.noctra.data.PageScale
import app.noctra.data.DoublePages
import app.noctra.ui.components.WidthClass
import app.noctra.ui.components.isLandscapeWindow
import app.noctra.ui.components.windowWidthClass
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
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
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
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    chapterId: Long,
    startAt: Int = -1,
    onBack: () -> Unit,
    onOpenChapter: (Long) -> Unit,
    onOpenWebView: (String) -> Unit,
) {
    val vm = noctraViewModel(key = "reader:$chapterId:$startAt") { ReaderViewModel(it, chapterId, startAt) }
    val state by vm.state.collectAsStateWithLifecycle()
    val settings = appContainer().settings
    val defaultMode by settings.readerMode.flow.collectAsStateWithLifecycle()
    val mode = state.seriesMode ?: defaultMode
    val keepOn by settings.keepScreenOn.flow.collectAsStateWithLifecycle()
    val fullscreen by settings.fullscreen.flow.collectAsStateWithLifecycle()
    val showPageNumber by settings.showPageNumber.flow.collectAsStateWithLifecycle()
    val background by settings.readerBackground.flow.collectAsStateWithLifecycle()
    val tapZones by settings.tapZones.flow.collectAsStateWithLifecycle()
    val sidePadding by settings.webtoonSidePadding.flow.collectAsStateWithLifecycle()
    val pageScale by settings.pageScale.flow.collectAsStateWithLifecycle()
    val autoScrollSpeed by settings.autoScrollSpeed.flow.collectAsStateWithLifecycle()
    val nightFilter by settings.nightFilter.flow.collectAsStateWithLifecycle()
    val filterDim by settings.filterDim.flow.collectAsStateWithLifecycle()
    val filterWarmth by settings.filterWarmth.flow.collectAsStateWithLifecycle()
    val doublePages by settings.doublePages.flow.collectAsStateWithLifecycle()
    val coverAlone by settings.coverAlone.flow.collectAsStateWithLifecycle()
    val landscape = isLandscapeWindow()
    val widthClass = windowWidthClass()
    // Auto: tablets, open foldables and phones on their side, whenever the window is landscape.
    val twoPage = when (doublePages) {
        DoublePages.On -> true
        DoublePages.Off -> false
        DoublePages.Auto -> landscape && widthClass != WidthClass.Compact
    }
    var overlay by rememberSaveable { mutableStateOf(false) }
    var autoScroll by rememberSaveable { mutableStateOf(false) }
    var editingPageBookmark by rememberSaveable { mutableStateOf(false) }
    // The page a long-press picked, while its menu is open.
    var picked by remember { mutableStateOf<PagePick?>(null) }
    val haptics = LocalHapticFeedback.current
    val onLongPressPage: (PagePick) -> Unit = { pick ->
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        picked = pick
    }
    val pageAction = rememberPageAction(vm)
    val containerWidth = LocalWindowInfo.current.containerSize.width
    val pageColor = when (background) {
        ReaderBackground.Black -> Color.Black
        ReaderBackground.Gray -> Color(0xFF2B2B2B)
        ReaderBackground.White -> Color.White
    }
    val onPage = if (background == ReaderBackground.White) Color.Black else Color.White

    ImmersiveMode(hideBars = fullscreen && !overlay, keepScreenOn = keepOn)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onReaderVisible(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { vm.onReaderVisible(false) }
    DisposableEffect(Unit) {
        ReaderKeys.onReaderShown()
        onDispose { ReaderKeys.onReaderHidden() }
    }

    // Where "Verify in browser" goes when a failure looks like a Cloudflare check.
    val siteUrl = state.chapter?.url?.takeIf { it.startsWith("http") } ?: rememberSiteUrl(state.sourceId)
    Box(Modifier.fillMaxSize().background(pageColor)) {
        CompositionLocalProvider(LocalOpenWebView provides onOpenWebView, LocalSiteUrl provides siteUrl) {
            when (val pages = state.pages) {
                Loadable.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                is Loadable.Failed -> Surface(Modifier.fillMaxSize()) {
                    ErrorState(pages.error, onRetry = vm::loadPages, onOpenWebView = onOpenWebView, siteUrl = siteUrl)
                }
                is Loadable.Ready -> {
                    val count = pages.value.size
                    val openId = state.chapter?.id ?: chapterId
                    val end: @Composable () -> Unit = {
                        ChapterEnd(nextId = state.nextId, onOpenChapter = onOpenChapter, onBack = onBack, textColor = onPage)
                    }
                    when (mode) {
                        ReaderMode.Webtoon -> {
                            // Side padding narrows the pages, so they are decoded smaller too.
                            val width = (containerWidth * (100 - 2 * sidePadding) / 100).coerceAtLeast(480)
                            WebtoonReader(
                                vm, state.strip, openId, state.current, width,
                                sidePaddingPercent = sidePadding,
                                tapZones = tapZones,
                                // Pauses while the menu is open.
                                autoScroll = autoScroll && !overlay,
                                autoScrollSpeed = autoScrollSpeed,
                                onAutoScrollEnd = { autoScroll = false },
                                onTapCenter = { overlay = !overlay },
                                onLongPressPage = onLongPressPage,
                                textColor = onPage,
                                end = end,
                            )
                        }
                        ReaderMode.PagedLtr, ReaderMode.PagedRtl -> if (twoPage) {
                            SpreadReader(
                                vm, openId, count, state.current,
                                // Each page gets half the screen, so it is decoded at half the width.
                                (containerWidth / 2).coerceAtLeast(480),
                                rtl = mode == ReaderMode.PagedRtl,
                                tapZones = tapZones,
                                scale = pageScale,
                                coverAlone = coverAlone,
                                onTapCenter = { overlay = !overlay },
                                onLongPressPage = onLongPressPage,
                                end = end,
                            )
                        } else PagedReader(
                            vm, openId, count, state.current, containerWidth.coerceAtLeast(480),
                            rtl = mode == ReaderMode.PagedRtl,
                            tapZones = tapZones,
                            scale = pageScale,
                            onTapCenter = { overlay = !overlay },
                            onLongPressPage = onLongPressPage,
                            end = end,
                        )
                    }
                    if (showPageNumber && !overlay && count > 0) {
                        Text(
                            "${shownPages(state.firstShown, state.current, count)} / $count",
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
        }

        if (nightFilter) NightFilter(dimPercent = filterDim, warmthPercent = filterWarmth)

        AnimatedVisibility(overlay, enter = fadeIn(), exit = fadeOut()) {
            CoverColors(state.coverUrl, state.sourceId) {
                ReaderOverlay(
                    state = state,
                    mode = mode,
                    defaultMode = defaultMode,
                    scale = pageScale,
                    sidePadding = sidePadding,
                    autoScroll = autoScroll,
                    onAutoScroll = { on ->
                        autoScroll = on
                        // Close the menu so scrolling starts right away.
                        if (on) overlay = false
                    },
                    onMode = vm::setSeriesMode,
                    onScale = settings.pageScale::set,
                    onSidePadding = settings.webtoonSidePadding::set,
                    onBookmark = vm::toggleBookmark,
                    onPageBookmark = { editingPageBookmark = true },
                    onBack = onBack,
                    onOpenChapter = onOpenChapter,
                    onJump = vm::jumpTo,
                )
            }
        }
    }

    picked?.let { pick ->
        PageActionsSheet(
            pageNumber = pick.index + 1,
            onAction = { action -> picked = null; pageAction(pick, action) },
            onDismiss = { picked = null },
        )
    }

    if (editingPageBookmark) {
        val page = state.current
        PageBookmarkDialog(
            page = page,
            existing = state.pageBookmarks.firstOrNull { it.page.toInt() == page },
            onSave = { note -> vm.savePageBookmark(page, note); editingPageBookmark = false },
            onDelete = { b -> vm.deletePageBookmark(b); editingPageBookmark = false },
            onDismiss = { editingPageBookmark = false },
        )
    }
}

/** Opens a site's browser check from deep inside the reader, where a page fails to load. */
private val LocalOpenWebView = staticCompositionLocalOf<(String) -> Unit> { {} }
private val LocalSiteUrl = staticCompositionLocalOf<String?> { null }

/** One row of the webtoon strip. Keys are strings, so the list can keep its place across changes. */
private sealed interface StripItem {
    val key: String

    data class Page(val chapterId: Long, val index: Int) : StripItem {
        override val key get() = "p:$chapterId:$index"
    }

    /**
     * Where [from] ends and [to] (the newer chapter) begins. At either end of the strip,
     * [pending] is the chapter beyond it while it loads (or fails); null once it is shown.
     */
    data class Gap(val from: Chapter, val to: Chapter, val pending: StripChapter?) : StripItem {
        override val key get() = "gap:${from.id}:${to.id}"
    }

    /** After the newest chapter. */
    data object End : StripItem {
        override val key get() = "end"
    }
}

/**
 * The rows for [strip]: each loaded chapter's pages, with a divider between chapters and
 * at either end. The divider above a chapter keeps its key when the chapter before it
 * loads above, so the list stays where it is while pages appear out of sight.
 */
private fun stripItems(strip: List<StripChapter>): List<StripItem> {
    val ready = strip.filter { it.pages is Loadable.Ready }
    if (ready.isEmpty()) return emptyList()
    val items = ArrayList<StripItem>()
    val first = ready.first()
    first.previous?.let { older ->
        items += StripItem.Gap(older, first.chapter, strip.firstOrNull { it.chapter.id == older.id })
    }
    ready.forEachIndexed { i, chapter ->
        val pages = (chapter.pages as Loadable.Ready).value.size
        repeat(pages) { items += StripItem.Page(chapter.chapter.id, it) }
        ready.getOrNull(i + 1)?.let { items += StripItem.Gap(chapter.chapter, it.chapter, null) }
    }
    val last = ready.last()
    items += last.next?.let { newer ->
        StripItem.Gap(last.chapter, newer, strip.firstOrNull { it.chapter.id == newer.id })
    } ?: StripItem.End
    return items
}

/**
 * Webtoon mode: one long strip that runs on from chapter to chapter, like turning
 * the page. The next chapter loads as the reader nears the end of this one, and the
 * previous one when they scroll up past the first page.
 */
@Composable
private fun WebtoonReader(
    vm: ReaderViewModel,
    strip: List<StripChapter>,
    chapterId: Long,
    startPage: Int,
    width: Int,
    sidePaddingPercent: Int,
    tapZones: TapZones,
    autoScroll: Boolean,
    autoScrollSpeed: Int,
    onAutoScrollEnd: () -> Unit,
    onTapCenter: () -> Unit,
    onLongPressPage: (PagePick) -> Unit,
    textColor: Color,
    end: @Composable () -> Unit,
) {
    val items = remember(strip) { stripItems(strip) }
    val currentItems by rememberUpdatedState(items)
    val currentChapter by rememberUpdatedState(chapterId)
    val list = rememberLazyListState(
        initialFirstVisibleItemIndex = remember {
            val rows = items.indices.filter { (items[it] as? StripItem.Page)?.chapterId == chapterId }
            rows.getOrNull(startPage) ?: rows.lastOrNull() ?: 0
        },
    )
    KeepStripPlace(list, remember(items) { items.map { it.key } })
    // Until a page loads it takes up the size it had before, or a whole screen: with short
    // placeholders one swipe would run past every page that failed and into the next chapter.
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val pageHeight: (chapter: Long, index: Int, failed: Boolean) -> Dp = { chapter, index, failed ->
        val known = vm.pageAspectRatio(chapter, index)?.let { window.width * (100 - 2 * sidePaddingPercent) / 100f / it }
        val height = known ?: window.height.toFloat()
        // The error message and its buttons need room, even in place of a short page.
        with(density) { (if (failed) maxOf(height, window.height.toFloat()) else height).toDp() }
    }
    val scope = rememberCoroutineScope()
    // Zoom covers the whole strip: sideways pans move it, up and down scrolls the list.
    val zoom = remember { PageZoom(doubleTapScale = WEBTOON_DOUBLE_TAP_SCALE) }
    val scrollBy: (Boolean) -> Unit = { forward ->
        scope.launch {
            // While zoomed, less of the strip fits on screen, so each step is shorter.
            val step = list.layoutInfo.viewportSize.height * SCROLL_FRACTION / zoom.scale
            list.animateScrollBy(if (forward) step else -step)
        }
    }
    // The page at the top of the screen is the one being read.
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String }.distinctUntilChanged().collect { key ->
            val parts = key?.split(':') ?: return@collect
            if (parts.size == 3 && parts[0] == "p") vm.onStripPageChanged(parts[1].toLong(), parts[2].toInt(), width)
        }
    }
    // Reaching the divider at either end loads the chapter beyond it.
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.map { it.key } }.distinctUntilChanged().collect { keys ->
            val top = currentItems.firstOrNull() as? StripItem.Gap
            val bottom = currentItems.lastOrNull() as? StripItem.Gap
            if (top != null && top.pending == null && top.key in keys) vm.extendStrip(top.to.id, forward = false)
            if (bottom != null && bottom.pending == null && bottom.key in keys) vm.extendStrip(bottom.from.id, forward = true)
        }
    }
    LaunchedEffect(list) {
        vm.jumps.collect { page ->
            val row = currentItems.indexOfFirst { it is StripItem.Page && it.chapterId == currentChapter && it.index == page }
            if (row >= 0) list.scrollToItem(row)
        }
    }
    LaunchedEffect(list) { ReaderKeys.turns.collect(scrollBy) }
    LaunchedEffect(list, autoScroll, autoScrollSpeed) {
        if (!autoScroll) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val seconds = (now - last) / 1_000_000_000f
            last = now
            if (!list.canScrollForward) {
                // Waits at a chapter divider while the next chapter loads.
                val tail = currentItems.lastOrNull()
                if (tail == StripItem.End || (tail as? StripItem.Gap)?.pending?.pages is Loadable.Failed) {
                    onAutoScrollEnd()
                    break
                }
                continue
            }
            // Waits for a page that hasn't loaded, instead of scrolling past it unseen.
            val top = list.layoutInfo.visibleItemsInfo.firstOrNull()?.key
            val topPage = currentItems.firstOrNull { it.key == top } as? StripItem.Page
            if (topPage != null && vm.pageAspectRatio(topPage.chapterId, topPage.index) == null) continue
            // Let a drag or fling by the reader finish; auto-scroll carries on afterwards.
            if (list.isScrollInProgress) continue
            val pixels = list.layoutInfo.viewportSize.height * autoScrollSpeed * AUTO_SCROLL_SCREENS_PER_SECOND * seconds
            // In a child job, so a touch that takes over the scroll cancels only this step.
            launch { list.scrollBy(pixels) }.join()
        }
    }
    val panStrip: (Offset) -> Unit = { pan ->
        // Finger movement on screen is [zoom.scale] times the list's own pixels.
        val wanted = -pan.y / zoom.scale
        val scrolled = if (wanted == 0f) 0f else list.dispatchRawDelta(wanted)
        // At either end of the strip, the rest moves the zoomed view instead.
        zoom.transform(1f, Offset(pan.x, -(wanted - scrolled) * zoom.scale))
    }
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { zoom.size = it }
            .pointerInput(Unit) { detectStripZoom(zoom, panStrip) { velocity -> scope.launch { list.flingBy(velocity) } } }
            .graphicsLayer(scaleX = zoom.scale, scaleY = zoom.scale, translationX = zoom.offset.x, translationY = zoom.offset.y),
    ) {
        LazyColumn(
            state = list,
            // While zoomed, the zoom handler above does the scrolling.
            userScrollEnabled = !zoom.zoomed,
            modifier = Modifier.fillMaxSize().pointerInput(tapZones) {
                detectTapGestures(onDoubleTap = { pos ->
                    // Unzoomed, the list's own coordinates are the screen's.
                    scope.launch { zoom.toggle(pos) }
                }, onLongPress = { pos ->
                    // The page under the finger (rows are laid out from the top of the list).
                    val row = list.layoutInfo.visibleItemsInfo.firstOrNull { pos.y.toInt() in it.offset until it.offset + it.size }
                    val parts = (row?.key as? String)?.split(':')
                    if (parts != null && parts.size == 3 && parts[0] == "p") onLongPressPage(PagePick(parts[1].toLong(), parts[2].toInt()))
                }, onTap = { pos ->
                    // Left third goes back, right third goes on, the middle shows the menu
                    // (the same zones as Komikku). Measured on the screen, so zoom doesn't move them.
                    val half = size.width / 2f
                    val x = half + (pos.x - half) * zoom.scale + zoom.offset.x
                    val third = size.width / 3f
                    val zone = when {
                        x < third -> false
                        x > 2 * third -> true
                        else -> null
                    }
                    when {
                        tapZones == TapZones.Off || zone == null -> onTapCenter()
                        else -> scrollBy(zone != (tapZones == TapZones.Inverted))
                    }
                })
            },
        ) {
            items(items, key = { it.key }, contentType = { it::class.simpleName }) { item ->
                when (item) {
                    is StripItem.Page -> Box(Modifier.fillMaxWidth().padding(horizontal = (LocalConfiguration.current.screenWidthDp * sidePaddingPercent / 100).dp)) {
                        PageView(
                            vm, item.chapterId, item.index, width,
                            fitHeight = false,
                            placeholderHeight = { failed -> pageHeight(item.chapterId, item.index, failed) },
                            onFirstLoad = {
                                // The page takes its real size now. If the reader had scrolled into the
                                // blank page, start it from the top so no part of it is missed.
                                val scrolledInto = list.firstVisibleItemScrollOffset > 0 &&
                                    currentItems.getOrNull(list.firstVisibleItemIndex)?.key == item.key
                                if (scrolledInto && !list.isScrollInProgress && !list.lastScrolledBackward) {
                                    list.requestScrollToItem(list.firstVisibleItemIndex)
                                }
                            },
                        )
                    }
                    is StripItem.Gap -> ChapterDivider(item, textColor, onRetry = vm::retryStrip)
                    StripItem.End -> end()
                }
            }
        }
    }
}

private const val WEBTOON_DOUBLE_TAP_SCALE = 2f

/**
 * Pinch to zoom the webtoon strip, and drag it around while zoomed. Unzoomed, one finger
 * is left alone so the list scrolls as usual; a second finger starts a pinch. Runs before
 * the list sees the touch, and only takes over a drag once it passes the touch slop, so
 * taps and double taps still reach the list.
 */
private suspend fun PointerInputScope.detectStripZoom(
    zoom: PageZoom,
    onPan: (Offset) -> Unit,
    onFling: (velocityY: Float) -> Unit,
) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val velocity = VelocityTracker()
        var dragging = false
        var slop = Offset.Zero
        var pinched = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.none { it.pressed }) break
            val fingers = event.changes.count { it.pressed }
            if (fingers < 2 && !zoom.zoomed) continue
            val pan = event.calculatePan()
            if (fingers >= 2) {
                pinched = true
                zoom.transform(event.calculateZoom(), Offset.Zero, event.calculateCentroid(useCurrent = true))
            }
            if (!dragging) {
                slop += pan
                dragging = fingers >= 2 || slop.getDistance() > viewConfiguration.touchSlop
                if (!dragging) continue
            }
            if (zoom.zoomed) onPan(pan)
            event.changes.firstOrNull { it.pressed }?.let { velocity.addPosition(it.uptimeMillis, it.position) }
            event.changes.forEach { if (it.positionChanged()) it.consume() }
        }
        if (dragging && !pinched && zoom.zoomed) {
            // The tracked positions are in screen pixels; the list scrolls in its own.
            val vy = velocity.calculateVelocity().y
            onFling(-vy / zoom.scale)
        }
    }
}

/** Carries on scrolling the list after a drag that let go at [velocity] pixels a second. */
private suspend fun LazyListState.flingBy(velocity: Float) {
    if (velocity == 0f) return
    scroll {
        var last = 0f
        AnimationState(0f, velocity).animateDecay(exponentialDecay()) {
            val delta = value - last
            last = value
            // Stop at either end of the strip.
            if (abs(delta - scrollBy(delta)) > 0.5f) cancelAnimation()
        }
    }
}

/** Between two chapters in the webtoon strip: which one ended and which one starts. */
@Composable
private fun ChapterDivider(gap: StripItem.Gap, textColor: Color, onRetry: (Long) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("Finished", color = textColor.copy(alpha = 0.6f), style = MaterialTheme.typography.labelMedium)
        Text(gap.from.title, color = textColor, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        Text("Next", color = textColor.copy(alpha = 0.6f), style = MaterialTheme.typography.labelMedium)
        Text(gap.to.title, color = textColor, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        val pending = gap.pending ?: return@Column
        Spacer(Modifier.height(16.dp))
        when (val pages = pending.pages) {
            is Loadable.Failed -> {
                Text(pages.error.userMessage(), color = textColor.copy(alpha = 0.7f), textAlign = TextAlign.Center)
                val verifyUrl = pages.error.verifyUrl(pending.chapter.url ?: LocalSiteUrl.current)
                val openWebView = LocalOpenWebView.current
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (verifyUrl != null) Button(onClick = { openWebView(verifyUrl) }) { Text("Verify in browser") }
                    FilledTonalButton(onClick = { onRetry(pending.chapter.id) }) { Text("Try again") }
                }
            }
            else -> CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PagedReader(
    vm: ReaderViewModel,
    chapterId: Long,
    count: Int,
    startPage: Int,
    width: Int,
    rtl: Boolean,
    tapZones: TapZones,
    scale: PageScale,
    onTapCenter: () -> Unit,
    onLongPressPage: (PagePick) -> Unit,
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
                onLongPress = { _, _ -> onLongPressPage(PagePick(chapterId, index)) },
                rtl = rtl,
            ) {
                if (scale == PageScale.FitWidth) {
                    // Tall pages scroll down; sideways swipes still turn the page.
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { PageView(vm, chapterId, index, width, fitHeight = false) }
                } else {
                    PageView(vm, chapterId, index, width, fitHeight = true)
                }
            }
        }
    }
}

/**
 * Paged mode with two pages side by side, for wide screens. Pages pair up in
 * reading order (see [spreadsOf]); a page that turns out to be a double page
 * when it loads gets a screen to itself, and the reader stays on the same pages.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SpreadReader(
    vm: ReaderViewModel,
    chapterId: Long,
    count: Int,
    startPage: Int,
    width: Int,
    rtl: Boolean,
    tapZones: TapZones,
    scale: PageScale,
    coverAlone: Boolean,
    onTapCenter: () -> Unit,
    onLongPressPage: (PagePick) -> Unit,
    end: @Composable () -> Unit,
) {
    val wide by vm.widePages.collectAsStateWithLifecycle()
    val spreads = remember(count, wide, coverAlone) { spreadsOf(count, wide, coverAlone) }
    // The grouping the pager shows; it moves to [spreads] together with the position, below.
    var shown by remember { mutableStateOf(spreads) }
    val pager = rememberPagerState(initialPage = spreadIndexOf(spreads, startPage)) { shown.size + 1 }
    LaunchedEffect(spreads) {
        val old = shown
        if (old == spreads) return@LaunchedEffect
        // Keep the first page on screen in view (or stay on the chapter end).
        val target = old.getOrNull(pager.currentPage)?.let { spreadIndexOf(spreads, it.first()) } ?: spreads.size
        pager.requestScrollToPage(target)
        shown = spreads
    }
    val scope = rememberCoroutineScope()
    val turn: (Boolean) -> Unit = { forward ->
        scope.launch {
            val target = pager.currentPage + if (forward) 1 else -1
            if (target in 0..shown.size) pager.animateScrollToPage(target)
        }
    }
    LaunchedEffect(pager) { ReaderKeys.turns.collect(turn) }
    LaunchedEffect(pager) {
        snapshotFlow { shown.getOrNull(pager.currentPage) }.distinctUntilChanged().collect { spread ->
            if (spread != null) vm.onPageChanged(spread.last(), width, firstShown = spread.first())
        }
    }
    LaunchedEffect(pager) { vm.jumps.collect { pager.scrollToPage(spreadIndexOf(shown, it)) } }
    HorizontalPager(
        state = pager,
        reverseLayout = rtl,
        beyondViewportPageCount = 1,
        key = { i -> shown.getOrNull(i)?.first() ?: -1 },
        modifier = Modifier.fillMaxSize(),
    ) { index ->
        val spread = shown.getOrNull(index)
        if (spread == null) {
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
                onLongPress = { pos, size ->
                    // Two pages side by side: the one on the half that was pressed.
                    val ordered = if (rtl) spread.asReversed() else spread
                    val page = if (ordered.size > 1 && pos.x >= size.width / 2f) ordered[1] else ordered[0]
                    onLongPressPage(PagePick(chapterId, page))
                },
                rtl = rtl,
            ) {
                // Right to left, the earlier page sits on the right, as in the printed book.
                val ordered = if (rtl) spread.asReversed() else spread
                if (scale == PageScale.FitWidth) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Row(Modifier.fillMaxWidth()) {
                            ordered.forEach { i -> Box(Modifier.weight(1f)) { PageView(vm, chapterId, i, width, fitHeight = false) } }
                        }
                    }
                } else {
                    // Both pages fit the screen and meet in the middle, like an open book.
                    Row(
                        Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ordered.forEach { i -> Box(Modifier.weight(1f, fill = false)) { PageView(vm, chapterId, i, width, fitHeight = true) } }
                    }
                }
            }
        }
    }
}

/** "5" for one page on screen, "5-6" for two (1-based). */
private fun shownPages(first: Int, last: Int, count: Int): String {
    val to = (last + 1).coerceAtMost(count)
    val from = (first + 1).coerceAtMost(to)
    return if (from < to) "$from-$to" else "$to"
}

/**
 * Pinch and double-tap zoom. A double tap zooms in on the spot that was tapped and a
 * second one zooms back out. Panning is enabled only while zoomed so page swipes keep working.
 */
@Composable
private fun ZoomablePage(
    onTapEdge: (forward: Boolean) -> Unit,
    onTapCenter: () -> Unit,
    onLongPress: (position: Offset, size: IntSize) -> Unit,
    rtl: Boolean,
    content: @Composable () -> Unit,
) {
    val currentLongPress by rememberUpdatedState(onLongPress)
    val zoom = remember { PageZoom() }
    val scope = rememberCoroutineScope()
    val transform = rememberTransformableState { change, pan, _ -> zoom.transform(change, pan) }
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { zoom.size = it }
            .pointerInput(rtl) {
                detectTapGestures(
                    onLongPress = { pos -> currentLongPress(pos, size) },
                    onDoubleTap = { pos -> scope.launch { zoom.toggle(pos) } },
                    onTap = { pos ->
                        val third = size.width / 3f
                        // Edges turn the page even while zoomed, like Komikku.
                        when {
                            pos.x < third -> onTapEdge(rtl)
                            pos.x > 2 * third -> onTapEdge(!rtl)
                            else -> onTapCenter()
                        }
                    },
                )
            }
            .transformable(transform, canPan = { zoom.zoomed }),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.graphicsLayer(scaleX = zoom.scale, scaleY = zoom.scale, translationX = zoom.offset.x, translationY = zoom.offset.y)) {
            content()
        }
    }
}

/**
 * One page, or a placeholder of [placeholderHeight] while it loads or after it failed.
 * [onFirstLoad] runs just before a page that never loaded before is shown.
 */
@Composable
private fun PageView(
    vm: ReaderViewModel,
    chapterId: Long,
    index: Int,
    width: Int,
    fitHeight: Boolean,
    placeholderHeight: (failed: Boolean) -> Dp = { failed -> if (failed) 420.dp else 560.dp },
    onFirstLoad: () -> Unit = {},
) {
    val currentOnFirstLoad by rememberUpdatedState(onFirstLoad)
    // Each retry bumps [attempt]; the last result stays on screen while the next one runs.
    var attempt by remember { mutableIntStateOf(0) }
    var retrying by remember { mutableStateOf(false) }
    val sizeKnown = remember { vm.pageAspectRatio(chapterId, index) != null }
    // A page still in memory shows at once, so scrolling back to it doesn't move the strip.
    val initial = remember { vm.cachedPage(chapterId, index)?.let { Loadable.Ready(it) } ?: Loadable.Loading }
    val page by produceState<Loadable<PageImage>>(initial, chapterId, index, attempt) {
        retrying = attempt > 0
        val result = runCatching { vm.page(chapterId, index, width) }
        if (result.isSuccess && !sizeKnown) currentOnFirstLoad()
        value = result.fold({ Loadable.Ready(it) }, { Loadable.Failed(it) })
        retrying = false
    }
    when (val p = page) {
        Loadable.Loading -> Box(Modifier.fillMaxWidth().height(placeholderHeight(false)), contentAlignment = Alignment.Center) {
            Text("${index + 1}", style = MaterialTheme.typography.displaySmall, color = Color.White.copy(alpha = 0.3f))
        }
        is Loadable.Failed -> Surface(Modifier.fillMaxWidth().height(placeholderHeight(true)), color = Color.Black) {
            PageError(
                p.error,
                pageNumber = index + 1,
                retries = attempt,
                retrying = retrying,
                onRetry = { if (!retrying) attempt++ },
                onOpenWebView = LocalOpenWebView.current,
                siteUrl = LocalSiteUrl.current,
            )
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
    defaultMode: ReaderMode,
    scale: PageScale,
    sidePadding: Int,
    autoScroll: Boolean,
    onAutoScroll: (Boolean) -> Unit,
    onMode: (ReaderMode?) -> Unit,
    onScale: (PageScale) -> Unit,
    onSidePadding: (Int) -> Unit,
    onBookmark: () -> Unit,
    onPageBookmark: () -> Unit,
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
                val pageMarked = state.pageBookmarks.any { it.page.toInt() == state.current }
                IconButton(onClick = onPageBookmark) {
                    Icon(
                        if (pageMarked) Icons.Filled.BookmarkAdded else Icons.Outlined.BookmarkAdd,
                        if (pageMarked) "Edit page bookmark" else "Bookmark this page",
                        tint = if (pageMarked) scheme.primary else LocalContentColor.current,
                    )
                }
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
                val drag = dragging?.toInt()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { state.previousId?.let(onOpenChapter) }, enabled = state.previousId != null) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous chapter")
                    }
                    Text(
                        "${if (drag != null) shownPages(drag, drag, total) else shownPages(state.firstShown, state.current, total)} / $total",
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
                        VerticalDivider(Modifier.height(24.dp), color = scheme.outlineVariant)
                        QuickButton(
                            icon = if (autoScroll) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            label = if (autoScroll) "Stop scroll" else "Auto-scroll",
                            onClick = { onAutoScroll(!autoScroll) },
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
    if (settingsOpen) {
        ReaderSettingsSheet(
            seriesMode = state.seriesMode,
            defaultMode = defaultMode,
            onSeriesMode = onMode,
            onDismiss = { settingsOpen = false },
        )
    }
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
private fun ReaderSettingsSheet(
    seriesMode: ReaderMode?,
    defaultMode: ReaderMode,
    onSeriesMode: (ReaderMode?) -> Unit,
    onDismiss: () -> Unit,
) {
    val settings = appContainer().settings
    val mode = seriesMode ?: defaultMode
    val scale by settings.pageScale.flow.collectAsStateWithLifecycle()
    val background by settings.readerBackground.flow.collectAsStateWithLifecycle()
    val tapZones by settings.tapZones.flow.collectAsStateWithLifecycle()
    val pageNumber by settings.showPageNumber.flow.collectAsStateWithLifecycle()
    val fullscreen by settings.fullscreen.flow.collectAsStateWithLifecycle()
    val trim by settings.trimBorders.flow.collectAsStateWithLifecycle()
    val keepOn by settings.keepScreenOn.flow.collectAsStateWithLifecycle()
    val speed by settings.autoScrollSpeed.flow.collectAsStateWithLifecycle()
    val filter by settings.nightFilter.flow.collectAsStateWithLifecycle()
    val dim by settings.filterDim.flow.collectAsStateWithLifecycle()
    val warmth by settings.filterWarmth.flow.collectAsStateWithLifecycle()

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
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
            @Composable
            fun Level(title: String, value: Int, range: IntRange, step: Int, label: String, onChange: (Int) -> Unit) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Slider(
                    value = value.toFloat(),
                    onValueChange = { onChange(it.roundToInt()) },
                    valueRange = range.first.toFloat()..range.last.toFloat(),
                    steps = (range.last - range.first) / step - 1,
                )
            }
            Choices(
                "Reading mode for this series",
                listOf<ReaderMode?>(null) + ReaderMode.entries,
                seriesMode,
                { it?.short() ?: "Default (${defaultMode.short()})" },
                onSeriesMode,
            )
            if (mode == ReaderMode.Webtoon) {
                Level("Auto-scroll speed", speed, 1..10, 1, "$speed", settings.autoScrollSpeed::set)
            }
            if (mode != ReaderMode.Webtoon) Choices("Page scale", PageScale.entries, scale, { it.label }, settings.pageScale::set)
            Choices("Background", ReaderBackground.entries, background, { it.label }, settings.readerBackground::set)
            Spacer(Modifier.height(8.dp))
            // Off, every tap opens this menu; the middle of the screen always does.
            Toggle("Tap left or right to turn pages", tapZones != TapZones.Off) { on ->
                settings.tapZones.set(if (on) TapZones.Default else TapZones.Off)
            }
            if (tapZones != TapZones.Off) {
                Toggle("Swap left and right", tapZones == TapZones.Inverted) { swap ->
                    settings.tapZones.set(if (swap) TapZones.Inverted else TapZones.Default)
                }
            }
            Toggle("Show page number", pageNumber, settings.showPageNumber::set)
            Toggle("Fullscreen", fullscreen, settings.fullscreen::set)
            Toggle("Trim page margins", trim, settings.trimBorders::set)
            Toggle("Keep screen on", keepOn, settings.keepScreenOn::set)
            Toggle("Night filter", filter, settings.nightFilter::set)
            if (filter) {
                // Shown as brightness: 100% is no dimming.
                Level("Brightness", 100 - dim, 10..100, 5, "${100 - dim}%") { settings.filterDim.set(100 - it) }
                Level("Warmth", warmth, 0..100, 5, "$warmth%", settings.filterWarmth::set)
            }
        }
    }
}

/**
 * Darkens and warms everything under it, for reading at night: one rectangle
 * multiplied over the pages, so white turns dim amber and black stays black.
 */
@Composable
private fun NightFilter(dimPercent: Int, warmthPercent: Int) {
    val brightness = 1f - dimPercent.coerceIn(0, 90) / 100f
    val warmth = warmthPercent.coerceIn(0, 100) / 100f
    val tint = Color(red = brightness, green = brightness * (1f - 0.3f * warmth), blue = brightness * (1f - 0.75f * warmth))
    Box(Modifier.fillMaxSize().drawBehind { drawRect(tint, blendMode = BlendMode.Multiply) })
}

/** Readers on screen that hide the system bars: two for a moment while one chapter replaces another. */
private var immersiveReaders = 0

/**
 * Hides the status bar (clock, battery) and navigation bar while reading, and
 * optionally keeps the screen on. A swipe from the edge shows them for a moment.
 */
@Composable
private fun ImmersiveMode(hideBars: Boolean, keepScreenOn: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, hideBars, keepScreenOn) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        fun apply() {
            controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (hideBars) controller?.hide(WindowInsetsCompat.Type.systemBars()) else controller?.show(WindowInsetsCompat.Type.systemBars())
        }
        apply()
        // Some phones bring the bars back after the notification shade, a dialog or
        // another app; hide them again whenever the reader has focus again.
        val onFocus = ViewTreeObserver.OnWindowFocusChangeListener { focused -> if (focused) apply() }
        view.viewTreeObserver.addOnWindowFocusChangeListener(onFocus)
        immersiveReaders++
        view.keepScreenOn = keepScreenOn
        onDispose {
            if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnWindowFocusChangeListener(onFocus)
            immersiveReaders--
            // Opening the next chapter starts the new reader before the old one leaves:
            // only the last reader to leave brings the bars back.
            if (immersiveReaders == 0) {
                controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
                controller?.show(WindowInsetsCompat.Type.systemBars())
                view.keepScreenOn = false
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** How far one tap or volume key scrolls a webtoon, as a fraction of the screen. */
private const val SCROLL_FRACTION = 0.75f

/** Auto-scroll distance per second at speed 1, in screen heights; speed 10 is ten times that. */
private const val AUTO_SCROLL_SCREENS_PER_SECOND = 0.02f

/** Bookmark the current page with an optional note, or edit / remove its bookmark. */
@Composable
private fun PageBookmarkDialog(
    page: Int,
    existing: PageBookmark?,
    onSave: (String) -> Unit,
    onDelete: (PageBookmark) -> Unit,
    onDismiss: () -> Unit,
) {
    var note by rememberSaveable { mutableStateOf(existing?.note.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Bookmark page ${page + 1}" else "Page ${page + 1} bookmark") },
        text = {
            OutlinedTextField(
                value = note,
                onValueChange = { note = it.take(500) },
                label = { Text("Note (optional)") },
                placeholder = { Text("What's on this page?") },
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(note) }) { Text("Save") } },
        dismissButton = {
            if (existing != null) {
                TextButton(onClick = { onDelete(existing) }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            } else {
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

/**
 * Runs a long-press action on a page: fetches the page as the source sent it, then saves,
 * shares or sets it as wallpaper, and says how it went. Saving on Android 8 and 9 asks for
 * the storage permission first.
 */
@Composable
private fun rememberPageAction(vm: ReaderViewModel): (PagePick, PageAction) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val run: (PagePick, PageAction) -> Unit = remember(vm, context) {
        { pick, action ->
            scope.launch {
                try {
                    val (bytes, name) = vm.pageFile(pick.chapterId, pick.index)
                    val message = when (action) {
                        PageAction.Save -> PageExport.save(context, bytes, name)
                        PageAction.Share -> { PageExport.share(context, bytes, name); null }
                        PageAction.SetAs -> { PageExport.setAs(context, bytes, name); null }
                        PageAction.WallpaperHome, PageAction.WallpaperLock, PageAction.WallpaperBoth ->
                            PageExport.setWallpaper(context, bytes, action)
                    }
                    if (message != null) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val what = when (action) {
                        PageAction.Save -> "save"
                        PageAction.Share -> "share"
                        else -> "set"
                    }
                    Toast.makeText(context, "Couldn't $what the page: ${e.userMessage()}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    var waiting by remember { mutableStateOf<PagePick?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val pick = waiting ?: return@rememberLauncherForActivityResult
        waiting = null
        if (granted) run(pick, PageAction.Save)
        else Toast.makeText(context, "Noctra needs storage access to save pages on this Android version", Toast.LENGTH_LONG).show()
    }
    return { pick, action ->
        val needsPermission = action == PageAction.Save && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            waiting = pick
            permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            run(pick, action)
        }
    }
}

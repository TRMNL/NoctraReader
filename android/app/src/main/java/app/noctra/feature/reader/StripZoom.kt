package app.noctra.feature.reader

import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Zooms the webtoon strip: [content] is the lazy column of [list], drawn at [zoom]. Up and
 * down drags scroll the list, sideways ones move the zoomed view. The column must turn its
 * own scrolling off while zoomed.
 */
@Composable
internal fun ZoomableStrip(list: LazyListState, zoom: PageZoom, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    // The list's own fling, so a swipe goes as far zoomed as it does unzoomed.
    val fling by rememberUpdatedState(ScrollableDefaults.flingBehavior())
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { zoom.size = it }
            .pointerInput(list, zoom) {
                detectStripZoom(
                    zoom,
                    onTouch = {
                        val moving = list.isScrollInProgress
                        if (moving) scope.launch { list.stopScroll() }
                        moving
                    },
                    onPan = { pan ->
                        // Finger movement on screen is [zoom.scale] times the list's own pixels.
                        val wanted = -pan.y / zoom.scale
                        val scrolled = if (wanted == 0f) 0f else list.dispatchRawDelta(wanted)
                        // At either end of the strip, the rest moves the zoomed view instead.
                        zoom.transform(1f, Offset(pan.x, -(wanted - scrolled) * zoom.scale))
                    },
                    onFling = { velocity -> scope.launch { list.flingBy(velocity, zoom.scale, fling) } },
                    onPinchEnd = { scope.launch { zoom.settle() } },
                )
            }
            .graphicsLayer(scaleX = zoom.scale, scaleY = zoom.scale, translationX = zoom.offset.x, translationY = zoom.offset.y),
    ) { content() }
}

/**
 * Pinch to zoom the webtoon strip, and drag it around while zoomed. Unzoomed, touches are
 * left alone so the list scrolls as usual, until two fingers clearly pinch: a thumb resting
 * on the screen is not a pinch. Runs before the list sees the touch, and only takes over a
 * drag once it passes the touch slop, so taps and double taps still reach the list.
 *
 * [onTouch] runs when a finger lands while zoomed, and returns true if that stopped the
 * strip moving (the touch is then not a tap). [onFling] gets the scroll speed in screen
 * pixels a second.
 */
private suspend fun PointerInputScope.detectStripZoom(
    zoom: PageZoom,
    onTouch: () -> Boolean,
    onPan: (Offset) -> Unit,
    onFling: (velocityY: Float) -> Unit,
    onPinchEnd: () -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        // Whoever starts with a touch keeps it: the list ignores one that lands while zoomed,
        // even if the zoom ends before the finger lifts.
        val startedZoomed = zoom.zoomed
        if (startedZoomed && onTouch()) down.consume()
        val velocity = VelocityTracker()
        var dragging = false
        var pinching = false
        var slop = Offset.Zero
        var pinch = 1f
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.none { it.pressed }) break
            val fingers = event.changes.count { it.pressed }
            if (fingers >= 2 && !pinching) {
                pinch *= event.calculateZoom()
                // How far the fingers moved apart or together, in pixels.
                pinching = abs(1f - pinch) * event.calculateCentroidSize(useCurrent = false) > viewConfiguration.touchSlop
            }
            if (!startedZoomed && !pinching) continue
            val pan = event.calculatePan()
            if (fingers >= 2 && pinching) {
                zoom.transform(event.calculateZoom(), Offset.Zero, event.calculateCentroid(useCurrent = true))
            }
            if (!dragging) {
                slop += pan
                dragging = pinching || slop.getDistance() > viewConfiguration.touchSlop
                if (!dragging) continue
            }
            onPan(pan)
            event.changes.firstOrNull { it.pressed }?.let { velocity.addPosition(it.uptimeMillis, it.position) }
            event.changes.forEach { if (it.positionChanged()) it.consume() }
        }
        if (pinching) {
            onPinchEnd()
        } else if (dragging) {
            val max = viewConfiguration.maximumFlingVelocity
            onFling(-velocity.calculateVelocity(Velocity(max, max)).y)
        }
    }
}

/** Carries on scrolling the list after a drag that let go at [velocity] screen pixels a second. */
private suspend fun LazyListState.flingBy(velocity: Float, scale: Float, behavior: FlingBehavior) {
    if (velocity == 0f) return
    scroll {
        val inList = this
        // The fling runs in screen pixels; the list scrolls in its own, [scale] times smaller.
        val onScreen = object : ScrollScope {
            override fun scrollBy(pixels: Float) = inList.scrollBy(pixels / scale) * scale
        }
        with(behavior) { onScreen.performFling(velocity) }
    }
}

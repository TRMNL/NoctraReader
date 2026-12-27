package app.noctra.feature.reader

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatorMutex
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.unit.IntSize

/**
 * Zoom and pan of a reader page (or the whole webtoon strip), drawn with a graphics
 * layer scaled about the centre of a view of [size]. [offset] is kept inside the
 * scaled content, so a zoomed page never slides off the screen.
 */
@Stable
internal class PageZoom(private val doubleTapScale: Float = DOUBLE_TAP_SCALE) {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set

    /** The size of the view being zoomed, set from its layout. */
    var size: IntSize = IntSize.Zero

    /** Lets only the newest zoom animation run. */
    private val animations = MutatorMutex()

    val zoomed: Boolean get() = scale > 1f

    /**
     * Applies a pinch or drag: [zoom] times bigger about [centroid] (the view centre when
     * null), then moved by [pan]. Returns the part of [pan] that couldn't be used because
     * the edge of the content was reached.
     */
    fun transform(zoom: Float, pan: Offset, centroid: Offset? = null): Offset {
        val newScale = (scale * zoom).coerceIn(1f, MAX_SCALE)
        val anchored = if (centroid == null) offset * (newScale / scale) else {
            // Keep the content under the fingers where it is.
            val p = centroid - center()
            p - (p - offset) * (newScale / scale)
        }
        scale = newScale
        val wanted = anchored + pan
        offset = clamp(wanted, newScale)
        return wanted - offset
    }

    /** Double tap: zooms in towards [at], or back out when already zoomed. */
    suspend fun toggle(at: Offset) {
        if (zoomed) {
            animateTo(1f, Offset.Zero)
        } else {
            // The tapped spot stays under the finger as the page grows.
            val target = doubleTapScale
            animateTo(target, clamp((at - center()) * (1f - target), target))
        }
    }

    /**
     * Goes back to the whole page if it is only just zoomed. Fingers that brushed the screen
     * leave a zoom too small to see, but one that still changes how swipes work.
     */
    suspend fun settle() {
        if (zoomed && scale < MIN_KEPT_SCALE) animateTo(1f, Offset.Zero)
    }

    /** Snaps back to the whole page, e.g. when the page changes. */
    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    private suspend fun animateTo(targetScale: Float, targetOffset: Offset) {
        val fromScale = scale
        val fromOffset = offset
        animations.mutate {
            animate(0f, 1f, animationSpec = tween(ANIMATION_MS, easing = FastOutSlowInEasing)) { f, _ ->
                scale = fromScale + (targetScale - fromScale) * f
                offset = lerp(fromOffset, targetOffset, f)
            }
        }
    }

    private fun center() = Offset(size.width / 2f, size.height / 2f)

    private fun clamp(o: Offset, s: Float): Offset {
        val maxX = (s - 1f) * size.width / 2f
        val maxY = (s - 1f) * size.height / 2f
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    companion object {
        const val MAX_SCALE = 5f

        /** A pinch that ends below this goes back to the whole page. */
        const val MIN_KEPT_SCALE = 1.1f

        const val DOUBLE_TAP_SCALE = 2.5f
        private const val ANIMATION_MS = 220
    }
}


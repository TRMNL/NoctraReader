package app.noctra.feature.reader

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Swiping the webtoon strip, with and without zoom, and after fingers brush the screen. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class StripZoomTest {
    @get:Rule val compose = createComposeRule()

    private val list = LazyListState()
    private val zoom = PageZoom(doubleTapScale = 2f)

    private fun show() {
        compose.setContent {
            ZoomableStrip(list, zoom) {
                LazyColumn(Modifier.fillMaxSize(), state = list, userScrollEnabled = !zoom.zoomed) {
                    items(200) { Box(Modifier.fillMaxWidth().height(400.dp)) }
                }
            }
        }
        compose.waitForIdle()
    }

    /** How far down the strip the top of the screen is, in the list's pixels. */
    private fun place(): Int {
        val row = list.layoutInfo.visibleItemsInfo.first()
        return row.index * row.size - row.offset
    }

    /** Two fingers above and below the centre move from [from] to [to] pixels apart, without lifting. */
    private fun spread(from: Float, to: Float) = compose.onRoot().performTouchInput {
        down(0, center - Offset(0f, from / 2))
        down(1, center + Offset(0f, from / 2))
        updatePointerTo(0, center - Offset(0f, to / 2))
        updatePointerTo(1, center + Offset(0f, to / 2))
        move()
    }

    private fun lift() {
        compose.onRoot().performTouchInput { up(0); up(1) }
        compose.waitForIdle()
    }

    private fun swipeUp() = compose.onRoot().performTouchInput {
        swipe(center + Offset(0f, 100f), center - Offset(0f, 100f), durationMillis = 100)
    }

    @Test
    fun `two fingers barely moving don't zoom`() {
        show()
        spread(200f, 204f)
        lift()
        assertEquals(1f, zoom.scale)
    }

    @Test
    fun `a tiny pinch goes back to normal`() {
        show()
        // Far enough apart to pass the touch slop with a zoom of only 1.09.
        spread(400f, 436f)
        assertTrue("scale ${zoom.scale}", zoom.zoomed)
        lift()
        assertEquals(1f, zoom.scale)
        assertEquals(Offset.Zero, zoom.offset)
    }

    @Test
    fun `a real pinch stays zoomed`() {
        show()
        spread(100f, 200f)
        lift()
        assertEquals(2f, zoom.scale, 0.01f)
    }

    @Test
    fun `touching a zoomed strip stops it`() {
        show()
        compose.runOnIdle { zoom.transform(2f, Offset.Zero) }
        compose.mainClock.autoAdvance = false
        swipeUp()
        compose.mainClock.advanceTimeBy(100)
        val before = place()
        compose.mainClock.advanceTimeBy(50)
        assertTrue("still moving", place() > before)
        compose.onRoot().performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(50)
        val stopped = place()
        compose.mainClock.advanceTimeBy(500)
        assertEquals(stopped, place())
    }

    @Test
    fun `a swipe goes as far zoomed as unzoomed`() {
        show()
        swipeUp()
        compose.waitForIdle()
        val plain = place()
        compose.runOnIdle { zoom.transform(2f, Offset.Zero) }
        swipeUp()
        compose.waitForIdle()
        // On screen, a zoomed strip moves twice as far as its list.
        val zoomed = (place() - plain) * 2
        assertEquals(plain.toFloat(), zoomed.toFloat(), plain * 0.15f)
    }
}

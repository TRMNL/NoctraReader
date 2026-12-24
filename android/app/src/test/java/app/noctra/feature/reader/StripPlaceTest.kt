package app.noctra.feature.reader

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The webtoon strip's list, as chapters join and leave above the page on screen. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class StripPlaceTest {
    @get:Rule val compose = createComposeRule()

    private fun rows(chapters: IntRange, pages: Int) =
        chapters.flatMap { c -> List(pages) { "p:$c:$it" } + "gap:$c:${c + 1}" }

    /** Shows page [key], 30 pixels in, then swaps the chapters: which row is on top, and how far in? */
    private fun afterChange(before: List<String>, after: List<String>, key: String, keep: Boolean = true): Pair<Any?, Int> {
        var keys by mutableStateOf(before)
        val list = LazyListState(before.indexOf(key), 30)
        compose.setContent {
            // Read here, as the reader does: read inside the list, the change would be laid
            // out before this is composed again.
            val now = keys
            if (keep) KeepStripPlace(list, now)
            LazyColumn(Modifier.fillMaxSize(), state = list) {
                items(now, key = { it }) { Box(Modifier.fillMaxWidth().height(400.dp)) }
            }
        }
        compose.waitForIdle()
        keys = after
        compose.waitForIdle()
        return list.layoutInfo.visibleItemsInfo.first().key to list.firstVisibleItemScrollOffset
    }

    @Test
    fun `a long chapter leaving above doesn't skip pages`() =
        assertEquals("p:5:0" to 30, afterChange(rows(3..6, 150), rows(4..6, 150), "p:5:0"))

    @Test
    fun `a long chapter loading above doesn't go back pages`() =
        assertEquals("p:5:0" to 30, afterChange(rows(5..5, 150), rows(4..5, 150), "p:5:0"))

    @Test
    fun `short chapters keep the place too`() =
        assertEquals("p:5:0" to 30, afterChange(rows(3..6, 20), rows(4..6, 20), "p:5:0"))

    /** Why [KeepStripPlace] is needed. If this starts to fail, the list may no longer need the help. */
    @Test
    fun `on its own the list skips a whole long chapter`() =
        assertEquals("p:6:0" to 30, afterChange(rows(3..6, 150), rows(4..6, 150), "p:5:0", keep = false))
}

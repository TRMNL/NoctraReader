package app.noctra.feature.reader

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import kotlin.math.abs

/**
 * Keeps [list] on the row it shows when rows are added or removed far above it.
 *
 * A lazy list finds its place again by the key of its first row, but it only looks about
 * 100 rows either way. When a chapter with more pages than that joined or left the top of
 * the strip, the list kept its old row number instead, which put the reader that many pages
 * further on (or back). [keys] are the rows' keys, in order.
 */
@Composable
internal fun KeepStripPlace(list: LazyListState, keys: List<String>) {
    // Runs once the new rows are known and before they are laid out, so nothing jumps on screen.
    SideEffect {
        val shown = list.layoutInfo.visibleItemsInfo.firstOrNull()?.key ?: return@SideEffect
        val row = keys.indexOf(shown)
        // Nearer moves are left to the list, which makes them without stopping a scroll.
        if (row >= 0 && abs(row - list.firstVisibleItemIndex) > LIST_FINDS_WITHIN) {
            list.requestScrollToItem(row, list.firstVisibleItemScrollOffset)
        }
    }
}

/** Safely under the distance a lazy list searches for a moved row. */
private const val LIST_FINDS_WITHIN = 90

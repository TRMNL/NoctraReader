package app.noctra.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration

/**
 * Window width classes, as in Material's guidance: compact (phones held upright),
 * medium (small tablets, unfolded foldables, phones on their side) and expanded
 * (tablets, large foldables).
 */
enum class WidthClass { Compact, Medium, Expanded }

/** Medium starts here, in dp. */
const val MEDIUM_WIDTH_DP = 600

/** Expanded starts here, in dp. */
const val EXPANDED_WIDTH_DP = 840

fun widthClassOf(widthDp: Int): WidthClass = when {
    widthDp >= EXPANDED_WIDTH_DP -> WidthClass.Expanded
    widthDp >= MEDIUM_WIDTH_DP -> WidthClass.Medium
    else -> WidthClass.Compact
}

/** The current window's width class; it changes as a foldable opens or the window is resized. */
@Composable
fun windowWidthClass(): WidthClass = widthClassOf(LocalConfiguration.current.screenWidthDp)

/** Whether the window is wider than it is tall. */
@Composable
fun isLandscapeWindow(): Boolean = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }

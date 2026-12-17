package app.noctra.ui.components

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Room for the status bar and camera cutout above top bars.
 *
 * The default (visible system bars) reads zero while the bars are hidden or only shown for a
 * moment, as after full-screen reading, which left titles under the clock and battery. These
 * insets keep the space whether the bars are showing or not.
 */
@OptIn(ExperimentalLayoutApi::class)
val TopBarInsets: WindowInsets
    @Composable get() = WindowInsets.systemBarsIgnoringVisibility
        .union(WindowInsets.displayCutout)
        .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)

/** Keeps content clear of the status bar, like [TopBarInsets] does for top bars. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Modifier.statusBarSpace(): Modifier = windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)

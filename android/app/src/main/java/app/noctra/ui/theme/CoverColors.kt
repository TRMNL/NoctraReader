package app.noctra.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noctra.ui.navigation.appContainer
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Accent per cover URL for this run of the app; 0 means "no accent" (black-and-white cover). */
private val accents = ConcurrentHashMap<String, Int>()

/**
 * Tints [content] with the accent colour of a series' cover (Settings > Appearance >
 * "Cover colors"). The theme's backgrounds stay as they are; only accents change, so
 * every theme keeps its look. Covers without much colour leave the theme untouched.
 */
@Composable
fun CoverColors(coverUrl: String?, sourceId: String?, content: @Composable () -> Unit) {
    val container = appContainer()
    val enabled by container.settings.coverColors.flow.collectAsStateWithLifecycle()
    val accent by produceState(coverUrl?.let { accents[it] }, coverUrl, enabled) {
        if (!enabled || coverUrl == null) {
            value = null
            return@produceState
        }
        value = accents[coverUrl] ?: runCatching { container.core.coverAccent(coverUrl, sourceId)?.toInt() ?: 0 }
            .getOrNull()
            ?.also { accents[coverUrl] = it }
    }
    val base = MaterialTheme.colorScheme
    val target = accent?.takeIf { enabled && it != 0 }?.let { base.tintedBy(Color(it)) } ?: base
    MaterialTheme(colorScheme = target.animated(), content = content)
}

/** [CoverColors] for a series by id: looks up its cover first. */
@Composable
fun CoverColors(mangaId: Long, content: @Composable () -> Unit) {
    val core = appContainer().core
    val manga by produceState<Pair<String?, String?>?>(null, mangaId) {
        value = runCatching { withContext(Dispatchers.IO) { core.manga(mangaId).manga } }.getOrNull()?.let { it.coverUrl to it.sourceId }
    }
    CoverColors(manga?.first, manga?.second, content)
}

/** Fades accents in, so the page doesn't flash when the cover's colour arrives. */
@Composable
private fun ColorScheme.animated(): ColorScheme {
    @Composable
    fun Color.anim() = animateColorAsState(this, tween(450), label = "cover color").value
    return copy(
        primary = primary.anim(),
        onPrimary = onPrimary.anim(),
        primaryContainer = primaryContainer.anim(),
        onPrimaryContainer = onPrimaryContainer.anim(),
        secondaryContainer = secondaryContainer.anim(),
        onSecondaryContainer = onSecondaryContainer.anim(),
        tertiary = tertiary.anim(),
        surfaceTint = surfaceTint.anim(),
    )
}

/** Builds accent colours from [seed] at the lightness the theme's own accents use. */
internal fun ColorScheme.tintedBy(seed: Color): ColorScheme {
    val dark = background.luminance() < 0.5f
    val hsl = FloatArray(3).also { ColorUtils.colorToHSL(seed.toArgb(), it) }
    fun tone(lightness: Float, saturation: Float = hsl[1].coerceIn(0.45f, 0.85f)) =
        Color(ColorUtils.HSLToColor(floatArrayOf(hsl[0], saturation, lightness)))
    fun on(c: Color) = if (c.luminance() > 0.4f) Color(0xFF111114) else Color.White
    val primary = if (dark) tone(0.72f) else tone(0.40f)
    val primaryContainer = if (dark) tone(0.28f) else tone(0.88f)
    val secondaryContainer = if (dark) tone(0.24f, 0.30f) else tone(0.90f, 0.35f)
    // A neighbouring hue for the few places themes use tertiary (e.g. "running late").
    val tertiaryHue = (hsl[0] + 35f) % 360f
    val tertiary = Color(ColorUtils.HSLToColor(floatArrayOf(tertiaryHue, hsl[1].coerceIn(0.45f, 0.85f), if (dark) 0.72f else 0.40f)))
    return copy(
        primary = primary,
        onPrimary = on(primary),
        primaryContainer = primaryContainer,
        onPrimaryContainer = on(primaryContainer),
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = on(secondaryContainer),
        tertiary = tertiary,
        surfaceTint = primary,
    )
}

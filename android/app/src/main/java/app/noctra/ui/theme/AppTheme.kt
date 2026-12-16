package app.noctra.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import org.json.JSONObject

/**
 * A theme file turned into colors. The format (and its validation) lives in the
 * core (`crates/core/src/themes.rs`) and the themes repository's README; this
 * only reads files the core has already accepted, or the bundled ones.
 */
data class AppTheme(
    val id: String,
    val name: String,
    val author: String,
    val description: String,
    val version: String,
    /** "builtin", "local" (imported file) or the repository URL. */
    val source: String,
    val cornerRadius: Int,
    val layout: ThemeLayout,
    val dark: ColorScheme?,
    val light: ColorScheme?,
) {
    val builtin get() = source == BUILTIN

    /** Accent, background and a raised surface, for previews. */
    val swatch: List<Color>
        get() = (dark ?: light)!!.let { listOf(it.primary, it.background, it.surfaceContainerHigh) }

    /** The palette to use, honoring a theme that only has one. */
    fun scheme(darkMode: Boolean): ColorScheme = if (darkMode) dark ?: light!! else light ?: dark!!

    companion object {
        const val BUILTIN = "builtin"
        const val DEFAULT_CORNER = 14

        fun parse(json: String, source: String): AppTheme {
            val o = JSONObject(json)
            return AppTheme(
                id = o.getString("id"),
                name = o.getString("name"),
                author = o.optString("author"),
                description = o.optString("description"),
                version = o.getString("version"),
                source = source,
                cornerRadius = o.optInt("corner_radius", DEFAULT_CORNER).coerceIn(0, 32),
                layout = o.optJSONObject("layout").let { l ->
                    ThemeLayout(
                        spotlightLibrary = l?.optString("library") == "spotlight",
                        bannerDetails = l?.optString("details") == "banner",
                    )
                },
                dark = o.optJSONObject("dark")?.let { buildScheme(it.colors(), dark = true) },
                light = o.optJSONObject("light")?.let { buildScheme(it.colors(), dark = false) },
            )
        }
    }
}

/**
 * Which variant of each screen the theme uses. The defaults are the app's
 * standard ("classic") look; a theme opts into the others in its `layout`.
 */
data class ThemeLayout(
    /** Library opens with a big "Continue reading" card showing the cover art. */
    val spotlightLibrary: Boolean = false,
    /** Series pages open with full-width cover art instead of a small cover. */
    val bannerDetails: Boolean = false,
)

/** The current theme's layout, for screens that have variants. */
val LocalThemeLayout = androidx.compose.runtime.staticCompositionLocalOf { ThemeLayout() }

private fun JSONObject.colors(): Map<String, Color> =
    keys().asSequence().associateWith { key -> parseHex(getString(key)) }

private fun parseHex(hex: String): Color {
    val v = hex.removePrefix("#").toLong(16)
    return if (hex.length == 7) Color(0xFF000000 or v) else Color(v)
}

/** Text color that reads on [background]. */
private fun contentOn(background: Color, dark: Color = Color(0xFF141414), light: Color = Color.White) =
    if (background.luminance() > 0.4f) dark else light

/**
 * Builds a full Material color scheme from the roles a theme sets, deriving
 * the rest from its accent and background so a two-color theme still looks
 * finished.
 */
private fun buildScheme(c: Map<String, Color>, dark: Boolean): ColorScheme {
    val primary = c.getValue("primary")
    val background = c.getValue("background")
    val onBackground = c["on_background"] ?: if (dark) Color(0xFFECE9E6) else Color(0xFF1A1A1C)
    // Raised surfaces step from the background toward the text color (dark) or toward white/ink (light).
    fun lift(step: Float) = if (dark) lerp(background, onBackground, step) else lerp(background, onBackground, step * 0.6f)
    val surface = c["surface"] ?: background
    val containerHigh = c["surface_container_high"] ?: lift(0.09f)
    val primaryContainer = c["primary_container"] ?: lerp(background, primary, if (dark) 0.28f else 0.2f)
    val secondary = c["secondary"] ?: lerp(primary, onBackground, 0.45f)
    val secondaryContainer = c["secondary_container"] ?: lift(0.12f)
    val tertiary = c["tertiary"] ?: lerp(primary, Color(0xFF4CC38A), 0.6f)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = primary,
        onPrimary = c["on_primary"] ?: contentOn(primary),
        primaryContainer = primaryContainer,
        onPrimaryContainer = c["on_primary_container"] ?: contentOn(primaryContainer, dark = lerp(primary, Color.Black, 0.6f), light = lerp(primary, Color.White, 0.75f)),
        inversePrimary = lerp(primary, if (dark) Color.Black else Color.White, 0.3f),
        secondary = secondary,
        onSecondary = c["on_secondary"] ?: contentOn(secondary),
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = c["on_secondary_container"] ?: onBackground,
        tertiary = tertiary,
        onTertiary = c["on_tertiary"] ?: contentOn(tertiary),
        tertiaryContainer = lerp(background, tertiary, 0.25f),
        onTertiaryContainer = onBackground,
        background = background,
        onBackground = onBackground,
        surface = surface,
        onSurface = c["on_surface"] ?: onBackground,
        surfaceVariant = c["surface_variant"] ?: containerHigh,
        onSurfaceVariant = c["on_surface_variant"] ?: lerp(onBackground, background, 0.32f),
        surfaceTint = primary,
        inverseSurface = onBackground,
        inverseOnSurface = background,
        surfaceBright = lift(0.16f),
        surfaceDim = background,
        surfaceContainerLowest = c["surface_container_lowest"] ?: if (dark) lerp(background, Color.Black, 0.35f) else Color.White,
        surfaceContainerLow = c["surface_container_low"] ?: lift(0.035f),
        surfaceContainer = c["surface_container"] ?: lift(0.06f),
        surfaceContainerHigh = containerHigh,
        surfaceContainerHighest = c["surface_container_highest"] ?: lift(0.13f),
        outline = c["outline"] ?: lerp(onBackground, background, 0.6f),
        outlineVariant = c["outline_variant"] ?: lerp(onBackground, background, 0.82f),
        error = c["error"] ?: base.error,
        onError = c["on_error"] ?: base.onError,
        scrim = Color.Black,
    )
}

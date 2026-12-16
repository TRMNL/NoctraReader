package app.noctra.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.noctra.data.ThemeMode

// Noctra palette: a deep night base with a soft violet accent.
private val Violet = Color(0xFF9B7BFF)
private val VioletDeep = Color(0xFF6A4FD8)
private val Night = Color(0xFF0F0D1A)
private val NightSurface = Color(0xFF17142A)
private val NightSurfaceHigh = Color(0xFF221E3A)
private val Mist = Color(0xFFE8E3FF)

private val DarkColors = darkColorScheme(
    primary = Violet,
    onPrimary = Color(0xFF1B0F4D),
    primaryContainer = Color(0xFF3B2A8C),
    onPrimaryContainer = Mist,
    secondary = Color(0xFFC9BEFF),
    onSecondary = Color(0xFF2A2350),
    secondaryContainer = Color(0xFF2C2650),
    onSecondaryContainer = Mist,
    tertiary = Color(0xFF7FD6C9),
    background = Night,
    onBackground = Mist,
    surface = Night,
    onSurface = Mist,
    surfaceVariant = NightSurfaceHigh,
    onSurfaceVariant = Color(0xFFB9B2D6),
    surfaceContainerLowest = Color(0xFF0B0914),
    surfaceContainerLow = Color(0xFF141124),
    surfaceContainer = NightSurface,
    surfaceContainerHigh = NightSurfaceHigh,
    surfaceContainerHighest = Color(0xFF2B2647),
    outline = Color(0xFF5E5780),
    outlineVariant = Color(0xFF332D52),
    error = Color(0xFFFF8A9A),
)

private val LightColors = lightColorScheme(
    primary = VioletDeep,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE6DEFF),
    onPrimaryContainer = Color(0xFF22005D),
    secondary = Color(0xFF625B80),
    secondaryContainer = Color(0xFFE8E0FF),
    tertiary = Color(0xFF00897B),
    background = Color(0xFFFCFAFF),
    surface = Color(0xFFFCFAFF),
    surfaceContainerLow = Color(0xFFF6F2FF),
    surfaceContainer = Color(0xFFF0EBFB),
    surfaceContainerHigh = Color(0xFFEAE5F6),
    surfaceContainerHighest = Color(0xFFE4DFF0),
)

private val NoctraTypography = Typography().let { base ->
    base.copy(
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

private val NoctraShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
)

@Composable
fun NoctraTheme(
    themeMode: ThemeMode = ThemeMode.System,
    dynamicColor: Boolean = false,
    pureBlack: Boolean = false,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    val colors = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        dark -> DarkColors
        else -> LightColors
    }.let { if (dark && pureBlack) it.pureBlack() else it }
    MaterialTheme(colorScheme = colors, typography = NoctraTypography, shapes = NoctraShapes, content = content)
}

/** True-black backgrounds for OLED screens; raised surfaces stay slightly lifted so they remain visible. */
private fun ColorScheme.pureBlack(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0A0A0D),
    surfaceContainer = Color(0xFF101014),
    surfaceContainerHigh = Color(0xFF17171C),
    surfaceContainerHighest = Color(0xFF1F1F25),
)

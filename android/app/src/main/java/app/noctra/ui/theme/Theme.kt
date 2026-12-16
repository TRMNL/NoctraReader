package app.noctra.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.noctra.data.ThemeMode

private val NoctraTypography = Typography().let { base ->
    base.copy(
        displaySmall = base.displaySmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
        headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
        headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.25).sp),
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

/** Shapes scaled from the theme's corner radius (14 dp gives the original look). */
private fun shapesFor(radius: Int): Shapes {
    fun r(scale: Float) = RoundedCornerShape((radius * scale).dp)
    return Shapes(extraSmall = r(0.43f), small = r(0.71f), medium = r(1f), large = r(1.43f), extraLarge = r(2f))
}

/** True when the app is drawn dark for this mode and theme. */
@Composable
fun isDarkTheme(themeMode: ThemeMode, theme: AppTheme): Boolean = when {
    theme.light == null -> true
    theme.dark == null -> false
    themeMode == ThemeMode.Light -> false
    themeMode == ThemeMode.Dark -> true
    else -> isSystemInDarkTheme()
}

@Composable
fun NoctraTheme(
    theme: AppTheme,
    themeMode: ThemeMode = ThemeMode.System,
    dynamicColor: Boolean = false,
    pureBlack: Boolean = false,
    content: @Composable () -> Unit,
) {
    val dark = isDarkTheme(themeMode, theme)
    val colors = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        else -> theme.scheme(dark)
    }.let { if (dark && pureBlack) it.pureBlack() else it }
    val shapes = remember(theme.cornerRadius) { shapesFor(theme.cornerRadius) }
    androidx.compose.runtime.CompositionLocalProvider(LocalThemeLayout provides theme.layout) {
        MaterialTheme(colorScheme = colors, typography = NoctraTypography, shapes = shapes, content = content)
    }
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

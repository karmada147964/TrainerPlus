package nl.nielsnotsmurf.cleanui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Trainer+ obsidian dark palette: high-contrast dark surfaces meant to be effortless to
 * read under gym lighting without screen glare. Crisp off-white is the primary ink,
 * one dynamic accent marks load and Start actions, and each lifter brings a vivid colour.
 *
 * The accent follows the trainer LED colour picked in Settings (sport coral-red by default).
 * Reads are snapshot state, so screens recolour as soon as it changes.
 */
object CleanColors {
    val Background = Color(0xFF0C1017)
    val Surface = Color(0xFF151B26)
    val Elevated = Color(0xFF1F2736)
    val Ink = Color(0xFFF3F6FA)
    /** Text/icon colour rendered on top of an [Ink]-filled chip or button. */
    val OnInk = Color(0xFF0C1017)
    val Muted = Color(0xFF94A3B8)
    val Line = Color(0xFF263042)
    val Success = Color(0xFF22C55E)
    val Danger = Color(0xFFF87171)

    val DefaultAccent = Color(0xFFFF453A)

    private var led by mutableStateOf(DefaultAccent)

    /** The LED colour as it is, for glows. */
    val Glow: Color get() = led

    /** The LED colour, darkened where needed so white text and icons stay readable on it. */
    val Accent: Color get() = darkenTo(led, maxLuminance = 0.34f)
    /** Subtle dark-tinted surface derived from the LED colour, for badges and soft pills. */
    val AccentSoft: Color get() = lerp(led, Surface, 0.78f)

    /** Accent for text on dark surfaces, brightened when needed so it stays legible. */
    val AccentInk: Color get() = lightenTo(led, minLuminance = 0.30f)

    fun setAccent(color: Color) {
        led = color
    }

    private fun darkenTo(color: Color, maxLuminance: Float): Color {
        var t = 0f
        var c = color
        while (c.luminance() > maxLuminance && t < 0.8f) {
            t += 0.05f
            c = lerp(color, Color.Black, t)
        }
        return c
    }

    private fun lightenTo(color: Color, minLuminance: Float): Color {
        var t = 0f
        var c = color
        while (c.luminance() < minLuminance && t < 0.75f) {
            t += 0.05f
            c = lerp(color, Color.White, t)
        }
        return c
    }
}

private fun cleanColorScheme() = darkColorScheme(
    primary = CleanColors.Ink,
    onPrimary = CleanColors.OnInk,
    primaryContainer = CleanColors.Surface,
    onPrimaryContainer = CleanColors.Ink,
    secondary = CleanColors.Accent,
    onSecondary = Color.White,
    secondaryContainer = CleanColors.AccentSoft,
    onSecondaryContainer = CleanColors.AccentInk,
    tertiary = CleanColors.Success,
    onTertiary = CleanColors.OnInk,
    background = CleanColors.Background,
    onBackground = CleanColors.Ink,
    surface = CleanColors.Background,
    onSurface = CleanColors.Ink,
    surfaceVariant = CleanColors.Surface,
    onSurfaceVariant = CleanColors.Muted,
    surfaceContainer = CleanColors.Surface,
    surfaceContainerLow = CleanColors.Background,
    surfaceContainerHigh = CleanColors.Elevated,
    surfaceContainerHighest = CleanColors.Line,
    outline = CleanColors.Line,
    outlineVariant = CleanColors.Line,
    error = CleanColors.Danger,
    onError = CleanColors.OnInk
)

private val CleanTypography = Typography(
    displayLarge = TextStyle(fontSize = 96.sp, fontWeight = FontWeight.Black, lineHeight = 96.sp, letterSpacing = (-2).sp),
    displayMedium = TextStyle(fontSize = 44.sp, fontWeight = FontWeight.Bold, lineHeight = 46.sp, letterSpacing = (-1).sp),
    headlineLarge = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.Bold, lineHeight = 34.sp, letterSpacing = (-0.6).sp),
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 28.sp),
    titleLarge = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.SemiBold, lineHeight = 24.sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, color = CleanColors.Muted),
    labelLarge = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold),
    labelMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
)

private val CleanShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun CleanTheme(content: @Composable () -> Unit) {
    val accent = CleanColors.Accent
    val colorScheme = remember(accent) { cleanColorScheme() }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = CleanTypography,
        shapes = CleanShapes,
        content = content
    )
}

/** Lifter colours, tuned to pop cleanly on dark surfaces. Gently brightens dark saved profile hues. */
object LifterColors {
    private val palette = listOf(
        Color(0xFF60A5FA), // sky blue
        Color(0xFFF472B6), // rose pink
        Color(0xFF2DD4BF), // bright teal
        Color(0xFFA78BFA)  // soft violet
    )

    fun forLifter(colorArgb: Int, index: Int): Color {
        val c = Color(colorArgb)
        val luminance = 0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue
        return when {
            luminance in 0.20f..0.92f -> c
            luminance in 0.04f..0.20f -> lerp(c, Color.White, 0.35f)
            else -> palette[index % palette.size]
        }
    }
}

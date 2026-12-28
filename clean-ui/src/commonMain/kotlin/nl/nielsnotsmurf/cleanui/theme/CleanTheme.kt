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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Trainer+ brand palette: precision smart-gym hardware meets high-contrast telemetry.
 * Obsidian dark canvas (#0F1115), elevated slate cards (#1A1F29), subtle hairline borders (#2A3140),
 * Electric Cyan primary accent (#00E5FF), pure white text, and Alert Coral (#FF4D6D) for peak load & stop states.
 *
 * The accent follows the trainer LED colour picked in Settings (Electric Cyan by default).
 * Reads are snapshot state, so screens recolour as soon as it changes.
 */
object CleanColors {
    val Background = Color(0xFF0F1115) // --bg-obsidian
    val Surface = Color(0xFF1A1F29)    // --surface-slate
    val Elevated = Color(0xFF232936)   // modal / raised control step above surface
    val Ink = Color(0xFFFFFFFF)        // --text-primary
    /** Dark obsidian ink rendered on top of light or bright cyan fills. */
    val OnInk = Color(0xFF0F1115)
    val Muted = Color(0xFF8E98A8)      // --text-muted
    val Line = Color(0xFF2A3140)       // --border-subtle
    val Coral = Color(0xFFFF4D6D)      // --accent-coral (peak load / eccentric overload / PR alerts)
    val Success = Color(0xFF00E5A0)
    val Danger = Coral

    val DefaultAccent = Color(0xFF00E5FF) // --accent-cyan

    private var led by mutableStateOf(DefaultAccent)

    /** The LED colour as it is, for glows and telemetry arcs. */
    val Glow: Color get() = led

    /** Primary accent (Electric Cyan #00E5FF by default, or the selected trainer LED colour). */
    val Accent: Color get() = led

    /** High-contrast foreground text/icon colour rendered on top of [Accent] fills (#0F1115 on Electric Cyan). */
    val OnAccent: Color get() = on(Accent)

    /** Returns dark obsidian ink on bright fills (e.g. Electric Cyan) and pure white on dark fills. */
    fun on(fill: Color): Color = if (fill.luminance() > 0.36f) OnInk else Color.White

    /** Subtle dark-tinted surface derived from the accent colour, for badges and soft pills. */
    val AccentSoft: Color get() = lerp(led, Surface, 0.82f)

    /** Accent for text on dark surfaces, brightened when needed so it stays legible. */
    val AccentInk: Color get() = lightenTo(led, minLuminance = 0.45f)

    /** Monospace font family for jitter-free live weights, timers, and telemetry readouts. */
    val TelemetryMono: FontFamily = FontFamily.Monospace

    fun setAccent(color: Color) {
        led = color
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
    onSecondary = CleanColors.OnAccent,
    secondaryContainer = CleanColors.AccentSoft,
    onSecondaryContainer = CleanColors.AccentInk,
    tertiary = CleanColors.Coral,
    onTertiary = Color.White,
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
    onError = Color.White
)

private val CleanTypography = Typography(
    displayLarge = TextStyle(fontSize = 96.sp, fontWeight = FontWeight.Black, lineHeight = 96.sp, letterSpacing = (-2).sp, fontFeatureSettings = "tnum"),
    displayMedium = TextStyle(fontSize = 44.sp, fontWeight = FontWeight.Bold, lineHeight = 46.sp, letterSpacing = (-0.9).sp, fontFeatureSettings = "tnum"),
    headlineLarge = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.Bold, lineHeight = 34.sp, letterSpacing = (-0.6).sp),
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 28.sp, letterSpacing = (-0.5).sp, fontFeatureSettings = "tnum"),
    titleLarge = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.SemiBold, lineHeight = 24.sp, fontFeatureSettings = "tnum"),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp, fontFeatureSettings = "tnum"),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, color = CleanColors.Muted),
    labelLarge = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
    labelMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
)

private val CleanShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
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

/** Lifter colours, tuned to pop cleanly on obsidian dark surfaces. Gently brightens dark saved profile hues. */
object LifterColors {
    private val palette = listOf(
        Color(0xFF00E5FF), // electric cyan
        Color(0xFFFF4D6D), // alert coral
        Color(0xFF38BDF8), // sky blue
        Color(0xFFA78BFA)  // soft violet
    )

    fun forLifter(colorArgb: Int, index: Int): Color {
        val c = Color(colorArgb)
        val luminance = 0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue
        return when {
            luminance in 0.20f..0.95f -> c
            luminance in 0.04f..0.20f -> lerp(c, Color.White, 0.38f)
            else -> palette[index % palette.size]
        }
    }
}

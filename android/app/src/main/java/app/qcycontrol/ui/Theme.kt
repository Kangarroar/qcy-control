package app.qcycontrol.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// Same palette as the Windows app: flat, dark, QCY orange accent, coral for low battery.
object Palette {
    val Bg = Color(0xFF111214)
    val Card = Color(0xFF1A1B1F)
    val Inset = Color(0xFF141518)
    val Track = Color(0xFF2B2C32)
    val Fg = Color(0xFFECECEF)
    val Muted = Color(0xFF8A8C93)
    val Accent = Color(0xFFFFAE00)
    val OnAccent = Color(0xFF1A1200)
    val Warn = Color(0xFFF07167)
    val Outline = Color(0xFF5C5E66)
    val AccentContainer = Color(0xFF4A3A12)
    val OnAccentContainer = Color(0xFFFFDEA6)
}

private val colors = darkColorScheme(
    primary = Palette.Accent,
    onPrimary = Palette.OnAccent,
    primaryContainer = Palette.Accent,
    onPrimaryContainer = Palette.OnAccent,
    // Tonal container: selected chips/segments and progress/slider tracks.
    secondaryContainer = Palette.AccentContainer,
    onSecondaryContainer = Palette.OnAccentContainer,
    background = Palette.Bg,
    onBackground = Palette.Fg,
    surface = Palette.Bg,
    onSurface = Palette.Fg,
    onSurfaceVariant = Palette.Muted,
    surfaceVariant = Palette.Track,
    surfaceContainerLowest = Palette.Inset,
    surfaceContainerLow = Palette.Card,
    surfaceContainer = Palette.Card,
    surfaceContainerHigh = Palette.Card,
    surfaceContainerHighest = Palette.Track,
    outline = Palette.Outline,
    outlineVariant = Palette.Track,
    error = Palette.Warn,
)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun QcyTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = colors, shapes = shapes, content = content)

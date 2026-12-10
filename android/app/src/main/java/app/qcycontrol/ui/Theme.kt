package app.qcycontrol.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// Same palette as the Windows app: flat, dark, one soft mint accent.
object Palette {
    val Bg = Color(0xFF111214)
    val Card = Color(0xFF1A1B1F)
    val Inset = Color(0xFF141518)
    val Track = Color(0xFF2B2C32)
    val Fg = Color(0xFFECECEF)
    val Muted = Color(0xFF8A8C93)
    val Accent = Color(0xFF86D4BD)
    val OnAccent = Color(0xFF0E1513)
    val Warn = Color(0xFFE8A66B)
}

private val colors = darkColorScheme(
    primary = Palette.Accent,
    onPrimary = Palette.OnAccent,
    primaryContainer = Palette.Accent,
    onPrimaryContainer = Palette.OnAccent,
    secondaryContainer = Palette.Accent,
    onSecondaryContainer = Palette.OnAccent,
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
    outline = Palette.Track,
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

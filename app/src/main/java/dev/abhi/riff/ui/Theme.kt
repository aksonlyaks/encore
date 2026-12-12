package dev.abhi.riff.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val RiffGreen = Color(0xFF2EE68A)
val RiffBackground = Color(0xFF121212)
val RiffSurface = Color(0xFF1E1E1E)
val RiffMuted = Color(0xFFB3B3B3)

private val colors = darkColorScheme(
    primary = RiffGreen,
    onPrimary = Color.Black,
    background = RiffBackground,
    onBackground = Color.White,
    surface = RiffBackground,
    onSurface = Color.White,
    surfaceVariant = RiffSurface,
    onSurfaceVariant = RiffMuted,
    surfaceContainer = Color(0xFF181818),
)

@Composable
fun RiffTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, content = content)
}

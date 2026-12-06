package io.github.qdimap0.pocketdeck.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val SpotifyGreen = Color(0xFF1ED760)
val Background = Color(0xFF0B0B0F)
val Surface = Color(0xFF17171D)

@Composable
fun PocketDeckTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = SpotifyGreen,
            onPrimary = Color.Black,
            secondary = SpotifyGreen,
            background = Background,
            onBackground = Color.White,
            surface = Surface,
            onSurface = Color.White,
            surfaceVariant = Color(0xFF24242C),
            onSurfaceVariant = Color(0xFFB3B3BD),
        ),
        content = content,
    )
}

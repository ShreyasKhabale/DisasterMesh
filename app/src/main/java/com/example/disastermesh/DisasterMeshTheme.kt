package com.example.disastermesh

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkBackground = Color(0xFF171C24)
private val DarkSurface = Color(0xFF202834)
private val LightBackground = Color(0xFFE8EDF4)
private val LightSurface = Color(0xFFE8EDF4)

@Composable
fun DisasterMeshTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val scheme = if (darkTheme) {
        darkColorScheme(
            primary = Color(0xFF22D3EE),
            secondary = Color(0xFF34D399),
            background = DarkBackground,
            surface = DarkSurface,
            error = Color(0xFFFF5252),
            onPrimary = Color(0xFF07111D),
            onBackground = Color(0xFFEAF2FA),
            onSurface = Color(0xFFEAF2FA),
            onSurfaceVariant = Color(0xFF9BAABD),
            outline = Color(0xFF465365)
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF087F9C),
            secondary = Color(0xFF07845E),
            background = LightBackground,
            surface = LightSurface,
            error = Color(0xFFD92D3A),
            onPrimary = Color.White,
            onBackground = Color(0xFF1E2938),
            onSurface = Color(0xFF1E2938),
            onSurfaceVariant = Color(0xFF657386),
            outline = Color(0xFFB8C3D1)
        )
    }

    MaterialTheme(
        colorScheme = scheme,
        content = content
    )
}

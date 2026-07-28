package dev.randylahey.seizureguard.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Dark = darkColorScheme(
    primary = Color(0xFF7FD1AE),
    onPrimary = Color(0xFF00382A),
    secondary = Color(0xFFB0CCC0),
    error = Color(0xFFFFB4AB),
    background = Color(0xFF101413),
    surface = Color(0xFF181D1B),
)

private val Light = lightColorScheme(
    primary = Color(0xFF00695C),
    onPrimary = Color.White,
    secondary = Color(0xFF4C6359),
    error = Color(0xFFBA1A1A),
    background = Color(0xFFF7FBF8),
    surface = Color(0xFFFFFFFF),
)

@Composable
fun SeizureGuardTheme(content: @Composable () -> Unit) =
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        content = content,
    )

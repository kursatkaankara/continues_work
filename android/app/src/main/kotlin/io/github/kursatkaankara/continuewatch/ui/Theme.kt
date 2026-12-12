package io.github.kursatkaankara.continuewatch.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Accent = Color(0xFFE53935)
val Online = Color(0xFF2EB872)
val Connecting = Color(0xFFF2A93B)

private val Light = lightColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDAD6),
    onPrimaryContainer = Color(0xFF410002),
    secondary = Color(0xFF5B5F6B),
    background = Color(0xFFF7F7F8),
    surface = Color(0xFFF7F7F8),
    surfaceVariant = Color(0xFFECECEF),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFFF6B66),
    onPrimary = Color(0xFF2B0000),
    primaryContainer = Color(0xFF5C1412),
    onPrimaryContainer = Color(0xFFFFDAD6),
    secondary = Color(0xFFB9BCC7),
    background = Color(0xFF0F0F12),
    surface = Color(0xFF0F0F12),
    surfaceVariant = Color(0xFF1E1E23),
)

@Composable
fun ContinueWatchTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}

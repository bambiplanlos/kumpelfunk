package de.kumpelfunk.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Kupfer und Schieferschwarz, nach dem Kupferschiefer des Mansfelder Landes.
private val Light = lightColorScheme(
    primary = Color(0xFF8A4B1F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFF6DDCB),
    onPrimaryContainer = Color(0xFF3A1B05),
    secondary = Color(0xFF4C565D),
    onSecondary = Color.White,
    background = Color(0xFFFBF7F3),
    onBackground = Color(0xFF1D1B19),
    surface = Color(0xFFFBF7F3),
    onSurface = Color(0xFF1D1B19),
    surfaceVariant = Color(0xFFE6E3DF),
    onSurfaceVariant = Color(0xFF4A4642),
    error = Color(0xFFB3261E),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFE0A070),
    onPrimary = Color(0xFF3F2008),
    primaryContainer = Color(0xFF573217),
    onPrimaryContainer = Color(0xFFFBE3D3),
    secondary = Color(0xFFB7C2CA),
    onSecondary = Color(0xFF222B31),
    background = Color(0xFF15181B),
    onBackground = Color(0xFFE6E2DE),
    surface = Color(0xFF15181B),
    onSurface = Color(0xFFE6E2DE),
    surfaceVariant = Color(0xFF2A2F34),
    onSurfaceVariant = Color(0xFFC6C3BF),
    error = Color(0xFFF2B8B5),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
)

@Composable
fun KumpelfunkTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)

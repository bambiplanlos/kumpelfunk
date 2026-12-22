package de.kumpelfunk.app.ui

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.data.Accent
import de.kumpelfunk.app.data.Settings
import de.kumpelfunk.app.data.ThemeMode

/** Kräftiger Ton, heller Behälter und Schrift darauf, je für hell und dunkel. */
private class Tones(
    val light: Color, val lightContainer: Color, val onLightContainer: Color,
    val dark: Color, val onDark: Color, val darkContainer: Color, val onDarkContainer: Color,
)

private fun tones(accent: Accent) = when (accent) {
    // Nach dem Kupferschiefer des Mansfelder Landes.
    Accent.COPPER -> Tones(
        Color(0xFF8A4B1F), Color(0xFFF6D9C4), Color(0xFF34180A),
        Color(0xFFE0A070), Color(0xFF2B1303), Color(0xFF6B3A18), Color(0xFFFFEADB),
    )
    Accent.BLUE -> Tones(
        Color(0xFF1F5F80), Color(0xFFCDE5F3), Color(0xFF06202E),
        Color(0xFF8CC7E6), Color(0xFF06202E), Color(0xFF1D4F69), Color(0xFFDDF1FB),
    )
    Accent.GREEN -> Tones(
        Color(0xFF3B6529), Color(0xFFD6E9CB), Color(0xFF10240A),
        Color(0xFFA3CF8D), Color(0xFF10240A), Color(0xFF345826), Color(0xFFE5F5DC),
    )
    Accent.PURPLE -> Tones(
        Color(0xFF6D3F82), Color(0xFFEBD9F3), Color(0xFF260B32),
        Color(0xFFD3A8E6), Color(0xFF260B32), Color(0xFF5B346D), Color(0xFFF7E6FD),
    )
    Accent.SLATE -> Tones(
        Color(0xFF47545D), Color(0xFFD9E1E6), Color(0xFF131B20),
        Color(0xFFB5C3CC), Color(0xFF131B20), Color(0xFF424F58), Color(0xFFE8F0F4),
    )
}

/** Der kräftige Ton zum Anzeigen in der Farbauswahl. */
fun swatch(accent: Accent): Color = tones(accent).light

fun colorScheme(accent: Accent, dark: Boolean): ColorScheme = tones(accent).run {
    if (dark) darkColorScheme(
        primary = this.dark, onPrimary = onDark,
        primaryContainer = darkContainer, onPrimaryContainer = onDarkContainer,
        secondary = Color(0xFFB7C2CA), onSecondary = Color(0xFF222B31),
        secondaryContainer = darkContainer, onSecondaryContainer = onDarkContainer,
        background = Color(0xFF15181B), onBackground = Color(0xFFECE7E2),
        surface = Color(0xFF15181B), onSurface = Color(0xFFECE7E2),
        surfaceVariant = Color(0xFF262C31), onSurfaceVariant = Color(0xFFC0BBB5),
        surfaceContainerLowest = Color(0xFF0E1012), surfaceContainerLow = Color(0xFF1B1F23),
        surfaceContainer = Color(0xFF1B1F23), surfaceContainerHigh = Color(0xFF20252A),
        surfaceContainerHighest = Color(0xFF262C31),
        outline = Color(0xFF8E8983), outlineVariant = Color(0xFF353C42),
        error = Color(0xFFF2B8B5), onError = Color(0xFF601410),
        errorContainer = Color(0xFF8C1D18), onErrorContainer = Color(0xFFF9DEDC),
    ) else lightColorScheme(
        primary = light, onPrimary = Color.White,
        primaryContainer = lightContainer, onPrimaryContainer = onLightContainer,
        secondary = Color(0xFF4C565D), onSecondary = Color.White,
        secondaryContainer = lightContainer, onSecondaryContainer = onLightContainer,
        background = Color(0xFFFDFBF9), onBackground = Color(0xFF1D1B19),
        surface = Color(0xFFFDFBF9), onSurface = Color(0xFF1D1B19),
        surfaceVariant = Color(0xFFEDE8E3), onSurfaceVariant = Color(0xFF57524D),
        surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF7F3EF),
        surfaceContainer = Color(0xFFF7F3EF), surfaceContainerHigh = Color(0xFFF2EDE8),
        surfaceContainerHighest = Color(0xFFEDE8E3),
        outline = Color(0xFF7D7771), outlineVariant = Color(0xFFDFD8D1),
        error = Color(0xFFB3261E), onError = Color.White,
        errorContainer = Color(0xFFF9DEDC), onErrorContainer = Color(0xFF410E0B),
    )
}

val AVATAR_COLORS = listOf(
    Color(0xFFA3532A), Color(0xFF3A666E), Color(0xFF5A6832), Color(0xFF7A4A72),
    Color(0xFF80621A), Color(0xFF3F5F92), Color(0xFF9A4553), Color(0xFF4A6B52),
)

/** Immer dieselbe Farbe für denselben Namen, auf jedem Handy. */
fun avatarColor(name: String): Color = AVATAR_COLORS[Math.floorMod(name.hashCode(), AVATAR_COLORS.size)]

/** Wie der Kreis mit dem Buchstaben, im Dunkeln aufgehellt, damit der Name lesbar bleibt. */
fun senderColor(name: String, dark: Boolean): Color = avatarColor(name).let { if (dark) lerp(it, Color.White, .55f) else it }

@Composable
fun KumpelfunkTheme(settings: Settings? = null, content: @Composable () -> Unit) {
    val mode = settings?.themeMode?.collectAsStateWithLifecycle()?.value ?: ThemeMode.AUTO
    val accent = settings?.accent?.collectAsStateWithLifecycle()?.value ?: Accent.COPPER
    val dark = when (mode) {
        ThemeMode.AUTO -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    // Uhrzeit und Akku müssen auch lesbar sein, wenn die App anders eingestellt ist als Android.
    val activity = LocalActivity.current as? ComponentActivity
    LaunchedEffect(activity, dark) {
        val transparent = android.graphics.Color.TRANSPARENT
        activity?.enableEdgeToEdge(
            SystemBarStyle.auto(transparent, transparent) { dark }, SystemBarStyle.auto(transparent, transparent) { dark },
        )
    }
    val colors = remember(accent, dark) { colorScheme(accent, dark) }
    MaterialTheme(colorScheme = colors, content = content)
}

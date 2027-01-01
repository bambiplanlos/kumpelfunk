package de.kumpelfunk.app.ui

import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.data.Accent
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.data.Settings
import de.kumpelfunk.app.data.ThemeMode
import de.kumpelfunk.app.data.glows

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

/** Die leuchtenden Stile bringen ihre Farbe selbst mit. */
private val AURORA_TONES = glowTones(Color(0xFF8BE6FF), Color(0xFF04202B), Color(0xFF1B3FB0))
private val NEON_TONES = glowTones(Color(0xFFDDB8FF), Color(0xFF250A45), Color(0xFF5A23C8))

private fun glowTones(strong: Color, onStrong: Color, container: Color) =
    Tones(strong, container, Color.White, strong, onStrong, container, Color.White)

private fun tones(accent: Accent, style: AppStyle) = when (style) {
    AppStyle.AURORA -> AURORA_TONES
    AppStyle.NEON -> NEON_TONES
    else -> tones(accent)
}

/** Der kräftige Ton zum Anzeigen in der Farbauswahl. */
fun swatch(accent: Accent): Color = tones(accent).light

/** Alle Flächen und Schriften eines Stils, hell oder dunkel. [chat] ist der schlichte Grund hinter den Nachrichten. */
private class Base(
    val surface: Long, val on: Long, val onVariant: Long, val lowest: Long, val low: Long, val container: Long, val high: Long,
    val highest: Long, val chat: Long, val outline: Long, val outlineVariant: Long,
)

private fun base(style: AppStyle, dark: Boolean) = when (style) {
    AppStyle.TIDY ->
        if (dark) Base(0xFF14181B, 0xFFECEFF1, 0xFFAAB3B9, 0xFF0D1012, 0xFF1A1F23, 0xFF20272C, 0xFF20272C, 0xFF262E34, 0xFF0D1012, 0xFF8A949A, 0xFF343D43)
        else Base(0xFFFFFFFF, 0xFF1A1D1F, 0xFF535B60, 0xFFFFFFFF, 0xFFF7F8F9, 0xFFF0F2F3, 0xFFF0F2F3, 0xFFEAEDEF, 0xFFE9EDEF, 0xFF747C81, 0xFFD9DEE1)
    AppStyle.SEAM ->
        if (dark) Base(0xFF12171A, 0xFFECEFF1, 0xFFA9B4BB, 0xFF0C1012, 0xFF171E22, 0xFF1B2328, 0xFF1B2328, 0xFF243037, 0xFF0C1012, 0xFF89949B, 0xFF333F47)
        else Base(0xFFF4F6F7, 0xFF192025, 0xFF4F5B62, 0xFFFFFFFF, 0xFFFAFBFB, 0xFFFFFFFF, 0xFFFFFFFF, 0xFFE3E9EC, 0xFFDFE5E8, 0xFF707B82, 0xFFD3DBDF)
    AppStyle.COLORFUL ->
        if (dark) Base(0xFF131417, 0xFFF0F0F3, 0xFFB9BBC5, 0xFF0E0F11, 0xFF1A1B20, 0xFF202228, 0xFF202228, 0xFF292B32, 0xFF0E0F11, 0xFF8F919B, 0xFF383A42)
        else Base(0xFFFFFFFF, 0xFF1B1B20, 0xFF4B4D56, 0xFFFFFFFF, 0xFFF8F8FA, 0xFFF1F1F5, 0xFFF1F1F5, 0xFFEAEAF0, 0xFFECECF1, 0xFF767882, 0xFFDCDCE3)
    AppStyle.AURORA ->
        Base(0xFF060A1C, 0xFFFFFFFF, 0xFFDCE4F7, 0xFF03050F, 0xFF0A1028, 0xFF0F1736, 0xFF141E44, 0xFF1B2752, 0xFF050816, 0xFF8E9CC4, 0xFF33406B)
    AppStyle.NEON ->
        Base(0xFF0A0A2B, 0xFFFFFFFF, 0xFFE0DEFA, 0xFF05051A, 0xFF0F1038, 0xFF14154A, 0xFF1A1C5C, 0xFF23256E, 0xFF070720, 0xFF9A98DC, 0xFF454799)
}

fun colorScheme(accent: Accent, night: Boolean, style: AppStyle): ColorScheme = tones(accent, style).run {
    val dark = night || style.glows
    val base = base(style, dark)
    val scheme = if (dark) darkColorScheme(
        primary = this.dark, onPrimary = onDark, inversePrimary = light,
        primaryContainer = darkContainer, onPrimaryContainer = onDarkContainer,
        secondary = Color(0xFFB7C2CA), onSecondary = Color(0xFF222B31),
        secondaryContainer = darkContainer, onSecondaryContainer = onDarkContainer,
        error = if (style.glows) Color(0xFFFFCDC9) else Color(0xFFF2B8B5), onError = Color(0xFF601410),
        errorContainer = Color(0xFF8C1D18), onErrorContainer = Color(0xFFF9DEDC),
    ) else lightColorScheme(
        primary = light, onPrimary = Color.White, inversePrimary = this.dark,
        primaryContainer = lightContainer, onPrimaryContainer = onLightContainer,
        secondary = Color(0xFF4C565D), onSecondary = Color.White,
        secondaryContainer = lightContainer, onSecondaryContainer = onLightContainer,
        error = Color(0xFFB3261E), onError = Color.White,
        errorContainer = Color(0xFFF9DEDC), onErrorContainer = Color(0xFF410E0B),
    )
    scheme.copy(
        background = Color(base.surface), onBackground = Color(base.on), surface = Color(base.surface), onSurface = Color(base.on),
        surfaceVariant = Color(base.highest), onSurfaceVariant = Color(base.onVariant), surfaceDim = Color(base.chat),
        surfaceContainerLowest = Color(base.lowest), surfaceContainerLow = Color(base.low), surfaceContainer = Color(base.container),
        surfaceContainerHigh = Color(base.high), surfaceContainerHighest = Color(base.highest),
        outline = Color(base.outline), outlineVariant = Color(base.outlineVariant),
    )
}

val AVATAR_COLORS = listOf(
    Color(0xFFA3532A), Color(0xFF3A666E), Color(0xFF5A6832), Color(0xFF7A4A72),
    Color(0xFF80621A), Color(0xFF3F5F92), Color(0xFF9A4553), Color(0xFF4A6B52),
)

/** Immer dieselbe Farbe für denselben Namen, auf jedem Handy. */
fun avatarColor(name: String): Color = AVATAR_COLORS[Math.floorMod(name.hashCode(), AVATAR_COLORS.size)]

/** Wie der Kreis mit dem Buchstaben, im Dunkeln aufgehellt, damit der Name lesbar bleibt. */
fun senderColor(contact: Color, dark: Boolean): Color = if (dark) lerp(contact, Color.White, .55f) else contact

@Composable
fun KumpelfunkTheme(settings: Settings? = null, content: @Composable () -> Unit) {
    val mode = settings?.themeMode?.collectAsStateWithLifecycle()?.value ?: ThemeMode.AUTO
    val accent = settings?.accent?.collectAsStateWithLifecycle()?.value ?: Accent.COPPER
    val style = settings?.style?.collectAsStateWithLifecycle()?.value ?: AppStyle.SEAM
    val dark = style.glows || when (mode) {
        ThemeMode.AUTO -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    // Uhrzeit und Akku müssen auch lesbar sein, wenn die App anders eingestellt ist als Android.
    val activity = LocalActivity.current as? ComponentActivity
    val darkHeader = remember { mutableStateOf<Boolean?>(null) }
    val darkTop = darkHeader.value ?: dark
    LaunchedEffect(activity, dark, darkTop) {
        val transparent = android.graphics.Color.TRANSPARENT
        activity?.enableEdgeToEdge(
            SystemBarStyle.auto(transparent, transparent) { darkTop }, SystemBarStyle.auto(transparent, transparent) { dark },
        )
    }
    val colors = remember(accent, dark, style) { colorScheme(accent, dark, style) }
    CompositionLocalProvider(LocalStyle provides style, LocalDarkHeader provides darkHeader) { MaterialTheme(colorScheme = colors, content = content) }
}

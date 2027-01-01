package de.kumpelfunk.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBarColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.ChatBackground
import de.kumpelfunk.app.data.Wallpaper
import de.kumpelfunk.app.data.Wallpapers
import de.kumpelfunk.app.data.glows

/** Ob hinter der Seite ein App-Hintergrund liegt. */
internal val LocalBackdrop = staticCompositionLocalOf { false }

/** Wie stark die Farbe der Oberfläche den Hintergrund überdeckt, damit Namen und Texte lesbar bleiben. */
fun veil(wallpaper: Wallpaper): Float = when (wallpaper.background) {
    ChatBackground.PHOTO -> wallpaper.dim / 100f
    ChatBackground.TINT, ChatBackground.DOTS, ChatBackground.LINES -> .25f
    else -> .45f
}

/** Graue Schrift wäre auf einem Bild zu blass. */
fun onBackdrop(colors: ColorScheme): ColorScheme = colors.copy(onSurfaceVariant = lerp(colors.onSurfaceVariant, colors.onSurface, .7f))

/** Im Dunkeln wird das Bild dunkler, im Hellen heller. */
@Composable
fun AppBackdrop(wallpaper: Wallpaper, photo: Bitmap?, modifier: Modifier) = Box(modifier) {
    ChatBackdrop(wallpaper.copy(dim = 0), photo, Modifier.matchParentSize())
    Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.surface.copy(alpha = veil(wallpaper))))
}

/**
 * Legt den App-Hintergrund hinter die Hauptseiten. Er bleibt stehen, wenn man zwischen ihnen wechselt.
 * Mit [glow] liegt dort der Verlauf des Stils, und der eigene Hintergrund ruht.
 */
@Composable
fun WithBackdrop(container: AppContainer, visible: Boolean, glow: Boolean = false, content: @Composable () -> Unit) {
    val wallpapers by container.wallpapers.chosen.collectAsStateWithLifecycle()
    val wallpaper = wallpapers[Wallpapers.APP].takeIf { visible && !LocalStyle.current.glows }
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize(), propagateMinConstraints = true) {
        if (wallpaper != null) AppBackdrop(wallpaper, wallpaperPhoto(container, wallpaper), Modifier.matchParentSize().testTag("backdrop"))
        if (glow) GlowBackdrop(Modifier.matchParentSize())
        MaterialTheme(if (wallpaper == null) colors else onBackdrop(colors)) {
            CompositionLocalProvider(LocalBackdrop provides (wallpaper != null || glow), content)
        }
    }
}

/** Lässt den App-Hintergrund durchscheinen, wenn es einen gibt. */
@Composable
fun MainScaffold(
    topBar: @Composable () -> Unit, bottomBar: @Composable () -> Unit,
    floatingActionButton: @Composable () -> Unit = {}, content: @Composable (PaddingValues) -> Unit,
) = Scaffold(
    topBar = { StyledHeader(tall = true, content = topBar) }, bottomBar = bottomBar, floatingActionButton = floatingActionButton,
    containerColor = if (LocalBackdrop.current) Color.Transparent else MaterialTheme.colorScheme.background,
    contentColor = MaterialTheme.colorScheme.onBackground, content = content,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun mainTopBarColors(): TopAppBarColors = headerBarColors()

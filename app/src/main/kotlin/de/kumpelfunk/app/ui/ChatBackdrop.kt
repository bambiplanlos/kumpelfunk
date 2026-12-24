package de.kumpelfunk.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.ChatBackground
import de.kumpelfunk.app.data.Wallpaper
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun ColorScheme.isLight() = surface.luminance() > .5f

fun backdropColor(colors: ColorScheme, background: ChatBackground): Color {
    val base = colors.surfaceDim
    return if (background == ChatBackground.TINT) colors.primaryContainer.copy(alpha = .4f).compositeOver(base) else base
}

/** Hebt sich hell wie dunkel vom Hintergrund ab. */
fun incomingBubble(colors: ColorScheme, contact: Color? = null): Color =
    if (contact != null) contactTint(contact, !colors.isLight())
    else if (colors.isLight()) colors.surfaceContainerLowest else colors.surfaceContainerHigh

/** Das gespeicherte Foto, sobald es geladen ist. */
@Composable
fun wallpaperPhoto(container: AppContainer, wallpaper: Wallpaper): Bitmap? {
    val name = wallpaper.photo.takeIf { wallpaper.background == ChatBackground.PHOTO }
    val photo by produceState(name?.let(container.wallpapers::cached), name) {
        value = name?.let { withContext(Dispatchers.IO) { container.wallpapers.load(it) } }
    }
    return photo
}

/**
 * Eigene Ebene hinter dem Verlauf, damit beim Blättern nichts neu gezeichnet wird.
 * [steady]: behält die größte bisherige Höhe, damit das Bild stehen bleibt, wenn die Tastatur aufgeht.
 */
@Composable
fun ChatBackdrop(wallpaper: Wallpaper, photo: Bitmap?, modifier: Modifier, steady: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val area = backdropColor(colors, wallpaper.background)
    val ink = colors.primary
    val dark = !colors.isLight()
    // Je Breite, denn nach dem Drehen gilt eine andere Höhe.
    val tallest = remember { mutableMapOf<Float, Float>() }
    Spacer(
        modifier.graphicsLayer { clip = true }.drawWithCache {
            val full = if (steady) Size(size.width, max(size.height, tallest[size.width] ?: 0f)) else size
            tallest[full.width] = full.height
            val image = photo?.asImageBitmap()
            val shapes = motif(wallpaper.background, full.width, full.height, dark, ink.toArgb().toLong() and 0xFFFFFFFF)
            val paths = shapes.filterIsInstance<Shape.Polygon>().associateWith(::path)
            onDrawBehind {
                drawRect(area)
                when (wallpaper.background) {
                    ChatBackground.DOTS -> dots(ink.copy(alpha = .13f))
                    ChatBackground.LINES -> lines(ink.copy(alpha = .13f))
                    ChatBackground.PHOTO -> if (image != null) {
                        cover(image, full)
                        drawRect(Color.Black.copy(alpha = wallpaper.dim / 100f))
                    }
                    else -> for (shape in shapes) draw(shape, paths)
                }
            }
        },
    )
}

private fun path(shape: Shape.Polygon) = Path().apply {
    moveTo(shape.points[0], shape.points[1])
    for (i in 2 until shape.points.size step 2) lineTo(shape.points[i], shape.points[i + 1])
    close()
}

private fun DrawScope.draw(shape: Shape, paths: Map<Shape.Polygon, Path>) = when (shape) {
    is Shape.Gradient -> drawRect(
        Brush.verticalGradient(listOf(Color(shape.from), Color(shape.to)), shape.top, shape.bottom),
        Offset(0f, shape.top), Size(size.width, shape.bottom - shape.top),
    )
    is Shape.Polygon -> drawPath(paths.getValue(shape), Color(shape.color))
    is Shape.Disc -> drawCircle(Color(shape.color), shape.radius, Offset(shape.x, shape.y))
    is Shape.Ring -> drawCircle(Color(shape.color), shape.radius, Offset(shape.x, shape.y), style = Stroke(shape.width))
    is Shape.Line -> drawLine(Color(shape.color), Offset(shape.x1, shape.y1), Offset(shape.x2, shape.y2), shape.width, StrokeCap.Round)
}

/** Füllt [area] ganz aus, was übersteht, wird mittig abgeschnitten. */
private fun DrawScope.cover(image: ImageBitmap, area: Size) {
    val scale = max(area.width / image.width, area.height / image.height)
    val width = image.width * scale
    val height = image.height * scale
    drawImage(
        image, dstOffset = IntOffset(((area.width - width) / 2).roundToInt(), ((area.height - height) / 2).roundToInt()),
        dstSize = IntSize(width.roundToInt(), height.roundToInt()), filterQuality = FilterQuality.Medium,
    )
}

private fun DrawScope.dots(ink: Color) {
    val step = 24.dp.toPx()
    var row = 0
    while (row * step < size.height) {
        var x = if (row % 2 == 0) step / 2 else step
        while (x < size.width) {
            drawCircle(ink, 2.dp.toPx(), Offset(x, row * step + step / 2))
            x += step
        }
        row++
    }
}

private fun DrawScope.lines(ink: Color) {
    val step = 24.dp.toPx()
    var x = -size.height
    while (x < size.width) {
        drawLine(ink, Offset(x, size.height), Offset(x + size.height, 0f), 1.dp.toPx())
        x += step
    }
}

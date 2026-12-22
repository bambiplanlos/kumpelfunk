package de.kumpelfunk.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import de.kumpelfunk.app.data.ChatBackground

internal fun ColorScheme.isLight() = surface.luminance() > .5f

fun backdropColor(colors: ColorScheme, background: ChatBackground): Color {
    val base = if (colors.isLight()) colors.surfaceContainerHigh else colors.surfaceContainerLowest
    return if (background == ChatBackground.TINT) colors.primaryContainer.copy(alpha = .4f).compositeOver(base) else base
}

/** Hebt sich hell wie dunkel vom Hintergrund ab. */
fun incomingBubble(colors: ColorScheme): Color =
    if (colors.isLight()) colors.surfaceContainerLowest else colors.surfaceContainerHigh

@Composable
fun Modifier.chatBackdrop(background: ChatBackground): Modifier {
    val colors = MaterialTheme.colorScheme
    val area = backdropColor(colors, background)
    val ink = colors.primary.copy(alpha = .13f)
    return drawBehind {
        drawRect(area)
        val step = 24.dp.toPx()
        when (background) {
            ChatBackground.DOTS -> {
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
            ChatBackground.LINES -> {
                var x = -size.height
                while (x < size.width) {
                    drawLine(ink, Offset(x, size.height), Offset(x + size.height, 0f), 1.dp.toPx())
                    x += step
                }
            }
            ChatBackground.PLAIN, ChatBackground.TINT -> Unit
        }
    }
}

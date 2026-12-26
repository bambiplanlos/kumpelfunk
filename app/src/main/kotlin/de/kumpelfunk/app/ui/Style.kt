package de.kumpelfunk.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import de.kumpelfunk.app.data.AppStyle

/** Der gewählte Stil. Er bleibt auf diesem Handy und steht in keiner Nachricht. */
val LocalStyle = staticCompositionLocalOf { AppStyle.SEAM }

/** Was sich je Stil über das Farbschema hinaus unterscheidet. */
class StyleColors(
    val header: Color, val onHeader: Color,
    /** Die Schieferschichten unter dem Kopf. */
    val layer: Color, val layerDeep: Color, val vein: Color,
    val outgoing: Color, val onOutgoing: Color, val errorOnOutgoing: Color,
)

private val SLATE_BUBBLE = Color(0xFF34424B)
private val ERROR_ON_STRONG = Color(0xFFF9DEDC)

fun styleColors(style: AppStyle, colors: ColorScheme, dark: Boolean): StyleColors {
    val seam = style == AppStyle.SEAM
    val header = when {
        !seam -> colors.surface
        dark -> Color(0xFF1A2329)
        else -> Color(0xFF26323A)
    }
    return StyleColors(
        header = header,
        onHeader = if (seam) Color.White else colors.onSurface,
        layer = if (!seam) header else if (dark) Color(0xFF243039) else Color(0xFF33424C),
        layerDeep = if (!seam) header else if (dark) Color(0xFF2F3E48) else Color(0xFF425460),
        // Der helle Ton der gewählten Farbe, sonst wäre die Ader auf dem Schiefer nicht zu sehen.
        vein = if (dark) colors.primary else colors.inversePrimary,
        outgoing = if (dark) colors.primaryContainer else if (seam) SLATE_BUBBLE else colors.primary,
        onOutgoing = if (dark) colors.onPrimaryContainer else Color.White,
        errorOnOutgoing = if (dark) colors.error else ERROR_ON_STRONG,
    )
}

/** Kachel in der Chatliste und fremde Sprechblase bei „Jeder seine Farbe“. */
fun contactTint(contact: Color, dark: Boolean): Color =
    if (dark) lerp(Color(0xFF17181C), contact, .36f) else lerp(Color.White, contact, .16f)

/** Der Name des Absenders in seiner Sprechblase. [tinted]: Sie hat seine Farbe. */
fun senderInBubble(contact: Color, tinted: Boolean, dark: Boolean): Color = if (tinted) senderOnTint(contact, dark) else senderColor(contact, dark)

/** Knopf in einer Sprechblase, in deren Schriftfarbe getönt. Deckend, damit der Hintergrund seine Schrift nicht stört. */
fun buttonInBubble(ink: Color, bubble: Color): Color = ink.copy(alpha = .15f).compositeOver(bubble)

/** Kontrast nach WCAG: 1 ist unsichtbar, ab 4,5 ist kleine Schrift gut lesbar. */
fun contrast(a: Color, b: Color): Float {
    val x = a.luminance() + .05f
    val y = b.luminance() + .05f
    return maxOf(x, y) / minOf(x, y)
}

/** Der Name des Absenders auf seiner eigenen Farbe. */
fun senderOnTint(contact: Color, dark: Boolean): Color = lerp(contact, if (dark) Color.White else Color.Black, if (dark) .7f else .3f)

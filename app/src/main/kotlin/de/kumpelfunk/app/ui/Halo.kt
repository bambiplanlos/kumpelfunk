package de.kumpelfunk.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.kumpelfunk.core.store.MessageState
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.pow

/** Wie durchsichtig die Sprechblasen sind ([percent]) und wie oft der Schein um die Schrift gezeichnet wird ([halo], 0 ist ohne). */
data class Clear(val percent: Int, val halo: Int)

/** So viel deckt der Schein je Durchgang gleich neben kleiner Schrift ab. Am PC nachgemessen: im Mittel 0,25 bis 0,31, an ungünstigen Stellen weniger. */
private const val PER_STEP = .25f

private val BLUR = 2.dp

/** Wie viel [steps] Durchgänge zusammen abdecken. Hinter Symbolen, die keinen Schatten haben können, liegt eine Fläche mit genau so viel. */
fun haloCover(steps: Int): Float = 1 - (1 - PER_STEP).pow(steps)

/** Genug, damit es neben der Schrift so lesbar ist wie bei [plain] Prozent ohne Schein, dazu ein Durchgang als Reserve. */
fun haloSteps(clear: Int, plain: Int): Int =
    if (clear <= plain) 0 else ceil(ln(plain.coerceAtLeast(1) / clear.toFloat()) / ln(1 - PER_STEP)).toInt() + 1

/** [solid] ist die deckende Farbe, auch für den Schein, [area] die gezeichnete Fläche. */
data class BubbleLook(val solid: Color, val area: Color, val halo: Int)

/** Wie eine Sprechblase aussieht, im Chat und in der Vorschau. */
fun bubbleLook(
    own: StyleColors, colors: ColorScheme, outgoing: Boolean, clear: Clear, contact: Color? = null,
    state: MessageState = MessageState.SENT, glowing: Boolean = false, contentFailed: Boolean = false,
): BubbleLook {
    val solid = bubbleArea(own, colors, outgoing, clear = 0, contact)
    return BubbleLook(
        solid,
        if (staysSolid(state, glowing, contentFailed)) solid else bubbleArea(own, colors, outgoing, clear.percent, contact),
        // Beim Aufleuchten bleibt der Schein. Auf der deckenden Fläche sieht man ihn nicht, und die Schrift springt nicht.
        if (staysSolid(state, glowing = false, contentFailed)) 0 else clear.halo,
    )
}

private data class Halo(val color: Color, val steps: Int)

private val LocalHalo = compositionLocalOf { Halo(Color.Transparent, 0) }

/**
 * Der Inhalt einer Sprechblase. Jede Schrift darin bekommt über das Thema einen Schatten in [color], egal welchen Stil sie nimmt.
 * Kräftig wird er erst mit [halo] am Text, Symbole brauchen [haloBacking]. Ohne [steps] ist alles wie außerhalb.
 */
@Composable
fun Haloed(color: Color, steps: Int, content: @Composable () -> Unit) {
    val base = MaterialTheme.typography
    val blur = with(LocalDensity.current) { BLUR.toPx() }
    val shadow = if (steps > 0) Shadow(color, blurRadius = blur) else null
    val typography = remember(base, shadow) {
        base.copy(
            bodyLarge = base.bodyLarge.copy(shadow = shadow), bodyMedium = base.bodyMedium.copy(shadow = shadow),
            bodySmall = base.bodySmall.copy(shadow = shadow), labelLarge = base.labelLarge.copy(shadow = shadow),
            labelMedium = base.labelMedium.copy(shadow = shadow), labelSmall = base.labelSmall.copy(shadow = shadow),
        )
    }
    // Direkt gesetzt, denn beim Zusammenführen von Stilen bliebe ein Schatten von weiter außen stehen.
    val text = LocalTextStyle.current.copy(shadow = shadow)
    MaterialTheme(typography = typography) {
        CompositionLocalProvider(LocalHalo provides Halo(color, steps), LocalTextStyle provides text, content = content)
    }
}

/** Zeichnet Schrift samt Schatten mehrmals übereinander, denn einmal deckt neben dünnen Strichen zu wenig. */
@Composable
fun Modifier.halo(): Modifier {
    val steps = LocalHalo.current.steps
    return if (steps == 0) this else drawWithContent { repeat(steps) { drawContent() } }
}

/** Runde Unterlage für Symbole und Regler, die um [grow] übersteht. */
@Composable
fun Modifier.haloBacking(grow: Dp): Modifier {
    val halo = LocalHalo.current
    if (halo.steps == 0) return this
    val color = halo.color.copy(alpha = haloCover(halo.steps))
    return drawBehind {
        val edge = grow.toPx()
        val area = Size(size.width + 2 * edge, size.height + 2 * edge)
        drawRoundRect(color, Offset(-edge, -edge), area, CornerRadius(area.minDimension / 2))
    }
}

package de.kumpelfunk.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.kumpelfunk.app.data.AppStyle

/** Was die leuchtenden Stile zusätzlich zum Farbschema brauchen. */
class GlowColors(
    /** Der Verlauf hinter den Hauptseiten. Jede Farbe ist dunkel genug für Schrift. */
    val backdrop: List<Color>,
    val card: Color, val cardEdge: Color,
    /** Die Bahnen um das eigene Bild. */
    val orbit: List<Color>,
    val bar: Color, val selected: Color, val onSelected: Color,
)

private val AURORA = GlowColors(
    backdrop = listOf(Color(0xFF020308), Color(0xFF1B3FC0), Color(0xFF0C5F6A), Color(0xFF0B5F4A)),
    card = Color(0xE804060E), cardEdge = Color(0x33FFFFFF), orbit = listOf(Color(0x99FFFFFF)),
    bar = Color(0xE62A3560), selected = Color.White, onSelected = Color(0xFF0B1024),
)
private val NEON = GlowColors(
    backdrop = listOf(Color(0xFF070A2B), Color(0xFF2A2FB0), Color(0xFF4A1E9E), Color(0xFF10124A)),
    card = Color(0xD912164F), cardEdge = Color(0xFF7C8CFF), orbit = listOf(Color(0xFF5AD8FF), Color(0xFFC45CFF)),
    bar = Color(0xF02A37C0), selected = Color(0xFF8A2BE8), onSelected = Color.White,
)

/** Nur für Stile, die leuchten. */
fun glowColors(style: AppStyle): GlowColors = if (style == AppStyle.NEON) NEON else AURORA

/** Farbiges Licht auf dunklem Grund. Es mischt nur Farben aus [GlowColors.backdrop], bleibt also überall lesbar. */
fun Modifier.glowBackdrop(style: AppStyle): Modifier = drawWithCache {
    val colors = glowColors(style).backdrop
    fun light(color: Color, x: Float, y: Float, radius: Float) =
        Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), Offset(size.width * x, size.height * y), size.maxDimension.coerceAtLeast(1f) * radius)
    val lights = if (style == AppStyle.NEON) listOf(light(colors[3], .2f, 1f, .5f), light(colors[2], 1f, .12f, .42f), light(colors[1], .45f, .42f, .46f))
    else listOf(light(colors[2], 1.04f, .34f, .42f), light(colors[1], 0f, .58f, .44f), light(colors[3], .85f, .84f, .36f))
    onDrawBehind {
        drawRect(colors[0])
        for (light in lights) drawRect(light)
    }
}

@Composable
fun GlowBackdrop(modifier: Modifier) = LocalStyle.current.let { Spacer(modifier.testTag("glow").glowBackdrop(it)) }

/** Die Fläche einer Karte. Bei Neon leuchtet der Rand, gezeichnet aus immer breiteren, blassen Linien. */
fun Modifier.glowCard(style: AppStyle, radius: Dp = 22.dp): Modifier {
    val glow = glowColors(style)
    val shape = RoundedCornerShape(radius)
    return (if (style == AppStyle.NEON) glowEdge(glow.cardEdge, radius) else this).background(glow.card, shape).border(1.dp, glow.cardEdge, shape)
}

fun Modifier.glowEdge(color: Color, radius: Dp): Modifier = drawBehind {
    for (step in 1..4) {
        val grow = step * 1.5.dp.toPx()
        drawRoundRect(
            color.copy(alpha = .11f), Offset(-grow / 2, -grow / 2), Size(size.width + grow, size.height + grow),
            CornerRadius(radius.toPx() + grow / 2), Stroke(grow),
        )
    }
}

@Composable
fun GlowCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().glowCard(LocalStyle.current).padding(14.dp), content = content)

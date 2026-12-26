package de.kumpelfunk.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import de.kumpelfunk.app.data.ChatBackground
import kotlin.math.hypot

private val known = mutableMapOf<Triple<ChatBackground, Boolean, Long>, Set<Color>>()

/** Die Farben, die ein gezeichnetes Motiv zeigt: nachgemalt an einem Raster und an den Ecken und Enden aller Bausteine. */
fun shownColors(background: ChatBackground, colors: ColorScheme): Set<Color> {
    val area = backdropColor(colors, background)
    if (background == ChatBackground.DOTS || background == ChatBackground.LINES) return setOf(area, colors.primary.copy(alpha = PATTERN).compositeOver(area))
    val ink = colors.primary.toArgb().toLong() and 0xFFFFFFFF
    // Nur die Wellen hängen von der gewählten Farbe ab.
    return known.getOrPut(Triple(background, colors.isLight(), if (background == ChatBackground.WAVES) ink else 0)) {
        val w = 1080f
        val h = 2100f
        val shapes = motif(background, w, h, !colors.isLight(), ink)
        val points = buildList {
            for (i in 0..24) for (j in 0..60) add(w * i / 24 to h * j / 60)
            for (shape in shapes) when (shape) {
                is Shape.Gradient -> Unit
                is Shape.Polygon -> {
                    val corners = shape.points.chunked(2) { (x, y) -> x to y }
                    addAll(corners)
                    add(corners.map { it.first }.average().toFloat() to corners.map { it.second }.average().toFloat())
                }
                is Shape.Disc -> add(shape.x to shape.y)
                is Shape.Ring -> add(shape.x + shape.radius to shape.y)
                is Shape.Line -> { add(shape.x1 to shape.y1); add(shape.x2 to shape.y2); add((shape.x1 + shape.x2) / 2 to (shape.y1 + shape.y2) / 2) }
            }
        }.filter { (x, y) -> x in 0f..w && y in 0f..h }.distinct()
        points.map { (x, y) -> shapes.fold(area) { below, shape -> shape.at(x, y)?.compositeOver(below) ?: below } }.toSet()
    }
}

private fun Shape.at(x: Float, y: Float): Color? = when (this) {
    is Shape.Gradient -> if (y in top..bottom) lerpArgb(from, to, (y - top) / (bottom - top)) else null
    is Shape.Polygon -> if (inside(points, x, y)) Color(color) else null
    is Shape.Disc -> if (hypot(x - this.x, y - this.y) <= radius) Color(color) else null
    is Shape.Ring -> if (hypot(x - this.x, y - this.y) in radius - width / 2..radius + width / 2) Color(color) else null
    is Shape.Line -> {
        val dx = x2 - x1
        val dy = y2 - y1
        val along = (((x - x1) * dx + (y - y1) * dy) / (dx * dx + dy * dy).coerceAtLeast(1e-6f)).coerceIn(0f, 1f)
        if (hypot(x - x1 - dx * along, y - y1 - dy * along) <= width / 2) Color(color) else null
    }
}

/** Wie Android zwischen den rohen Farbwerten, nicht wie lerp() in Oklab. */
private fun lerpArgb(from: Long, to: Long, part: Float): Color = Color(from).let { a ->
    val b = Color(to)
    fun mix(x: Float, y: Float) = x + (y - x) * part
    Color(mix(a.red, b.red), mix(a.green, b.green), mix(a.blue, b.blue))
}

private fun inside(points: List<Float>, x: Float, y: Float): Boolean {
    var inside = false
    var j = points.size - 2
    for (i in points.indices step 2) {
        val (xi, yi) = points[i] to points[i + 1]
        val (xj, yj) = points[j] to points[j + 1]
        if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
        j = i
    }
    return inside
}

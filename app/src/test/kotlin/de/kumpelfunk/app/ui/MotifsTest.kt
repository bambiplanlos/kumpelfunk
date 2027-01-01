package de.kumpelfunk.app.ui

import de.kumpelfunk.app.data.ChatBackground
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MotifsTest {
    private val motifs = ChatBackground.entries.filter { it.ordinal in ChatBackground.MINE.ordinal..ChatBackground.NEON_CITY.ordinal }

    @Test
    fun jedesMotivDecktAllesUndHatGueltigeFarben() {
        for (background in motifs) for (dark in listOf(false, true)) for ((w, h) in listOf(1080f to 2340f, 300f to 400f)) {
            val shapes = motif(background, w, h, dark, 0xFF8A4B1F)
            val areas = shapes.filterIsInstance<Shape.Gradient>()
            assertEquals(0f, areas.first().top)
            assertTrue(areas.last().bottom >= h, "$background lässt unten etwas frei")
            assertTrue(shapes.size < 5_000, "$background ist zu aufwendig: ${shapes.size}")
            for (shape in shapes) {
                val color = when (shape) {
                    is Shape.Gradient -> shape.from
                    is Shape.Polygon -> shape.color.also { assertTrue(shape.points.size >= 6 && shape.points.size % 2 == 0) }
                    is Shape.Disc -> shape.color
                    is Shape.Ring -> shape.color
                    is Shape.Line -> shape.color
                }
                assertTrue(color ushr 32 == 0L && color ushr 24 > 0L, "$background: ${color.toString(16)}")
            }
        }
        for (background in motifs) assertTrue(motif(background, 0f, 50f, false, 0).isEmpty())
        assertTrue(motif(ChatBackground.PLAIN, 10f, 10f, false, 0).isEmpty())
    }

    /** Zum Ansehen auf dem PC: MOTIFS=Ordner setzen. */
    @Test
    fun aufschreiben() {
        val dir = System.getenv("MOTIFS") ?: return
        for (background in motifs) for (dark in listOf(false, true)) File(dir, "$background-$dark.txt").writeText(
            motif(background, 1080f, 2100f, dark, if (dark) 0xFFE0A070 else 0xFF8A4B1F).joinToString("\n") {
                when (it) {
                    is Shape.Gradient -> "G ${it.top} ${it.bottom} ${it.from} ${it.to}"
                    is Shape.Polygon -> "P ${it.color} " + it.points.joinToString(" ")
                    is Shape.Disc -> "D ${it.color} ${it.x} ${it.y} ${it.radius}"
                    is Shape.Ring -> "R ${it.color} ${it.x} ${it.y} ${it.radius} ${it.width}"
                    is Shape.Line -> "L ${it.color} ${it.x1} ${it.y1} ${it.x2} ${it.y2} ${it.width}"
                }
            },
        )
    }
}

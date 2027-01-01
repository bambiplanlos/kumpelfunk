package de.kumpelfunk.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import de.kumpelfunk.app.data.Accent
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.data.glows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlowTest {
    private val glowing = AppStyle.entries.filter { it.glows }

    @Test
    fun nurDieBeidenNeuenLeuchten() = assertEquals(listOf(AppStyle.AURORA, AppStyle.NEON), glowing)

    @Test
    fun schriftBleibtUeberDemVerlaufLesbar() {
        val bad = mutableListOf<String>()
        fun check(name: String, text: Color, area: Color) = contrast(text, area).let { if (it < 4.5f) bad += "$name $it" }
        for (style in glowing) {
            val glow = glowColors(style)
            val scheme = colorScheme(Accent.COPPER, true, style)
            val texts = listOf(scheme.onSurface, scheme.onSurfaceVariant, scheme.primary, scheme.error)
            assertTrue(glow.backdrop.size >= 3)
            for ((spot, behind) in glow.backdrop.withIndex()) {
                assertEquals(1f, behind.alpha)
                for ((index, text) in texts.withIndex()) {
                    check("$style Schrift $index auf Grund $spot", text, behind)
                    check("$style Schrift $index auf Karte über $spot", text, glow.card.compositeOver(behind))
                }
            }
            // Unter der Leiste rollt der Inhalt durch, auch helle Bilder.
            for (behind in glow.backdrop + Color.White) check("$style Leiste", scheme.onSurface, glow.bar.compositeOver(behind))
            check("$style Auswahl", glow.onSelected, glow.selected)
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun hellUndFarbeAendernNichts() {
        for (style in glowing) {
            val wanted = colorScheme(Accent.COPPER, true, style)
            for (accent in Accent.entries) for (dark in listOf(false, true)) with(colorScheme(accent, dark, style)) {
                assertEquals(listOf(wanted.primary, wanted.surface, wanted.onSurface, wanted.primaryContainer), listOf(primary, surface, onSurface, primaryContainer))
            }
            assertTrue(!wanted.isLight())
        }
    }
}

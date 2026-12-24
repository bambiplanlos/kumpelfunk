package de.kumpelfunk.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import de.kumpelfunk.app.data.Accent
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.data.ChatBackground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
    private fun contrast(a: Color, b: Color): Float {
        val (low, high) = listOf(a.luminance(), b.luminance()).sorted()
        return (high + .05f) / (low + .05f)
    }

    @Test
    fun alleFarbenSindLesbar() {
        val bad = mutableListOf<String>()
        fun check(name: String, text: Color, area: Color) {
            val value = contrast(text, area)
            if (value < 4.5f) bad += "$name $value"
        }
        for (style in AppStyle.entries) for (accent in Accent.entries) for (dark in listOf(false, true)) with(colorScheme(accent, dark, style)) {
            val scheme = "$style $accent dunkel=$dark"
            val own = styleColors(style, this, dark)
            for ((name, area) in listOf("Kopf" to own.header, "Schicht" to own.layer, "tiefe Schicht" to own.layerDeep)) check("$scheme $name", own.onHeader, area)
            check("$scheme eigene Blase", own.onOutgoing, own.outgoing)
            check("$scheme Fehler in eigener Blase", own.errorOnOutgoing, own.outgoing)
            for (color in AVATAR_COLORS) {
                check("$scheme Kachel $color", onSurface, contactTint(color, dark))
                check("$scheme Kachel Nebentext $color", onSurfaceVariant, contactTint(color, dark))
                check("$scheme Kachel Akzent $color", primary, contactTint(color, dark))
                check("$scheme Absender $color", senderOnTint(color, dark), contactTint(color, dark))
            }
            check("$scheme Knopf", onPrimary, primary)
            check("$scheme eigene Nachricht", onPrimaryContainer, primaryContainer)
            check("$scheme Auswahl", onSecondaryContainer, secondaryContainer)
            check("$scheme Fehlerfeld", onErrorContainer, errorContainer)
            check("$scheme nicht zugestellt", error, primaryContainer)
            for (background in ChatBackground.entries) {
                check("$scheme Chat $background", onSurfaceVariant, backdropColor(this, background))
                check("$scheme Chatfehler $background", error, backdropColor(this, background))
            }
            check("$scheme fremde Nachricht", onSurface, incomingBubble(this))
            val areas = listOf(
                surface, surfaceVariant, surfaceContainerLowest, surfaceContainerLow, surfaceContainer,
                surfaceContainerHigh, surfaceContainerHighest,
            )
            for ((index, area) in areas.withIndex()) {
                check("$scheme Text $index", onSurface, area)
                check("$scheme Nebentext $index", onSurfaceVariant, area)
                check("$scheme Akzent $index", primary, area)
                check("$scheme Fehler $index", error, area)
            }
        }
        for (color in AVATAR_COLORS) check("Kontakt $color", Color.White, color)
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun aderNimmtDieGewaehlteFarbe() = assertEquals(
        Accent.entries.size, Accent.entries.map { styleColors(AppStyle.SEAM, colorScheme(it, false, AppStyle.SEAM), false).vein }.toSet().size,
    )

    @Test
    fun kontaktfarbeBleibtGleich() {
        assertEquals(avatarColor("kathrin"), avatarColor("kathrin"))
        assertTrue(listOf("kathrin", "opa_heinz", "lisa_m", "tante_moni", "wander_uwe").map(::avatarColor).toSet().size > 2)
    }
}

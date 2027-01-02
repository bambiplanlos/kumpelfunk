package de.kumpelfunk.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import de.kumpelfunk.app.data.Accent
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.data.ChatBackground
import de.kumpelfunk.app.data.Wallpapers
import de.kumpelfunk.app.data.glows
import de.kumpelfunk.core.store.MessageState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Die leuchtenden Stile gibt es nur dunkel. */
fun darks(style: AppStyle) = if (style.glows) listOf(true) else listOf(false, true)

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
        for (style in AppStyle.entries) for (accent in Accent.entries) for (dark in darks(style)) with(colorScheme(accent, dark, style)) {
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

    /** Alles, was in einer durchscheinenden Sprechblase steht, mit der deckenden Fläche darunter. */
    private fun bubbleTexts(style: AppStyle, colors: ColorScheme, dark: Boolean): List<Pair<Color, Color>> = buildList {
        val own = styleColors(style, colors, dark)
        add(own.onOutgoing to own.outgoing)
        for (contact in AVATAR_COLORS) {
            val area = incomingBubble(colors, contact.takeIf { style == AppStyle.COLORFUL })
            add(colors.onSurface to area)
            add(colors.onSurfaceVariant to area)
            add((if (style == AppStyle.COLORFUL) senderOnTint(contact, dark) else senderColor(contact, dark)) to area)
        }
    }.distinct()

    /** Über einem Sticker steht der Name auf einem ungetönten Feld, auch im Stil „Bunt“. */
    @Test
    fun absenderUeberEinemStickerIstLesbar() = eachScheme { style, accent, dark, colors ->
        for (name in List(200) { "kumpel$it" }) {
            val value = contrast(senderInBubble(avatarColor(name), tinted = false, dark), incomingBubble(colors))
            assertTrue("$style $accent dunkel=$dark $name: $value", value >= 4.5f)
        }
    }

    private fun eachScheme(check: (AppStyle, Accent, Boolean, ColorScheme) -> Unit) {
        for (style in AppStyle.entries) for (accent in Accent.entries) for (dark in darks(style)) check(style, accent, dark, colorScheme(accent, dark, style))
    }

    /** Nachgerechnet mit den Farben, die das Motiv wirklich zeigt, nicht mit denen aus [clearLimits]. */
    @Test
    fun durchsichtigeSprechblasenBleibenLesbar() {
        val worst = sortedMapOf<String, Float>()
        val bad = mutableListOf<String>()
        eachScheme { style, accent, dark, colors ->
            for (background in ChatBackground.entries.filter(::hasPicture)) {
                val photo = background == ChatBackground.PHOTO
                val behind = if (photo) setOf(Color.White, Color.Black) else shownColors(background, colors)
                val limits = clearLimits(style, colors, background)
                for (chosen in listOf(0, null, limits.plain)) {
                    val needed = if (chosen == limits.plain) 3f else 4.5f
                    val clear = limits.of(chosen)
                    val value = bubbleTexts(style, colors, dark).minOf { (text, area) ->
                        val bubble = area.copy(alpha = 1 - clear / 100f)
                        behind.minOf { contrast(text, bubble.compositeOver(it)) }
                    }
                    if (value < needed) bad += "$style $accent dunkel=$dark $background bei $chosen: $value"
                    worst.merge((if (photo) "Foto" else "Motiv") + " bei " + (if (chosen == null) "Standard" else if (chosen == 0) "0" else "Grenze ohne Schein"), value, ::minOf)
                }
            }
        }
        println("Kleinster Kontrast: $worst")
        assertTrue("${bad.size} zu blass, zum Beispiel\n" + bad.take(20).joinToString("\n"), bad.isEmpty())
    }

    /** Der Regler geht von 0 bis [ClearLimits.most], und jede Stellung wirkt genau so. */
    @Test
    fun derReglerHatKeinTotesEnde() = eachScheme { style, accent, dark, colors ->
        for (background in ChatBackground.entries) {
            val name = "$style $accent dunkel=$dark $background"
            val limits = clearLimits(style, colors, background)
            if (!hasPicture(background)) {
                assertEquals(name, List(4) { Clear(0, 0) }, listOf(null, 25, 50, 90).map(limits::at))
                continue
            }
            assertTrue(name, limits.standard in 1..Wallpapers.DEFAULT_CLEAR && limits.plain in limits.standard..50)
            assertEquals("$name: überall gleich weit", 90, limits.most)
            assertEquals(name, limits.standard, limits.of(null))
            assertEquals(name, (0..limits.most).toList(), (0..limits.most).map(limits::of))
            assertEquals("$name: zu viel Gewünschtes wird nur begrenzt", limits.most, limits.of(200))
        }
    }

    /** Werte aus Version 1.18 vor dem Schein: Wer nichts anfasst oder darunter bleibt, sieht keinen Unterschied. */
    @Test
    fun standardUndBisherigeGrenzeBleiben() {
        fun limits(style: AppStyle, accent: Accent, dark: Boolean, background: ChatBackground) =
            clearLimits(style, colorScheme(accent, dark, style), background).let { it.standard to it.plain }
        assertEquals(25 to 50, limits(AppStyle.SEAM, Accent.COPPER, true, ChatBackground.MINE))
        assertEquals(15 to 27, limits(AppStyle.SEAM, Accent.COPPER, true, ChatBackground.STARS))
        assertEquals(12 to 25, limits(AppStyle.COLORFUL, Accent.BLUE, true, ChatBackground.PHOTO))
        assertEquals(8 to 24, limits(AppStyle.TIDY, Accent.COPPER, false, ChatBackground.PHOTO))
        assertEquals(24 to 44, limits(AppStyle.COLORFUL, Accent.PURPLE, false, ChatBackground.DOTS))
    }

    @Test
    fun derScheinBeginntErstNachDerGrenzeUndWirdStaerker() = eachScheme { style, accent, dark, colors ->
        for (background in ChatBackground.entries.filter(::hasPicture)) {
            val name = "$style $accent dunkel=$dark $background"
            val limits = clearLimits(style, colors, background)
            assertEquals(name, 0, limits.at(null).halo)
            val steps = (0..limits.most).map { limits.at(it).halo }
            assertTrue("$name $steps", steps.take(limits.plain + 1).all { it == 0 } && steps.drop(limits.plain + 1).all { it in 1..6 })
            assertEquals(name, steps.sorted(), steps)
            assertTrue("$name $steps", steps.last() > steps[limits.plain + 1])
        }
    }

    /** Gerechnet mit dem, was der Schein gleich neben der Schrift und die Unterlage hinter Symbolen abdecken, siehe [haloCover]. */
    @Test
    fun mitScheinBleibtDieSchriftLesbar() {
        val bad = mutableListOf<String>()
        eachScheme { style, accent, dark, colors ->
            for (background in ChatBackground.entries.filter(::hasPicture)) {
                val behind = if (background == ChatBackground.PHOTO) setOf(Color.White, Color.Black) else shownColors(background, colors)
                val limits = clearLimits(style, colors, background)
                val texts = bubbleTexts(style, colors, dark)
                for (chosen in listOf(limits.plain + 1, 60, 75, 90)) {
                    val (clear, halo) = limits.at(chosen)
                    val value = texts.minOf { (text, area) ->
                        behind.minOf { contrast(text, area.copy(alpha = haloCover(halo)).compositeOver(area.copy(alpha = 1 - clear / 100f).compositeOver(it))) }
                    }
                    if (value < 3f) bad += "$style $accent dunkel=$dark $background bei $chosen: $value"
                }
            }
        }
        assertTrue("${bad.size} zu blass, zum Beispiel\n" + bad.take(20).joinToString("\n"), bad.isEmpty())
    }

    /** Chat und Vorschau zeichnen beide, was [bubbleLook] sagt. */
    @Test
    fun aussehenDerBlaseJeZustand() = eachScheme { style, _, dark, colors ->
        val own = styleColors(style, colors, dark)
        val clear = Clear(90, 4)
        for (outgoing in listOf(true, false)) {
            val solid = bubbleArea(own, colors, outgoing, clear = 0)
            fun look(state: MessageState, glowing: Boolean = false, contentFailed: Boolean = false) =
                bubbleLook(own, colors, outgoing, clear, state = state, glowing = glowing, contentFailed = contentFailed)
            assertEquals(BubbleLook(solid, bubbleArea(own, colors, outgoing, clear = 90), 4), bubbleLook(own, colors, outgoing, clear))
            assertEquals(bubbleLook(own, colors, outgoing, clear), look(MessageState.DELIVERED))
            assertEquals(BubbleLook(solid, solid, 0), look(MessageState.NOT_DELIVERED))
            assertEquals(BubbleLook(solid, solid, 0), look(MessageState.SENT, contentFailed = true))
            // Beim Aufleuchten bleibt der Schein, er ist auf der deckenden Fläche nicht zu sehen. So springt die Schrift nicht.
            assertEquals(BubbleLook(solid, solid, 4), look(MessageState.SENT, glowing = true))
        }
    }

    @Test
    fun fehlerUndLeuchtenMachenDieBlaseDeckend() {
        val failed = setOf(
            MessageState.NOT_DELIVERED, MessageState.BLOCKED_KEY_CHANGE, MessageState.BLOCKED_GROUP_KEY, MessageState.UNDECRYPTABLE,
        )
        for (state in MessageState.entries) {
            assertEquals("$state", state in failed, staysSolid(state, glowing = false, contentFailed = false))
            assertTrue(staysSolid(state, glowing = true, contentFailed = false))
            assertTrue(staysSolid(state, glowing = false, contentFailed = true))
        }
    }

    @Test
    fun fehlerUndTempoknopfSindAufDerDeckendenFlaecheLesbar() = eachScheme { style, accent, dark, colors ->
        val own = styleColors(style, colors, dark)
        val incoming = AVATAR_COLORS.map { incomingBubble(colors, it.takeIf { style == AppStyle.COLORFUL }) }.distinct()
        val pairs = incoming.flatMap { listOf(colors.error to it, colors.onSurface to buttonInBubble(colors.onSurface, it)) } +
            (own.errorOnOutgoing to own.outgoing) + (own.onOutgoing to buttonInBubble(own.onOutgoing, own.outgoing))
        for ((text, area) in pairs) assertTrue("$style $accent dunkel=$dark ${contrast(text, area)}", area.alpha == 1f && contrast(text, area) >= 4.5f)
    }

    @Test
    fun nurDieFlaecheWirdDurchsichtig() = eachScheme { style, _, dark, colors ->
        val own = styleColors(style, colors, dark)
        assertEquals(own.outgoing, bubbleArea(own, colors, outgoing = true, clear = 0))
        assertEquals(incomingBubble(colors, AVATAR_COLORS[2]), bubbleArea(own, colors, outgoing = false, clear = 0, AVATAR_COLORS[2]))
        assertEquals(own.outgoing.copy(alpha = .75f), bubbleArea(own, colors, outgoing = true, clear = 25))
        assertEquals(incomingBubble(colors).copy(alpha = .5f), bubbleArea(own, colors, outgoing = false, clear = 50))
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

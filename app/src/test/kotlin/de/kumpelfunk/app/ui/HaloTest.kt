package de.kumpelfunk.app.ui

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import java.io.File
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HaloTest {
    private object Nothing : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    /** Baut nur auf, zeichnet nichts. */
    private fun compose(content: @Composable () -> Unit) {
        val recomposer = Recomposer(Dispatchers.Unconfined)
        val composition = Composition(Nothing, recomposer)
        composition.setContent { CompositionLocalProvider(LocalDensity provides Density(2f), content = content) }
        composition.dispose()
        recomposer.cancel()
    }

    @Composable
    private fun styles(): List<TextStyle> = with(MaterialTheme.typography) {
        listOf(LocalTextStyle.current, bodyLarge, bodyMedium, bodySmall, labelLarge, labelMedium, labelSmall)
    }

    @Test
    fun jedeSchriftInDerBlaseBekommtDenSchatten() {
        var inside = emptyList<TextStyle>()
        compose { Haloed(Color.Red, 3) { inside = styles() } }
        assertEquals(List(7) { Color.Red }, inside.map { it.shadow?.color })
    }

    /** Videos: weiße Schrift auf dunklem Grund, auch im Vollbild. Die gewählte Schriftgröße bleibt dabei. */
    @Test
    fun innenLaesstSichDerSchattenGanzAbschalten() {
        var inside = emptyList<TextStyle>()
        compose {
            Haloed(Color.Red, 3) {
                CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontSize = 33.sp)) {
                    Haloed(Color.Red, 0) { inside = styles() }
                }
            }
        }
        assertEquals(List(7) { null }, inside.map { it.shadow })
        assertEquals(33.sp, inside.first().fontSize)
    }

    /** Ohne [halo] deckt der Schatten zu wenig, und am PC sieht man das nirgends. Deshalb sucht der Test im Quelltext. */
    @Test
    fun jedeSchriftWirdMehrmalsGezeichnet() {
        val places = mapOf(
            "ChatScreen.kt" to listOf("MessageBubble", "MessageContent"), "MessageActions.kt" to listOf("Quote"),
            "VoiceMessage.kt" to listOf("VoiceMessage"), "WallpaperScreen.kt" to listOf("Example"),
        )
        // Stehen nur in deckenden Blasen, dort gibt es keinen Schein.
        val solid = listOf("R.string.message_undecryptable", "errorOnOutgoing")
        var found = 0
        val missing = mutableListOf<String>()
        for ((file, functions) in places) for (function in functions) {
            val source = File("src/main/kotlin/de/kumpelfunk/app/ui/$file").readText()
            val body = source.substring(Regex("fun $function\\(").find(source)!!.range.first).let { it.take(it.indexOf("\n@Composable").takeIf { end -> end > 0 } ?: it.length) }
            for (text in Regex("(?<![A-Za-z.])Text\\(").findAll(body)) {
                val call = body.substring(text.range.first, closing(body, text.range.last))
                if (solid.any(call::contains)) continue
                found++
                if ("halo()" !in call && !insideHalo(body, text.range.first)) missing += "$file $function: ${call.take(90)}"
            }
        }
        assertEquals("Ohne halo():\n" + missing.joinToString("\n"), 0, missing.size)
        assertTrue("Nur $found Texte gefunden, der Test sucht falsch", found >= 9)
    }

    private fun closing(text: String, open: Int): Int {
        var depth = 0
        for (i in open until text.length) when (text[i]) {
            '(' -> depth++
            ')' -> if (--depth == 0) return i
        }
        return text.length
    }

    /** Ob [at] in den geschweiften Klammern einer Row oder Column mit halo() steht. */
    private fun insideHalo(text: String, at: Int): Boolean = Regex("(Row|Column)\\(").findAll(text.take(at)).any { layout ->
        val end = closing(text, layout.range.last)
        if ("halo()" !in text.substring(layout.range.first, end) || !text.startsWith(") {", end)) return@any false
        var depth = 0
        val close = (end + 2 until text.length).first { i -> when (text[i]) { '{' -> depth++; '}' -> depth-- }; depth == 0 }
        at in end..close
    }
}

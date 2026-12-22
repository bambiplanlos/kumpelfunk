package de.kumpelfunk.core.content

import org.junit.jupiter.api.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ContentTest {
    @Test
    fun textUeberstehtHinUndZurueck() {
        val text = Content.Text("Moin 😁 ÄÖÜ\nZeile 2")
        assertEquals(text, Content.decode(text.encode()))
    }

    @Test
    fun bildUeberstehtHinUndZurueck() {
        val image = Content.Image("blob", ByteArray(32) { 1 }, ByteArray(32) { 2 }, 1000, 2048, 1536)
        val back = Content.decode(image.encode()) as Content.Image
        assertContentEquals(image.key, back.key)
        assertContentEquals(image.sha256, back.sha256)
        assertEquals(listOf<Any>("blob", 1000, 2048, 1536), listOf(back.blobId, back.size, back.width, back.height))
    }

    @Test
    fun sprachnachrichtUeberstehtHinUndZurueck() {
        val voice = Content.Voice("blob", ByteArray(32) { 1 }, ByteArray(32) { 2 }, 1000, 4_200)
        val back = Content.decode(voice.encode()) as Content.Voice
        assertContentEquals(voice.key, back.key)
        assertContentEquals(voice.sha256, back.sha256)
        assertEquals(listOf<Any>("blob", 1000, 4_200), listOf(back.blobId, back.size, back.durationMillis))
    }

    @Test
    fun ablaufzeitUeberstehtHinUndZurueckUndFehltSonst() {
        assertEquals(60, Content.decode(Content.Text("a", 60).encode()).expiresAfter)
        assertEquals("""{"t":"text","text":"a"}""", Content.Text("a").encode().decodeToString())
        for (timer in listOf(Content.Timer(60), Content.Timer(null))) assertEquals(timer, Content.decode(timer.encode()))
        val image = Content.Image("b", ByteArray(1), ByteArray(1), 1, 1, 1, 60)
        assertEquals(60, image.withBlob("c", ByteArray(1), ByteArray(1)).expiresAfter)
    }

    @Test
    fun antwortNenntNurDieKennung() {
        val reply = Content.Text("Ja", replyTo = "abc")
        assertEquals("""{"t":"text","text":"Ja","replyTo":"abc"}""", reply.encode().decodeToString())
        assertEquals(reply, Content.decode(reply.encode()))
        val voice = Content.Voice("b", ByteArray(1), ByteArray(1), 1, 1, replyTo = "abc")
        assertEquals("abc", voice.withBlob("c", ByteArray(1), ByteArray(1)).replyTo)
        val image = Content.Image("b", ByteArray(1), ByteArray(1), 1, 1, 1, replyTo = "abc")
        assertEquals("abc", image.withBlob("c", ByteArray(1), ByteArray(1)).replyTo)
    }

    @Test
    fun reaktionUeberstehtHinUndZurueck() {
        for (emoji in Content.REACTIONS + null) {
            assertEquals(Content.Reaction("abc", emoji), Content.decode(Content.Reaction("abc", emoji).encode()))
        }
    }

    @Test
    fun unbekannterTypErgibtUnknown() {
        assertEquals(Content.Unknown, Content.decode("""{"t":"umfrage","frage":"?"}""".toByteArray()))
    }

    @Test
    fun kaputterInhaltWirftIllegalArgument() {
        assertFailsWith<IllegalArgumentException> { Content.decode("kein json".toByteArray()) }
    }
}

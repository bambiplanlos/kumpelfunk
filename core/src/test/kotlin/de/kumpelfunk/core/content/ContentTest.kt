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
    fun unbekannterTypErgibtUnknown() {
        assertEquals(Content.Unknown, Content.decode("""{"t":"umfrage","frage":"?"}""".toByteArray()))
    }

    @Test
    fun kaputterInhaltWirftIllegalArgument() {
        assertFailsWith<IllegalArgumentException> { Content.decode("kein json".toByteArray()) }
    }
}

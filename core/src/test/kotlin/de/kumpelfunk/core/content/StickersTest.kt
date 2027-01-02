package de.kumpelfunk.core.content

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class StickersTest {
    @Test
    fun nurKurzeEinfacheNamenGelten() {
        for (good in listOf("glueck_auf", "a", "paket2_7", "a".repeat(32))) assertEquals(good, cleanSticker(good))
        for (bad in listOf("", "Glück", "GLUECK", "a/b", "../a", "a b", "a\n", "a".repeat(33))) assertNull(cleanSticker(bad), bad)
    }

    @Test
    fun stickerUeberstehtHinUndZurueckUndFehltSonst() {
        val sticker = Content.Text("Sticker: Glück auf!", 60, "m1", sticker = "glueck_auf")
        assertEquals(sticker, Content.decode(sticker.encode()))
        assertEquals("""{"t":"text","text":"a"}""", Content.Text("a").encode().decodeToString())
        assertNull((Content.decode("""{"t":"text","text":"a"}""".encodeToByteArray()) as Content.Text).sticker)
    }
}

package de.kumpelfunk.app.data

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.Poll
import de.kumpelfunk.core.content.cleanSticker
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class StickerListTest {
    /** Diese Namen stehen in verschickten Nachrichten. Wer einen ändert, macht alte Sticker unsichtbar. */
    @Test
    fun namenBleibenFuerImmer() {
        val names = ("glueck_auf alles_klar haha feierabend gute_nacht hab_dich_lieb danke oh_nein hae grrr alles_gute beste_kumpels " +
            "guten_morgen mahlzeit prost unterwegs ruf_mich_an wo_bist_du keine_lust psst super tut_mir_leid wochenende piep " +
            "ins_all wahnsinn montag bin_weg magisch feuer_frei buuuh zur_stelle").split(" ")
        assertEquals(names, Sticker.entries.map { it.id })
        for (name in names) assertEquals(name, cleanSticker(name))
        assertEquals(32, Sticker.entries.map { it.picture }.toSet().size)
        assertEquals(32, Sticker.entries.map { it.title }.toSet().size)
    }

    @Test
    fun nurBekannteStickerWerdenEinBild() {
        assertEquals(Sticker.DANKE, stickerOf(Content.Text("egal", sticker = "danke")))
        assertNull(stickerOf(Content.Text("Sticker: Neu!", sticker = "aus_der_zukunft")))
        assertNull(stickerOf(Content.Text("danke")))
        assertNull(stickerOf(Content.Text("x", poll = Poll("Was?", listOf("A", "B")), sticker = "danke")))
    }

    @Test
    fun doppeltippenZaehltEinmal() {
        var now = 5_000L
        val guard = TapGuard { now }
        assertTrue(guard.allows(Sticker.DANKE))
        now += 999
        assertFalse(guard.allows(Sticker.DANKE))
        now += 1
        assertTrue(guard.allows(Sticker.DANKE))
        assertTrue(guard.allows(Sticker.PROST), "ein anderer geht sofort")
        assertFalse(guard.allows(Sticker.DANKE), "auch wenn ein anderer dazwischen kam")
    }
}

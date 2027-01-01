package de.kumpelfunk.core.store

import de.kumpelfunk.core.moments.MomentAudience
import de.kumpelfunk.core.moments.Moments
import java.time.Clock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UnfinishedMomentTest {
    private val store = InMemoryKumpelfunkStore()
    private val images = InMemoryImageFiles()
    private val writing = mutableSetOf<String>()
    private val moments = Moments(store, images, Clock.systemUTC(), writing, { _, _ -> error("") }, { _, _ -> error("") }, { true }, { _, _, _ -> }, {})

    /** Die App ist abgestürzt, als die Datei schon da war, der Eintrag aber noch nicht. */
    @Test
    fun halbFertigerMomentLaesstKeineDateiLiegen() {
        images.write("rest", ByteArray(10))
        images.write("gerade", ByteArray(10))
        writing += "gerade"
        store.saveUnfinishedMoments(setOf("rest", "gerade"))
        moments.deleteExpired()
        assertEquals(setOf("gerade"), images.names())
        assertEquals(setOf("gerade"), store.unfinishedMoments())
        writing.clear()
        moments.deleteExpired()
        assertTrue(images.names().isEmpty() && store.unfinishedMoments().isEmpty())
    }

    /** Beim Schreiben entsteht zuerst eine Datei mit der Endung .part. */
    @Test
    fun auchEineHalbGeschriebeneDateiVerschwindet() {
        images.write("rest.part", ByteArray(10))
        store.saveUnfinishedMoments(setOf("rest"))
        moments.deleteExpired()
        assertTrue(images.names().isEmpty())
    }

    private val group = Group("g", "Skat", listOf("anna", "bob"), "bob", 1)

    /** Sonst verriete die Vorauswahl „Gruppe“, dass es eine versteckte gibt. */
    @Test
    fun versteckteGruppeBleibtNichtVorausgewaehlt() {
        store.saveGroup(group)
        store.saveMomentAudience(MomentAudience(group = "g"))
        store.setHidden(group.chat, true)
        moments.check(group.chat)
        assertEquals(MomentAudience(people = emptyList()), store.momentAudience())
    }

    @Test
    fun verlasseneOderGeloeschteGruppeIstNieVorausgewaehlt() {
        store.saveMomentAudience(MomentAudience(group = "g"))
        assertEquals(MomentAudience(people = emptyList()), moments.audience())
        store.saveGroup(group.copy(status = GroupStatus.LEFT))
        moments.check(group.chat)
        assertEquals(MomentAudience(people = emptyList()), store.momentAudience())
    }

    @Test
    fun unbrauchbareKennungStoertDasLoeschenNicht() {
        store.saveMomentDiscards(mapOf("a b" to 1L, "gut" to 2L))
        assertEquals(mapOf("gut" to 2L), store.momentDiscards())
    }
}

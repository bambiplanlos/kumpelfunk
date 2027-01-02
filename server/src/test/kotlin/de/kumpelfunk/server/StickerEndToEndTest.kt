package de.kumpelfunk.server

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.Meeting
import de.kumpelfunk.core.content.Poll
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import de.kumpelfunk.core.store.StoredMessage
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class StickerEndToEndTest {
    private val text = "Sticker: Glück auf!"

    private fun Device.contents(chat: String) = received(chat).map { it.content as Content.Text }
    private fun Device.raw(to: String, id: String, content: Content) {
        store.transaction {
            store.saveMessage(StoredMessage(id, to, true, content, MessageState.WAITING, 1, true))
            store.putOutbox(OutboxItem(id, to, null))
        }
        client.retryNow()
    }

    @Test
    fun kommtImEinzelchatUndInDerGruppeAn() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val first = anna.client.sendSticker("bob", "glueck_auf", text)
        eventually("da") { bob.received("anna").size == 1 }
        assertEquals(Content.Text(text, sticker = "glueck_auf"), bob.contents("anna").single())
        bob.client.sendSticker("anna", "danke", "Sticker: Danke!", first)
        eventually("Antwort") { anna.received("bob").size == 1 }
        assertEquals(Content.Text("Sticker: Danke!", replyTo = first, sticker = "danke"), anna.contents("bob").single())
        val chat = anna.client.createGroup("Runde", listOf("bob"))
        eventually("Gruppe") { bob.group(chat) != null }
        anna.client.sendSticker(chat, "prost", "Sticker: Prost!")
        eventually("in der Gruppe") { bob.received(chat).any { (it.content as? Content.Text)?.sticker == "prost" } }
    }

    @Test
    fun selbstloeschenSmileyUndFuerAlleLoeschenGehen() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.setTimer("bob", 60)
        val id = anna.client.sendSticker("bob", "glueck_auf", text)
        eventually("da") { bob.received("anna").any { it.id == id } }
        assertEquals(60, bob.received("anna").single { it.id == id }.content?.expiresAfter)
        bob.client.react("anna", id, "👍")
        eventually("Smiley") { anna.store.reactions("bob").isNotEmpty() }
        anna.client.deleteForEveryone(anna.sent("bob").single { it.id == id })
        eventually("gelöscht") { bob.received("anna").single { it.id == id }.content == Content.Deleted }
    }

    @Test
    fun unbrauchbaresGehtNichtHinausUndBleibtBeimEmpfangText() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        assertFailsWith<IllegalArgumentException> { anna.client.sendSticker("bob", "../böse", text) }
        assertFailsWith<IllegalArgumentException> { anna.client.sendSticker("bob", "danke", " ") }
        anna.raw("bob", "r1", Content.Text("eins", sticker = "../böse"))
        anna.raw("bob", "r2", Content.Text("zwei", poll = Poll("Was?", listOf("A", "B")), sticker = "danke"))
        anna.raw("bob", "r3", Content.Text("drei", meeting = Meeting("Grillen", System.currentTimeMillis() + 86_400_000), sticker = "danke"))
        anna.raw("bob", "r4", Content.Text("vier", sticker = "aus_der_zukunft"))
        eventually("da") { bob.received("anna").size == 4 }
        val got = bob.contents("anna").associateBy { it.text }
        for (name in listOf("eins", "zwei", "drei")) assertNull(got.getValue(name).sticker, name)
        assertTrue(got.getValue("zwei").poll != null && got.getValue("drei").meeting != null)
        // Welche Sticker es gibt, weiß nur die Oberfläche. Nach einem Update ist er dann zu sehen.
        assertEquals("aus_der_zukunft", got.getValue("vier").sticker)
    }

    @Test
    fun anBlockierteGehtKeiner() = e2e { scope ->
        val (anna, _) = people(scope, "anna", "bob")
        anna.client.setBlocked("bob", true)
        assertFailsWith<IllegalArgumentException> { anna.client.sendSticker("bob", "danke", "Sticker: Danke!") }
        assertTrue(anna.sent("bob").isEmpty())
    }

    @Test
    fun kommtAusDerSicherungZurueck() = e2e { scope ->
        val (anna, _) = people(scope, "anna", "bob")
        anna.client.sendSticker("bob", "danke", "Sticker: Danke!")
        settled(anna)
        val file = anna.backup()
        anna.stop()
        val phone = empty("anna")
        phone.backups.restore(file.inputStream(), testCode)
        assertEquals("danke", (phone.sent("bob").single().content as Content.Text).sticker)
    }
}

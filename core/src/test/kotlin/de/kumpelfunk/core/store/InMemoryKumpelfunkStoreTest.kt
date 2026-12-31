package de.kumpelfunk.core.store

import de.kumpelfunk.core.call.EndReason
import de.kumpelfunk.core.content.Content
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class InMemoryKumpelfunkStoreTest {
    private fun text(id: String, text: String, time: Long = 1, chat: String) =
        StoredMessage(id, chat, false, Content.Text(text), MessageState.RECEIVED, time, read = false)

    /** Dieselbe Prüfung wie im SqlKumpelfunkStoreTest. */
    @Test
    fun ersetzenBehaeltAbsenderPlatzUndZiel() {
        val store = InMemoryKumpelfunkStore()
        val chat = "?gruppe-0123456789"
        store.saveMessage(text("1", "erste", chat = chat).copy(sender = "bob"))
        store.saveMessage(text("2", "zweite", chat = chat).copy(sender = "bob"))
        store.saveMessage(text("1", "ersetzt", time = 7, chat = chat).copy(sender = "eve", read = true, expiresAt = 9))
        val first = store.messages(chat).first()
        assertEquals("1" to "bob", first.id to first.sender)
        assertEquals(Content.Text("ersetzt"), first.content)
        assertEquals(listOf<Long?>(7, 9), listOf(first.timestamp, first.expiresAt))
        assertTrue(first.read)
        // Was als Nachricht begann, bleibt eine, und eine Reaktion bleibt bei ihrem Ziel.
        store.saveMessage(StoredMessage("2", chat, false, Content.Reaction("1", "👍"), MessageState.RECEIVED, 2, true, sender = "eve"))
        assertEquals(listOf("1", "2"), store.messages(chat).map { it.id })
        store.saveMessage(StoredMessage("r", chat, false, Content.Reaction("1", "👍"), MessageState.RECEIVED, 2, true, sender = "bob"))
        store.saveMessage(StoredMessage("r", chat, false, Content.Reaction("2", null), MessageState.RECEIVED, 3, true, sender = "eve"))
        assertEquals("bob", store.reactions(chat).single().sender)
        store.deleteMessage(first)
        assertEquals(listOf("2"), store.messages(chat).map { it.id })
        assertTrue(store.reactions(chat).isEmpty())
    }

    @Test
    fun stripEntferntReaktionenUndPostausgang() {
        val store = InMemoryKumpelfunkStore()
        val own = StoredMessage("1", "bob", true, Content.Text("weg"), MessageState.WAITING, 1, read = true)
        store.saveMessage(own)
        store.saveMessage(StoredMessage("r", "bob", false, Content.Reaction("1", "👍"), MessageState.RECEIVED, 2, true))
        store.putOutbox(OutboxItem("1", "bob", null))
        store.strip(own)
        assertEquals(listOf("1"), store.messages("bob").map { it.id })
        assertTrue(store.reactions("bob").isEmpty())
        assertTrue(store.outbox().isEmpty())
    }

    /** Schlief das Handy über die Frist, steht Abgelaufenes noch im Speicher. Zu sehen ist es trotzdem nicht. */
    @Test
    fun abgelaufenesIstNichtMehrZuSehen() {
        val store = InMemoryKumpelfunkStore()
        fun reaction(id: String, target: String) =
            StoredMessage(id, "bob", false, Content.Reaction(target, "👍"), MessageState.RECEIVED, 2, read = false)
        store.saveMessage(text("1", "bleibt", chat = "bob"))
        store.saveMessage(text("2", "vergeht", chat = "bob").copy(expiresAt = 100))
        store.saveMessage(reaction("r1", "1"))
        store.saveMessage(reaction("r2", "2"))
        assertEquals(listOf("1", "2"), store.visibleMessages("bob", 99).map { it.id })
        assertEquals(listOf("r1", "r2"), store.visibleReactions("bob", 99).map { it.id })
        // Genau dann, wenn auch das Löschen sie nähme.
        assertEquals(listOf("2"), store.expired(100).map { it.id })
        assertEquals(listOf("1"), store.visibleMessages("bob", 100).map { it.id })
        assertEquals(listOf("r1"), store.visibleReactions("bob", 100).map { it.id })
        assertEquals(listOf("1", "2"), store.messages("bob").map { it.id }, "zum Löschen bleibt sie auffindbar")
    }

    /** Dieselbe Prüfung wie im SqlKumpelfunkStoreTest: Reaktion, Selbstlöschen und Hinweise sind kein Schreiben. */
    @Test
    fun geschriebenOderAngerufenZaehltNurEchtes() {
        val store = InMemoryKumpelfunkStore()
        val blob = ByteArray(32)
        val contact = mapOf(
            "text" to Content.Text("hallo"), "image" to Content.Image("b", blob, blob, 1, 1, 1),
            "voice" to Content.Voice("b", blob, blob, 1, 1), "video" to Content.Video("b", blob, blob, 1, 1, 1, 1, blob),
            "call" to Content.CallNotice(EndReason.HANGUP),
        )
        val service = mapOf(
            "reaction" to Content.Reaction("1", "👍"), "timer" to Content.Timer(60), "none" to null, "unknown" to Content.Unknown,
            "notice" to Content.GroupNotice(Content.GroupChange.TIMER_UNSURE),
            "invitation" to Content.GroupState("Runde", listOf("anna"), "anna", 1),
        )
        for ((chat, content) in contact + service) {
            store.saveMessage(StoredMessage("in", chat, false, content, MessageState.RECEIVED, 1, true))
            assertFalse(store.hasContacted(chat), "fremdes: $chat")
            store.saveMessage(StoredMessage("out", chat, true, content, MessageState.SENT, 1, true))
            assertEquals(chat in contact, store.hasContacted(chat), chat)
        }
        store.deleteMessages("text")
        assertFalse(store.hasContacted("text"))
    }
}

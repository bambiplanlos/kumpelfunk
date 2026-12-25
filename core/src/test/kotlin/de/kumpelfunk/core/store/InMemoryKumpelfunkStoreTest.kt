package de.kumpelfunk.core.store

import de.kumpelfunk.core.content.Content
import kotlin.test.assertEquals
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
}

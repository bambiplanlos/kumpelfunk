package de.kumpelfunk.app.data

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import kotlin.test.Test
import kotlin.test.assertEquals

class HomeTest {
    private fun message(chat: String, content: Content?, sender: String? = null) =
        StoredMessage("1", chat, false, content, MessageState.RECEIVED, 1000, true, sender = sender)

    private fun person(name: String, last: StoredMessage? = message(name, Content.Text("Moin"))) = ChatPreview(name, false, last, 0)
    private fun group(content: Content?, sender: String? = null) = ChatPreview("#g", false, message("#g", content, sender), 1, "Runde")

    @Test
    fun nurAngenommeneSichtbareKumpelsZaehlen() {
        val home = homeNow(
            listOf(
                Contact("anna"), Contact("bob", blocked = true), Contact("carl", hidden = true), Contact("dora", request = true),
                Contact("emil", listed = false), Contact("frida"),
            ), emptyList(), mapOf("bob" to 9, "carl" to 8, "dora" to 7, "emil" to 6, "anna" to 1),
        )
        assertEquals(2, home.friends)
        assertEquals(listOf("anna", "frida"), home.orbit.map { it.username })
    }

    @Test
    fun aufDenBahnenDieVierMitDemLetztenAustausch() {
        val names = listOf("a", "b", "c", "d", "e", "f")
        val home = homeNow(names.map { Contact(it) }, emptyList(), mapOf("e" to 50, "b" to 40, "f" to 60))
        assertEquals(6, home.friends)
        assertEquals(listOf("f", "e", "b", "a"), home.orbit.map { it.username })
    }

    @Test
    fun letzteChatsOhneBlockierteVersteckteUndLeere() {
        val people = listOf(Contact("anna"), Contact("bob", blocked = true), Contact("carl", hidden = true), Contact("emil"), Contact("frida"))
        val home = homeNow(people, listOf(person("bob"), person("carl"), person("emil", null), person("frida"), person("anna"), group(Content.Text("x"), "anna")), emptyMap())
        assertEquals(listOf("frida", "anna"), home.recent.map { it.chat.username })
        assertEquals(listOf(false, false), home.recent.map { it.concealed })
    }

    @Test
    fun gruppenVerratenKeineVerstecktenUndBlockierten() {
        val people = listOf(Contact("anna"), Contact("bob", blocked = true, listed = false), Contact("carl", hidden = true))
        fun concealed(content: Content?, sender: String?) = homeNow(people, listOf(group(content, sender)), emptyMap()).recent.single().concealed
        assertEquals(true, concealed(Content.Text("geheim"), "carl"))
        assertEquals(true, concealed(Content.Text("geheim"), "bob"))
        assertEquals(true, concealed(null, "carl"))
        assertEquals(true, concealed(Content.GroupNotice(Content.GroupChange.ADDED, listOf("anna", "carl")), "anna"))
        assertEquals(false, concealed(Content.GroupNotice(Content.GroupChange.ADDED, listOf("anna")), "anna"))
        assertEquals(false, concealed(Content.Text("Moin"), "anna"))
        assertEquals(false, concealed(Content.Text("Moin"), "fremd"))
        assertEquals(false, concealed(Content.Text("von mir"), null))
    }

    @Test
    fun neuSindNurDieLetztenDreissigTage() {
        val day = 86_400_000L
        val now = 100 * day
        val people = listOf(Contact("alt", addedAt = 0), Contact("unbekannt"), Contact("neu", addedAt = now - day), Contact("kaum", addedAt = now - 31 * day), Contact("geheim", addedAt = now, hidden = true))
        assertEquals(1, homeNow(people, emptyList(), emptyMap(), now).fresh)
    }
}

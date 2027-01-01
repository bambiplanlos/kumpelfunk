package de.kumpelfunk.server

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.Meeting
import de.kumpelfunk.core.content.Poll
import de.kumpelfunk.core.content.Vote
import de.kumpelfunk.core.polls.PollView
import de.kumpelfunk.core.polls.pollViews
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.currentReactions
import java.io.ByteArrayInputStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Test

class PollEndToEndTest {
    private val food = Poll("Was grillen wir?", listOf("Bratwurst", "Steak", "Käse"))
    private val text = "Umfrage: Was grillen wir?"

    private fun Device.polls(chat: String): List<PollView> = pollViews(
        store.messages(chat), store.reactions(chat), Group.idOf(chat)?.let { store.group(it)!!.members.toSet() },
        store.contacts().filter { it.blocked }.map { it.username }.toSet(),
    )
    private fun Device.poll(chat: String) = polls(chat).singleOrNull()
    private fun Device.votes(chat: String) = store.reactions(chat).filter { (it.content as? Content.Reaction)?.vote != null }

    private fun Device.raw(to: String, id: String, content: Content) {
        store.transaction {
            store.saveMessage(StoredMessage(id, to, true, content, MessageState.WAITING, 1, true))
            store.putOutbox(OutboxItem(id, to, null))
        }
        client.retryNow()
    }

    private suspend fun ServerTest.round(scope: CoroutineScope): Pair<List<Device>, String> {
        val all = people(scope, "anna", "bob", "uwe")
        val chat = all[0].client.createGroup("Runde", listOf("bob", "uwe"))
        eventually("Gruppe") { all.all { it.group(chat) != null } }
        // Eine Begrüßung, die erst nach dem Blockieren hinausgeht, bekäme nie eine Quittung.
        settled(*all.toTypedArray())
        return all to chat
    }

    @Test
    fun abstimmenAendernZuruecknehmenUndBeenden() = e2e { scope ->
        val (all, chat) = round(scope)
        val (anna, bob, uwe) = all
        val id = anna.client.createPoll(chat, food, text)
        eventually("Umfrage") { bob.poll(chat) != null && uwe.poll(chat) != null }
        assertEquals(food, bob.poll(chat)!!.poll)
        assertEquals("anna" to text, bob.groupTexts(chat).single())
        anna.client.vote(chat, id, setOf(1))
        bob.client.vote(chat, id, setOf(0))
        eventually("überall gleich") { all.all { it.poll(chat)!!.voters == 2 } }
        assertEquals(listOf(listOf("bob"), listOf("anna"), emptyList()), uwe.poll(chat)!!.votes)
        bob.client.vote(chat, id, setOf(1))
        eventually("geändert") { uwe.poll(chat)!!.votes == listOf(emptyList(), listOf("anna", "bob"), emptyList()) }
        bob.client.vote(chat, id, emptySet())
        eventually("zurück") { listOf(anna, uwe).all { it.poll(chat)!!.voters == 1 } }
        // Überholtes bleibt nirgends liegen.
        settled(*all.toTypedArray())
        assertTrue(anna.votes(chat).none { !it.outgoing })
        anna.client.closePoll(chat, id)
        eventually("beendet") { all.all { it.poll(chat)!!.poll.closed } }
        for (device in all) assertFailsWith<IllegalArgumentException> { device.client.vote(chat, id, setOf(0)) }
        assertEquals(1, uwe.poll(chat)!!.voters)
    }

    @Test
    fun imEinzelchatUndMitMehrerenAntworten() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val id = anna.client.createPoll("bob", food.copy(many = true), text)
        eventually("Umfrage") { bob.poll("anna") != null }
        bob.client.vote("anna", id, setOf(2, 0))
        eventually("zwei") { anna.poll("bob")!!.votes == listOf(listOf("bob"), emptyList(), listOf("bob")) }
        assertEquals(1, anna.poll("bob")!!.voters)
        assertFailsWith<IllegalArgumentException> { bob.client.vote("anna", id, setOf(3)) }
        assertFailsWith<IllegalArgumentException> { bob.client.closePoll("anna", id) }
        assertFailsWith<IllegalArgumentException> { anna.client.createPoll("bob", food.copy(options = listOf("A")), text) }
        // Die Zeit vom Selbstlöschen und das Lesen gelten wie bei einer Nachricht.
        assertTrue(bob.received("anna").single().read)
    }

    @Test
    fun stimmenSindStillUndLassenDasSmileyStehen() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val news = CopyOnWriteArrayList<StoredMessage>()
        val listener = scope.launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { anna.client.incoming.collect { news += it } }
        val id = anna.client.createPoll("bob", food, text)
        eventually("Umfrage") { bob.poll("anna") != null }
        bob.client.react("anna", id, "👍")
        eventually("Smiley") { news.size == 1 }
        bob.client.vote("anna", id, setOf(0))
        eventually("Stimme") { anna.poll("bob")!!.voters == 1 }
        bob.client.sendText("anna", "danach")
        eventually("danach") { news.size == 2 }
        listener.cancel()
        assertEquals("danach", (news.last().content as Content.Text).text)
        assertTrue(anna.votes("bob").single().read)
        assertEquals("👍", currentReactions(anna.store.reactions("bob"))[id]!!.others["bob"])
        // Version 1.21 liest nur das Smiley und nähme es sonst zurück.
        assertEquals("👍", (bob.votes("anna").single().content as Content.Reaction).emoji)
    }

    @Test
    fun nurWerFragtBeendetUndDanachZaehltNichts() = e2e { scope ->
        val (all, chat) = round(scope)
        val (anna, bob, uwe) = all
        val id = anna.client.createPoll(chat, food, text)
        eventually("Umfrage") { bob.poll(chat) != null && uwe.poll(chat) != null }
        uwe.client.addContact("bob")
        uwe.forge("bob", chat.substring(1), "e1", Content.Reaction(id, null, pollEnd = true))
        uwe.forge("bob", chat.substring(1), "v1", Content.Reaction(id, null, vote = Vote(listOf(0, 1))))
        uwe.client.sendText(chat, "danach")
        eventually("danach") { bob.groupTexts(chat).any { it.second == "danach" } }
        assertFalse(bob.poll(chat)!!.poll.closed)
        assertEquals(0, bob.poll(chat)!!.voters)
        anna.client.closePoll(chat, id)
        eventually("beendet") { bob.poll(chat)!!.poll.closed }
        uwe.forge("bob", chat.substring(1), "v2", Content.Reaction(id, null, vote = Vote(listOf(0))))
        uwe.client.sendText(chat, "später")
        eventually("später") { bob.groupTexts(chat).any { it.second == "später" } }
        assertTrue(bob.votes(chat).isEmpty())
    }

    @Test
    fun stimmeVorDerUmfrageWartet() = e2e { scope ->
        val (all, chat) = round(scope)
        val (anna, bob, uwe) = all
        uwe.client.addContact("bob")
        uwe.forge("bob", chat.substring(1), "v1", Content.Reaction("p1", null, vote = Vote(listOf(1))))
        eventually("wartet") { bob.votes(chat).size == 1 }
        assertNotNull(bob.votes(chat).single().expiresAt)
        anna.forge("bob", chat.substring(1), "p1", Content.Text(text, poll = food))
        anna.client.sendText(chat, "danach")
        eventually("zählt") { bob.poll(chat)?.votes == listOf(emptyList(), listOf("uwe"), emptyList()) }
        assertNull(bob.votes(chat).single().expiresAt)
        // Hier gelöscht: Dann wartet auch nichts mehr darauf.
        bob.client.delete(bob.poll(chat)!!.message)
        uwe.forge("bob", chat.substring(1), "v2", Content.Reaction("p1", null, vote = Vote(listOf(0))))
        uwe.client.sendText(chat, "später")
        eventually("später") { bob.groupTexts(chat).any { it.second == "später" } }
        assertTrue(bob.votes(chat).isEmpty())
    }

    @Test
    fun blockierteErfahrenNichts() = e2e { scope ->
        val (all, chat) = round(scope)
        val (anna, bob, uwe) = all
        anna.client.setBlocked("uwe", true)
        val mine = anna.client.createPoll(chat, food, text)
        eventually("Umfrage") { bob.poll(chat) != null }
        val other = bob.client.createPoll(chat, food.copy(question = "Wann?"), "Umfrage: Wann?")
        eventually("Wann?") { anna.polls(chat).size == 2 && uwe.poll(chat) != null }
        anna.client.vote(chat, other, setOf(0))
        eventually("Stimme") { bob.polls(chat).last().voters == 1 }
        anna.client.closePoll(chat, mine)
        anna.client.deleteForEveryone(anna.store.messages(chat).single { it.id == mine })
        eventually("gelöscht") { bob.polls(chat).size == 1 }
        settled(anna, bob, uwe)
        assertEquals(0, uwe.poll(chat)!!.voters)
        assertTrue(uwe.opened.none { mine in it })
    }

    /** Auch wenn sonst niemand in der Gruppe ist und jemand erst nach dem Einreihen blockiert wird. */
    @Test
    fun blockierterAlleinErfaehrtAuchVomLoeschenNichts() = e2e { scope ->
        val (anna, uwe) = people(scope, "anna", "uwe")
        val chat = anna.client.createGroup("Runde", listOf("uwe"))
        eventually("Gruppe") { uwe.group(chat) != null }
        settled(anna, uwe)
        anna.client.setBlocked("uwe", true)
        val first = anna.client.createPoll(chat, food, text)
        anna.client.deleteForEveryone(anna.store.messages(chat).single { it.id == first })
        anna.client.setBlocked("uwe", false)
        anna.stop()
        val second = anna.client.createPoll(chat, food, text)
        anna.store.saveContact(anna.store.contact("uwe")!!.copy(blocked = true))
        anna.start(scope)
        eventually("nichts wartet") { anna.store.outbox().isEmpty() }
        anna.client.deleteForEveryone(anna.store.messages(chat).single { it.id == second })
        eventually("nichts wartet") { anna.store.outbox().isEmpty() }
        anna.client.setBlocked("uwe", false)
        anna.client.sendText("uwe", "danach")
        eventually("danach") { "danach" in uwe.texts("anna") }
        assertTrue(uwe.opened.none { first in it || second in it })
    }

    @Test
    fun unterNeuemSchluesselErstNachBestaetigung() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val his = bob.client.createPoll("anna", food, text)
        val mine = anna.client.createPoll("bob", food, text)
        eventually("beide") { anna.polls("bob").size == 2 && bob.polls("anna").size == 2 }
        settled(anna, bob)
        bob.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
        val newBob = device("bob").start(scope)
        newBob.client.addContact("anna")
        newBob.raw("anna", "e1", Content.Reaction(his, null, pollEnd = true))
        newBob.raw("anna", "v1", Content.Reaction(mine, null, vote = Vote(listOf(0))))
        newBob.client.sendText("anna", "danach")
        eventually("danach") { "danach" in anna.texts("bob") }
        assertFalse(anna.polls("bob").any { it.poll.closed })
        assertTrue(anna.votes("bob").isEmpty())
        assertTrue(anna.client.confirmNewKey("bob"))
        eventually("gilt") { anna.polls("bob").any { it.poll.closed } && anna.votes("bob").size == 1 }
    }

    @Test
    fun stimmeEinesUnbekanntenMachtKeineAnfrage() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val uwe = device("uwe").start(scope)
        // Hinzufügen schickte schon den Namen, und der macht eine Anfrage.
        uwe.store.saveContact(Contact("anna"))
        uwe.raw("anna", "v1", Content.Reaction("p1", null, vote = Vote(listOf(0))))
        uwe.raw("anna", "e1", Content.Reaction("p1", null, pollEnd = true))
        eventually("angekommen") { anna.opened.count { "\"p1\"" in it } == 2 }
        settled(anna, uwe, bob)
        assertFalse(anna.store.contact("uwe")?.listed == true)
        assertTrue(anna.votes("uwe").isEmpty())
    }

    @Test
    fun unbrauchbareUmfrageWirdNormalerText() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.raw("bob", "p1", Content.Text("Unsinn", poll = food.copy(options = listOf("A"))))
        eventually("Text") { "Unsinn" in bob.texts("anna") }
        assertNull(bob.poll("anna"))
    }

    /** Ein verändertes Handy versteckt sie in der Änderung eines Treffens, das hier niemand kennt. */
    @Test
    fun umfrageKommtNichtUngeprueftUeberEinTreffen() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val meeting = Meeting("Kino", clock.millis() + 86_400_000, revision = 2, of = "x")
        anna.raw("bob", "p1", Content.Text("Unsinn", meeting = meeting, poll = food.copy(options = emptyList())))
        eventually("Treffen") { "Unsinn" in bob.texts("anna") }
        assertTrue(bob.store.messages("anna").none { (it.content as? Content.Text)?.poll != null })
    }

    @Test
    fun sicherungBringtUmfrageUndStimmenZurueckUndNichtsEinmaliges() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val id = anna.client.createPoll("bob", food, text)
        eventually("Umfrage") { bob.poll("anna") != null }
        bob.client.vote("anna", id, setOf(1)); anna.client.vote("bob", id, setOf(0))
        eventually("Stimmen") { listOf(anna.poll("bob"), bob.poll("anna")).all { it!!.voters == 2 } }
        anna.client.closePoll("bob", id)
        eventually("beendet") { bob.poll("anna")!!.poll.closed }
        val mine = anna.client.sendOncePhoto("bob", ByteArray(500) { 1 }, 1, 1)
        bob.client.sendOncePhoto("anna", ByteArray(500) { 2 }, 1, 1)
        eventually("Fotos") { anna.received("bob").any { anna.client.hasAttachment(it) } && bob.received("anna").any { bob.client.hasAttachment(it) } }
        bob.client.react("anna", mine, "👍")
        eventually("Smiley") { anna.store.reactions("bob").any { (it.content as Content.Reaction).target == mine } }
        settled(anna, bob)
        val file = anna.backup()
        anna.stop()
        val neu = empty("anna")
        neu.backups.restore(ByteArrayInputStream(file), testCode)
        assertEquals(listOf(emptyList(), listOf("bob"), emptyList()), neu.poll("bob")!!.votes)
        assertEquals(setOf(0) to true, neu.poll("bob")!!.let { it.own to it.poll.closed })
        assertTrue(neu.store.messages("bob").none { it.content is Content.Once })
        assertTrue(neu.store.reactions("bob").none { (it.content as Content.Reaction).target == mine })
        assertTrue(neu.images.names().isEmpty())
    }

    /** Zwei schnelle Tipps hintereinander, ohne dass die Karte dazwischen neu gezeichnet wurde. */
    @Test
    fun umschaltenGehtVomGespeichertenAus() = e2e { scope ->
        val (all, chat) = round(scope)
        val (anna, bob) = all
        val many = anna.client.createPoll(chat, food.copy(many = true), text)
        val one = anna.client.createPoll(chat, food, text)
        eventually("Umfragen") { bob.polls(chat).size == 2 }
        fun own(id: String) = bob.polls(chat).single { it.message.id == id }.own
        bob.client.toggleVote(chat, many, 0)
        bob.client.toggleVote(chat, many, 2)
        assertEquals(setOf(0, 2), own(many))
        bob.client.toggleVote(chat, many, 0)
        assertEquals(setOf(2), own(many))
        bob.client.toggleVote(chat, one, 0)
        bob.client.toggleVote(chat, one, 1)
        assertEquals(setOf(1), own(one))
        bob.client.toggleVote(chat, one, 1)
        assertEquals(emptySet(), own(one))
    }
}

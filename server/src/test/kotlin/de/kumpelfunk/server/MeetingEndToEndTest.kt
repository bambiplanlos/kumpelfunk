package de.kumpelfunk.server

import de.kumpelfunk.core.content.Answer
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.Meeting
import de.kumpelfunk.core.meetings.MeetingView
import de.kumpelfunk.core.meetings.meetingViews
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.currentReactions
import java.io.ByteArrayInputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class MeetingEndToEndTest {
    private val grill = Meeting("Grillen", 1_800_000_000_000, "See")

    private fun Device.views(chat: String): List<MeetingView> =
        meetingViews(store.messages(chat), store.reactions(chat), Group.idOf(chat)?.let { store.group(it)!!.members.toSet() })
    private fun Device.view(chat: String) = views(chat).singleOrNull()
    private fun Device.answers(chat: String) = store.reactions(chat).filter { (it.content as? Content.Reaction)?.answer != null }

    /** Schickt an der App vorbei in den Einzelchat, mit selbst gewählter Kennung. */
    private fun Device.raw(to: String, id: String, content: Content) {
        store.transaction {
            store.saveMessage(StoredMessage(id, to, true, content, MessageState.WAITING, 1, true))
            store.putOutbox(OutboxItem(id, to, null))
        }
        client.retryNow()
    }

    private suspend fun ServerTest.round(scope: kotlinx.coroutines.CoroutineScope): Pair<List<Device>, String> {
        val all = people(scope, "anna", "bob", "uwe")
        val chat = all[0].client.createGroup("Runde", listOf("bob", "uwe"))
        eventually("Gruppe") { all.all { it.group(chat) != null } }
        // Eine Begrüßung, die erst nach dem Blockieren hinausgeht, bekäme nie eine Quittung.
        settled(*all.toTypedArray())
        return all to chat
    }

    @Test
    fun zusagenUmentscheidenUndZuruecknehmen() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val id = anna.client.proposeMeeting("bob", grill, "Treffen: Grillen")
        eventually("Vorschlag") { bob.view("anna") != null }
        assertEquals(grill, bob.view("anna")!!.meeting)
        assertEquals("Treffen: Grillen", bob.texts("anna").single())
        bob.client.react("anna", id, "👍")
        bob.client.answerMeeting("anna", id, true)
        eventually("dabei") { anna.view("bob")!!.going == setOf("bob") }
        assertFalse(anna.answers("bob").single().read)
        bob.client.answerMeeting("anna", id, false)
        eventually("kann nicht") { anna.view("bob")!!.not == setOf("bob") }
        bob.client.answerMeeting("anna", id, null)
        eventually("zurückgenommen") { anna.view("bob")!!.let { it.not.isEmpty() && it.going.isEmpty() } }
        assertNull(bob.view("anna")!!.own)
        // Überholte Antworten bleiben nicht liegen, das Smiley bleibt.
        assertEquals(1, anna.answers("bob").size)
        eventually("nur die letzte") { bob.answers("anna").size == 1 }
        assertEquals("👍", currentReactions(anna.store.reactions("bob"))[id]!!.others["bob"])
    }

    @Test
    fun neueUhrzeitLeertDieAntwortenNeuerTitelNicht() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val id = anna.client.proposeMeeting("bob", grill, "Treffen: Grillen")
        eventually("Vorschlag") { bob.view("anna") != null }
        bob.client.answerMeeting("anna", id, true)
        eventually("dabei") { anna.view("bob")!!.going == setOf("bob") }
        bob.client.markRead("anna")
        anna.client.changeMeeting("bob", id, grill.copy(title = "Angrillen"), "Treffen: Angrillen")
        eventually("neuer Titel") { bob.view("anna")!!.meeting.title == "Angrillen" }
        assertEquals(true, bob.view("anna")!!.own)
        assertEquals(setOf("bob"), anna.view("bob")!!.going)
        assertFalse(bob.received("anna").single().read)
        anna.client.changeMeeting("bob", id, grill.copy(at = grill.at + 1), "Treffen: später")
        eventually("neue Zeit") { bob.view("anna")!!.meeting.at == grill.at + 1 }
        assertNull(bob.view("anna")!!.own)
        assertTrue(anna.view("bob")!!.going.isEmpty())
        assertEquals(clock.millis(), bob.view("anna")!!.meeting.changedAt)
        settled(anna, bob)
        assertTrue(anna.answers("bob").isEmpty() && bob.answers("anna").isEmpty())
        assertEquals(1, bob.received("anna").size)
        eventually("zugestellt") { anna.sent("bob").single().state == MessageState.DELIVERED && anna.store.reactions("!meeting:").isEmpty() }
    }

    @Test
    fun absageGiltFuerImmer() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val id = anna.client.proposeMeeting("bob", grill, "Treffen: Grillen")
        eventually("Vorschlag") { bob.view("anna") != null }
        anna.client.cancelMeeting("bob", id, "Abgesagt: Grillen")
        eventually("abgesagt") { bob.view("anna")!!.meeting.cancelled }
        assertEquals("Abgesagt: Grillen", bob.texts("anna").single())
        assertFailsWith<IllegalArgumentException> { anna.client.changeMeeting("bob", id, grill.copy(at = 5), "x") }
        assertFailsWith<IllegalArgumentException> { bob.client.answerMeeting("anna", id, true) }
    }

    @Test
    fun nurWerVorschlaegtAendert() = e2e { scope ->
        val (all, chat) = round(scope)
        val (anna, bob, uwe) = all
        val id = anna.client.proposeMeeting(chat, grill, "Treffen: Grillen")
        eventually("Vorschlag") { bob.view(chat) != null && uwe.view(chat) != null }
        assertFailsWith<IllegalArgumentException> { uwe.client.cancelMeeting(chat, id, "x") }
        uwe.client.addContact("bob")
        uwe.forge("bob", chat.substring(1), "f1", Content.Text("x", meeting = grill.copy(at = 7, revision = 9, asked = 9, of = id)))
        uwe.client.sendText(chat, "danach")
        eventually("danach") { bob.groupTexts(chat).any { it.second == "danach" } }
        assertEquals(grill, bob.view(chat)!!.meeting)
    }

    @Test
    fun antwortVorDemVorschlagWartet() = e2e { scope ->
        val (all, chat) = round(scope)
        val (anna, bob, uwe) = all
        uwe.client.addContact("bob")
        uwe.forge("bob", chat.substring(1), "a1", Content.Reaction("m1", null, answer = Answer(true, 1)))
        eventually("wartet") { bob.answers(chat).size == 1 }
        // Kommt der Vorschlag nie, soll sie nicht ewig liegen.
        assertNotNull(bob.answers(chat).single().expiresAt)
        anna.forge("bob", chat.substring(1), "m1", Content.Text("Treffen", meeting = grill))
        // Weckt den Postausgang, das Unterschieben allein tut es nicht.
        anna.client.sendText(chat, "danach")
        eventually("zählt") { bob.view(chat)?.going == setOf("anna", "uwe") }
        assertNull(bob.answers(chat).single().expiresAt)
    }

    @Test
    fun antwortZumAltenStandZaehltNicht() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val id = anna.client.proposeMeeting("bob", grill, "Treffen")
        eventually("Vorschlag") { bob.view("anna") != null }
        anna.client.changeMeeting("bob", id, grill.copy(at = 9), "später")
        bob.raw("anna", "a1", Content.Reaction(id, null, answer = Answer(true, 1)))
        bob.client.sendText("anna", "danach")
        eventually("danach") { "danach" in anna.texts("bob") }
        assertTrue(anna.answers("bob").isEmpty())
    }

    @Test
    fun aenderungOhneVorschlagLegtIhnAnAbsageNicht() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.raw("bob", "c1", Content.Text("Treffen", meeting = grill.copy(revision = 2, asked = 2, of = "m1")))
        anna.raw("bob", "c2", Content.Text("Abgesagt", meeting = grill.copy(revision = 2, cancelled = true, of = "m2")))
        anna.client.sendText("bob", "danach")
        eventually("danach") { "danach" in bob.texts("anna") }
        assertEquals("m1", bob.view("anna")!!.message.id)
    }

    @Test
    fun selbstGeloeschtesKommtDurchEineAenderungNichtWieder() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val id = anna.client.proposeMeeting("bob", grill, "Treffen")
        eventually("Vorschlag") { bob.view("anna") != null }
        bob.client.delete(bob.received("anna").single())
        anna.client.changeMeeting("bob", id, grill.copy(at = 9), "später")
        anna.client.sendText("bob", "danach")
        eventually("danach") { "danach" in bob.texts("anna") }
        assertNull(bob.view("anna"))
    }

    @Test
    fun blockierteInDerGruppeErfahrenNichts() = e2e { scope ->
        val (all, chat) = round(scope)
        val (anna, bob, uwe) = all
        anna.client.setBlocked("uwe", true)
        val id = anna.client.proposeMeeting(chat, grill, "Treffen")
        eventually("Vorschlag") { bob.view(chat) != null }
        anna.client.changeMeeting(chat, id, grill.copy(at = 9), "später")
        eventually("geändert") { bob.view(chat)!!.meeting.at == 9L }
        val other = bob.client.proposeMeeting(chat, grill.copy(title = "Kino"), "Treffen")
        eventually("Kino") { anna.views(chat).size == 2 && uwe.view(chat) != null }
        anna.client.answerMeeting(chat, other, true)
        eventually("dabei") { "anna" in bob.views(chat).last().going }
        anna.client.deleteForEveryone(anna.store.messages(chat).single { it.id == id })
        eventually("gelöscht") { bob.views(chat).size == 1 }
        settled(anna, bob, uwe)
        assertEquals("Kino", uwe.view(chat)!!.meeting.title)
        assertTrue("anna" !in uwe.view(chat)!!.going)
        assertTrue(uwe.opened.none { id in it })
    }

    @Test
    fun fuerAlleLoeschenNimmtTreffenUndAntwortenMit() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val id = anna.client.proposeMeeting("bob", grill, "Treffen")
        eventually("Vorschlag") { bob.view("anna") != null }
        bob.client.answerMeeting("anna", id, true)
        eventually("dabei") { anna.view("bob")!!.going.isNotEmpty() }
        anna.client.deleteForEveryone(anna.sent("bob").single())
        eventually("gelöscht") { bob.received("anna").single().content == Content.Deleted }
        assertTrue(bob.views("anna").isEmpty() && bob.answers("anna").isEmpty() && anna.answers("bob").isEmpty())
    }

    @Test
    fun antwortStartetDieFristUndAenderungVerlaengertSieNicht() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.setTimer("bob", 60)
        eventually("Frist") { bob.store.contact("anna")!!.timer == 60 }
        val id = anna.client.proposeMeeting("bob", grill, "Treffen")
        eventually("Vorschlag") { bob.view("anna") != null }
        assertNull(bob.view("anna")!!.message.expiresAt)
        bob.client.answerMeeting("anna", id, true)
        val end = assertNotNull(bob.view("anna")!!.message.expiresAt)
        clock.now = clock.now.plusSeconds(30)
        anna.client.changeMeeting("bob", id, grill.copy(at = 9), "später")
        eventually("geändert") { bob.view("anna")!!.meeting.at == 9L }
        assertEquals(end, bob.view("anna")!!.message.expiresAt)
    }

    @Test
    fun unbestaetigterSchluesselAendertUndAntwortetNicht() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val id = bob.client.proposeMeeting("anna", grill, "Treffen")
        val mine = anna.client.proposeMeeting("bob", grill.copy(title = "Kino"), "Treffen")
        eventually("beide") { anna.views("bob").size == 2 && bob.views("anna").size == 2 }
        settled(anna, bob)
        bob.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
        val newBob = device("bob").start(scope)
        newBob.client.addContact("anna")
        newBob.raw("anna", "c1", Content.Text("Abgesagt", meeting = grill.copy(revision = 2, cancelled = true, of = id)))
        newBob.raw("anna", "a1", Content.Reaction(mine, null, answer = Answer(true, 1)))
        newBob.client.sendText("anna", "danach")
        eventually("danach") { "danach" in anna.texts("bob") }
        assertFalse(anna.views("bob").any { it.meeting.cancelled })
        assertTrue(anna.answers("bob").isEmpty())
        assertTrue(anna.client.confirmNewKey("bob"))
        eventually("gilt") { anna.views("bob").any { it.meeting.cancelled } && anna.answers("bob").size == 1 }
    }

    @Test
    fun offeneAnfrageWirdNichtBeantwortet() = e2e { scope ->
        val anna = device("anna").start(scope)
        val eva = device("eva").start(scope)
        eva.client.addContact("anna")
        val id = eva.client.proposeMeeting("anna", grill, "Treffen")
        eventually("Vorschlag") { anna.view("eva") != null }
        assertTrue(anna.store.contact("eva")!!.request)
        assertFailsWith<IllegalArgumentException> { anna.client.answerMeeting("eva", id, true) }
        anna.client.acceptRequest("eva")
        anna.client.answerMeeting("eva", id, true)
        eventually("dabei") { eva.view("anna")!!.going == setOf("anna") }
    }

    @Test
    fun unbrauchbareAngabenWerdenNormalerText() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        assertFailsWith<IllegalArgumentException> { anna.client.proposeMeeting("bob", grill.copy(title = " "), "x") }
        anna.raw("bob", "m1", Content.Text("Unsinn", meeting = grill.copy(at = -1)))
        eventually("Text") { "Unsinn" in bob.texts("anna") }
        assertNull(bob.view("anna"))
    }

    private suspend fun ServerTest.moved(device: Device, file: ByteArray, scope: kotlinx.coroutines.CoroutineScope): Device {
        device.stop()
        return empty(device.name).also {
            it.backups.restore(ByteArrayInputStream(file), testCode)
            assertTrue(it.client.restoreAccount())
            it.start(scope)
        }
    }

    @Test
    fun nachDemEinlesenEinerSicherungGeltenAenderungen() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val id = anna.client.proposeMeeting("bob", grill, "Treffen")
        eventually("Vorschlag") { bob.view("anna") != null }
        settled(anna, bob)
        val file = anna.backup()
        anna.client.changeMeeting("bob", id, grill.copy(at = grill.at + 17), "17 Uhr")
        eventually("17 Uhr") { bob.view("anna")!!.meeting.at == grill.at + 17 }
        settled(anna, bob)
        val neu = moved(anna, file, scope)
        neu.client.changeMeeting("bob", id, grill.copy(at = grill.at + 19), "19 Uhr")
        eventually("19 Uhr") { bob.view("anna")!!.meeting.at == grill.at + 19 }
        neu.client.cancelMeeting("bob", id, "Abgesagt")
        eventually("abgesagt") { bob.view("anna")!!.meeting.cancelled }
    }

    @Test
    fun wartendeAbsageUeberstehtDieSicherung() = e2e { scope ->
        val (all, chat) = round(scope)
        val (anna, bob) = all
        val id = anna.client.proposeMeeting(chat, grill, "Treffen")
        eventually("Vorschlag") { all.all { it.view(chat) != null } }
        settled(*all.toTypedArray())
        anna.stop()
        anna.client.cancelMeeting(chat, id, "Abgesagt")
        val neu = moved(anna, anna.backup(), scope)
        assertEquals(MessageState.NOT_DELIVERED, neu.view(chat)!!.message.state)
        neu.client.resend(id)
        eventually("abgesagt") { bob.view(chat)!!.meeting.cancelled }
    }

    @Test
    fun werVorDemAbsendenBlockiertWirdBekommtNichtsMehr() = e2e { scope ->
        val (all, chat) = round(scope)
        val (anna, bob, uwe) = all
        settled(anna, bob, uwe)
        anna.stop()
        val id = anna.client.proposeMeeting(chat, grill, "Treffen")
        anna.store.saveContact(anna.store.contact("uwe")!!.copy(blocked = true))
        anna.start(scope)
        eventually("Vorschlag") { bob.view(chat) != null }
        eventually("nichts wartet") { anna.store.outbox().isEmpty() }
        assertTrue(uwe.opened.none { id in it })
        assertNull(uwe.view(chat))
    }

    @Test
    fun fuerAlleLoeschenErreichtAuchSpaetDazugekommene() = e2e { scope ->
        val (anna, bob, uwe, eva) = people(scope, "anna", "bob", "uwe", "eva")
        val chat = anna.client.createGroup("Runde", listOf("bob", "uwe"))
        val id = anna.client.proposeMeeting(chat, grill, "Treffen")
        anna.client.addMembers(chat.substring(1), listOf("eva"))
        anna.client.changeMeeting(chat, id, grill.copy(at = 9), "später")
        eventually("alle") { listOf(bob, uwe, eva).all { it.group(chat) != null && it.view(chat)?.meeting?.at == 9L } }
        eventually("fertig") { anna.store.reactions("!meeting:" + chat.substring(1)).isEmpty() }
        anna.client.removeMember(chat.substring(1), "eva")
        anna.client.deleteForEveryone(anna.store.messages(chat).single { it.id == id })
        eventually("weg") { eva.store.messages(chat).any { it.id == id && it.content == Content.Deleted } }
    }

    @Test
    fun fuerAlleLoeschenNimmtAuchDieTexteAlterVersionenMit() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val id = anna.client.proposeMeeting("bob", grill, "Treffen")
        eventually("Vorschlag") { bob.view("anna") != null }
        // So hätte 1.20 es gespeichert.
        bob.store.saveMessage(bob.received("anna").single().copy(content = Content.Text("Treffen")))
        anna.client.changeMeeting("bob", id, grill.copy(at = 9), "später")
        eventually("als Text") { bob.texts("anna") == listOf("Treffen", "später") }
        assertTrue(bob.opened.none { "notes" in it })
        anna.client.deleteForEveryone(anna.sent("bob").single())
        eventually("alles weg") { bob.received("anna").all { it.content == Content.Deleted } }
    }

    @Test
    fun gescheiterteAntwortLaesstSichWiederholen() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val id = anna.client.proposeMeeting("bob", grill, "Treffen")
        eventually("Vorschlag") { bob.view("anna") != null }
        settled(anna, bob)
        suspend fun failed(going: Boolean) {
            bob.stop()
            bob.client.answerMeeting("anna", id, going)
            val row = bob.answers("anna").last()
            bob.store.removeOutbox(row.id)
            bob.store.saveMessage(row.copy(state = MessageState.NOT_DELIVERED))
            bob.start(scope)
        }
        failed(true)
        assertNull(bob.view("anna")!!.own)
        bob.client.answerMeeting("anna", id, true)
        eventually("dabei") { anna.view("bob")!!.going == setOf("bob") }
        settled(anna, bob)
        failed(false)
        // Beim anderen steht weiter „Dabei“, also auch hier.
        assertEquals(true, bob.view("anna")!!.own)
    }

    @Test
    fun verfalleneAenderungIstKeineEigeneUnlesbareNachricht() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val uwe = device("uwe").start(scope)
        uwe.client.addContact("anna"); uwe.client.addContact("bob")
        val chat = uwe.client.createGroup("Runde", listOf("anna", "bob"))
        eventually("eingeladen") { anna.group(chat) != null }
        settled(anna, bob, uwe)
        // Ohne die Marke für den Schlüssel verfällt es beim Annehmen.
        for ((id, meeting) in listOf("m1" to grill, "c1" to grill.copy(revision = 2, of = "m1"))) {
            anna.store.saveMessage(StoredMessage(id, "?" + chat.substring(1), false, Content.Text("x", meeting = meeting), MessageState.RECEIVED, 1, true, sender = "uwe"))
        }
        anna.client.acceptGroup(chat.substring(1))
        assertEquals(1, anna.store.messages(chat).count { it.state == MessageState.UNDECRYPTABLE })
    }

    @Test
    fun geloeschtesTreffenHinterlaesstKeinenAuftrag() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val id = anna.client.proposeMeeting("bob", grill, "Treffen")
        eventually("Vorschlag") { bob.view("anna") != null }
        settled(anna, bob)
        // Wer einen blockiert hat, bestätigt nie.
        bob.client.setBlocked("anna", true)
        anna.client.changeMeeting("bob", id, grill.copy(at = grill.at + 1), "später")
        eventually("gesendet") { anna.view("bob")!!.message.state == MessageState.SENT }
        assertEquals(1, anna.store.reactions("!meeting:").size)
        anna.client.deleteChat("bob")
        assertTrue(anna.store.reactions("!meeting:").isEmpty())
    }

    @Test
    fun wartendeAntwortStehtInKeinerSicherung() = e2e { scope ->
        val (all, chat) = round(scope)
        val (_, bob, uwe) = all
        uwe.client.addContact("bob")
        uwe.forge("bob", chat.substring(1), "a1", Content.Reaction("m1", null, answer = Answer(true, 1)))
        eventually("wartet") { bob.answers(chat).size == 1 }
        val neu = empty("bob")
        neu.backups.restore(ByteArrayInputStream(bob.backup()), testCode)
        assertTrue(neu.answers(chat).isEmpty())
    }

    @Test
    fun umgezogenerGastErfaehrtVonDerVerschiebung() = e2e { scope ->
        val (all, chat) = round(scope)
        val (anna, bob) = all
        val single = anna.client.proposeMeeting("bob", grill, "Treffen")
        val shared = anna.client.proposeMeeting(chat, grill, "Runde")
        eventually("Vorschläge") { bob.view("anna") != null && bob.view(chat) != null }
        settled(*all.toTypedArray())
        val file = bob.backup()
        val later = grill.copy(at = grill.at + 7)
        anna.client.changeMeeting("bob", single, later, "später")
        anna.client.changeMeeting(chat, shared, later, "später")
        eventually("verschoben") { bob.view("anna")!!.meeting.at == later.at && bob.view(chat)!!.meeting.at == later.at }
        settled(*all.toTypedArray())
        val neu = moved(bob, file, scope)
        eventually("auch dort") { neu.view("anna")!!.meeting.at == later.at && neu.view(chat)!!.meeting.at == later.at }
        neu.client.answerMeeting("anna", single, true)
        eventually("zählt") { anna.view("bob")!!.going == setOf("bob") }
    }

    @Test
    fun wiederholungFuerEinenAendertDieHaekchenNicht() = e2e { scope ->
        val (all, chat) = round(scope)
        val (anna, bob) = all
        val id = anna.client.proposeMeeting(chat, grill, "Runde")
        eventually("Vorschlag") { all.all { it.view(chat) != null } }
        settled(*all.toTypedArray())
        val file = bob.backup()
        anna.client.changeMeeting(chat, id, grill.copy(at = grill.at + 7), "später")
        eventually("bei allen") { anna.view(chat)!!.message.state == MessageState.DELIVERED }
        settled(*all.toTypedArray())
        bob.stop()
        val neu = empty("bob")
        neu.backups.restore(ByteArrayInputStream(file), testCode)
        assertTrue(neu.client.restoreAccount())
        anna.client.sendText(chat, "na")
        eventually("Wiederholung unterwegs") { anna.store.outbox().isEmpty() && anna.store.reactions("!meeting:" + chat.substring(1)).isNotEmpty() }
        assertEquals(MessageState.DELIVERED, anna.view(chat)!!.message.state)
        neu.start(scope)
        eventually("auch dort") { neu.view(chat)?.meeting?.at == grill.at + 7 && anna.store.reactions("!meeting:" + chat.substring(1)).isEmpty() }
        assertEquals(MessageState.DELIVERED, anna.view(chat)!!.message.state)
    }

    /** Was noch ans alte Handy ging, meldet der Server als nicht zugestellt. Beim einen Haken bleibt es dann wie bei jeder Nachricht. */
    @Test
    fun aenderungWaehrendDesUmzugsKommtAn() = e2e { scope ->
        val (all, chat) = round(scope)
        val (anna, bob) = all
        val id = anna.client.proposeMeeting(chat, grill, "Runde")
        eventually("Vorschlag") { all.all { it.view(chat) != null } }
        settled(*all.toTypedArray())
        val file = bob.backup()
        bob.stop()
        anna.client.changeMeeting(chat, id, grill.copy(at = grill.at + 7), "später")
        eventually("unterwegs") { anna.view(chat)!!.message.state == MessageState.SENT && anna.store.outbox().isEmpty() }
        val neu = empty("bob")
        neu.backups.restore(ByteArrayInputStream(file), testCode)
        assertTrue(neu.client.restoreAccount())
        neu.start(scope)
        anna.client.sendText(chat, "na")
        eventually("auch dort") { neu.view(chat)?.meeting?.at == grill.at + 7 }
        eventually("nichts mehr offen") { anna.store.reactions("!meeting:" + chat.substring(1)).isEmpty() }
        assertEquals(MessageState.SENT, anna.view(chat)!!.message.state)
    }

    /** Zu zweit gibt es niemanden, dessen Bestätigung die Fehlmeldung vom alten Handy verdeckt. */
    @Test
    fun aenderungWaehrendDesUmzugsGiltAuchZuZweitAlsAngekommen() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val chat = anna.client.createGroup("Runde", listOf("bob"))
        eventually("Gruppe") { bob.group(chat) != null }
        settled(anna, bob)
        val id = anna.client.proposeMeeting(chat, grill, "Runde")
        eventually("Vorschlag") { bob.view(chat) != null }
        settled(anna, bob)
        val file = bob.backup()
        bob.stop()
        anna.client.changeMeeting(chat, id, grill.copy(at = grill.at + 7), "später")
        eventually("unterwegs") { anna.view(chat)!!.message.state == MessageState.SENT && anna.store.outbox().isEmpty() }
        val neu = empty("bob")
        neu.backups.restore(ByteArrayInputStream(file), testCode)
        assertTrue(neu.client.restoreAccount())
        neu.start(scope)
        anna.client.sendText(chat, "na")
        eventually("auch dort") { neu.view(chat)?.meeting?.at == grill.at + 7 }
        eventually("nichts mehr offen") { anna.store.reactions("!meeting:" + chat.substring(1)).isEmpty() }
        assertTrue(anna.view(chat)!!.message.state in setOf(MessageState.SENT, MessageState.DELIVERED), "${anna.view(chat)!!.message.state}")
    }
}

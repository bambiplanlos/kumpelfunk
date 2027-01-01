package de.kumpelfunk.server

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import de.kumpelfunk.core.store.StoredMessage
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ServerFrame
import java.io.ByteArrayInputStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Test

class DeleteEndToEndTest {
    private fun Device.contents(chat: String) = store.messages(chat).map { it.content }
    private fun Device.only(chat: String, text: String) = store.messages(chat).single { (it.content as? Content.Text)?.text == text }

    /** Schickt an der App vorbei in den Einzelchat, mit selbst gewählter Kennung. */
    private fun Device.raw(to: String, id: String, content: Content) {
        store.transaction {
            store.saveMessage(StoredMessage(id, to, true, content, MessageState.WAITING, 1, true))
            store.putOutbox(OutboxItem(id, to, null))
        }
        client.retryNow()
    }

    @Test
    fun fuerAlleLeertBeideSeiten() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.sendText("bob", "eins")
        anna.client.sendImage("bob", byteArrayOf(5), 1, 1)
        anna.client.sendText("bob", "drei")
        eventually("da") { bob.received("anna").size == 3 }
        val image = bob.received("anna")[1]
        bob.client.loadAttachment(image)
        bob.client.react("anna", image.id, "👍")
        eventually("Reaktion") { anna.store.reactions("bob").isNotEmpty() }
        anna.client.deleteForEveryone(anna.sent("bob")[1])
        eventually("gelöscht") { bob.received("anna")[1].content == Content.Deleted }
        assertEquals(listOf(Content.Text("eins"), Content.Deleted, Content.Text("drei")), bob.contents("anna"))
        assertEquals(listOf(Content.Text("eins"), Content.Deleted, Content.Text("drei")), anna.contents("bob"))
        assertTrue(bob.received("anna")[1].read)
        settled(anna, bob)
        assertTrue(bob.images.names().isEmpty())
        assertTrue(anna.images.names().isEmpty())
        assertTrue(bob.store.reactions("anna").isEmpty())
        assertTrue(anna.store.reactions("bob").isEmpty())
        // Der Auftrag bleibt nicht liegen.
        assertTrue(anna.store.messages("!delete:").isEmpty() && anna.store.reactions("!delete:").isEmpty())
    }

    @Test
    fun auchInDerGruppe() = e2e { scope ->
        val (anna, bob, uwe) = people(scope, "anna", "bob", "uwe")
        val chat = anna.client.createGroup("Runde", listOf("bob", "uwe"))
        eventually("Gruppe") { bob.group(chat) != null && uwe.group(chat) != null }
        anna.client.sendText(chat, "falsch")
        eventually("da") { bob.groupTexts(chat).isNotEmpty() && uwe.groupTexts(chat).isNotEmpty() }
        anna.client.deleteForEveryone(anna.only(chat, "falsch"))
        eventually("weg") { listOf(bob, uwe).all { Content.Deleted in it.contents(chat) && it.groupTexts(chat).isEmpty() } }
    }

    @Test
    fun fremdesMitgliedLoeschtNichts() = e2e { scope ->
        val (anna, bob, uwe) = people(scope, "anna", "bob", "uwe")
        val chat = anna.client.createGroup("Runde", listOf("bob", "uwe"))
        eventually("Gruppe") { bob.group(chat) != null && uwe.group(chat) != null }
        anna.client.sendText(chat, "von anna")
        eventually("da") { bob.groupTexts(chat).isNotEmpty() && uwe.groupTexts(chat).isNotEmpty() }
        val target = bob.only(chat, "von anna")
        uwe.client.addContact("bob")
        uwe.forge("bob", chat.substring(1), "f1", Content.Reaction(target.id, null, delete = true))
        uwe.client.sendText(chat, "danach")
        eventually("danach") { bob.groupTexts(chat).any { it.second == "danach" } }
        assertEquals(Content.Text("von anna"), bob.store.messages(chat).first { it.id == target.id }.content)
    }

    @Test
    fun auftragVorDerNachricht() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.raw("bob", "o1", Content.Reaction("m1", null, delete = true))
        anna.raw("bob", "m1", Content.Text("kommt zu spät"))
        anna.client.sendText("bob", "danach")
        eventually("danach") { "danach" in bob.texts("anna") }
        assertEquals(listOf<String?>("danach"), bob.texts("anna"))
    }

    @Test
    fun zurueckgehaltenesErscheintNachLoeschenNicht() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val uwe = device("uwe").start(scope)
        uwe.client.addContact("anna"); uwe.client.addContact("bob")
        bob.client.sendText("anna", "hallo")
        eventually("hallo") { "hallo" in anna.texts("bob") }
        val chat = uwe.client.createGroup("Runde", listOf("anna", "bob"))
        eventually("eingeladen") { anna.group(chat) != null }
        assertEquals(GroupStatus.INVITED, anna.group(chat)!!.status)
        uwe.client.sendText(chat, "falsch")
        uwe.client.deleteForEveryone(uwe.only(chat, "falsch"))
        settled(anna, uwe)
        anna.client.acceptGroup(chat.substring(1))
        assertFalse(anna.groupTexts(chat).any { it.second == "falsch" })
    }

    @Test
    fun unterNeuemSchluesselErstNachBestaetigung() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        bob.client.sendText("anna", "echt")
        eventually("echt") { "echt" in anna.texts("bob") }
        val id = anna.only("bob", "echt").id
        settled(anna, bob)
        bob.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
        val newBob = device("bob").start(scope)
        newBob.client.addContact("anna")
        newBob.raw("anna", "o1", Content.Reaction(id, null, delete = true))
        eventually("Warnung") { anna.store.contact("bob")!!.pendingIdentityKey != null }
        assertEquals(listOf<String?>("echt"), anna.texts("bob"))
        val news = CopyOnWriteArrayList<StoredMessage>()
        val listener = scope.launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { anna.client.incoming.collect { news += it } }
        assertTrue(anna.client.confirmNewKey("bob"))
        eventually("gelöscht") { Content.Deleted in anna.contents("bob") }
        // Sonst bliebe der alte Text in der Mitteilung stehen.
        eventually("gemeldet") { news.any { it.content == Content.Deleted && it.id == id } }
        listener.cancel()
    }

    @Test
    fun abgelehnterSchluesselLoeschtNie() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        bob.client.sendText("anna", "echt")
        eventually("echt") { "echt" in anna.texts("bob") }
        val id = anna.only("bob", "echt").id
        settled(anna, bob)
        val key = bob.store.identityKeyPair.publicKey.serialize()
        val other = SecondHand(bob, bob.api.keyBundle("anna"))
        other.send("f1", Content.Reaction(id, null, delete = true))
        eventually("Warnung") { anna.store.contact("bob")!!.pendingIdentityKey != null }
        assertTrue(anna.client.verifyScan("bob", key))
        assertEquals(listOf<String?>("echt"), anna.texts("bob"))
    }

    @Test
    fun loeschauftragUeberlebtDieSchluesselwarnung() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.sendText("bob", "falsch")
        eventually("da") { "falsch" in bob.texts("anna") }
        settled(anna, bob)
        val key = bob.store.identityKeyPair.publicKey.serialize()
        val other = SecondHand(bob, bob.api.keyBundle("anna"))
        other.send("f1", Content.Text("ungeklärt"))
        eventually("Warnung") { anna.store.contact("bob")!!.pendingIdentityKey != null }
        anna.client.deleteForEveryone(anna.only("bob", "falsch"))
        assertTrue(anna.client.verifyScan("bob", key))
        eventually("auch bei bob weg") { Content.Deleted in bob.contents("anna") }
    }

    @Test
    fun sicherungEnthaeltDenTextNicht() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.sendText("bob", "GEHEIMWORT")
        eventually("da") { bob.received("anna").isNotEmpty() }
        anna.client.deleteForEveryone(anna.sent("bob").single())
        eventually("weg") { bob.contents("anna") == listOf(Content.Deleted) }
        val phone = empty("anna")
        phone.backups.restore(ByteArrayInputStream(anna.backup()), testCode)
        assertEquals(listOf(Content.Deleted), phone.contents("bob"))
    }

    @Test
    fun geloeschtVonDraussenIstUnbekannt() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.raw("bob", "d1", Content.Deleted)
        // Die zweite weckt den Postausgang, das tut der Vorbei-an-der-App-Weg nicht.
        anna.client.sendText("bob", "danach")
        eventually("danach") { "danach" in bob.texts("anna") }
        assertEquals(listOf(Content.Unknown, Content.Text("danach")), bob.contents("anna"))
    }

    @Test
    fun fuerAlleNurFuerEigeneInhalte() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.sendText("bob", "meins")
        eventually("da") { bob.received("anna").isNotEmpty() }
        val own = anna.sent("bob").single()
        assertTrue(anna.client.mayDeleteForEveryone(own))
        assertFalse(bob.client.mayDeleteForEveryone(bob.received("anna").single()))
        assertFalse(anna.client.mayDeleteForEveryone(own.copy(content = Content.Deleted)))
        anna.client.setBlocked("bob", true)
        assertFalse(anna.client.mayDeleteForEveryone(own))
        assertNull(anna.store.messages("!delete:").firstOrNull())
    }

    private fun Device.orders(chat: String) = store.reactions("!delete:" + chat.removePrefix("#"))

    /** Anna verwaltet; bob hat "geheim" an die Runde geschickt, dann meldet sich unter Uwes Namen ein fremder Schlüssel. */
    private suspend fun ServerTest.doubtful(scope: CoroutineScope): Triple<Device, String, Device> {
        val (anna, bob, uwe) = people(scope, "anna", "bob", "uwe")
        val chat = anna.client.createGroup("Runde", listOf("bob", "uwe"))
        eventually("Gruppe") { bob.group(chat) != null && uwe.group(chat) != null }
        val first = bob.client.sendText(chat, "geheim")
        uwe.client.sendText(chat, "Moin")
        eventually("alle") { bob.store.outgoing(first)!!.state == MessageState.DELIVERED && "Moin" in bob.groupTexts(chat).map { it.second } }
        uwe.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke("uwe")
        val fake = device("uwe").start(scope)
        val second = bob.client.sendText(chat, "zweites")
        eventually("angehalten") { bob.store.deliveries(chat, second).single { it.member == "uwe" }.state == MessageState.BLOCKED_GROUP_KEY }
        return Triple(bob, chat, fake)
    }

    @Test
    fun auftragWartetBeiFraglichemSchluesselStattZuVerschwinden() = e2e { scope ->
        val (bob, chat, fake) = doubtful(scope)
        val target = bob.only(chat, "geheim")
        bob.client.deleteForEveryone(target)
        eventually("wartet für uwe") {
            bob.orders(chat).singleOrNull()?.let { order ->
                bob.store.deliveries(order.chat, order.id).single { it.member == "uwe" }.state == MessageState.BLOCKED_GROUP_KEY
            } == true
        }
        // Steht im selben Schritt an der Nachricht, der Speicher im Test lässt aber dazwischen lesen.
        eventually("steht da") { bob.store.outgoing(target.id)!!.state == MessageState.BLOCKED_GROUP_KEY }
        assertTrue(bob.client.verifyScan("uwe", fake.store.identityKeyPair.publicKey.serialize()))
        eventually("Auftrag hinaus") { bob.orders(chat).isEmpty() }
        eventually("fertig") { bob.store.outgoing(target.id)!!.state in setOf(MessageState.SENT, MessageState.DELIVERED) }
    }

    @Test
    fun auftragAusVerlassenerGruppeGehtNichtAnFraglichenSchluessel() = e2e { scope ->
        val (bob, chat, _) = doubtful(scope)
        bob.client.deleteForEveryone(bob.only(chat, "geheim"))
        bob.client.leaveGroup(chat.substring(1))
        bob.client.deleteChat(chat)
        assertTrue(bob.store.outbox().none { it.chat == "uwe" })
    }

    @Test
    fun ausgeschiedeneLoeschenMit() = e2e { scope ->
        val (anna, bob, uwe) = people(scope, "anna", "bob", "uwe")
        val chat = anna.client.createGroup("Runde", listOf("bob", "uwe"))
        eventually("Gruppe") { bob.group(chat) != null && uwe.group(chat) != null }
        anna.client.sendText(chat, "falsch")
        eventually("da") { uwe.groupTexts(chat).isNotEmpty() }
        anna.client.removeMember(chat.substring(1), "uwe")
        eventually("entfernt") { uwe.group(chat)!!.status == GroupStatus.REMOVED }
        anna.client.deleteForEveryone(anna.only(chat, "falsch"))
        eventually("auch bei uwe weg") { uwe.groupTexts(chat).isEmpty() && Content.Deleted in uwe.contents(chat) }
    }

    @Test
    fun erneuteZustellungDerUnterdruecktenBleibtUnsichtbar() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        settled(anna, bob)
        anna.raw("bob", "o1", Content.Reaction("m1", null, delete = true))
        bob.api.lost = { it is ClientFrame.Ack && it.id == "m1" }
        anna.raw("bob", "m1", Content.Text("kommt zu spät"))
        anna.client.sendText("bob", "danach")
        eventually("danach") { "danach" in bob.texts("anna") }
        bob.stop()
        bob.api.lost = { false }
        bob.start(scope)
        anna.client.sendText("bob", "noch eins")
        eventually("noch eins") { "noch eins" in bob.texts("anna") }
        assertEquals(2, bob.api.sent.count { it is ClientFrame.Ack && it.id == "m1" }, "noch einmal zugestellt")
        assertTrue(bob.store.messages("anna").none { it.state == MessageState.UNDECRYPTABLE })
    }

    @Test
    fun dateiIstSchonInDerTransaktionWeg() = e2e { scope ->
        val (anna, _) = people(scope, "anna", "bob")
        for (everyone in listOf(false, true)) {
            anna.client.sendImage("bob", byteArrayOf(5), 1, 1)
            eventually("hinaus") { anna.sent("bob").last().state in setOf(MessageState.SENT, MessageState.DELIVERED) }
            settled(anna)
            val message = anna.sent("bob").last()
            // Als beendete Android die App gleich nach dem Speichern.
            anna.afterTransaction = { error("Ende") }
            assertFailsWith<IllegalStateException> {
                if (everyone) anna.client.deleteForEveryone(message) else anna.client.delete(message)
            }
            assertTrue(anna.images.names().isEmpty(), "für alle: $everyone")
        }
    }

    @Test
    fun platzhalterVergehtWieDieNachricht() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.setTimer("bob", 86_400)
        anna.client.sendText("bob", "flüchtig")
        eventually("da") { "flüchtig" in bob.texts("anna") }
        anna.client.deleteForEveryone(anna.only("bob", "flüchtig"))
        eventually("weg") { bob.received("anna").any { it.content == Content.Deleted } }
        assertNotNull(bob.received("anna").single { it.content == Content.Deleted }.expiresAt)
    }

    @Test
    fun verschickteDateiBleibtBeiMirLoeschenAufDemServer() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        settled(anna, bob)
        bob.stop()
        // Die Quittung des Servers geht verloren: Die Nachricht gilt noch als wartend, ist aber schon unterwegs.
        anna.api.onIncoming = { frame -> frame.takeUnless { it is ServerFrame.Accepted } }
        anna.client.sendImage("bob", byteArrayOf(5), 1, 1)
        eventually("beim Server") { count("envelopes") == 1 }
        anna.reopen()
        anna.client.delete(anna.sent("bob").single())
        assertEquals(1, dir.resolve("blobs").toFile().list()!!.size)
    }

    @Test
    fun wartenAufDasLoeschenIstZuSehen() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.sendText("bob", "falsch")
        eventually("da") { "falsch" in bob.texts("anna") }
        settled(anna, bob)
        anna.stop()
        anna.client.deleteForEveryone(anna.only("bob", "falsch"))
        assertEquals(MessageState.WAITING, anna.sent("bob").single().state)
        anna.start(scope)
        eventually("hinaus") { anna.sent("bob").single().state in setOf(MessageState.SENT, MessageState.DELIVERED) }
    }

    @Test
    fun nieGesendetesBildGehtNichtDochNochHinaus() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        settled(anna, bob)
        anna.client.setPicture(byteArrayOf(1))
        anna.stop()
        anna.client.sendText("bob", "falscher Empfänger")
        anna.client.delete(anna.sent("bob").single())
        anna.start(scope)
        settled(anna, bob)
        assertNull(bob.store.picture("anna"))
        assertFalse(anna.store.contact("bob")!!.hasPicture)
    }
}

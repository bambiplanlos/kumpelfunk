package de.kumpelfunk.server

import de.kumpelfunk.core.client.ConnectionState
import de.kumpelfunk.core.call.CallSignal
import de.kumpelfunk.core.call.IncomingSignal
import de.kumpelfunk.core.client.KumpelfunkClient
import de.kumpelfunk.core.client.fingerprint
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.Ciphertext
import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.ServerFrame
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Test
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage

/** Ein weiteres Handy unter dem Namen von [account], das an der App vorbei schreibt. Ohne [identity] mit eigenem Schlüssel. */
internal class SecondHand(private val account: Device, private val bundle: KeyBundle, identity: ByteArray? = null) {
    private val store = InMemoryKumpelfunkStore()
    private val engine = SignalCryptoEngine(store)

    init {
        if (identity == null) engine.createAccountKeys() else engine.restoreAccountKeys(account.name, identity, 0, 0)
        store.saveAccount(account.name, "account")
        engine.startSession("anna", bundle)
    }

    val key: ByteArray = store.identityKeyPair.publicKey.serialize()

    /** [bare]: ohne den Vorspann der ersten Nachricht. Dann sucht libsignal selbst die passende Sitzung. */
    suspend fun send(id: String, content: Content, bare: Boolean = false) {
        val message = engine.encrypt("anna", content.encode()).let {
            if (bare) Ciphertext(CiphertextMessage.WHISPER_TYPE, PreKeySignalMessage(it.body).whisperMessage.serialize()) else it
        }
        account.api.send(ClientFrame.Send(id, "anna", bundle.accountId, message.type, message.body))
    }
}

class ForeignKeyEndToEndTest {
    @Test
    fun nachrichtenUnterFremdemSchluesselWirkenNachDemScanNicht() = e2e { scope ->
        val (anna, bob, uwe) = people(scope, "anna", "bob", "uwe")
        val key = bob.store.identityKeyPair.publicKey.serialize()
        val chat = anna.client.createGroup("Runde", listOf("bob", "uwe"))
        val group = chat.substring(1)
        eventually("Gruppe da") { bob.group(chat) != null && uwe.group(chat) != null }
        bob.client.sendText("anna", "echt 1")
        eventually("echt 1") { "echt 1" in anna.texts("bob") }
        assertTrue(anna.client.verify("bob", key))

        val other = SecondHand(bob, bob.api.keyBundle("anna"))
        other.send("f1", Content.Text("ungeklärt"))
        eventually("Warnung") { anna.store.contact("bob")!!.pendingIdentityKey.contentEquals(other.key) }
        settled(anna, bob, uwe)
        bob.store.transaction { bob.store.deleteAllSessions("anna") }
        bob.client.sendText("anna", "echt 2")
        eventually("echt 2") { "echt 2" in anna.texts("bob") }
        assertNotNull(anna.store.contact("bob")!!.pendingIdentityKey, "die Warnung bleibt")
        assertTrue(anna.client.verifyScan("bob", key))
        eventually("Postausgang leer") { anna.store.outbox().isEmpty() }

        val before = anna.store.contact("bob")!!
        val device = SignalCryptoEngine(anna.store).sessionDevice("bob")
        // Der Server kann auch eine andere Kontonummer nennen.
        anna.api.onIncoming = { frame ->
            if (frame is ServerFrame.Deliver && frame.id.startsWith("f")) {
                ServerFrame.Deliver(frame.id, frame.from, "andere Nummer", frame.type, frame.body, frame.age)
            } else frame
        }
        val toBob = anna.sentTo("bob")
        other.send("f2", Content.Text("falsch"), bare = true)
        other.send("f3", Content.Timer(60), bare = true)
        other.send("f4", Content.InGroup(group, "g1", Content.Text("falsch in der Gruppe"), "Falscher Name"), bare = true)
        other.send("f5", Content.InGroup(group, "g2", Content.GroupLeave), bare = true)
        other.send("f6", Content.Reaction("", null, name = "Falscher Name"), bare = true)
        other.send("f7", Content.Text("falsch mit Vorspann"))
        val calls = CopyOnWriteArrayList<IncomingSignal>()
        val listener = scope.launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { anna.client.calls.collect { calls += it } }
        other.send("f8", Content.Reaction("", null, picture = Content.Picture(ByteArray(100) { 1 })), bare = true)
        other.send("f9", Content.Reaction("", null, call = CallSignal("anruf", CallSignal.Kind.OFFER, sdp = "x")), bare = true)
        bob.client.sendText("anna", "echt 3")
        eventually("echt 3") { "echt 3" in anna.texts("bob") }

        val after = anna.store.contact("bob")!!
        assertTrue(after.verified)
        assertNull(after.pendingIdentityKey)
        assertContentEquals(key, after.identityKey)
        assertEquals(before.accountId, after.accountId)
        assertEquals(before.name, after.name)
        assertNull(after.timer)
        assertEquals(listOf("echt 1", "ungeklärt", "echt 2", "echt 3"), anna.texts("bob").filterNotNull())
        assertNull(anna.store.picture("bob"))
        assertTrue(calls.isEmpty())
        listener.cancel()
        assertEquals(8, anna.received("bob").count { it.state == MessageState.UNDECRYPTABLE })
        assertEquals(listOf("anna", "bob", "uwe"), anna.group(chat)!!.members)
        assertEquals(emptyList(), anna.groupTexts(chat))
        assertEquals(device, SignalCryptoEngine(anna.store).sessionDevice("bob"), "Bobs Sitzung gilt weiter")
        assertEquals(toBob, anna.sentTo("bob"), "keine Gruppe erneut verschickt")

        // Bob schreibt weiter, in beide Richtungen und in der Gruppe.
        anna.client.sendText("bob", "zurück")
        bob.client.sendText(chat, "echt in der Gruppe")
        eventually("beides da") { "zurück" in bob.texts("anna") && ("bob" to "echt in der Gruppe") in anna.groupTexts(chat) }
    }

    /** Wie viele Umschläge an diese Person je verschickt wurden oder noch warten, auch unsichtbare. */
    private fun Device.sentTo(name: String): Int {
        val group = store.groups().single().id
        return store.messages("!$group").count { message -> store.deliveries("!$group", message.id).any { it.member == name } }
    }

    @Test
    fun textBeiOffenerWarnungBleibtGekennzeichnet() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val key = bob.store.identityKeyPair.publicKey.serialize()
        fun mark(text: String) = anna.received("bob").single { (it.content as? Content.Text)?.text == text }.unsettled
        bob.client.sendText("anna", "vorher")
        eventually("vorher") { "vorher" in anna.texts("bob") }
        settled(anna, bob)
        val other = SecondHand(bob, bob.api.keyBundle("anna"))
        other.send("f1", Content.Text("ungeklärt"))
        eventually("Warnung") { anna.store.contact("bob")!!.pendingIdentityKey != null }
        assertFalse(mark("vorher"))
        assertTrue(mark("ungeklärt"))
        assertTrue(anna.client.verifyScan("bob", key))
        assertTrue(mark("ungeklärt"), "bleibt auch nach dem Scan")
        bob.store.transaction { bob.store.deleteAllSessions("anna") }
        bob.client.sendText("anna", "nachher")
        eventually("nachher") { "nachher" in anna.texts("bob") }
        assertFalse(mark("nachher"))
        val phone = empty("anna")
        phone.backups.restore(ByteArrayInputStream(anna.backup()), testCode)
        assertTrue(phone.store.messages("bob").single { (it.content as? Content.Text)?.text == "ungeklärt" }.unsettled)
    }

    @Test
    fun altesHandyGiltNachDemBestaetigenDesNeuenNicht() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob"); bob.client.addContact("anna")
        val old = SecondHand(bob, bob.api.keyBundle("anna"))
        settled(anna, bob)
        // Das alte Handy war zuerst da, der Schlüssel des Kontos ist der neue.
        anna.store.transaction {
            anna.store.deleteAllSessions("bob")
            anna.store.saveContact(anna.store.contact("bob")!!.copy(identityKey = old.key, accountId = null))
        }
        old.send("a1", Content.Text("alt 1"))
        eventually("alt 1") { "alt 1" in anna.texts("bob") }
        assertNull(anna.store.contact("bob")!!.pendingIdentityKey)
        settled(anna, bob)
        bob.store.transaction { bob.store.deleteAllSessions("anna") }
        bob.client.sendText("anna", "neu 1")
        eventually("Warnung") { anna.store.contact("bob")!!.pendingIdentityKey != null && "neu 1" in anna.texts("bob") }
        // Solange nichts geklärt ist, bleibt auch das alte lesbar.
        old.send("a2", Content.Text("alt 2"), bare = true)
        eventually("alt 2") { "alt 2" in anna.texts("bob") }
        assertNotNull(anna.store.contact("bob")!!.pendingIdentityKey)
        assertTrue(anna.client.confirmNewKey("bob"))

        anna.stop()
        val reopened = anna.fresh(this)
        val job = scope.launch(Dispatchers.Default) { reopened.run() }
        old.send("a3", Content.Text("alt 3"), bare = true)
        old.send("a4", Content.Timer(60), bare = true)
        bob.client.sendText("anna", "neu 2")
        eventually("neu 2") { "neu 2" in anna.texts("bob") }
        assertFalse("alt 3" in anna.texts("bob"))
        assertNull(anna.store.contact("bob")!!.timer)
        assertNull(anna.store.contact("bob")!!.pendingIdentityKey)
        job.cancel()
    }

    @Test
    fun empfangBleibtOhneGeltendeSitzungNichtStehen() = e2e { scope ->
        val (anna, uwe) = people(scope, "anna", "uwe")
        val eve = device("eve").start(scope)
        eventually("Eve verbunden") { eve.client.connection.value == ConnectionState.ONLINE }
        val identity = eve.store.identityKeyPair.serialize()
        val one = SecondHand(eve, eve.api.keyBundle("anna"), identity)
        val two = SecondHand(eve, eve.api.keyBundle("anna"), identity)
        one.send("m1", Content.Text("1"))
        two.send("m2", Content.Text("2"))
        eventually("zwei da") { anna.texts("eve") == listOf("1", "2") }
        // Verspätet vom ersten Handy, aber schon mit der neuen Kontonummer. Das macht noch kein neues Handy.
        val account = anna.store.contact("eve")!!.accountId
        anna.api.onIncoming = { frame ->
            if (frame is ServerFrame.Deliver && frame.id == "m3") {
                ServerFrame.Deliver(frame.id, frame.from, "andere Nummer", frame.type, frame.body, frame.age)
            } else frame
        }
        one.send("m3", Content.Text("3"))
        eventually("drei da") { anna.texts("eve") == listOf("1", "2", "3") }
        assertEquals(account, anna.store.contact("eve")!!.accountId)
        assertFalse(SignalCryptoEngine(anna.store).hasSession("eve"), "danach gilt keine Sitzung mehr")

        anna.stop()
        val reopened = anna.fresh(this)
        val job = scope.launch(Dispatchers.Default) { reopened.run() }
        one.send("m4", Content.Text("4"), bare = true)
        uwe.client.sendText("anna", "kommt das an?")
        eventually("Uwes Nachricht") { "kommt das an?" in anna.texts("uwe") }
        eventually("vier da") { anna.texts("eve") == listOf("1", "2", "3", "4") }
        job.cancel()
    }

    /** Anna kennt Bob, aber nicht Uwe. Der hat sie mit Bob in eine Gruppe eingeladen, und sie hat noch nicht zugesagt. */
    private suspend fun ServerTest.invited(scope: CoroutineScope): Triple<Device, Device, String> {
        val (anna, bob) = people(scope, "anna", "bob")
        val uwe = device("uwe").start(scope)
        uwe.client.addContact("anna"); uwe.client.addContact("bob")
        bob.client.sendText("anna", "hallo")
        eventually("hallo") { "hallo" in anna.texts("bob") }
        val chat = uwe.client.createGroup("Runde", listOf("anna", "bob"))
        eventually("eingeladen") { anna.group(chat) != null && bob.group(chat) != null }
        assertEquals(GroupStatus.INVITED, anna.group(chat)!!.status)
        bob.client.acceptGroup(chat.substring(1))
        return Triple(anna, bob, chat)
    }

    /** [stated]: welchen Schlüssel der Verwalter für Bob nennt. */
    private fun heldUnderRejectedKey(stated: (foreign: ByteArray) -> Map<String, String>) = e2e { scope ->
        val (anna, bob, chat) = invited(scope)
        val id = chat.substring(1)
        val other = SecondHand(bob, bob.api.keyBundle("anna"))
        anna.store.transaction { anna.store.saveGroup(anna.group(chat)!!.copy(keys = stated(other.key))) }
        other.send("f1", Content.InGroup(id, "g1", Content.Text("falsch")))
        eventually("Warnung") { anna.store.contact("bob")!!.pendingIdentityKey.contentEquals(other.key) }
        bob.client.sendText(chat, "echt")
        eventually("beide warten") { anna.store.messages("?$id").size + anna.store.messages("?vouch:$id:bob").size == 2 }
        // Der Server nennt den alten, also gilt der weiter. Gescannt hat Anna ihn nicht.
        assertTrue(anna.client.confirmNewKey("bob"))
        assertNull(anna.store.contact("bob")!!.pendingIdentityKey)
        assertFalse(anna.store.contact("bob")!!.verified)
        anna.client.acceptGroup(id)
        assertFalse("bob" to "falsch" in anna.groupTexts(chat))
        if (stated(other.key).isEmpty()) assertEquals(listOf("bob" to "echt"), anna.groupTexts(chat))
        bob.client.sendText("anna", "danach")
        eventually("danach") { "danach" in anna.texts("bob") }
        assertFalse("bob" to "falsch" in anna.groupTexts(chat))
        assertNull(anna.unreadable(chat).single().content, "dass etwas fehlt, steht da")
    }

    @Test
    fun gruppentextUnterAbgelehntemSchluesselErscheintNachDemBeitrittNicht() = heldUnderRejectedKey { emptyMap() }

    @Test
    fun auchNichtWennDerVerwalterDenAbgelehntenNennt() = heldUnderRejectedKey { mapOf("bob" to fingerprint(it)) }

    // --- Zwei Nachrichten mit derselben Kennung ---

    /** Bobs Nachricht wartet unter ihrer Umschlagkennung, eine fremde kommt mit derselben als eigener. */
    private fun sameId(rejectFirst: Boolean) = e2e { scope ->
        val (anna, bob, chat) = invited(scope)
        val id = chat.substring(1)
        val key = bob.store.identityKeyPair.publicKey.serialize()
        val other = SecondHand(bob, bob.api.keyBundle("anna"))
        fun stated(key: ByteArray) = anna.store.transaction { anna.store.saveGroup(anna.group(chat)!!.copy(keys = mapOf("bob" to fingerprint(key)))) }
        stated(other.key)
        other.send("f1", Content.Text("ungeklärt"))
        eventually("Warnung") { anna.store.contact("bob")!!.pendingIdentityKey.contentEquals(other.key) }
        bob.client.sendText(chat, "echt")
        eventually("echt wartet") { anna.store.messages("?vouch:$id:bob").size == 1 }
        val real = anna.store.messages("?vouch:$id:bob").single()
        other.send("f2", Content.InGroup(id, real.id, Content.Text("falsch")))
        eventually("falsch wartet") { anna.store.messages("?$id").any { it.id == real.id } }
        if (rejectFirst) assertTrue(anna.client.confirmNewKey("bob"))
        // Sonst nennt der Verwalter inzwischen keinen von beiden, und beide warten in derselben Ablage.
        else stated(anna.store.identityKeyPair.publicKey.serialize())
        anna.client.acceptGroup(id)
        assertEquals(emptyList(), anna.groupTexts(chat))
        assertTrue(anna.client.verifyScan("bob", key))
        assertEquals(listOf("bob" to "echt"), anna.groupTexts(chat))
        assertEquals(if (rejectFirst) 1 else 0, anna.unreadable(chat).size)
        bob.client.sendText(chat, "danach")
        eventually("danach") { "bob" to "danach" in anna.groupTexts(chat) }
        assertEquals(listOf("bob" to "echt", "bob" to "danach"), anna.groupTexts(chat))
    }

    @Test
    fun gleicheKennungNachDemAblehnenErsetztDieWartendeNicht() = sameId(rejectFirst = true)

    @Test
    fun gleicheKennungVorDemKlaerenErsetztDieWartendeNicht() = sameId(rejectFirst = false)

    @Test
    fun gleicheKennungErsetztKeinenWartendenTimer() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        bob.client.sendText("anna", "hallo")
        eventually("hallo") { "hallo" in anna.texts("bob") }
        val other = SecondHand(bob, bob.api.keyBundle("anna"))
        anna.hold("?key:bob", "f1", "3 " + bob.keyName, Content.Timer(60))
        other.send("f1", Content.Timer(5))
        other.send("f2", Content.Text("ungeklärt"))
        eventually("ungeklärt") { "ungeklärt" in anna.texts("bob") }
        assertEquals(Content.Timer(60), anna.store.messages("?key:bob").single().content)
    }

    /** Dieselbe Nachricht kommt nach dem Update noch einmal. Der Eintrag von vorher darf sie nicht mit verfallen lassen. */
    @Test
    fun erneutZugestelltesErsetztDenAltenEintrag() = e2e { scope ->
        val (anna, bob, chat) = invited(scope)
        val id = chat.substring(1)
        anna.hold("?$id", "g1", "bob ${bob.keyName}", Content.Text("alt"))
        anna.hold("?$id", "g2", "eve ${bob.keyName}", Content.Text("alt von Eve"))
        val again = SecondHand(bob, bob.api.keyBundle("anna"), bob.store.identityKeyPair.serialize())
        again.send("n1", Content.InGroup(id, "g1", Content.Text("noch einmal")))
        again.send("n2", Content.InGroup(id, "g2", Content.Text("mit Eves Kennung")))
        again.send("n3", Content.InGroup(id, "g3", Content.Text("neu")))
        eventually("neu wartet") { anna.store.messages("?$id").any { it.id == "g3" } }
        assertEquals(Content.Text("alt von Eve"), anna.store.messages("?$id").single { it.id == "g2" }.content)
        anna.client.acceptGroup(id)
        assertEquals(setOf("bob" to "noch einmal", "bob" to "neu"), anna.groupTexts(chat).toSet())
        assertEquals(emptyList(), anna.unreadable(chat))
    }

    // --- Was vor dieser Version zurückgehalten wurde, kann beim falschen Schlüssel stehen ---

    private val Device.keyName
        get() = MessageDigest.getInstance("SHA-256").digest(store.identityKeyPair.publicKey.serialize()).joinToString("") { "%02x".format(it) }

    private fun Device.hold(chat: String, id: String, sender: String, content: Content) =
        store.saveMessage(StoredMessage(id, chat, false, content, MessageState.RECEIVED, 1, true, sender = sender))

    private fun Device.unreadable(chat: String) = store.messages(chat).filter { it.state == MessageState.UNDECRYPTABLE }

    @Test
    fun alteWartendeGruppentexteVerfallenSichtbar() = e2e { scope ->
        val (anna, bob, chat) = invited(scope)
        val id = chat.substring(1)
        for (n in 1..98) anna.hold("?$id", "a$n", "bob ${bob.keyName}", Content.Text("alt $n"))
        anna.hold("?$id", "ohne", "bob", Content.Text("alt ohne Schlüssel"))
        anna.hold("?$id", "fremd", "eve ${bob.keyName}", Content.Text("nie dabei"))
        anna.hold("?$id", "herz", "bob ${bob.keyName}", Content.Reaction("a1", "❤️"))
        // Auch was in der anderen Ablage wartete, erscheint nicht vor dem Beitritt.
        anna.hold("?vouch:$id:bob", "v1", bob.keyName, Content.InGroup(id, "a98", Content.Text("alt aus der anderen Ablage")))
        assertTrue(anna.client.verify("bob", bob.store.identityKeyPair.publicKey.serialize()))
        assertEquals(emptyList(), anna.unreadable(chat))
        // Die alten nehmen neuen nicht den Platz.
        bob.client.sendText(chat, "neu")
        eventually("neu wartet") { anna.store.messages("?$id").any { (it.content as? Content.Text)?.text == "neu" } }
        anna.client.acceptGroup(id)
        assertEquals(listOf("bob" to "neu"), anna.groupTexts(chat))
        val lost = anna.unreadable(chat)
        assertEquals(100, lost.size)
        assertTrue(lost.all { it.content == null && it.sender == null && !it.read && !it.outgoing })
        assertTrue(anna.store.messages("?$id").isEmpty() && anna.store.messages("?vouch:$id:bob").isEmpty())
    }

    @Test
    fun alteNachrichtenMitFraglichemSchluesselVerfallenSichtbar() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        bob.client.sendText("anna", "hallo")
        eventually("hallo") { "hallo" in anna.texts("bob") }
        val chat = anna.client.createGroup("Runde", listOf("bob"))
        val id = chat.substring(1)
        val shelf = "?vouch:$id:bob"
        anna.hold(shelf, "v1", bob.keyName, Content.InGroup(id, "g1", Content.Text("alt"), "Alter Name"))
        anna.hold(shelf, "v2", bob.keyName, Content.InGroup(id, "g2", Content.GroupLeave))
        anna.hold(shelf, "v3", "anderer Schlüssel", Content.InGroup(id, "g3", Content.Text("nie echt")))
        for (n in 1..100) anna.hold(shelf, "w$n", "anderer Schlüssel", Content.InGroup(id, "h$n", Content.Text("nie echt")))
        assertFalse(anna.client.heldIsFull(id, "bob"), "Altes nimmt Neuem nicht den Platz")
        assertTrue(anna.client.verify("bob", bob.store.identityKeyPair.publicKey.serialize()))
        assertEquals(emptyList(), anna.groupTexts(chat))
        assertNull(anna.unreadable(chat).single().sender)
        assertEquals(listOf("anna", "bob"), anna.group(chat)!!.members)
        assertFalse(anna.store.contact("bob")!!.name == "Alter Name")
        assertTrue(anna.store.messages(shelf).isEmpty())
    }

    /** Android hat die App beendet: Nur was gespeichert ist, bleibt. */
    private fun Device.fresh(test: ServerTest) =
        KumpelfunkClient(store, SignalCryptoEngine(store, test.clock), api, images, test.clock, busyRetryMillis = 300)
}

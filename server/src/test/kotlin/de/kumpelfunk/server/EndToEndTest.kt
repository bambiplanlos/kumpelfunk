package de.kumpelfunk.server

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import de.kumpelfunk.core.client.AttachmentUnavailableException
import de.kumpelfunk.core.client.ConnectionState
import de.kumpelfunk.core.client.ContactException
import de.kumpelfunk.core.client.ImageTooLargeException
import de.kumpelfunk.core.client.KumpelfunkClient
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.net.ApiRejected
import de.kumpelfunk.core.net.HttpServerApi
import de.kumpelfunk.core.net.ServerApi
import de.kumpelfunk.core.store.InMemoryImageFiles
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import de.kumpelfunk.core.store.Reactions
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.currentReactions
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.RegisterRequest
import de.kumpelfunk.core.wire.ServerFrame
import de.kumpelfunk.core.wire.SignedKey
import de.kumpelfunk.core.wire.SignedKeysUpload
import java.io.IOException
import java.time.Duration
import java.util.Base64
import kotlin.io.path.isRegularFile
import kotlin.io.path.readBytes
import kotlin.io.path.walk
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory

class EndToEndTest {
    /** Echte Verbindung, in die sich Störungen einbauen lassen. */
    private class FaultyApi(private val real: ServerApi) : ServerApi by real {
        var onIncoming: suspend (ServerFrame) -> ServerFrame? = { it }

        var downloadDelay = 0L

        /** Das Netz ist weg, ohne dass es jemand merkt: Nichts kommt mehr an. */
        var deaf = false
        var onSignedKeys: () -> Unit = {}

        override suspend fun login(username: String, sign: (ByteArray) -> ByteArray) =
            if (offline) throw IOException("offline") else real.login(username, sign)


        override suspend fun uploadSignedKeys(keys: SignedKeysUpload) { onSignedKeys(); real.uploadSignedKeys(keys) }

        var offline = false

        override suspend fun deleteAccount() = if (offline) throw IOException("offline") else real.deleteAccount()

        var afterRegister: () -> Unit = {}
        var onBundle: (KeyBundle) -> KeyBundle = { it }

        override suspend fun register(request: RegisterRequest) = real.register(request).also { afterRegister() }
        override suspend fun keyBundle(username: String) = onBundle(real.keyBundle(username))

        override suspend fun downloadBlob(id: String): ByteArray {
            if (offline) throw IOException("offline")
            delay(downloadDelay)
            return real.downloadBlob(id)
        }

        override suspend fun connect(onOpen: suspend () -> Unit, onFrame: suspend (ServerFrame) -> Unit) =
            real.connect(onOpen) { frame -> if (!deaf) onIncoming(frame)?.let { onFrame(it) } }
    }

    private class Device(test: ServerTest, val name: String) {
        var beforeSave: () -> Unit = {}
        val store = object : InMemoryKumpelfunkStore() {
            override fun saveMessage(message: StoredMessage) { beforeSave(); super.saveMessage(message) }
        }
        val images = InMemoryImageFiles()
        val api = FaultyApi(HttpServerApi(test.http) { "http://localhost" })
        val client = KumpelfunkClient(store, SignalCryptoEngine(store, test.clock), api, images, test.clock, busyRetryMillis = 300)
        private var job: Job? = null

        fun start(scope: CoroutineScope) = apply { job = scope.launch(Dispatchers.Default) { client.run() } }
        suspend fun stop() { job?.cancelAndJoin(); job = null }

        fun received(from: String) = store.messages(from).filter { !it.outgoing }
        fun texts(from: String) = received(from).map { (it.content as? Content.Text)?.text }
        fun sent(to: String) = store.messages(to).filter { it.outgoing }
    }

    private fun e2e(limits: Limits = Limits(), block: suspend ServerTest.(CoroutineScope) -> Unit) = serverTest(limits) {
        coroutineScope {
            block(this)
            coroutineContext[Job]!!.children.forEach { it.cancel() }
        }
    }

    private suspend fun ServerTest.device(name: String, code: String = invite()) =
        Device(this, name).also { it.client.register(code, name) }

    private suspend fun eventually(what: String, condition: () -> Boolean) = withContext(Dispatchers.Default) {
        try {
            withTimeout(10_000) { while (!condition()) delay(20) }
        } catch (_: Exception) {
            error("nicht eingetreten: $what")
        }
    }

    private fun states(messages: List<StoredMessage>) = messages.map { it.state }.toSet()

    @Test
    fun hinUndZurueckMitQuittung() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob")
        anna.client.sendText("bob", "Moin 😁")
        eventually("bob liest") { bob.texts("anna") == listOf<String?>("Moin 😁") }
        eventually("zugestellt") { states(anna.sent("bob")) == setOf(MessageState.DELIVERED) }
        assertFalse(bob.store.contact("anna")!!.verified)
        bob.client.sendText("anna", "Moin Moin")
        eventually("anna liest") { anna.texts("bob") == listOf<String?>("Moin Moin") }
        assertTrue(anna.store.outbox().isEmpty())
    }

    @Test
    fun zwanzigOfflineNachrichtenKommenVollstaendigEinmaligGeordnet() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob")
        anna.stop()
        val texts = List(20) { "Nachricht $it" }
        for (text in texts) anna.client.sendText("bob", text)
        assertEquals(setOf(MessageState.WAITING), states(anna.sent("bob")))
        anna.start(scope)
        eventually("alle da") { bob.texts("anna").size >= 20 }
        eventually("alle zugestellt") { states(anna.sent("bob")) == setOf(MessageState.DELIVERED) }
        assertEquals<List<String?>>(texts, bob.texts("anna"))
    }

    @Test
    fun verloreneAnnahmebestaetigungErzeugtKeinDoppel() = e2e { scope ->
        val anna = device("anna")
        val bob = device("bob").start(scope)
        var dropped = 0
        anna.api.onIncoming = { if (dropped == 0 && it is ServerFrame.Accepted) { dropped++; throw IOException("weg") } else it }
        anna.start(scope)
        anna.client.addContact("bob")
        anna.client.sendText("bob", "einmal")
        eventually("zugestellt") { states(anna.sent("bob")) == setOf(MessageState.DELIVERED) }
        assertEquals(1, dropped)
        assertEquals(listOf<String?>("einmal"), bob.texts("anna"))
    }

    @Test
    fun absturzVorDemSpeichernVerliertNichts() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob")
        var crashes = 1
        bob.beforeSave = { if (crashes-- > 0) throw IOException("Absturz") }
        bob.start(scope)
        anna.client.addContact("bob")
        anna.client.sendText("bob", "bleibt")
        eventually("doch noch da") { bob.texts("anna") == listOf<String?>("bleibt") }
        assertEquals(MessageState.RECEIVED, bob.received("anna").single().state)
    }

    @Test
    fun neuInstallierterKontaktBlockiertBisZurBestaetigung() = e2e { scope ->
        val anna = device("anna").start(scope)
        val oldBob = device("bob").start(scope)
        anna.client.addContact("bob")
        anna.client.sendText("bob", "alt")
        eventually("alt da") { states(anna.sent("bob")) == setOf(MessageState.DELIVERED) }
        val oldKey = anna.store.contact("bob")!!.identityKey!!
        assertTrue(anna.client.verify("bob", oldKey))

        oldBob.stop()
        Accounts(db, clock).revoke("bob")
        val newBob = device("bob").start(scope)
        anna.client.sendText("bob", "eins")
        anna.client.sendText("bob", "zwei")
        eventually("blockiert") { anna.sent("bob").drop(1).all { it.state == MessageState.BLOCKED_KEY_CHANGE } }
        val contact = anna.store.contact("bob")!!
        assertFalse(contact.verified)
        assertNotNull(contact.pendingIdentityKey)
        assertTrue(newBob.received("anna").isEmpty())

        anna.client.confirmNewKey("bob")
        eventually("beide da") { newBob.texts("anna") == listOf<String?>("eins", "zwei") }
        eventually("zugestellt") { states(anna.sent("bob")) == setOf(MessageState.DELIVERED) }
        assertFalse(anna.client.verify("bob", oldKey))
    }

    @Test
    fun neuerKontaktSchreibtZuerst() = e2e { scope ->
        val anna = device("anna").start(scope)
        val oldBob = device("bob").start(scope)
        anna.client.addContact("bob")
        anna.client.sendText("bob", "alt")
        eventually("alt da") { oldBob.texts("anna").size == 1 }
        oldBob.stop()
        Accounts(db, clock).revoke("bob")
        val newBob = device("bob").start(scope)
        newBob.client.addContact("anna")
        newBob.client.sendText("anna", "bin neu")
        eventually("anna liest") { anna.texts("bob") == listOf<String?>("bin neu") }
        anna.client.sendText("bob", "hallo neu")
        eventually("blockiert") { anna.sent("bob").last().state == MessageState.BLOCKED_KEY_CHANGE }
        anna.client.confirmNewKey("bob")
        eventually("bob liest") { newBob.texts("anna") == listOf<String?>("hallo neu") }
        newBob.client.sendText("anna", "und weiter")
        eventually("anna liest weiter") { anna.texts("bob") == listOf<String?>("bin neu", "und weiter") }
    }

    @Test
    fun abgelaufeneNachrichtWirdAlsNichtZugestelltGezeigt() = e2e { scope ->
        val anna = device("anna").start(scope)
        device("bob")
        anna.client.addContact("bob")
        anna.client.sendText("bob", "zu spät")
        eventually("gesendet") { states(anna.sent("bob")) == setOf(MessageState.SENT) }
        anna.stop()
        clock.advance(Duration.ofDays(30))
        cleanup(db, clock.instant())
        anna.start(scope)
        eventually("nicht zugestellt") { states(anna.sent("bob")) == setOf(MessageState.NOT_DELIVERED) }
    }

    @Test
    fun kaputterUmschlagErgibtPlatzhalterUndNaechsterGeht() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob")
        var broken = 1
        bob.api.onIncoming = {
            if (it is ServerFrame.Deliver && broken-- > 0) {
                ServerFrame.Deliver(it.id, it.from, it.fromAccountId, it.type, byteArrayOf(1, 2, 3))
            } else it
        }
        bob.start(scope)
        anna.client.addContact("bob")
        anna.client.sendText("bob", "kaputt")
        anna.client.sendText("bob", "heil")
        eventually("beide da") { bob.received("anna").size == 2 }
        assertEquals(listOf(null, "heil"), bob.texts("anna"))
        assertEquals(MessageState.UNDECRYPTABLE, bob.received("anna").first().state)
    }

    @Test
    fun einmalschluesselWerdenAufgefuellt() = e2e { scope ->
        val anna = user("anna")
        device("bob").start(scope)
        repeat(85) {
            if (it % 25 == 0) clock.advance(Duration.ofMinutes(1))
            keys("bob", anna.token)
        }
        eventually("aufgefüllt") { count("one_time_keys") >= 180 }
    }

    @Test
    fun gesperrtesKontoWirdErkannt() = e2e { scope ->
        val anna = device("anna").start(scope)
        eventually("online") { anna.client.connection.value == ConnectionState.ONLINE }
        Accounts(db, clock).revoke("anna")
        anna.client.sendText("bob", "x")
        anna.stop()
        anna.start(scope)
        eventually("gesperrt") { anna.client.connection.value == ConnectionState.ACCOUNT_REVOKED }
    }

    @Test
    fun abgelaufenerTokenWirdErneuert() = e2e { scope ->
        val anna = device("anna").start(scope)
        device("bob")
        eventually("online") { anna.client.connection.value == ConnectionState.ONLINE }
        clock.advance(Duration.ofHours(25))
        assertEquals("bob", anna.client.addContact("bob").username)
    }

    @Test
    fun kontaktHinzufuegen() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob")
        val bobKey = bob.store.identityKeyPair.publicKey.serialize()
        val wrongKey = anna.store.identityKeyPair.publicKey.serialize()
        assertEquals(ContactException.Reason.UNKNOWN_USER, assertFailsWith<ContactException> { anna.client.addContact("niemand") }.reason)
        assertEquals(ContactException.Reason.INVALID_NAME, assertFailsWith<ContactException> { anna.client.addContact("a b") }.reason)
        assertEquals(ContactException.Reason.OWN_NAME, assertFailsWith<ContactException> { anna.client.addContact("Anna") }.reason)
        assertEquals(ContactException.Reason.KEY_MISMATCH, assertFailsWith<ContactException> { anna.client.addContact("bob", wrongKey) }.reason)
        assertNull(anna.store.contact("bob"))

        assertTrue(anna.client.addContact("Bob", bobKey).verified)
        assertFalse(anna.client.verify("bob", wrongKey))
        assertTrue(anna.store.contact("bob")!!.verified)
        assertContentEquals(bobKey, anna.store.contact("bob")!!.identityKey)
    }

    @Test
    fun verloreneRegistrierungsantwortSperrtNichtAus() = e2e { scope ->
        val anna = Device(this, "anna")
        val code = Accounts(db, clock).createInvite(uses = 2)
        anna.api.afterRegister = { throw IOException("Antwort verloren") }
        assertFailsWith<IOException> { anna.client.register(code, "anna") }
        assertNull(anna.store.username())
        anna.api.afterRegister = {}
        anna.client.register(code, "Anna")
        anna.start(scope)
        eventually("online") { anna.client.connection.value == ConnectionState.ONLINE }
        assertEquals(1, count("accounts"))
        device("bob", code)
    }

    @Test
    fun fremderKannRegistrierungNichtUebernehmen() = e2e { _ ->
        val code = invite()
        Device(this, "anna").client.register(code, "anna")
        val error = assertFailsWith<ApiRejected> { Device(this, "anna").client.register(code, "anna") }
        assertEquals(403, error.status)
    }

    @Test
    fun scanDesNeuenHandysUebernimmtDenSchluessel() = e2e { scope ->
        val anna = device("anna").start(scope)
        device("bob")
        anna.client.addContact("bob")
        Accounts(db, clock).revoke("bob")
        val newBob = device("bob")
        val eve = device("eve")
        fun key(device: Device) = device.store.identityKeyPair.publicKey.serialize()
        assertFalse(anna.client.verifyScan("bob", key(eve)))
        assertFalse(anna.store.contact("bob")!!.verified)
        assertTrue(anna.client.verifyScan("bob", key(newBob)))
        val contact = anna.store.contact("bob")!!
        assertTrue(contact.verified)
        assertNull(contact.pendingIdentityKey)
        newBob.start(scope)
        anna.client.sendText("bob", "da bist du ja")
        eventually("kommt an") { newBob.texts("anna") == listOf<String?>("da bist du ja") }
    }

    @Test
    fun hinzufuegenPerScanErkenntNeuesHandy() = e2e { scope ->
        val anna = device("anna").start(scope)
        device("bob")
        anna.client.addContact("bob")
        Accounts(db, clock).revoke("bob")
        val newBob = device("bob")
        assertTrue(anna.client.addContact("bob", newBob.store.identityKeyPair.publicKey.serialize()).verified)
    }

    @Test
    fun kaputtesSchluesselpaketHaeltAndereChatsNichtAuf() = e2e { scope ->
        val anna = device("anna")
        device("eve")
        val bob = device("bob").start(scope)
        anna.api.onBundle = {
            if (it.accountId != bob.store.accountId()) KeyBundle(
                it.accountId, it.identityKey, it.registrationId,
                SignedKey(it.signedPreKey.id, it.signedPreKey.publicKey, ByteArray(64)), it.kyberPreKey, it.oneTimeKey,
            ) else it
        }
        anna.client.sendText("eve", "geht nicht")
        anna.client.sendText("bob", "geht")
        anna.start(scope)
        eventually("bob liest") { bob.texts("anna") == listOf<String?>("geht") }
        assertEquals(setOf(MessageState.NOT_DELIVERED), states(anna.sent("eve")))
    }

    @Test
    fun ueberlasteterServerVerzoegertNurUndHaeltDieReihenfolge() = e2e(Limits(waitingPerRecipient = 3)) { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob")
        anna.client.addContact("bob")
        val texts = List(12) { "n$it" }
        for (text in texts) anna.client.sendText("bob", text)
        eventually("drei angenommen") { count("envelopes") == 3 }
        delay(700)
        assertEquals(3, count("envelopes"))
        assertTrue(states(anna.sent("bob")).containsAll(setOf(MessageState.SENT, MessageState.WAITING)))
        assertEquals(2, states(anna.sent("bob")).size)
        bob.start(scope)
        eventually("alle da") { bob.texts("anna").size == 12 }
        assertEquals<List<String?>>(texts, bob.texts("anna"))
    }

    @Test
    fun blockierenUndAufheben() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob")
        anna.client.sendText("bob", "eins")
        eventually("eins da") { bob.texts("anna").size == 1 }
        bob.client.setBlocked("anna", true)
        assertTrue(bob.store.contact("anna")!!.blocked)
        assertFailsWith<IllegalArgumentException> { bob.client.sendText("anna", "x") }
        anna.client.sendText("bob", "zwei")
        eventually("sieht nur gesendet") { anna.sent("bob").last().state == MessageState.SENT }
        bob.client.setBlocked("anna", false)
        anna.client.sendText("bob", "drei")
        eventually("drei da") { bob.texts("anna") == listOf<String?>("eins", "drei") }
    }

    @Test
    fun blockierterMitNeuemKontoBleibtBlockiert() = e2e { scope ->
        device("anna")
        val bob = device("bob").start(scope)
        bob.client.addContact("anna")
        bob.client.setBlocked("anna", true)
        Accounts(db, clock).revoke("anna")
        val newAnna = device("anna").start(scope)
        newAnna.client.addContact("bob")
        newAnna.client.sendText("bob", "hier bin ich wieder")
        eventually("verworfen") { count("blocks") == 1 && count("envelopes") == 0 }
        delay(300)
        assertTrue(bob.received("anna").isEmpty())
        assertEquals(MessageState.SENT, newAnna.sent("bob").single().state)
    }

    @Test
    fun kontoLoeschenLeertServerUndHandy() = e2e { scope ->
        val anna = device("anna").start(scope)
        device("bob")
        anna.client.addContact("bob")
        anna.client.sendImage("bob", byteArrayOf(1, 2), 1, 1)
        eventually("gesendet") { states(anna.sent("bob")) == setOf(MessageState.SENT) }
        val message = anna.sent("bob").single()
        anna.stop()
        anna.client.deleteAccount()
        assertEquals(1, count("accounts"))
        assertEquals(0, count("envelopes"))
        assertNull(anna.store.username())
        assertNull(anna.store.contact("bob"))
        assertTrue(anna.store.messages("bob").isEmpty())
        assertFailsWith<AttachmentUnavailableException> { anna.client.loadAttachment(message) }
        anna.client.register(invite(), "anna")
        assertEquals("anna", anna.store.username())
    }

    @Test
    fun kontoLoeschenOhneNetzLaesstAllesWieEsWar() = e2e { _ ->
        val anna = device("anna")
        device("bob")
        anna.client.addContact("bob")
        anna.api.offline = true
        assertFailsWith<IOException> { anna.client.deleteAccount() }
        assertEquals("anna", anna.store.username())
        assertNotNull(anna.store.contact("bob"))
        assertEquals(2, count("accounts"))
    }

    @Test
    fun erneutSendenStelltEinmalZu() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob")
        anna.client.addContact("bob")
        anna.client.sendText("bob", "zweiter Anlauf")
        anna.client.sendImage("bob", byteArrayOf(5), 1, 1)
        eventually("gesendet") { states(anna.sent("bob")) == setOf(MessageState.SENT) }
        anna.stop()
        clock.advance(Duration.ofDays(30))
        cleanup(db, clock.instant())
        dir.resolve("blobs").toFile().listFiles()!!.forEach { it.delete() }
        anna.start(scope)
        eventually("abgelaufen") { states(anna.sent("bob")) == setOf(MessageState.NOT_DELIVERED) }
        bob.start(scope)
        for (message in anna.sent("bob")) { anna.client.resend(message.id); anna.client.resend(message.id) }
        eventually("zugestellt") { states(anna.sent("bob")) == setOf(MessageState.DELIVERED) }
        assertEquals(2, bob.received("anna").size)
        assertContentEquals(byteArrayOf(5), bob.client.loadAttachment(bob.received("anna")[1]))
    }

    @Test
    fun chatLoeschenBehaeltDenKontakt() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob")
        anna.client.sendImage("bob", byteArrayOf(5), 1, 1)
        eventually("da") { bob.received("anna").size == 1 }
        val message = anna.sent("bob").single()
        anna.client.deleteChat("bob")
        assertTrue(anna.store.messages("bob").isEmpty())
        assertFailsWith<AttachmentUnavailableException> { anna.client.loadAttachment(message) }
        anna.client.sendText("bob", "geht weiter")
        eventually("geht weiter") { bob.texts("anna").last() == "geht weiter" }
    }

    @Test
    fun schluesselWerdenNach30TagenErneuertAuchWennEsErstScheitert() = e2e { scope ->
        val bob = device("bob")
        fun serverKey() = db.tx { query("SELECT signed_id FROM accounts WHERE username = 'bob'") { it.getInt(1) }.single() }
        val first = serverKey()
        bob.start(scope)
        eventually("online") { bob.client.connection.value == ConnectionState.ONLINE }
        delay(300)
        assertEquals(first, serverKey())
        bob.stop()
        clock.advance(Duration.ofDays(31))
        var failures = 1
        bob.api.onSignedKeys = { if (failures-- > 0) throw IOException("weg") }
        bob.start(scope)
        eventually("erneuert") { serverKey() != first }
        val anna = device("anna").start(scope)
        anna.client.addContact("bob")
        anna.client.sendText("bob", "mit neuem Schlüssel")
        eventually("lesbar") { bob.texts("anna") == listOf<String?>("mit neuem Schlüssel") }
    }

    @Test
    fun einmalAbholenHoltAllesUndTrenntSich() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob")
        anna.client.addContact("bob")
        anna.client.sendText("bob", "eins")
        anna.client.sendImage("bob", ByteArray(300_000) { 7 }, 1, 1)
        eventually("gesendet") { states(anna.sent("bob")) == setOf(MessageState.SENT) }
        bob.client.sendText("anna", "wartete im Postausgang")
        bob.api.downloadDelay = 800
        assertTrue(bob.client.fetchOnce(10.seconds, idleMillis = 500))
        assertEquals(listOf("eins", null), bob.texts("anna"))
        bob.api.offline = true
        assertEquals(300_000, bob.client.loadAttachment(bob.received("anna")[1]).size)
        assertEquals(ConnectionState.OFFLINE, bob.client.connection.value)
        eventually("auch gesendet") { anna.texts("bob") == listOf<String?>("wartete im Postausgang") }
    }

    @Test
    fun abholenOhneNetzMeldetFehlschlag() = e2e { _ ->
        val bob = device("bob")
        bob.api.offline = true
        assertFalse(bob.client.fetchOnce(5.seconds))
        assertEquals(ConnectionState.OFFLINE, bob.client.connection.value)
    }

    @Test
    fun weckenUndOeffnenZugleichErgibtKeineDoppeltenUndHaeltNichtAuf() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob")
        anna.client.addContact("bob")
        repeat(10) { anna.client.sendText("bob", "n$it") }
        eventually("gesendet") { states(anna.sent("bob")) == setOf(MessageState.SENT) }
        val fetch = scope.async(Dispatchers.Default) { bob.client.fetchOnce(20.seconds, idleMillis = 15_000) }
        delay(50)
        bob.start(scope)
        eventually("alle da") { bob.received("anna").size == 10 }
        assertTrue(withTimeout(5_000) { fetch.await() })
        eventually("online") { bob.client.connection.value == ConnectionState.ONLINE }
        assertTrue(bob.client.fetchOnce(5.seconds, idleMillis = 200), "App ist schon offen")
        anna.client.sendText("bob", "später")
        eventually("weiter verbunden") { bob.received("anna").size == 11 }
        assertEquals(11, bob.texts("anna").toSet().size)
    }

    @Test
    fun pushTokenLandetBeimServer() = e2e { _ ->
        val bob = device("bob")
        bob.client.setPushToken("geraet-1")
        assertEquals(1, count("push_tokens"))
        bob.client.setPushToken(null)
        assertEquals(0, count("push_tokens"))
    }

    @Test
    fun weckenBeiToterVerbindungHoltTrotzdemAb() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob")
        eventually("online") { bob.client.connection.value == ConnectionState.ONLINE }
        delay(300)
        bob.api.deaf = true
        anna.client.sendText("bob", "ins Leere")
        delay(500)
        assertTrue(bob.received("anna").isEmpty())
        bob.api.deaf = false // Neue Verbindungen gehen wieder, die alte hat die Nachricht verschluckt.
        assertTrue(bob.client.fetchOnce(10.seconds))
        assertEquals(listOf<String?>("ins Leere"), bob.texts("anna"))
    }

    @Test
    fun weckenOhneDassEtwasAnkommtIstEinFehlschlag() = e2e { scope ->
        val bob = device("bob")
        bob.api.deaf = true
        assertFalse(bob.client.fetchOnce(2.seconds), "Verbindung steht, aber es kommt nichts an")
        bob.api.offline = true
        bob.start(scope)
        delay(300)
        assertFalse(bob.client.fetchOnce(1.seconds), "App offen, aber ohne Netz")
    }

    @Test
    fun abholenWaehrendDieAppGeradeGeschlossenWird() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob")
        eventually("online") { bob.client.connection.value == ConnectionState.ONLINE }
        bob.api.deaf = true
        anna.client.sendText("bob", "hallo")
        delay(300)
        val fetch = scope.async(Dispatchers.Default) { bob.client.fetchOnce(10.seconds) }
        delay(20)
        bob.stop()
        bob.api.deaf = false
        assertTrue(fetch.await())
        assertEquals(1, bob.received("anna").size)
    }

    @Test
    fun abbrechenVorDemStartLaesstDieVerbindungNichtGesperrt() = e2e { scope ->
        val bob = device("bob")
        repeat(40) {
            val fetch = scope.launch(Dispatchers.Default) { bob.client.fetchOnce(5.seconds) }
            if (it % 2 == 0) Thread.yield()
            bob.start(scope)
            fetch.cancel()
            bob.stop()
        }
        bob.start(scope)
        eventually("online") { bob.client.connection.value == ConnectionState.ONLINE }
    }

    @Test
    fun stillerKontaktNachEinemMonatHaeltNichtsAuf() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob")
        val eve = device("eve").start(scope)
        anna.client.addContact("bob")
        anna.client.addContact("eve")
        anna.stop(); eve.stop()
        clock.advance(Duration.ofDays(31))
        anna.start(scope); eve.start(scope)
        anna.client.sendText("bob", "lange nicht gehört")
        anna.client.sendText("eve", "du auch")
        eventually("eve liest") { eve.texts("anna") == listOf<String?>("du auch") }
        bob.start(scope)
        eventually("bob liest") { bob.texts("anna") == listOf<String?>("lange nicht gehört") }
    }

    @Test
    fun unerwarteterFehlerInEinemChatHaeltAndereNichtAuf() = e2e { scope ->
        val anna = device("anna")
        device("eve")
        val bob = device("bob").start(scope)
        anna.api.onBundle = { if (it.accountId == bob.store.accountId()) it else error("kaputt") }
        anna.client.sendText("eve", "klemmt")
        anna.client.sendText("bob", "geht")
        anna.start(scope)
        eventually("bob liest") { bob.texts("anna") == listOf<String?>("geht") }
        assertEquals(setOf(MessageState.WAITING), states(anna.sent("eve")))
    }

    @Test
    fun chatLoeschenWaehrendDesSendensBlockiertIhnNicht() = e2e { scope ->
        val anna = device("anna")
        val bob = device("bob").start(scope)
        var hold = true
        anna.api.onIncoming = { while (hold && it is ServerFrame.Accepted) delay(20); it }
        anna.start(scope)
        anna.client.addContact("bob")
        anna.client.sendText("bob", "eins")
        eventually("eins da") { bob.texts("anna").size == 1 }
        anna.client.deleteChat("bob")
        hold = false
        delay(200)
        anna.client.sendText("bob", "zwei")
        eventually("zwei da") { bob.texts("anna") == listOf<String?>("eins", "zwei") }
    }

    @Test
    fun blockierterNameDerWiederVerschwindetStoertNicht() = e2e { scope ->
        device("anna")
        val bob = device("bob").start(scope)
        bob.client.addContact("anna")
        bob.client.setBlocked("anna", true)
        bob.stop()
        Accounts(db, clock).revoke("anna")
        val newAnna = device("anna").start(scope)
        newAnna.client.addContact("bob")
        newAnna.client.sendText("bob", "hallo")
        eventually("liegt bereit") { count("envelopes") == 1 }
        newAnna.stop()
        Accounts(db, clock).revoke("anna")
        assertTrue(bob.client.fetchOnce(5.seconds))
        assertEquals(0, count("envelopes"))
        assertTrue(bob.received("anna").isEmpty())
    }

    @Test
    fun unterbrocheneKontoloeschungLaesstSichBeenden() = e2e { _ ->
        val anna = device("anna")
        Accounts(db, clock).revoke("anna") // Der Server hat schon gelöscht, das Handy weiß es noch nicht.
        anna.client.deleteAccount()
        assertNull(anna.store.username())
    }

    @Test
    fun serverMeldetFehlendeWeckKennung() = e2e { _ ->
        val bob = device("bob")
        bob.client.fetchOnce(5.seconds)
        assertEquals(false, bob.client.pushRegistered.value)
        bob.client.setPushToken("t")
        bob.client.fetchOnce(5.seconds)
        assertEquals(true, bob.client.pushRegistered.value)
    }

    @Test
    fun textgrenzen() = e2e { _ ->
        val anna = device("anna")
        assertFailsWith<IllegalArgumentException> { anna.client.sendText("bob", "  ") }
        assertFailsWith<IllegalArgumentException> { anna.client.sendText("bob", "x".repeat(10_001)) }
        anna.client.sendText("bob", "😁".repeat(5_000))
    }

    @Test
    fun laengsterTextPasstInEinenUmschlag() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob")
        for (text in listOf("€".repeat(10_000), "\u0001".repeat(10_000))) anna.client.sendText("bob", text)
        eventually("kommt an") { bob.texts("anna") == listOf<String?>("€".repeat(10_000), "\u0001".repeat(10_000)) }
    }

    private fun blobs(test: ServerTest) = test.dir.resolve("blobs").toFile().list()!!.size

    @Test
    fun bildKommtBytegleichAnUndVerschwindetVomServer() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob")
        anna.client.addContact("bob")
        val jpeg = Random(7).nextBytes(500_000)
        anna.client.sendImage("bob", jpeg, 2048, 1536)
        eventually("gesendet") { states(anna.sent("bob")) == setOf(MessageState.SENT) }
        assertEquals(1, blobs(this))
        val stored = dir.resolve("blobs").toFile().listFiles()!!.single().readBytes()
        assertFalse(String(jpeg.copyOf(64), Charsets.ISO_8859_1) in String(stored, Charsets.ISO_8859_1))

        bob.start(scope)
        eventually("vom Server gelöscht") { blobs(this) == 0 }
        val message = bob.received("anna").single()
        val image = message.content as Content.Image
        assertEquals(listOf(500_000, 2048, 1536), listOf(image.size, image.width, image.height))
        assertContentEquals(jpeg, bob.client.loadAttachment(message))
        assertContentEquals(jpeg, anna.client.loadAttachment(anna.sent("bob").single()))
    }

    @Test
    fun spracheKommtBytegleichAnUndVerschwindetVomServer() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob")
        anna.client.addContact("bob")
        val audio = Random(8).nextBytes(60_000)
        anna.client.sendVoice("bob", audio, 12_300)
        eventually("gesendet") { states(anna.sent("bob")) == setOf(MessageState.SENT) }
        val stored = dir.resolve("blobs").toFile().listFiles()!!.single().readBytes()
        assertFalse(String(audio.copyOf(64), Charsets.ISO_8859_1) in String(stored, Charsets.ISO_8859_1))

        bob.start(scope)
        eventually("vom Server gelöscht") { blobs(this) == 0 }
        val message = bob.received("anna").single()
        assertEquals(12_300, (message.content as Content.Voice).durationMillis)
        assertContentEquals(audio, bob.client.loadAttachment(message))
        assertContentEquals(audio, anna.client.loadAttachment(anna.sent("bob").single()))
    }

    @Test
    fun abgelaufeneSpracheLaesstSichErneutSenden() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob")
        anna.client.addContact("bob")
        anna.client.sendVoice("bob", byteArrayOf(5, 6), 900)
        eventually("gesendet") { states(anna.sent("bob")) == setOf(MessageState.SENT) }
        anna.stop()
        clock.advance(Duration.ofDays(30))
        cleanup(db, clock.instant())
        dir.resolve("blobs").toFile().listFiles()!!.forEach { it.delete() }
        anna.start(scope)
        eventually("abgelaufen") { states(anna.sent("bob")) == setOf(MessageState.NOT_DELIVERED) }
        bob.start(scope)
        anna.client.resend(anna.sent("bob").single().id)
        eventually("zugestellt") { states(anna.sent("bob")) == setOf(MessageState.DELIVERED) }
        assertEquals(900, (bob.received("anna").single().content as Content.Voice).durationMillis)
        assertContentEquals(byteArrayOf(5, 6), bob.client.loadAttachment(bob.received("anna").single()))
    }

    @Test
    fun leereAufnahmeWirdAbgelehnt() = e2e { _ ->
        val anna = device("anna")
        assertFailsWith<IllegalArgumentException> { anna.client.sendVoice("bob", ByteArray(0), 500) }
        assertTrue(anna.sent("bob").isEmpty())
    }

    @Test
    fun selbstloeschendeNachrichtenVerschwindenBeiBeiden() = e2e { scope ->
        val day = 86_400
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob")
        anna.client.sendText("bob", "bleibt")
        anna.client.setTimer("bob", day)
        anna.client.setTimer("bob", day)
        anna.client.sendText("bob", "vergeht")
        anna.client.sendImage("bob", byteArrayOf(5), 1, 1)
        anna.client.sendVoice("bob", byteArrayOf(6), 900)
        eventually("alles da") { bob.received("anna").size == 5 }
        eventually("zugestellt") { states(anna.sent("bob")) == setOf(MessageState.DELIVERED) }
        eventually("Dateien geladen") { blobs(this) == 0 }
        assertEquals(day, bob.store.contact("anna")!!.timer)
        val files = anna.sent("bob").takeLast(2) to bob.received("anna").takeLast(2)
        anna.stop()
        bob.stop()

        clock.advance(Duration.ofDays(1).minusSeconds(1))
        anna.client.deleteExpired()
        assertEquals(5, anna.sent("bob").size)
        clock.advance(Duration.ofSeconds(1))
        anna.client.deleteExpired()
        bob.client.deleteExpired()
        assertEquals(listOf(Content.Text("bleibt"), Content.Timer(day)), anna.sent("bob").map { it.content })
        assertEquals(5, bob.received("anna").size, "ungelesen darf nichts verschwinden")
        for (file in files.first) assertFailsWith<AttachmentUnavailableException> { anna.client.loadAttachment(file) }

        bob.client.markRead("anna")
        clock.advance(Duration.ofHours(12))
        bob.client.markRead("anna")
        clock.advance(Duration.ofHours(12))
        bob.client.deleteExpired()
        assertEquals(listOf(Content.Text("bleibt"), Content.Timer(day)), bob.received("anna").map { it.content })
        for (file in files.second) assertFailsWith<AttachmentUnavailableException> { bob.client.loadAttachment(file) }
    }

    @Test
    fun ausschaltenGiltFuerBeideUndUngesendetesBleibt() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob")
        anna.client.setTimer("bob", 60)
        eventually("an") { bob.store.contact("anna")?.timer == 60 }
        anna.stop()
        anna.client.sendText("bob", "wartet noch")
        clock.advance(Duration.ofMinutes(2))
        anna.client.deleteExpired()
        assertEquals(2, anna.sent("bob").size)
        bob.client.setTimer("anna", null)
        anna.start(scope)
        eventually("aus") { anna.store.contact("bob")!!.timer == null }
        eventually("angekommen") { bob.texts("anna").last() == "wartet noch" }
        anna.client.sendText("bob", "dauerhaft")
        eventually("zugestellt") { anna.sent("bob").last().state == MessageState.DELIVERED }
        assertNull(anna.sent("bob").last().expiresAt)
    }

    private fun Device.reactions(chat: String) = currentReactions(store.reactions(chat))

    @Test
    fun reaktionenErsetzenUndZuruecknehmen() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob")
        val id = anna.client.sendText("bob", "Moin")
        eventually("da") { bob.texts("anna").size == 1 }
        bob.client.react("anna", id, "👍")
        eventually("Reaktion da") { anna.reactions("bob") == mapOf(id to Reactions(other = "👍")) }
        assertEquals(Reactions(own = "👍"), bob.reactions("anna")[id])
        assertFalse(anna.store.reactions("bob").single().read, "meldet sich beim Verfasser")
        assertEquals(1, anna.store.messages("bob").size, "steht nicht als Nachricht im Verlauf")

        bob.client.react("anna", id, "❤️")
        anna.client.react("bob", id, "😂")
        eventually("ersetzt") { anna.reactions("bob")[id] == Reactions("😂", "❤️") }
        assertEquals(1, anna.store.reactions("bob").count { !it.read && !it.outgoing })
        eventually("bei bob") { bob.reactions("anna")[id] == Reactions("❤️", "😂") }
        assertTrue(bob.store.reactions("anna").all { it.read }, "auf fremde Nachrichten meldet sich nichts")

        bob.client.react("anna", id, "❤️")
        eventually("zurückgenommen") { anna.reactions("bob")[id] == Reactions(own = "😂") }
        assertTrue(anna.store.reactions("bob").all { it.read })
        assertFailsWith<IllegalArgumentException> { bob.client.react("anna", id, "🍕") }
    }

    @Test
    fun antwortVerweistAufDieNachricht() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob")
        val id = anna.client.sendText("bob", "Kommst du?")
        eventually("da") { bob.texts("anna").size == 1 }
        bob.client.sendText("anna", "Ja", id)
        bob.client.sendImage("anna", byteArrayOf(1), 1, 1, id)
        bob.client.sendVoice("anna", byteArrayOf(2), 900, id)
        eventually("Antworten da") { anna.received("bob").size == 3 }
        assertEquals(setOf<String?>(id), anna.received("bob").map { it.content?.replyTo }.toSet())
        assertEquals(id, anna.store.outgoing(id)!!.id)
    }

    @Test
    fun geloeschteNachrichtNimmtReaktionenMitUndHaeltNichtsAuf() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob")
        anna.client.setTimer("bob", 60)
        val id = anna.client.sendText("bob", "vergeht")
        eventually("da") { bob.texts("anna").contains("vergeht") }
        eventually("zugestellt") { states(anna.sent("bob")) == setOf(MessageState.DELIVERED) }
        anna.client.react("bob", id, "🙏")
        eventually("Reaktion da") { bob.reactions("anna")[id]?.other == "🙏" }
        bob.client.markRead("anna")
        bob.stop()
        bob.client.react("anna", id, "👍")
        assertEquals(1, bob.store.outbox().size)
        clock.advance(Duration.ofMinutes(2))
        bob.client.deleteExpired()
        anna.client.deleteExpired()
        assertTrue(bob.store.reactions("anna").isEmpty() && anna.store.reactions("bob").isEmpty())
        assertTrue(bob.store.outbox().isEmpty())
        bob.client.sendText("anna", "geht weiter")
        bob.start(scope)
        eventually("nicht aufgehalten") { anna.texts("bob").contains("geht weiter") }
    }

    @Test
    fun ungueltigeReaktionWirdVerworfen() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob")
        val id = anna.client.sendText("bob", "Moin")
        eventually("da") { bob.texts("anna").size == 1 }
        for ((key, reaction) in listOf("r1" to Content.Reaction(id, "Kauf jetzt!"), "r2" to Content.Reaction("gibt es nicht", "👍"))) {
            bob.store.saveMessage(StoredMessage(key, "anna", true, reaction, MessageState.WAITING, 1, true))
            bob.store.putOutbox(OutboxItem(key, "anna", null))
        }
        bob.client.sendText("anna", "danach")
        eventually("danach") { anna.texts("bob") == listOf<String?>("danach") }
        assertTrue(anna.reactions("bob").isEmpty())
        assertTrue(anna.store.reactions("bob").all { it.read && it.content == Content.Reaction("", null) })
    }

    @Test
    fun gleichzeitigesLadenVerliertDasBildNicht() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob")
        anna.client.addContact("bob")
        anna.client.sendImage("bob", byteArrayOf(1, 2), 1, 1)
        bob.api.downloadDelay = 200
        bob.start(scope)
        eventually("Nachricht da") { bob.received("anna").size == 1 }
        val message = bob.received("anna").single()
        val results = List(4) { n ->
            scope.async(Dispatchers.Default) { delay(n * 100L); bob.client.loadAttachment(message) }
        }.awaitAll()
        for (result in results) assertContentEquals(byteArrayOf(1, 2), result)
    }

    @Test
    fun zuGrossesBildWirdVorDemSendenAbgelehnt() = e2e { _ ->
        val anna = device("anna")
        assertFailsWith<ImageTooLargeException> { anna.client.sendImage("bob", ByteArray(10 * 1024 * 1024 + 1), 1, 1) }
        assertTrue(anna.sent("bob").isEmpty())
    }

    @Test
    fun bildOhneNetzWirdNachgeholtUndHaeltDieReihenfolge() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob")
        anna.stop()
        anna.client.sendText("bob", "vorher")
        anna.client.sendImage("bob", byteArrayOf(1, 2, 3), 1, 1)
        anna.client.sendText("bob", "nachher")
        anna.start(scope)
        eventually("alles da") { bob.received("anna").size == 3 }
        assertEquals(listOf("vorher", null, "nachher"), bob.texts("anna"))
        assertContentEquals(byteArrayOf(1, 2, 3), bob.client.loadAttachment(bob.received("anna")[1]))
    }

    @Test
    fun abgelaufenesBildBleibtAlsNachricht() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob")
        anna.client.addContact("bob")
        anna.client.sendImage("bob", byteArrayOf(1), 1, 1)
        eventually("gesendet") { states(anna.sent("bob")) == setOf(MessageState.SENT) }
        dir.resolve("blobs").toFile().listFiles()!!.forEach { it.delete() }
        bob.start(scope)
        eventually("Nachricht da") { bob.received("anna").size == 1 }
        assertFailsWith<AttachmentUnavailableException> { bob.client.loadAttachment(bob.received("anna").single()) }
    }

    @Test
    fun boeseBildkennungLoestKeineFremdeAnfrageAus() = e2e { scope ->
        val bob = device("bob").start(scope)
        val evil = Content.Image("../keys/bob", ByteArray(32), ByteArray(32), 1, 1, 1)
        val message = StoredMessage("x", "anna", false, evil, MessageState.RECEIVED, 0, true)
        assertFailsWith<AttachmentUnavailableException> { bob.client.loadAttachment(message) }
        assertEquals(100, count("one_time_keys"))
    }

    @Test
    fun blockiertesBildWirdNachBestaetigungNeuHochgeladen() = e2e { scope ->
        val anna = device("anna").start(scope)
        device("bob")
        anna.client.addContact("bob")
        Accounts(db, clock).revoke("bob")
        val newBob = device("bob").start(scope)
        anna.client.sendImage("bob", byteArrayOf(4, 5), 1, 1)
        eventually("blockiert") { states(anna.sent("bob")) == setOf(MessageState.BLOCKED_KEY_CHANGE) }
        dir.resolve("blobs").toFile().listFiles()!!.forEach { it.delete() }
        anna.client.confirmNewKey("bob")
        eventually("da") { newBob.received("anna").size == 1 }
        assertContentEquals(byteArrayOf(4, 5), newBob.client.loadAttachment(newBob.received("anna").single()))
    }

    @Test
    fun serverKenntKeinenKlartext() = e2e { scope ->
        val probe = "KLARTEXT-PROBE-7431"
        val logs = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
        root.addAppender(logs)
        try {
            val anna = device("anna").start(scope)
            val bob = device("bob")
            anna.client.addContact("bob")
            anna.client.sendText("bob", probe)
            eventually("liegt auf dem Server") { count("envelopes") == 1 }
            val searched = listOf(probe, Base64.getEncoder().encodeToString(probe.toByteArray()).dropLast(4))
            val files = dir.walk().filter { it.isRegularFile() }.toList()
            assertTrue(files.any { it.fileName.toString() == "kumpelfunk.db" })
            for (file in files) {
                val content = String(file.readBytes(), Charsets.ISO_8859_1)
                for (text in searched) assertFalse(text in content, "Klartext in ${file.fileName}")
            }
            bob.start(scope)
            eventually("bob liest") { bob.texts("anna") == listOf<String?>(probe) }
            val log = logs.list.joinToString("\n") { it.formattedMessage }
            for (text in searched + listOf("anna", "bob")) assertFalse(text in log, "im Protokoll: $text")
        } finally {
            root.detachAppender(logs)
        }
    }
}

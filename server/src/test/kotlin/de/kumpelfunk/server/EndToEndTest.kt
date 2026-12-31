package de.kumpelfunk.server

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import de.kumpelfunk.core.backup.BackupCode
import de.kumpelfunk.core.call.CallSignal
import de.kumpelfunk.core.call.EndReason
import de.kumpelfunk.core.call.IncomingSignal
import de.kumpelfunk.core.backup.BackupUnreadableException
import de.kumpelfunk.core.backup.Backups
import de.kumpelfunk.core.client.AttachmentLoads
import de.kumpelfunk.core.client.AttachmentUnavailableException
import de.kumpelfunk.core.client.ConnectionState
import de.kumpelfunk.core.client.ContactException
import de.kumpelfunk.core.client.ImageTooLargeException
import de.kumpelfunk.core.client.KumpelfunkClient
import de.kumpelfunk.core.client.InviteLimitException
import de.kumpelfunk.core.client.NoInvitationException
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.ContactCode
import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.net.ApiRejected
import de.kumpelfunk.core.net.HttpServerApi
import de.kumpelfunk.core.net.ServerApi
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.InMemoryImageFiles
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import de.kumpelfunk.core.store.Reactions
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.currentReactions
import de.kumpelfunk.core.store.title
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ErrorCodes
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.KeyUpload
import de.kumpelfunk.core.wire.RegisterRequest
import de.kumpelfunk.core.wire.RestoreRequest
import de.kumpelfunk.core.wire.ServerFrame
import de.kumpelfunk.core.wire.SignedKey
import de.kumpelfunk.core.wire.SignedKeysUpload
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import java.io.IOException
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import de.kumpelfunk.core.media.UncleanVideoException
import de.kumpelfunk.core.client.VideoTooLargeException

class EndToEndTest {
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
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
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
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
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
        var delivered = 0
        bob.api.onIncoming = {
            if (it is ServerFrame.Deliver && ++delivered == 2) {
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
        Accounts(db, clock, NameHash.load(dir)).revoke("anna")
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
        val code = Accounts(db, clock, NameHash.load(dir)).createInvite(uses = 2)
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
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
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
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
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
        Accounts(db, clock, NameHash.load(dir)).revoke("anna")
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
        // Den alten Namen bekommt niemand mehr, bis der Betreiber ihn freigibt.
        val accounts = Accounts(db, clock, NameHash.load(dir))
        assertEquals(ErrorCodes.NAME_TAKEN, assertFailsWith<ApiRejected> { anna.client.register(invite(), "anna") }.code)
        assertEquals(1, count("retired_names"))
        assertTrue(accounts.free("anna"))
        assertFalse(accounts.free("anna"))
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
    fun beimHochladenGeloeschtesKommtNichtWieder() = e2e { scope ->
        val anna = device("anna").start(scope)
        device("bob")
        anna.client.addContact("bob")
        anna.api.duringUpload = { anna.client.deleteChat("bob") }
        anna.client.sendImage("bob", byteArrayOf(5), 1, 1)
        eventually("gelöscht") { anna.sent("bob").isEmpty() }
        // Danach kommt noch eine Nachricht durch, also ist das Hochladen ganz abgeschlossen.
        anna.api.duringUpload = {}
        anna.client.sendText("bob", "danach")
        eventually("gesendet") { anna.sent("bob").any { it.content is Content.Text && it.state == MessageState.SENT } }
        assertEquals(1, anna.sent("bob").size)
    }

    /** Verschickt ein Bild an [to] und greift beim Hochladen einmal mit [then] ein. Kehrt zurück, wenn alles davon erledigt ist. */
    private suspend fun ServerTest.whileUploading(anna: Device, to: String, then: () -> Unit) {
        anna.api.duringUpload = { anna.api.duringUpload = {}; then() }
        val uploads = anna.api.uploads
        anna.client.sendImage(to, byteArrayOf(5), 1, 1)
        eventually("hochgeladen") { anna.api.uploads == uploads + 1 }
        // Kommt danach noch etwas durch, ist das Hochladen ganz abgeschlossen.
        val id = anna.client.sendText("uwe", "danach")
        eventually("gesendet") { anna.store.outgoing(id)?.state in setOf(MessageState.SENT, MessageState.DELIVERED) }
    }

    @Test
    fun beimHochladenGeloeschtesVerschwindetVomServer() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob", "uwe")
        val group = anna.client.createGroup("Runde", listOf("bob", "uwe"))
        eventually("Gruppe") { bob.group(group) != null && anna.store.outbox().isEmpty() }
        bob.stop()
        val ways = mapOf<String, Pair<String, () -> Unit>>(
            "Chat gelöscht" to ("bob" to { anna.client.deleteChat("bob") }),
            "gleich nach dem Hochladen gelöscht" to ("bob" to { anna.afterTransaction = { anna.client.deleteChat("bob") } }),
            "Gruppenchat gelöscht" to (group to { anna.client.deleteChat(group) }),
            "in der Gruppe abgelaufen" to (group to { anna.store.deleteMessage(anna.store.messages(group).last()) }),
            "Geheimcode vergessen" to ("bob" to { anna.client.setHidden("bob", true); anna.client.deleteHidden() }),
        )
        for ((name, way) in ways) {
            whileUploading(anna, way.first, way.second)
            assertEquals(0, blobs(this), name)
            assertTrue(anna.store.messages(way.first).none { it.content is Content.Image }, name)
            assertEquals(ConnectionState.ONLINE, anna.client.connection.value, name)
        }
    }

    /** An Bob geht das Bild nicht mehr, Uwe braucht die Datei aber noch. */
    @Test
    fun nochGebrauchteDateiBleibtAufDemServer() = e2e { scope ->
        val (anna, bob, uwe) = people(scope, "anna", "bob", "uwe")
        val group = anna.client.createGroup("Runde", listOf("bob", "uwe"))
        eventually("Gruppe") { bob.group(group) != null && uwe.group(group) != null && anna.store.outbox().isEmpty() }
        whileUploading(anna, group) { anna.store.removeOutbox(anna.store.outbox().first { it.chat == "bob" }.messageId) }
        fun photo() = uwe.store.messages(group).firstOrNull { it.content is Content.Image }
        eventually("Uwe hat es") { photo() != null }
        assertContentEquals(byteArrayOf(5), uwe.client.loadAttachment(photo()!!))
        assertEquals(1, blobs(this))
        assertEquals(1, anna.api.uploads)
        // Bis alle es haben, hilft auch dem Absender das Löschen nichts mehr: Verschickt ist verschickt.
        anna.client.deleteChat(group)
        assertEquals(1, blobs(this))
    }

    @Test
    fun fehlerBeimLoeschenHaeltNichtsAuf() = e2e { scope ->
        val (anna) = people(scope, "anna", "bob", "uwe")
        eventually("Ruhe") { anna.store.outbox().isEmpty() }
        val logins = anna.api.logins
        for (error in listOf(IOException("weg"), ApiRejected(500, ""), ApiRejected(404, ""), IllegalStateException("kaputt"))) {
            var tried = 0
            anna.api.onDeleteBlob = { tried++; throw error }
            whileUploading(anna, "bob") { anna.client.deleteChat("bob") }
            assertEquals(1, tried, "$error")
            assertEquals(ConnectionState.ONLINE, anna.client.connection.value, "$error")
        }
        assertEquals(logins, anna.api.logins, "die Verbindung blieb bestehen")
    }

    private val orphan = "ab".repeat(32)

    @Test
    fun verwaisteDateiVerschwindet() = e2e { _ ->
        val anna = device("anna")
        device("bob")
        anna.client.addContact("bob")
        anna.client.sendImage("bob", byteArrayOf(5), 1, 1)
        val used = anna.images.names().single()
        // Auch halb Geschriebenes nach einem Absturz.
        for (name in listOf(orphan, "$orphan.part", "$used.part")) anna.images.write(name, byteArrayOf(1))
        anna.client.deleteOrphanedFiles()
        assertEquals(setOf(used), anna.images.names())
    }

    @Test
    fun gebrauchteUndEntstehendeDateienBleiben() = e2e { scope ->
        val (anna, bob, uwe) = people(scope, "anna", "bob", "uwe")
        val group = anna.client.createGroup("Runde", listOf("bob", "uwe"))
        eventually("Gruppe") { bob.group(group) != null && uwe.group(group) != null }
        fun tidy() = bob.client.deleteOrphanedFiles()
        // Jede Datei wird genau dann geprüft, wenn sie geschrieben ist, zu eigenen gibt es da noch keine Nachricht.
        bob.images.afterWrite = ::tidy
        anna.client.sendImage("bob", byteArrayOf(1), 1, 1)
        uwe.client.sendImage(group, byteArrayOf(2), 1, 1)
        eventually("empfangen") { bob.images.names().size == 2 }
        bob.client.sendVoice("anna", byteArrayOf(3), 900)
        bob.client.sendImage(group, byteArrayOf(4), 1, 1)
        // Entsteht eine zwischen dem Auflisten und dem Lesen der Nachrichten, bleibt auch sie.
        bob.images.beforeNames = { bob.images.beforeNames = {}; runBlocking { bob.client.sendImage("anna", byteArrayOf(6), 1, 1) } }
        tidy()
        assertEquals(5, bob.images.names().size)
        // Versteckt, blockiert und nicht mehr in der Liste ist nicht gelöscht.
        bob.client.setHidden(group, true)
        bob.store.saveContact(bob.store.contact("anna")!!.copy(hidden = true, listed = false, blocked = true))
        // Was nicht eindeutig zu einer Nachricht gehört, rührt niemand an.
        val others = listOf("index", "photo-00000000-0000-0000-0000-000000000000", "index.part", "ab", orphan.uppercase(), "$orphan.tmp", "${orphan}0")
        bob.images.afterWrite = {}
        for (name in others) bob.images.write(name, byteArrayOf(1))
        tidy()
        assertEquals(5 + others.size, bob.images.names().size)
        for (chat in listOf("anna", group)) for (message in bob.store.messages(chat)) {
            if (message.content is Content.Attachment) assertTrue(bob.client.hasAttachment(message))
        }
    }

    /** Fängt ein Laden erst beim Aufräumen an und nutzt dabei den Namen eines Rests, bleibt dessen halbe Datei liegen. */
    @Test
    fun nachDemLesenBegonnenesLadenBehaeltSeineHalbeDatei() = e2e { scope ->
        val (anna, bob, uwe) = people(scope, "anna", "bob", "uwe")
        val group = anna.client.createGroup("Runde", listOf("bob", "uwe"))
        eventually("Gruppe") { bob.group(group) != null && uwe.group(group) != null }
        anna.client.sendImage(group, byteArrayOf(1), 1, 1)
        eventually("empfangen") { bob.images.names().size == 1 }
        val name = bob.images.names().single()
        val message = bob.store.messages(group).single { it.content is Content.Attachment }
        // Wie nach einem Absturz beim Laden: Die Datei fehlt, nur die halbe liegt da.
        bob.images.delete(name)
        bob.images.write("$name.part", byteArrayOf(9))
        val written = CountDownLatch(1)
        val release = CountDownLatch(1)
        bob.images.afterWrite = { written.countDown(); release.await(10, TimeUnit.SECONDS) }
        var loading: Thread? = null
        bob.afterMessagesRead = {
            loading = thread { runBlocking { bob.client.loadAttachment(message) } }
            assertTrue(written.await(10, TimeUnit.SECONDS), "Laden begonnen")
        }
        bob.client.deleteOrphanedFiles()
        assertTrue("$name.part" in bob.images.names(), "halbe Datei eines laufenden Ladens")
        release.countDown()
        loading!!.join()
        assertContentEquals(byteArrayOf(1), bob.client.loadAttachment(message))
    }

    /** Lieber einen Rest liegen lassen als etwas löschen, das nur wegen eines Fehlers niemandem zu gehören scheint. */
    @Test
    fun imZweifelWirdKeineDateiGeloescht() = e2e { _ ->
        val anna = device("anna")
        device("bob")
        anna.images.write(orphan, byteArrayOf(1))
        // Gar keine Nachricht: Vielleicht fehlt nur die Datenbank.
        anna.client.deleteOrphanedFiles()
        assertEquals(setOf(orphan), anna.images.names())
        anna.client.addContact("bob")
        anna.client.sendText("bob", "hallo")
        anna.unreadableMessages = true
        assertFailsWith<IllegalStateException> { anna.client.deleteOrphanedFiles() }
        assertEquals(setOf(orphan), anna.images.names())
        // Ohne Konto, etwa zwischen Einlesen und Zurückholen.
        anna.unreadableMessages = false
        val file = anna.also { it.client.sendImage("bob", byteArrayOf(5), 1, 1) }.backup()
        val phone = empty("anna")
        phone.images.afterWrite = { phone.client.deleteOrphanedFiles() }
        phone.backups.restore(ByteArrayInputStream(file), testCode)
        phone.client.deleteOrphanedFiles()
        assertEquals(1, phone.images.names().size)
        phone.images.write(orphan, byteArrayOf(1))
        phone.client.deleteOrphanedFiles()
        assertEquals(2, phone.images.names().size)
        assertTrue(phone.client.restoreAccount())
        phone.client.deleteOrphanedFiles()
        assertEquals(1, phone.images.names().size)
        assertTrue(phone.client.hasAttachment(phone.store.messages("bob").last()))
    }

    /** Das Konto verschwindet, während ein unlesbarer Umschlag verarbeitet wird. Der darf nichts mehr hinterlassen. */
    @Test
    fun nachDemLoeschenLegtNichtsMehrEtwasAn() = e2e { scope ->
        val anna = device("anna").start(scope)
        val eve = device("eve").start(scope)
        val requests = CopyOnWriteArrayList<String>()
        scope.launch(Dispatchers.Default) { anna.client.requests.collect { requests += it } }
        var reset = false
        anna.api.onIncoming = {
            if (it is ServerFrame.Deliver) {
                anna.afterTransaction = { anna.client.resetLocal(); reset = true }
                ServerFrame.Deliver(it.id, it.from, it.fromAccountId, it.type, byteArrayOf(1, 2, 3))
            } else it
        }
        eve.client.addContact("anna")
        eve.client.sendText("anna", "hallo")
        eventually("gelöscht") { reset }
        withContext(Dispatchers.Default) { delay(500) }
        assertTrue(anna.store.contacts().isEmpty())
        assertTrue(anna.store.messages("eve").isEmpty())
        assertTrue(requests.isEmpty())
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
        bob.client.addContact("anna")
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
            // Sonst greift je nach Tempo die Bremse von 30 Anmeldungen je Minute.
            clock.advance(Duration.ofMinutes(1))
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
        var hold = false
        anna.api.onIncoming = { while (hold && it is ServerFrame.Accepted) delay(20); it }
        anna.start(scope)
        anna.client.addContact("bob")
        eventually("Name da") { anna.store.outbox().isEmpty() }
        hold = true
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
        Accounts(db, clock, NameHash.load(dir)).revoke("anna")
        val newAnna = device("anna").start(scope)
        newAnna.client.addContact("bob")
        newAnna.client.sendText("bob", "hallo")
        eventually("liegt bereit") { count("envelopes") == 2 }
        newAnna.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke("anna")
        assertTrue(bob.client.fetchOnce(5.seconds))
        assertEquals(0, count("envelopes"))
        assertTrue(bob.received("anna").isEmpty())
    }

    @Test
    fun unterbrocheneKontoloeschungLaesstSichBeenden() = e2e { _ ->
        val anna = device("anna")
        Accounts(db, clock, NameHash.load(dir)).revoke("anna") // Der Server hat schon gelöscht, das Handy weiß es noch nicht.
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

    @Test
    fun beiMirGeloeschtesGehtNichtMehrRaus() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        settled(anna, bob)
        anna.stop()
        anna.client.sendText("bob", "falsch")
        anna.client.sendImage("bob", byteArrayOf(5), 1, 1)
        for (message in anna.sent("bob")) anna.client.delete(message)
        assertTrue(anna.sent("bob").isEmpty())
        assertTrue(anna.images.names().isEmpty())
        anna.start(scope)
        anna.client.sendText("bob", "richtig")
        eventually("angekommen") { bob.texts("anna") == listOf<String?>("richtig") }
    }

    @Test
    fun loeschenBeimHochladenBringtNichtsZurueck() = e2e { scope ->
        val (anna, _, _) = people(scope, "anna", "bob", "uwe")
        whileUploading(anna, "bob") { runBlocking { anna.client.delete(anna.sent("bob").single()) } }
        assertEquals(0, blobs(this))
        assertTrue(anna.sent("bob").isEmpty())
        assertTrue(anna.images.names().isEmpty())
        assertEquals(ConnectionState.ONLINE, anna.client.connection.value)
    }

    private fun blobs(test: ServerTest) = test.dir.resolve("blobs").toFile().list()!!.size

    @Test
    fun bildKommtBytegleichAnUndVerschwindetVomServer() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob")
        anna.client.addContact("bob")
        bob.client.addContact("anna")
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
        bob.client.addContact("anna")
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
        bob.client.addContact("anna")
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
        eventually("Reaktion da") { anna.reactions("bob") == mapOf(id to Reactions(others = mapOf("bob" to "👍"))) }
        assertEquals(Reactions(own = "👍"), bob.reactions("anna")[id])
        assertFalse(anna.store.reactions("bob").single().read, "meldet sich beim Verfasser")
        assertEquals(1, anna.store.messages("bob").size, "steht nicht als Nachricht im Verlauf")

        bob.client.react("anna", id, "❤️")
        anna.client.react("bob", id, "😂")
        eventually("ersetzt") { anna.reactions("bob")[id] == Reactions("😂", mapOf("bob" to "❤️")) }
        assertEquals(1, anna.store.reactions("bob").count { !it.read && !it.outgoing })
        eventually("bei bob") { bob.reactions("anna")[id] == Reactions("❤️", mapOf("anna" to "😂")) }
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
        bob.client.addContact("anna")
        anna.client.setTimer("bob", 60)
        val id = anna.client.sendText("bob", "vergeht")
        eventually("da") { bob.texts("anna").contains("vergeht") }
        eventually("zugestellt") { states(anna.sent("bob")) == setOf(MessageState.DELIVERED) }
        anna.client.react("bob", id, "🙏")
        eventually("Reaktion da") { bob.reactions("anna")[id]?.others?.get("anna") == "🙏" }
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

    // --- versteckte Chats ---

    @Test
    fun verstecktesBleibtNachEinladungUndUmzugVersteckt() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val chat = bob.client.createGroup("Runde", listOf("anna"))
        eventually("Gruppe da") { anna.group(chat) != null }
        anna.store.saveHiddenCode("apfel77")
        anna.store.setHidden("bob", true)
        anna.store.setHidden(chat, true)
        bob.client.sendText("anna", "psst")
        bob.client.renameGroup(chat.substring(1), "Neue Runde")
        eventually("beides da") { "psst" in anna.texts("bob") && anna.group(chat)?.name == "Neue Runde" }
        assertTrue(anna.store.isHidden("bob") && anna.store.isHidden(chat))
        // Entfernt und wieder eingeladen.
        bob.client.removeMember(chat.substring(1), "anna")
        eventually("entfernt") { anna.group(chat)?.status == GroupStatus.REMOVED }
        bob.client.addMembers(chat.substring(1), listOf("anna"))
        eventually("wieder da") { anna.group(chat)?.status == GroupStatus.ACTIVE }
        assertTrue(anna.store.isHidden(chat))

        val file = anna.backup()
        val phone = empty("anna").also { it.backups.restore(ByteArrayInputStream(file), code) }
        assertTrue(phone.client.restoreAccount())
        assertTrue(phone.store.isHidden("bob") && phone.store.isHidden(chat))
        assertTrue(phone.store.isHiddenCode("Apfel77"))
        assertFalse(phone.store.isHiddenCode("apfel78"))
    }

    @Test
    fun vergessenerCodeLoeschtNurVerstecktes() = e2e { scope ->
        val (anna, bob, carl) = people(scope, "anna", "bob", "carl")
        val secret = anna.client.createGroup("Geheim", listOf("bob", "carl"))
        val open = anna.client.createGroup("Offen", listOf("bob"))
        eventually("Gruppen da") { bob.group(secret) != null && bob.group(open) != null && carl.group(secret) != null }
        for (from in listOf(bob, carl)) from.client.sendText("anna", "hallo")
        eventually("da") { anna.texts("bob").size == 1 && anna.texts("carl").size == 1 }
        anna.store.saveHiddenCode("apfel77")
        anna.store.setHidden("bob", true)
        anna.store.setHidden(secret, true)
        anna.client.deleteHidden()
        assertFalse(anna.store.hasHiddenCode())
        assertTrue(anna.texts("bob").isEmpty())
        assertFalse(anna.store.contact("bob")!!.listed || anna.store.contact("bob")!!.hidden)
        assertNull(anna.group(secret))
        assertEquals(GroupStatus.ACTIVE, anna.group(open)!!.status)
        assertEquals(1, anna.texts("carl").size)
        eventually("ausgetreten") { bob.group(secret)?.members?.contains("anna") == false }
        // Wer wieder schreibt, taucht ganz normal auf.
        bob.client.sendText("anna", "noch da?")
        eventually("neuer Chat") { anna.store.contact("bob")!!.listed && "noch da?" in anna.texts("bob") }
        assertFalse(anna.store.isHidden("bob"))
    }

    // --- freie Namen und Anfragen ---

    private suspend fun ServerTest.named(scope: CoroutineScope, name: String) =
        Device(this, name).also { it.client.signUp(invite(), name) }.start(scope)
    private val Device.id get() = store.username()!!
    private val Device.card
        get() = ContactCode.decode(ContactCode.encode(id, store.identityKeyPair.publicKey.serialize(), store.displayName()!!))!!

    @Test
    fun gleicheNamenUndAnfrageAnnehmen() = e2e { scope ->
        val all = List(3) { named(scope, " Uwe ") }
        assertEquals(3, all.map { it.id }.toSet().size)
        val (anna, bob, carl) = all
        val contact = anna.client.addContact(bob.card)
        assertTrue(contact.verified && !contact.request)
        assertEquals("Uwe", contact.title)
        // Schon der Scan meldet sich, ganz ohne Nachricht.
        eventually("Anfrage da") { bob.store.contact(anna.id)?.let { it.request && it.name == "Uwe" } == true }
        assertTrue(bob.store.messages(anna.id).isEmpty() && bob.store.reactions(anna.id).isEmpty())
        carl.client.addContact(bob.card)
        carl.client.sendText(bob.id, "Hier ist der andere")
        eventually("zweite Anfrage") { bob.store.contact(carl.id)?.request == true && bob.texts(carl.id).size == 1 }

        bob.client.acceptRequest(anna.id)
        assertFalse(bob.store.contact(anna.id)!!.request)
        assertTrue(bob.store.contact(carl.id)!!.request)
        bob.client.sendText(anna.id, "Moin")
        eventually("Moin da") { anna.texts(bob.id) == listOf<String?>("Moin") }
        assertFalse(anna.store.contact(bob.id)!!.request)
        // Antworten heißt auch annehmen.
        bob.client.sendText(carl.id, "Ach du")
        assertFalse(bob.store.contact(carl.id)!!.request)
        eventually("leer") { all.all { it.store.outbox().isEmpty() } }
    }

    @Test
    fun gleichzeitigesScannenErgibtNieEineAnfrage() = e2e { scope ->
        repeat(10) {
            clock.advance(Duration.ofMinutes(1)) // Sonst bremst der Server die vielen Anmeldungen.
            val (anna, bob) = List(2) { n -> named(scope, "Person $n") }
            val cards = anna.card to bob.card
            listOf(
                scope.async(Dispatchers.Default) { anna.client.addContact(cards.second) },
                scope.async(Dispatchers.Default) { bob.client.addContact(cards.first) },
            ).awaitAll()
            eventually("ausgetauscht") { anna.store.outbox().isEmpty() && bob.store.outbox().isEmpty() }
            assertFalse(anna.store.contact(bob.id)!!.request || bob.store.contact(anna.id)!!.request)
            anna.stop()
            bob.stop()
        }
    }

    @Test
    fun abgelehntUndSpaeterDochGescannt() = e2e { scope ->
        val (anna, bob) = List(2) { named(scope, "Person $it") }
        anna.client.addContact(bob.card)
        anna.client.sendImage(bob.id, ByteArray(2_000), 10, 10)
        eventually("Bild gemeldet") { bob.received(anna.id).size == 1 }
        eventually("zugestellt") { states(anna.sent(bob.id)) == setOf(MessageState.DELIVERED) }
        delay(500)
        // Von Unbekannten wird nichts ungefragt geladen.
        assertFalse(bob.client.hasAttachment(bob.received(anna.id).single()))

        bob.client.declineRequest(anna.id)
        assertTrue(bob.store.messages(anna.id).isEmpty())
        val declined = bob.store.contact(anna.id)!!
        assertTrue(declined.blocked && !declined.listed && !declined.request)
        val id = anna.client.sendText(bob.id, "Bitte")
        eventually("abgeschickt") { anna.store.outgoing(id)!!.state == MessageState.SENT }
        delay(300)
        assertTrue(bob.received(anna.id).isEmpty())

        val back = bob.client.addContact(anna.card)
        assertTrue(back.listed && back.verified && !back.blocked && !back.request)
        anna.client.sendText(bob.id, "Danke")
        eventually("wieder da") { "Danke" in bob.texts(anna.id) }
        assertFalse(bob.store.contact(anna.id)!!.request)
    }

    @Test
    fun umbenennenErreichtKontakteUndGruppen() = e2e { scope ->
        val (anna, bob, carl) = listOf("Anna", "Bob", "Carl").map { named(scope, it) }
        for (other in listOf(bob, carl)) {
            anna.client.addContact(other.card)
            other.client.addContact(anna.card)
        }
        anna.client.setNickname(bob.id, "Geheimer Spitzname")
        val chat = anna.client.createGroup("Runde", listOf(bob.id, carl.id))
        eventually("Gruppe") { carl.group(chat)?.status == GroupStatus.ACTIVE }
        // Carl kennt Bob nur aus der Gruppe, und nur unter dem Namen, den Bob sich selbst gab.
        assertEquals("Bob", carl.store.contact(bob.id)!!.title)

        bob.client.setDisplayName("Bobby\u202E ")
        eventually("bei Anna") { anna.store.contact(bob.id)!!.name == "Bobby" }
        assertEquals("Geheimer Spitzname", anna.store.contact(bob.id)!!.title)
        bob.client.sendText(chat, "Hallo")
        eventually("bei Carl") { carl.store.contact(bob.id)!!.title == "Bobby" }
        assertFalse(carl.store.contact(bob.id)!!.listed)
        assertFailsWith<IllegalArgumentException> { bob.client.setDisplayName(" \u202E ") }
    }

    private suspend fun Device.card(fresh: Boolean = false) = client.invitation(fresh).let {
        ContactCode.decode(
            ContactCode.encodeInvitation(store.username()!!, store.identityKeyPair.publicKey.serialize(), "Anna", it.code, it.secret),
        )!!
    }

    @Test
    fun einladungVerbindetBeideOhneAnfrage() = e2e { scope ->
        val anna = device("anna").start(scope)
        val requests = mutableListOf<String>()
        val joined = mutableListOf<String>()
        scope.launch(Dispatchers.Default) { anna.client.requests.collect(requests::add) }
        scope.launch(Dispatchers.Default) { anna.client.joined.collect(joined::add) }
        val uwe = Device(this, "uwe")
        uwe.client.signUp(anna.card(), "Uwe")
        val id = uwe.store.username()!!
        uwe.start(scope)
        assertEquals("Anna" to true, uwe.store.contact("anna")!!.let { it.title to it.verified })
        eventually("bei Anna") { anna.store.contact(id)?.let { it.listed && !it.request && it.title == "Uwe" } == true }
        assertFalse(anna.store.contact(id)!!.verified)
        eventually("gemeldet") { joined == listOf(id) }
        uwe.client.sendText("anna", "Moin")
        anna.client.sendText(id, "Willkommen")
        eventually("hin und her") { anna.texts(id) == listOf<String?>("Moin") && uwe.texts("anna") == listOf<String?>("Willkommen") }
        assertEquals(emptyList(), requests)
    }

    @Test
    fun weitergegebeneEinladungGiltNurEinmal() = e2e { scope ->
        val anna = device("anna").start(scope)
        val card = anna.card()
        val uwe = Device(this, "uwe")
        uwe.client.signUp(card, "Uwe")
        uwe.start(scope)
        eventually("Uwe da") { anna.store.contact(uwe.store.username()!!)?.request == false }
        val second = Device(this, "second")
        assertEquals(ErrorCodes.BAD_INVITE, assertFailsWith<ApiRejected> { second.client.signUp(card, "Eva") }.code)
        // Auch wer schon ein Konto hat, kommt mit dem benutzten Bild nur bis zur Anfrage.
        val eva = device("eva").start(scope)
        eva.client.addContact(card)
        eventually("Anfrage") { anna.store.contact("eva")?.request == true }
    }

    @Test
    fun werSchonEinKontoHatVerbrauchtDieEinladungNicht() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        val card = anna.card()
        bob.client.addContact(card)
        eventually("verbunden") { anna.store.contact("bob")?.let { it.listed && !it.request } == true }
        Device(this, "uwe").client.signUp(card, "Uwe")
    }

    @Test
    fun ohneNetzNachDerAnmeldungWirdDieVerbindungNachgeholt() = e2e { scope ->
        val anna = device("anna").start(scope)
        val uwe = Device(this, "uwe")
        uwe.api.onBundle = { throw IOException("weg") }
        uwe.client.signUp(anna.card(), "Uwe")
        assertNull(uwe.store.contact("anna"))
        uwe.api.onBundle = { it }
        uwe.start(scope)
        eventually("nachgeholt") { anna.store.contact(uwe.store.username()!!)?.request == false }
        assertTrue(uwe.store.contact("anna")!!.verified)
    }

    @Test
    fun verloreneAntwortBeimAnmeldenBehaeltDieEinladendePerson() = e2e { scope ->
        val anna = device("anna").start(scope)
        val card = anna.card()
        val uwe = Device(this, "uwe")
        uwe.api.afterRegister = { throw IOException("weg") }
        assertFailsWith<IOException> { uwe.client.signUp(card, "Uwe") }
        uwe.api.afterRegister = {}
        uwe.client.signUp(card, "Uwe")
        assertTrue(uwe.store.contact("anna")!!.verified)
        assertEquals(2, count("accounts"))
    }

    @Test
    fun einladungBleibtBisSieBenutztOderAbgelaufenIst() = e2e { scope ->
        val anna = device("anna")
        anna.api.afterInvite = { throw IOException("weg") }
        assertFailsWith<IOException> { anna.client.invitation() }
        anna.api.afterInvite = {}
        val first = anna.client.invitation()
        assertEquals(first.code, anna.client.invitation().code)
        assertEquals(1, count("invites"))
        assertTrue(anna.client.invitation(fresh = true).code != first.code)
        val newest = anna.client.invitation().code
        clock.advance(Duration.ofDays(8))
        assertTrue(anna.client.invitation().code != newest)
    }

    @Test
    fun gueltigeEinladungBleibtSichtbarWennEineNeueScheitert() = e2e { scope ->
        val anna = device("anna")
        val valid = anna.client.invitation().code
        anna.api.afterInvite = { throw IOException("weg") }
        assertFailsWith<IOException> { anna.client.invitation(fresh = true) }
        anna.api.afterInvite = {}
        assertEquals(valid, anna.client.invitation().code)
        repeat(4) { anna.client.invitation(fresh = true) }
        val last = anna.client.invitation().code
        assertFailsWith<InviteLimitException> { anna.client.invitation(fresh = true) }
        assertEquals(last, anna.client.invitation().code)
        Invites(db, clock).setOpen(false)
        assertFailsWith<ApiRejected> { anna.client.invitation(fresh = true) }
        assertEquals(last, anna.client.invitation().code)
    }

    @Test
    fun blockiertBleibtBlockiertAuchMitEinladung() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val card = anna.card()
        anna.client.setBlocked("bob", true)
        bob.client.addContact(card)
        bob.client.sendText("anna", "Hallo?")
        delay(500)
        assertTrue(anna.store.contact("bob")!!.blocked)
        assertTrue(anna.texts("bob").isEmpty())
    }

    @Test
    fun normalerCodeIstKeineEinladung() = e2e { _ ->
        val anna = device("anna")
        val plain = ContactCode.decode(ContactCode.encode("anna", anna.store.identityKeyPair.publicKey.serialize(), "Anna"))!!
        assertFailsWith<NoInvitationException> { Device(this, "uwe").client.signUp(plain, "Uwe") }
    }

    /** Bis Version 1.10 hat niemand vermerkt, wer den Namen schon kennt. */
    @Test
    fun umbenennenErreichtAuchKontakteVonFrueher() = e2e { scope ->
        val (anna, bob, eva) = people(scope, "anna", "bob", "eva")
        eventually("leer") { anna.store.outbox().isEmpty() }
        for (contact in anna.store.contacts()) anna.store.saveContact(contact.copy(knowsName = false, blocked = contact.username == "eva"))
        anna.client.setDisplayName("Uwe")
        eventually("bei Bob") { bob.store.contact("anna")!!.title == "Uwe" }
        eventually("leer") { anna.store.outbox().isEmpty() }
        assertEquals("anna", eva.store.contact("anna")!!.title)
        assertTrue(bob.store.messages("anna").isEmpty())
    }

    @Test
    fun anfrageBringtNiemandenUngefragtInEineGruppe() = e2e { scope ->
        val (anna, bob) = List(2) { named(scope, "Person $it") }
        anna.client.addContact(bob.card)
        val chat = anna.client.createGroup("Werbung", listOf(bob.id))
        eventually("Einladung") { bob.group(chat)?.status == GroupStatus.INVITED }
        assertTrue(bob.store.contact(anna.id)!!.request)
        assertFailsWith<IllegalArgumentException> { bob.client.createGroup("Meine", listOf(anna.id)) }
    }

    @Test
    fun namenUndAnfragenZiehenMitUm() = e2e { scope ->
        val (anna, bob) = List(2) { named(scope, "Uwe") }
        bob.client.addContact(anna.card)
        eventually("Anfrage") { anna.store.contact(bob.id)?.request == true }
        val file = anna.backup()
        val phone = empty("neu").also { it.backups.restore(ByteArrayInputStream(file), code) }
        assertTrue(phone.client.restoreAccount())
        assertEquals("Uwe", phone.store.displayName())
        assertEquals("Uwe" to true, phone.store.contact(bob.id)!!.let { it.name to it.request })
    }

    @Test
    fun verloreneAntwortBeimAnmeldenBehaeltDieKennung() = e2e { _ ->
        val code = invite()
        val anna = Device(this, "anna")
        anna.api.afterRegister = { throw IOException("weg") }
        assertFailsWith<IOException> { anna.client.signUp(code, "Uwe") }
        anna.api.afterRegister = {}
        anna.client.signUp(code, "Uwe")
        assertEquals("Uwe", anna.store.displayName())
        assertEquals(1, count("accounts"))
    }

    // --- Profilbild ---

    @Test
    fun profilbildErreichtNurLeuteDenenManSchreibt() = e2e { scope ->
        val (anna, bob, carl, dora) = people(scope, "anna", "bob", "carl", "dora")
        val first = ByteArray(40 * 1024) { it.toByte() }
        anna.client.sendText("bob", "vorher")
        dora.client.sendText("anna", "Ich schreibe nur")
        eventually("vorher") { bob.texts("anna").size == 1 && anna.texts("dora").size == 1 }
        anna.client.setPicture(first)
        eventually("bob sieht es") { bob.store.picture("anna")?.contentEquals(first) == true }
        anna.client.sendText("carl", "erste")
        eventually("carl sieht es") { carl.store.picture("anna")?.contentEquals(first) == true }

        val chat = anna.client.createGroup("Runde", listOf("bob", "carl", "dora"))
        eventually("Gruppe") { dora.group(chat) != null }
        anna.client.sendText(chat, "an alle")
        eventually("in der Gruppe") { dora.groupTexts(chat).size == 1 }
        assertNull(dora.store.picture("anna"))
        // Niemand sieht davon etwas im Verlauf, auch nicht als ungelesen.
        assertEquals(1, bob.store.messages("anna").size + bob.store.reactions("anna").size)
        assertEquals(1, carl.store.messages("anna").size + carl.store.reactions("anna").size)

        anna.client.sendText("bob", "nochmal")
        eventually("nochmal") { bob.texts("anna").size == 2 }
        val second = byteArrayOf(1, 2, 3)
        carl.stop()
        anna.client.setPicture(second)
        eventually("bob hat das neue") { bob.store.picture("anna").contentEquals(second) }
        anna.client.setPicture(null)
        eventually("bob hat keins") { bob.store.picture("anna") == null }
        carl.start(scope)
        eventually("carl auch nicht") { carl.store.picture("anna") == null }
        eventually("leer") { anna.store.outbox().isEmpty() }
        assertTrue(anna.store.messages("!picture").isEmpty() && anna.store.reactions("!picture").isEmpty())
        assertFailsWith<IllegalArgumentException> { anna.client.setPicture(ByteArray(40 * 1024 + 1)) }
    }

    /** Reagieren, Selbstlöschen, Anrufen und Einladen sind kein Schreiben. Erst die nächste Nachricht nimmt das Bild mit. */
    @Test
    fun profilbildGehtNurMitEinerNachrichtHinaus() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val (first, second) = byteArrayOf(1) to byteArrayOf(2)
        bob.client.sendText("anna", "hallo")
        eventually("da") { anna.texts("bob").size == 1 }
        anna.client.setPicture(first)
        val services = listOf<suspend () -> Unit>(
            { anna.client.react("bob", anna.received("bob").single().id, "👍") },
            { anna.client.setTimer("bob", 60) },
            { anna.client.noteCall("bob", outgoing = true, EndReason.HANGUP, 5) },
            { anna.client.sendCall("bob", CallSignal("c", CallSignal.Kind.END)) },
            { anna.client.setStatusSharing(true) },
            { anna.client.sendText(anna.client.createGroup("Runde", listOf("bob")), "an alle") },
            // Auch ein anderes Bild ändert daran nichts.
            { anna.client.setPicture(second) },
        )
        for ((n, service) in services.withIndex()) {
            service()
            eventually("hinaus $n") { anna.store.outbox().isEmpty() }
            assertFalse(anna.store.contact("bob")!!.hasPicture, "$n")
        }
        withContext(Dispatchers.Default) { delay(300) }
        assertNull(bob.store.picture("anna"))
        anna.client.sendText("bob", "jetzt")
        eventually("mit der Nachricht") { bob.store.picture("anna").contentEquals(second) }
        anna.client.setPicture(null)
        eventually("wieder weg") { bob.store.picture("anna") == null }
    }

    /** Wer blockiert oder vergessen ist, bekommt kein neues Bild. Entfernen erreicht aber jeden, der eins hat. */
    @Test
    fun entferntesProfilbildVerschwindetAuchBeiBlockiertenUndVergessenen() = e2e { scope ->
        val (anna, bob, carl) = people(scope, "anna", "bob", "carl")
        val (first, second) = byteArrayOf(1) to byteArrayOf(2)
        anna.client.setPicture(first)
        for (one in listOf(bob, carl)) anna.client.sendText(one.name, "hallo")
        eventually("beide haben es") { listOf(bob, carl).all { it.store.picture("anna") != null } }
        anna.client.setBlocked("bob", true)
        anna.store.saveHiddenCode("apfel77")
        anna.client.setHidden("carl", true)
        anna.client.deleteHidden()
        anna.client.setPicture(second)
        withContext(Dispatchers.Default) { delay(300) }
        for (one in listOf(bob, carl)) assertContentEquals(first, one.store.picture("anna"))
        anna.client.setPicture(null)
        eventually("bei beiden weg") { listOf(bob, carl).all { it.store.picture("anna") == null } }
    }

    @Test
    fun verpasstesProfilbildKommtNachDemAufheben() = e2e { scope ->
        val (anna, bob, carl) = people(scope, "anna", "bob", "carl")
        val (first, second) = byteArrayOf(1) to byteArrayOf(2)
        anna.client.setPicture(first)
        for (one in listOf(bob, carl)) anna.client.sendText(one.name, "hallo")
        eventually("beide haben es") { listOf(bob, carl).all { it.store.picture("anna") != null } }
        anna.client.setBlocked("bob", true)
        anna.store.saveHiddenCode("apfel77")
        anna.client.setHidden("carl", true)
        anna.client.deleteHidden()
        anna.client.setPicture(second)
        anna.client.setBlocked("bob", false)
        eventually("bob hat das neue") { bob.store.picture("anna").contentEquals(second) }
        // Carl meldet sich wieder und ist erst einmal nur eine Anfrage.
        carl.client.sendText("anna", "noch da?")
        eventually("Anfrage") { anna.store.contact("carl")!!.request }
        assertContentEquals(first, carl.store.picture("anna"))
        anna.client.acceptRequest("carl")
        eventually("carl hat das neue") { carl.store.picture("anna").contentEquals(second) }
    }

    /** Das neue Bild wartet noch auf den bestätigten Schlüssel. Danach muss es sich auch wieder entfernen lassen. */
    @Test
    fun wartendesProfilbildLaesstSichNachNeuemSchluesselEntfernen() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.setPicture(byteArrayOf(1))
        anna.client.sendText("bob", "eins")
        eventually("bob hat es") { bob.store.picture("anna") != null }
        bob.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
        val newBob = device("bob").start(scope)
        anna.client.sendText("bob", "zwei")
        eventually("neuer Schlüssel") { anna.store.contact("bob")!!.pendingIdentityKey != null }
        anna.client.setPicture(byteArrayOf(2))
        assertTrue(anna.client.confirmNewKey("bob"))
        eventually("neues Handy hat es") { newBob.store.picture("anna") != null && anna.store.outbox().isEmpty() }
        anna.client.setPicture(null)
        eventually("wieder weg") { newBob.store.picture("anna") == null }
    }

    /** Eine alte Sicherung bringt ein entferntes Bild zurück oder kennt das neue nicht. */
    @Test
    fun umgezogenesHandyBekommtDenStandDesProfilbilds() = e2e { scope ->
        for (removed in listOf(true, false)) {
            val (a, b) = if (removed) "anna" to "bob" else "carl" to "dora"
            val (anna, bob) = people(scope, a, b)
            anna.client.setPicture(byteArrayOf(1))
            anna.client.sendText(b, "hallo")
            eventually("hat es") { bob.store.picture(a) != null }
            val file = bob.backup()
            val now = if (removed) null else byteArrayOf(2)
            anna.client.setPicture(now)
            eventually("neuer Stand") { bob.store.picture(a).contentEquals(now) && anna.store.outbox().isEmpty() }
            bob.stop()
            val phone = empty(b).also { it.backups.restore(ByteArrayInputStream(file), code) }
            assertTrue(phone.client.restoreAccount())
            assertContentEquals(byteArrayOf(1), phone.store.picture(a))
            phone.start(scope)
            eventually("Stand auf dem neuen Handy") { phone.store.picture(a).contentEquals(now) }
        }
    }

    /** Bis 1.17.1 bekam das Bild auch, wem man nie geschrieben hat. Hier ist dafür die eigene Nachricht weg. */
    private suspend fun ServerTest.withPicture(anna: Device, vararg others: Device) {
        anna.client.setPicture(byteArrayOf(1))
        for (one in others) {
            one.client.sendText(anna.name, "hallo")
            anna.client.sendText(one.name, "hallo")
        }
        eventually("alle haben es") { others.all { it.store.picture(anna.name) != null && anna.texts(it.name).size == 1 } }
        eventually("Ruhe") { anna.store.outbox().isEmpty() }
    }

    private fun Device.onlyReacted(to: String) {
        store.deleteMessage(sent(to).single())
        client.react(to, received(to).first().id, "👍")
    }

    /** Das Entfernen wartet noch, da kommt schon ein neues Bild. Wer das neue nicht bekommt, muss das alte trotzdem verlieren. */
    @Test
    fun neuesProfilbildVerdraengtDasWartendeEntfernenNicht() = e2e { scope ->
        for ((rounds, names) in listOf(1 to listOf("anna", "bob", "carl", "dora"), 2 to listOf("eve", "finn", "gabi", "hugo"))) {
            val (anna, ordinary, reacted, blocked) = people(scope, *names.toTypedArray())
            withPicture(anna, ordinary, reacted, blocked)
            anna.onlyReacted(reacted.name)
            anna.client.setBlocked(blocked.name, true)
            eventually("Ruhe") { anna.store.outbox().isEmpty() }
            anna.stop()
            repeat(rounds) {
                anna.client.setPicture(null)
                anna.client.setPicture(byteArrayOf(2))
            }
            // Auch nach einem Neustart der App.
            anna.reopen()
            anna.start(scope)
            eventually("neues Bild, $rounds") { ordinary.store.picture(anna.name).contentEquals(byteArrayOf(2)) }
            eventually("altes weg, $rounds") { listOf(reacted, blocked).all { it.store.picture(anna.name) == null } }
            eventually("Ruhe") { anna.store.outbox().isEmpty() }
            assertEquals(listOf(true, false, false), listOf(ordinary, reacted, blocked).map { anna.store.contact(it.name)!!.hasPicture })
        }
    }

    @Test
    fun neuesProfilbildVerdraengtDasEntfernenNachEigenemUmzugNicht() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        bob.client.sendText("anna", "hallo")
        eventually("da") { anna.texts("bob").size == 1 }
        val file = anna.backup()
        anna.client.setPicture(byteArrayOf(1))
        anna.client.sendText("bob", "hallo")
        eventually("bob hat es") { bob.store.picture("anna") != null && anna.store.outbox().isEmpty() }
        anna.stop()
        val phone = empty("anna").also { it.backups.restore(ByteArrayInputStream(file), code) }
        assertTrue(phone.client.restoreAccount())
        phone.client.setPicture(byteArrayOf(2))
        phone.start(scope)
        eventually("weg bei bob") { bob.store.picture("anna") == null }
    }

    @Test
    fun neuesProfilbildVerdraengtDasEntfernenFuerEinNeuesHandyNicht() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        withPicture(anna, bob)
        anna.onlyReacted("bob")
        val file = bob.backup()
        anna.client.setPicture(null)
        eventually("weg") { bob.store.picture("anna") == null && anna.store.outbox().isEmpty() }
        bob.stop()
        // Annas Leitung ist tot, sie hört aber noch, dass Bob ein neues Handy hat.
        anna.api.lost = { it is ClientFrame.Send }
        val phone = empty("bob").also { it.backups.restore(ByteArrayInputStream(file), code) }
        assertTrue(phone.client.restoreAccount())
        phone.start(scope)
        eventually("Entfernen wartet") { anna.store.outbox().any { it.chat == "bob" } }
        assertContentEquals(byteArrayOf(1), phone.store.picture("anna"))
        anna.client.setPicture(byteArrayOf(2))
        anna.stop()
        anna.api.lost = { false }
        anna.start(scope)
        eventually("weg auf dem neuen Handy") { phone.store.picture("anna") == null }
    }

    /** Sonst verriete schon die erste Nachricht eines Fremden, dass hier jemand die App benutzt. */
    @Test
    fun werZumErstenMalSchreibtBekommtNichtsZurueck() = e2e { scope ->
        val anna = device("anna").start(scope)
        val eve = device("eve").start(scope)
        anna.client.setPicture(byteArrayOf(1))
        eve.client.addContact("anna")
        eve.client.sendText("anna", "darf ich?")
        eventually("Anfrage") { anna.store.contact("eve")?.request == true && "darf ich?" in anna.texts("eve") }
        withContext(Dispatchers.Default) { delay(300) }
        assertTrue(anna.api.sent.filterIsInstance<ClientFrame.Send>().none { it.to == "eve" })
    }

    /** Die eigene Sicherung weiß nicht, wer das Bild seitdem bekommen hat. Entfernen ginge dort sonst nie mehr. */
    @Test
    fun nachEigenemUmzugBehaeltNiemandEinVergessenesProfilbild() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.sendText("bob", "hallo")
        eventually("da") { bob.texts("anna").size == 1 && anna.store.outbox().isEmpty() }
        val file = anna.backup()
        anna.client.setPicture(byteArrayOf(1))
        eventually("bob hat es") { bob.store.picture("anna") != null }
        anna.stop()
        val phone = empty("anna").also { it.backups.restore(ByteArrayInputStream(file), code) }
        assertTrue(phone.client.restoreAccount())
        assertNull(phone.store.picture("anna"))
        phone.start(scope)
        eventually("weg bei bob") { bob.store.picture("anna") == null }
        assertEquals(1, bob.store.messages("anna").size)
        // Daneben liegt nur der Gruß des neuen Handys.
        assertEquals(listOf<Content?>(Content.Reaction("", null)), bob.store.reactions("anna").map { it.content })
    }

    @Test
    fun profilbildVonFremdenUndFuerNeuesHandy() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        val eva = device("eva").start(scope)
        eva.store.saveContact(Contact("anna"))
        eva.store.saveMessage(
            StoredMessage("p", "anna", true, Content.Reaction("", null, Content.Picture(byteArrayOf(9))), MessageState.WAITING, 1, true),
        )
        eva.store.putOutbox(OutboxItem("p", "anna", null))
        eva.stop()
        eva.start(scope)
        eventually("angekommen") { eva.store.outbox().isEmpty() }
        eventually("bekannt") { anna.store.contact("eva") != null }
        assertNull(anna.store.picture("eva"))
        assertFalse(anna.store.contact("eva")!!.listed)

        anna.client.addContact("bob")
        anna.client.setPicture(byteArrayOf(1, 2))
        anna.client.sendText("bob", "eins")
        eventually("bob hat es") { bob.store.picture("anna") != null }
        bob.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
        val newBob = device("bob").start(scope)
        anna.client.sendText("bob", "zwei")
        eventually("neuer Schlüssel") { anna.store.contact("bob")!!.pendingIdentityKey != null }
        assertTrue(anna.client.confirmNewKey("bob"))
        anna.client.sendText("bob", "drei")
        eventually("neues Handy hat es") { newBob.store.picture("anna").contentEquals(byteArrayOf(1, 2)) }
        assertEquals(listOf<String?>("zwei", "drei"), newBob.texts("anna"))
    }

    // --- Gruppen ---

    @Test
    fun gruppeAlleSchreibenMitAllen() = e2e { scope ->
        val (anna, bob, carl) = people(scope, "anna", "bob", "carl")
        val chat = anna.client.createGroup(" Wandern ", listOf("bob", "carl"))
        eventually("Gruppe da") { listOf(bob, carl).all { it.group(chat)?.status == GroupStatus.ACTIVE } }
        assertEquals(Group(chat.substring(1), "Wandern", listOf("anna", "bob", "carl"), "anna", 1), bob.group(chat)!!.copy(keys = emptyMap()))
        val id = anna.client.sendText(chat, "Samstag?")
        eventually("alle lesen") { listOf(bob, carl).all { it.groupTexts(chat) == listOf("anna" to "Samstag?") } }
        eventually("zugestellt") { anna.store.outgoing(id)!!.state == MessageState.DELIVERED }

        bob.client.sendText(chat, "Bin dabei", id)
        carl.client.react(chat, id, "👍")
        bob.client.react(chat, id, "❤️")
        for (device in listOf(anna, carl)) {
            eventually("Antwort bei ${device.name}") { ("bob" to "Bin dabei") in device.groupTexts(chat) }
            assertEquals(id, device.store.messages(chat).last().content?.replyTo)
        }
        eventually("Reaktionen") { anna.reactions(chat)[id] == Reactions(null, mapOf("carl" to "👍", "bob" to "❤️")) }
        eventually("Reaktionen bei bob") { bob.reactions(chat)[id] == Reactions("❤️", mapOf("carl" to "👍")) }
        carl.client.react(chat, id, "👍")
        eventually("zurückgenommen") { anna.reactions(chat)[id] == Reactions(null, mapOf("bob" to "❤️")) }

        // Bob und Carl kennen sich nur aus der Gruppe. Im Einzelchat steht davon nichts.
        assertFalse(bob.store.contact("carl")!!.listed)
        assertTrue(bob.store.contact("anna")!!.listed)
        assertTrue(bob.store.messages("anna").isEmpty() && bob.store.messages("carl").isEmpty())
        carl.client.sendText("bob", "privat")
        eventually("privat") { bob.texts("carl") == listOf<String?>("privat") }
        assertTrue(bob.store.contact("carl")!!.listed)
        for (device in listOf(anna, bob, carl)) eventually("Postausgang leer") { device.store.outbox().isEmpty() }
    }

    @Test
    fun gruppenfotoLadenAlleObwohlEsEinerSchonHat() = e2e { scope ->
        val (anna, bob, carl) = people(scope, "anna", "bob", "carl")
        val chat = anna.client.createGroup("Fotos", listOf("bob", "carl"))
        eventually("Gruppe") { bob.group(chat) != null && carl.group(chat) != null }
        carl.stop()
        anna.client.sendImage(chat, byteArrayOf(1, 2, 3), 1, 1)
        fun photo(device: Device) = device.store.messages(chat).firstOrNull { it.content is Content.Image }
        eventually("bob hat es") { photo(bob) != null }
        assertContentEquals(byteArrayOf(1, 2, 3), bob.client.loadAttachment(photo(bob)!!))
        assertEquals(1, blobs(this), "nur einmal hochgeladen")
        carl.start(scope)
        eventually("carl hat es") { photo(carl) != null }
        assertContentEquals(byteArrayOf(1, 2, 3), carl.client.loadAttachment(photo(carl)!!))
    }

    /** Kleinstes MP4, das der Reiniger annimmt, mit [secret] als versteckter Angabe und [size] Bytes Bilddaten. */
    private fun mp4(secret: String, size: Int = 10): ByteArray {
        fun box(type: String, vararg parts: ByteArray): ByteArray {
            val body = parts.fold(ByteArray(0)) { all, part -> all + part }
            return java.nio.ByteBuffer.allocate(8).putInt(8 + body.size).put(type.toByteArray()).array() + body
        }
        val handler = box("hdlr", ByteArray(8), "vide".toByteArray(), ByteArray(13))
        return box("moov", box("udta", secret.toByteArray()), box("trak", box("mdia", handler))) + box("mdat", ByteArray(size) { 7 })
    }

    @Test
    fun videoKommtOhneVersteckteAngabenAnUndFehltInDerSicherung() = e2e { scope ->
        val (anna, bob, carl) = people(scope, "anna", "bob", "carl")
        val chat = anna.client.createGroup("Filme", listOf("bob", "carl"))
        eventually("Gruppe") { bob.group(chat) != null && carl.group(chat) != null }
        val original = mp4("GEHEIMER ORT", 11 * 1024 * 1024)
        anna.client.sendVideo(chat, original, 720, 1280, 61_000, byteArrayOf(4, 5))
        fun video(device: Device) = device.store.messages(chat).firstOrNull { it.content is Content.Video }
        for (device in listOf(bob, carl)) {
            eventually("Video bei ${device.name}") { video(device) != null }
            delay(500) // Genug Zeit für einen Abruf, den es nicht geben darf.
            assertFalse(device.client.hasAttachment(video(device)!!))
            val data = device.client.loadAttachment(video(device)!!)
            assertTrue(device.client.hasAttachment(video(device)!!))
            assertEquals(original.size, data.size)
            assertFalse(String(data, 0, 200, Charsets.ISO_8859_1).contains("GEHEIM"))
            val content = video(device)!!.content as Content.Video
            assertEquals(61_000, content.durationMillis)
            assertContentEquals(byteArrayOf(4, 5), content.preview)
        }
        assertEquals(1, blobs(this), "nur einmal hochgeladen")
        assertTrue(bob.backup().size < 1024 * 1024, "Video steckt in der Sicherung")
    }

    /** Wer die App beim Laden verlässt, bricht es nicht ab. Auf dem Server verschwindet das Video erst, wenn es hier liegt. */
    @Test
    fun verlassenesLadenLaeuftWeiterUndLoeschtErstNachDemSpeichern() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val original = mp4("ORT", 1_000)
        anna.client.sendVideo("bob", original, 720, 1280, 61_000, byteArrayOf(4))
        eventually("Video da") { bob.received("anna").any { it.content is Content.Video } }
        val message = bob.received("anna").single { it.content is Content.Video }
        val app = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val loads = AttachmentLoads(app, { MutableStateFlow(true) }, { true }, MutableStateFlow(true), bob.client::loadAttachment)
        val written = CountDownLatch(1)
        val release = CountDownLatch(1)
        bob.images.afterWrite = { written.countDown(); release.await(10, TimeUnit.SECONDS) }
        bob.api.downloadDelay = 500
        val waiting = scope.launch(Dispatchers.IO) { runCatching { loads.load(message) } }
        withContext(Dispatchers.Default) { delay(200) }
        waiting.cancel()
        try {
            assertTrue(written.await(10, TimeUnit.SECONDS), "weiter geladen")
            assertEquals(1, blobs(this), "noch nicht gespeichert, also noch auf dem Server")
            // Auch jetzt gilt die Datei beim Aufräumen als eine, die gerade entsteht.
            val half = bob.images.names().single() + ".part"
            bob.images.afterWrite = {}
            bob.images.write(half, byteArrayOf(9))
            bob.client.deleteOrphanedFiles()
            assertTrue(half in bob.images.names())
            bob.images.delete(half)
        } finally {
            release.countDown()
        }
        assertEquals(original.size, loads.load(message).size)
        eventually("vom Server gelöscht") { blobs(this) == 0 }
        app.cancel()
    }

    /** Zwei Videos laden nacheinander. Vor dem zweiten wird noch einmal gefragt, und dann geht nichts über die Leitung. */
    @Test
    fun wartendesVideoFragtVorDemHerunterladen() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        repeat(2) { anna.client.sendVideo("bob", mp4("ORT", 1_000), 720, 1280, 61_000, byteArrayOf(4)) }
        fun videos() = bob.received("anna").filter { it.content is Content.Video }
        eventually("Videos da") { videos().size == 2 }
        val (first, second) = videos()
        bob.api.downloadDelay = 800
        val loading = scope.async(Dispatchers.IO) { bob.client.loadAttachment(first) }
        withContext(Dispatchers.Default) { delay(200) }
        val asked = CopyOnWriteArrayList<Boolean>()
        assertFailsWith<IOException> {
            bob.client.loadAttachment(second) { asked += loading.isCompleted || bob.client.hasAttachment(first); throw IOException("nicht mehr") }
        }
        assertEquals(listOf(true), asked.toList(), "erst wenn es an der Reihe ist")
        loading.await()
        assertFalse(bob.client.hasAttachment(second))
        eventually("nur das erste ist weg") { blobs(this) == 1 }
    }

    /** Liegt die Datei hier schon, soll sie auf dem Server nicht liegen bleiben, nur weil das Laden gerade endet. */
    @Test
    fun abbruchNachDemSpeichernLoeschtTrotzdemVomServer() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.sendVideo("bob", mp4("ORT", 1_000), 720, 1280, 61_000, byteArrayOf(4))
        eventually("Video da") { bob.received("anna").any { it.content is Content.Video } }
        val video = bob.received("anna").single { it.content is Content.Video }
        var loading: Job? = null
        bob.api.onDeleteBlob = { loading!!.cancel() }
        loading = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) { bob.client.loadAttachment(video) }
        loading.join()
        assertTrue(bob.client.hasAttachment(video))
        assertEquals(0, blobs(this))
    }

    /** Das Handy schlief über die Frist, gelöscht ist noch nichts. */
    @Test
    fun abgelaufenerAnhangOeffnetSichNichtMehr() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.setTimer("bob", 60)
        anna.client.sendImage("bob", byteArrayOf(5), 1, 1)
        fun image() = bob.received("anna").firstOrNull { it.content is Content.Image }
        eventually("Bild da") { image()?.let(bob.client::hasAttachment) == true && blobs(this) == 0 }
        val unread = image()!!
        bob.client.markRead("anna")
        assertContentEquals(byteArrayOf(5), bob.client.loadAttachment(image()!!))
        clock.advance(Duration.ofSeconds(60))
        // Auch mit einem Stand von vor dem Lesen, wie ihn ein offenes Bild noch haben kann.
        for (message in listOf(unread, image()!!)) assertFailsWith<AttachmentUnavailableException> { bob.client.loadAttachment(message) }
        assertTrue(image() != null, "gelöscht wird erst beim Aufräumen")
    }

    /** Ein Video darf groß sein. Solange es lädt, kommen Fotos trotzdem an. */
    @Test
    fun ladendesVideoHaeltKeinFotoAuf() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.sendVideo("bob", mp4("ORT", 1_000), 720, 1280, 61_000, byteArrayOf(4))
        eventually("Video da") { bob.received("anna").any { it.content is Content.Video } }
        val video = bob.received("anna").single { it.content is Content.Video }
        bob.api.downloadDelay = 60_000
        val loading = scope.launch(Dispatchers.IO) { runCatching { bob.client.loadAttachment(video) } }
        withContext(Dispatchers.Default) { delay(300) }
        bob.api.downloadDelay = 0
        anna.client.sendImage("bob", byteArrayOf(5), 1, 1)
        eventually("Foto geladen") { bob.received("anna").any { it.content is Content.Image && bob.client.hasAttachment(it) } }
        loading.cancel()
    }

    @Test
    fun unlesbaresOderZuGrossesVideoWirdNichtGesendet() = e2e { scope ->
        val (anna) = people(scope, "anna", "bob")
        eventually("Name verschickt") { anna.store.outbox().isEmpty() }
        assertFailsWith<UncleanVideoException> { anna.client.sendVideo("bob", ByteArray(100), 1, 1, 1, byteArrayOf(1)) }
        assertFailsWith<VideoTooLargeException> { anna.client.sendVideo("bob", ByteArray(29 * 1024 * 1024 + 1), 1, 1, 1, byteArrayOf(1)) }
        assertTrue(anna.store.messages("bob").isEmpty())
        assertTrue(anna.store.outbox().isEmpty())
    }

    @Test
    fun einladungVonUnbekanntenFragtErst() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        val carl = device("carl").start(scope)
        for (name in listOf("bob", "carl")) anna.client.addContact(name)
        val chat = anna.client.createGroup("Fremde", listOf("bob", "carl"))
        eventually("eingeladen") { listOf(bob, carl).all { it.group(chat)?.status == GroupStatus.INVITED } }
        assertFailsWith<IllegalArgumentException> { bob.client.sendText(chat, "zu früh") }
        val early = anna.client.sendText(chat, "Schon da?")
        eventually("angekommen") { anna.store.outgoing(early)!!.state == MessageState.DELIVERED }
        // Vor dem Beitritt ist von Fremden nichts zu sehen, auch nicht in Vorschau oder Mitteilung.
        for (device in listOf(bob, carl)) assertTrue(device.groupTexts(chat).isEmpty())
        bob.client.acceptGroup(chat.substring(1))
        assertEquals(listOf("anna" to "Schon da?"), bob.groupTexts(chat))
        bob.client.sendText(chat, "Hallo")
        eventually("Hallo") { ("bob" to "Hallo") in anna.groupTexts(chat) }
        carl.client.declineGroup(chat.substring(1))
        assertNull(carl.group(chat))
        assertTrue(carl.store.messages(chat).isEmpty())
        eventually("carl fehlt") { listOf(anna, bob).all { it.group(chat)!!.members == listOf("anna", "bob") } }
    }

    @Test
    fun hinzufuegenEntfernenVerlassenUndUebergeben() = e2e { scope ->
        val (anna, bob, carl, dora) = people(scope, "anna", "bob", "carl", "dora")
        val chat = anna.client.createGroup("Runde", listOf("bob", "carl"))
        val id = chat.substring(1)
        eventually("Gruppe") { bob.group(chat) != null && carl.group(chat) != null }
        anna.client.sendText(chat, "vor dora")
        eventually("vor dora") { carl.groupTexts(chat).size == 1 }
        anna.client.addMembers(id, listOf("dora"))
        anna.client.renameGroup(id, "Neue Runde")
        eventually("dora da") { listOf(bob, carl, dora).all { it.group(chat)?.let { g -> g.members.size == 4 && g.name == "Neue Runde" } == true } }
        dora.client.sendText(chat, "Hallo, ich bin neu")
        eventually("alle lesen dora") { listOf(anna, bob, carl).all { ("dora" to "Hallo, ich bin neu") in it.groupTexts(chat) } }
        assertTrue(dora.groupTexts(chat).none { it.second == "vor dora" })

        anna.client.removeMember(id, "carl")
        eventually("carl draußen") { carl.group(chat)!!.status == GroupStatus.REMOVED && "carl" !in bob.group(chat)!!.members }
        assertFailsWith<IllegalArgumentException> { carl.client.sendText(chat, "ich noch") }
        assertFailsWith<IllegalArgumentException> { bob.client.removeMember(id, "dora") }

        anna.client.leaveGroup(id)
        eventually("bob verwaltet") { listOf(bob, dora).all { it.group(chat)!!.let { g -> g.admin == "bob" && g.members == listOf("bob", "dora") } } }
        bob.client.sendText(chat, "ohne anna und carl")
        eventually("dora liest") { ("bob" to "ohne anna und carl") in dora.groupTexts(chat) }
        dora.client.leaveGroup(id)
        eventually("dora weg") { bob.group(chat)!!.members == listOf("bob") }
        for (device in listOf(anna, carl)) assertTrue(device.groupTexts(chat).none { it.second.startsWith("ohne") })
        assertEquals(
            listOf(Content.GroupChange.JOINED, Content.GroupChange.ADDED, Content.GroupChange.RENAMED, Content.GroupChange.REMOVED,
                Content.GroupChange.LEFT, Content.GroupChange.ADMIN, Content.GroupChange.LEFT),
            bob.changes(chat),
        )

        // Carl kann wieder dazukommen, auch durch den neuen Verwalter.
        bob.client.addContact("carl")
        bob.client.addMembers(id, listOf("carl"))
        eventually("carl eingeladen") { carl.group(chat)!!.status == GroupStatus.INVITED }
        carl.client.declineGroup(id)
        assertNull(carl.group(chat))
    }

    @Test
    fun faelschungenInGruppenBleibenWirkungslos() = e2e { scope ->
        val (anna, bob, carl, eva) = people(scope, "anna", "bob", "carl", "eva")
        val chat = anna.client.createGroup("Echt", listOf("bob", "carl"))
        val id = chat.substring(1)
        eventually("Gruppe") { bob.group(chat) != null && carl.group(chat) != null }
        val real = anna.client.sendText(chat, "Original")
        eventually("Original") { carl.groupTexts(chat).size == 1 }
        val before = carl.group(chat)

        carl.client.addContact("bob")
        carl.client.addContact("eva")
        bob.forge("carl", id, "f1", Content.GroupState("Gekapert", listOf("bob", "carl"), "bob", 99))
        bob.forge("carl", id, real, Content.Text("Verfälscht"))
        bob.forge("carl", id, "f2", Content.InGroup(id, "x", Content.Text("verschachtelt")))
        bob.forge("carl", id, "f3", Content.GroupNotice(Content.GroupChange.REMOVED, listOf("anna")))
        eva.client.addContact("carl")
        eva.forge("carl", id, "f4", Content.Text("Ich gehöre nicht dazu"))
        eva.forge("carl", id, "f5", Content.GroupLeave)
        eva.forge("carl", "../böse", "f6", Content.Text("x"))
        bob.client.sendText("carl", "danach")
        eva.client.sendText("carl", "danach")
        eventually("alles verarbeitet") { carl.texts("bob") == listOf<String?>("danach") && carl.texts("eva") == listOf<String?>("danach") }
        assertEquals(before, carl.group(chat))
        assertEquals(listOf("anna" to "Original"), carl.groupTexts(chat))
        assertEquals(listOf(Content.GroupChange.JOINED), carl.changes(chat))
    }

    @Test
    fun nachrichtUeberholtDieEinladungUndGehtNichtVerloren() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val carl = device("carl").start(scope)
        carl.store.saveContact(Contact("anna"))
        // Anna erreicht Carl vorerst nicht.
        anna.store.saveContact(Contact("carl"))
        anna.api.onBundle = { bundle -> if (bundle.accountId == carl.store.accountId()) throw IllegalStateException("gestört") else bundle }
        val chat = anna.client.createGroup("Eilig", listOf("bob", "carl"))
        eventually("bob") { bob.group(chat) != null }
        bob.client.sendText(chat, "Ich war schneller")
        eventually("bei anna") { ("bob" to "Ich war schneller") in anna.groupTexts(chat) }
        eventually("bei carl angekommen") { bob.sent(chat).last().state == MessageState.DELIVERED }
        assertNull(carl.group(chat))
        assertTrue(carl.store.messages(chat).isEmpty())
        anna.api.onBundle = { it }
        anna.client.sendText(chat, "Jetzt aber")
        eventually("beides da") {
            carl.groupTexts(chat).toSet() == setOf("bob" to "Ich war schneller", "anna" to "Jetzt aber")
        }
    }

    @Test
    fun neuerSchluesselEinesMitgliedsHaeltDieAnderenNichtAuf() = e2e { scope ->
        val (anna, bob, carl) = people(scope, "anna", "bob", "carl")
        val chat = anna.client.createGroup("Schlüssel", listOf("bob", "carl"))
        eventually("Gruppe") { bob.group(chat) != null && carl.group(chat) != null }
        bob.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
        val newBob = device("bob").start(scope)
        val id = anna.client.sendText(chat, "Wer liest das?")
        eventually("carl liest") { carl.groupTexts(chat).size == 1 }
        eventually("bob wartet") {
            anna.store.deliveries(chat, id).associate { it.member to it.state } ==
                mapOf("bob" to MessageState.BLOCKED_GROUP_KEY, "carl" to MessageState.DELIVERED)
        }
        assertEquals(MessageState.SENT, anna.store.outgoing(id)!!.state)
        assertTrue(anna.client.verifyScan("bob", newBob.store.identityKeyPair.publicKey.serialize()))
        eventually("zugestellt") { anna.store.outgoing(id)!!.state == MessageState.DELIVERED }
        // Das neue Handy kannte die Gruppe nicht. Nach dem Scannen lädt Annas Handy es wieder ein.
        eventually("eingeladen") { newBob.group(chat)?.status == GroupStatus.INVITED }
        newBob.client.acceptGroup(chat.substring(1))
        assertEquals(listOf("anna" to "Wer liest das?"), newBob.groupTexts(chat))
        assertTrue(newBob.store.messages("anna").isEmpty())
        assertEquals(listOf(Content.GroupChange.JOINED), carl.changes(chat))
    }

    @Test
    fun selbstloeschenGiltFuerDieGanzeGruppe() = e2e { scope ->
        val (anna, bob, carl) = people(scope, "anna", "bob", "carl")
        val chat = anna.client.createGroup("Kurz", listOf("bob", "carl"))
        eventually("Gruppe") { bob.group(chat) != null && carl.group(chat) != null }
        assertFailsWith<IllegalArgumentException> { bob.client.setTimer(chat, 60) }
        anna.client.setTimer(chat, 60)
        eventually("Zeit gilt") { bob.group(chat)!!.timer == 60 && carl.group(chat)!!.timer == 60 }
        val id = bob.client.sendText(chat, "vergeht")
        eventually("alle") { listOf(anna, carl).all { ("bob" to "vergeht") in it.groupTexts(chat) } }
        eventually("zugestellt") { bob.store.outgoing(id)!!.state == MessageState.DELIVERED }
        for (device in listOf(anna, carl)) device.client.markRead(chat)
        clock.advance(Duration.ofMinutes(2))
        for (device in listOf(anna, bob, carl)) {
            device.client.deleteExpired()
            assertTrue(device.groupTexts(chat).isEmpty())
        }
        assertTrue(bob.store.deliveries(chat, id).isEmpty())
    }

    @Test
    fun volleGruppeMitFuenfzig() = e2e { scope ->
        val names = List(Group.MAX_MEMBERS) { "p%02d".format(it) }
        val all = names.map { name ->
            clock.advance(Duration.ofSeconds(10))
            device(name).start(scope)
        }
        val admin = all[0]
        for (name in names.drop(1)) {
            clock.advance(Duration.ofSeconds(2))
            admin.client.addContact(name)
        }
        assertFailsWith<IllegalArgumentException> { admin.client.createGroup("zu voll", names.drop(1) + "noch_wer") }
        val start = System.nanoTime()
        val chat = admin.client.createGroup("Verein", names.drop(1))
        val ids = List(10) { admin.client.sendText(chat, "Nachricht $it") }
        // Eine Hälfte tritt sofort bei, die andere erst, wenn schon alles auf ihrem Handy wartet.
        fun join(devices: List<Device>) = devices.forEach { it.client.acceptGroup(chat.substring(1)) }
        val (soon, late) = all.drop(1).chunked(25)
        eventually("eingeladen", 40) { soon.all { it.group(chat) != null } }
        join(soon)
        eventually("zugestellt", 40) { ids.all { admin.store.outgoing(it)!!.state == MessageState.DELIVERED } }
        join(late)
        eventually("alle haben alles", 40) { all.drop(1).all { it.groupTexts(chat).size == 10 } }
        println("50 Handys, 10 Nachrichten: ${(System.nanoTime() - start) / 1_000_000} ms")
        for (device in all.drop(1)) assertEquals(List(10) { "Nachricht $it" }, device.groupTexts(chat).map { it.second })
    }

    // --- Sicherung ---

    private val code = testCode
    @Test
    fun umzugMitSicherungBehaeltAllesUndLaeuftWeiter() = e2e { scope ->
        val (anna, bob, carl) = people(scope, "anna", "bob", "carl")
        val chat = anna.client.createGroup("Runde", listOf("bob", "carl"))
        eventually("Gruppe da") { listOf(bob, carl).all { it.group(chat) != null } }
        assertTrue(anna.client.verify("bob", anna.store.contact("bob")!!.identityKey!!))
        anna.client.setNickname("bob", "Bob Arbeit")
        anna.client.sendImage("bob", byteArrayOf(1, 2, 3), 1, 1)
        val id = anna.client.sendText(chat, "Hallo Runde")
        bob.client.sendText("anna", "Moin")
        eventually("Moin da") { "Moin" in anna.texts("bob") }
        eventually("in der Gruppe da") { listOf(bob, carl).all { "anna" to "Hallo Runde" in it.groupTexts(chat) } }
        bob.client.react(chat, id, "👍")
        eventually("Reaktion da") { anna.reactions(chat)[id]?.others == mapOf("bob" to "👍") }
        eventually("alles zugestellt") { anna.store.outbox().isEmpty() && states(anna.sent("bob")) == setOf(MessageState.DELIVERED) }
        anna.client.setTimer("carl", 60)
        anna.client.sendText("carl", "verschwindet")
        val file = anna.backup(mapOf("hintergrund" to byteArrayOf(7)))
        assertEquals("anna", anna.backups.check(ByteArrayInputStream(file), code).username)
        // Nach der Sicherung ändert sich noch etwas, das ihr fehlt.
        anna.client.renameGroup(chat.substring(1), "Neue Runde")
        eventually("umbenannt") { bob.group(chat)?.name == "Neue Runde" }
        eventually("Postausgang leer") { anna.store.outbox().isEmpty() }

        val phone = empty("anna")
        val extras = phone.backups.restore(ByteArrayInputStream(file), code).extras
        assertContentEquals(byteArrayOf(7), extras["hintergrund"])
        assertNull(phone.store.username())
        assertEquals("anna", phone.client.restoring())
        assertTrue(phone.client.restoreAccount())
        assertNull(phone.client.restoring())
        assertEquals("anna", phone.store.username())
        assertEquals(code, phone.store.backupCode())
        eventually("altes Handy abgemeldet") { anna.client.connection.value == ConnectionState.ACCOUNT_REVOKED }

        assertEquals("Bob Arbeit", phone.store.contact("bob")!!.nickname)
        assertTrue(phone.store.contact("bob")!!.verified)
        assertEquals(listOf<String?>("Moin"), phone.texts("bob"))
        assertContentEquals(byteArrayOf(1, 2, 3), phone.client.loadAttachment(phone.sent("bob").single()))
        assertEquals(mapOf("bob" to "👍"), phone.reactions(chat)[id]?.others)
        assertTrue(phone.store.messages("carl").none { (it.content as? Content.Text)?.text == "verschwindet" })

        phone.start(scope)
        eventually("Gruß weg") { phone.store.outbox().isEmpty() }
        // Der Gruß ist nirgends zu sehen.
        assertEquals(1, bob.received("anna").size)
        bob.client.sendText("anna", "neu?")
        eventually("neues Handy liest") { phone.texts("bob") == listOf<String?>("Moin", "neu?") }
        phone.client.sendText("bob", "ja")
        eventually("bob liest") { bob.texts("anna").last() == "ja" }
        assertNull(bob.store.contact("anna")!!.pendingIdentityKey)
        // Gruppe verwalten geht weiter, obwohl die Sicherung einen alten Stand hat.
        carl.client.sendText(chat, "noch da?")
        eventually("Gruppe kommt an") { "carl" to "noch da?" in phone.groupTexts(chat) }
        phone.client.renameGroup(chat.substring(1), "Letzte Runde")
        eventually("neuer Name überall") { listOf(bob, carl).all { it.group(chat)?.name == "Letzte Runde" } }
    }

    @Test
    fun selbeSicherungGiltAuchEinZweitesMal() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.sendText("bob", "eins")
        eventually("eins") { bob.texts("anna").size == 1 && anna.store.outbox().isEmpty() }
        val file = anna.backup()
        anna.stop()
        val second = empty("anna").also { it.backups.restore(ByteArrayInputStream(file), code) }
        assertTrue(second.client.restoreAccount())
        second.start(scope)
        second.client.sendText("bob", "zwei")
        eventually("zwei") { bob.texts("anna") == listOf<String?>("eins", "zwei") }
        val third = empty("anna").also { it.backups.restore(ByteArrayInputStream(file), code) }
        assertTrue(third.client.restoreAccount())
        third.start(scope)
        eventually("zweites abgemeldet") { second.client.connection.value == ConnectionState.ACCOUNT_REVOKED }
        eventually("Gruß weg") { third.store.outbox().isEmpty() }
        bob.client.sendText("anna", "drei")
        eventually("drei") { third.texts("bob") == listOf<String?>("drei") }
        assertEquals(2, count("accounts"))
    }

    @Test
    fun wasAufDasAlteHandyWarteteGiltAlsNichtZugestellt() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        anna.client.sendText("bob", "eins")
        eventually("eins") { bob.texts("anna").size == 1 && anna.store.outbox().isEmpty() }
        val file = anna.backup()
        anna.stop()
        val id = bob.client.sendText("anna", "ins Leere")
        eventually("wartet") { count("envelopes") == 1 }
        val phone = empty("anna").also { it.backups.restore(ByteArrayInputStream(file), code) }
        assertTrue(phone.client.restoreAccount())
        eventually("bob weiß es") { bob.store.outgoing(id)!!.state == MessageState.NOT_DELIVERED }
        phone.start(scope)
        eventually("Gruß weg") { phone.store.outbox().isEmpty() }
        bob.client.resend(id)
        eventually("doch noch da") { phone.texts("bob") == listOf<String?>("ins Leere") }
    }

    @Test
    fun verloreneAntwortBeimUmzugSchadetNicht() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val file = anna.backup()
        val phone = empty("anna").also { it.backups.restore(ByteArrayInputStream(file), code) }
        phone.api.afterRestore = { phone.api.afterRestore = {}; throw IOException("weg") }
        assertFailsWith<IOException> { phone.client.restoreAccount() }
        assertEquals("anna", phone.client.restoring())
        assertTrue(phone.client.restoreAccount())
        phone.start(scope)
        phone.client.sendText("bob", "da")
        eventually("da") { bob.texts("anna") == listOf<String?>("da") }
    }

    @Test
    fun sicherungEinesGeloeschtenKontosBringtNurDieChatsZurueck() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val chat = anna.client.createGroup("Runde", listOf("bob"))
        anna.client.sendText("bob", "eins")
        eventually("eins") { bob.texts("anna").size == 1 && anna.store.outbox().isEmpty() }
        val file = anna.backup()
        anna.stop()
        anna.client.deleteAccount()
        val phone = empty("anna").also { it.backups.restore(ByteArrayInputStream(file), code) }
        assertFalse(phone.client.restoreAccount())
        assertFailsWith<ApiRejected> { phone.client.register(invite(), "anna") }
        assertEquals("anna", phone.client.restoring())
        phone.client.register(invite(), "anna2")
        assertNull(phone.client.restoring())
        assertEquals(code, phone.store.backupCode())
        assertEquals("eins", (phone.sent("bob").single().content as Content.Text).text)
        assertEquals(GroupStatus.REMOVED, phone.group(chat)!!.status)
        phone.start(scope)
        phone.client.sendText("bob", "bin jetzt anna2")
        eventually("bob liest") { bob.texts("anna2") == listOf<String?>("bin jetzt anna2") }
    }

    @Test
    fun falscherCodeUndKaputteDateiAendernNichts() = e2e { _ ->
        val anna = device("anna")
        val file = anna.backup()
        val phone = empty("anna")
        fun fails(data: ByteArray, with: String = code) {
            assertFailsWith<BackupUnreadableException> { phone.backups.restore(ByteArrayInputStream(data), with) }
            assertNull(phone.client.restoring())
            assertTrue(phone.store.contacts().isEmpty())
        }
        fails(file, BackupCode.create())
        fails(file.copyOf(file.size - 1))
        fails(file + 0)
        fails(file.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
        assertFailsWith<IllegalStateException> { anna.backups.restore(ByteArrayInputStream(file), code) }
        assertEquals("anna", anna.store.username())
    }

    @Test
    fun fremderKannKeinKontoUebernehmen() = serverTest {
        val anna = user("anna")
        val eve = TestUser("eve")
        suspend fun restore(keys: TestUser, signer: TestUser, nonce: ByteArray) = post(
            "/v1/account/restore",
            RestoreRequest("anna", nonce, signer.engine.signRestore("anna", nonce), eve.engine.authPublicKey(), keys.keys),
        ).status.value
        assertEquals(401, restore(eve, eve, nonce("anna")))
        assertEquals(400, restore(eve, anna, nonce("anna")))
        assertEquals(401, restore(anna, anna, nonce("bob")))
        // Eine Unterschrift für die Anmeldung taugt nicht für den Umzug.
        val nonce = nonce("anna")
        val login = RestoreRequest("anna", nonce, anna.engine.signChallenge("anna", nonce), eve.engine.authPublicKey(), anna.keys)
        assertEquals(401, post("/v1/account/restore", login).status.value)
        assertEquals(200, keys("anna", anna.token).status.value)
        val used = nonce("anna")
        assertEquals(200, restore(anna, anna, used))
        assertEquals(401, keys("anna", anna.token).status.value)
    }

    @Test
    fun blockierungenZiehenMitUm() = e2e { scope ->
        val (anna, bob, carl) = people(scope, "anna", "bob", "carl")
        anna.client.setBlocked("bob", true)
        carl.client.setBlocked("anna", true)
        val file = anna.backup()
        val phone = empty("anna").also { it.backups.restore(ByteArrayInputStream(file), code) }
        assertTrue(phone.client.restoreAccount())
        phone.start(scope)
        assertEquals(2, count("blocks"))
        phone.client.sendText("carl", "hörst du mich?")
        val id = bob.client.sendText("anna", "und du?")
        eventually("abgeschickt") { bob.store.outgoing(id)!!.state == MessageState.SENT && phone.store.outbox().isEmpty() }
        assertTrue(carl.received("anna").isEmpty() && phone.received("bob").isEmpty())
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
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
        val newBob = device("bob").start(scope)
        anna.client.sendImage("bob", byteArrayOf(4, 5), 1, 1)
        eventually("blockiert") { states(anna.sent("bob")) == setOf(MessageState.BLOCKED_KEY_CHANGE) }
        dir.resolve("blobs").toFile().listFiles()!!.forEach { it.delete() }
        anna.client.confirmNewKey("bob")
        eventually("da") { newBob.received("anna").size == 1 }
        assertContentEquals(byteArrayOf(4, 5), newBob.client.loadAttachment(newBob.received("anna").single()))
    }

    // --- Anrufe ---

    private fun offer(id: String = "ruf") = CallSignal(id, CallSignal.Kind.OFFER, sdp = "ton")

    private fun CoroutineScope.signals(device: Device): MutableList<List<IncomingSignal>> {
        val seen = java.util.Collections.synchronizedList(mutableListOf<List<IncomingSignal>>())
        launch(Dispatchers.Unconfined) { device.client.calls.collect { seen += it } }
        return seen
    }

    @Test
    fun anrufsignalKommtAnUndHinterlaesstNichts() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob")
        bob.client.addContact("anna")
        val seen = scope.signals(bob)
        assertTrue(anna.client.sendCall("bob", offer()))
        eventually("klingelt") { seen.flatten() == listOf(IncomingSignal("anna", offer())) }
        eventually("Server leer") { count("envelopes") == 0 }
        eventually("Postausgang leer") { anna.store.outbox().isEmpty() }
        assertEquals(emptyList(), bob.store.messages("anna") + bob.store.reactions("anna"))
        assertEquals(emptyList(), anna.store.messages("bob") + anna.store.reactions("bob"))
        assertEquals(emptyList(), anna.store.messages("!call") + anna.store.reactions("!call"))
    }

    @Test
    fun wartendeSignaleKommenGemeinsamAn() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob")
        anna.client.addContact("bob")
        bob.client.addContact("anna")
        val seen = scope.signals(bob)
        val end = CallSignal("ruf", CallSignal.Kind.END, reason = EndReason.MISSED)
        anna.client.sendCall("bob", offer())
        anna.client.sendCall("bob", end)
        eventually("liegt beim Server") { count("envelopes") >= 2 && anna.store.outbox().isEmpty() }
        clock.advance(Duration.ofSeconds(95))
        bob.start(scope)
        eventually("da") { seen.isNotEmpty() }
        // Wie lange es her ist, sagt der Server. Auf die Uhr des Anrufers kommt es nicht an.
        assertEquals(listOf(listOf(IncomingSignal("anna", offer(), 95_000), IncomingSignal("anna", end, 95_000))), seen.toList())
    }

    @Test
    fun nurKontakteKoennenAnrufen() = e2e { scope ->
        val anna = device("anna").start(scope)
        val bob = device("bob").start(scope)
        anna.client.addContact("bob")
        val seen = scope.signals(bob)
        anna.client.sendCall("bob", offer("fremd"))
        eventually("abgeholt") { count("envelopes") == 0 && anna.store.outbox().isEmpty() }
        assertTrue(bob.store.contacts().none { it.username == "anna" && it.listed && !it.request })
        anna.client.sendText("bob", "hallo")
        eventually("Anfrage") { bob.store.contact("anna")?.request == true }
        anna.client.sendCall("bob", offer("anfrage"))
        eventually("abgeholt") { count("envelopes") == 0 && anna.store.outbox().isEmpty() }
        bob.client.acceptRequest("anna")
        anna.client.sendCall("bob", offer("kontakt"))
        eventually("klingelt") { seen.flatten().isNotEmpty() }
        assertEquals(listOf("kontakt"), seen.flatten().map { it.signal.id })
        bob.client.setBlocked("anna", true)
        anna.client.sendCall("bob", offer("blockiert"))
        eventually("verschickt") { anna.store.outbox().isEmpty() }
        delay(300)
        assertEquals(listOf("kontakt"), seen.flatten().map { it.signal.id })
        assertFalse(bob.client.sendCall("anna", offer("zurueck")))
    }

    @Test
    fun geaenderterSchluesselVerhindertAnrufe() = e2e { scope ->
        val anna = device("anna").start(scope)
        device("bob")
        anna.client.addContact("bob")
        eventually("Name verschickt") { anna.store.outbox().isEmpty() }
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
        val newBob = device("bob").start(scope)
        newBob.client.addContact("anna")
        val seen = scope.signals(anna)
        newBob.client.sendCall("anna", offer("neu"))
        eventually("Schlüssel fällt auf") { anna.store.contact("bob")?.pendingIdentityKey != null }
        eventually("abgeholt") { count("envelopes") == 0 }
        assertEquals(emptyList(), seen.flatten())
        assertFalse(anna.client.sendCall("bob", offer()))
        assertEquals(emptyList(), anna.store.outbox())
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
            eventually("liegt auf dem Server") { count("envelopes") == 2 }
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

    @Test
    fun zuLangeAnrufkennungWirdUebergangen() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val seen = scope.signals(bob)
        anna.client.sendCall("bob", offer("x".repeat(65)))
        anna.client.sendCall("bob", offer("x".repeat(64)))
        eventually("klingelt") { seen.flatten().isNotEmpty() }
        assertEquals(listOf(64), seen.flatten().map { it.signal.id.length })
    }

    @Test
    fun gruppenhinweiseImEinzelchatSindKeineSystemzeilen() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        fun send(id: String, content: Content) {
            anna.store.saveMessage(StoredMessage(id, "bob", true, content, MessageState.WAITING, 1, true))
            anna.store.putOutbox(OutboxItem(id, "bob", null))
        }
        send("h1", Content.GroupNotice(Content.GroupChange.REMOVED, listOf("carl")))
        send("h2", Content.GroupState("Falsch", listOf("anna", "bob"), "anna", 1))
        send("h3", Content.GroupLeave)
        anna.client.sendText("bob", "danach")
        eventually("angekommen") { bob.texts("anna").contains("danach") }
        assertEquals(listOf(Content.Unknown, Content.Unknown, Content.Unknown, Content.Text("danach")), bob.received("anna").map { it.content })
    }

    @Test
    fun absenderMitInternemNamenWirdVerworfen() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        bob.api.onIncoming = { frame -> if (frame is ServerFrame.Deliver) ServerFrame.Deliver(frame.id, "#0123456789abcdef", frame.fromAccountId, frame.type, frame.body, frame.age) else frame }
        val before = bob.store.contacts().map { it.username }
        anna.client.sendText("bob", "x")
        delay(1_000)
        assertEquals(before, bob.store.contacts().map { it.username })
        assertTrue(bob.store.messages("#0123456789abcdef").isEmpty())
    }

    /** Sonst könnte ein übernommener Server als Verwalter auftreten und sich selbst in Gruppen setzen. */
    @Test
    fun unbestaetigterSchluesselAendertKeineGruppe() = e2e { scope ->
        val (anna, bob, carl) = people(scope, "anna", "bob", "carl")
        val chat = anna.client.createGroup("Echt", listOf("bob", "carl"))
        val id = chat.substring(1)
        eventually("Gruppe") { bob.group(chat) != null && carl.group(chat) != null }
        device("eva")
        anna.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke("anna")
        val newAnna = device("anna").start(scope)
        newAnna.client.addContact("bob")
        // Eine Gruppe von 1.14, für die noch niemand bürgt. Sonst reicht die Bestätigung nicht, siehe GroupKeysEndToEndTest.
        bob.store.saveGroup(bob.group(chat)!!.copy(keys = emptyMap()))
        val before = bob.group(chat)
        newAnna.forge("bob", id, "u1", Content.GroupState("Gekapert", listOf("anna", "bob", "carl", "eva"), "anna", 50))
        newAnna.client.sendText("bob", "danach")
        eventually("angekommen") { bob.texts("anna").contains("danach") }
        assertNotNull(bob.store.contact("anna")!!.pendingIdentityKey)
        assertEquals(before, bob.group(chat))
        assertTrue(bob.client.confirmNewKey("anna"))
        eventually("nach der Bestätigung gilt es") { bob.group(chat)?.name == "Gekapert" }
        assertEquals(listOf("anna", "bob", "carl", "eva"), bob.group(chat)!!.members)
    }

    @Test
    fun unbestaetigterSchluesselAendertWederNamenNochTimer() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val chat = anna.client.createGroup("Echt", listOf("bob"))
        eventually("Gruppe") { bob.group(chat) != null }
        val newAnna = replaced(anna, scope)
        bob.store.saveGroup(bob.group(chat)!!.copy(keys = emptyMap()))
        val before = bob.store.contact("anna")!!.name
        for (n in 1..3) {
            newAnna.store.saveMessage(StoredMessage("n$n", "bob", true, Content.InGroup(chat.substring(1), "n$n", Content.Text("x"), "Falsch"), MessageState.WAITING, 1, true))
            newAnna.store.putOutbox(OutboxItem("n$n", "bob", null))
        }
        newAnna.client.setTimer("bob", 60)
        newAnna.client.sendText("bob", "danach")
        eventually("angekommen") { bob.texts("anna").contains("danach") }
        assertNotNull(bob.store.contact("anna")!!.pendingIdentityKey)
        assertEquals(before, bob.store.contact("anna")!!.name)
        assertNull(bob.store.contact("anna")!!.timer)
        // Ihr neues Handy stellt sich dazu selbst vor, je nach Reihenfolge davor oder danach.
        val names = bob.store.reactions("?key:anna").map { (it.content as Content.Reaction).name }
        assertEquals(1, names.count { it == "Falsch" }, "derselbe Name wartet nur einmal: $names")
        assertTrue(bob.client.confirmNewKey("anna"))
        assertEquals(names.last(), bob.store.contact("anna")!!.name)
        assertEquals(60, bob.store.contact("anna")!!.timer)
        assertTrue(bob.received("anna").any { it.content == Content.Timer(60) })
    }

    /** Sonst löschte sich bei Bob nichts mehr, obwohl Anna seine Einstellung sieht. */
    @Test
    fun eigenerTimerGiltVorEinemAelterenWartenden() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val newAnna = replaced(anna, scope)
        newAnna.client.setTimer("bob", 60)
        newAnna.client.setTimer("bob", null)
        eventually("beide warten") { bob.store.messages("?key:anna").size == 2 }
        bob.client.setTimer("anna", 3600)
        assertTrue(bob.client.confirmNewKey("anna"))
        assertEquals(3600, bob.store.contact("anna")!!.timer)
        eventually("Anna sieht dasselbe") { newAnna.store.contact("bob")!!.timer == 3600 }
        assertTrue(bob.received("anna").none { it.content is Content.Timer })
    }

    /** Er geht nach dem Bestätigen erst hinaus und ist damit bei Anna der letzte, auch wenn er früher eingestellt wurde. */
    @Test
    fun eigenerNochNichtVerschickterTimerGilt() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val newAnna = replaced(anna, scope)
        bob.stop()
        bob.client.setTimer("anna", 60)
        clock.advance(Duration.ofSeconds(5))
        newAnna.client.setTimer("bob", 3600)
        eventually("verschickt") { newAnna.sent("bob").any { it.content is Content.Timer && it.state == MessageState.SENT } }
        bob.start(scope)
        eventually("wartet") { bob.store.messages("?key:anna").isNotEmpty() }
        assertTrue(bob.client.confirmNewKey("anna"))
        assertEquals(60, bob.store.contact("anna")!!.timer)
        eventually("Anna sieht dasselbe") { newAnna.store.contact("bob")!!.timer == 60 }
    }

    /** Ist der Platz auf dem Server voll, scheitert nur das eine Bild. */
    @Test
    fun vollerSpeicherHaeltAndereNachrichtenNichtAuf() = e2e(Limits(blobBytesPerAccount = 100)) { scope ->
        val (anna, bob, carl) = people(scope, "anna", "bob", "carl")
        val chat = anna.client.createGroup("Zwei", listOf("bob", "carl"))
        val before = anna.api.uploads
        anna.client.sendImage(chat, ByteArray(500), 1, 1)
        anna.client.sendImage("bob", ByteArray(500), 1, 1)
        anna.client.sendText("bob", "danach")
        anna.client.sendText("carl", "auch")
        eventually("Texte da") { bob.texts("anna").contains("danach") && carl.texts("anna").contains("auch") }
        for (to in listOf(chat, "bob")) assertEquals(MessageState.NOT_DELIVERED, anna.sent(to).single { it.content is Content.Image }.state)
        assertEquals(2, anna.api.uploads - before, "je Bild nur ein Versuch")
    }

    @Test
    fun ablehnenUndGeheimcodeVergessenLoeschenAuchWartendes() = e2e { scope ->
        val (anna, bob) = people(scope, "anna", "bob")
        val newAnna = replaced(anna, scope)
        suspend fun held() {
            newAnna.client.setTimer("bob", 60)
            eventually("wartet") { bob.store.messages("?key:anna").isNotEmpty() }
        }
        held()
        bob.store.setHidden("anna", true)
        bob.client.deleteHidden()
        assertTrue(bob.store.messages("?key:anna").isEmpty())
        newAnna.client.setTimer("bob", null)
        held()
        bob.client.declineRequest("anna")
        assertTrue(bob.store.messages("?key:anna").isEmpty())
    }
}

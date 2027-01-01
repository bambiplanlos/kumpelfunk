package de.kumpelfunk.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.kumpelfunk.app.data.SqlKumpelfunkStore
import de.kumpelfunk.core.client.KumpelfunkClient
import de.kumpelfunk.core.client.fingerprint
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.Ciphertext
import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.net.ServerApi
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.InMemoryImageFiles
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.KeyUpload
import de.kumpelfunk.core.wire.OneTimeKey
import de.kumpelfunk.core.wire.ReceiptKind
import de.kumpelfunk.core.wire.RegisterRequest
import de.kumpelfunk.core.wire.RegisterResponse
import de.kumpelfunk.core.wire.RelayResponse
import de.kumpelfunk.core.wire.ServerFrame
import de.kumpelfunk.core.wire.SignedKeysUpload
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Clock
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage

/**
 * Fremde Schlüssel und verlorene Sitzungen mit dem echten Speicher der App. Ausführlicher prüfen das am PC
 * CryptoEngineTest und ForeignKeyEndToEndTest. Der Server ist hier nur ein Postfach im Arbeitsspeicher.
 */
@RunWith(AndroidJUnit4::class)
class ForeignKeyDeviceTest {
    private val dir = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "foreign-key-test")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val post = Post()
    private val phones = mutableListOf<Phone>()

    @Before
    fun before() { dir.deleteRecursively(); dir.mkdirs() }

    @After
    fun after() {
        runBlocking { for (phone in phones) phone.stop() }
        scope.cancel()
        for (phone in phones) phone.store.close()
        dir.deleteRecursively()
    }

    /** Stellt zu, bis der Empfänger bestätigt, nach jeder neuen Verbindung von vorn. */
    private class Post {
        private class Box { val frames = mutableListOf<ServerFrame>() }

        private val boxes = mutableMapOf<String, Box>()
        private val keys = mutableMapOf<String, KeyUpload>()
        private val handedOut = mutableMapOf<String, Int>()
        private val news = MutableStateFlow(0)

        /** Solange es wahr ist, liegen Nachrichten nur da. Annahme und Quittungen gehen durch. */
        private val held = MutableStateFlow(false)
        fun hold(value: Boolean) { held.value = value; news.update { it + 1 } }

        @Synchronized
        fun join(name: String, upload: KeyUpload) { keys[name] = upload; boxes[name] = Box() }

        @Synchronized
        fun bundle(name: String): KeyBundle {
            val upload = keys.getValue(name)
            val next = handedOut[name] ?: 0
            handedOut[name] = next + 1
            return KeyBundle(
                account(name), upload.identityKey, upload.registrationId, upload.signedPreKey, upload.kyberPreKey, upload.oneTimeKeys.getOrNull(next),
            )
        }

        @Synchronized
        fun put(to: String, frame: ServerFrame) { boxes.getValue(to).frames += frame; news.update { it + 1 } }

        @Synchronized
        private fun waiting(name: String) = boxes.getValue(name).frames.filter { !held.value || it !is ServerFrame.Deliver }

        @Synchronized
        private fun remove(name: String, gone: (ServerFrame) -> Boolean) { boxes.getValue(name).frames.removeAll(gone) }

        fun line(name: String): ServerApi = object : ServerApi {
            override suspend fun login(username: String, sign: (ByteArray) -> ByteArray) = Unit
            override suspend fun keyBundle(username: String) = bundle(username)

            override suspend fun connect(onOpen: suspend () -> Unit, onFrame: suspend (ServerFrame) -> Unit) {
                onOpen()
                val shown = mutableSetOf<Pair<String, String>>()
                news.collect {
                    for (frame in waiting(name)) {
                        if (frame is ServerFrame.Deliver) {
                            if (!shown.add(frame.from to frame.id)) continue
                        } else remove(name) { it === frame }
                        onFrame(frame)
                    }
                }
            }

            override suspend fun send(frame: ClientFrame) {
                when (frame) {
                    is ClientFrame.Send -> {
                        put(frame.to, ServerFrame.Deliver(frame.id, name, account(name), frame.type, frame.body))
                        put(name, ServerFrame.Accepted(frame.id))
                    }
                    is ClientFrame.Ack -> {
                        remove(name) { it is ServerFrame.Deliver && it.from == frame.from && it.id == frame.id }
                        put(frame.from, ServerFrame.Receipt(frame.id, ReceiptKind.DELIVERED))
                    }
                    is ClientFrame.ReceiptAck -> Unit
                    // Wie der Server bis 1.17.1, der keine Zettel kennt: Er meldet sie nie, also schickt die App auch keine.
                    is ClientFrame.Slip, ClientFrame.WantSlips, is ClientFrame.DropSlip -> unused()
                }
            }

            override suspend fun register(request: RegisterRequest): RegisterResponse = unused()
            override suspend fun restoreAccount(
                username: String, authKey: ByteArray, keys: KeyUpload, sign: (ByteArray) -> ByteArray,
            ): RegisterResponse = unused()
            override suspend fun uploadOneTimeKeys(keys: List<OneTimeKey>) = unused()
            override suspend fun uploadSignedKeys(keys: SignedKeysUpload) = unused()
            override suspend fun uploadBlob(data: ByteArray): String = unused()
            override suspend fun uploadMoment(data: ByteArray): String = unused()
            override suspend fun uploadClip(data: ByteArray): String = unused()
            override suspend fun downloadBlob(id: String, max: Long): ByteArray = unused()
            override suspend fun deleteBlob(id: String) = unused()
            override suspend fun setBlocked(username: String, blocked: Boolean) = unused()
            override suspend fun deleteAccount() = unused()
            override suspend fun createInvite(code: String): Long = unused()
            override suspend fun callRelay(): RelayResponse = unused()
            override suspend fun setPushToken(token: String?) = unused()
        }

        private fun unused(): Nothing = throw IOException("kommt hier nicht vor")
    }

    private inner class Phone(val name: String) {
        var store = open()
            private set
        var engine = SignalCryptoEngine(store)
            private set
        var client = newClient()
            private set
        private var job: Job? = null

        init {
            post.join(name, engine.createAccountKeys())
            store.saveAccount(name, account(name))
            phones += this
        }

        val key: ByteArray get() = store.identityKeyPair.publicKey.serialize()

        private fun open() = SqlKumpelfunkStore(File(dir, "$name.db"), ByteArray(32) { it.toByte() })
        private fun newClient() = KumpelfunkClient(store, engine, post.line(name), InMemoryImageFiles(), Clock.systemUTC(), busyRetryMillis = 300)

        fun start() = apply { job = scope.launch { client.run() } }
        suspend fun stop() { job?.cancelAndJoin(); job = null }

        /** Android hat die App beendet: Nur was in der Datenbank steht, bleibt. */
        suspend fun restart() {
            stop()
            store.close()
            store = open()
            engine = SignalCryptoEngine(store)
            client = newClient()
            start()
        }

        fun contact(name: String) = store.contact(name)!!
        fun received(from: String) = store.messages(from).filter { !it.outgoing }
        fun texts(from: String) = received(from).mapNotNull { (it.content as? Content.Text)?.text }
        fun unreadable(chat: String) = store.messages(chat).filter { it.state == MessageState.UNDECRYPTABLE }
        fun group(chat: String) = store.group(chat.substring(1))
        fun groupTexts(chat: String) =
            store.messages(chat).mapNotNull { message -> (message.content as? Content.Text)?.let { message.sender to it.text } }
    }

    /** Ein weiteres Handy unter dem Namen von [from], das Anna an der App vorbei schreibt. Ohne [identity] mit eigenem Schlüssel. */
    private inner class SecondHand(private val from: String, identity: ByteArray? = null) {
        private val store = InMemoryKumpelfunkStore()
        private val engine = SignalCryptoEngine(store)

        init {
            if (identity == null) engine.createAccountKeys() else engine.restoreAccountKeys(from, identity, 0, 0)
            store.saveAccount(from, account(from))
            engine.startSession("anna", post.bundle("anna"))
        }

        val key: ByteArray = store.identityKeyPair.publicKey.serialize()

        /** [bare]: ohne den Vorspann der ersten Nachricht. Dann sucht libsignal selbst die passende Sitzung. */
        fun write(content: Content, bare: Boolean = false): Ciphertext = engine.encrypt("anna", content.encode()).let {
            if (bare) Ciphertext(CiphertextMessage.WHISPER_TYPE, PreKeySignalMessage(it.body).whisperMessage.serialize()) else it
        }

        fun send(id: String, content: Content, bare: Boolean = false) {
            val message = write(content, bare)
            post.put("anna", ServerFrame.Deliver(id, from, account(from), message.type, message.body))
        }
    }

    private suspend fun befriend(one: Phone, other: Phone) {
        one.client.addContact(other.name)
        eventually("${other.name} kennt ${one.name}") { other.store.contact(one.name)?.name != null }
        other.client.addContact(one.name)
        eventually("${one.name} kennt ${other.name}") { one.store.contact(other.name)?.name != null }
    }

    /** Ob libsignal dabei die geltende Sitzung verliert, ist Zufall, deshalb sechs Paare auf einmal. */
    @Test
    fun sichKreuzendeErsteNachrichtenKommenAlleAn(): Unit = runBlocking {
        val anna = Phone("anna")
        val others = (1..6).map { Phone("bob$it") }
        post.hold(true)
        for (bob in others) {
            anna.client.addContact(bob.name)
            bob.client.addContact("anna")
            for (n in 1..2) {
                anna.client.sendText(bob.name, "von Anna $n")
                bob.client.sendText("anna", "von ${bob.name} $n")
            }
        }
        for (phone in others + anna) phone.start()
        eventually("alles verschickt") { (others + anna).all { it.store.outbox().isEmpty() } }
        for (phone in others + anna) assertTrue(phone.store.contacts().all { phone.received(it.username).isEmpty() }, "noch kam nichts an")
        for (phone in others + anna) phone.restart()
        post.hold(false)
        for (bob in others) {
            eventually("${bob.name} und Anna haben beides") {
                bob.texts("anna") == listOf("von Anna 1", "von Anna 2") && anna.texts(bob.name) == listOf("von ${bob.name} 1", "von ${bob.name} 2")
            }
        }

        for (phone in others + anna) phone.restart()
        for (bob in others) {
            anna.client.sendText(bob.name, "danach")
            bob.client.sendText("anna", "auch danach")
        }
        for (bob in others) {
            eventually("danach bei ${bob.name}") { "danach" in bob.texts("anna") && "auch danach" in anna.texts(bob.name) }
            assertNull(bob.contact("anna").pendingIdentityKey)
            assertNull(anna.contact(bob.name).pendingIdentityKey)
            assertTrue(bob.unreadable("anna").isEmpty() && anna.unreadable(bob.name).isEmpty())
        }
    }

    /** In 1.17 blieb der Empfang hier stehen, von allen. */
    @Test
    fun ohneGeltendeSitzungLaeuftDerEmpfangNachDemNeustartWeiter(): Unit = runBlocking {
        val (anna, uwe, eve) = listOf("anna", "uwe", "eve").map { Phone(it).start() }
        befriend(anna, uwe)
        val identity = eve.store.identityKeyPair.serialize()
        val one = SecondHand("eve", identity)
        val two = SecondHand("eve", identity)
        one.send("m1", Content.Text("1"))
        eventually("1") { anna.texts("eve") == listOf("1") }
        two.send("m2", Content.Text("2"))
        eventually("2") { anna.texts("eve") == listOf("1", "2") }
        one.send("m3", Content.Text("3"))
        eventually("3") { anna.texts("eve") == listOf("1", "2", "3") }
        assertFalse(anna.engine.hasSession("eve"), "danach gilt keine Sitzung mehr")

        anna.restart()
        assertFalse(anna.engine.hasSession("eve"))
        one.send("m4", Content.Text("4"), bare = true)
        uwe.client.sendText("anna", "kommt das an?")
        eventually("Uwes Nachricht") { "kommt das an?" in anna.texts("uwe") }
        eventually("4") { anna.texts("eve") == listOf("1", "2", "3", "4") }
        two.send("m5", Content.Text("5"), bare = true)
        eventually("5") { "5" in anna.texts("eve") }
        assertTrue(anna.unreadable("eve").isEmpty())

        // Zum Antworten beginnt eine neue Sitzung, diesmal mit Eves Konto selbst.
        anna.client.sendText("eve", "Antwort")
        eventually("Antwort") { "Antwort" in eve.texts("anna") }
        assertTrue(anna.engine.hasSession("eve"))
    }

    @Test
    fun fremderSchluesselWirktNachDemScanNicht(): Unit = runBlocking {
        val (anna, bob) = listOf("anna", "bob").map { Phone(it).start() }
        befriend(anna, bob)
        val chat = anna.client.createGroup("Runde", listOf("bob"))
        val group = chat.substring(1)
        eventually("Gruppe da") { bob.group(chat) != null }
        bob.client.sendText("anna", "echt 1")
        eventually("echt 1") { "echt 1" in anna.texts("bob") }
        assertTrue(anna.client.verify("bob", bob.key))

        val other = SecondHand("bob")
        other.send("f1", Content.Text("ungeklärt"))
        eventually("Warnung") { anna.contact("bob").pendingIdentityKey.contentEquals(other.key) }
        bob.store.deleteAllSessions("anna")
        bob.client.sendText("anna", "echt 2")
        eventually("echt 2") { "echt 2" in anna.texts("bob") }
        assertNotNull(anna.contact("bob").pendingIdentityKey, "die Warnung bleibt")
        assertTrue(anna.client.verifyScan("bob", bob.key))
        eventually("Postausgang leer") { anna.store.outbox().isEmpty() }

        anna.restart()
        val before = anna.contact("bob")
        val device = assertNotNull(anna.engine.sessionDevice("bob"))
        other.send("f2", Content.Text("falsch"), bare = true)
        other.send("f3", Content.Timer(60), bare = true)
        other.send("f4", Content.InGroup(group, "g1", Content.Text("falsch in der Gruppe"), "Falscher Name"), bare = true)
        other.send("f5", Content.InGroup(group, "g2", Content.GroupLeave), bare = true)
        other.send("f6", Content.Reaction("", null, name = "Falscher Name"), bare = true)
        other.send("f7", Content.Reaction("", null, picture = Content.Picture(ByteArray(100) { 1 })), bare = true)
        other.send("f8", Content.Text("falsch mit Vorspann"))
        bob.client.sendText("anna", "echt 3")
        eventually("echt 3") { "echt 3" in anna.texts("bob") }
        eventually("alle fremden verarbeitet") { anna.unreadable("bob").size == 7 }

        val after = anna.contact("bob")
        assertTrue(after.verified)
        assertNull(after.pendingIdentityKey)
        assertContentEquals(bob.key, after.identityKey)
        assertEquals(before.name, after.name)
        assertNull(after.timer)
        assertNull(anna.store.picture("bob"))
        assertEquals(listOf("echt 1", "ungeklärt", "echt 2", "echt 3"), anna.texts("bob"))
        assertTrue(anna.unreadable("bob").all { it.content == null })
        assertEquals(listOf("anna", "bob"), anna.group(chat)!!.members)
        assertTrue(anna.groupTexts(chat).isEmpty())
        assertEquals(device, anna.engine.sessionDevice("bob"), "Bobs Sitzung gilt weiter")

        anna.client.sendText("bob", "zurück")
        bob.client.sendText(chat, "echt in der Gruppe")
        eventually("beides da") { "zurück" in bob.texts("anna") && "bob" to "echt in der Gruppe" in anna.groupTexts(chat) }
    }

    /** Ohne Client: Welchen Schlüssel nennt [SignalCryptoEngine.decrypt], und was bleibt davon in der Datenbank? */
    @Test
    fun schluesselJeNachrichtStimmtAuchNachNeustart(): Unit = runBlocking {
        val anna = Phone("anna")
        val bob = Phone("bob")
        val real = SecondHand("bob", bob.store.identityKeyPair.serialize())
        val other = SecondHand("bob")
        fun check(text: String, key: ByteArray, message: Ciphertext) {
            val read = anna.store.transaction { anna.engine.decrypt("bob", message) }
            assertEquals(Content.Text(text), Content.decode(read.plain))
            assertContentEquals(key, read.identityKey, text)
        }
        check("echt", bob.key, real.write(Content.Text("echt")))
        check("fremd", other.key, other.write(Content.Text("fremd")))
        assertContentEquals(other.key, anna.contact("bob").pendingIdentityKey)
        anna.engine.acceptIdentity("bob", bob.key)
        assertFalse(anna.engine.hasSession("bob"), "die fremde Sitzung gilt nicht mehr")

        anna.restart()
        anna.stop()
        check("abgelegt", bob.key, real.write(Content.Text("abgelegt"), bare = true))
        check("fremd ohne geltende", other.key, other.write(Content.Text("fremd ohne geltende"), bare = true))
        check("mit Vorspann", bob.key, real.write(Content.Text("mit Vorspann")))
        assertContentEquals(bob.key, anna.contact("bob").identityKey)
        assertNull(anna.contact("bob").pendingIdentityKey)
    }

    // --- Zwei wartende Nachrichten mit derselben Kennung ---

    /** Bobs Nachricht wartet unter ihrer Umschlagkennung, eine fremde kommt mit derselben als eigener. */
    private fun sameId(rejectFirst: Boolean): Unit = runBlocking {
        val (anna, bob, uwe) = listOf("anna", "bob", "uwe").map { Phone(it).start() }
        befriend(anna, bob)
        befriend(uwe, bob)
        // Uwe kennt Anna, sie ihn aber nicht.
        uwe.client.addContact("anna")
        val chat = uwe.client.createGroup("Runde", listOf("anna", "bob"))
        val id = chat.substring(1)
        eventually("eingeladen") { anna.group(chat) != null && bob.group(chat)?.status == GroupStatus.ACTIVE }
        assertEquals(GroupStatus.INVITED, anna.group(chat)!!.status)

        val other = SecondHand("bob")
        fun stated(key: ByteArray) =
            anna.store.transaction { anna.store.saveGroup(anna.group(chat)!!.copy(keys = mapOf("bob" to fingerprint(key)))) }
        stated(other.key)
        other.send("f1", Content.Text("ungeklärt"))
        eventually("Warnung") { anna.contact("bob").pendingIdentityKey.contentEquals(other.key) }
        bob.client.sendText(chat, "echt")
        eventually("echt wartet") { anna.store.messages("?vouch:$id:bob").size == 1 }
        val real = anna.store.messages("?vouch:$id:bob").single()
        anna.restart()
        other.send("f2", Content.InGroup(id, real.id, Content.Text("falsch")))
        eventually("falsch wartet") { anna.store.messages("?$id").any { it.id == real.id } }
        if (rejectFirst) assertTrue(anna.client.confirmNewKey("bob"))
        // Sonst nennt der Verwalter inzwischen keinen von beiden, und beide wollen in dieselbe Ablage.
        else stated(anna.key)
        anna.client.acceptGroup(id)
        assertTrue(anna.groupTexts(chat).isEmpty())
        anna.restart()
        assertTrue(anna.client.verifyScan("bob", bob.key))
        assertEquals(listOf<Pair<String?, String>>("bob" to "echt"), anna.groupTexts(chat))
        assertEquals(if (rejectFirst) 1 else 0, anna.unreadable(chat).size)
        bob.client.sendText(chat, "danach")
        eventually("danach") { "bob" to "danach" in anna.groupTexts(chat) }
        assertEquals(listOf<Pair<String?, String>>("bob" to "echt", "bob" to "danach"), anna.groupTexts(chat))
    }

    @Test
    fun gleicheKennungNachDemAblehnenErsetztDieWartendeNicht() = sameId(rejectFirst = true)

    @Test
    fun gleicheKennungVorDemKlaerenErsetztDieWartendeNicht() = sameId(rejectFirst = false)

    @Test
    fun gleicheKennungErsetztKeinenWartendenTimer(): Unit = runBlocking {
        val (anna, bob) = listOf("anna", "bob").map { Phone(it).start() }
        befriend(anna, bob)
        val sender = "3 " + MessageDigest.getInstance("SHA-256").digest(bob.key).joinToString("") { "%02x".format(it) }
        anna.store.saveMessage(StoredMessage("f1", "?key:bob", false, Content.Timer(60), MessageState.RECEIVED, 1, true, sender = sender))
        val other = SecondHand("bob")
        other.send("f1", Content.Timer(5))
        other.send("f2", Content.Text("ungeklärt"))
        eventually("ungeklärt") { "ungeklärt" in anna.texts("bob") }
        val waiting = anna.store.messages("?key:bob").single()
        assertEquals(Content.Timer(60), waiting.content)
        assertEquals(sender, waiting.sender)
        assertNull(anna.contact("bob").timer)
    }

    private companion object {
        fun account(name: String) = "acc-$name"

        /** Großzügig, denn alte Handys brauchen für jede Datei und jeden Schlüssel lange. */
        suspend fun eventually(what: String, condition: () -> Boolean) = try {
            withTimeout(60_000) { while (!condition()) delay(50) }
        } catch (e: TimeoutCancellationException) {
            throw AssertionError("nicht eingetreten: $what", e)
        }
    }
}

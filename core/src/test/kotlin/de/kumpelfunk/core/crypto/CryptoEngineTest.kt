package de.kumpelfunk.core.crypto

import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.store.signalAddress
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.KeyUpload
import de.kumpelfunk.core.wire.SignedKey
import org.junit.jupiter.api.Test
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SignalMessage
import org.signal.libsignal.protocol.state.IdentityKeyStore
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CryptoEngineTest {
    private class Side(val name: String) {
        val store = InMemoryKumpelfunkStore()
        val engine = SignalCryptoEngine(store)
        val keys: KeyUpload = engine.createAccountKeys()
        init { store.saveAccount(name, "account-$name") }

        fun bundle(oneTime: Boolean = true) = KeyBundle(
            "account-$name", keys.identityKey, keys.registrationId, keys.signedPreKey, keys.kyberPreKey,
            if (oneTime) keys.oneTimeKeys.first() else null,
        )
    }

    private val anna = Side("anna")
    private val bob = Side("bob")

    private fun Side.send(to: Side, text: String) = engine.encrypt(to.name, text.toByteArray())
    private fun Side.read(from: Side, message: Ciphertext) = String(engine.decrypt(from.name, message).plain)
    private fun flip(message: Ciphertext) =
        Ciphertext(message.type, message.body.clone().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() })

    private fun connect() {
        anna.engine.startSession("bob", bob.bundle())
        assertEquals("hallo", bob.read(anna, anna.send(bob, "hallo")))
        assertEquals("zurück", anna.read(bob, bob.send(anna, "zurück")))
    }

    @Test
    fun hinUndZurueck() {
        assertEquals(100, bob.keys.oneTimeKeys.size)
        assertFalse(anna.engine.hasSession("bob"))
        connect()
        assertTrue(anna.engine.hasSession("bob"))
    }

    @Test
    fun geheimtextEnthaeltKeinenKlartext() {
        anna.engine.startSession("bob", bob.bundle())
        val body = String(anna.send(bob, "KLARTEXT-PROBE").body, Charsets.ISO_8859_1)
        assertFalse("KLARTEXT-PROBE" in body)
    }

    @Test
    fun vertauschteReihenfolge() {
        connect()
        val messages = listOf("1", "2", "3").map { anna.send(bob, it) }
        assertEquals("3", bob.read(anna, messages[2]))
        assertEquals("1", bob.read(anna, messages[0]))
        assertEquals("2", bob.read(anna, messages[1]))
    }

    @Test
    fun doppelterUmschlagWirftFehler() {
        connect()
        val message = anna.send(bob, "einmal")
        bob.read(anna, message)
        assertFailsWith<UndecryptableException> { bob.read(anna, message) }
    }

    @Test
    fun veraenderterUmschlagWirftFehlerUndNaechsteGeht() {
        connect()
        assertFailsWith<UndecryptableException> { bob.read(anna, flip(anna.send(bob, "a"))) }
        assertEquals("b", bob.read(anna, anna.send(bob, "b")))
    }

    @Test
    fun unsinnWirftFehler() {
        for (type in listOf(2, 3, 99)) {
            assertFailsWith<UndecryptableException> { bob.engine.decrypt("anna", Ciphertext(type, byteArrayOf(1, 2, 3))) }
        }
    }

    @Test
    fun zufallsdatenWerfenImmerUndecryptable() {
        connect()
        val random = java.util.Random(7431)
        val real = anna.send(bob, "echt").body
        repeat(2000) { round ->
            val body = if (round % 2 == 0) ByteArray(random.nextInt(200)).also(random::nextBytes)
            else real.clone().also { it[random.nextInt(it.size)] = random.nextInt().toByte() }
            if (body.contentEquals(real)) return@repeat
            assertFailsWith<UndecryptableException> { bob.engine.decrypt("anna", Ciphertext(2 + round / 2 % 2, body)) }
        }
        assertEquals("danach", bob.read(anna, anna.send(bob, "danach")))
    }

    @Test
    fun neuerSchluesselBlockiertSendenBisZurBestaetigung() {
        connect()
        anna.store.saveContact(anna.store.contact("bob")!!.copy(verified = true))
        val newBob = Side("bob")
        assertFailsWith<IdentityChangedException> { anna.engine.startSession("bob", newBob.bundle()) }
        val contact = anna.store.contact("bob")!!
        assertFalse(contact.verified)
        assertContentEquals(newBob.keys.identityKey, contact.pendingIdentityKey)
        assertFailsWith<IdentityChangedException> { anna.send(bob, "nicht senden") }

        anna.engine.acceptIdentity("bob", newBob.keys.identityKey)
        assertFalse(anna.engine.hasSession("bob"))
        assertNull(anna.store.contact("bob")!!.pendingIdentityKey)
        anna.engine.startSession("bob", newBob.bundle())
        assertEquals("neu", newBob.read(anna, anna.send(newBob, "neu")))
    }

    @Test
    fun nachrichtMitNeuemSchluesselIstLesbarAberSendenBlockiert() {
        connect()
        val newBob = Side("bob")
        newBob.engine.startSession("anna", anna.bundle(oneTime = false))
        assertEquals("ich bin neu", anna.read(newBob, newBob.send(anna, "ich bin neu")))
        assertNotNull(anna.store.contact("bob")!!.pendingIdentityKey)
        assertFailsWith<IdentityChangedException> { anna.send(newBob, "x") }

        anna.engine.acceptIdentity("bob", newBob.keys.identityKey)
        assertTrue(anna.engine.hasSession("bob"), "laufende Sitzung des neuen Handys bleibt")
        assertEquals("ok", newBob.read(anna, anna.send(newBob, "ok")))
        assertEquals("noch eine", anna.read(newBob, newBob.send(anna, "noch eine")))
    }

    @Test
    fun falscheSignaturImSchluesselpaketWirdAbgelehnt() {
        val good = bob.bundle()
        val bad = SignedKey(good.signedPreKey.id, good.signedPreKey.publicKey, ByteArray(64))
        val bundle = KeyBundle(good.accountId, good.identityKey, good.registrationId, bad, good.kyberPreKey, good.oneTimeKey)
        assertFailsWith<InvalidBundleException> { anna.engine.startSession("bob", bundle) }
        assertFalse(anna.engine.hasSession("bob"))
    }

    @Test
    fun sitzungOhneEinmalschluesselGeht() {
        anna.engine.startSession("bob", bob.bundle(oneTime = false))
        assertEquals("ok", bob.read(anna, anna.send(bob, "ok")))
    }

    @Test
    fun erstnachrichtOhneEinmalschluesselIstNichtWiederholbar() {
        anna.engine.startSession("bob", bob.bundle(oneTime = false))
        val first = anna.send(bob, "ok")
        bob.read(anna, first)
        bob.store.deleteAllSessions("anna")
        assertFailsWith<UndecryptableException> { bob.read(anna, first) }
    }

    @Test
    fun neueEinmalschluesselHabenNeueNummern() {
        val more = bob.engine.createOneTimeKeys(5)
        assertEquals(105, (bob.keys.oneTimeKeys + more).map { it.id }.toSet().size)
    }

    @Test
    fun anmeldungWirdNurMitPassendenDatenBestaetigt() {
        val nonce = ByteArray(32) { 9 }
        val signature = anna.engine.signChallenge("anna", nonce)
        val key = anna.engine.authPublicKey()
        assertTrue(AuthSignature.verify(key, "anna", nonce, signature))
        assertFalse(AuthSignature.verify(key, "bob", nonce, signature))
        assertFalse(AuthSignature.verify(key, "anna", ByteArray(32), signature))
        assertFalse(AuthSignature.verify(bob.engine.authPublicKey(), "anna", nonce, signature))
        assertFalse(AuthSignature.verify(byteArrayOf(1), "anna", nonce, signature))
        assertFalse(key.contentEquals(anna.keys.identityKey))
    }

    @Test
    fun abgebrocheneTransaktionStelltSitzungWiederHer() {
        connect()
        val message = anna.send(bob, "nochmal")
        assertFailsWith<IllegalStateException> {
            bob.store.transaction { bob.read(anna, message); error("Absturz") }
        }
        assertEquals("nochmal", bob.read(anna, message))
    }

    /**
     * Beginnen beide gleichzeitig und kreuzen sich ihre Nachrichten, legt libsignal die eigene, nie beantwortete Sitzung
     * manchmal ab, ohne eine andere an ihre Stelle zu setzen. Wann, hängt vom Zufall ab, deshalb viele Durchgänge.
     */
    @Test
    fun sichKreuzendeNachrichtenBleibenLesbar() {
        var lost = 0
        for (seed in 1L..150L) {
            val random = Random(seed)
            val sides = listOf(Side("anna"), Side("bob"))
            val used = mutableMapOf("anna" to 0, "bob" to 0)
            fun begin(from: Side, to: Side) {
                val keys = to.keys
                val next = used.getValue(to.name).also { used[to.name] = it + 1 }
                from.engine.startSession(
                    to.name, KeyBundle("account-${to.name}", keys.identityKey, keys.registrationId, keys.signedPreKey, keys.kyberPreKey, keys.oneTimeKeys[next]),
                )
            }
            begin(sides[0], sides[1]); begin(sides[1], sides[0])
            val underway = List(2) { ArrayDeque<Pair<String, Ciphertext>>() }
            repeat(60) { n ->
                val me = random.nextInt(2)
                val (own, other) = sides[me] to sides[1 - me]
                if (random.nextBoolean()) {
                    // Wie vor jedem Senden: Fehlt die Sitzung, beginnt eine neue. Die abgelegten bleiben lesbar.
                    if (!own.engine.hasSession(other.name)) { lost++; begin(own, other) }
                    underway[1 - me] += "n$n" to own.send(other, "n$n")
                } else underway[me].removeFirstOrNull()?.let { (text, message) ->
                    val read = own.engine.decrypt(other.name, message)
                    assertEquals(text, String(read.plain))
                    assertContentEquals(other.keys.identityKey, read.identityKey)
                }
            }
        }
        assertTrue(lost > 0, "der Fall kam gar nicht vor")
    }

    // --- unter welchem Schlüssel kam eine Nachricht? ---

    /** Beginnt beim Gegenüber, ohne einen Einmalschlüssel zu verbrauchen. */
    private fun Side.begin(to: Side) = engine.startSession(to.name, to.bundle(oneTime = false))

    /** Dieselbe Nachricht ohne den Vorspann der ersten Nachricht. Dann sucht libsignal selbst die passende Sitzung. */
    private fun bare(message: Ciphertext) =
        Ciphertext(CiphertextMessage.WHISPER_TYPE, PreKeySignalMessage(message.body).whisperMessage.serialize())

    /** Liest und nennt den Schlüssel, unter dem die Nachricht kam. */
    private fun keyOf(text: String, message: Ciphertext, engine: SignalCryptoEngine = anna.engine): ByteArray {
        val read = engine.decrypt("bob", message)
        assertEquals(text, String(read.plain))
        return read.identityKey
    }

    /** Ein zweites Handy mit demselben Schlüssel, etwa aus einer Sicherung. */
    private fun twin(of: Side) = Side(of.name).also {
        it.engine.restoreAccountKeys(of.name, of.store.identityKeyPair.serialize(), 0, 0)
        it.store.saveAccount(of.name, "account-${of.name}")
    }

    /** Anna hat Bobs Schlüssel bestätigt, die Sitzung unter dem fremden ist abgelegt, die mit Bob gilt. */
    private fun foreignRetired(): Side {
        val other = Side("bob")
        bob.begin(anna)
        anna.read(bob, bob.send(anna, "echt"))
        other.begin(anna)
        assertContentEquals(other.keys.identityKey, keyOf("fremd", other.send(anna, "fremd")))
        assertContentEquals(other.keys.identityKey, anna.store.contact("bob")!!.pendingIdentityKey)
        bob.store.deleteAllSessions("anna")
        bob.begin(anna)
        anna.read(bob, bob.send(anna, "wieder echt"))
        anna.engine.acceptIdentity("bob", bob.keys.identityKey)
        assertContentEquals(bob.keys.identityKey, anna.engine.sessionKey("bob"))
        return other
    }

    @Test
    fun fremderSchluesselUeberAbgelegteSitzungWirdErkannt() {
        val other = foreignRetired()
        assertContentEquals(other.keys.identityKey, keyOf("a", bare(other.send(anna, "a"))))
        assertContentEquals(bob.keys.identityKey, anna.engine.sessionKey("bob"), "Bobs Sitzung gilt weiter")
        assertContentEquals(bob.keys.identityKey, keyOf("b", bob.send(anna, "b")))
        assertContentEquals(other.keys.identityKey, keyOf("c", other.send(anna, "c")))
        val contact = anna.store.contact("bob")!!
        assertContentEquals(bob.keys.identityKey, contact.identityKey)
        assertNull(contact.pendingIdentityKey)
    }

    @Test
    fun fremderSchluesselOhneGeltendeSitzungWirdErkannt() {
        val other = foreignRetired()
        // Eine Nachricht des anderen Handys legt die geltende Sitzung ab.
        keyOf("a", other.send(anna, "a"))
        assertFalse(anna.engine.hasSession("bob"))
        assertContentEquals(bob.keys.identityKey, keyOf("b", bare(bob.send(anna, "b"))))
        assertFalse(anna.engine.hasSession("bob"))
        assertContentEquals(other.keys.identityKey, keyOf("c", bare(other.send(anna, "c"))))
        assertContentEquals(other.keys.identityKey, keyOf("d", bare(other.send(anna, "d")), SignalCryptoEngine(anna.store)))
    }

    @Test
    fun alterSchluesselWirdNachDemBestaetigenDesNeuenErkannt() {
        connect()
        val newBob = Side("bob")
        newBob.begin(anna)
        anna.read(newBob, newBob.send(anna, "ich bin neu"))
        anna.engine.acceptIdentity("bob", newBob.keys.identityKey)
        assertContentEquals(bob.keys.identityKey, keyOf("alt", bob.send(anna, "alt")))
        assertContentEquals(bob.keys.identityKey, keyOf("alt 2", bob.send(anna, "alt 2"), SignalCryptoEngine(anna.store)))
        assertContentEquals(newBob.keys.identityKey, anna.store.contact("bob")!!.identityKey)
        assertContentEquals(newBob.keys.identityKey, keyOf("neu", newBob.send(anna, "neu")))
    }

    @Test
    fun schluesselBleibtOhneGeltendeSitzungUndNachNeustartBekannt() {
        val second = twin(bob)
        bob.begin(anna)
        second.begin(anna)
        anna.read(bob, bob.send(anna, "1"))
        anna.read(second, second.send(anna, "2"))
        // Verspätet vom ersten Handy: Danach gilt keine Sitzung mehr.
        assertContentEquals(bob.keys.identityKey, keyOf("3", bob.send(anna, "3")))
        assertFalse(anna.engine.hasSession("bob"))
        assertNull(anna.engine.sessionDevice("bob"))
        val restarted = SignalCryptoEngine(anna.store)
        assertContentEquals(bob.keys.identityKey, keyOf("4", bare(bob.send(anna, "4")), restarted))
        assertContentEquals(bob.keys.identityKey, keyOf("5", bare(second.send(anna, "5")), restarted))
    }

    @Test
    fun bestaetigenBehaeltNachrichtenDesNeuenHandysAuchWennDasAlteZuletztSchrieb() {
        connect()
        val newBob = Side("bob")
        newBob.begin(anna)
        anna.read(newBob, newBob.send(anna, "neu 1"))
        val late = newBob.send(anna, "neu 2")
        bob.store.deleteAllSessions("anna")
        bob.begin(anna)
        anna.read(bob, bob.send(anna, "alt"))
        assertContentEquals(newBob.keys.identityKey, anna.store.contact("bob")!!.pendingIdentityKey)
        anna.engine.acceptIdentity("bob", newBob.keys.identityKey)
        assertFalse(anna.engine.hasSession("bob"), "die Sitzung zum alten Handy gilt nicht mehr")
        assertContentEquals(newBob.keys.identityKey, keyOf("neu 2", bare(late)))
    }

    /** Darauf verlässt sich [SignalCryptoEngine.decrypt]. Ändert libsignal das, soll es hier auffallen. */
    @Test
    fun libsignalNenntDenSchluesselJeNachrichtGenauEinmal() {
        val calls = mutableListOf<Pair<String, ByteArray>>()
        val store = object : InMemoryKumpelfunkStore() {
            override fun saveIdentity(address: SignalProtocolAddress, key: IdentityKey): IdentityKeyStore.IdentityChange {
                calls += "save" to key.serialize()
                return super.saveIdentity(address, key)
            }
            override fun recordReceivedIdentity(address: SignalProtocolAddress, key: IdentityKey) { calls += "record" to key.serialize() }
        }
        val keys = SignalCryptoEngine(store).createAccountKeys()
        store.saveAccount("anna", "account-anna")
        val (local, remote) = signalAddress("anna") to signalAddress("bob")
        fun Side.start() = engine.startSession(
            "anna", KeyBundle("account-anna", keys.identityKey, keys.registrationId, keys.signedPreKey, keys.kyberPreKey, null),
        )
        /** Welcher der beiden Aufrufe kam, nachdem genau einer den Schlüssel dieses Absenders nannte. */
        fun Side.call(wrap: (Ciphertext) -> Ciphertext = { it }): String {
            val message = wrap(send(anna, "x"))
            calls.clear()
            val cipher = SessionCipher(store, local, remote)
            val plain = if (message.type == CiphertextMessage.PREKEY_TYPE) cipher.decrypt(PreKeySignalMessage(message.body))
            else cipher.decrypt(SignalMessage(message.body))
            assertEquals("x", String(plain))
            val (call, key) = calls.single()
            assertContentEquals(this.keys.identityKey, key)
            return call
        }
        val other = Side("bob")
        bob.start()
        assertEquals("save", bob.call(), "neue Sitzung")
        assertEquals("save", bob.call(), "Vorspann wiederholt, geltende Sitzung")
        assertEquals("save", bob.call(::bare), "geltende Sitzung")
        other.start()
        assertEquals("save", other.call(), "neue Sitzung unter anderem Schlüssel")
        assertEquals("record", bob.call(), "Vorspann wiederholt, abgelegte Sitzung")
        assertEquals("record", bob.call(::bare), "abgelegte Sitzung")
        store.storeSession(remote, store.loadSession(remote).apply { archiveCurrentState() })
        assertEquals("record", bob.call(), "Vorspann wiederholt, keine geltende")
        assertEquals("record", other.call(::bare), "keine geltende")

        // Kreuzen sich die ersten Nachrichten, wird die neue Sitzung etwa jedes zweite Mal sofort abgelegt.
        var archived = 0
        repeat(40) {
            store.deleteAllSessions("bob")
            store.saveContact(Contact("bob"))
            SignalCryptoEngine(store).startSession("bob", bob.bundle(oneTime = false))
            bob.store.deleteAllSessions("anna")
            bob.start()
            assertEquals("save", bob.call(), "neue Sitzung, geltend oder gleich abgelegt")
            if (bob.call() == "record") archived++
        }
        assertTrue(archived in 1..39, "beide Fälle müssen vorkommen")
    }
}

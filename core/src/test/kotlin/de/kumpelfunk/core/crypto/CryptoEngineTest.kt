package de.kumpelfunk.core.crypto

import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.KeyUpload
import de.kumpelfunk.core.wire.SignedKey
import org.junit.jupiter.api.Test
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
    private fun Side.read(from: Side, message: Ciphertext) = String(engine.decrypt(from.name, message))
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
}

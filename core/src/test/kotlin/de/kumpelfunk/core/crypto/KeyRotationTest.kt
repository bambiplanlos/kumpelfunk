package de.kumpelfunk.core.crypto

import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.SignedKey
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeyRotationTest {
    private val day = 86_400_000L
    private val start = 1_800_000_000_000L
    private val bobStore = InMemoryKumpelfunkStore()
    private val bob = SignalCryptoEngine(bobStore)
    private val keys = bob.createAccountKeys(start).also { bobStore.saveAccount("bob", "b") }

    private fun bundle(signed: SignedKey, kyber: SignedKey) =
        KeyBundle("b", keys.identityKey, keys.registrationId, signed, kyber, null)

    private fun firstMessage(name: String, bundle: KeyBundle): Ciphertext {
        val store = InMemoryKumpelfunkStore()
        val engine = SignalCryptoEngine(store).also { it.createAccountKeys(start) }
        store.saveAccount(name, name)
        engine.startSession("bob", bundle)
        return engine.encrypt("bob", "hallo".toByteArray())
    }

    private fun read(name: String, message: Ciphertext) = String(bob.decrypt(name, message).plain)

    @Test
    fun erstNach30Tagen() {
        assertNull(bob.rotateSignedKeys(start + 30 * day - 1))
        val new = assertNotNull(bob.rotateSignedKeys(start + 30 * day))
        assertNotEquals(keys.signedPreKey.id, new.signedPreKey.id)
        assertTrue(KeySignatures.valid(keys.identityKey, new.signedPreKey, new.kyberPreKey))
        assertEquals("hallo", read("anna", firstMessage("anna", bundle(new.signedPreKey, new.kyberPreKey))))
    }

    @Test
    fun ohneBestaetigungKommtDerselbeSchluesselWieder() {
        val first = bob.rotateSignedKeys(start + 30 * day)!!
        assertEquals(first.signedPreKey.id, bob.rotateSignedKeys(start + 31 * day)!!.signedPreKey.id)
        bob.signedKeysUploaded(start + 31 * day)
        assertNull(bob.rotateSignedKeys(start + 32 * day))
    }

    @Test
    fun alteSchluesselGeltenNoch31TageNachDemHochladen() {
        val old = bundle(keys.signedPreKey, keys.kyberPreKey)
        val messages = List(2) { firstMessage("alt$it", old) }
        bob.rotateSignedKeys(start + 30 * day)
        bob.signedKeysUploaded(start + 40 * day)
        bob.rotateSignedKeys(start + 71 * day - 1)
        assertEquals("hallo", read("alt0", messages[0]))
        bob.signedKeysUploaded(start + 71 * day - 1)
        bob.rotateSignedKeys(start + 71 * day)
        assertFailsWith<UndecryptableException> { read("alt1", messages[1]) }
        assertFalse(bobStore.containsSignedPreKey(keys.signedPreKey.id))
        assertFalse(bobStore.containsKyberPreKey(keys.kyberPreKey.id))
    }

    @Test
    fun falscheSignaturenWerdenErkannt() {
        val other = SignalCryptoEngine(InMemoryKumpelfunkStore()).createAccountKeys(start)
        assertTrue(KeySignatures.valid(keys.identityKey, keys.signedPreKey, keys.kyberPreKey))
        assertFalse(KeySignatures.valid(other.identityKey, keys.signedPreKey, keys.kyberPreKey))
        assertFalse(KeySignatures.valid(keys.identityKey, other.signedPreKey, keys.kyberPreKey))
        assertFalse(KeySignatures.valid(keys.identityKey, keys.signedPreKey, SignedKey(3, byteArrayOf(1), ByteArray(64))))
        assertFalse(KeySignatures.valid(byteArrayOf(1), keys.signedPreKey, keys.kyberPreKey))
    }
}

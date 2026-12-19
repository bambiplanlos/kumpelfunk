package de.kumpelfunk.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SignalMessage
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.protocol.state.impl.InMemorySignalProtocolStore
import kotlin.test.assertEquals

@RunWith(AndroidJUnit4::class)
class LibsignalDeviceTest {
    @Test
    fun zweiSeitenTauschenNachricht() {
        val alice = SignalProtocolAddress("alice", 1)
        val bob = SignalProtocolAddress("bob", 1)
        val aliceStore = InMemorySignalProtocolStore(IdentityKeyPair.generate(), 1)
        val bobStore = InMemorySignalProtocolStore(IdentityKeyPair.generate(), 2)

        // Achtung: SessionBuilder erwartet (remote, local), SessionCipher (local, remote).
        SessionBuilder(aliceStore, bob, alice).process(bundleFor(bobStore))
        val first = SessionCipher(aliceStore, alice, bob).encrypt("Moin".toByteArray())
        assertEquals(CiphertextMessage.PREKEY_TYPE, first.type)
        val bobCipher = SessionCipher(bobStore, bob, alice)
        assertEquals("Moin", String(bobCipher.decrypt(PreKeySignalMessage(first.serialize()))))

        val reply = bobCipher.encrypt("Moin Moin".toByteArray())
        assertEquals(CiphertextMessage.WHISPER_TYPE, reply.type)
        val plain = SessionCipher(aliceStore, alice, bob).decrypt(SignalMessage(reply.serialize()))
        assertEquals("Moin Moin", String(plain))
    }

    private fun bundleFor(store: InMemorySignalProtocolStore): PreKeyBundle {
        val identity = store.identityKeyPair
        val now = System.currentTimeMillis()
        val oneTime = ECKeyPair.generate()
        val signed = ECKeyPair.generate()
        val signedSignature = identity.privateKey.calculateSignature(signed.publicKey.serialize())
        val kyber = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        val kyberSignature = identity.privateKey.calculateSignature(kyber.publicKey.serialize())
        store.storePreKey(1, PreKeyRecord(1, oneTime))
        store.storeSignedPreKey(2, SignedPreKeyRecord(2, now, signed, signedSignature))
        store.storeKyberPreKey(3, KyberPreKeyRecord(3, now, kyber, kyberSignature))
        return PreKeyBundle(
            store.localRegistrationId, 1, 1, oneTime.publicKey, 2, signed.publicKey, signedSignature,
            identity.publicKey, 3, kyber.publicKey, kyberSignature,
        )
    }
}

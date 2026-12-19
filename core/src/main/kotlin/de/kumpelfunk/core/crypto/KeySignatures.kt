package de.kumpelfunk.core.crypto

import de.kumpelfunk.core.wire.SignedKey
import org.signal.libsignal.protocol.InvalidKeyException
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.kem.KEMPublicKey

/** Prüft auf dem Server, dass niemand kaputte Schlüssel hinterlegt, an denen andere Handys scheitern. */
object KeySignatures {
    fun valid(identityKey: ByteArray, signedPreKey: SignedKey, kyberPreKey: SignedKey): Boolean = try {
        val identity = ECPublicKey(identityKey)
        ECPublicKey(signedPreKey.publicKey)
        KEMPublicKey(kyberPreKey.publicKey)
        listOf(signedPreKey, kyberPreKey).all { it.id > 0 && identity.verifySignature(it.publicKey, it.signature) }
    } catch (_: InvalidKeyException) {
        false
    }
}

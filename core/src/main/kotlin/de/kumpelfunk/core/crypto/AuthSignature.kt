package de.kumpelfunk.core.crypto

import org.signal.libsignal.protocol.InvalidKeyException
import org.signal.libsignal.protocol.ecc.ECPrivateKey
import org.signal.libsignal.protocol.ecc.ECPublicKey

/** Beweis gegenüber dem Server, dass dieses Handy zum Konto gehört. */
object AuthSignature {
    private fun message(username: String, nonce: ByteArray) = "KUMPELFUNK-AUTH-1|$username|".toByteArray() + nonce

    fun sign(privateKey: ByteArray, username: String, nonce: ByteArray): ByteArray =
        ECPrivateKey(privateKey).calculateSignature(message(username, nonce))

    fun isValidKey(publicKey: ByteArray): Boolean = parse(publicKey) != null

    fun verify(publicKey: ByteArray, username: String, nonce: ByteArray, signature: ByteArray): Boolean =
        parse(publicKey)?.verifySignature(message(username, nonce), signature) ?: false

    private fun parse(publicKey: ByteArray): ECPublicKey? = try {
        ECPublicKey(publicKey)
    } catch (_: InvalidKeyException) {
        null
    }
}

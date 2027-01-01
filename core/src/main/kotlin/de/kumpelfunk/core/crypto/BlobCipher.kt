package de.kumpelfunk.core.crypto

import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** AES-256-GCM mit frischem Schlüssel je Datei. Ausgabe: Nonce (12) + Geheimtext + Prüfwert (16). */
object BlobCipher {
    private const val NONCE = 12
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    /** Liefert Schlüssel und verschlüsselte Daten. */
    /** So viel größer ist eine verschlüsselte Datei. */
    const val OVERHEAD = 12 + 16

    fun encrypt(plain: ByteArray): Pair<ByteArray, ByteArray> {
        val key = ByteArray(32).also(random::nextBytes)
        return key to encrypt(key, plain)
    }

    fun encrypt(key: ByteArray, plain: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE).also(random::nextBytes)
        return nonce + cipher(Cipher.ENCRYPT_MODE, key, nonce).doFinal(plain)
    }

    fun decrypt(key: ByteArray, data: ByteArray): ByteArray {
        if (key.size != 32 || data.size < NONCE) throw UndecryptableException()
        return try {
            cipher(Cipher.DECRYPT_MODE, key, data.copyOf(NONCE)).doFinal(data, NONCE, data.size - NONCE)
        } catch (e: GeneralSecurityException) {
            throw UndecryptableException(e)
        }
    }

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray) =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        }
}

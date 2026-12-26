package de.kumpelfunk.core.status

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Die Reihenfolge steht so im Zettel. Neue Arten nur hinten anfügen. */
enum class StatusKind { ONLINE, LAST_SEEN, AWAY, QUIET }

/**
 * Ein Statuszettel. [number] steigt je Kontakt, damit alte Zettel nicht zurückkommen.
 * [validMinutes] 0 heißt ohne eigenes Ende, dann gilt nur die allgemeine Grenze.
 */
data class StatusSlip(val kind: StatusKind, val number: Long, val validMinutes: Int) {

    /** AES-256-GCM: Nonce (12) + Geheimtext (32) + Prüfwert (16), also immer 60 Byte. */
    fun seal(key: ByteArray, from: String, to: String): ByteArray {
        require(key.size == KEY && validMinutes >= 0) { "invalid slip" }
        // Fassung, Art, Nummer, Minuten, der Rest bleibt null.
        val plain = ByteBuffer.allocate(PLAIN).put(VERSION).put(kind.ordinal.toByte()).putLong(number).putInt(validMinutes).array()
        val nonce = ByteArray(NONCE).also(random::nextBytes)
        return nonce + cipher(Cipher.ENCRYPT_MODE, key, nonce, from, to).doFinal(plain)
    }

    companion object {
        private const val VERSION: Byte = 1
        private const val KEY = 32
        private const val NONCE = 12
        private const val PLAIN = 32
        private const val TAG = 16
        private val random = SecureRandom()

        /** null bei allem, was nicht genau so von [from] an [to] versiegelt wurde. */
        fun open(body: ByteArray, key: ByteArray, from: String, to: String): StatusSlip? {
            if (key.size != KEY || body.size != NONCE + PLAIN + TAG) return null
            val plain = try {
                cipher(Cipher.DECRYPT_MODE, key, body.copyOf(NONCE), from, to).doFinal(body, NONCE, body.size - NONCE)
            } catch (e: GeneralSecurityException) {
                return null
            }
            val data = ByteBuffer.wrap(plain)
            if (plain.size != PLAIN || data.get() != VERSION) return null
            val kind = StatusKind.entries.getOrNull(data.get().toInt()) ?: return null
            val number = data.getLong()
            val minutes = data.getInt()
            if (minutes < 0) return null
            while (data.hasRemaining()) if (data.get() != 0.toByte()) return null
            return StatusSlip(kind, number, minutes)
        }

        private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray, from: String, to: String) =
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG * 8, nonce))
                updateAAD("kumpelfunk-status-1|$from|$to".toByteArray())
            }
    }
}

/**
 * Was je Kontakt für den Status gemerkt wird: der eigene Schlüssel und seiner, jeweils mit der letzten Nummer.
 * [dropAccount] ist das Konto, dessen Zettel beim Server noch zu verwerfen ist.
 * Absichtlich keine data class, damit die Schlüssel nie in einer Textausgabe landen. Kommt nie in eine Sicherung.
 */
class StatusKeys(
    val username: String, val own: ByteArray?, val ownNumber: Long, val theirs: ByteArray?, val theirNumber: Long,
    val dropAccount: String?,
)

package de.kumpelfunk.core.store

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Der Geheimcode für versteckte Chats. Gespeichert wird nur ein langsamer, gesalzener Prüfwert. */
object HiddenCode {
    const val MIN_LENGTH = 4
    const val MAX_LENGTH = 40
    private const val SALT = 16
    private const val ROUNDS = 200_000

    /** null, wenn er zu kurz oder zu lang ist. Groß und klein zählt nicht, die Tastatur schreibt gern groß. */
    fun normalize(text: String): String? = text.trim().lowercase().takeIf { it.length in MIN_LENGTH..MAX_LENGTH }

    internal fun seal(code: String): ByteArray = ByteArray(SALT).also(SecureRandom()::nextBytes).let { it + hash(code, it) }

    internal fun matches(text: String, sealed: ByteArray): Boolean {
        val code = normalize(text) ?: return false
        return MessageDigest.isEqual(hash(code, sealed.copyOf(SALT)), sealed.copyOfRange(SALT, sealed.size))
    }

    private fun hash(code: String, salt: ByteArray) =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(code.toCharArray(), salt, ROUNDS, 256)).encoded
}

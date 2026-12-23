package de.kumpelfunk.core.crypto

import de.kumpelfunk.core.store.cleanNickname
import de.kumpelfunk.core.wire.InviteCode
import de.kumpelfunk.core.wire.Username
import java.security.SecureRandom
import java.util.Base64

/** [name] fehlt in Codes bis Version 1.10. [invite] und [secret] gibt es nur in Einladungen. */
class ScannedCode(
    val username: String, val identityKey: ByteArray, val name: String?, val invite: String? = null, val secret: String? = null,
) {
    operator fun component1() = username
    operator fun component2() = identityKey
    operator fun component3() = name
}

/**
 * Inhalt des QR-Codes: kumpelfunk:2:<kennung>:<base64url identityKey>:<base64url name>. Bis 1.10 Fassung 1 ohne Namen.
 * Eine Einladung ist Fassung 3 und hat dahinter noch den Einladungscode und ein Geheimnis, das der Server nie sieht.
 */
object ContactCode {
    private const val OLD = "kumpelfunk:1:"
    private const val PREFIX = "kumpelfunk:2:"
    private const val INVITATION = "kumpelfunk:3:"
    private const val KEY_LENGTH = 33
    private const val MAX_CODE = 500

    fun encode(username: String, identityKey: ByteArray, name: String): String =
        "$PREFIX$username:${encoder.encodeToString(identityKey)}:${encoder.encodeToString(name.toByteArray())}"

    fun encodeInvitation(username: String, identityKey: ByteArray, name: String, invite: String, secret: String): String =
        INVITATION + encode(username, identityKey, name).removePrefix(PREFIX) + ":$invite:$secret"

    fun decode(code: String): ScannedCode? {
        if (code.length > MAX_CODE) return null
        val parts = when {
            code.startsWith(PREFIX) -> code.removePrefix(PREFIX).split(":").takeIf { it.size == 3 }
            code.startsWith(INVITATION) -> code.removePrefix(INVITATION).split(":")
                .takeIf { it.size == 5 && InviteCode.isValid(it[3]) && SECRET.matches(it[4]) }
            code.startsWith(OLD) -> code.removePrefix(OLD).split(":").takeIf { it.size == 2 }
            else -> null
        } ?: return null
        val username = Username.normalize(parts[0]) ?: return null
        return try {
            val key = Base64.getUrlDecoder().decode(parts[1])
            val name = parts.getOrNull(2)?.let { cleanNickname(Base64.getUrlDecoder().decode(it).decodeToString()) }
            if (key.size == KEY_LENGTH) ScannedCode(username, key, name, parts.getOrNull(3), parts.getOrNull(4)) else null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun newSecret(): String = encoder.encodeToString(ByteArray(16).also(random::nextBytes))

    private val random = SecureRandom()
    private val SECRET = Regex("[A-Za-z0-9_-]{22}")
    private val encoder get() = Base64.getUrlEncoder().withoutPadding()
}

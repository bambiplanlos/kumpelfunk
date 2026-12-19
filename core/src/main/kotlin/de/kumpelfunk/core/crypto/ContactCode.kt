package de.kumpelfunk.core.crypto

import de.kumpelfunk.core.wire.Username
import java.util.Base64

/** Inhalt des QR-Codes: kumpelfunk:1:<username>:<base64url identityKey> */
object ContactCode {
    private const val PREFIX = "kumpelfunk:1:"
    private const val KEY_LENGTH = 33

    fun encode(username: String, identityKey: ByteArray): String =
        "$PREFIX$username:" + Base64.getUrlEncoder().withoutPadding().encodeToString(identityKey)

    fun decode(code: String): Pair<String, ByteArray>? {
        if (!code.startsWith(PREFIX)) return null
        val parts = code.removePrefix(PREFIX).split(":")
        if (parts.size != 2) return null
        val username = Username.normalize(parts[0]) ?: return null
        val key = try {
            Base64.getUrlDecoder().decode(parts[1])
        } catch (_: IllegalArgumentException) {
            return null
        }
        return if (key.size == KEY_LENGTH) username to key else null
    }
}

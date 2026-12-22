package de.kumpelfunk.server

import de.kumpelfunk.core.crypto.AuthSignature
import java.time.Clock
import java.util.Base64

class Session(val username: String, val accountId: String, val expiresAt: Long)

/** Anmeldung per Signatur. Aufgaben und Tokens liegen nur im Arbeitsspeicher. */
class Auth(private val accounts: Accounts, private val clock: Clock) {
    private val nonces = HashMap<String, Pair<String, Long>>()
    private val sessions = HashMap<String, Session>()

    @Synchronized
    fun challenge(username: String): ByteArray {
        val now = clock.millis()
        nonces.values.removeIf { it.second <= now }
        val nonce = randomBytes(32)
        nonces[nonce.key()] = username to now + NONCE_MILLIS
        return nonce
    }

    /** Jede Aufgabe gilt nur einmal. */
    @Synchronized
    fun redeem(username: String, nonce: ByteArray): Boolean {
        val (owner, expires) = nonces.remove(nonce.key()) ?: return false
        return owner == username && expires > clock.millis()
    }

    @Synchronized
    fun login(username: String, nonce: ByteArray, signature: ByteArray): String? {
        val now = clock.millis()
        if (!redeem(username, nonce)) return null
        val (accountId, authKey) = accounts.authKey(username) ?: return null
        if (!AuthSignature.verify(authKey, username, nonce, signature)) return null
        sessions.values.removeIf { it.expiresAt <= now }
        val token = randomId(32)
        sessions[sha256(token)] = Session(username, accountId, now + TOKEN_MILLIS)
        return token
    }

    /** null, wenn der Token falsch oder abgelaufen ist oder das Konto gesperrt wurde. */
    @Synchronized
    fun session(token: String): Session? =
        sessions[sha256(token)]?.takeIf { it.expiresAt > clock.millis() && accounts.exists(it.accountId) }

    private fun ByteArray.key() = Base64.getEncoder().encodeToString(this)

    private companion object {
        const val NONCE_MILLIS = 60_000L
        const val TOKEN_MILLIS = 24 * 3_600_000L
    }
}

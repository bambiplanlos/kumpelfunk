package de.kumpelfunk.server

import de.kumpelfunk.core.wire.RelayResponse
import java.nio.file.Path
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.io.path.readText

/**
 * Stellt Zugänge für den Vermittler (coturn) aus. Er kennt dasselbe [secret] und prüft sie selbst, deshalb muss
 * niemand sie speichern. Der Name ist zufällig, sonst wüsste der Vermittler, wer gerade spricht. Er bleibt vier
 * Stunden gleich, denn coturn begrenzt die Leitungen je Name. Wem er gehört, steht nur im Arbeitsspeicher.
 */
class Relay(private val urls: List<String>, private val secret: String) {
    private class Name(val value: String, val since: Long)

    private val names = HashMap<String, Name>()

    @Synchronized
    private fun name(accountId: String, now: Long): String {
        names.values.removeIf { now - it.since >= VALID.toMillis() }
        return names.getOrPut(accountId) { Name(ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }, now) }.value
    }

    fun access(clock: Clock, accountId: String): RelayResponse {
        val expires = clock.instant().plus(VALID)
        val username = "${expires.epochSecond}:${name(accountId, clock.millis())}"
        return RelayResponse(urls, username, password(secret, username), expires.toEpochMilli())
    }

    companion object {
        private val VALID = Duration.ofHours(4)
        private const val MIN_SECRET = 32
        private val random = SecureRandom()

        /** So rechnet coturn mit „use-auth-secret“, SHA-1 ist dort fest vorgegeben. */
        fun password(secret: String, username: String): String {
            val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(secret.toByteArray(), "HmacSHA1")) }
            return Base64.getEncoder().encodeToString(mac.doFinal(username.toByteArray()))
        }

        fun load(file: Path, urls: String): Relay {
            val secret = file.readText().trim()
            require(secret.length >= MIN_SECRET) { "relay secret too short" }
            val list = urls.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            require(list.isNotEmpty()) { "relay urls missing" }
            return Relay(list, secret)
        }
    }
}

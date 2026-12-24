package de.kumpelfunk.server

import de.kumpelfunk.core.client.KumpelfunkClient
import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.net.HttpServerApi
import de.kumpelfunk.core.store.InMemoryImageFiles
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.wire.RelayResponse
import java.time.Duration
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class RelayTest {
    private val urls = listOf("turn:beispiel.de:3478?transport=udp", "turns:beispiel.de:5349?transport=tcp")
    private val relay = Relay(urls, "geheim")

    private suspend fun ServerTest.ask(token: String?) = post("/v1/calls/credentials", "", token)

    private suspend fun ServerTest.client(name: String): KumpelfunkClient {
        val store = InMemoryKumpelfunkStore()
        return KumpelfunkClient(
            store, SignalCryptoEngine(store, clock), HttpServerApi(http) { "http://localhost" }, InMemoryImageFiles(), clock,
        ).also { it.register(invite(), name) }
    }

    @Test
    fun kennwortPasstZuCoturn() {
        // Bekannter Prüfwert für HMAC-SHA1. coturn vergleicht genau dieses Ergebnis in Base64.
        assertEquals("3nybhbi3iqa8ino29wqQcBydtNk=", Relay.password("key", "The quick brown fox jumps over the lazy dog"))
    }

    @Test
    fun zugangGiltVierStundenUndNenntNiemanden() = serverTest(relay = relay) {
        val anna = user("anna")
        val answer = ask(anna.token)
        assertEquals(200, answer.status.value)
        val access = answer.read<RelayResponse>()
        assertEquals(urls, access.urls)
        val expires = clock.instant().plus(Duration.ofHours(4))
        assertEquals(expires.toEpochMilli(), access.expiresAt)
        assertTrue(Regex("${expires.epochSecond}:[0-9a-f]{32}").matches(access.username), access.username)
        assertEquals(Relay.password("geheim", access.username), access.password)
    }

    @Test
    fun nurAngemeldetUndBegrenzt() = serverTest(relay = relay) {
        val anna = user("anna")
        val bob = user("bob")
        assertEquals(401, ask(null).status.value)
        repeat(10) { assertEquals(200, ask(anna.token).status.value) }
        assertEquals(429, ask(anna.token).status.value)
        assertEquals(200, ask(bob.token).status.value)
    }

    @Test
    fun ohneVermittlerGibtEsKeineAnrufe() = serverTest {
        assertEquals(503, ask(user("anna").token).status.value)
        assertNull(client("bob").callRelay())
    }

    @Test
    fun dieAppBekommtDenZugang() = serverTest(relay = relay) {
        assertEquals(urls, client("bob").callRelay()?.urls)
    }

    @Test
    fun geheimnisKommtAusEinerDatei() {
        val file = createTempFile()
        try {
            file.writeText("geheim-und-lang-genug-fuer-den-vermittler\n")
            val access = Relay.load(file, "a, b").access(TestClock(), "konto")
            assertEquals(listOf("a", "b"), access.urls)
            assertEquals(Relay.password("geheim-und-lang-genug-fuer-den-vermittler", access.username), access.password)
            assertFailsWith<IllegalArgumentException> { Relay.load(file, " , ") }
            // Lieber gar nicht starten als mit einem erratbaren Geheimnis.
            file.writeText("kurz")
            assertFailsWith<IllegalArgumentException> { Relay.load(file, "a") }
        } finally {
            file.deleteExisting()
        }
    }

    /** coturn zählt je Name. Mit immer neuen Namen könnte ein einziges Konto alle Leitungen belegen. */
    @Test
    fun einKontoBekommtNichtBeliebigVieleNamen() = serverTest(relay = relay) {
        val (anna, bob) = user("anna") to user("bob")
        suspend fun name(user: TestUser) = ask(user.token).read<RelayResponse>().username.substringAfter(':')
        val first = name(anna)
        clock.advance(Duration.ofMinutes(2))
        assertEquals(first, name(anna))
        assertNotEquals(first, name(bob))
        clock.advance(Duration.ofHours(4))
        assertNotEquals(first, name(anna))
    }
}

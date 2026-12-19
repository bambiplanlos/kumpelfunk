package de.kumpelfunk.server

import de.kumpelfunk.core.wire.SessionRequest
import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.test.assertEquals

class AuthTest {
    @Test
    fun falscheSignaturWirdAbgelehnt() = serverTest {
        user("anna")
        assertEquals(401, login(TestUser("anna"), nonce("anna")).status.value)
        assertEquals(401, post("/v1/auth/session", SessionRequest("anna", nonce("anna"), ByteArray(3))).status.value)
    }

    @Test
    fun aufgabeGiltNurEinmal() = serverTest {
        val anna = user("anna")
        val nonce = nonce("anna")
        assertEquals(200, login(anna, nonce).status.value)
        assertEquals(401, login(anna, nonce).status.value)
    }

    @Test
    fun aufgabeLaeuftNach60SekundenAb() = serverTest {
        val anna = user("anna")
        val nonce = nonce("anna")
        clock.advance(Duration.ofSeconds(61))
        assertEquals(401, login(anna, nonce).status.value)
    }

    @Test
    fun selbstAusgedachteOderFremdeAufgabeWirdAbgelehnt() = serverTest {
        val anna = user("anna")
        user("bob")
        assertEquals(401, login(anna, ByteArray(32)).status.value)
        assertEquals(401, login(anna, nonce("bob")).status.value)
    }

    @Test
    fun unbekannterNameBekommtAuchEineAufgabe() = serverTest {
        assertEquals(32, nonce("niemand").size)
        assertEquals(401, login(TestUser("niemand"), nonce("niemand")).status.value)
    }

    @Test
    fun tokenLaeuftNach24StundenAb() = serverTest {
        val anna = user("anna")
        clock.advance(Duration.ofHours(24).minusSeconds(1))
        assertEquals(200, keys("anna", anna.token).status.value)
        clock.advance(Duration.ofSeconds(2))
        assertEquals(401, keys("anna", anna.token).status.value)
    }
}

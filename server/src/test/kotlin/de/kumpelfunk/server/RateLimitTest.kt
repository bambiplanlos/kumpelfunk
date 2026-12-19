package de.kumpelfunk.server

import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RateLimitTest {
    @Test
    fun zaehltProSchluesselUndMinute() {
        val clock = TestClock()
        val limit = RateLimiter(clock)
        repeat(3) { assertTrue(limit.allow("a", 3)) }
        assertFalse(limit.allow("a", 3))
        assertTrue(limit.allow("b", 3))
        clock.advance(Duration.ofMinutes(1))
        assertTrue(limit.allow("a", 3))
    }

    @Test
    fun adressenWerdenNachEinerMinuteVergessen() {
        val clock = TestClock()
        val limit = RateLimiter(clock)
        repeat(5) { limit.allow("ip$it", 3) }
        assertEquals(5, limit.size)
        clock.advance(Duration.ofMinutes(2))
        limit.allow("neu", 3)
        limit.purge()
        assertEquals(1, limit.size)
    }

    @Test
    fun einunddreissigsterSchluesselabrufWirdGebremst() = serverTest {
        val anna = user("anna")
        val bob = user("bob")
        repeat(30) { assertEquals(200, keys("bob", anna.token).status.value) }
        assertEquals(429, keys("bob", anna.token).status.value)
        assertEquals(200, keys("anna", bob.token).status.value)
    }

    @Test
    fun elfteRegistrierungWirdGebremst() = serverTest {
        repeat(10) { assertEquals(403, register(TestUser("anna"), "falsch").status.value) }
        assertEquals(429, register(TestUser("anna"), "falsch").status.value)
    }
}

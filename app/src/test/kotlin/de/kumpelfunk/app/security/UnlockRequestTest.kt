package de.kumpelfunk.app.security

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UnlockRequestTest {
    private var now = 1_000_000L
    private val request = UnlockRequest({ now })

    private fun later(seconds: Long) { now += seconds * 1_000 }

    @Test
    fun nachDemAbbrechenFragtErstDieTasteWieder() {
        request.onStart()
        assertTrue(request.ask(automatic = true))
        later(5)
        assertFalse(request.answered(confirmed = false))
        assertFalse(request.ask(automatic = true))
        assertTrue(request.ask(automatic = false))
    }

    @Test
    fun rueckkehrFragtGenauEinmalNeu() {
        request.onStart()
        request.ask(automatic = true)
        later(5)
        request.onStart()
        request.answered(confirmed = false)
        assertTrue(request.ask(automatic = true))
        assertFalse(request.ask(automatic = true))
    }

    @Test
    fun offeneAbfrageBekommtKeineZweiteAuchNichtNachDemDrehen() {
        request.onStart()
        request.ask(automatic = true)
        val rebuilt = UnlockRequest({ now }, request.askedAt)
        rebuilt.onStart()
        assertFalse(rebuilt.ask(automatic = true))
        assertTrue(rebuilt.answered(confirmed = true))
    }

    @Test
    fun doppelterTippFragtEinmal() {
        assertTrue(request.ask(automatic = false))
        assertFalse(request.ask(automatic = false))
    }

    @Test
    fun ohneAntwortHilftDieTaste() {
        request.onStart()
        request.ask(automatic = true)
        later(1)
        assertTrue(request.ask(automatic = false))
    }

    private fun answeredAfter(millis: Long): Boolean {
        request.onStart()
        request.ask(automatic = true)
        now += millis
        request.onStart()
        return request.answered(confirmed = true)
    }

    @Test
    fun knappUnterEinerMinuteZaehlt() {
        assertTrue(answeredAfter(59_999))
        assertEquals(null, request.askedAt)
        assertFalse(request.tooLate.value)
    }

    @Test
    fun nachGenauEinerMinuteZuSpaet() {
        assertFalse(answeredAfter(60_000))
        assertTrue(request.tooLate.value)
    }

    @Test
    fun nachUeberEinerMinuteZuSpaet() {
        assertFalse(answeredAfter(60_001))
        assertTrue(request.tooLate.value)
    }

    @Test
    fun liegengebliebeneBestaetigungGiltNieLaengerAlsDieSperre() {
        for (seconds in listOf(59L, 60L, 61L)) {
            val lock = AppLock { now }
            lock.onUnlocked()
            request.ask(automatic = false)
            lock.onBackground()
            later(seconds)
            lock.onForeground()
            assertEquals(!lock.locked.value, request.answered(confirmed = true), "$seconds s")
        }
    }

    @Test
    fun zuSpaetLaesstDenHinweisStehenUndDieTasteFragtNeu() {
        answeredAfter(60_000)
        assertFalse(request.ask(automatic = true))
        assertTrue(request.tooLate.value)
        assertTrue(request.ask(automatic = false))
        assertFalse(request.tooLate.value)
        assertTrue(request.answered(confirmed = true))
    }

    @Test
    fun nachDemHinweisFragtDieNaechsteRueckkehrWiederVonSelbst() {
        answeredAfter(60_000)
        request.onStart()
        assertTrue(request.ask(automatic = true))
        assertFalse(request.tooLate.value)
    }

    @Test
    fun abbrechenIstNichtZuSpaet() {
        request.ask(automatic = false)
        later(61)
        assertFalse(request.answered(confirmed = false))
        assertFalse(request.tooLate.value)
    }

    @Test
    fun bestaetigungOhneFrageOeffnetNicht() {
        assertFalse(request.answered(confirmed = true))
    }

    @Test
    fun bestaetigungVonVorDemNeustartDesHandysOeffnetNicht() {
        val restored = UnlockRequest({ now }, now + 60_000)
        assertFalse(restored.answered(confirmed = true))
    }
}

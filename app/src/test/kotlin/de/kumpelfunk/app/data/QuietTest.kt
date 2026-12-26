package de.kumpelfunk.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QuietTest {
    private val now = 1_000_000_000_000
    private val hour = 3_600_000L

    @Test
    fun nichtStoerenGiltBisZurGewaehltenZeit() {
        assertFalse(isQuiet(0, now))
        assertTrue(isQuiet(now + hour, now))
        assertTrue(isQuiet(now + 1, now))
        assertFalse(isQuiet(now, now))
        assertFalse(isQuiet(now - hour, now))
        assertTrue(isQuiet(now + 8 * hour, now))
        assertTrue(isQuiet(Long.MAX_VALUE, now))
    }

    /** Sonst bliebe nach dem Zurückstellen der Uhr alles viel länger still als gewählt. */
    @Test
    fun zurueckgestellteUhrVerlaengertNichtBeliebig() {
        assertFalse(isQuiet(now + 9 * hour, now))
        assertFalse(isQuiet(now + 30 * 24 * hour, now))
        // Ein paar Sekunden Nachstellen der Uhr beenden die 8 Stunden nicht.
        assertTrue(isQuiet(now + 8 * hour + 30_000, now))
    }

    /** Sonst schaltete eine zurückgestellte Uhr es noch einmal ein. */
    @Test
    fun abgelaufenesNichtStoerenKommtNichtWieder() {
        val saved = mutableListOf<Long>()
        val quiet = QuietEnd(now + hour, saved::add)
        assertTrue(quiet.isQuiet(now))
        assertEquals(emptyList(), saved)
        assertFalse(quiet.isQuiet(now + hour))
        assertFalse(quiet.isQuiet(now))
        assertEquals(0, quiet.until.value)
        assertEquals(listOf(0L), saved)
    }

    /** Weit zurückgestellt gilt es als abgelaufen, und die richtige Uhrzeit holt es dann nicht zurück. */
    @Test
    fun zurueckgestellteUhrBeendetEsEndgueltig() {
        val quiet = QuietEnd(now + hour) { }
        assertFalse(quiet.isQuiet(now - 24 * hour))
        assertFalse(quiet.isQuiet(now))
    }

    @Test
    fun bisZumAusschaltenBleibtEsBeiJederUhrzeit() {
        val quiet = QuietEnd(0) { }
        quiet.set(Long.MAX_VALUE)
        for (time in listOf(0, now, now + 1000 * hour)) assertTrue(quiet.isQuiet(time))
        quiet.set(0)
        assertFalse(quiet.isQuiet(now))
    }
}

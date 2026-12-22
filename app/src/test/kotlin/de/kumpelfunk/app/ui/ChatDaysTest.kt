package de.kumpelfunk.app.ui

import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.assertEquals

class ChatDaysTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(berlin).toInstant().toEpochMilli()
    private fun days(from: String, to: String) = daysAgo(at(from), at(to), berlin)

    @Test
    fun heuteGesternDatum() {
        assertEquals(0, days("2026-12-22T00:00", "2026-12-22T23:59"))
        assertEquals(1, days("2026-12-21T23:59", "2026-12-22T00:01"))
        assertEquals(3, days("2026-12-30T12:00", "2027-01-02T08:00"))
    }

    @Test
    fun zeitumstellungVerschiebtKeinenTag() {
        // Der 29. März 2026 hat 23 Stunden, der 25. Oktober 25.
        assertEquals(1, days("2026-03-29T00:30", "2026-03-30T00:15"))
        assertEquals(0, days("2026-10-25T00:10", "2026-10-25T23:50"))
        assertEquals(1, days("2026-10-24T23:50", "2026-10-25T00:10"))
    }
}

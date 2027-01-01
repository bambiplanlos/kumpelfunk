package de.kumpelfunk.app.ui

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

class MeetingTextTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(berlin).toInstant().toEpochMilli()

    @Test
    fun tagUndUhrzeitInDerZoneDesHandys() {
        val today = LocalDate.of(2027, 1, 5)
        assertEquals("Sa 9. Januar, 18 Uhr", meetingWhen(at("2027-01-09T18:00:00"), berlin, today))
        assertEquals("Sa 9. Januar, 18:05 Uhr", meetingWhen(at("2027-01-09T18:05:00"), berlin, today))
        assertEquals("So 10. Januar, 2 Uhr", meetingWhen(at("2027-01-09T18:00:00"), ZoneId.of("Asia/Tokyo"), today))
        assertEquals("Sa 1. Januar 2028, 0 Uhr", meetingWhen(at("2028-01-01T00:00:00"), berlin, today))
        assertEquals("Heute, 18 Uhr", meetingWhen(at("2027-01-05T18:00:00"), berlin, today, near = true))
        assertEquals("Morgen, 18 Uhr", meetingWhen(at("2027-01-06T18:00:00"), berlin, today, near = true))
    }

    /** Der Kalender liefert Mitternacht in Weltzeit, gemeint ist der Tag. */
    @Test
    fun gewaehlterTagBleibtDerselbeTag() {
        val picked = LocalDate.of(2027, 3, 28).toEpochDay() * 86_400_000
        assertEquals(at("2027-03-28T18:00:00"), meetingAt(picked, LocalTime.of(18, 0), berlin))
        assertEquals(LocalDate.of(2027, 3, 28), LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(meetingAt(picked, LocalTime.of(0, 30), ZoneId.of("America/New_York"))), ZoneId.of("America/New_York")).toLocalDate())
        assertEquals(picked, pickedDay(at("2027-03-28T00:30:00"), berlin))
    }
}

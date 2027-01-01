package de.kumpelfunk.app.ui

import android.content.Context
import de.kumpelfunk.app.R
import de.kumpelfunk.core.content.Meeting
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** „Sa 9. Januar, 18 Uhr“, mit [near] auch „Heute“ und „Morgen“. Immer in der Zone dieses Handys. */
fun meetingWhen(at: Long, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone), near: Boolean = false): String {
    val time = Instant.ofEpochMilli(at).atZone(zone)
    val date = time.toLocalDate()
    val day = when {
        near && date == today -> "Heute"
        near && date == today.plusDays(1) -> "Morgen"
        else -> time.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.GERMAN).removeSuffix(".") +
            time.format(DateTimeFormatter.ofPattern(if (date.year == today.year) " d. MMMM" else " d. MMMM yyyy", Locale.GERMAN))
    }
    return "$day, ${meetingClock(at, zone)}"
}

fun meetingClock(at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    Instant.ofEpochMilli(at).atZone(zone).let { it.format(DateTimeFormatter.ofPattern(if (it.minute == 0) "H 'Uhr'" else "H:mm 'Uhr'", Locale.GERMAN)) }

/** [day] ist Mitternacht in Weltzeit, so nennt die Tagesauswahl ihren Tag. */
fun meetingAt(day: Long, time: LocalTime, zone: ZoneId = ZoneId.systemDefault()): Long =
    Instant.ofEpochMilli(day).atZone(ZoneOffset.UTC).toLocalDate().atTime(time).atZone(zone).toInstant().toEpochMilli()

fun pickedDay(at: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
    Instant.ofEpochMilli(at).atZone(zone).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

/** Eine Zeile für Vorschau, Zitat und Mitteilung. Beim Senden ist es auch der Text für Versionen ohne Treffen. */
fun meetingText(context: Context, meeting: Meeting): String {
    val what = listOf(meeting.title, meetingWhen(meeting.at), meeting.place).filter { it.isNotEmpty() }.joinToString(", ")
    return context.getString(if (meeting.cancelled) R.string.meeting_text_cancelled else if (meeting.revision > 1) R.string.meeting_text_changed else R.string.meeting_text, what)
}

package de.kumpelfunk.app.ui

import android.content.Context
import android.text.format.DateUtils
import de.kumpelfunk.app.R
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Kalendertage zwischen Nachricht und jetzt. Zählt nach Datum, damit die Zeitumstellung nichts verschiebt. */
fun daysAgo(timestamp: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long = ChronoUnit.DAYS.between(
    Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate(), Instant.ofEpochMilli(now).atZone(zone).toLocalDate(),
)

fun clockText(context: Context, timestamp: Long): String =
    DateUtils.formatDateTime(context, timestamp, DateUtils.FORMAT_SHOW_TIME)

/** Der Trenner im Chat: Heute, Gestern, sonst Wochentag und Datum. */
fun dayText(context: Context, timestamp: Long, now: Long): String = when (daysAgo(timestamp, now)) {
    0L -> context.getString(R.string.today)
    1L -> context.getString(R.string.yesterday)
    else -> DateUtils.formatDateTime(context, timestamp, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY)
}

/** Kurz für die Chatliste: Uhrzeit, Gestern, Wochentag oder Datum. */
fun listTimeText(context: Context, timestamp: Long, now: Long): String = when (daysAgo(timestamp, now)) {
    0L -> clockText(context, timestamp)
    1L -> context.getString(R.string.yesterday)
    in 2L..6L -> DateUtils.formatDateTime(context, timestamp, DateUtils.FORMAT_SHOW_WEEKDAY)
    else -> DateUtils.formatDateTime(context, timestamp, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NUMERIC_DATE)
}

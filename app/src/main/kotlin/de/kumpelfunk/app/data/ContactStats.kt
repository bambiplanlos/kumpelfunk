package de.kumpelfunk.app.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/** Was als Austausch zählt. Hinweise, Reaktionen und Gelöschtes gehören nicht dazu. */
enum class Exchange { MESSAGE, MEDIA, CALL }

/** So viele Zeichen vom Anfang eines gespeicherten Inhalts reichen für [exchangeOf]. */
const val EXCHANGE_START = 20

/** Erkennt die Art am Anfang des Inhalts. So muss zum Zählen niemand Texte und Vorschaubilder lesen. */
fun exchangeOf(start: String): Exchange? = when (start.removePrefix("{\"t\":\"").substringBefore('"')) {
    "text", "voice" -> Exchange.MESSAGE
    "image", "video", "once" -> Exchange.MEDIA
    "callNotice" -> Exchange.CALL
    else -> null
}

/** [days] sind Nachrichten, Fotos und Videos je Tag, der letzte Eintrag ist heute. [change] vergleicht sie
 * in Prozent mit den 30 Tagen davor und fehlt, wenn es da nichts gab. Entsteht nur auf dem Handy und wird nicht gespeichert. */
class ContactStats(val messages: Int, val media: Int, val calls: Int, val days: List<Int>, val change: Int? = null) {
    val total get() = messages + media + calls
}

private const val DAYS = 30

/** [entries] sind Art und Zeit. Löscht sich im Chat etwas selbst ([vanishing]), wäre jeder Vergleich falsch. */
fun contactStats(entries: List<Pair<Exchange, Long>>, now: Long, zone: ZoneId, vanishing: Boolean = false): ContactStats {
    val today = day(now, zone)
    val days = IntArray(DAYS)
    var before = 0
    for ((kind, time) in entries) {
        if (kind == Exchange.CALL) continue
        // Bei verstellter Uhr liegt der Tag außerhalb, dann zählt nur die Summe.
        val age = ChronoUnit.DAYS.between(day(time, zone), today)
        if (age in 0 until DAYS) days[DAYS - 1 - age.toInt()]++ else if (age in DAYS until 2 * DAYS) before++
    }
    fun count(kind: Exchange) = entries.count { it.first == kind }
    val change = if (vanishing || before == 0) null else ((days.sum() - before) * 100.0 / before).roundToInt()
    return ContactStats(count(Exchange.MESSAGE), count(Exchange.MEDIA), count(Exchange.CALL), days.toList(), change)
}

private fun day(time: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()

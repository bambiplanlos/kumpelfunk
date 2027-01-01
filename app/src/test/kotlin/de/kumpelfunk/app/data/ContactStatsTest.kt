package de.kumpelfunk.app.data

import de.kumpelfunk.core.call.EndReason
import de.kumpelfunk.core.content.Content
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

class ContactStatsTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private val now = at("2026-12-31T12:00:00")
    private val none = ByteArray(0)

    private fun message(content: Content, time: Long = now) = exchangeOf(content.encode().decodeToString().take(EXCHANGE_START))?.let { it to time }

    private fun stats(vararg entries: Pair<Exchange, Long>?, now: Long = this.now) = contactStats(entries.filterNotNull(), now, zone)

    /** Mit den Bytes, wie sie im Speicher stehen, denn dort wird nur der Anfang gelesen. */
    @Test
    fun jedeArtZaehltAnIhrerStelle() {
        val stats = stats(
            message(Content.Text("Moin")), message(Content.Voice("b", none, none, 1, 1000)),
            message(Content.Image("b", none, none, 1, 1, 1)), message(Content.Video("b", none, none, 1, 1, 1, 1, none)),
            message(Content.Once("b", none, none, 1, 1, 1)), message(Content.CallNotice(EndReason.HANGUP, 60)), message(Content.CallNotice(EndReason.MISSED)),
            message(Content.Deleted), message(Content.Timer(60)), message(Content.Unknown), message(Content.Reaction("1", "👍")),
        )
        assertEquals(listOf(2, 3, 2), listOf(stats.messages, stats.media, stats.calls))
        assertEquals(7, stats.total)
        assertEquals(5, stats.days.last(), "Anrufe stehen nicht im Verlauf der Nachrichten")
    }

    @Test
    fun jedeZaehlbareArtIstBekannt() {
        for (start in Content.CONTACT_STARTS) assertEquals(true, exchangeOf(start.take(EXCHANGE_START)) != null && start.length <= EXCHANGE_START, start)
    }

    @Test
    fun derVerlaufHatDreissigTageBisHeute() {
        val stats = stats(
            message(Content.Text("a"), at("2026-12-31T00:00:00")), message(Content.Text("b"), at("2026-12-30T23:59:59")),
            message(Content.Text("c"), at("2026-12-02T00:00:00")), message(Content.Text("d"), at("2026-12-01T23:59:59")),
        )
        assertEquals(4, stats.messages)
        assertEquals(30, stats.days.size)
        assertEquals(listOf(1, 1, 1), listOf(stats.days[0], stats.days[28], stats.days[29]))
        assertEquals(3, stats.days.sum())
    }

    /** Am 25.10.2026 hat der Tag 25 Stunden. */
    @Test
    fun zeitumstellungVerschiebtKeinenTag() {
        val stats = stats(message(Content.Text("a"), at("2026-10-24T23:30:00")), now = at("2026-10-26T00:10:00"))
        assertEquals(1, stats.days[27])
    }

    @Test
    fun verstellteUhrBringtNichtsDurcheinander() {
        val stats = stats(message(Content.Text("a"), at("2030-01-01T00:00:00")), message(Content.Text("b"), 0), message(Content.Text("c"), Long.MAX_VALUE))
        assertEquals(3, stats.messages)
        assertEquals(0, stats.days.sum())
    }

    @Test
    fun vergleichMitDenDreissigTagenDavor() {
        val before = message(Content.Text("a"), at("2026-11-20T12:00:00"))
        val today = message(Content.Text("b"))
        val call = message(Content.CallNotice(EndReason.HANGUP, 60))
        assertEquals(50, stats(before, before, today, today, today, call).change)
        assertEquals(-50, stats(before, before, today).change)
        assertEquals(null, stats(today).change)
        assertEquals(null, stats(message(Content.Text("a"), at("2026-10-20T12:00:00")), today).change)
        assertEquals(null, contactStats(listOfNotNull(before, today, today), now, zone, vanishing = true).change)
    }
}

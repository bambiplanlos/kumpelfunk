package de.kumpelfunk.app.data

import de.kumpelfunk.core.content.Answer
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.Meeting
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CalendarTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private val now = at("2027-01-05T12:00:00")
    private val soon = at("2027-01-09T18:00:00")
    private val people = listOf(
        Contact("anna", nickname = "Anni"), Contact("bob", blocked = true), Contact("carl", hidden = true), Contact("dora", request = true),
        Contact("emil", listed = false), Contact("frida"),
    )
    private val group = Group("g", "Runde", listOf("ich", "anna", "bob", "carl", "emil"), "anna", 1)

    private fun meeting(
        chat: String, id: String = chat, from: String? = chat, at: Long = soon, cancelled: Boolean = false, changedAt: Long? = null, revision: Int = 1,
    ) = StoredMessage(
        id, chat, from == null, Content.Text("x", meeting = Meeting(id, at, revision = revision, asked = revision, cancelled = cancelled, changedAt = changedAt)),
        MessageState.RECEIVED, now - 5000, true, sender = from.takeIf { chat.startsWith("#") },
    )

    private fun answer(chat: String, target: String, from: String?, going: Boolean, time: Long = now) = StoredMessage(
        "$from$target", chat, from == null, Content.Reaction(target, null, answer = Answer(going)), MessageState.RECEIVED, time, true,
        sender = from.takeIf { chat.startsWith("#") },
    )

    private fun calendar(messages: List<StoredMessage>, answers: List<StoredMessage> = emptyList(), groups: List<Group> = listOf(group), now: Long = this.now) =
        calendarNow(MeetingData(people, groups, messages, answers), now, zone)

    @Test
    fun kumpelsUndGruppenBleibenGetrennt() {
        val calendar = calendar(listOf(meeting("#g", "Kino", "anna"), meeting("anna", "Grillen"), meeting("frida", "Sport", null)))
        assertEquals(listOf("Grillen" to "Anni", "Sport" to "frida"), calendar.friends.map { it.meeting.title to it.title })
        assertEquals(listOf("Kino" to "Runde"), calendar.groups.map { it.meeting.title to it.title })
        assertEquals(listOf("Grillen"), calendar.friends.filter { it.open }.map { it.meeting.title })
    }

    @Test
    fun verstecktesBlockiertesUndAnfragenKommenNirgendsVor() {
        val messages = listOf("bob", "carl", "dora", "emil").map { meeting(it) } + listOf("bob", "carl").map { meeting("#g", "g$it", it) }
        assertEquals(0, calendar(messages).let { it.friends.size + it.groups.size })
        for (other in listOf(group.copy(hidden = true), group.copy(status = GroupStatus.INVITED), group.copy(status = GroupStatus.LEFT))) {
            assertEquals(0, calendar(listOf(meeting("#g", from = "anna")), groups = listOf(other)).groups.size)
        }
        val shown = calendar(listOf(meeting("#g", from = "anna")), listOf("bob", "carl", "emil").map { answer("#g", "#g", it, true) }).groups.single()
        assertEquals(setOf("anna", "emil"), shown.going)
    }

    @Test
    fun abHeuteOhneAbgesagtes() {
        val calendar = calendar(
            listOf(
                meeting("anna", "gestern", at = at("2027-01-04T23:59:00")), meeting("anna", "vorhin", at = at("2027-01-05T00:00:00")),
                meeting("anna", "später", at = soon + 1), meeting("anna", "abgesagt", cancelled = true), meeting("anna", "bald"),
            ),
        )
        assertEquals(listOf("vorhin", "bald", "später"), calendar.friends.map { it.meeting.title })
        assertEquals(listOf("bald", "später"), calendar.friends.filter { it.open }.map { it.meeting.title })
    }

    @Test
    fun beantwortetesIstNichtMehrOffen() {
        val plans = calendar(listOf(meeting("anna", "a"), meeting("frida", "b")), listOf(answer("anna", "a", null, true), answer("frida", "b", null, false))).friends
        assertEquals(listOf(false, false), plans.map { it.open })
        assertEquals(listOf<Boolean?>(true, false), plans.map { it.own })
    }

    @Test
    fun monatBeginntMitMontagUndKenntDieZeitumstellung() {
        val days = monthGrid(YearMonth.of(2027, 1), DayOfWeek.MONDAY)
        assertEquals(listOf(null, null, null, null, LocalDate.of(2027, 1, 1)), days.take(5))
        assertEquals(0, days.size % 7)
        assertEquals(LocalDate.of(2027, 1, 31), days.last { it != null })
        assertNull(monthGrid(YearMonth.of(2027, 1), DayOfWeek.SUNDAY)[4])
        // In der Nacht zum 28.3.2027 fehlt eine Stunde.
        val plans = calendar(listOf(meeting("anna", "a", at = at("2027-03-28T00:30:00")), meeting("anna", "b", at = at("2027-03-28T23:30:00")))).friends
        assertEquals(setOf(LocalDate.of(2027, 3, 28)), plans.map { it.day(zone) }.toSet())
        assertEquals(LocalDate.of(2027, 3, 29), plans.last().day(ZoneId.of("Asia/Tokyo")))
    }

    // --- Erinnerung ---

    private fun reminders(answered: Long, checked: Long, now: Long, going: Boolean = true) =
        remindersNow(calendar(listOf(meeting("anna", "a")), listOf(answer("anna", "a", null, going, answered)), now = now), checked, now)

    @Test
    fun eineStundeVorherAberNurEinmal() {
        val due = soon - 3_600_000
        assertEquals(due, reminders(now, now, now).next)
        assertEquals(0, reminders(now, now, now).due.size)
        assertEquals(1, reminders(now, now, due).due.size)
        assertEquals(1, reminders(now, now, soon - 1).due.size)
        val after = reminders(now, due, due + 1)
        assertEquals(0, after.due.size)
        assertNull(after.next)
    }

    @Test
    fun nachBeginnOhneZusageOderErstKurzVorherStumm() {
        assertEquals(0, reminders(now, now, soon).due.size)
        assertEquals(0, reminders(now, now, soon - 5, going = false).due.size)
        assertNull(reminders(now, now, now, going = false).next)
        assertEquals(0, reminders(soon - 600_000, now, soon - 5).due.size)
    }

    // --- Glocke ---

    private fun news(messages: List<StoredMessage>, answers: List<StoredMessage> = emptyList(), looked: Long = 0, missed: List<StoredMessage> = emptyList()) =
        newsNow(MeetingData(people, listOf(group), messages, answers), missed, emptyList(), looked, now)

    @Test
    fun glockeZeigtEinladungAenderungAbsageUndAnfragen() {
        val list = news(
            listOf(
                meeting("anna", "neu"), meeting("anna", "anders", revision = 2, changedAt = now - 10), meeting("#g", "weg", "anna", cancelled = true, revision = 2, changedAt = now - 20),
                meeting("anna", "vorbei", at = now - 1), meeting("frida", "meins", null), meeting("carl"), meeting("#g", "geheim", "carl"),
            ), looked = now - 100,
        )
        assertEquals(
            listOf(NewsKind.REQUEST to "dora", NewsKind.CHANGED to "anna", NewsKind.CANCELLED to "#g", NewsKind.INVITATION to "anna"),
            list.map { it.kind to it.chat },
        )
        assertEquals(listOf(true, true, true, false), list.map { it.fresh })
    }

    @Test
    fun glockeZeigtWerZumEigenenTreffenKommt() {
        val list = news(
            listOf(meeting("#g", "meins", null), meeting("#g", "fremd", "anna")),
            listOf(answer("#g", "meins", "anna", true, now - 2), answer("#g", "meins", "emil", false, now - 1), answer("#g", "meins", "carl", true), answer("#g", "fremd", "emil", true)),
        )
        assertEquals(
            listOf(Triple(NewsKind.DECLINED, "#g", "emil"), Triple(NewsKind.GOING, "#g", "anna")),
            list.filter { it.kind == NewsKind.GOING || it.kind == NewsKind.DECLINED }.map { Triple(it.kind, it.chat, it.by) },
        )
    }

    @Test
    fun verpassteAnrufeNurVonKumpelsUndNichtUralt() {
        fun call(chat: String, time: Long) = StoredMessage("c$chat$time", chat, false, null, MessageState.RECEIVED, time, true)
        val list = news(emptyList(), missed = listOf(call("anna", now - 1), call("carl", now - 1), call("bob", now), call("frida", now - 8L * 86_400_000)))
        assertEquals(listOf("anna"), list.filter { it.kind == NewsKind.MISSED_CALL }.map { it.chat })
    }
}

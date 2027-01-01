package de.kumpelfunk.app.data

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.Meeting
import de.kumpelfunk.core.meetings.meetingViews
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.title
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** Alles, woraus Kalender, Glocke und Erinnerung entstehen. [messages] sind nur die mit einem Treffen. */
class MeetingData(val contacts: List<Contact>, val groups: List<Group>, val messages: List<StoredMessage>, val answers: List<StoredMessage>)

/**
 * Ein Treffen außerhalb des Chats. [title] nennt den Kontakt oder die Gruppe, [by] ist null beim eigenen Vorschlag.
 * [going] und [not] nennen nur andere und niemanden, der hier nicht erscheinen darf. [since] sagt, seit wann man dabei ist.
 */
class Plan(
    val id: String, val chat: String, val title: String, val meeting: Meeting, val by: String?, val own: Boolean?, val going: Set<String>,
    val not: Set<String>, val since: Long?, val open: Boolean,
) {
    val isGroup get() = Group.idOf(chat) != null
    fun day(zone: ZoneId): LocalDate = Instant.ofEpochMilli(meeting.at).atZone(zone).toLocalDate()
}

/** Beide ab heute und das Nächste zuerst. */
class CalendarNow(val friends: List<Plan>, val groups: List<Plan>) {
    val all get() = (friends + groups).sortedBy { it.meeting.at }
}

private val Contact.shown get() = listed && !request && !blocked && !hidden

/** Wer in einer sichtbaren Gruppe trotzdem nur im Chat selbst vorkommen darf. */
private fun MeetingData.shy() = contacts.filter { it.hidden || it.blocked }.map { it.username }.toSet()

/** Je Chat, was außerhalb davon zu sehen sein darf, auch Vergangenes und Abgesagtes. */
private fun MeetingData.plans(now: Long): List<Pair<Plan, StoredMessage>> {
    val shy = shy()
    val messages = messages.groupBy { it.chat }
    val answers = answers.groupBy { it.chat }
    val chats = contacts.filter { it.shown }.map { Triple(it.username, it.title, null) } +
        groups.filter { it.status == GroupStatus.ACTIVE && !it.hidden }.map { Triple(it.chat, it.name, it.members.toSet()) }
    return chats.flatMap { (chat, title, members) ->
        meetingViews(messages[chat].orEmpty(), answers[chat].orEmpty(), members).filter { it.by !in shy }.map {
            val open = it.by != null && it.own == null && !it.meeting.cancelled && it.meeting.at > now
            Plan(it.message.id, chat, title, it.meeting, it.by, it.own, it.going - shy, it.not - shy, it.since, open) to it.message
        }
    }
}

fun calendarNow(data: MeetingData, now: Long, zone: ZoneId): CalendarNow {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
    val plans = data.plans(now).map { it.first }.filter { !it.meeting.cancelled && it.meeting.at >= today }.sortedBy { it.meeting.at }
    return plans.partition { !it.isGroup }.let { (friends, groups) -> CalendarNow(friends, groups) }
}

/** Ganze Wochen, null steht für Tage aus den Nachbarmonaten. */
fun monthGrid(month: YearMonth, firstDay: DayOfWeek): List<LocalDate?> {
    val before = Math.floorMod(month.atDay(1).dayOfWeek.value - firstDay.value, 7)
    val days = List(before) { null } + (1..month.lengthOfMonth()).map(month::atDay)
    return days + List(Math.floorMod(-days.size, 7)) { null }
}

private const val AHEAD = 60L * 60 * 1000

/** [due] ist jetzt zu melden, bei [next] ist das nächste Mal nachzusehen. */
class Reminders(val due: List<Plan>, val next: Long?)

/**
 * Eine Stunde vor allem, wo man dabei ist. [checked] ist, bis wann schon nachgesehen wurde. So muss sich niemand merken,
 * woran erinnert wurde. Wer erst in der letzten Stunde zusagt, weiß es ohnehin.
 */
fun remindersNow(calendar: CalendarNow, checked: Long, now: Long): Reminders {
    val plans = calendar.all.filter { it.own == true && it.meeting.at > now && it.meeting.at - AHEAD > (it.since ?: 0) }
    val (reached, ahead) = plans.partition { it.meeting.at - AHEAD <= now }
    return Reminders(reached.filter { it.meeting.at - AHEAD > checked }, ahead.minOfOrNull { it.meeting.at - AHEAD })
}

enum class NewsKind { REQUEST, MISSED_CALL, MOMENT, INVITATION, CHANGED, CANCELLED, GOING, DECLINED }

/** Eine Zeile in der Glocke. [by] nennt, wer vorgeschlagen oder geantwortet hat. [time] fehlt bei Anfragen, die stehen da, solange sie offen sind. */
class News(val kind: NewsKind, val chat: String, val id: String, val title: String, val time: Long?, val fresh: Boolean, val meeting: Meeting? = null, val by: String? = null)

/** Älteres steht nicht mehr in der Glocke. */
const val NEWS_MILLIS = 7L * 24 * 60 * 60 * 1000

/** [missed] sind verpasste Anrufe, [moments] ungesehene fremde Momente als Kennung, Besitzer und Zeit. [looked] ist, bis wann zuletzt nachgesehen wurde. */
fun newsNow(data: MeetingData, missed: List<StoredMessage>, moments: List<Triple<String, String, Long>>, looked: Long, now: Long): List<News> {
    val shown = data.contacts.filter { it.shown }.associateBy { it.username }
    fun news(kind: NewsKind, chat: String, id: String, title: String, time: Long, plan: Plan? = null) =
        News(kind, chat, id, title, time, time > looked, plan?.meeting, plan?.by)
    val requests = data.contacts.filter { it.request && !it.blocked && !it.hidden }.map { News(NewsKind.REQUEST, it.username, it.username, it.title, null, true) }
    val calls = missed.mapNotNull { call -> shown[call.chat]?.let { news(NewsKind.MISSED_CALL, call.chat, call.id, it.title, call.timestamp) } }
    val shared = moments.mapNotNull { (id, owner, time) -> shown[owner]?.let { news(NewsKind.MOMENT, owner, id, it.title, time) } }
    val (mine, theirs) = data.plans(now).filter { (plan, _) -> plan.meeting.at > now }.partition { (plan, _) -> plan.by == null }
    val plans = theirs.map { (plan, message) ->
        val kind = if (plan.meeting.cancelled) NewsKind.CANCELLED else if (plan.meeting.changedAt != null) NewsKind.CHANGED else NewsKind.INVITATION
        news(kind, plan.chat, plan.id, plan.title, plan.meeting.changedAt ?: message.timestamp, plan)
    }
    val replies = mine.filter { (plan, _) -> !plan.meeting.cancelled }.flatMap { (plan, _) ->
        data.answers.mapNotNull { row ->
            val who = row.sender ?: row.chat
            val going = (row.content as? Content.Reaction)?.takeIf { !row.outgoing && row.chat == plan.chat && it.target == plan.id }?.answer?.going
            val valid = if (going == true) who in plan.going else going == false && who in plan.not
            if (!valid) null else News(if (going == true) NewsKind.GOING else NewsKind.DECLINED, plan.chat, row.id, plan.title, row.timestamp, row.timestamp > looked, plan.meeting, who)
        }
    }
    return requests + (calls + shared + plans + replies).filter { it.time!! > now - NEWS_MILLIS }.sortedByDescending { it.time }
}

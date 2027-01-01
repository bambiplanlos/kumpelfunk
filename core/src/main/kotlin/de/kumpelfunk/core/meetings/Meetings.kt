package de.kumpelfunk.core.meetings

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.Meeting
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.cleanLine

const val MAX_MEETING_TITLE = 60
const val MAX_MEETING_PLACE = 80

/** Jahr 2100. Weiter voraus plant niemand, und größere Zahlen brächten Kalender durcheinander. */
private const val LATEST = 4_102_444_800_000

/** Ein Treffen mit dem, was gerade gilt. [by] und [own] stehen für einen selbst auf null, [going] und [not] nennen nur die anderen. */
class MeetingView(
    val message: StoredMessage, val meeting: Meeting, val by: String?, val own: Boolean?, val going: Set<String>, val not: Set<String>,
    /** Wann man selbst vorgeschlagen oder zuletzt geantwortet hat. */
    val since: Long?,
)

/** null, wenn die Angaben unbrauchbar sind. Sie kommen auch von anderen Handys. */
fun cleanMeeting(meeting: Meeting): Meeting? {
    val title = cleanLine(meeting.title, MAX_MEETING_TITLE) ?: return null
    if (meeting.at !in 1..LATEST || meeting.asked !in 1..meeting.revision) return null
    return meeting.copy(title = title, place = cleanLine(meeting.place, MAX_MEETING_PLACE).orEmpty(), changedAt = null, notes = emptyList())
}

/**
 * Alle Treffen eines Chats. [reactions] in Schreibreihenfolge, je Person zählt die letzte Antwort, die noch gilt.
 * [members] sind die Mitglieder der Gruppe, null im Einzelchat. Wer sie verlassen hat, zählt nicht, und sein Vorschlag gilt als abgesagt.
 */
fun meetingViews(messages: List<StoredMessage>, reactions: List<StoredMessage>, members: Set<String>?): List<MeetingView> {
    val answers = reactions.groupBy { (it.content as? Content.Reaction)?.takeIf { reaction -> reaction.answer != null }?.target }
    return messages.mapNotNull { message ->
        val meeting = (message.content as? Content.Text)?.meeting ?: return@mapNotNull null
        val by = if (message.outgoing) null else message.sender ?: message.chat
        val said = mutableMapOf<String?, Boolean?>()
        var since = message.timestamp.takeIf { message.outgoing }
        for (row in answers[message.id].orEmpty()) {
            val answer = (row.content as Content.Reaction).answer!!
            if (answer.revision !in meeting.asked..meeting.revision || row.state == MessageState.NOT_DELIVERED) continue
            said[if (row.outgoing) null else row.sender ?: row.chat] = answer.going
            if (row.outgoing) since = row.timestamp
        }
        said[by] = true
        val others = said.filterKeys { it != null && (members == null || it in members) }.mapKeys { it.key!! }
        val gone = by != null && members != null && by !in members
        MeetingView(
            message, if (gone) meeting.copy(cancelled = true) else meeting, by, said[null],
            others.filterValues { it == true }.keys, others.filterValues { it == false }.keys, since,
        )
    }
}

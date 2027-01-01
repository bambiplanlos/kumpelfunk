package de.kumpelfunk.core.polls

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.Poll
import de.kumpelfunk.core.content.Vote
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.cleanLine

const val MAX_POLL_QUESTION = 120
const val MAX_POLL_OPTION = 60
const val MIN_POLL_OPTIONS = 2
const val MAX_POLL_OPTIONS = 10

/** Eine Umfrage mit dem, was gerade gilt. [by] steht für einen selbst auf null. [votes] nennt je Antwort nur die anderen. */
class PollView(val message: StoredMessage, val poll: Poll, val by: String?, val own: Set<Int>, val votes: List<List<String>>, val voters: Int) {
    fun count(option: Int) = votes[option].size + if (option in own) 1 else 0
}

/** null, wenn die Angaben unbrauchbar sind. Sie kommen auch von anderen Handys. */
fun cleanPoll(poll: Poll): Poll? {
    val question = cleanLine(poll.question, MAX_POLL_QUESTION) ?: return null
    if (poll.options.size !in MIN_POLL_OPTIONS..MAX_POLL_OPTIONS) return null
    val options = poll.options.map { cleanLine(it, MAX_POLL_OPTION) ?: return null }
    if (options.distinctBy { it.lowercase() }.size != options.size) return null
    return poll.copy(question = question, options = options)
}

/** null, wenn die Stimme nicht zu [poll] passt. Leer heißt zurückgenommen und passt immer. */
fun cleanVote(vote: Vote, poll: Poll): Vote? {
    val choices = vote.choices
    if (choices.any { it !in poll.options.indices } || choices.distinct().size != choices.size || !poll.many && choices.size > 1) return null
    return Vote(choices.sorted())
}

/**
 * Alle Umfragen eines Chats. [reactions] in Schreibreihenfolge, je Person zählt die letzte gültige Stimme. [members] sind
 * die Mitglieder der Gruppe, null im Einzelchat. Wer sie verlassen hat oder in [blocked] steht, zählt nicht.
 */
fun pollViews(messages: List<StoredMessage>, reactions: List<StoredMessage>, members: Set<String>?, blocked: Set<String>): List<PollView> {
    val rows = reactions.groupBy { (it.content as? Content.Reaction)?.takeIf { reaction -> reaction.vote != null }?.target }
    return messages.mapNotNull { message ->
        val poll = (message.content as? Content.Text)?.poll ?: return@mapNotNull null
        val said = linkedMapOf<String?, List<Int>>()
        for (row in rows[message.id].orEmpty()) {
            if (row.state == MessageState.NOT_DELIVERED) continue
            val vote = cleanVote((row.content as Content.Reaction).vote!!, poll) ?: continue
            said[if (row.outgoing) null else row.sender ?: row.chat] = vote.choices
        }
        val own = said.remove(null).orEmpty().toSet()
        val others = said.filter { (name, choices) -> choices.isNotEmpty() && name !in blocked && (members == null || name in members) }
        PollView(
            message, poll, if (message.outgoing) null else message.sender ?: message.chat, own,
            poll.options.indices.map { option -> others.filterValues { option in it }.keys.map { it!! } },
            others.size + if (own.isEmpty()) 0 else 1,
        )
    }
}

package de.kumpelfunk.core.polls

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.Poll
import de.kumpelfunk.core.content.Vote
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.Reactions
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.currentReactions
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class PollsTest {
    private var count = 0
    private val members = setOf("ich", "bob", "eva", "tim")

    private fun poll(from: String? = "bob", many: Boolean = false, chat: String = "#g") = StoredMessage(
        "p1", chat, from == null, Content.Text("x", poll = Poll("Was?", listOf("A", "B", "C"), many)), MessageState.RECEIVED, 1, true,
        sender = from.takeIf { chat.startsWith("#") },
    )

    private fun vote(from: String?, vararg choices: Int, state: MessageState = MessageState.RECEIVED, chat: String = "#g") = StoredMessage(
        "v${count++}", chat, from == null, Content.Reaction("p1", null, vote = Vote(choices.toList())), state, 2, true, sender = from.takeIf { chat.startsWith("#") },
    )

    private fun view(poll: StoredMessage, vararg votes: StoredMessage, blocked: Set<String> = emptySet()) =
        pollViews(listOf(poll), votes.toList(), members.takeIf { poll.chat.startsWith("#") }, blocked).single()

    @Test
    fun dieLetzteStimmeZaehlt() {
        val view = view(poll(), vote("eva", 0), vote("eva", 1), vote("tim", 1), vote("bob", 2), vote(null, 0), vote(null, 2))
        assertEquals(setOf(2), view.own)
        assertEquals(listOf(emptyList(), listOf("eva", "tim"), listOf("bob")), view.votes)
        assertEquals(4, view.voters)
        assertEquals(listOf(0, 2, 2), List(3, view::count))
        assertEquals("bob", view.by)
    }

    @Test
    fun zurueckgenommenesZaehltNicht() {
        val view = view(poll(), vote("eva", 0), vote("eva"), vote(null, 1), vote(null))
        assertEquals(0, view.voters)
        assertEquals(emptySet(), view.own)
    }

    @Test
    fun werWegOderBlockiertIstZaehltNicht() {
        assertEquals(1, view(poll(), vote("weg", 0), vote("eva", 0), vote("tim", 0), blocked = setOf("tim")).voters)
    }

    @Test
    fun nichtZugestelltesUndUnsinnZaehltNicht() {
        val view = view(poll(), vote(null, 1), vote(null, 0, state = MessageState.NOT_DELIVERED), vote("eva", 3), vote("tim", 0, 1))
        assertEquals(setOf(1), view.own)
        assertEquals(1, view.voters)
    }

    @Test
    fun imEinzelchatStimmenBeide() {
        val view = view(poll(null, chat = "bob"), vote(null, 0, chat = "bob"), vote("bob", 0, chat = "bob"))
        assertNull(view.by)
        assertEquals(listOf("bob"), view.votes[0])
        assertEquals(2, view.count(0))
    }

    @Test
    fun umfragenWerdenGeprueft() {
        assertEquals(Poll("Was?", listOf("A", "B")), cleanPoll(Poll(" Was?\u202E ", listOf(" A", "B\n"))))
        for (options in listOf(emptyList(), listOf("A"), listOf("A", " "), listOf("A", "a "), List(11) { "$it" })) assertNull(cleanPoll(Poll("Was?", options)), "$options")
        assertEquals(10, cleanPoll(Poll("Was?", List(10) { "$it" }))!!.options.size)
        assertNull(cleanPoll(Poll(" ", listOf("A", "B"))))
        val long = cleanPoll(Poll("x".repeat(500), listOf("a".repeat(99), "B")))!!
        assertEquals(listOf(120, 60), listOf(long.question.length, long.options[0].length))
        // Zwei überlange Antworten, die erst gekürzt gleich sind.
        assertNull(cleanPoll(Poll("Was?", listOf("a".repeat(99), "a".repeat(98)))))
    }

    @Test
    fun stimmenWerdenGeprueft() {
        val one = Poll("Was?", listOf("A", "B"))
        val many = one.copy(many = true)
        assertEquals(Vote(listOf(1)), cleanVote(Vote(listOf(1)), one))
        assertEquals(Vote(), cleanVote(Vote(), one))
        assertEquals(Vote(listOf(0, 1)), cleanVote(Vote(listOf(1, 0)), many))
        for (choices in listOf(listOf(0, 1), listOf(2), listOf(-1))) assertNull(cleanVote(Vote(choices), one), "$choices")
        assertNull(cleanVote(Vote(listOf(1, 1)), many))
    }

    @Test
    fun stimmeUndEndeVeraendernKeinSmiley() {
        fun row(reaction: Content.Reaction) = StoredMessage("r${count++}", "bob", false, reaction, MessageState.RECEIVED, 1, true)
        val rows = listOf(row(Content.Reaction("p1", "👍")), row(Content.Reaction("p1", null, vote = Vote(listOf(0)))), row(Content.Reaction("p1", null, pollEnd = true)))
        assertEquals(mapOf("p1" to Reactions(others = mapOf("bob" to "👍"))), currentReactions(rows))
    }

    /** Ein Eingabefeld schneidet genau an der Grenze ab und trifft dabei auch mitten in ein Emoji. */
    @Test
    fun halbeEmojisBleibenNichtStehen() {
        val half = "a".repeat(MAX_POLL_OPTION - 1) + "😀".take(1)
        assertEquals("a".repeat(MAX_POLL_OPTION - 1), cleanPoll(Poll("Was?", listOf(half, "B")))!!.options[0])
    }
}

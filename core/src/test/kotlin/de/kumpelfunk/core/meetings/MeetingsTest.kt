package de.kumpelfunk.core.meetings

import de.kumpelfunk.core.content.Answer
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.Meeting
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.Reactions
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.currentReactions
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class MeetingsTest {
    private val now = 1_800_000_000_000
    private var count = 0

    private fun proposal(revision: Int = 1, asked: Int = revision, from: String? = "bob", chat: String = "#g", cancelled: Boolean = false) = StoredMessage(
        "m1", chat, from == null, Content.Text("x", meeting = Meeting("Grillen", now, revision = revision, asked = asked, cancelled = cancelled)),
        MessageState.RECEIVED, 1, true, sender = from.takeIf { chat.startsWith("#") },
    )

    private fun answer(from: String?, going: Boolean?, revision: Int = 1, chat: String = "#g", state: MessageState = MessageState.RECEIVED) = StoredMessage(
        "a${count++}", chat, from == null, Content.Reaction("m1", null, answer = Answer(going, revision)), state, 2, true,
        sender = from.takeIf { chat.startsWith("#") },
    )

    private val members = setOf("ich", "bob", "eva", "tim")
    private fun view(proposal: StoredMessage, vararg answers: StoredMessage) = meetingViews(listOf(proposal), answers.toList(), members).single()

    @Test
    fun dieLetzteAntwortZaehltUndWerVorschlaegtIstDabei() {
        val view = view(proposal(), answer("eva", true), answer("eva", false), answer("tim", true), answer(null, true), answer(null, null))
        assertEquals("bob", view.by)
        assertEquals(setOf("bob", "tim"), view.going)
        assertEquals(setOf("eva"), view.not)
        assertNull(view.own)
        assertEquals(true, view(proposal(from = null)).own)
    }

    @Test
    fun nurAntwortenZumJetzigenStandZaehlen() {
        val view = view(proposal(revision = 2), answer("eva", true, revision = 1), answer("tim", true, revision = 2), answer("tim", false, revision = 1))
        assertEquals(setOf("bob", "tim"), view.going)
        assertEquals(emptySet(), view.not)
    }

    @Test
    fun neuerTitelLaesstAntwortenGelten() {
        assertEquals(setOf("bob", "eva"), view(proposal(revision = 3, asked = 2), answer("eva", true, revision = 2), answer("tim", true, revision = 1)).going)
        // Zu einem Stand, der hier noch nicht angekommen ist.
        assertEquals(setOf("bob"), view(proposal(), answer("eva", true, revision = 2)).going)
    }

    @Test
    fun werDieGruppeVerlassenHatZaehltNicht() {
        assertEquals(setOf("bob"), view(proposal(), answer("weg", true)).going)
        val gone = view(proposal(from = "weg"), answer("eva", true))
        assertEquals(true, gone.meeting.cancelled)
    }

    @Test
    fun einzelchatNimmtDenChatAlsAbsender() {
        val view = meetingViews(listOf(proposal(from = null, chat = "eva")), listOf(answer("eva", false, chat = "eva")), null).single()
        assertNull(view.by)
        assertEquals(setOf("eva"), view.not)
        assertEquals("bob", meetingViews(listOf(proposal(chat = "bob")), emptyList(), null).single().by)
    }

    @Test
    fun nichtZugestellteAntwortZaehltNicht() =
        assertNull(view(proposal(), answer(null, true, state = MessageState.NOT_DELIVERED)).own)

    @Test
    fun antwortLaesstDasSmileyStehen() {
        val smiley = StoredMessage("s", "#g", false, Content.Reaction("m1", "👍"), MessageState.RECEIVED, 1, true, sender = "eva")
        assertEquals(mapOf("m1" to Reactions(others = mapOf("eva" to "👍"))), currentReactions(listOf(smiley, answer("eva", true))))
    }

    @Test
    fun angabenWerdenBereinigt() {
        assertEquals(Meeting("Grillen", now, "See"), cleanMeeting(Meeting(" Gril\u202Elen\n", now, " See\u200F ")))
        assertEquals(60, cleanMeeting(Meeting("a".repeat(100), now))!!.title.length)
        assertEquals(80, cleanMeeting(Meeting("a", now, "b".repeat(100)))!!.place.length)
        assertNull(cleanMeeting(Meeting(" \u200B ", now)))
        for (at in listOf(-1L, 0L, Long.MAX_VALUE)) assertNull(cleanMeeting(Meeting("a", at)), "$at")
        assertNull(cleanMeeting(Meeting("a", now, revision = 0)))
        for (asked in listOf(0, 3)) assertNull(cleanMeeting(Meeting("a", now, revision = 2, asked = asked)))
    }

    @Test
    fun seitWannManDabeiIstUndWannGeaendertWurde() {
        assertEquals(2, view(proposal(), answer(null, true)).since)
        assertEquals(1, view(proposal(from = null)).since)
        assertNull(view(proposal(), answer("eva", true)).since)
        assertNull(cleanMeeting(Meeting("a", now, changedAt = 5))!!.changedAt)
    }
}

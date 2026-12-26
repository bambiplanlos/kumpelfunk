package de.kumpelfunk.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.Accent
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.data.ChatPreview
import de.kumpelfunk.core.status.SeenStatus
import de.kumpelfunk.core.status.StatusKind
import de.kumpelfunk.core.store.Contact
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StatusViewsTest {
    private val online = SeenStatus(StatusKind.ONLINE, 0)
    private val statuses = mapOf("bob" to online)

    @Test
    fun nurAngenommeneSichtbareKontakteZeigenIhrenStatus() {
        val bob = Contact("bob")
        assertEquals(online, statusFor(bob, statuses))
        for (other in listOf(
            null, Contact("uwe"), bob.copy(hidden = true), bob.copy(request = true), bob.copy(blocked = true), bob.copy(listed = false),
            bob.copy(pendingIdentityKey = byteArrayOf(1)),
        )) assertNull(statusFor(other, statuses), "$other")
    }

    /** Dieselbe zweite Prüfung wie im Chat. Ohne Angabe zeigt die Liste nichts. */
    @Test
    fun chatlisteZeigtStatusNurMitErlaubnis() {
        assertEquals(online, statusFor(ChatPreview("bob", false, null, 0, showsStatus = true), statuses))
        assertNull(statusFor(ChatPreview("bob", false, null, 0), statuses))
        assertNull(statusFor(ChatPreview("uwe", false, null, 0, showsStatus = true), statuses))
    }

    /** Auch wer Farben nicht unterscheidet, muss die Zustände erkennen. */
    @Test
    fun jederZustandHatSeineEigeneForm() {
        assertNull(statusMark(StatusKind.LAST_SEEN))
        val marks = (StatusKind.entries - StatusKind.LAST_SEEN).map { statusMark(it) }
        assertEquals(3, marks.filterNotNull().toSet().size)
    }

    @Test
    fun jederZustandHatSeinenText() {
        assertEquals(R.string.status_online, statusLabel(online))
        assertEquals(R.string.status_last_seen_recently, statusLabel(SeenStatus(StatusKind.LAST_SEEN, 0)))
        assertEquals(R.string.status_last_seen, statusLabel(SeenStatus(StatusKind.LAST_SEEN, 1)))
        assertEquals(R.string.status_seen_away, statusLabel(SeenStatus(StatusKind.AWAY, 0)))
        assertEquals(R.string.status_seen_quiet, statusLabel(SeenStatus(StatusKind.QUIET, 0)))
    }

    /** Jeder Punkt hat einen Rand in der Farbe des Grundes und hebt sich davon in jedem Stil ab, hell und dunkel. */
    @Test
    fun punktHebtSichUeberallAb() {
        fun contrast(a: Color, b: Color) = listOf(a.luminance(), b.luminance()).sorted().let { (it[1] + .05f) / (it[0] + .05f) }
        for (style in AppStyle.entries) for (dark in listOf(false, true)) for (mark in StatusMark.entries) {
            val value = contrast(markColor(mark, dark), colorScheme(Accent.COPPER, dark, style).surface)
            assertTrue(value >= 4.5f, "$style dunkel=$dark $mark $value")
        }
    }
}

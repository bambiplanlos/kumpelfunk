package de.kumpelfunk.app.ui

import android.app.Notification
import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.telecom.CallEndpointCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.kumpelfunk.app.call.CallNotifications
import de.kumpelfunk.app.call.CallRoute.Output
import de.kumpelfunk.app.service.NotificationDetail
import de.kumpelfunk.core.call.CallState
import de.kumpelfunk.core.call.EndReason
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MessageState
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CallScreenTest {
    @get:Rule val compose = createComposeRule()
    private val screen = TestScreen(compose)
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @After fun after() = screen.close()

    private val earpiece = Output(CallEndpointCompat.TYPE_EARPIECE, "")
    private val speaker = Output(CallEndpointCompat.TYPE_SPEAKER, "")
    private val headset = Output(CallEndpointCompat.TYPE_BLUETOOTH, "Kopfhörer Rot")
    private val done = mutableListOf<String>()
    private var state by mutableStateOf<CallState>(CallState.Calling("bob", "a", 0))
    private var name by mutableStateOf<String?>("Bob")
    private var muted by mutableStateOf(false)
    private var off by mutableStateOf(false)
    private var outputs by mutableStateOf(listOf(earpiece, speaker))

    private fun show() = screen.show {
        (state as? CallState.Call)?.let { call ->
            CallContent(
                state, call, name, null, muted, off, false, outputs, earpiece, onAccept = { done += "annehmen" }, onHangUp = { done += "auflegen" },
                onMute = { done += "stumm $it" }, onOutput = { done += "ton ${it.type}" },
            )
        }
    }

    private fun status(text: String) = compose.onNodeWithTag("callStatus").assertTextEquals(text)
    private fun press(label: String) = compose.onNodeWithContentDescription(label).performClick()
    private fun ended(reason: EndReason, seconds: Int? = null, rang: Boolean = true) = CallState.Ended("bob", "a", true, reason, seconds, rang)

    @Test
    fun jederZustandSagtWasGeradeIst() {
        show()
        status("Verbinde …")
        for ((next, text) in listOf(
            CallState.Calling("bob", "a", 0, offered = true, ringing = true) to "Klingelt …",
            CallState.Connecting("bob", "a", true, 0) to "Verbinde …",
            CallState.Active("bob", "a", true, SystemClock.elapsedRealtime(), lostAt = 1) to "Verbindung ist weg, einen Moment …",
            ended(EndReason.HANGUP, 5) to "Anruf beendet",
            ended(EndReason.FAILED, 5) to "Verbindung verloren",
            ended(EndReason.FAILED) to "Der Anruf kam nicht zustande.",
            ended(EndReason.BUSY) to "Besetzt",
            ended(EndReason.DECLINED) to "Abgelehnt",
            ended(EndReason.MISSED) to "Nicht erreicht",
            ended(EndReason.MISSED, rang = false) to "Nicht erreicht. Für Anrufe braucht ihr beide mindestens Version 1.13.",
        )) {
            state = next
            compose.waitForIdle()
            status(text)
        }
        off = true
        state = ended(EndReason.FAILED)
        compose.waitForIdle()
        status("Anrufe gehen gerade nicht. Nachrichten schon.")
        assertEquals(0, compose.onAllNodesWithContentDescription("Auflegen").fetchSemanticsNodes().size)
    }

    @Test
    fun annehmenUndAblehnen() {
        state = CallState.Incoming("bob", "a", 0, "ton")
        show()
        compose.onNodeWithTag("callName").assertTextEquals("Bob")
        for (label in listOf("Annehmen", "Ablehnen")) {
            compose.onNodeWithContentDescription(label).assertOnScreen()
            press(label)
        }
        assertEquals(listOf("annehmen", "auflegen"), done)
        assertEquals(0, compose.onAllNodesWithContentDescription("Stumm").fetchSemanticsNodes().size)
        name = null
        compose.waitForIdle()
        compose.onNodeWithTag("callName").assertTextEquals("Eingehender Anruf")
        assertEquals(0, compose.count("Bob"))
        state = CallState.Active("bob", "a", false, SystemClock.elapsedRealtime())
        compose.waitForIdle()
        compose.onNodeWithTag("callName").assertTextEquals("Kumpelfunk-Anruf")
    }

    @Test
    fun stummUndLautsprecher() {
        show()
        press("Stumm")
        muted = true
        compose.waitForIdle()
        press("Ton an")
        press("Lautsprecher")
        assertEquals(listOf("stumm true", "stumm false", "ton ${CallEndpointCompat.TYPE_SPEAKER}"), done)
        outputs = listOf(earpiece, speaker, headset)
        compose.waitForIdle()
        press("Lautsprecher")
        compose.await("Kopfhörer Rot")
        outputs = emptyList()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Lautsprecher").assertIsNotEnabled()
    }

    @Test
    fun werAnruftStehtNurDortWoErDarf() {
        val container = testContainer(FakeServerApi())
        container.store.saveContact(Contact("bob", name = "Bob"))
        val incoming = CallState.Incoming("bob", "a", 0, "ton")
        val active = CallState.Active("bob", "a", false, 0)
        assertEquals("Bob", container.callName(incoming, deviceLocked = false))
        assertEquals("Bob", container.callName(incoming, forNotification = true, deviceLocked = false))
        assertNull(container.callName(incoming, deviceLocked = true))
        // Die Mitteilung zum Gespräch steht auch noch da, wenn das Handy später gesperrt wird.
        assertNull(container.callName(active, forNotification = true, deviceLocked = false))
        container.settings.setCallNameLocked(true)
        assertEquals("Bob", container.callName(active, forNotification = true, deviceLocked = true))
        assertEquals("Bob", container.callName(incoming, forNotification = true, deviceLocked = true))
        container.settings.setNotificationDetail(NotificationDetail.NONE)
        assertNull(container.callName(incoming, forNotification = true, deviceLocked = false))
        container.settings.setNotificationDetail(NotificationDetail.NAME)
        container.hide("bob", "1234")
        assertNull(container.callName(incoming, deviceLocked = false))
        assertNull(container.callName(incoming, forNotification = true, deviceLocked = false))
        assertNull(container.callName(active, deviceLocked = true))
        assertEquals("Bob", container.callName(active, deviceLocked = false))
    }

    @Test
    fun mitteilungVerraetGesperrtNichts() {
        val incoming = CallNotifications(context).incoming("Bob", "a")
        assertTrue(incoming.flags and Notification.FLAG_INSISTENT != 0)
        assertTrue(incoming.timeoutAfter in 60_000..70_000)
        val ongoing = CallNotifications(context).ongoing("Bob", CallState.Active("bob", "a", false, 0))
        for ((notification, expected) in listOf(incoming to "Eingehender Anruf", ongoing to "Kumpelfunk-Anruf")) {
            assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
            val public = notification.publicVersion.extras
            val text = "${public.getCharSequence(Notification.EXTRA_TITLE)} ${public.getCharSequence(Notification.EXTRA_TEXT)}"
            assertTrue(expected in text)
            assertFalse("Bob" in text)
        }
    }

    @Test
    fun hoererUndEintraegeImChat() {
        val container = testContainer(FakeServerApi().apply { addUser("bob") })
        container.store.saveContact(Contact("bob", name = "Bob"))
        container.store.saveMessage(message("1", null, MessageState.RECEIVED).copy(content = Content.CallNotice(EndReason.MISSED)))
        container.store.saveMessage(message("2", null, MessageState.DELIVERED, time = 2_000).copy(content = Content.CallNotice(EndReason.HANGUP, 185)))
        screen.show { KumpelfunkTheme { ChatScreen(container, "bob", {}, {}, {}) } }
        compose.await("Verpasster Anruf")
        compose.await("Anruf, 3:05")
        compose.onNodeWithContentDescription("Anrufen").assertExists()
        container.store.saveContact(container.store.contact("bob")!!.copy(pendingIdentityKey = byteArrayOf(1)))
        compose.waitUntil(WAIT) { compose.onAllNodesWithContentDescription("Anrufen").fetchSemanticsNodes().isEmpty() }
    }
}

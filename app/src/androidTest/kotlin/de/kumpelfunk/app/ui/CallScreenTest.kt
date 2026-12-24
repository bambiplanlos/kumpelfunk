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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import de.kumpelfunk.app.call.CallPictures
import de.kumpelfunk.app.call.CallRoute
import de.kumpelfunk.core.call.VideoView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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

    private var view by mutableStateOf(VideoView())
    private var unlocked by mutableStateOf(true)
    private val pictures by lazy { CallPictures() }

    private fun show() = screen.show {
        (state as? CallState.Call)?.let { call ->
            CallContent(
                state, call, name, null, muted, off, false, outputs, earpiece,
                CallVideoControls(
                    view, pictures, unlocked, onCamera = { done += "kamera $it" }, onSwitch = { done += "wechseln" },
                    onHold = { done += "anhalten $it" }, onUnlock = { done += "entsperren" },
                ),
                onAccept = { done += "annehmen" }, onHangUp = { done += "auflegen" },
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
        compose.onNodeWithContentDescription("Videoanruf").assertExists()
        container.store.saveContact(container.store.contact("bob")!!.copy(pendingIdentityKey = byteArrayOf(1)))
        compose.waitUntil(WAIT) { compose.onAllNodesWithContentDescription("Anrufen").fetchSemanticsNodes().isEmpty() }
    }

    private fun talking(video: VideoView) {
        state = CallState.Active("bob", "a", true, SystemClock.elapsedRealtime())
        view = video.copy(support = VideoView.Support.YES)
        compose.waitForIdle()
    }

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size
    private fun there(label: String) = compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().size == 1
    private fun hint(text: String?) =
        if (text == null) assertEquals(0, shown("videoHint")) else { compose.onNodeWithTag("videoHint").assertTextEquals(text); Unit }

    @Test
    fun videoZeigtBeideBilder() {
        show()
        talking(VideoView(camera = true, peerCamera = true))
        assertEquals(listOf(1, 1), listOf(shown("ownPicture"), shown("peerPicture")))
        hint(null)
        for (label in listOf("Kamera ausschalten", "Kamera wechseln", "Bild anhalten", "Stumm", "Lautsprecher", "Auflegen")) {
            compose.onNodeWithContentDescription(label).assertOnScreen()
        }
        for (label in listOf("Kamera ausschalten", "Kamera wechseln", "Bild anhalten")) press(label)
        assertEquals(listOf("kamera false", "wechseln", "anhalten true"), done)
        talking(VideoView(camera = true, peerCamera = true, held = true))
        hint("Dein Bild ist angehalten")
        assertEquals(1, shown("ownPicture"))
    }

    @Test
    fun kameraAusZeigtDenNamenStattEinesBildes() {
        show()
        talking(VideoView())
        assertEquals(listOf(0, 0), listOf(shown("ownPicture"), shown("peerPicture")))
        assertFalse(there("Kamera wechseln") || there("Bild anhalten"))
        press("Kamera einschalten")
        assertEquals(listOf("kamera true"), done)
        talking(VideoView(camera = true))
        assertEquals(listOf(1, 0), listOf(shown("ownPicture"), shown("peerPicture")))
        hint("Kamera ist aus")
        compose.onNodeWithTag("callName").assertTextEquals("Bob")
    }

    @Test
    fun gesperrtKeinBildUndKeineKamera() {
        unlocked = false
        show()
        talking(VideoView(peerCamera = true))
        assertEquals(listOf(0, 0), listOf(shown("ownPicture"), shown("peerPicture")))
        assertFalse(there("Kamera einschalten"))
        press("Für Video entsperren")
        assertEquals(listOf("entsperren"), done)
        for (label in listOf("Stumm", "Auflegen")) assertTrue(there(label))
    }

    @Test
    fun bildAnhaltenUndWeiter() {
        show()
        talking(VideoView(peerCamera = true, mobile = true))
        hint("Du bist im Mobilfunk. Das Bild verbraucht Datenvolumen.")
        talking(VideoView(peerCamera = true, mobile = true, holding = true))
        assertEquals(0, shown("peerPicture"))
        hint(null)
        press("Bild weiter")
        assertEquals(listOf("anhalten false"), done)
    }

    @Test
    fun gegenueberMit113ZeigtHinweis() {
        show()
        state = CallState.Active("bob", "a", true, SystemClock.elapsedRealtime(), video = true)
        view = VideoView(support = VideoView.Support.NO)
        compose.waitForIdle()
        hint("Für Video braucht ihr beide Version 1.14.")
        assertFalse(there("Kamera einschalten"))
    }

    @Test
    fun kameraDefektSagtDassDerTonLaeuft() {
        show()
        talking(VideoView(cameraFailed = true))
        hint("Die Kamera ist gerade nicht verfügbar. Der Ton läuft weiter.")
        assertTrue(there("Kamera einschalten"))
    }

    @Test
    fun klingelnSagtVideoanruf() {
        state = CallState.Incoming("bob", "a", 0, "ton", video = true)
        show()
        status("Eingehender Videoanruf")
        assertFalse(there("Kamera einschalten"))
        name = null
        compose.waitForIdle()
        compose.onNodeWithTag("callName").assertTextEquals("Eingehender Videoanruf")
        val public = CallNotifications(context).incoming("Bob", "a", video = true).publicVersion.extras
        val text = "${public.getCharSequence(Notification.EXTRA_TITLE)} ${public.getCharSequence(Notification.EXTRA_TEXT)}"
        assertTrue("Eingehender Videoanruf" in text && "Bob" !in text)
    }

    @Test
    fun eintragVideoanruf() {
        fun text(outgoing: Boolean, reason: EndReason, seconds: Int? = null) = callNotice(context, outgoing, Content.CallNotice(reason, seconds, video = true))
        assertEquals("Videoanruf, 3:20", text(true, EndReason.HANGUP, 200))
        assertEquals("Verpasster Videoanruf", text(false, EndReason.MISSED))
        assertEquals("Videoanruf, nicht erreicht", text(true, EndReason.MISSED))
        assertEquals("Anruf, 3:20", callNotice(context, true, Content.CallNotice(EndReason.HANGUP, 200)))
    }

    @Test
    fun mobilFragtUndMerktSichNichtMehrFragen() {
        var answer: Boolean? = null
        screen.show { KumpelfunkTheme { MobileVideoDialog({ answer = it }, {}) } }
        compose.await("Video verbraucht unterwegs etwa 6 MB in der Minute.")
        compose.onNodeWithText("Nicht mehr fragen").performClick()
        compose.onNodeWithText("Kamera einschalten").performClick()
        compose.waitForIdle()
        assertEquals(true, answer)
        val settings = testContainer(FakeServerApi()).settings
        assertTrue(settings.askMobileVideo.value)
        settings.setAskMobileVideo(false)
        assertFalse(settings.askMobileVideo.value)
    }

    @Test
    fun kopfhoererBleibtBeiVideo() {
        assertEquals(speaker, CallRoute.speakerFor(listOf(earpiece, speaker), headphones = false))
        assertNull(CallRoute.speakerFor(listOf(earpiece, speaker), headphones = true))
        assertNull(CallRoute.speakerFor(listOf(earpiece, speaker, headset), headphones = false))
        assertNull(CallRoute.speakerFor(listOf(earpiece), headphones = false))
    }

    @Test
    fun grosseSchriftLaesstAlleKnoepfeErreichbar() {
        screen.show {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                CallContent(
                    CallState.Active("bob", "a", true, 0), CallState.Active("bob", "a", true, 0), "Bob mit einem recht langen Namen", null, false, false, false,
                    outputs, earpiece, CallVideoControls(VideoView(camera = true, peerCamera = true, held = true, support = VideoView.Support.YES), pictures),
                    {}, { done += "auflegen" }, {}, {},
                )
            }
        }
        for (label in listOf("Kamera ausschalten", "Kamera wechseln", "Bild anhalten", "Stumm", "Auflegen")) {
            compose.onNodeWithContentDescription(label).performScrollTo().assertIsDisplayed()
        }
        press("Auflegen")
        assertEquals(listOf("auflegen"), done)
    }

    @Test
    fun querformatZeigtAlleKnoepfeOhneRollen() {
        var peer by mutableStateOf(true)
        screen.show {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density / 2, 1f)) {
                Box(Modifier.size(640.dp, 300.dp).consumeWindowInsets(WindowInsets.safeDrawing)) {
                    CallContent(
                        CallState.Active("bob", "a", true, 0), CallState.Active("bob", "a", true, 0), "Bob", null, false, false, false, outputs, earpiece,
                        CallVideoControls(VideoView(camera = true, peerCamera = peer, held = true, support = VideoView.Support.YES), pictures), {}, {}, {}, {},
                    )
                }
            }
        }
        for (shown in listOf(true, false)) {
            peer = shown
            compose.waitForIdle()
            for (label in listOf("Kamera ausschalten", "Kamera wechseln", "Stumm", "Auflegen")) {
                val node = compose.onNodeWithContentDescription(label).fetchSemanticsNode()
                assertTrue(node.boundsInRoot.height > node.size.height - 1, "$label abgeschnitten, Gegenüber mit Bild: $shown")
            }
        }
    }
}

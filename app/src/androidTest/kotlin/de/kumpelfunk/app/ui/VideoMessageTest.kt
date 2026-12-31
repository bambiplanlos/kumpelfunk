package de.kumpelfunk.app.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.onNodeWithTag
import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import de.kumpelfunk.app.video.VideoPreparer
import de.kumpelfunk.app.video.VideoSender
import de.kumpelfunk.app.video.writeTestVideo
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.BlobCipher
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import java.io.File
import java.security.MessageDigest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class VideoMessageTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(StandardTestDispatcher())
    private val screen = TestScreen(compose)
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = File(context.cacheDir, "test-video-ui.mp4")
    private val recording = File(VideoPreparer.folder(context), "aufnahme.mp4")
    private val api = FakeServerApi()
    private val container = testContainer(api)
    private var unplug: (() -> Unit)? = null

    @After
    fun after() { screen.close(); file.delete(); recording.delete() }

    private fun receive(
        plain: ByteArray?, expiresAfter: Int? = null, setContent: (@Composable () -> Unit) -> Unit = screen::show,
    ) {
        val (key, data) = BlobCipher.encrypt(plain ?: ByteArray(1))
        val id = "b".repeat(43)
        if (plain != null) api.blobs[id] = data
        val sha = MessageDigest.getInstance("SHA-256").digest(data)
        container.store.saveContact(Contact("bob"))
        val video = Content.Video(id, key, sha, 1, 320, 240, 3_000, "kaputte Vorschau".toByteArray(), expiresAfter)
        container.store.saveMessage(StoredMessage("1", "bob", false, video, MessageState.RECEIVED, 1, false))
        setContent {
            CompositionLocalProvider(LocalHeadphonesGone provides { _, action -> unplug = action; AutoCloseable { unplug = null } }) {
                KumpelfunkTheme { KumpelfunkRoot(container) }
            }
        }
        compose.await("Video")
        compose.onNodeWithText("bob").performClick()
        awaitDescribed("Video")
        compose.onNodeWithContentDescription("Video").performClick()
    }

    private fun described(text: String) = compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty()
    private fun awaitDescribed(text: String) = compose.waitUntil(15_000) { described(text) }

    @Test
    fun empfangenesVideoSpieltAb() {
        writeTestVideo(file)
        receive(file.readBytes())
        awaitDescribed("Anhalten")
        compose.await("Speichern")
        compose.onNodeWithContentDescription("Anhalten").assertOnScreen()
        compose.onNodeWithContentDescription("Schließen").assertOnScreen()
        // Am Ende hält es an und lässt sich neu starten.
        compose.waitUntil(15_000) { !described("Anhalten") }
        compose.onNodeWithContentDescription("Schließen").performClick()
        compose.waitUntil(WAIT) { !described("Schließen") }
    }

    @Test
    fun selbstloeschendesVideoLaesstSichNichtSpeichern() {
        writeTestVideo(file)
        receive(file.readBytes(), expiresAfter = 3_600)
        awaitDescribed("Anhalten")
        assertEquals(0, compose.count("Speichern"))
    }

    @Test
    fun kopfhoererAbHaeltVideoAn() {
        writeTestVideo(file)
        receive(file.readBytes())
        awaitDescribed("Anhalten")
        compose.runOnUiThread { unplug?.invoke() }
        // Zu Ende wäre es erst nach drei Sekunden.
        compose.waitUntil(1_500) { !described("Anhalten") }
        awaitDescribed("Abspielen")
        compose.onNodeWithContentDescription("Schließen").performClick()
        compose.waitUntil(WAIT) { unplug == null }
    }

    /** Nach dem Drehen geht es an derselben Stelle weiter, angehalten bleibt angehalten. */
    @Test
    fun drehenBehaeltDieVideostelle() {
        writeTestVideo(file)
        var app: @Composable () -> Unit = {}
        fun fill() = compose.runOnUiThread { compose.activity.setContent { if (screen.visible) app() } }
        // Wirklich neu aufbauen: Nur dann meldet Android ein Drehen, sonst hält das Video wie bei einem App-Wechsel an.
        fun turn() { compose.activityRule.scenario.recreate(); fill() }
        receive(file.readBytes()) { content -> app = content; fill() }
        awaitDescribed("Anhalten")
        fun position() = compose.onNodeWithTag("videoPosition").fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        compose.waitUntil(15_000) { position() != "0:00" }
        compose.onNodeWithContentDescription("Anhalten").performClick()
        awaitDescribed("Abspielen")
        compose.waitForIdle()
        // Wie weit es bis dahin kam, hängt vom Gerät ab.
        val paused = position()
        turn()
        awaitDescribed("Abspielen")
        assertEquals(paused, position())
        assertFalse(described("Anhalten"))
        // Was lief, läuft weiter und fängt nicht von vorn an.
        compose.onNodeWithContentDescription("Abspielen").performClick()
        awaitDescribed("Anhalten")
        turn()
        awaitDescribed("Anhalten")
        assertNotEquals("0:00", position())
    }

    /** Selbstlöschende Videos verschwinden auch, während sie laufen. */
    @Test
    fun geloeschtesVideoSchliesstSich() {
        writeTestVideo(file)
        receive(file.readBytes(), expiresAfter = 3_600)
        awaitDescribed("Anhalten")
        container.store.deleteMessage(container.store.messages("bob").single())
        compose.waitUntil(WAIT) { !described("Anhalten") && !described("Schließen") && !described("Video") }
    }

    @Test
    fun abgelaufenUndUnsinnZeigenHinweis() {
        receive(null)
        compose.await("Dieses Video ist nicht mehr verfügbar.")
    }

    @Test
    fun unsinnStattVideoZeigtHinweis() {
        receive("kein Video".toByteArray())
        compose.waitUntil(15_000) { compose.count("Dieses Video kann nicht abgespielt werden.") == 1 }
    }

    @Test
    fun gewaehltesVideoWirdGesendetUndAufnahmeGeloescht() {
        container.store.saveContact(Contact("bob"))
        writeTestVideo(recording)
        val preparer = VideoPreparer(context)
        val sender = VideoSender()
        fun send() = sender.send(preparer) { container.client.sendVideo("bob", it.mp4, it.width, it.height, it.durationMillis, it.preview) }
        compose.runOnUiThread { sender.open(preparer, Uri.fromFile(recording), recording) }
        screen.show { KumpelfunkTheme { VideoDraft(sender, preparer, onSend = ::send) } }
        compose.await("0:00 bis 0:03 (Länge 0:03)")
        compose.onNodeWithText("Senden").assertOnScreen()
        compose.onNodeWithText("Senden").press()
        compose.waitUntil(30_000) { sender.draft.value == null || sender.draft.value?.error != null }
        assertEquals(null, sender.draft.value?.error)
        val message = container.store.messages("bob").single()
        assertTrue(message.outgoing && container.client.hasAttachment(message))
        assertEquals(320, (message.content as Content.Video).width)
        assertFalse(recording.exists(), "Aufnahme liegt noch unverschlüsselt da")
    }
}

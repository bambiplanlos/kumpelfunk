package de.kumpelfunk.app.ui

import android.Manifest
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import de.kumpelfunk.app.audio.DeviceMicrophone
import de.kumpelfunk.app.audio.Microphone
import de.kumpelfunk.app.audio.Recording
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.BlobCipher
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

// Ohne diesen Dispatcher liefen Effekte nach withContext im Hintergrund-Thread weiter, anders als in der App.
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class VoiceMessageTest {
    @get:Rule
    val compose = createComposeRule(StandardTestDispatcher())
    private val screen = TestScreen(compose)

    @After
    fun closeScreen() = screen.close()

    private class FakeMicrophone(private val busy: Boolean = false, private val result: Recording?) : Microphone {
        override fun start() { if (busy) throw IllegalStateException("busy") }
        override fun stop() = result
        override fun cancel() = Unit
    }

    private val api = FakeServerApi()
    private val container = testContainer(api)
    private val clip = byteArrayOf(1, 2, 3)

    private fun open(microphone: Microphone? = null) {
        container.store.saveContact(Contact("bob"))
        screen.show {
            CompositionLocalProvider(LocalMicrophone provides microphone) {
                KumpelfunkTheme { KumpelfunkRoot(container) }
            }
        }
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        awaitDescribed("Sprachnachricht aufnehmen")
    }

    private fun receive(audio: ByteArray?, duration: Int = 2_000) {
        val (key, data) = BlobCipher.encrypt(audio ?: ByteArray(1))
        val id = "b".repeat(43)
        if (audio != null) api.blobs[id] = data
        val sha = MessageDigest.getInstance("SHA-256").digest(data)
        container.store.saveContact(Contact("bob"))
        container.store.saveMessage(
            StoredMessage("1", "bob", false, Content.Voice(id, key, sha, 1, duration), MessageState.RECEIVED, 1, false),
        )
    }

    /** Stille als WAV, das spielt jedes Handy ab. */
    private fun silence(millis: Int): ByteArray {
        val size = 8 * millis * 2
        return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16)
            putShort(1).putShort(1).putInt(8_000).putInt(16_000).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(size)
        }.array()
    }

    private fun awaitDescribed(text: String) =
        compose.waitUntil(WAIT) { compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty() }

    private fun click(description: String) = compose.onNodeWithContentDescription(description).performClick()
    private fun sent() = container.store.messages("bob").filter { it.outgoing }

    @Test
    fun aufnahmeWirdGesendet() {
        open(FakeMicrophone(result = Recording(clip, 4_200)))
        click("Sprachnachricht aufnehmen")
        awaitDescribed("Aufnahme anhalten")
        click("Senden")
        compose.waitUntil(WAIT) { sent().size == 1 }
        assertEquals(4_200, (sent().single().content as Content.Voice).durationMillis)
        assertContentEquals(clip, runBlocking { container.client.loadAttachment(sent().single()) })
        compose.await("0:05")
        awaitDescribed("Sprachnachricht aufnehmen")
    }

    @Test
    fun angehalteneAufnahmeLaesstSichVerwerfen() {
        open(FakeMicrophone(result = Recording(clip, 4_200)))
        click("Sprachnachricht aufnehmen")
        awaitDescribed("Aufnahme anhalten")
        click("Aufnahme anhalten")
        compose.await("Aufnahme 0:05")
        click("Aufnahme verwerfen")
        awaitDescribed("Sprachnachricht aufnehmen")
        assertTrue(sent().isEmpty())
    }

    @Test
    fun zuKurzeAufnahmeWirdNichtGesendet() {
        open(FakeMicrophone(result = null))
        click("Sprachnachricht aufnehmen")
        awaitDescribed("Aufnahme anhalten")
        click("Senden")
        compose.await("Die Aufnahme war zu kurz.")
        assertTrue(sent().isEmpty())
    }

    @Test
    fun belegtesMikrofonZeigtHinweis() {
        open(FakeMicrophone(busy = true, result = null))
        click("Sprachnachricht aufnehmen")
        compose.await("Das Mikrofon ist gerade nicht verfügbar.")
    }

    @Test
    fun empfangeneSpracheSpieltUndEndet() {
        receive(silence(2_000))
        open()
        click("Abspielen")
        awaitDescribed("Anhalten")
        awaitDescribed("Abspielen")
    }

    @Test
    fun wiedergabeLaesstSichAnhaltenUndFortsetzen() {
        receive(silence(4_000), duration = 4_000)
        open()
        click("Abspielen")
        compose.await("0:01")
        click("Anhalten")
        awaitDescribed("Abspielen")
        assertEquals(0, compose.count("0:04"))
        click("Abspielen")
        awaitDescribed("Anhalten")
    }

    @Test
    fun unsinnStattSpracheZeigtHinweis() {
        receive("kein Ton".toByteArray(), duration = -7)
        open()
        click("Abspielen")
        compose.await("Diese Sprachnachricht kann nicht abgespielt werden.")
    }

    @Test
    fun abgelaufeneSpracheZeigtHinweis() {
        receive(null)
        open()
        click("Abspielen")
        compose.await("Diese Sprachnachricht ist nicht mehr verfügbar.")
    }

    @Test
    fun echtesMikrofonLiefertAbspielbareAufnahme() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
        val microphone = DeviceMicrophone(context)
        microphone.start()
        Thread.sleep(1_500)
        val recording = assertNotNull(microphone.stop())
        assertTrue(recording.durationMillis >= 1_400)
        receive(recording.audio, recording.durationMillis)
        open()
        click("Abspielen")
        awaitDescribed("Anhalten")
        awaitDescribed("Abspielen")
        assertEquals(0, compose.count("Diese Sprachnachricht kann nicht abgespielt werden."))
    }
}

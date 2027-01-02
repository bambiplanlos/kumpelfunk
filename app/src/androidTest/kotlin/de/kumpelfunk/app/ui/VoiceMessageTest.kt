package de.kumpelfunk.app.ui

import android.Manifest
import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click as tap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import de.kumpelfunk.app.audio.DeviceMicrophone
import de.kumpelfunk.app.audio.Microphone
import de.kumpelfunk.app.audio.Recording
import de.kumpelfunk.app.data.Settings
import de.kumpelfunk.app.data.VoiceSpeed
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.BlobCipher
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.security.MessageDigest
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

// Ohne diesen Dispatcher liefen Effekte nach withContext im Hintergrund-Thread weiter, anders als in der App.
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class VoiceMessageTest {
    @get:Rule
    val compose = createComposeRule(testContext())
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

    private fun awaitDescribed(text: String) =
        compose.waitUntil(WAIT) { compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty() }

    private fun described(text: String) = compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes().size
    private fun bar() = compose.onNodeWithTag("voice/seek")
    /** Stelle und Länge, wie TalkBack sie vorliest. */
    private fun barTime() = bar().fetchSemanticsNode().config[SemanticsProperties.StateDescription]
    private fun barPart() = bar().fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current

    /** Eine Sekunde lang darf nichts loslaufen. */
    private fun assertStaysPaused() {
        val end = SystemClock.elapsedRealtime() + 1_000
        compose.waitUntil(WAIT) {
            assertEquals(0, described("Anhalten"))
            SystemClock.elapsedRealtime() > end
        }
        assertEquals(1, described("Abspielen"))
    }

    private fun click(description: String) {
        awaitDescribed(description)
        compose.onNodeWithContentDescription(description).performClick()
    }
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
    fun balkenSpultMitTippenUndZiehen() {
        // Der Absender nennt 9 Sekunden, es sind 7. Daran ist zu sehen, wann geladen ist.
        receive(silence(7_000), duration = 9_000)
        open()
        awaitDescribed("Abspielen")
        assertEquals("0:00 / 0:09", barTime())
        bar().performTouchInput { tap(center) }
        compose.waitUntil(WAIT) { barTime() == "0:04 / 0:07" }
        compose.await("0:04")
        assertStaysPaused()
        assertEquals("0:04 / 0:07", barTime())

        bar().performTouchInput { swipe(center, Offset(width * .1f, centerY)) }
        compose.waitUntil(WAIT) { barPart() < .35f }
        assertStaysPaused()
        assertTrue(barPart() in 0.02f..0.35f, "${barPart()}")
        assertEquals(0, compose.count("0:04"))
    }

    @Test
    fun tempoWirdGemerkt() {
        receive(silence(2_000))
        open()
        awaitDescribed("Tempo 1×")
        val context = ApplicationProvider.getApplicationContext<Context>()
        for ((speed, name) in listOf(VoiceSpeed.FAST to "1,5×", VoiceSpeed.DOUBLE to "2×", VoiceSpeed.NORMAL to "1×")) {
            compose.onNodeWithTag("voice/speed").performClick()
            awaitDescribed("Tempo $name")
            assertEquals(speed, container.settings.voiceSpeed.value)
            assertEquals(speed, Settings(context, testName).voiceSpeed.value)
        }
        assertEquals(0, described("Anhalten"))
    }

    @Test
    fun wischenZumAntwortenGehtNebenDemBalken() {
        receive(silence(4_000), duration = 4_000)
        open()
        awaitDescribed("Abspielen")
        // Der gemeldete Rahmen ist links 10 dp breiter als der Balken, der Finger beginnt also knapp daneben auf dem Knopf.
        bar().performTouchInput { swipeRight(left, left + 100.dp.toPx()) }
        compose.waitUntil(WAIT) { barPart() > .5f }
        compose.waitForIdle()
        assertEquals(0, described("Antwort abbrechen"))

        // Die Uhrzeit steht in der Blase unter dem Balken. Links davon ist genug Platz zum Wischen.
        val clock = clockText(ApplicationProvider.getApplicationContext(), 1)
        compose.onNodeWithText(clock).performTouchInput {
            val y = bottom - 16.dp.toPx()
            swipe(Offset(24.dp.toPx(), y), Offset(144.dp.toPx(), y))
        }
        compose.waitUntil(WAIT) { described("Antwort abbrechen") == 1 }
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

    /** Echte Nachrichten sind AAC ohne Sprungtabelle, da rechnet Android anders als bei WAV. */
    @Test
    fun echteAufnahmeLaesstSichSpulenUndSchnellerAbspielen() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
        val microphone = DeviceMicrophone(context)
        microphone.start()
        Thread.sleep(8_000)
        val recording = assertNotNull(microphone.stop())
        // Falsche Länge vom Absender, damit zu sehen ist, wann die echte da ist.
        receive(recording.audio, 60_000)
        container.settings.setVoiceSpeed(VoiceSpeed.DOUBLE)
        open()
        awaitDescribed("Abspielen")
        bar().performTouchInput { tap(center) }
        compose.waitUntil(WAIT) { !barTime().endsWith("1:00") }
        val length = barTime().substringAfterLast(":").toInt()
        assertTrue(length in 7..9, barTime())
        assertStaysPaused()
        assertTrue(barPart() in .4f..0.6f, "${barPart()}")

        click("Abspielen")
        awaitDescribed("Anhalten")
        val start = SystemClock.elapsedRealtime()
        compose.waitUntil(10_000) { described("Anhalten") == 0 }
        val took = SystemClock.elapsedRealtime() - start
        // Vier Sekunden Rest in doppeltem Tempo, also etwa zwei.
        assertTrue(took in 1_000..3_300, "$took ms")
        assertEquals(0, compose.count("Diese Sprachnachricht kann nicht abgespielt werden."))
    }

    /** Selbstlöschende Nachrichten verschwinden auch bei offenem Chat. Dann darf ihr Ton nicht weiterlaufen. */
    @Test
    fun geloeschteNachrichtVerstummt() {
        receive(silence(30_000), duration = 30_000)
        open()
        val row = container.store.messages("bob").single()
        for (playing in listOf(true, false)) {
            awaitDescribed("Abspielen")
            bar().performTouchInput { tap(center) }
            if (playing) {
                click("Abspielen")
                awaitDescribed("Anhalten")
            }
            container.store.deleteMessage(row)
            compose.waitUntil(WAIT) { described("Abspielen") + described("Anhalten") == 0 }
            compose.waitForIdle()
            // Dieselbe Nachricht noch einmal: Wüsste der Abspieler noch von ihr, stünde hier die alte Stelle.
            container.store.saveMessage(row)
            compose.waitUntil(WAIT) { described("Abspielen") + described("Anhalten") == 1 }
            assertEquals("0:00 / 0:30", barTime())
            assertEquals(0, described("Anhalten"))
        }
    }

    @Test
    fun verlassenerChatVergisstDieNachricht() {
        receive(silence(4_000), duration = 4_000)
        open()
        awaitDescribed("Abspielen")
        bar().performTouchInput { tap(center) }
        compose.waitUntil(WAIT) { barTime() == "0:02 / 0:04" }
        click("Zurück")
        compose.waitUntil(WAIT) { described("Sprachnachricht aufnehmen") == 0 }
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        awaitDescribed("Abspielen")
        assertEquals("0:00 / 0:04", barTime())
    }
}

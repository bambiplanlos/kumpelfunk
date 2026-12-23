package de.kumpelfunk.app.call

import android.Manifest
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.rule.GrantPermissionRule
import de.kumpelfunk.core.call.CallVoice
import de.kumpelfunk.core.wire.RelayResponse
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test

/** Zugang zum Vermittler, wie ihn später der Server ausstellt. */
internal fun testRelay(validSeconds: Long = 600): RelayResponse {
    val name = "${System.currentTimeMillis() / 1000 + validSeconds}:test"
    val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec("nur-zum-testen-nie-fuer-den-echten-server".toByteArray(), "HmacSHA1")) }
    val password = Base64.getEncoder().encodeToString(mac.doFinal(name.toByteArray()))
    return RelayResponse(listOf("turn:127.0.0.1:3478?transport=tcp"), name, password, 0)
}

/** Braucht den Test-Vermittler auf dem PC und `adb reverse tcp:3478 tcp:3478`. */
class CallAudioTest {
    @get:Rule val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private class End : CallVoice.Events {
        val connected = CompletableDeferred<Unit>()
        override fun connected() { connected.complete(Unit) }
        override fun lost() = Unit
    }

    private fun recording() = context.getSystemService(AudioManager::class.java).activeRecordingConfigurations.size

    @Test
    fun zweiEndenVerbindenSichNurUeberDenVermittler() = runBlocking {
        val before = recording()
        val first = End()
        val second = End()
        val caller = CallAudio(context, testRelay(), first)
        val callee = CallAudio(context, testRelay(), second)
        try {
            val offer = caller.offer()
            val answer = callee.answer(offer)
            caller.accept(answer)
            withTimeout(10_000) { first.connected.await(); second.connected.await() }
            for (sdp in listOf(offer, answer)) {
                val candidates = sdp.lines().filter { it.startsWith("a=candidate") }
                assertTrue(candidates.isNotEmpty())
                assertTrue(candidates.all { "typ relay" in it && "raddr 0.0.0.0" in it }, "Adresse sichtbar")
                assertTrue("cbr=1" in sdp)
            }
            delay(5_000)
            val start = caller.statistics()
            delay(10_000)
            val end = caller.statistics()
            android.util.Log.i("Anrufprobe", "${end.packetsReceived - start.packetsReceived} Pakete, ${end.bytes - start.bytes} Byte in 10 s, SDP ${offer.length}")
            assertTrue(end.packetsReceived - start.packetsReceived > 300)
        } finally {
            caller.close()
            callee.close()
        }
        delay(1_000)
        assertEquals(before, recording(), "Mikrofon ist noch an")
    }

    @Test
    fun angebotGelingtAuchSofortNachDemStart() = runBlocking {
        val failed = (1..10).filter {
            val start = System.currentTimeMillis()
            val audio = CallAudio(context, testRelay(), End())
            val ok = try { audio.offer(); true } catch (_: CallFailedException) { false } finally { audio.close() }
            android.util.Log.i("Anrufprobe", "Angebot $it: $ok nach ${System.currentTimeMillis() - start} ms")
            !ok
        }
        assertEquals(emptyList(), failed)
    }

    @Test
    fun abgelaufenerZugangVerbindetNicht() = runBlocking<Unit> {
        val audio = CallAudio(context, testRelay(validSeconds = -60), End())
        try {
            assertFailsWith<CallFailedException> { audio.offer() }
        } finally {
            audio.close()
        }
    }
}

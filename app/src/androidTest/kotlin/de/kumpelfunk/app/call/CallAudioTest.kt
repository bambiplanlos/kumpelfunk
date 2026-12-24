package de.kumpelfunk.app.call

import android.Manifest
import android.media.AudioManager
import android.util.Log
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.webrtc.JavaI420Buffer
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoFrame
import org.webrtc.VideoSource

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
        val told = MutableStateFlow<String?>(null)
        @Volatile var refused = false
        @Volatile var cameraLost = false
        override fun told(note: String) { told.value = note }
        override fun videoRefused() { refused = true }
        override fun cameraLost() { cameraLost = true }
    }

    private fun recording() = context.getSystemService(AudioManager::class.java).activeRecordingConfigurations.size

    @Test
    fun zweiEndenVerbindenSichNurUeberDenVermittler() = runBlocking {
        val before = recording()
        val first = End()
        val second = End()
        val caller = CallAudio(context, testRelay(), CallPictures(), first)
        val callee = CallAudio(context, testRelay(), CallPictures(), second)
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

    /** Malt graue Bilder statt einer Kamera. */
    private class Painted(private val source: VideoSource) : PictureSource {
        private var job: Job? = null
        override suspend fun open() {
            source.capturerObserver.onCapturerStarted(true)
            job = CoroutineScope(Dispatchers.Default).launch {
                while (isActive) {
                    val frame = VideoFrame(JavaI420Buffer.allocate(960, 540), 0, System.nanoTime())
                    source.capturerObserver.onFrameCaptured(frame)
                    frame.release()
                    delay(40)
                }
            }
        }
        override fun switch() = Unit
        override fun close() = runBlocking { job?.cancelAndJoin(); Unit }
    }

    @Test
    fun bildKommtOhneZweiteVerhandlungAn() = runBlocking {
        val ends = listOf(End(), End())
        val pictures = listOf(CallPictures(), CallPictures())
        val voices = ends.indices.map { i -> CallAudio(context, testRelay(), pictures[i], ends[i]) { source, _ -> Painted(source) } }
        val (caller, callee) = voices
        try {
            val offer = caller.offer()
            Log.i("Anrufprobe", "SDP ${offer.length}")
            assertTrue(offer.toByteArray().size < 20_000, "Angebot zu groß: ${offer.length}")
            caller.tell("vom Anrufer")
            caller.accept(callee.answer(offer))
            withTimeout(10_000) { ends.forEach { it.connected.await() } }
            callee.tell("vom Angerufenen")
            withTimeout(5_000) {
                assertEquals("vom Angerufenen", ends[0].told.first { it != null })
                assertEquals("vom Anrufer", ends[1].told.first { it != null })
            }
            assertEquals(0, pictures[0].peer.frames.value + pictures[1].peer.frames.value, "Bild ohne Kamera")
            for ((from, to) in listOf(0 to 1, 1 to 0)) {
                voices[from].camera(true)
                withTimeout(5_000) { pictures[from].own.frames.first { it > 0 } }
                assertEquals(0, pictures[to].peer.frames.value, "Vorschau darf noch nicht hinausgehen")
                voices[from].send(on = true, small = false)
                withTimeout(5_000) { pictures[to].peer.frames.first { it > 5 } }
                voices[from].send(on = false, small = false)
                delay(1_000)
                val stopped = pictures[to].peer.frames.value
                delay(1_000)
                assertEquals(stopped, pictures[to].peer.frames.value, "Angehalten kommt nichts mehr")
                voices[from].camera(false)
                assertEquals(0, pictures[from].own.frames.value)
            }
            assertTrue(ends.none { it.refused || it.cameraLost })
        } finally {
            voices.forEach { it.close() }
        }
    }

    /** Wie Version 1.13: ohne jedes Bildformat. Stünde der Bildteil offen im Angebot, stürzte hier der ganze Testlauf ab. */
    @Test
    fun version113NimmtDasAngebotAn() = runBlocking {
        val end = End()
        val caller = CallAudio(context, testRelay(), CallPictures(), end)
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val old = factory.createPeerConnection(emptyList(), object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
            override fun onIceCandidate(candidate: IceCandidate) = Unit
            override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) = Unit
            override fun onAddStream(stream: MediaStream) = Unit
            override fun onRemoveStream(stream: MediaStream) = Unit
            override fun onDataChannel(channel: DataChannel) = Unit
            override fun onRenegotiationNeeded() = Unit
        })!!
        try {
            suspend fun step(block: (SdpObserver) -> Unit): SessionDescription? {
                val done = CompletableDeferred<SessionDescription?>()
                block(object : SdpObserver {
                    override fun onCreateSuccess(description: SessionDescription) { done.complete(description) }
                    override fun onSetSuccess() { done.complete(null) }
                    override fun onCreateFailure(error: String?) { done.completeExceptionally(AssertionError(error)) }
                    override fun onSetFailure(error: String?) { done.completeExceptionally(AssertionError(error)) }
                })
                return withTimeout(5_000) { done.await() }
            }
            val offer = caller.offer()
            step { old.setRemoteDescription(it, SessionDescription(SessionDescription.Type.OFFER, offer)) }
            val answer = step { old.createAnswer(it, MediaConstraints()) }!!
            step { old.setLocalDescription(it, answer) }
            caller.accept(answer.description)
            assertTrue(end.refused)
            caller.send(on = true, small = false)
        } finally {
            caller.close()
            old.dispose()
            factory.dispose()
        }
    }

    @Test
    fun angebotGelingtAuchSofortNachDemStart() = runBlocking {
        val failed = (1..10).filter {
            val start = System.currentTimeMillis()
            val audio = CallAudio(context, testRelay(), CallPictures(), End())
            val ok = try { audio.offer(); true } catch (_: CallFailedException) { false } finally { audio.close() }
            android.util.Log.i("Anrufprobe", "Angebot $it: $ok nach ${System.currentTimeMillis() - start} ms")
            !ok
        }
        assertEquals(emptyList(), failed)
    }

    @Test
    fun abgelaufenerZugangVerbindetNicht() = runBlocking<Unit> {
        val audio = CallAudio(context, testRelay(validSeconds = -60), CallPictures(), End())
        try {
            assertFailsWith<CallFailedException> { audio.offer() }
        } finally {
            audio.close()
        }
    }
}

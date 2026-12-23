package de.kumpelfunk.app.call

import android.content.Context
import de.kumpelfunk.core.call.CallVoice
import de.kumpelfunk.core.wire.RelayResponse
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule

class CallFailedException(message: String) : IOException(message)

/**
 * Der Ton eines Gesprächs. Läuft nur über den Vermittler, damit keiner die IP-Adresse des anderen erfährt.
 * Das Mikrofon ist höchstens vom Erzeugen bis [close] an. Methoden nicht im UI-Thread aufrufen.
 */
class CallAudio(context: Context, relay: RelayResponse, private val events: CallVoice.Events) : CallVoice {
    private val gathered = CompletableDeferred<Unit>()
    private val device: JavaAudioDeviceModule
    private val factory: PeerConnectionFactory
    private val connection: PeerConnection
    private val track: AudioTrack
    private var closed = false

    init {
        load(context.applicationContext)
        device = JavaAudioDeviceModule.builder(context.applicationContext).createAudioDeviceModule()
        factory = PeerConnectionFactory.builder().setAudioDeviceModule(device).createPeerConnectionFactory()
        val server = PeerConnection.IceServer.builder(relay.urls)
            .setUsername(relay.username).setPassword(relay.password).createIceServer()
        val configuration = PeerConnection.RTCConfiguration(listOf(server)).apply {
            iceTransportsType = PeerConnection.IceTransportsType.RELAY
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }
        connection = factory.createPeerConnection(configuration, Observer()) ?: run {
            factory.dispose()
            device.release()
            throw CallFailedException("no connection")
        }
        track = factory.createAudioTrack("voice", factory.createAudioSource(MediaConstraints()))
        connection.addTrack(track, listOf("call"))
    }

    override var muted: Boolean
        get() = !track.enabled()
        set(value) { track.setEnabled(!value) }

    override suspend fun offer(): String {
        val offer = create { connection.createOffer(it, MediaConstraints()) }
        return describe(offer)
    }

    override suspend fun answer(offer: String): String {
        apply { connection.setRemoteDescription(it, SessionDescription(SessionDescription.Type.OFFER, offer)) }
        return describe(create { connection.createAnswer(it, MediaConstraints()) })
    }

    override suspend fun accept(answer: String) =
        apply { connection.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, answer)) }

    /** Übertragene Bytes und Tonpakete, zum Messen und für die Tests. */
    suspend fun statistics(): Statistics {
        val result = CompletableDeferred<Statistics>()
        connection.getStats { report ->
            val streams = report.statsMap.values
            fun sum(type: String, member: String) =
                streams.filter { it.type == type }.sumOf { (it.members[member] as? Number)?.toLong() ?: 0L }
            result.complete(
                Statistics(sum("inbound-rtp", "packetsReceived"), sum("transport", "bytesSent") + sum("transport", "bytesReceived")),
            )
        }
        return result.await()
    }

    class Statistics(val packetsReceived: Long, val bytes: Long)

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        connection.dispose()
        factory.dispose()
        device.release()
    }

    /** Wartet, bis alle Wege feststehen, damit eine einzige Nachricht genügt. */
    private suspend fun describe(own: SessionDescription): String {
        apply { connection.setLocalDescription(it, own) }
        withTimeoutOrNull(GATHER_MILLIS) { gathered.await() }
        val sdp = connection.localDescription?.description ?: throw CallFailedException("no description")
        if ("a=candidate" !in sdp) throw CallFailedException("relay unreachable")
        // Was hier steht, gilt für den Sender auf der anderen Seite. Feste Datenrate: Die Paketgröße soll nichts verraten.
        return sdp.replace("useinbandfec=1", "useinbandfec=1;cbr=1;maxaveragebitrate=$BITRATE")
    }

    private suspend fun create(block: (SdpObserver) -> Unit): SessionDescription {
        val result = CompletableDeferred<SessionDescription>()
        block(object : Sdp() {
            override fun onCreateSuccess(description: SessionDescription) { result.complete(description) }
            override fun onCreateFailure(error: String?) { result.completeExceptionally(CallFailedException("create")) }
        })
        return result.await()
    }

    private suspend fun apply(block: (SdpObserver) -> Unit) {
        val result = CompletableDeferred<Unit>()
        block(object : Sdp() {
            override fun onSetSuccess() { result.complete(Unit) }
            override fun onSetFailure(error: String?) { result.completeExceptionally(CallFailedException("set")) }
        })
        result.await()
    }

    private open class Sdp : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String?) = Unit
        override fun onSetFailure(error: String?) = Unit
    }

    /**
     * Manche Handys melden ihr Netz erst kurz nach dem Start. WebRTC hält sich dann schon für fertig, ohne einen
     * Weg gefunden zu haben, und sucht gleich darauf weiter. Fertig ist es deshalb erst mit einem Weg.
     */
    private inner class Observer : PeerConnection.Observer {
        private var complete = false
        private var found = false

        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
            when (state) {
                PeerConnection.PeerConnectionState.CONNECTED -> events.connected()
                PeerConnection.PeerConnectionState.DISCONNECTED, PeerConnection.PeerConnectionState.FAILED -> events.lost()
                else -> Unit
            }
        }
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
            complete = state == PeerConnection.IceGatheringState.COMPLETE
            if (complete && found) gathered.complete(Unit)
        }
        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceCandidate(candidate: IceCandidate) {
            found = true
            if (complete) gathered.complete(Unit)
        }
        override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) = Unit
        override fun onAddStream(stream: MediaStream) = Unit
        override fun onRemoveStream(stream: MediaStream) = Unit
        override fun onDataChannel(channel: DataChannel) = Unit
        override fun onRenegotiationNeeded() = Unit
    }

    private companion object {
        const val GATHER_MILLIS = 8_000L
        const val BITRATE = 32_000
        private var loaded = false

        @Synchronized
        fun load(context: Context) {
            if (loaded) return
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
            loaded = true
        }
    }
}

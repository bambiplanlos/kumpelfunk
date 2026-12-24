package de.kumpelfunk.app.call

import android.content.Context
import de.kumpelfunk.core.call.CallSdp
import de.kumpelfunk.core.call.CallVoice
import de.kumpelfunk.core.wire.RelayResponse
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpParameters
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule

class CallFailedException(message: String) : IOException(message)

/**
 * Ton und Bild eines Gesprächs. Läuft nur über den Vermittler, damit keiner die IP-Adresse des anderen erfährt.
 * Das Mikrofon ist höchstens vom Erzeugen bis [close] an. Methoden nicht im UI-Thread aufrufen und nicht gleichzeitig.
 *
 * Der Bildkanal ist von Anfang an ausgehandelt und bleibt leer, bis jemand seine Kamera einschaltet.
 */
class CallAudio(
    context: Context, relay: RelayResponse, private val pictures: CallPictures, private val events: CallVoice.Events,
    private val cameras: PictureSource.Factory = PictureSource.Factory { source, onLost ->
        CallCamera(context.applicationContext, pictures, source, onLost)
    },
) : CallVoice {
    private val gathered = CompletableDeferred<Unit>()
    private val device: JavaAudioDeviceModule
    private val factory: PeerConnectionFactory
    private val connection: PeerConnection
    private val track: AudioTrack
    private val notes: DataChannel
    private var picture: RtpTransceiver? = null
    private var ownOffer = ""
    private var camera: Camera? = null
    private var send = false
    private var small = true
    private var closed = false
    @Volatile private var note: String? = null

    private class Camera(val source: VideoSource, val track: VideoTrack, val pictures: PictureSource)

    init {
        load(context.applicationContext)
        device = JavaAudioDeviceModule.builder(context.applicationContext).createAudioDeviceModule()
        factory = PeerConnectionFactory.builder().setAudioDeviceModule(device)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(pictures.egl.eglBaseContext, true, false))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(pictures.egl.eglBaseContext))
            .createPeerConnectionFactory()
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
        val voice = connection.addTrack(track, listOf("call"))
        // Wird es eng, leidet zuerst das Bild.
        voice.parameters.let { all ->
            all.encodings.forEach { it.bitratePriority = 4.0 }
            voice.parameters = all
        }
        pictures.own.clear()
        pictures.peer.clear()
        // Beide Seiten legen den Kanal gleich an. Version 1.13 hat ihn nicht, dann öffnet er sich nie.
        notes = connection.createDataChannel("state", DataChannel.Init().apply {
            negotiated = true
            id = 0
        })
        notes.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previous: Long) = Unit
            override fun onStateChange() { if (notes.state() == DataChannel.State.OPEN) note?.let(::write) }
            override fun onMessage(buffer: DataChannel.Buffer) {
                if (buffer.binary || buffer.data.remaining() > MAX_NOTE) return
                events.told(ByteArray(buffer.data.remaining()).also(buffer.data::get).decodeToString())
            }
        })
    }

    override var muted: Boolean
        get() = !track.enabled()
        set(value) { track.setEnabled(!value) }

    override suspend fun offer(): String {
        usePicture(
            connection.addTransceiver(
                MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_RECV),
            ),
        )
        val offer = create { connection.createOffer(it, MediaConstraints()) }
        return CallSdp.compatible(describe(offer).also { ownOffer = it })
    }

    override suspend fun answer(offer: String): String {
        apply { connection.setRemoteDescription(it, SessionDescription(SessionDescription.Type.OFFER, CallSdp.full(offer))) }
        val offered = connection.transceivers.firstOrNull { it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO }
        if (offered == null) events.videoRefused() else {
            // Ohne das hieße die Antwort „nur empfangen“, und für die eigene Kamera müsste man neu verhandeln.
            offered.direction = RtpTransceiver.RtpTransceiverDirection.SEND_RECV
            usePicture(offered)
        }
        return describe(create { connection.createAnswer(it, MediaConstraints()) })
    }

    override suspend fun accept(answer: String) {
        val completed = CallSdp.completed(answer, ownOffer)
        if (completed != answer) {
            // Version 1.13. Den abgelehnten Bildkanal gibt es danach nicht mehr.
            picture = null
            events.videoRefused()
        }
        apply { connection.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, completed)) }
    }

    private fun usePicture(transceiver: RtpTransceiver) {
        val formats = factory.getRtpSenderCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO).codecs
            .filter { it.name.uppercase() in FORMATS }.sortedBy { FORMATS.indexOf(it.name.uppercase()) }
        transceiver.setCodecPreferences(formats)
        (transceiver.receiver.track() as? VideoTrack)?.addSink(pictures.peer)
        picture = transceiver
        applyPicture()
    }

    override suspend fun camera(on: Boolean) {
        if (!on) return closeCamera()
        if (camera != null) return
        val source = factory.createVideoSource(false)
        val opened = Camera(source, factory.createVideoTrack("picture", source), cameras.create(source, events::cameraLost))
        camera = opened
        opened.track.addSink(pictures.own)
        try {
            applyPicture()
            opened.pictures.open()
        } catch (e: Exception) {
            closeCamera()
            throw e
        }
    }

    private fun closeCamera() {
        val old = camera ?: return
        camera = null
        applyPicture()
        old.pictures.close()
        old.track.removeSink(pictures.own)
        old.track.dispose()
        old.source.dispose()
        pictures.own.clear()
    }

    override fun switchCamera() { camera?.pictures?.switch() }

    override fun send(on: Boolean, small: Boolean) {
        send = on
        this.small = small
        applyPicture()
    }

    private fun applyPicture() {
        camera?.source?.let { if (small) it.adaptOutputFormat(480, 270, CallCamera.FPS) else it.adaptOutputFormat(CallCamera.WIDTH, CallCamera.HEIGHT, CallCamera.FPS) }
        val sender = picture?.sender ?: return
        sender.setTrack(if (send) camera?.track else null, false)
        val all = sender.parameters
        all.degradationPreference = RtpParameters.DegradationPreference.BALANCED
        all.encodings.forEach {
            it.maxBitrateBps = if (small) SMALL_BITRATE else FULL_BITRATE
            it.maxFramerate = CallCamera.FPS
        }
        sender.parameters = all
    }

    override fun tell(note: String) {
        this.note = note
        if (notes.state() == DataChannel.State.OPEN) write(note)
    }

    private fun write(text: String) { notes.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray()), false)) }

    /** Übertragene Bytes und Tonpakete, zum Messen und für die Tests. */
    suspend fun statistics(): Statistics {
        val result = CompletableDeferred<Statistics>()
        connection.getStats { report ->
            val streams = report.statsMap.values
            fun sum(type: String, member: String) =
                streams.filter { it.type == type && it.members["kind"] != "video" }.sumOf { (it.members[member] as? Number)?.toLong() ?: 0L }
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
        closeCamera()
        notes.unregisterObserver()
        notes.dispose()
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
        /** Den einen Kanal kennen beide Seiten schon. Alles andere wäre nur dazu da, den Speicher zu füllen. */
        override fun onDataChannel(channel: DataChannel) = channel.close()
        override fun onRenegotiationNeeded() = Unit
    }

    private companion object {
        const val GATHER_MILLIS = 8_000L
        const val BITRATE = 32_000
        const val FULL_BITRATE = 1_000_000
        const val SMALL_BITRATE = 400_000
        const val MAX_NOTE = 1_024
        val FORMATS = listOf("VP8", "H264", "RTX")
        private var loaded = false

        @Synchronized
        fun load(context: Context) {
            if (loaded) return
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
            loaded = true
        }
    }
}

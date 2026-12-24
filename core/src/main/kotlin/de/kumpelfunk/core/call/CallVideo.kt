package de.kumpelfunk.core.call

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Der ganze Stand eines Handys, wie ihn das andere erfährt. [hold]: Bitte schick gerade kein Bild. [mobile]: Ich bin im Mobilfunk. */
@Serializable
data class VideoNote(val camera: Boolean = false, val hold: Boolean = false, val mobile: Boolean = false) {
    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        private const val MAX_LENGTH = 256
        private val json = Json { ignoreUnknownKeys = true }

        /** null, wenn der Text nicht zu gebrauchen ist. Er kommt vom anderen Handy. */
        fun decode(text: String): VideoNote? = if (text.length > MAX_LENGTH) null else try {
            json.decodeFromString(serializer(), text)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

data class VideoView(
    /** Die eigene Kamera läuft. */
    val camera: Boolean = false,
    val peerCamera: Boolean = false,
    /** Das Gegenüber hat unser Bild angehalten. */
    val held: Boolean = false,
    /** Wir haben das Bild des Gegenübers angehalten. */
    val holding: Boolean = false,
    val small: Boolean = true,
    val mobile: Boolean = false,
    val support: Support = Support.UNKNOWN,
    val cameraFailed: Boolean = false,
) {
    /** Kann das Gegenüber Video? */
    enum class Support { UNKNOWN, YES, NO }
}

/**
 * Wann die eigene Kamera laufen darf und welches Bild gerade hinausgeht. Ohne Android und nicht für mehrere Threads.
 * Nur wer das Handy entsperrt vor sich hat, kann die Kamera einschalten. Verlässt er den Anruf, bleibt sie danach aus.
 */
class CallVideo(private val elapsed: () -> Long) {
    private var running = false
    private var wanted = false
    private var visible = false
    private var unlocked = false
    private var mobile = false
    private var holding = false
    private var failed = false
    private var peer: VideoNote? = null
    private var refused = false
    private var connected = false
    private var began = 0L

    val view: VideoView
        get() = VideoView(
            camera = wanted && visible && unlocked, peerCamera = peer?.camera == true, held = peer?.hold == true, holding = holding,
            small = mobile || peer?.mobile != false, mobile = mobile, cameraFailed = failed,
            support = if (peer != null) VideoView.Support.YES else if (refused) VideoView.Support.NO else VideoView.Support.UNKNOWN,
        )

    /** Das eigene Bild geht gerade zum Gegenüber. */
    val sending: Boolean get() = view.let { it.camera && !it.held } && connected

    /** Wer den Anruf gerade nicht vor sich hat, bekommt auch kein Bild. Es ginge sonst ungesehen weiter hinaus. */
    fun note() = VideoNote(view.camera, holding || !(visible && unlocked), mobile)

    /** Ein neuer Anruf. Mit [camera] geht die Kamera an, sobald der Anruf zu sehen ist. */
    fun begin(camera: Boolean) {
        running = true
        began = elapsed()
        wanted = camera && (!visible || unlocked)
        holding = false
        failed = false
        line()
    }

    /** Neue Verbindung im selben Anruf, weil beide gleichzeitig gewählt haben. Der eigene Kamerawunsch bleibt. */
    fun line() {
        peer = null
        refused = false
        connected = false
    }

    fun end() {
        running = false
        wanted = false
        holding = false
        line()
    }

    fun connected() { connected = true }

    fun camera(on: Boolean) {
        if (on && !(running && visible && unlocked && view.support != VideoView.Support.NO)) return
        wanted = on
        if (on) failed = false
    }

    fun hold(on: Boolean) { holding = on && running }

    fun screen(visible: Boolean, unlocked: Boolean) {
        // War der Anruf noch gar nicht zu sehen, bleibt der Wunsch vom Wählen bestehen.
        if ((this.visible || visible) && !(visible && unlocked)) wanted = false
        this.visible = visible
        this.unlocked = unlocked
    }

    fun mobile(on: Boolean) { mobile = on }

    fun told(text: String) { if (running) VideoNote.decode(text)?.let { peer = it } }

    /** Das Gegenüber hat keinen Bildkanal, also Version 1.13. */
    fun refused() {
        refused = true
        if (peer == null) wanted = false
    }

    /** Die Kamera fehlt, ist belegt oder nicht erlaubt. */
    fun lost() {
        wanted = false
        failed = true
    }

    /** Der Anrufbildschirm kam nie. Dann soll die Kamera nicht viel später von selbst angehen. */
    fun tick() { if (!visible && elapsed() - began >= SHOW_TIME) wanted = false }

    private companion object { const val SHOW_TIME = 10_000L }
}

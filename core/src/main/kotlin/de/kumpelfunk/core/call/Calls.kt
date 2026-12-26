package de.kumpelfunk.core.call

import de.kumpelfunk.core.client.KumpelfunkClient
import de.kumpelfunk.core.wire.RelayResponse
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Ton und Bild eines Gesprächs. Mikrofon und Kamera sind höchstens vom Öffnen bis [close] an. */
interface CallVoice {
    var muted: Boolean
    suspend fun offer(): String
    suspend fun answer(offer: String): String
    suspend fun accept(answer: String)

    /** Kehrt erst zurück, wenn die Kamera läuft oder wirklich frei ist. */
    suspend fun camera(on: Boolean)
    fun switchCamera()

    /** Ob das Kamerabild hinausgeht, und mit [small] nur klein. */
    fun send(on: Boolean, small: Boolean)

    /** Sagt dem anderen Handy den Stand, sobald es geht. Nur der letzte zählt. */
    fun tell(note: String)
    fun close()

    interface Events {
        fun connected()
        fun lost()
        fun told(note: String)

        /** Das Gegenüber hat keinen Bildkanal. */
        fun videoRefused()
        fun cameraLost()
    }

    fun interface Factory { fun open(relay: RelayResponse, events: Events): CallVoice }
}

/** Verbindet den Ablauf eines Anrufs mit Netz und Ton. [phoneBusy], wenn schon anderswo telefoniert wird. */
class Calls(
    private val client: KumpelfunkClient,
    private val scope: CoroutineScope,
    private val voices: CallVoice.Factory,
    elapsed: () -> Long,
    private val phoneBusy: () -> Boolean = { false },
    /** „Nicht stören“: Dann klingelt kein Anruf. */
    private val quiet: () -> Boolean = { false },
) {
    private val machine = CallMachine(elapsed)
    private val current = MutableStateFlow<CallState>(CallState.Idle)
    private val mutedState = MutableStateFlow(false)
    private val offState = MutableStateFlow(false)

    val state: StateFlow<CallState> = current.asStateFlow()
    val muted: StateFlow<Boolean> = mutedState.asStateFlow()

    /** Der letzte Anruf scheiterte, weil der Server gerade keine vermittelt. */
    val unavailable: StateFlow<Boolean> = offState.asStateFlow()

    private val picture = CallVideo(elapsed)
    private val videoState = MutableStateFlow(VideoView())
    private val loudState = MutableStateFlow<String?>(null)
    val video: StateFlow<VideoView> = videoState.asStateFlow()

    /**
     * Kennung des Anrufs, der auf den Lautsprecher gehört, weil man hier selbst Video wollte. Schaltet nur der andere
     * seine Kamera ein, liegt das Handy vielleicht am Ohr.
     */
    val loud: StateFlow<String?> = loudState.asStateFlow()
    private var wantsLoud = false

    /** Alles, was Ablauf und Bild ändert, läuft hier nacheinander. */
    private val work = Channel<() -> Unit>(Channel.UNLIMITED)
    @Volatile private var line: Line? = null

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.calls.collect { post(CallEvent.Signals(it, phoneBusy(), quiet())) }
        }
        scope.launch { for (step in work) step() }
        scope.launch {
            current.collectLatest {
                while (it is CallState.Call && it !is CallState.Ended) {
                    delay(1_000)
                    // Blockiert, gelöscht oder plötzlich ein anderer Schlüssel: Dann ist auch das Gespräch vorbei.
                    if (!client.canCall(it.peer)) post(CallEvent.HangUp(it.id))
                    post(CallEvent.Tick)
                }
            }
        }
    }

    /** false, wenn dieser Kontakt gerade nicht angerufen werden kann. */
    fun dial(peer: String, video: Boolean = false): Boolean {
        if (!client.canCall(peer)) return false
        post(CallEvent.Dial(peer, UUID.randomUUID().toString(), video))
        return true
    }

    fun accept(id: String) { post(CallEvent.Accept(id)) }

    /** Auflegen, abbrechen oder ablehnen. */
    fun hangUp(id: String) { post(CallEvent.HangUp(id)) }

    /** Einen beendeten Anruf vom Bildschirm nehmen. */
    fun dismiss() { post(CallEvent.Dismiss) }

    /** Geht nur an, solange der Anruf zu sehen und das Handy entsperrt ist. */
    fun setCamera(on: Boolean) = change {
        // Eine späte Antwort auf die Kamerafrage gehört nicht zu einem Anruf, der gerade erst klingelt.
        if (on && machine.state is CallState.Incoming) return@change
        val before = picture.view.camera
        picture.camera(on)
        if (!before && picture.view.camera) wantsLoud = true
    }

    fun switchCamera() { line?.goal?.update { it.copy(switches = it.switches + 1) } }

    /** Das Bild des Gegenübers anhalten, um Daten zu sparen. */
    fun setHold(on: Boolean) = change { picture.hold(on) }
    fun setScreen(visible: Boolean, unlocked: Boolean) = change { picture.screen(visible, unlocked) }
    fun setMobile(mobile: Boolean) = change { picture.mobile(mobile) }

    fun setMuted(value: Boolean) {
        mutedState.value = value
        line?.goal?.update { it.copy(muted = value) }
    }

    private fun post(event: CallEvent) { work.trySend { handle(event) } }

    private fun change(block: () -> Unit) {
        work.trySend {
            block()
            show()
        }
    }

    /** Wie [change], aber nur, solange [id] noch die laufende Verbindung ist. */
    private fun changeIn(id: String, block: () -> Unit) = change { if (line?.id == id) block() }

    /** Bringt Anzeige und Verbindung auf den Stand von [picture]. */
    private fun show() {
        val view = picture.view
        videoState.value = view
        loudState.value = (machine.state as? CallState.Call)?.takeIf { wantsLoud && it !is CallState.Ended }?.id
        if (view.camera && !cameraOn) cameraRuns++
        cameraOn = view.camera
        line?.goal?.update {
            it.copy(
                camera = if (view.camera) cameraRuns else 0, sending = picture.sending, small = view.small,
                note = picture.note(),
            )
        }
    }

    private fun handle(event: CallEvent) {
        val before = machine.state
        val actions = machine.on(event)
        if (isNewCall(before, machine.state)) {
            mutedState.value = false
            offState.value = false
            wantsLoud = event is CallEvent.Dial && event.video
            picture.begin(camera = wantsLoud)
        }
        val now = machine.state
        if (before is CallState.Incoming && now is CallState.Connecting && now.video) wantsLoud = true
        if (event is CallEvent.AudioConnected && now is CallState.Active && now.id == event.id) picture.connected()
        if (event is CallEvent.Tick) picture.tick()
        if (now is CallState.Idle || now is CallState.Ended) picture.end()
        current.value = now
        for (action in actions) {
            try {
                perform(action)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // Ein Fehler beim Speichern darf nicht alle weiteren Anrufe verhindern.
                machine.state.let { if (it is CallState.Call && it !is CallState.Ended) post(CallEvent.Failed(it.id)) }
            }
        }
        show()
    }

    private fun perform(action: CallAction) {
        when (action) {
            is CallAction.Send -> {
                val sent = client.sendCall(action.to, action.signal)
                if (!sent && action.signal.kind != CallSignal.Kind.END) post(CallEvent.Failed(action.signal.id))
            }
            is CallAction.CreateOffer -> open(action.id) { CallEvent.OfferReady(action.id, it.offer()) }
            is CallAction.CreateAnswer -> open(action.id) { CallEvent.AnswerReady(action.id, it.answer(action.offer)) }
            is CallAction.AcceptAnswer -> line?.takeIf { it.id == action.id }?.goal?.update { it.copy(answer = action.answer) }
            is CallAction.CloseAudio -> line?.takeIf { it.id == action.id }?.let {
                line = null
                it.job.cancel()
            }
            is CallAction.Log -> client.noteCall(action.peer, action.outgoing, action.reason, action.seconds, action.video)
        }
    }

    /** Nur dieser Job fasst Ton und Kamera an. Wird er abgebrochen, gehen Mikrofon und Kamera in jedem Fall aus. */
    private fun open(id: String, begin: suspend (CallVoice) -> CallEvent) {
        line?.job?.cancel()
        picture.line()
        val goal = MutableStateFlow(Goal(muted = mutedState.value))
        // Kommen Nachrichten schneller, als sie sich verarbeiten lassen, zählt nur die letzte.
        val heard = AtomicReference<String?>()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var voice: CallVoice? = null
            try {
                val relay = client.callRelay()
                if (relay == null) {
                    offState.value = true
                    post(CallEvent.Failed(id))
                    return@launch
                }
                voice = voices.open(relay, object : CallVoice.Events {
                    override fun connected() { post(CallEvent.AudioConnected(id)) }
                    override fun lost() { post(CallEvent.AudioLost(id)) }
                    override fun told(note: String) {
                        if (heard.getAndSet(note) == null) changeIn(id) { heard.getAndSet(null)?.let(picture::told) }
                    }
                    override fun videoRefused() { changeIn(id) { picture.refused() } }
                    override fun cameraLost() { changeIn(id) { picture.lost() } }
                })
                val opened = voice
                opened.muted = goal.value.muted
                coroutineScope {
                    // Für sich allein, denn „Stumm“ darf nie auf das Verbinden oder die Kamera warten.
                    launch { goal.collect { opened.muted = goal.value.muted } }
                    post(begin(opened))
                    follow(id, opened, goal)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                post(CallEvent.Failed(id))
            } finally {
                voice?.close()
            }
        }
        line = Line(id, job, goal)
        // Wer genau eben auf „Stumm“ getippt hat, traf noch die alte Leitung.
        goal.update { it.copy(muted = mutedState.value) }
        job.start()
    }

    /**
     * Bringt die Verbindung immer auf den neuesten Stand. Was inzwischen überholt ist, entfällt. So staut sich nichts
     * vor dem Ausschalten der Kamera oder dem Auflegen, egal wie oft das Gegenüber seinen Stand ändert.
     */
    private suspend fun follow(id: String, voice: CallVoice, goal: StateFlow<Goal>) {
        var has = Goal(muted = goal.value.muted)
        goal.collect {
            val answer = goal.value.answer
            if (answer != null && has.answer == null) {
                has = has.copy(answer = answer)
                voice.accept(answer)
            }
            val camera = goal.value.camera
            if (camera != has.camera) {
                if (has.camera != 0) voice.camera(false)
                has = has.copy(camera = 0)
                if (camera != 0) try {
                    if (openCamera(voice, camera, goal)) has = has.copy(camera = camera)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    has = has.copy(camera = camera)
                    changeIn(id) { picture.lost() }
                }
            }
            goal.value.let { now ->
                if (now.switches != has.switches) voice.switchCamera()
                has = has.copy(switches = now.switches)
                // Nach einem abgebrochenen Öffnen kommt gleich der nächste Durchgang.
                val sending = now.sending && has.camera != 0 && has.camera == now.camera
                if (sending != has.sending || now.small != has.small) voice.send(sending, now.small)
                has = has.copy(sending = sending, small = now.small)
                if (now.note != null && now.note != has.note) voice.tell(now.note.encode())
                has = has.copy(note = now.note)
            }
        }
    }

    /** false, wenn die Kamera vorher schon nicht mehr gewünscht war. Sie ist dann wieder zu. */
    private suspend fun openCamera(voice: CallVoice, run: Int, goal: StateFlow<Goal>): Boolean = coroutineScope {
        val opening = async { voice.camera(true) }
        val watch = launch {
            goal.first { it.camera != run }
            opening.cancel()
        }
        try {
            opening.await()
            true
        } catch (_: CancellationException) {
            ensureActive()
            // Kam der Abbruch erst, als die Kamera schon lief, ist sie noch an.
            voice.camera(false)
            false
        } finally {
            watch.cancel()
        }
    }

    private var cameraOn = false
    private var cameraRuns = 0

    /** Was die Verbindung tun soll. [camera] zählt die Einschaltungen, 0 heißt aus. */
    private data class Goal(
        val muted: Boolean, val answer: String? = null, val camera: Int = 0, val switches: Int = 0, val sending: Boolean = false,
        val small: Boolean = true, val note: VideoNote? = null,
    )

    private class Line(val id: String, val job: Job, val goal: MutableStateFlow<Goal>)
}

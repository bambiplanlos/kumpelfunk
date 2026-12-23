package de.kumpelfunk.core.call

import de.kumpelfunk.core.client.KumpelfunkClient
import de.kumpelfunk.core.wire.RelayResponse
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Der Ton eines Gesprächs. Das Mikrofon ist höchstens vom Öffnen bis [close] an. */
interface CallVoice {
    var muted: Boolean
    suspend fun offer(): String
    suspend fun answer(offer: String): String
    suspend fun accept(answer: String)
    fun close()

    interface Events {
        fun connected()
        fun lost()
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
) {
    private val machine = CallMachine(elapsed)
    private val current = MutableStateFlow<CallState>(CallState.Idle)
    private val mutedState = MutableStateFlow(false)
    private val offState = MutableStateFlow(false)

    val state: StateFlow<CallState> = current.asStateFlow()
    val muted: StateFlow<Boolean> = mutedState.asStateFlow()

    /** Der letzte Anruf scheiterte, weil der Server gerade keine vermittelt. */
    val unavailable: StateFlow<Boolean> = offState.asStateFlow()

    private val events = Channel<CallEvent>(Channel.UNLIMITED)
    @Volatile private var line: Line? = null

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.calls.collect { events.trySend(CallEvent.Signals(it, phoneBusy())) }
        }
        scope.launch { for (event in events) handle(event) }
        scope.launch {
            current.collectLatest {
                while (it is CallState.Call && it !is CallState.Ended) {
                    delay(1_000)
                    // Blockiert, gelöscht oder plötzlich ein anderer Schlüssel: Dann ist auch das Gespräch vorbei.
                    if (!client.canCall(it.peer)) events.trySend(CallEvent.HangUp(it.id))
                    events.trySend(CallEvent.Tick)
                }
            }
        }
    }

    /** false, wenn dieser Kontakt gerade nicht angerufen werden kann. */
    fun dial(peer: String): Boolean {
        if (!client.canCall(peer)) return false
        events.trySend(CallEvent.Dial(peer, UUID.randomUUID().toString()))
        return true
    }

    fun accept(id: String) { events.trySend(CallEvent.Accept(id)) }

    /** Auflegen, abbrechen oder ablehnen. */
    fun hangUp(id: String) { events.trySend(CallEvent.HangUp(id)) }

    /** Einen beendeten Anruf vom Bildschirm nehmen. */
    fun dismiss() { events.trySend(CallEvent.Dismiss) }

    fun setMuted(value: Boolean) {
        mutedState.value = value
        line?.orders?.trySend { it.muted = value }
    }

    private fun handle(event: CallEvent) {
        val before = machine.state
        val actions = machine.on(event)
        if (before is CallState.Idle || before is CallState.Ended) if (machine.state !is CallState.Ended) {
            mutedState.value = false
            offState.value = false
        }
        current.value = machine.state
        for (action in actions) {
            try {
                perform(action)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // Ein Fehler beim Speichern darf nicht alle weiteren Anrufe verhindern.
                machine.state.let { if (it is CallState.Call && it !is CallState.Ended) events.trySend(CallEvent.Failed(it.id)) }
            }
        }
    }

    private fun perform(action: CallAction) {
        when (action) {
            is CallAction.Send -> {
                val sent = client.sendCall(action.to, action.signal)
                if (!sent && action.signal.kind != CallSignal.Kind.END) events.trySend(CallEvent.Failed(action.signal.id))
            }
            is CallAction.CreateOffer -> open(action.id) { CallEvent.OfferReady(action.id, it.offer()) }
            is CallAction.CreateAnswer -> open(action.id) { CallEvent.AnswerReady(action.id, it.answer(action.offer)) }
            is CallAction.AcceptAnswer -> line?.takeIf { it.id == action.id }?.orders?.trySend { it.accept(action.answer) }
            is CallAction.CloseAudio -> line?.takeIf { it.id == action.id }?.let {
                line = null
                it.job.cancel()
            }
            is CallAction.Log -> client.noteCall(action.peer, action.outgoing, action.reason, action.seconds)
        }
    }

    /** Nur diese Coroutine fasst den Ton an. Wird sie abgebrochen, geht das Mikrofon in jedem Fall aus. */
    private fun open(id: String, begin: suspend (CallVoice) -> CallEvent) {
        line?.job?.cancel()
        val orders = Channel<suspend (CallVoice) -> Unit>(Channel.UNLIMITED)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var voice: CallVoice? = null
            try {
                val relay = client.callRelay()
                if (relay == null) {
                    offState.value = true
                    events.trySend(CallEvent.Failed(id))
                    return@launch
                }
                voice = voices.open(relay, object : CallVoice.Events {
                    override fun connected() { events.trySend(CallEvent.AudioConnected(id)) }
                    override fun lost() { events.trySend(CallEvent.AudioLost(id)) }
                })
                voice.muted = mutedState.value
                events.trySend(begin(voice))
                for (order in orders) order(voice)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                events.trySend(CallEvent.Failed(id))
            } finally {
                voice?.close()
            }
        }
        line = Line(id, job, orders)
        job.start()
    }

    private class Line(val id: String, val job: Job, val orders: Channel<suspend (CallVoice) -> Unit>)
}

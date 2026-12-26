package de.kumpelfunk.core.call

sealed interface CallState {
    data object Idle : CallState

    /** Ein Gespräch, das gerade entsteht, läuft oder eben zu Ende ging. */
    sealed interface Call : CallState {
        val peer: String
        val id: String
        val outgoing: Boolean

        /** Der Anruf begann als Videoanruf. Ob gerade ein Bild läuft, weiß der Automat nicht. */
        val video: Boolean
    }

    /** Wir rufen an. [offered], sobald das Gegenüber davon wissen kann, [ringing], wenn es dort klingelt. */
    data class Calling(
        override val peer: String, override val id: String, val since: Long, val offered: Boolean = false, val ringing: Boolean = false,
        override val video: Boolean = false,
    ) : Call {
        override val outgoing get() = true
    }

    data class Incoming(
        override val peer: String, override val id: String, val since: Long, val offer: String, override val video: Boolean = false,
    ) : Call {
        override val outgoing get() = false
    }

    /** Angenommen, aber noch ohne Ton. */
    data class Connecting(
        override val peer: String, override val id: String, override val outgoing: Boolean, val since: Long, override val video: Boolean = false,
    ) : Call

    /** [lostAt] ist gesetzt, solange die Verbindung weg ist. */
    data class Active(
        override val peer: String, override val id: String, override val outgoing: Boolean, val since: Long, val lostAt: Long? = null,
        override val video: Boolean = false,
    ) : Call

    /** [seconds] nur nach einem Gespräch. [rang] ist false, wenn das andere Handy nie geklingelt hat. */
    data class Ended(
        override val peer: String, override val id: String, override val outgoing: Boolean,
        val reason: EndReason, val seconds: Int? = null, val rang: Boolean = true,
        override val video: Boolean = false,
    ) : Call
}

/**
 * Ein Ende und der nächste Anruf können in einem Schwung ankommen, dann war dazwischen nie „kein Anruf“. Kamera und
 * Lautsprecher des alten dürfen trotzdem nicht weitergelten. Nur wenn beide zugleich wählen, bleibt es derselbe Anruf.
 * Die Kennung allein genügt nicht, denn die wählt der Anrufer.
 */
internal fun isNewCall(before: CallState, now: CallState): Boolean {
    if (now !is CallState.Call || now is CallState.Ended) return false
    if (before !is CallState.Call || before is CallState.Ended || before.peer != now.peer) return true
    if (now is CallState.Incoming && before !is CallState.Incoming) return true
    return before.id != now.id && !(before is CallState.Calling && now is CallState.Connecting)
}

sealed interface CallEvent {
    data class Dial(val peer: String, val id: String, val video: Boolean = false) : CallEvent
    /** Mit Kennung: Wer annimmt, meint den Anruf, den er gesehen hat, und nicht einen, der gerade erst kam. */
    data class Accept(val id: String) : CallEvent

    /** Auflegen, abbrechen oder ablehnen, je nachdem, was gerade läuft. */
    data class HangUp(val id: String) : CallEvent

    /** Den beendeten Anruf vom Bildschirm nehmen. */
    data object Dismiss : CallEvent

    /** [phoneBusy], wenn über das normale Telefon oder eine andere App gesprochen wird. [quiet] bei „Nicht stören“. */
    data class Signals(val signals: List<IncomingSignal>, val phoneBusy: Boolean = false, val quiet: Boolean = false) : CallEvent
    data class OfferReady(val id: String, val sdp: String) : CallEvent
    data class AnswerReady(val id: String, val sdp: String) : CallEvent
    data class AudioConnected(val id: String) : CallEvent
    data class AudioLost(val id: String) : CallEvent
    data class Failed(val id: String) : CallEvent

    /** Mindestens jede Sekunde, solange ein Anruf besteht. */
    data object Tick : CallEvent
}

sealed interface CallAction {
    data class Send(val to: String, val signal: CallSignal) : CallAction
    data class CreateOffer(val id: String) : CallAction
    data class CreateAnswer(val id: String, val offer: String) : CallAction
    data class AcceptAnswer(val id: String, val answer: String) : CallAction
    data class CloseAudio(val id: String) : CallAction

    /** Eintrag im Chat. [seconds] nur, wenn wirklich gesprochen wurde. */
    data class Log(
        val peer: String, val id: String, val outgoing: Boolean, val reason: EndReason, val seconds: Int?, val video: Boolean = false,
    ) : CallAction
}

/**
 * Der Ablauf eines Anrufs, ohne Android und ohne Ton. Nicht für mehrere Threads gedacht.
 * [elapsed] ist eine Uhr in Millisekunden, die niemand verstellen kann.
 */
class CallMachine(private val elapsed: () -> Long) {
    var state: CallState = CallState.Idle
        private set

    /** Angebote, die schon einmal da waren, und Anrufe, deren Ende schon gemeldet ist. */
    private val seen = Recent()
    private val over = Recent()

    fun on(event: CallEvent): List<CallAction> = buildList {
        when (event) {
            is CallEvent.Dial -> if (state is CallState.Idle || state is CallState.Ended) {
                state = CallState.Calling(event.peer, event.id, elapsed(), video = event.video)
                add(CallAction.CreateOffer(event.id))
            }
            is CallEvent.Accept -> (state as? CallState.Incoming)?.takeIf { it.id == event.id }?.let { answer(it.peer, it.id, it.offer, it.video) }
            is CallEvent.HangUp -> if ((state as? CallState.Call)?.id == event.id) finish(if (state is CallState.Incoming) EndReason.DECLINED else EndReason.HANGUP)
            CallEvent.Dismiss -> if (state is CallState.Ended) state = CallState.Idle
            is CallEvent.Signals -> {
                // Erst alle Enden: Ein Anruf, der im selben Schwung wieder endet, darf nicht klingeln.
                for ((from, signal) in event.signals) if (signal.kind == CallSignal.Kind.END) over.add(from, signal.id)
                for (incoming in event.signals) receive(incoming, event.phoneBusy, event.quiet)
            }
            is CallEvent.OfferReady -> (state as? CallState.Calling)?.takeIf { it.id == event.id && !it.offered }?.let {
                state = it.copy(offered = true)
                send(it.peer, it.id, CallSignal.Kind.OFFER, event.sdp, video = it.video)
            }
            is CallEvent.AnswerReady -> (state as? CallState.Connecting)?.takeIf { it.id == event.id && !it.outgoing }?.let {
                send(it.peer, it.id, CallSignal.Kind.ANSWER, event.sdp)
            }
            is CallEvent.AudioConnected -> when (val now = state) {
                is CallState.Connecting -> if (now.id == event.id) state = CallState.Active(now.peer, now.id, now.outgoing, elapsed(), video = now.video)
                is CallState.Active -> if (now.id == event.id) state = now.copy(lostAt = null)
                else -> Unit
            }
            is CallEvent.AudioLost -> (state as? CallState.Active)?.takeIf { it.id == event.id && it.lostAt == null }?.let {
                state = it.copy(lostAt = elapsed())
            }
            is CallEvent.Failed -> if ((state as? CallState.Call)?.id == event.id) finish(EndReason.FAILED)
            CallEvent.Tick -> checkTime()
        }
    }

    private fun MutableList<CallAction>.receive(incoming: IncomingSignal, phoneBusy: Boolean, quiet: Boolean) {
        val (from, signal) = incoming
        if (signal.kind == CallSignal.Kind.OFFER) return receiveOffer(from, signal, incoming.age, phoneBusy, quiet)
        val now = state as? CallState.Call ?: return
        if (now.peer != from || now.id != signal.id) return
        when (signal.kind) {
            CallSignal.Kind.RINGING -> if (now is CallState.Calling) state = now.copy(ringing = true)
            CallSignal.Kind.ANSWER -> if (now is CallState.Calling) {
                state = CallState.Connecting(now.peer, now.id, true, elapsed(), now.video)
                if (signal.sdp == null) finish(EndReason.FAILED) else add(CallAction.AcceptAnswer(now.id, signal.sdp))
            }
            CallSignal.Kind.END -> finish(
                if (now is CallState.Incoming) EndReason.MISSED else signal.reason ?: EndReason.HANGUP, tell = false,
            )
            CallSignal.Kind.OFFER, CallSignal.Kind.UNKNOWN -> Unit
        }
    }

    private fun MutableList<CallAction>.receiveOffer(from: String, signal: CallSignal, age: Long, phoneBusy: Boolean, quiet: Boolean) {
        if (signal.sdp == null || !seen.add(from, signal.id)) return
        val missed = CallAction.Log(from, signal.id, false, EndReason.MISSED, null, signal.video)
        if (over.contains(from, signal.id) || age > MAX_AGE) {
            add(missed)
            return
        }
        val now = state
        if (now is CallState.Calling && now.peer == from) {
            // Beide rufen gleichzeitig an. Beide Handys kennen beide Kennungen und wählen dieselbe.
            // Wollte einer von beiden Video, ist es für beide ein Videoanruf.
            val video = now.video || signal.video
            if (signal.id < now.id) {
                add(CallAction.CloseAudio(now.id))
                answer(from, signal.id, signal.sdp, video)
            } else state = now.copy(video = video)
            return
        }
        // Wer neu anruft, während sein voriger Anruf noch klingelt, dessen App wurde wohl beendet.
        if (now is CallState.Incoming && now.peer == from) finish(EndReason.MISSED, tell = false)
        val free = state is CallState.Idle || state is CallState.Ended
        // „Nicht stören“: keine Antwort, sonst erführe der Anrufer davon. Deshalb auch vor „besetzt“ am normalen Telefon,
        // und auch, wenn es beim Einschalten schon klingelte. Nur ein eigenes Gespräch bleibt „besetzt“.
        if (quiet && (free || state is CallState.Incoming)) {
            add(missed)
            return
        }
        if (!free || phoneBusy) {
            send(from, signal.id, CallSignal.Kind.END, reason = EndReason.BUSY)
            add(missed)
            return
        }
        state = CallState.Incoming(from, signal.id, elapsed(), signal.sdp, signal.video)
        send(from, signal.id, CallSignal.Kind.RINGING)
    }

    private fun MutableList<CallAction>.answer(peer: String, id: String, offer: String, video: Boolean) {
        state = CallState.Connecting(peer, id, false, elapsed(), video)
        add(CallAction.CreateAnswer(id, offer))
    }

    private fun MutableList<CallAction>.checkTime() {
        val time = elapsed()
        when (val now = state) {
            is CallState.Calling -> if (time - now.since >= RING_TIME) finish(EndReason.MISSED)
            // Das Ende kam nicht an. Der Anrufer hat längst aufgegeben und braucht keine Nachricht mehr.
            is CallState.Incoming -> if (time - now.since >= RING_TIME) finish(EndReason.MISSED, tell = false)
            is CallState.Connecting -> if (time - now.since >= CONNECT_TIME) finish(EndReason.FAILED)
            is CallState.Active -> if (now.lostAt != null && time - now.lostAt >= LOST_TIME) finish(EndReason.FAILED)
            is CallState.Ended, CallState.Idle -> Unit
        }
    }

    /** Beendet, was gerade läuft. Mit [tell] erfährt es auch das Gegenüber. */
    private fun MutableList<CallAction>.finish(reason: EndReason, tell: Boolean = true) {
        val now = state as? CallState.Call ?: return
        if (now is CallState.Ended) return
        val seconds = (now as? CallState.Active)?.let { ((elapsed() - it.since) / 1000).toInt() }
        if (now !is CallState.Incoming) add(CallAction.CloseAudio(now.id))
        if (tell && (now !is CallState.Calling || now.offered)) send(now.peer, now.id, CallSignal.Kind.END, reason = reason)
        add(CallAction.Log(now.peer, now.id, now.outgoing, reason, seconds, now.video))
        state = if (now is CallState.Incoming) CallState.Idle else
            CallState.Ended(now.peer, now.id, now.outgoing, reason, seconds, rang = now !is CallState.Calling || now.ringing, video = now.video)
    }

    private fun MutableList<CallAction>.send(
        to: String, id: String, kind: CallSignal.Kind, sdp: String? = null, reason: EndReason? = null, video: Boolean = false,
    ) { add(CallAction.Send(to, CallSignal(id, kind, sdp = sdp, reason = reason, video = video))) }

    /** Merkt sich nur die letzten Anrufe, damit niemand den Speicher füllen kann. */
    private class Recent {
        private val keys = LinkedHashSet<Pair<String, String>>()

        fun contains(from: String, id: String) = (from to id) in keys

        fun add(from: String, id: String): Boolean {
            val new = keys.add(from to id)
            if (keys.size > 200) keys.remove(keys.first())
            return new
        }
    }

    private companion object {
        const val RING_TIME = 60_000L
        const val CONNECT_TIME = 30_000L
        const val LOST_TIME = 15_000L
        const val MAX_AGE = 90_000L
    }
}

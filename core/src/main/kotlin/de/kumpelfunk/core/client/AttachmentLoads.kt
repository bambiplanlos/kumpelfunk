package de.kumpelfunk.core.client

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.StoredMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/** Warum etwas geladen wird, das Dringendste zuerst. */
enum class LoadReason {
    /** Jemand hat angetippt. Das kommt zuerst dran und lädt immer zu Ende. */
    TAPPED,

    /** Es ist gerade im Chat zu sehen, wie ein Bild. */
    SEEN,

    /** Die App lädt auf Vorrat, wie bei Videos. Nur, solange es kein Datenvolumen kostet. */
    UNASKED,
}

/**
 * Lädt jeden Anhang nur einmal und in [scope], der Reihe nach, Videos neben allem anderen. Was begonnen hat, lädt auch
 * dann zu Ende, wenn niemand mehr darauf wartet, etwa weil die App nicht zu sehen ist. Wer wiederkommt, wartet auf
 * dasselbe Laden. Was noch nicht begonnen hat, fällt dann weg, außer es wurde angetippt. Alles endet, sobald [present]
 * die Nachricht nicht mehr meldet.
 *
 * [LoadReason.UNASKED] lädt nur, solange [mayLoadUnasked] es erlaubt. [network] meldet dasselbe bei jedem Netzwechsel.
 * [download] ruft beforeStart auf, wenn gleich etwas über die Leitung geht.
 */
class AttachmentLoads(
    private val scope: CoroutineScope,
    private val present: (StoredMessage) -> Flow<Boolean>,
    private val mayLoadUnasked: () -> Boolean,
    private val network: Flow<Boolean>,
    private val download: suspend (message: StoredMessage, beforeStart: () -> Unit) -> ByteArray,
) {
    /** Alles Veränderliche gehört unter die Sperre von [running]. */
    private class Loading(message: StoredMessage, var reason: LoadReason) {
        val key = Triple(message.chat, message.outgoing, message.id)
        val video = message.content is Content.Video
        val turn = CompletableDeferred<Unit>()
        lateinit var result: Deferred<ByteArray>
        var waiting = 0
        var begun = false
    }

    private val running = mutableMapOf<Triple<String, Boolean, String>, Loading>()
    private val queue = mutableListOf<Loading>()

    /** Wer an der Reihe ist, bei Videos und beim Rest. */
    private val current = mutableMapOf<Boolean, Loading>()

    suspend fun load(message: StoredMessage, reason: LoadReason = LoadReason.TAPPED): ByteArray {
        if (reason == LoadReason.UNASKED && !mayLoadUnasked()) throw AttachmentUnavailableException()
        val loading = join(message, reason)
        try {
            loading.result.start()
            return loading.result.await()
        } catch (e: CancellationException) {
            // Wer selbst abgebrochen wurde, erfährt nur das. Sonst wurde das Laden angehalten.
            currentCoroutineContext().ensureActive()
            throw AttachmentUnavailableException()
        } finally {
            leave(loading)
        }
    }

    private fun join(message: StoredMessage, reason: LoadReason): Loading = synchronized(running) {
        val new = Loading(message, reason)
        val loading = running[new.key]?.takeUnless { it.result.isCompleted || it.result.isCancelled } ?: new
        loading.waiting++
        if (loading !== new) {
            loading.reason = minOf(loading.reason, reason)
            return loading
        }
        new.result = scope.async(start = CoroutineStart.LAZY) { whileAllowed(message, new, reason) }
        running[new.key] = new
        queue += new
        // Der entschlüsselte Inhalt soll nicht länger im Speicher bleiben als nötig.
        new.result.invokeOnCompletion { done(new) }
        next(new.video)
        new
    }

    /** Nur mit der Sperre. Bei gleicher Dringlichkeit zählt, wer zuerst da war. */
    private fun next(video: Boolean) {
        if (video in current) return
        val first = queue.filter { it.video == video }.minByOrNull { it.reason } ?: return
        queue -= first
        current[video] = first
        first.turn.complete(Unit)
    }

    private fun done(loading: Loading) = synchronized(running) {
        running.remove(loading.key, loading)
        queue -= loading
        current.remove(loading.video, loading)
        next(loading.video)
    }

    /** Vorbeigeblättert: Was niemand mehr sieht und noch nicht begonnen hat, muss auch nicht mehr laden. */
    private fun leave(loading: Loading) {
        val drop = synchronized(running) {
            (--loading.waiting == 0 && !loading.begun && loading.reason != LoadReason.TAPPED)
                .also { if (it) running.remove(loading.key, loading) }
        }
        if (drop) loading.result.cancel()
    }

    private suspend fun whileAllowed(message: StoredMessage, loading: Loading, reason: LoadReason): ByteArray = coroutineScope {
        val watch = launch {
            launch { if (present(message).firstOrNull { !it } != null) throw AttachmentUnavailableException() }
            if (reason == LoadReason.UNASKED) launch { if (network.firstOrNull { !it } != null) endIfUnasked(loading) }
        }
        loading.turn.await()
        download(message) {
            if (!mayLoadUnasked()) endIfUnasked(loading)
            begin(loading)
        }.also { watch.cancel() }
    }

    /** Ab hier lädt es zu Ende, auch ohne Zuschauer. Ist der letzte gerade gegangen, beginnt es gar nicht erst. */
    private fun begin(loading: Loading) = synchronized(running) {
        if (running[loading.key] !== loading) throw AttachmentUnavailableException()
        loading.begun = true
    }

    /** Nimmt das Laden gleich heraus: Wer genau jetzt antippt, beginnt ein neues, statt mit diesem zu scheitern. */
    private fun endIfUnasked(loading: Loading) {
        synchronized(running) {
            if (loading.reason != LoadReason.UNASKED) return
            running.remove(loading.key, loading)
        }
        throw AttachmentUnavailableException()
    }

    /** Beendet alles, etwa beim Löschen des Kontos. */
    fun stop() {
        // Außerhalb der Sperre, denn das Abbrechen nimmt die Einträge selbst heraus.
        for (loading in synchronized(running) { running.values.toList() }) loading.result.cancel()
    }
}

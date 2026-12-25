package de.kumpelfunk.app.audio

import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.channels.Channel
import android.media.PlaybackParams
import android.app.Application
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.kumpelfunk.app.R
import de.kumpelfunk.core.client.AttachmentUnavailableException
import de.kumpelfunk.core.net.ApiRejected
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** Spielt immer nur eine Sprachnachricht ab, direkt aus dem Arbeitsspeicher. */
class VoicePlayer(application: Application) : AndroidViewModel(application) {
    /** [key] ist die Nachricht, um die es geht, null ohne Wiedergabe. */
    data class State(
        val key: String? = null,
        val playing: Boolean = false,
        val positionMillis: Int = 0,
        /** Die wahre Länge, 0, solange sie nicht bekannt ist. */
        val durationMillis: Int = 0,
        @param:StringRes val error: Int? = null,
    )

    val state = MutableStateFlow(State())
    private var job: Job? = null
    @Volatile private var paused = false
    /** Wohin gespult werden soll, von 0 bis 1. Nur aus dem Hauptthread. */
    private var target: Float? = null
    /** 1 ist normal. Gilt sofort, auch mitten in der Wiedergabe. */
    @Volatile var speed = 1f
    /** Weckt die angehaltene Wiedergabe, damit sie bis dahin nichts tun muss. */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Startet, hält an oder setzt fort. Nur aus dem Hauptthread. */
    fun toggle(key: String, load: suspend () -> ByteArray) {
        if (state.value.key == key && job?.isActive == true) {
            paused = !paused
            // Sofort zeigen, auch wenn noch geladen wird.
            state.value = state.value.copy(playing = !paused)
            wake.trySend(Unit)
            return
        }
        target = null
        begin(State(key, playing = true), load)
    }

    /**
     * Springt an die Stelle [part] von 0 bis 1. Was noch nicht lief, bleibt dort angehalten, damit nichts ungewollt laut wird.
     * [claimedMillis] ist die Länge laut Absender und zählt nur bis zum Laden.
     */
    fun seek(key: String, part: Float, claimedMillis: Int, load: suspend () -> ByteArray) {
        val wanted = part.coerceIn(0f, 1f)
        target = wanted
        val now = state.value
        if (now.key == key && job?.isActive == true) {
            state.value = now.copy(positionMillis = (wanted * (now.durationMillis.takeIf { it > 0 } ?: claimedMillis)).toInt())
            wake.trySend(Unit)
        } else begin(State(key, positionMillis = (wanted * claimedMillis).toInt()), load)
    }

    private fun begin(first: State, load: suspend () -> ByteArray) {
        val key = first.key!!
        job?.cancel()
        paused = !first.playing
        state.value = first
        job = viewModelScope.launch {
            // Schon beim Laden, sonst finge es danach laut an.
            val headphones = onHeadphonesGone(getApplication()) { pause() }
            val result = try {
                play(key, withContext(Dispatchers.IO) { load() })
                State()
            } catch (e: CancellationException) {
                throw e
            } catch (_: AttachmentUnavailableException) {
                State(key, error = R.string.voice_unavailable)
            } catch (_: PlaybackException) {
                State(key, error = R.string.voice_broken)
            } catch (_: IOException) {
                State(key, error = R.string.voice_retry)
            } catch (_: ApiRejected) {
                State(key, error = R.string.voice_retry)
            } finally {
                headphones.close()
            }
            // Wer inzwischen abgebrochen wurde, darf die nächste Nachricht nicht überschreiben.
            ensureActive()
            state.value = result
        }
    }

    /** Hält an. Nur aus dem Hauptthread. */
    fun pause() {
        if (job?.isActive != true) return
        paused = true
        state.value = state.value.copy(playing = false)
    }

    /** Beendet die Wiedergabe und gibt den entschlüsselten Ton frei. */
    fun stop() {
        job?.cancel()
        target = null
        state.value = State()
    }

    private suspend fun play(key: String, audio: ByteArray) {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val manager = getApplication<Application>().getSystemService(AudioManager::class.java)
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { if (it < 0) pause() }.build()
        val player = MediaPlayer()
        val done = CompletableDeferred<Unit>()
        try {
            player.setAudioAttributes(attributes)
            player.setOnCompletionListener { done.complete(Unit) }
            player.setOnErrorListener { _, _, _ -> done.completeExceptionally(PlaybackException()); true }
            try {
                player.setDataSource(MemorySource(audio))
                withContext(Dispatchers.IO) { player.prepare() }
            } catch (_: IOException) {
                throw PlaybackException()
            }
            val length = player.duration.coerceAtLeast(0)
            var running = false
            var applied = 1f
            // Bis das Spulen fertig ist, nennt der Abspieler auf manchen Handys noch die alte Stelle.
            var jumping: Int? = null
            player.setOnSeekCompleteListener { jumping = null }
            while (!done.isCompleted) {
                target?.let {
                    target = null
                    // Ganz am Ende bliebe die Wiedergabe auf manchen Handys hängen.
                    val place = (it * length).toInt().coerceIn(0, (length - END_MILLIS).coerceAtLeast(0))
                    jumping = place
                    player.seekTo(place.toLong(), MediaPlayer.SEEK_CLOSEST)
                }
                if (running == paused) {
                    if (paused) {
                        player.pause()
                        // Damit angehaltene Musik weiterspielt.
                        manager.abandonAudioFocusRequest(focus)
                    } else if (manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) player.start()
                    else paused = true // Etwa während eines Telefonats.
                    running = !paused
                }
                // Nur während der Wiedergabe: Angehalten würde das Setzen sie wieder starten.
                if (running && applied != speed) {
                    applied = speed
                    try {
                        player.playbackParams = PlaybackParams().setSpeed(applied).setPitch(1f)
                    } catch (_: IllegalArgumentException) {
                        // Dieses Handy kann das Tempo nicht, dann bleibt es beim alten.
                    }
                }
                state.value = State(key, running, jumping ?: player.currentPosition, length)
                if (running) withTimeoutOrNull(100) { done.await() }
                else select {
                    done.onAwait {}
                    wake.onReceive {}
                }
            }
            done.await()
        } catch (e: CancellationException) {
            // Gehört auch zu IllegalStateException, ist aber kein Fehler.
            throw e
        } catch (_: IllegalStateException) {
            // Kaputter Ton kann den Abspieler jederzeit unbrauchbar machen.
            throw PlaybackException()
        } finally {
            player.release()
            manager.abandonAudioFocusRequest(focus)
        }
    }

    private class PlaybackException : Exception()

    private companion object {
        const val END_MILLIS = 50
    }
}

/** Spielt aus dem Arbeitsspeicher ab, damit nie eine unverschlüsselte Datei entsteht. */
class MemorySource(private val data: ByteArray) : MediaDataSource() {
    override fun getSize() = data.size.toLong()
    override fun close() = Unit
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= data.size) return -1
        val count = minOf(size, data.size - position.toInt())
        data.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        return count
    }
}

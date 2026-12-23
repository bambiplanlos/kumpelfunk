package de.kumpelfunk.app.audio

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
        @param:StringRes val error: Int? = null,
    )

    val state = MutableStateFlow(State())
    private var job: Job? = null
    @Volatile private var paused = false

    /** Startet, hält an oder setzt fort. Nur aus dem Hauptthread. */
    fun toggle(key: String, load: suspend () -> ByteArray) {
        if (state.value.key == key && job?.isActive == true) {
            paused = !paused
            return
        }
        job?.cancel()
        paused = false
        state.value = State(key, playing = true)
        job = viewModelScope.launch {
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
            }
            state.value = result
        }
    }

    fun pause() { paused = true }

    private suspend fun play(key: String, audio: ByteArray) {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val manager = getApplication<Application>().getSystemService(AudioManager::class.java)
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { if (it < 0) paused = true }.build()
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
            } catch (_: IllegalStateException) {
                throw PlaybackException()
            }
            var running = false
            while (!done.isCompleted) {
                if (running == paused) {
                    if (paused) player.pause() else {
                        manager.requestAudioFocus(focus)
                        player.start()
                    }
                    running = !paused
                }
                state.value = State(key, running, player.currentPosition)
                withTimeoutOrNull(100) { done.await() }
            }
            done.await()
        } finally {
            player.release()
            manager.abandonAudioFocusRequest(focus)
        }
    }

    private class PlaybackException : Exception()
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

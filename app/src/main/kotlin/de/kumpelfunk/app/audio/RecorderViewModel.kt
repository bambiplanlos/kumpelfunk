package de.kumpelfunk.app.audio

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.kumpelfunk.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Aufnahme eines Chats. Wer die App verlässt, hält sie an und kann sie danach noch senden. */
class RecorderViewModel(private val microphone: Microphone) : ViewModel() {
    sealed interface State {
        data class Idle(@param:StringRes val error: Int? = null) : State
        class Active(val since: Long) : State
        class Ready(val recording: Recording, @param:StringRes val error: Int? = null) : State
    }

    val state = MutableStateFlow<State>(State.Idle())

    // Der Reihe nach, damit sich Start, Stopp und Senden nicht überholen.
    private val serial = Dispatchers.IO.limitedParallelism(1)
    private var limit: Job? = null

    fun start() = viewModelScope.launch(serial) {
        if (state.value !is State.Idle) return@launch
        try {
            microphone.start()
        } catch (_: Exception) {
            state.value = State.Idle(R.string.voice_no_microphone)
            return@launch
        }
        state.value = State.Active(SystemClock.elapsedRealtime())
        limit = viewModelScope.launch(serial) {
            delay(MAX_MILLIS)
            finish()
        }
    }

    fun stop() = viewModelScope.launch(serial) { finish() }

    fun discard() = viewModelScope.launch(serial) {
        limit?.cancel()
        microphone.cancel()
        state.value = State.Idle()
    }

    fun showError(@StringRes error: Int) { state.value = State.Idle(error) }

    fun send(deliver: suspend (Recording) -> Unit) = viewModelScope.launch(serial + NonCancellable) {
        finish()
        val recording = (state.value as? State.Ready)?.recording ?: return@launch
        state.value = try {
            deliver(recording)
            State.Idle()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            State.Ready(recording, R.string.error_generic)
        }
    }

    private fun finish() {
        if (state.value !is State.Active) return
        limit?.cancel()
        state.value = try {
            microphone.stop()?.let { State.Ready(it) } ?: State.Idle(R.string.voice_too_short)
        } catch (_: Exception) {
            State.Idle(R.string.error_generic)
        }
    }

    override fun onCleared() = microphone.cancel()

    companion object {
        const val MAX_MILLIS = 5 * 60 * 1000L
    }
}

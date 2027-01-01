package de.kumpelfunk.app.video

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.kumpelfunk.app.ui.errorText
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Ein ausgewähltes Video bis zum Senden. Läuft weiter, wenn das Handy gedreht wird. */
class VideoSender : ViewModel() {
    data class Draft(
        val uri: Uri, val durationMillis: Int = 0, val from: Int = 0, val to: Int = 0, val frame: Bitmap? = null,
        /** Längster erlaubter Ausschnitt. */
        val max: Int = VideoPreparer.MAX_MILLIS,
        /** 0 bis 100, null solange nicht gesendet wird. */
        val progress: Int? = null, @param:StringRes val error: Int? = null,
        /** Lässt sich nur einmal ansehen. */
        val once: Boolean = false,
    )

    val draft = MutableStateFlow<Draft?>(null)
    /** Fehler, nach dem es nichts mehr auszuwählen gibt. */
    val failed = MutableStateFlow<Int?>(null)
    private var recording: File? = null
    private var job: Job? = null
    private var frameJob: Job? = null

    /** [file] ist eine eigene Aufnahme, die danach gelöscht wird. */
    fun open(preparer: VideoPreparer, uri: Uri, file: File? = null, max: Int = VideoPreparer.MAX_MILLIS) {
        close()
        failed.value = null
        recording = file
        file?.let(VideoPreparer.inUse::add)
        draft.value = Draft(uri, max = max)
        job = viewModelScope.launch {
            try {
                val length = preparer.info(uri).durationMillis
                draft.update { it?.copy(durationMillis = length, to = minOf(length, max)) }
                show(preparer, 0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                close()
                failed.value = errorText(e)
            }
        }
    }

    /** Hält den Ausschnitt in der erlaubten Länge. Das gerade bewegte Ende zieht das andere mit. */
    fun select(from: Int, to: Int) = draft.update { old ->
        old?.let {
            val moved = from != it.from
            val start = from.coerceIn(0, (it.durationMillis - 1).coerceAtLeast(0))
            val end = to.coerceIn(start + 1, maxOf(it.durationMillis, start + 1))
            if (moved) it.copy(from = start, to = minOf(end, start + it.max))
            else it.copy(from = maxOf(start, end - it.max), to = end)
        }
    }

    fun setOnce(once: Boolean) = draft.update { if (it?.progress == null) it?.copy(once = once) else it }

    fun show(preparer: VideoPreparer, atMillis: Int) {
        val uri = draft.value?.uri ?: return
        frameJob?.cancel()
        frameJob = viewModelScope.launch {
            val frame = try { preparer.frame(uri, atMillis) } catch (_: InvalidVideoException) { null }
            draft.update { if (it?.uri == uri && frame != null) it.copy(frame = frame) else it }
        }
    }

    fun send(preparer: VideoPreparer, deliver: suspend (PreparedVideo) -> Unit) {
        val chosen = draft.value?.takeIf { it.progress == null && it.to > it.from } ?: return
        draft.value = chosen.copy(progress = 0, error = null)
        job = viewModelScope.launch(Dispatchers.IO) {
            try {
                deliver(preparer.prepare(chosen.uri, chosen.from, chosen.to) { done -> draft.update { it?.copy(progress = done) } })
                forget()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                draft.update { it?.copy(progress = null, error = errorText(e)) }
            } catch (_: OutOfMemoryError) {
                draft.update { it?.copy(progress = null, error = errorText(InvalidVideoException())) }
            }
        }
    }

    fun close() {
        job?.cancel()
        forget()
    }

    private fun forget() {
        frameJob?.cancel()
        draft.value = null
        recording?.let { it.delete(); VideoPreparer.inUse -= it }
        recording = null
    }

    override fun onCleared() = close()
}

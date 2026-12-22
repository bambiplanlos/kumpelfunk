package de.kumpelfunk.app.audio

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import java.io.IOException
import java.util.concurrent.CompletableFuture
import kotlin.concurrent.thread

class Recording(val audio: ByteArray, val durationMillis: Int)

/** Nimmt Sprache auf. In Tests austauschbar. */
interface Microphone {
    /** Wirft eine Ausnahme, wenn das Mikrofon nicht verfügbar ist, etwa während eines Anrufs. */
    fun start()

    /** null, wenn die Aufnahme zu kurz war. */
    fun stop(): Recording?
    fun cancel()
}

/** Die Aufnahme geht durch eine Pipe in den Arbeitsspeicher, unverschlüsselt liegt sie nie in einer Datei. */
class DeviceMicrophone(private val context: Context) : Microphone {
    private class Running(val recorder: MediaRecorder, val audio: CompletableFuture<ByteArray>, val since: Long)

    private var running: Running? = null

    @Synchronized
    override fun start() {
        cancel()
        val (input, output) = ParcelFileDescriptor.createPipe()
        @Suppress("DEPRECATION")
        val recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        val audio = CompletableFuture<ByteArray>()
        thread(name = "voice-recording") {
            try {
                audio.complete(ParcelFileDescriptor.AutoCloseInputStream(input).use { it.readBytes() })
            } catch (e: IOException) {
                audio.completeExceptionally(e)
            }
        }
        try {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            // ADTS lässt sich fortlaufend schreiben, MP4 bräuchte eine Datei zum Zurückspringen.
            recorder.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setAudioChannels(1)
            recorder.setAudioSamplingRate(44_100)
            recorder.setAudioEncodingBitRate(48_000)
            recorder.setOutputFile(output.fileDescriptor)
            recorder.prepare()
            recorder.start()
        } catch (e: Exception) {
            recorder.release()
            throw e
        } finally {
            // Der Recorder hat seine eigene Kopie. Erst wenn beide zu sind, endet die Pipe.
            output.close()
        }
        running = Running(recorder, audio, SystemClock.elapsedRealtime())
    }

    @Synchronized
    override fun stop(): Recording? {
        val current = running ?: return null
        running = null
        val duration = (SystemClock.elapsedRealtime() - current.since).toInt()
        val complete = try {
            current.recorder.stop()
            true
        } catch (_: RuntimeException) {
            // So meldet Android eine Aufnahme ohne Ton.
            false
        } finally {
            current.recorder.release()
        }
        val audio = current.audio.get()
        return if (complete && duration >= MIN_MILLIS && audio.isNotEmpty()) Recording(audio, duration) else null
    }

    @Synchronized
    override fun cancel() { stop() }

    private companion object {
        const val MIN_MILLIS = 500
    }
}

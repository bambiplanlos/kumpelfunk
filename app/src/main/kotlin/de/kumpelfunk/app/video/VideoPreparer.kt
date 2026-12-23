package de.kumpelfunk.app.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import de.kumpelfunk.core.client.KumpelfunkClient
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class InvalidVideoException(cause: Throwable? = null) : Exception("invalid video", cause)

class PreparedVideo(val mp4: ByteArray, val width: Int, val height: Int, val durationMillis: Int, val preview: ByteArray)

class VideoInfo(val width: Int, val height: Int, val durationMillis: Int)

/**
 * Kodiert jedes Video neu, auch ein kleines. Das Original verlässt das Handy nie. Was die Neukodierung an Angaben
 * übrig lässt oder selbst hineinschreibt, entfernt danach der Mp4Cleaner beim Senden.
 */
@OptIn(UnstableApi::class)
class VideoPreparer(private val context: Context) {
    suspend fun info(uri: Uri): VideoInfo = withContext(Dispatchers.IO) { open({ it.setDataSource(context, uri) }) { info(it) } }

    /** Bild an dieser Stelle, für die Auswahl des Ausschnitts. */
    suspend fun frame(uri: Uri, atMillis: Int): Bitmap? = withContext(Dispatchers.IO) {
        open({ it.setDataSource(context, uri) }) { it.getFrameAtTime(atMillis * 1000L)?.let { frame -> shrink(frame, 960) } }
    }

    suspend fun prepare(uri: Uri, fromMillis: Int, toMillis: Int, onProgress: (Int) -> Unit = {}): PreparedVideo {
        require(toMillis - fromMillis in 1..MAX_MILLIS) { "invalid range" }
        val source = info(uri)
        val file = File(folder(context), UUID.randomUUID().toString() + ".mp4")
        try {
            encode(uri, source, fromMillis, toMillis, file, onProgress)
            return withContext(Dispatchers.IO) {
                open({ it.setDataSource(file.path) }) {
                    val result = info(it)
                    val frame = it.getFrameAtTime(0) ?: throw InvalidVideoException()
                    PreparedVideo(file.readBytes(), result.width, result.height, result.durationMillis, preview(frame))
                }
            }
        } finally {
            file.delete()
        }
    }

    private suspend fun encode(uri: Uri, source: VideoInfo, from: Int, to: Int, file: File, onProgress: (Int) -> Unit) = withContext(Dispatchers.Main) {
        val item = MediaItem.Builder().setUri(uri).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionMs(from.toLong()).setEndPositionMs(to.toLong()).build(),
        ).build()
        val scale = minOf(1f, SHORT_SIDE.toFloat() / minOf(source.width, source.height), LONG_SIDE.toFloat() / max(source.width, source.height))
        fun even(side: Int) = ((side * scale / 2).roundToInt() * 2).coerceAtLeast(2)
        val effects = listOf<Effect>(
            FrameDropEffect.createDefaultFrameDropEffect(30f),
            Presentation.createForWidthAndHeight(even(source.width), even(source.height), Presentation.LAYOUT_SCALE_TO_FIT),
        )
        val edited = EditedMediaItem.Builder(item).setEffects(Effects(emptyList(), effects)).build()
        val composition = Composition.Builder(EditedMediaItemSequence.Builder(edited).build())
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL).build()
        // Eigene Vorgaben für Bild und Ton verhindern, dass eine Spur unverändert übernommen wird.
        val encoders = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(VIDEO_BITS).build())
            .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(AUDIO_BITS).build()).build()
        coroutineScope {
            var transformer: Transformer? = null
            val progress = launch {
                val holder = ProgressHolder()
                while (true) {
                    delay(300)
                    if (transformer?.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
                }
            }
            try {
                suspendCancellableCoroutine { done ->
                    val listener = object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, result: ExportResult) = done.resume(Unit)
                        override fun onError(composition: Composition, result: ExportResult, error: ExportException) =
                            done.resumeWithException(InvalidVideoException(error))
                    }
                    transformer = Transformer.Builder(context).setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                        .setEncoderFactory(encoders).addListener(listener).build().also { it.start(composition, file.path) }
                }
            } finally {
                progress.cancel()
                // Auch nach einem Abbruch darf im Hintergrund nichts weiterschreiben. Fertige stört das nicht.
                transformer?.cancel()
            }
        }
    }

    private fun preview(frame: Bitmap): ByteArray {
        var side = 480
        while (true) {
            val small = shrink(frame, side)
            for (quality in listOf(75, 60, 45)) {
                val output = ByteArrayOutputStream()
                small.compress(Bitmap.CompressFormat.JPEG, quality, output)
                if (output.size() <= KumpelfunkClient.MAX_PREVIEW) return output.toByteArray()
            }
            side = side * 3 / 4
        }
    }

    private fun shrink(bitmap: Bitmap, side: Int): Bitmap {
        val scale = side.toFloat() / max(bitmap.width, bitmap.height)
        if (scale >= 1f) return bitmap
        return Bitmap.createScaledBitmap(
            bitmap, (bitmap.width * scale).roundToInt().coerceAtLeast(1), (bitmap.height * scale).roundToInt().coerceAtLeast(1), true,
        )
    }

    private fun info(source: MediaMetadataRetriever): VideoInfo {
        fun number(key: Int) = source.extractMetadata(key)?.toIntOrNull() ?: 0
        val width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
        val height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        val duration = number(MediaMetadataRetriever.METADATA_KEY_DURATION)
        if (width <= 0 || height <= 0 || duration <= 0) throw InvalidVideoException()
        val turned = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0
        return if (turned) VideoInfo(height, width, duration) else VideoInfo(width, height, duration)
    }

    private fun <T> open(source: (MediaMetadataRetriever) -> Unit, block: (MediaMetadataRetriever) -> T): T {
        val retriever = MediaMetadataRetriever()
        try {
            try {
                source(retriever)
            } catch (e: RuntimeException) { // Je nach Handy eine andere, auch bei fehlender Berechtigung.
                throw InvalidVideoException(e)
            }
            return block(retriever)
        } finally {
            retriever.release()
        }
    }

    companion object {
        const val MAX_MILLIS = 120_000
        private const val SHORT_SIDE = 720
        private const val LONG_SIDE = 1280
        private const val VIDEO_BITS = 1_300_000
        private const val AUDIO_BITS = 96_000
        private const val LEFTOVER_MILLIS = 60 * 60_000L

        /** Einziger Ort für unverschlüsselte Zwischendateien. */
        fun folder(context: Context) = File(context.cacheDir, "video").apply { mkdirs() }

        /** Reste nach einem Absturz. Jüngeres kann eine Aufnahme sein, zu der die Kamera gerade zurückkehrt. */
        fun removeLeftovers(context: Context) {
            val limit = System.currentTimeMillis() - LEFTOVER_MILLIS
            folder(context).listFiles()?.filter { it.lastModified() < limit }?.forEach { it.delete() }
        }
    }
}

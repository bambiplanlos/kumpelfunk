package de.kumpelfunk.app.video

import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

private class Sample(val data: ByteArray, val time: Long, val flags: Int)

private class Encoded(val format: MediaFormat, val samples: List<Sample>)

/** Leert den Kodierer bis zum Ende. [feed] füllt ihn, bis es false zurückgibt. */
private fun MediaCodec.collect(feed: () -> Unit): Encoded {
    val samples = mutableListOf<Sample>()
    val info = MediaCodec.BufferInfo()
    var format: MediaFormat? = null
    while (true) {
        feed()
        val index = dequeueOutputBuffer(info, 10_000)
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format = outputFormat
        if (index < 0) continue
        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
            val data = ByteArray(info.size)
            getOutputBuffer(index)!!.apply { position(info.offset) }.get(data)
            samples += Sample(data, info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
        }
        releaseOutputBuffer(index, false)
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return Encoded(format!!, samples)
    }
}

private fun pictures(width: Int, height: Int, seconds: Int, picture: android.graphics.Bitmap?): Encoded {
    val codec = MediaCodec.createEncoderByType("video/avc")
    codec.configure(MediaFormat.createVideoFormat("video/avc", width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000)
        setInteger(MediaFormat.KEY_FRAME_RATE, FRAMES)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
    }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    val surface = codec.createInputSurface()
    codec.start()
    var frame = 0
    val total = seconds * FRAMES
    val result = codec.collect {
        if (frame < total) {
            surface.lockHardwareCanvas().let { if (picture == null) it.drawColor(Color.rgb(200, frame * 255 / total, 40)) else it.drawBitmap(picture, null, android.graphics.Rect(0, 0, width, height), null); surface.unlockCanvasAndPost(it) }
            Thread.sleep(5)
            if (++frame == total) { Thread.sleep(200); codec.signalEndOfInputStream() }
        }
    }
    codec.release()
    surface.release()
    // Die Zeiten kommen von der Uhr des Handys, hier zählt die Reihenfolge.
    return Encoded(result.format, result.samples.mapIndexed { i, s -> Sample(s.data, i * 1_000_000L / FRAMES, s.flags) })
}

private fun sound(seconds: Int): Encoded {
    val codec = MediaCodec.createEncoderByType("audio/mp4a-latm")
    codec.configure(MediaFormat.createAudioFormat("audio/mp4a-latm", RATE, 1).apply {
        setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
    }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    codec.start()
    var sent = 0
    var ended = false
    val total = seconds * RATE
    val result = codec.collect {
        val index = if (ended) -1 else codec.dequeueInputBuffer(0)
        if (index >= 0) {
            val count = minOf(1024, total - sent)
            val buffer = codec.getInputBuffer(index)!!
            repeat(count) { buffer.putShort((Math.sin((sent + it) * 0.06) * 8000).toInt().toShort()) }
            ended = count == 0
            codec.queueInputBuffer(index, 0, count * 2, sent * 1_000_000L / RATE, if (ended) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
            sent += count
        }
    }
    codec.release()
    return result
}

private const val FRAMES = 30
private const val RATE = 44_100
const val SECRET_DEVICE = "GEHEIMES-HANDY"

/** Echtes Video mit Ton, Ort, Aufnahmezeit und Handymodell, wie es eine Kamera schreibt. Zeigt [picture], sonst wechselnde Farben. */
fun writeTestVideo(file: File, width: Int = 320, height: Int = 240, seconds: Int = 3, turned: Int = 0, picture: android.graphics.Bitmap? = null) {
    val tracks = listOf(pictures(width, height, seconds, picture), sound(seconds))
    val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    muxer.setLocation(51.5f, 7.25f)
    muxer.setOrientationHint(turned)
    val ids = tracks.map { muxer.addTrack(it.format) }
    muxer.start()
    tracks.flatMapIndexed { i, track -> track.samples.map { ids[i] to it } }.sortedBy { it.second.time }.forEach { (id, sample) ->
        muxer.writeSampleData(id, ByteBuffer.wrap(sample.data), MediaCodec.BufferInfo().apply { set(0, sample.data.size, sample.time, sample.flags) })
    }
    muxer.stop()
    muxer.release()
    val name = SECRET_DEVICE.toByteArray()
    file.appendBytes(ByteBuffer.allocate(8 + name.size).putInt(8 + name.size).put("udta".toByteArray()).put(name).array())
}

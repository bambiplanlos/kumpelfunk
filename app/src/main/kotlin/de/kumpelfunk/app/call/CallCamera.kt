package de.kumpelfunk.app.call

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource

/** Woher das eigene Bild kommt. In den Tests ist das keine echte Kamera. */
interface PictureSource {
    /** Kehrt zurück, wenn das erste Bild da ist. Sonst [CallFailedException]. */
    suspend fun open()
    fun switch()

    /** Kehrt erst zurück, wenn die Kamera frei ist. */
    fun close()

    fun interface Factory { fun create(source: VideoSource, onLost: () -> Unit): PictureSource }
}

/** Die Kamera im Videoanruf, beginnt auf der Bildschirmseite. Einmal öffnen, einmal schließen. */
class CallCamera(
    private val context: Context, private val pictures: CallPictures, private val source: VideoSource, private val onLost: () -> Unit,
) : PictureSource {
    private val cameras = Camera2Enumerator(context)
    private val first = CompletableDeferred<Boolean>()
    private val closed = CountDownLatch(1)
    private val closing = AtomicBoolean()
    private var helper: SurfaceTextureHelper? = null
    private var capturer: CameraVideoCapturer? = null
    private var name = ""

    override suspend fun open() {
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) throw CallFailedException("camera permission")
        name = pick(front = true) ?: cameras.deviceNames.firstOrNull() ?: throw CallFailedException("no camera")
        val texture = SurfaceTextureHelper.create("Kamera", pictures.egl.eglBaseContext) ?: throw CallFailedException("no texture")
        helper = texture
        capturer = cameras.createCapturer(name, Events()).also {
            it.initialize(texture, context, source.capturerObserver)
            it.startCapture(WIDTH, HEIGHT, FPS)
        }
        pictures.setFront(cameras.isFrontFacing(name))
        if (withTimeoutOrNull(OPEN_MILLIS) { first.await() } != true) throw CallFailedException("camera")
    }

    private fun pick(front: Boolean) = cameras.deviceNames.firstOrNull { if (front) cameras.isFrontFacing(it) else cameras.isBackFacing(it) }

    override fun switch() {
        // Manche Handys haben hinten mehrere. Gemeint ist immer die andere Seite.
        val other = pick(front = !cameras.isFrontFacing(name)) ?: return
        capturer?.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(front: Boolean) {
                name = other
                pictures.setFront(front)
            }
            override fun onCameraSwitchError(error: String?) = Unit
        }, other)
    }

    override fun close() {
        if (!closing.compareAndSet(false, true)) return
        capturer?.let {
            try {
                it.stopCapture()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            // Erst danach darf ihr Thread enden, sonst bliebe die Kamera belegt.
            closed.await(CLOSE_MILLIS, TimeUnit.MILLISECONDS)
            it.dispose()
        }
        helper?.dispose()
    }

    private inner class Events : CameraVideoCapturer.CameraEventsHandler {
        private fun failed() {
            if (!first.complete(false) && !closing.get()) onLost()
        }
        override fun onCameraError(error: String?) = failed()
        override fun onCameraDisconnected() = failed()
        override fun onCameraFreezed(error: String?) = failed()
        override fun onCameraOpening(name: String?) = Unit
        override fun onFirstFrameAvailable() { first.complete(true) }
        override fun onCameraClosed() { if (closing.get()) closed.countDown() }
    }

    companion object {
        const val WIDTH = 960
        const val HEIGHT = 540
        const val FPS = 24
        private const val OPEN_MILLIS = 5_000L
        private const val CLOSE_MILLIS = 2_000L
    }
}

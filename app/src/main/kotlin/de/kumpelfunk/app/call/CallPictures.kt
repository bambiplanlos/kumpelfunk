package de.kumpelfunk.app.call

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.webrtc.EglBase
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/** Die beiden Bilder eines Anrufs auf dem Weg zum Bildschirm. Ist keiner zu sehen, verfallen sie. */
class CallPictures {
    val egl: EglBase by lazy { EglBase.create() }
    val own = PictureTarget()
    val peer = PictureTarget()

    private val frontState = MutableStateFlow(true)

    /** Die Kamera auf der Bildschirmseite. Ihr Bild zeigt man sich selbst gespiegelt. */
    val front: StateFlow<Boolean> = frontState.asStateFlow()
    fun setFront(value: Boolean) { frontState.value = value }
}

class PictureTarget : VideoSink {
    @Volatile private var sink: VideoSink? = null
    private val count = MutableStateFlow(0)

    /** Zahl der Bilder seit [clear]. 0 heißt: Es gibt noch nichts zu sehen. */
    val frames: StateFlow<Int> = count.asStateFlow()

    fun show(on: VideoSink) { sink = on }

    /** Nur, wer gerade zeigt, kann sich abmelden. Beim Drehen kommt der neue vor dem Ende des alten. */
    fun hide(from: VideoSink) { if (sink === from) sink = null }
    fun clear() { count.value = 0 }

    override fun onFrame(frame: VideoFrame) {
        count.value++
        sink?.onFrame(frame)
    }
}

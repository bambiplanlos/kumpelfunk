package de.kumpelfunk.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import de.kumpelfunk.app.R
import de.kumpelfunk.app.call.CallPictures
import de.kumpelfunk.app.call.PictureTarget
import de.kumpelfunk.core.call.VideoView
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

/** Alles rund ums Bild. [unlocked]: Nur dann ist überhaupt ein Bild zu sehen. [denied]: Die Kamera wurde gerade verweigert. */
class CallVideoControls(
    val view: VideoView, val pictures: CallPictures, val unlocked: Boolean = true, val front: Boolean = true, val denied: Boolean = false,
    val onCamera: (Boolean) -> Unit = {}, val onSwitch: () -> Unit = {}, val onHold: (Boolean) -> Unit = {}, val onUnlock: () -> Unit = {},
) {
    val ownShown get() = unlocked && view.camera
    val peerShown get() = unlocked && view.peerCamera && !view.holding
    val shown get() = ownShown || unlocked && view.peerCamera
}

/** Eines der beiden Bilder. [above] liegt über dem anderen. */
@Composable
fun CallPictureView(pictures: CallPictures, target: PictureTarget, mirrored: Boolean, above: Boolean, modifier: Modifier) = AndroidView(
    factory = { context ->
        SurfaceViewRenderer(context).apply {
            setZOrderMediaOverlay(above)
            // Gilt sonst nur für das Fenster, nicht sicher auch für diese eigene Fläche.
            setSecure(true)
            init(pictures.egl.eglBaseContext, null)
            setScalingType(if (above) RendererCommon.ScalingType.SCALE_ASPECT_FILL else RendererCommon.ScalingType.SCALE_ASPECT_BALANCED)
            setEnableHardwareScaler(true)
            target.show(this)
        }
    },
    modifier = modifier,
    update = { it.setMirror(mirrored) },
    onRelease = {
        target.hide(it)
        it.release()
    },
)

/** Der Bildschirm geht nicht von selbst aus. */
@Composable
fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

/** Vor dem ersten eigenen Bild im Mobilfunk. */
@Composable
fun MobileVideoDialog(onStart: (never: Boolean) -> Unit, onCancel: () -> Unit) {
    var never by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.video_mobile_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.video_mobile_hint))
                Row(
                    Modifier.fillMaxWidth().toggleable(never, role = Role.Checkbox) { never = it }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    Checkbox(never, null)
                    Text(stringResource(R.string.video_mobile_never))
                }
            }
        },
        confirmButton = { TextButton({ onStart(never) }) { Text(stringResource(R.string.call_camera_on)) } },
        dismissButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}

package de.kumpelfunk.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.telecom.CallEndpointCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.R
import de.kumpelfunk.app.call.CallActivity
import de.kumpelfunk.app.call.CallRoute
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.images.decodeForDisplay
import de.kumpelfunk.core.call.CallState
import de.kumpelfunk.core.call.EndReason
import de.kumpelfunk.core.call.VideoView
import de.kumpelfunk.core.content.Content
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val Green = Color(0xFF2E7D32)
private val Red = Color(0xFFC62828)

/** [deviceLocked]: Dann steht hier nur mit Erlaubnis, wer anruft. [denied]: Das Mikrofon wurde gerade verweigert. */
@Composable
fun CallScreen(
    container: AppContainer, deviceLocked: Boolean, denied: Boolean, cameraDenied: Boolean,
    onAccept: (id: String) -> Unit, onCamera: () -> Unit, onUnlock: () -> Unit, onClose: () -> Unit,
) {
    val state by container.calls.state.collectAsStateWithLifecycle()
    var last by remember { mutableStateOf<CallState.Call?>(null) }
    (state as? CallState.Call)?.let { last = it }
    LaunchedEffect(state is CallState.Idle) {
        if (state !is CallState.Idle) return@LaunchedEffect
        // Gerade erst gewählt: Der Anruf beginnt gleich.
        if (last == null) delay(2_000)
        onClose()
    }
    val call = last ?: return
    val shown by produceState<Pair<String?, Bitmap?>>(null to null, call.id, state::class, deviceLocked) {
        value = withContext(Dispatchers.IO) {
            val name = container.callName(call, deviceLocked = deviceLocked)
            name to if (name == null) null else container.store.picture(call.peer)?.let { decodeForDisplay(it, 320) }
        }
    }
    val muted by container.calls.muted.collectAsStateWithLifecycle()
    val off by container.calls.unavailable.collectAsStateWithLifecycle()
    val outputs by container.callRoute.outputs.collectAsStateWithLifecycle()
    val output by container.callRoute.current.collectAsStateWithLifecycle()
    val view by container.calls.video.collectAsStateWithLifecycle()
    val front by container.callPictures.front.collectAsStateWithLifecycle()
    val ask by container.settings.askMobileVideo.collectAsStateWithLifecycle()
    var asked by rememberSaveable(call.id) { mutableStateOf(call.outgoing && call.video && container.mobileVideoAsked) }
    var asking by rememberSaveable(call.id) { mutableStateOf(false) }
    if (asking) MobileVideoDialog(onStart = { never ->
        if (never) container.settings.setAskMobileVideo(false)
        asking = false
        asked = true
        onCamera()
    }, onCancel = { asking = false })
    val video = CallVideoControls(
        view, container.callPictures, !deviceLocked, front, cameraDenied,
        onCamera = { on ->
            if (!on) container.calls.setCamera(false)
            else if (view.mobile && ask && !asked) asking = true
            else onCamera()
        },
        onSwitch = container.calls::switchCamera, onHold = container.calls::setHold, onUnlock = onUnlock,
    )
    CallContent(
        state, call, shown.first, shown.second, muted, off, denied, outputs, output, video,
        { onAccept(call.id) }, { container.calls.hangUp(call.id) }, container.calls::setMuted, container.callRoute::select,
    )
}

/** [call] ist der Anruf, um den es geht, auch wenn [state] schon wieder leer ist. */
@Composable
fun CallContent(
    state: CallState, call: CallState.Call, name: String?, picture: Bitmap?, muted: Boolean, unavailable: Boolean, denied: Boolean,
    outputs: List<CallRoute.Output>, output: CallRoute.Output?, video: CallVideoControls,
    onAccept: () -> Unit, onHangUp: () -> Unit, onMute: (Boolean) -> Unit, onOutput: (CallRoute.Output) -> Unit,
) {
    val running = state is CallState.Call && state !is CallState.Incoming && state !is CallState.Ended
    val filmed = running && video.shown
    if (filmed) KeepScreenOn()
    if (filmed && video.peerShown) CallPictureView(
        video.pictures, video.pictures.peer, mirrored = false, above = false, Modifier.fillMaxSize().testTag("peerPicture"),
    )
    // Über einem Bild muss man die Schrift noch lesen können.
    val shade = if (filmed && video.peerShown) Modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = .7f), RoundedCornerShape(16.dp)).padding(8.dp) else Modifier
    // Bei sehr großer Schrift passt nicht alles hin. Dann rollt es, und kein Knopf ist unerreichbar.
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        // Quer ist wenig Höhe da: eigenes Bild in die Ecke, alle Knöpfe in eine Reihe.
        val wide = maxWidth > maxHeight
        val own: @Composable (Modifier) -> Unit = {
            if (filmed && video.ownShown) CallPictureView(
                video.pictures, video.pictures.own, mirrored = video.front, above = true,
                it.size(if (wide) 144.dp else 96.dp, if (wide) 96.dp else 144.dp).testTag("ownPicture"),
            )
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(if (wide) 8.dp else if (running) 16.dp else 24.dp),
            Arrangement.SpaceBetween, Alignment.CenterHorizontally,
        ) {
            if (!wide) own(Modifier.align(Alignment.End))
            Column(
                (if (filmed) Modifier else Modifier.fillMaxWidth().padding(top = if (wide) 0.dp else 48.dp)).then(shade), Arrangement.spacedBy(if (filmed) 8.dp else 16.dp),
                Alignment.CenterHorizontally,
            ) {
                if (name != null && !(filmed && video.peerShown)) CallPicture(call.peer, name, picture, if (wide) 72.dp else 128.dp)
                Text(
                    name ?: stringResource(if (state is CallState.Incoming) incomingText(call) else R.string.call_ongoing),
                    Modifier.testTag("callName"), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    callStatus(state, unavailable, name == null), Modifier.testTag("callStatus"), textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium,
                )
                if (denied) Text(
                    stringResource(R.string.voice_permission), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.error,
                )
                if (running) videoHint(video)?.let { Text(stringResource(it), Modifier.testTag("videoHint"), textAlign = TextAlign.Center) }
            }
            when (state) {
                is CallState.Incoming -> Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
                    RoundButton(painterResource(R.drawable.ic_call_end), stringResource(R.string.call_decline), Red, onClick = onHangUp)
                    RoundButton(rememberVectorPainter(Icons.Default.Call), stringResource(R.string.call_accept), Green, onClick = onAccept)
                }
                is CallState.Ended, CallState.Idle -> Spacer(Modifier.height(96.dp))
                else -> Column(Modifier.fillMaxWidth().padding(top = 16.dp).then(shade), Arrangement.spacedBy(12.dp)) {
                    if (!wide) Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) { VideoButtons(video) }
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
                        if (wide) VideoButtons(video)
                        RoundButton(
                            painterResource(if (muted) R.drawable.ic_mic_off else R.drawable.ic_mic),
                            stringResource(if (muted) R.string.call_unmute else R.string.call_mute), toggled = muted,
                        ) { onMute(!muted) }
                        OutputButton(outputs, output, onOutput)
                        RoundButton(painterResource(R.drawable.ic_call_end), stringResource(R.string.call_hang_up), Red, onClick = onHangUp)
                    }
                }
            }
        }
        if (wide) own(Modifier.align(Alignment.TopEnd).padding(8.dp))
    }
}

private fun incomingText(call: CallState.Call) = if (call.video) R.string.call_incoming_video else R.string.call_incoming

/** Höchstens ein Hinweis, der wichtigste zuerst. */
private fun videoHint(video: CallVideoControls): Int? = video.view.let {
    when {
        it.support == VideoView.Support.NO -> R.string.call_video_version
        video.denied && !it.camera -> R.string.video_camera_denied
        it.cameraFailed -> R.string.call_camera_failed
        !video.unlocked -> null
        it.held && it.camera -> R.string.call_held
        it.peerCamera && !it.holding && it.mobile && !it.camera -> R.string.call_mobile_receiving
        it.camera && !it.peerCamera && it.support == VideoView.Support.YES -> R.string.call_peer_camera_off
        else -> null
    }
}

@Composable
private fun RowScope.VideoButtons(video: CallVideoControls) {
    val view = video.view
    // Das Gegenüber könnte es nicht sehen, dann steht oben der Hinweis.
    if (view.support == VideoView.Support.NO) return
    if (!video.unlocked) {
        RoundButton(painterResource(R.drawable.ic_videocam), stringResource(R.string.call_unlock), onClick = video.onUnlock)
        return
    }
    RoundButton(
        painterResource(if (view.camera) R.drawable.ic_videocam else R.drawable.ic_videocam_off),
        stringResource(if (view.camera) R.string.call_camera_off else R.string.call_camera_on), toggled = view.camera,
    ) { video.onCamera(!view.camera) }
    if (view.camera) RoundButton(painterResource(R.drawable.ic_switch_camera), stringResource(R.string.call_camera_switch), onClick = video.onSwitch)
    if (view.peerCamera) RoundButton(
        if (view.holding) rememberVectorPainter(Icons.Default.PlayArrow) else painterResource(R.drawable.ic_pause),
        stringResource(if (view.holding) R.string.call_resume else R.string.call_hold), toggled = view.holding,
    ) { video.onHold(!view.holding) }
}

@Composable
private fun CallPicture(peer: String, name: String, picture: Bitmap?, size: Dp) {
    val pictures = remember(peer, picture) {
        Pictures(if (picture == null) emptyMap() else mapOf(peer to 1L), LruCache<String, Bitmap>(1).apply { picture?.let { put("$peer/1", it) } }) { null }
    }
    CompositionLocalProvider(LocalPictures provides pictures) { Avatar(name, size, user = peer) }
}

@Composable
private fun callStatus(state: CallState, off: Boolean, anonymous: Boolean): String {
    return when (state) {
        is CallState.Calling -> stringResource(if (state.ringing) R.string.call_ringing else R.string.call_connecting)
        is CallState.Incoming -> if (anonymous) "" else stringResource(incomingText(state))
        is CallState.Connecting -> stringResource(R.string.call_connecting)
        is CallState.Active -> {
            var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
            LaunchedEffect(state.since) {
                while (true) {
                    now = android.os.SystemClock.elapsedRealtime()
                    delay(500)
                }
            }
            if (state.lostAt != null) stringResource(R.string.call_reconnecting) else duration(((now - state.since) / 1000).toInt())
        }
        is CallState.Ended -> when {
            state.reason == EndReason.FAILED && off -> stringResource(R.string.call_unavailable)
            state.seconds != null && state.reason == EndReason.FAILED -> stringResource(R.string.call_lost)
            state.reason == EndReason.FAILED -> stringResource(R.string.call_failed)
            state.reason == EndReason.BUSY -> stringResource(R.string.call_busy)
            state.reason == EndReason.DECLINED -> stringResource(R.string.call_declined)
            state.reason == EndReason.MISSED -> stringResource(if (state.rang) R.string.call_no_answer else R.string.call_never_rang)
            else -> stringResource(R.string.call_ended)
        }
        CallState.Idle -> stringResource(R.string.call_ended)
    }
}

fun duration(seconds: Int): String =
    if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)

/** Mit Kopfhörer oder Freisprechanlage gibt es mehr als zwei Wege, dann fragt eine Liste. */
@Composable
private fun RowScope.OutputButton(outputs: List<CallRoute.Output>, current: CallRoute.Output?, onSelect: (CallRoute.Output) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val loud = current?.type == CallEndpointCompat.TYPE_SPEAKER
    Row(Modifier.weight(1f)) {
        RoundButton(painterResource(R.drawable.ic_speaker), stringResource(R.string.call_speaker), toggled = loud, enabled = outputs.size > 1) {
            if (outputs.size > 2) choosing = true
            else outputs.firstOrNull { it.type != current?.type }?.let(onSelect)
        }
        DropdownMenu(choosing, { choosing = false }) {
            for (output in outputs) DropdownMenuItem({ Text(outputName(output)) }, {
                choosing = false
                onSelect(output)
            })
        }
    }
}

@Composable
private fun outputName(output: CallRoute.Output) = when (output.type) {
    CallEndpointCompat.TYPE_EARPIECE -> stringResource(R.string.call_earpiece)
    CallEndpointCompat.TYPE_SPEAKER -> stringResource(R.string.call_speaker)
    CallEndpointCompat.TYPE_WIRED_HEADSET -> stringResource(R.string.call_headset)
    else -> output.name.ifEmpty { stringResource(R.string.call_bluetooth) }
}

@Composable
private fun RowScope.RoundButton(
    icon: Painter, label: String, color: Color? = null, toggled: Boolean = false, enabled: Boolean = true, onClick: () -> Unit,
) = Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val scheme = MaterialTheme.colorScheme
    FilledIconButton(
        onClick, Modifier.size(72.dp), enabled = enabled,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = color ?: if (toggled) scheme.primary else scheme.surfaceVariant,
            contentColor = if (color != null) Color.White else if (toggled) scheme.onPrimary else scheme.onSurfaceVariant,
        ),
    ) { Icon(icon, label, Modifier.size(32.dp)) }
    Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium)
}

/** Führt während eines Anrufs zurück zum Gespräch. */
@Composable
fun CallBanner(container: AppContainer) {
    val state by container.calls.state.collectAsStateWithLifecycle()
    if (state !is CallState.Call || state is CallState.Ended) return
    val context = LocalContext.current
    Text(
        stringResource((state as? CallState.Incoming)?.let(::incomingText) ?: R.string.call_return),
        Modifier.fillMaxWidth().background(Green).clickable { context.startActivity(CallActivity.intent(context)) }
            .statusBarsPadding().padding(12.dp).testTag("callBanner"),
        color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge,
    )
}

/** Der Eintrag im Chat. */
fun callNotice(context: Context, outgoing: Boolean, notice: Content.CallNotice): String {
    fun text(voice: Int, video: Int, vararg values: Any) = context.getString(if (notice.video) video else voice, *values)
    return when {
        notice.seconds != null -> text(R.string.call_note_spoken, R.string.call_video_note_spoken, duration(notice.seconds!!))
        notice.reason == EndReason.MISSED && outgoing -> text(R.string.call_note_no_answer, R.string.call_video_note_no_answer)
        notice.reason == EndReason.MISSED -> text(R.string.call_note_missed, R.string.call_video_note_missed)
        notice.reason == EndReason.DECLINED -> text(R.string.call_note_declined, R.string.call_video_note_declined)
        notice.reason == EndReason.BUSY -> text(R.string.call_note_busy, R.string.call_video_note_busy)
        notice.reason == EndReason.HANGUP && outgoing -> text(R.string.call_note_cancelled, R.string.call_video_note_cancelled)
        else -> text(R.string.call_note_failed, R.string.call_video_note_failed)
    }
}

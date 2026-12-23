package de.kumpelfunk.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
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
import de.kumpelfunk.core.content.Content
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val Green = Color(0xFF2E7D32)
private val Red = Color(0xFFC62828)

/** [deviceLocked]: Dann steht hier nur mit Erlaubnis, wer anruft. [denied]: Das Mikrofon wurde gerade verweigert. */
@Composable
fun CallScreen(container: AppContainer, deviceLocked: Boolean, denied: Boolean, onAccept: (id: String) -> Unit, onClose: () -> Unit) {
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
    CallContent(
        state, call, shown.first, shown.second, muted, off, denied, outputs, output,
        { onAccept(call.id) }, { container.calls.hangUp(call.id) }, container.calls::setMuted, container.callRoute::select,
    )
}

/** [call] ist der Anruf, um den es geht, auch wenn [state] schon wieder leer ist. */
@Composable
fun CallContent(
    state: CallState, call: CallState.Call, name: String?, picture: Bitmap?, muted: Boolean, unavailable: Boolean, denied: Boolean,
    outputs: List<CallRoute.Output>, output: CallRoute.Output?,
    onAccept: () -> Unit, onHangUp: () -> Unit, onMute: (Boolean) -> Unit, onOutput: (CallRoute.Output) -> Unit,
) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), Arrangement.SpaceBetween, Alignment.CenterHorizontally,
    ) {
        Column(Modifier.fillMaxWidth().padding(top = 48.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
            if (name != null) CallPicture(call.peer, name, picture)
            Text(
                name ?: stringResource(if (state is CallState.Incoming) R.string.call_incoming else R.string.call_ongoing),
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
        }
        when (state) {
            is CallState.Incoming -> Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
                RoundButton(painterResource(R.drawable.ic_call_end), stringResource(R.string.call_decline), Red, onClick = onHangUp)
                RoundButton(rememberVectorPainter(Icons.Default.Call), stringResource(R.string.call_accept), Green, onClick = onAccept)
            }
            is CallState.Ended, CallState.Idle -> Spacer(Modifier.height(96.dp))
            else -> Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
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

@Composable
private fun CallPicture(peer: String, name: String, picture: Bitmap?) {
    val pictures = remember(peer, picture) {
        Pictures(if (picture == null) emptyMap() else mapOf(peer to 1L), LruCache<String, Bitmap>(1).apply { picture?.let { put("$peer/1", it) } }) { null }
    }
    CompositionLocalProvider(LocalPictures provides pictures) { Avatar(name, 128.dp, user = peer) }
}

@Composable
private fun callStatus(state: CallState, off: Boolean, anonymous: Boolean): String {
    return when (state) {
        is CallState.Calling -> stringResource(if (state.ringing) R.string.call_ringing else R.string.call_connecting)
        is CallState.Incoming -> if (anonymous) "" else stringResource(R.string.call_incoming)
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
private fun OutputButton(outputs: List<CallRoute.Output>, current: CallRoute.Output?, onSelect: (CallRoute.Output) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val loud = current?.type == CallEndpointCompat.TYPE_SPEAKER
    Box {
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
private fun RoundButton(
    icon: Painter, label: String, color: Color? = null, toggled: Boolean = false, enabled: Boolean = true, onClick: () -> Unit,
) = Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val scheme = MaterialTheme.colorScheme
    FilledIconButton(
        onClick, Modifier.size(72.dp), enabled = enabled,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = color ?: if (toggled) scheme.primary else scheme.surfaceVariant,
            contentColor = if (color != null) Color.White else if (toggled) scheme.onPrimary else scheme.onSurfaceVariant,
        ),
    ) { Icon(icon, label, Modifier.size(32.dp)) }
    Text(label, style = MaterialTheme.typography.labelMedium)
}

/** Führt während eines Anrufs zurück zum Gespräch. */
@Composable
fun CallBanner(container: AppContainer) {
    val state by container.calls.state.collectAsStateWithLifecycle()
    if (state !is CallState.Call || state is CallState.Ended) return
    val context = LocalContext.current
    Text(
        stringResource(if (state is CallState.Incoming) R.string.call_incoming else R.string.call_return),
        Modifier.fillMaxWidth().background(Green).clickable { context.startActivity(CallActivity.intent(context)) }
            .statusBarsPadding().padding(12.dp).testTag("callBanner"),
        color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge,
    )
}

/** Der Eintrag im Chat. */
fun callNotice(context: Context, outgoing: Boolean, notice: Content.CallNotice): String = when {
    notice.seconds != null -> context.getString(R.string.call_note_spoken, duration(notice.seconds!!))
    notice.reason == EndReason.MISSED -> context.getString(if (outgoing) R.string.call_note_no_answer else R.string.call_note_missed)
    notice.reason == EndReason.DECLINED -> context.getString(R.string.call_note_declined)
    notice.reason == EndReason.BUSY -> context.getString(R.string.call_note_busy)
    notice.reason == EndReason.HANGUP && outgoing -> context.getString(R.string.call_note_cancelled)
    else -> context.getString(R.string.call_note_failed)
}

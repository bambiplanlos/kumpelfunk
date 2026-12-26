package de.kumpelfunk.app.ui

import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.Orientation
import de.kumpelfunk.app.data.VoiceSpeed
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Slider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.material3.LocalContentColor
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.audio.DeviceMicrophone
import de.kumpelfunk.app.audio.Microphone
import de.kumpelfunk.app.audio.RecorderViewModel
import de.kumpelfunk.app.audio.VoicePlayer
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.StoredMessage
import kotlinx.coroutines.delay

/** null steht für das echte Mikrofon mit Berechtigungsfrage. In Tests austauschbar. */
val LocalMicrophone = staticCompositionLocalOf<Microphone?> { null }

@Composable
fun recorderFor(username: String): RecorderViewModel {
    val context = LocalContext.current.applicationContext
    val microphone = LocalMicrophone.current
    return viewModel(key = "voice/$username") { RecorderViewModel(microphone ?: DeviceMicrophone(context)) }
}

/** Fragt beim ersten Mal nach dem Mikrofon und beginnt dann. */
@Composable
fun MicrophoneButton(recorder: RecorderViewModel) {
    val context = LocalContext.current
    val fake = LocalMicrophone.current != null
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) recorder.start() else recorder.showError(R.string.voice_permission)
    }
    FilledIconButton({
        if (fake || mayRecord(context)) recorder.start() else permission.launch(Manifest.permission.RECORD_AUDIO)
    }) { Icon(painterResource(R.drawable.ic_mic), stringResource(R.string.voice_record)) }
}

private fun mayRecord(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/** Ersetzt die Eingabezeile, solange eine Aufnahme läuft oder auf das Senden wartet. */
@Composable
fun RecordingBar(recorder: RecorderViewModel, state: RecorderViewModel.State, onSend: () -> Unit) {
    val active = state as? RecorderViewModel.State.Active
    val elapsed by produceState(0L, active) {
        while (active != null) {
            value = SystemClock.elapsedRealtime() - active.since
            delay(200)
        }
    }
    val ready = state as? RecorderViewModel.State.Ready
    val time = durationText(ready?.recording?.durationMillis ?: elapsed.toInt())
    ready?.error?.let {
        Text(stringResource(it), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
    }
    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ recorder.discard() }) { Icon(Icons.Default.Delete, stringResource(R.string.voice_discard)) }
        Text(
            stringResource(if (active != null) R.string.voice_recording else R.string.voice_ready, time),
            Modifier.weight(1f).padding(horizontal = 8.dp),
            color = if (active != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        if (active != null) IconButton({ recorder.stop() }) {
            Icon(painterResource(R.drawable.ic_stop), stringResource(R.string.voice_stop))
        }
        FilledIconButton(onSend) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.message_send)) }
    }
}

/** Woran der Abspieler die Nachricht erkennt. */
fun voiceKey(message: StoredMessage) = "${message.chat}|${message.outgoing}|${message.id}"

/** Ob unter dieser Sprachnachricht gerade ein Fehler steht. Ändert sich nicht mit jedem Schritt der Wiedergabe. */
@Composable
fun voiceFailed(player: VoicePlayer, message: StoredMessage): Boolean {
    val state = player.state.collectAsStateWithLifecycle()
    val key = voiceKey(message)
    val failed by remember(key) { derivedStateOf { state.value.key == key && state.value.error != null } }
    return failed
}

/** [bubble] ist die deckende Farbe der Sprechblase. */
@Composable
fun VoiceMessage(container: AppContainer, player: VoicePlayer, message: StoredMessage, content: Content.Voice, bubble: Color) {
    val state by player.state.collectAsStateWithLifecycle()
    val key = voiceKey(message)
    val current = state.takeIf { it.key == key }
    val playing = current?.playing == true
    // Die Dauer kommt vom Absender und kann Unsinn sein.
    val claimed = content.durationMillis.coerceIn(1, RecorderViewModel.MAX_MILLIS.toInt())
    val duration = current?.durationMillis?.takeIf { it > 0 } ?: claimed
    var dragged by remember(key) { mutableStateOf<Float?>(null) }
    val position = dragged?.let { (it * duration).toInt() } ?: (current?.positionMillis ?: 0).coerceIn(0, duration)
    val speed by container.settings.voiceSpeed.collectAsStateWithLifecycle()
    SideEffect { player.speed = speed.factor }
    val load: suspend () -> ByteArray = { container.loadAttachment(message) }
    val seek = {
        dragged?.let { player.seek(key, it, claimed, load) }
        dragged = null
    }
    var barWidth by remember { mutableIntStateOf(1) }
    Row(
        // Am Anfang liegt der Punkt gleich neben dem Knopf. Wer ihn knapp verfehlt, soll trotzdem spulen und nicht antworten.
        Modifier.width(276.dp).draggable(
            rememberDraggableState { dragged = ((dragged ?: (position.toFloat() / duration)) + it / barWidth).coerceIn(0f, 1f) },
            Orientation.Horizontal, onDragStopped = { seek() }, reverseDirection = LocalLayoutDirection.current == LayoutDirection.Rtl,
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton({ player.toggle(key, load) }) {
            if (playing) Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.voice_pause), Modifier.haloBacking(4.dp))
            else Icon(Icons.Default.PlayArrow, stringResource(R.string.voice_play), Modifier.haloBacking(4.dp))
        }
        SeekBar(
            position.toFloat() / duration, "${durationText(position)} / ${durationText(duration)}", Modifier.weight(1f).onSizeChanged { barWidth = it.width.coerceAtLeast(1) },
            onMove = { dragged = it },
            onDone = seek,
        )
        Text(
            durationText(if (position > 0) position else duration), Modifier.padding(start = 8.dp).halo(),
            style = MaterialTheme.typography.labelMedium,
        )
        SpeedButton(speed, bubble) { container.settings.setVoiceSpeed(speed.next()) }
    }
    current?.error?.let {
        Text(
            stringResource(it), color = if (message.outgoing) styleColors().errorOnOutgoing else MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** Antippen oder ziehen spult. Schlank gezeichnet, aber so hoch wie ein Finger. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(value: Float, time: String, modifier: Modifier, onMove: (Float) -> Unit, onDone: () -> Unit) {
    val ink = LocalContentColor.current
    val label = stringResource(R.string.voice_position)
    Slider(
        value.coerceIn(0f, 1f), onMove,
        modifier.testTag("voice/seek").semantics {
            contentDescription = label
            stateDescription = time
        },
        onValueChangeFinished = onDone,
        thumb = { Box(Modifier.haloBacking(3.dp).size(14.dp).background(ink, CircleShape)) },
        track = { state ->
            Canvas(Modifier.haloBacking(4.dp).fillMaxWidth().height(4.dp)) {
                val y = size.height / 2
                val mirrored = layoutDirection == LayoutDirection.Rtl
                fun x(part: Float) = size.width * if (mirrored) 1 - part else part
                drawLine(ink.copy(alpha = .3f), Offset(x(0f), y), Offset(x(1f), y), size.height, StrokeCap.Round)
                if (state.value > 0f) drawLine(ink, Offset(x(0f), y), Offset(x(state.value), y), size.height, StrokeCap.Round)
            }
        },
    )
}

@Composable
private fun SpeedButton(speed: VoiceSpeed, bubble: Color, onClick: () -> Unit) {
    val name = stringResource(
        when (speed) {
            VoiceSpeed.NORMAL -> R.string.voice_speed_1
            VoiceSpeed.FAST -> R.string.voice_speed_15
            VoiceSpeed.DOUBLE -> R.string.voice_speed_2
        },
    )
    val label = stringResource(R.string.voice_speed, name)
    Box(
        Modifier.padding(start = 4.dp).testTag("voice/speed").minimumInteractiveComponentSize()
            .clip(CircleShape).background(buttonInBubble(LocalContentColor.current, bubble))
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp, vertical = 4.dp)
            .clearAndSetSemantics { contentDescription = label },
    ) { Text(name, style = MaterialTheme.typography.labelMedium, maxLines = 1) }
}

/** Angefangene Sekunden zählen mit, damit eine kurze Nachricht nicht „0:00“ dauert. */
fun durationText(millis: Int): String {
    val seconds = (millis + 999) / 1000
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

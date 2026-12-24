package de.kumpelfunk.app.ui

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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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

@Composable
fun VoiceMessage(container: AppContainer, player: VoicePlayer, message: StoredMessage, content: Content.Voice) {
    val state by player.state.collectAsStateWithLifecycle()
    val key = "${message.chat}|${message.outgoing}|${message.id}"
    val current = state.takeIf { it.key == key }
    val playing = current?.playing == true
    // Die Dauer kommt vom Absender und kann Unsinn sein.
    val duration = content.durationMillis.coerceIn(1, RecorderViewModel.MAX_MILLIS.toInt())
    val position = (current?.positionMillis ?: 0).coerceIn(0, duration)
    Row(Modifier.width(240.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ player.toggle(key) { container.client.loadAttachment(message) } }) {
            if (playing) Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.voice_pause))
            else Icon(Icons.Default.PlayArrow, stringResource(R.string.voice_play))
        }
        LinearProgressIndicator(
            { position.toFloat() / duration }, Modifier.weight(1f), color = LocalContentColor.current,
            trackColor = LocalContentColor.current.copy(alpha = .3f),
        )
        Text(
            durationText(if (position > 0) position else duration), Modifier.padding(start = 8.dp),
            style = MaterialTheme.typography.labelMedium,
        )
    }
    current?.error?.let {
        Text(
            stringResource(it), color = if (message.outgoing) styleColors().errorOnOutgoing else MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** Angefangene Sekunden zählen mit, damit eine kurze Nachricht nicht „0:00“ dauert. */
fun durationText(millis: Int): String {
    val seconds = (millis + 999) / 1000
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

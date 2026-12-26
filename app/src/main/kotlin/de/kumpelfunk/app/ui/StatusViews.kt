package de.kumpelfunk.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.ChatPreview
import de.kumpelfunk.app.data.mayShowStatus
import de.kumpelfunk.core.status.OwnStatus
import de.kumpelfunk.core.status.SeenStatus
import de.kumpelfunk.core.status.StatusKind
import de.kumpelfunk.core.store.Contact
import kotlinx.coroutines.delay

// --- Status anderer ---

internal fun statusFor(contact: Contact?, statuses: Map<String, SeenStatus>): SeenStatus? =
    contact?.takeIf(::mayShowStatus)?.let { statuses[it.username] }

internal fun statusFor(chat: ChatPreview, statuses: Map<String, SeenStatus>): SeenStatus? =
    if (chat.showsStatus) statuses[chat.username] else null

internal fun statusLabel(status: SeenStatus): Int = when (status.kind) {
    StatusKind.ONLINE -> R.string.status_online
    StatusKind.LAST_SEEN -> if (status.hours < 1) R.string.status_last_seen_recently else R.string.status_last_seen
    StatusKind.AWAY -> R.string.status_seen_away
    StatusKind.QUIET -> R.string.status_seen_quiet
}

/** Wann ein Status abläuft, entscheidet der Client. */
@Composable
fun statusText(status: SeenStatus?): String? = status?.let {
    val label = statusLabel(it)
    // Nur dieser Text hat eine Zahl.
    if (label == R.string.status_last_seen) stringResource(label, it.hours) else stringResource(label)
}

/** Volle Scheibe, Ring oder Scheibe mit Balken. Die Form allein muss reichen, die Farbe kommt nur dazu. */
internal enum class StatusMark { FULL, RING, BAR }

/** „Zuletzt online“ steht nur im Chat. */
internal fun statusMark(kind: StatusKind): StatusMark? = when (kind) {
    StatusKind.ONLINE -> StatusMark.FULL
    StatusKind.AWAY -> StatusMark.RING
    StatusKind.QUIET -> StatusMark.BAR
    StatusKind.LAST_SEEN -> null
}

internal fun markColor(mark: StatusMark, dark: Boolean): Color = when (mark) {
    StatusMark.FULL -> if (dark) Color(0xFF81C784) else Color(0xFF2E7D32)
    StatusMark.RING -> if (dark) Color(0xFFFFB74D) else Color(0xFF8A5000)
    StatusMark.BAR -> if (dark) Color(0xFFF2B8B5) else Color(0xFFB3261E)
}

/** Sitzt am Bild und hat einen Rand in der Farbe des Grundes, damit er sich von jedem Bild abhebt. */
@Composable
fun StatusDot(status: SeenStatus, modifier: Modifier = Modifier) {
    val mark = statusMark(status.kind) ?: return
    val text = statusText(status) ?: return
    val ground = MaterialTheme.colorScheme.surface
    val color = markColor(mark, !MaterialTheme.colorScheme.isLight())
    Canvas(modifier.size(17.dp).semantics { contentDescription = text }) {
        drawCircle(ground)
        val radius = size.minDimension / 2 - 2.dp.toPx()
        val line = 3.dp.toPx()
        if (mark == StatusMark.RING) drawCircle(color, radius - line / 2, style = Stroke(line)) else drawCircle(color, radius)
        if (mark == StatusMark.BAR) {
            val bar = Size(radius * 1.2f, line)
            drawRoundRect(ground, Offset(center.x - bar.width / 2, center.y - bar.height / 2), bar, CornerRadius(line / 2))
        }
    }
}

// --- eigener Status ---

/** Ob „Nicht stören“ gerade gilt. Endet zur gewählten Zeit von selbst. */
@Composable
internal fun quietNow(container: AppContainer): Boolean {
    val until by container.settings.quietUntil.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val quiet by produceState(container.settings.isQuiet(), until, lifecycle) {
        // Beim Zurückkommen sofort neu prüfen, denn im Tiefschlaf des Handys bleibt delay() stehen.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            do {
                value = container.settings.isQuiet()
                delay(1_000)
            } while (value)
        }
    }
    return quiet && until != 0L
}

@Composable
internal fun StatusSettings(container: AppContainer) {
    val settings = container.settings
    val task = viewModel<TaskViewModel>(key = "statusSharing")
    val state by task.state.collectAsStateWithLifecycle()
    val sharing by remember { container.store.observeStatusSharing() }.collectAsStateWithLifecycle(null)
    val own by settings.ownStatus.collectAsStateWithLifecycle()
    val until by settings.quietUntil.collectAsStateWithLifecycle()
    val quiet = quietNow(container)
    var asking by rememberSaveable { mutableStateOf(false) }

    Group {
        SwitchRow(R.string.status_share, R.string.status_share_hint, "statusShare", sharing == true, sharing != null && !state.busy) { on ->
            task.start { container.client.setStatusSharing(on); "" }
        }
        state.error?.let { Text(stringResource(it), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
    }
    Group(stringResource(R.string.status_own)) {
        Column(Modifier.selectableGroup().padding(vertical = 6.dp)) {
            StatusChoice("status/AUTO", R.string.status_auto, stringResource(R.string.status_auto_hint), !quiet && own == OwnStatus.AUTO) {
                settings.setOwnStatus(OwnStatus.AUTO)
            }
            StatusChoice("status/AWAY", R.string.status_away, stringResource(R.string.status_away_hint), !quiet && own == OwnStatus.AWAY) {
                settings.setOwnStatus(OwnStatus.AWAY)
            }
            val later = stringResource(if (own == OwnStatus.AWAY) R.string.status_away else R.string.status_auto)
            val hint = when {
                !quiet -> stringResource(R.string.status_quiet_hint)
                until == Long.MAX_VALUE -> stringResource(R.string.status_quiet_forever, later)
                else -> stringResource(R.string.status_quiet_until, clockText(LocalContext.current, until), later)
            }
            StatusChoice("status/QUIET", R.string.status_quiet, hint, quiet) { asking = true }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (sharing == false) Note(stringResource(R.string.status_not_shared))
        Note(stringResource(R.string.status_limits))
    }
    if (asking) QuietDialog({ asking = false }) {
        settings.setQuietUntil(it)
        asking = false
    }
}

@Composable
private fun StatusChoice(tag: String, title: Int, hint: String, selected: Boolean, onSelect: () -> Unit) = Row(
    Modifier.fillMaxWidth().testTag(tag).selectable(selected, role = Role.RadioButton, onClick = onSelect)
        .padding(horizontal = 16.dp, vertical = 10.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    RadioButton(selected, onClick = null)
    Column(Modifier.weight(1f)) {
        Text(stringResource(title))
        Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** [onChosen] bekommt das Ende. Ein Tipp genügt, gerollt wird bei großer Schrift. */
@Composable
private fun QuietDialog(onDismiss: () -> Unit, onChosen: (Long) -> Unit) = AlertDialog(
    onDismissRequest = onDismiss, title = { Text(stringResource(R.string.status_quiet_how_long)) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            for ((hours, label) in listOf(1 to R.string.status_quiet_hour, 8 to R.string.status_quiet_hours, null to R.string.status_quiet_open)) {
                TextButton(
                    { onChosen(if (hours == null) Long.MAX_VALUE else System.currentTimeMillis() + hours * 3_600_000L) },
                    Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stringResource(label), Modifier.fillMaxWidth()) }
            }
        }
    },
    confirmButton = {}, dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
)

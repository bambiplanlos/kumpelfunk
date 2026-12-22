package de.kumpelfunk.app.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import de.kumpelfunk.app.R

private const val DAY = 86_400
private val TIMERS = listOf(null, DAY, 7 * DAY, 28 * DAY)

fun timerLabel(context: Context, seconds: Int?): String = when (seconds) {
    null -> context.getString(R.string.timer_off)
    DAY -> context.getString(R.string.timer_day)
    7 * DAY -> context.getString(R.string.timer_week)
    // Aufgerundet. Andere Werte kämen nur aus einer neueren App-Version.
    else -> if (seconds % (7 * DAY) == 0) context.getString(R.string.timer_weeks, seconds / (7 * DAY))
    else context.getString(R.string.timer_days, (seconds - 1) / DAY + 1)
}

/** Der Hinweis im Chat, wenn jemand die Zeit geändert hat. */
fun timerNotice(context: Context, name: String, outgoing: Boolean, seconds: Int?): String = when {
    seconds == null && outgoing -> context.getString(R.string.timer_notice_own_off)
    seconds == null -> context.getString(R.string.timer_notice_off, name)
    outgoing -> context.getString(R.string.timer_notice_own, timerLabel(context, seconds))
    else -> context.getString(R.string.timer_notice, name, timerLabel(context, seconds))
}

@Composable
fun TimerDialog(current: Int?, onDismiss: () -> Unit, onSelect: (Int?) -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.timer_title)) },
        text = {
            Column {
                Text(stringResource(R.string.timer_explain), Modifier.padding(bottom = 8.dp))
                for (seconds in TIMERS) {
                    Row(
                        Modifier.fillMaxWidth().selectable(seconds == current, role = Role.RadioButton) {
                            onDismiss()
                            onSelect(seconds)
                        }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(seconds == current, onClick = null)
                        Text(timerLabel(context, seconds), Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

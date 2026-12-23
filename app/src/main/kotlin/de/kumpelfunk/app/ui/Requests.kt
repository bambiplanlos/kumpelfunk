package de.kumpelfunk.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.title

/** Jemand Unbekanntes möchte schreiben. Vor dem Annehmen ist weder Nachricht noch Bild zu sehen. */
@Composable
fun RequestCard(container: AppContainer, contact: Contact, onDeclined: () -> Unit = {}) {
    val username = contact.username
    val task = viewModel<TaskViewModel>(key = "request/$username")
    val state by task.state.collectAsStateWithLifecycle()
    var noMail by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).testTag("request/$username")) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(username, 40.dp)
                Text(stringResource(R.string.request_text, contact.title), style = MaterialTheme.typography.titleMedium)
            }
            Text(
                stringResource(R.string.request_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            if (noMail) Text(stringResource(R.string.report_no_mail, CONTACT_MAIL))
            Row(Modifier.align(Alignment.End), Arrangement.spacedBy(4.dp)) {
                TextButton({
                    try {
                        context.startActivity(Intent(Intent.ACTION_SENDTO, reportUri(contact.title, username, container.store.username().orEmpty())))
                    } catch (_: ActivityNotFoundException) {
                        noMail = true
                    }
                }) { Text(stringResource(R.string.request_report)) }
                TextButton({ task.start { container.declineRequest(username); onDeclined(); "" } }, enabled = !state.busy) {
                    Text(stringResource(R.string.group_decline))
                }
                Button({ task.start { container.acceptRequest(username); "" } }, enabled = !state.busy) {
                    Text(stringResource(R.string.request_accept))
                }
            }
        }
    }
}

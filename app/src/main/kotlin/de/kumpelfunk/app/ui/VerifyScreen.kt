package de.kumpelfunk.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.crypto.ContactCode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerifyScreen(container: AppContainer, username: String, onBack: () -> Unit) {
    val contact by remember(username) { container.store.observeContact(username) }.collectAsStateWithLifecycle(null)
    val title = displayName(username)
    val task = viewModel<TaskViewModel>(key = "verify/$username")
    val state by task.state.collectAsStateWithLifecycle()
    val context = LocalContext.current.applicationContext
    val scan = LocalQrScanner.current { result ->
        container.door.onPicked()
        when (result) {
            ScanResult.Cancelled -> Unit
            ScanResult.CameraDenied -> task.start { context.getString(R.string.scan_no_camera) }
            is ScanResult.Code -> task.start {
                val (name, key) = ContactCode.decode(result.text)
                    ?: return@start context.getString(R.string.scan_not_kumpelfunk)
                if (name != username) return@start context.getString(R.string.scan_other_user, title)
                if (container.client.verifyScan(username, key)) "" else context.getString(R.string.verify_mismatch, title)
            }
        }
    }

    Scaffold(topBar = {
        TopAppBar({ Text(stringResource(R.string.verify_title, title)) }, navigationIcon = { BackButton(onBack) })
    }) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(24.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val verified = contact?.verified == true
            Text(
                stringResource(if (verified) R.string.verify_done else R.string.verify_open, title),
                style = MaterialTheme.typography.titleMedium,
                color = if (verified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            Text(stringResource(R.string.verify_explain, title))
            OwnCode(container)
            val message = state.error?.let { stringResource(it) } ?: state.result.orEmpty()
            if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
            Button({ container.door.onPick(); scan() }, Modifier.fillMaxWidth(), enabled = !state.busy) {
                Text(stringResource(R.string.verify_scan, title))
            }
        }
    }
}

/** Erscheint im Chat, solange der neue Schlüssel nicht bestätigt ist. */
@Composable
fun KeyChangeCard(container: AppContainer, username: String, onVerify: () -> Unit) {
    val task = viewModel<TaskViewModel>(key = "confirm/$username")
    val state by task.state.collectAsStateWithLifecycle()
    KeyCard(stringResource(R.string.key_changed, displayName(username)), state.error?.let { stringResource(it) }) {
        TextButton({ task.start { container.client.confirmNewKey(username); "" } }, enabled = !state.busy) {
            Text(stringResource(R.string.key_send_anyway))
        }
        Button(onVerify) { Text(stringResource(R.string.key_verify_again)) }
    }
}

/** Alles, was an einem Schlüssel zu klären ist. [more] steht als eigener Absatz darunter. */
@Composable
fun KeyCard(text: String, more: String? = null, buttons: @Composable RowScope.() -> Unit) = Card(
    Modifier.fillMaxWidth().padding(12.dp),
    colors = CardDefaults.cardColors(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer),
) {
    Column(Modifier.padding(16.dp)) {
        Text(text)
        if (more != null) Text(more, Modifier.padding(top = 8.dp))
        Row(Modifier.align(Alignment.End), content = buttons)
    }
}

/** Schmaler Hinweis im Chat, der beim Antippen weiterführt. */
@Composable
fun KeyStrip(text: String, onClick: () -> Unit) = Text(
    text,
    Modifier.fillMaxWidth().clickable(onClick = onClick).background(MaterialTheme.colorScheme.errorContainer)
        .padding(horizontal = 16.dp, vertical = 8.dp),
    color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium,
)

package de.kumpelfunk.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.BuildConfig
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.store.MAX_NICKNAME
import de.kumpelfunk.core.store.cleanNickname
import androidx.compose.material3.OutlinedButton

internal val plainInput = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false)

@Composable
fun RegisterScreen(container: AppContainer, onRestore: () -> Unit, onDone: () -> Unit) {
    val task = viewModel<TaskViewModel>(key = "register")
    val state by task.state.collectAsStateWithLifecycle()
    var invite by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var server by rememberSaveable { mutableStateOf(container.settings.serverUrl) }
    var advanced by rememberSaveable { mutableStateOf(server.isEmpty()) }
    LaunchedEffect(state.result) {
        if (state.result != null) {
            task.reset()
            onDone()
        }
    }

    val ready = invite.isNotBlank() && cleanNickname(name) != null &&
        (server == BuildConfig.DEFAULT_SERVER || server.trim().startsWith("https://"))
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text(stringResource(R.string.register_title), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.register_intro))
        OutlinedTextField(
            invite, { invite = it }, Modifier.fillMaxWidth().testTag("invite"),
            label = { Text(stringResource(R.string.register_invite)) }, singleLine = true, keyboardOptions = plainInput,
        )
        OutlinedTextField(
            name, { name = it.take(MAX_NICKNAME) }, Modifier.fillMaxWidth().testTag("name"),
            label = { Text(stringResource(R.string.register_name)) }, singleLine = true,
            supportingText = { Text(stringResource(R.string.register_name_hint)) },
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.Words, autoCorrectEnabled = false),
        )
        if (!BuildConfig.DEBUG) {
            // In der Store-Version steht der Server fest.
        } else if (advanced) {
            OutlinedTextField(
                server, { server = it }, Modifier.fillMaxWidth().testTag("server"),
                label = { Text(stringResource(R.string.register_server)) }, singleLine = true,
                keyboardOptions = plainInput.copy(keyboardType = KeyboardType.Uri),
            )
        } else {
            TextButton({ advanced = true }) { Text(stringResource(R.string.register_advanced)) }
        }
        state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        Button(
            onClick = {
                task.start {
                    container.settings.serverUrl = server
                    container.client.signUp(invite, name)
                    "ok"
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = ready && !state.busy,
        ) { Text(stringResource(R.string.register_submit)) }
        Text(
            stringResource(R.string.register_backup_note),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton(onRestore, Modifier.fillMaxWidth(), enabled = !state.busy) { Text(stringResource(R.string.restore)) }
    }
}

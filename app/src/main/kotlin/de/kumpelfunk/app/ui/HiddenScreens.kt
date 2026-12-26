package de.kumpelfunk.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.HiddenCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Erreichbar nur über den Geheimcode in der Suche. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HiddenScreen(container: AppContainer, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val chats by remember { container.store.observeChats(hidden = true) }.collectWhileVisible()
    val scroll = rememberLazyListState()
    val task = viewModel<TaskViewModel>(key = "hiddenCode")
    val state by task.state.collectAsStateWithLifecycle()
    var changing by rememberSaveable { mutableStateOf(false) }
    Scaffold(topBar = {
        PageBar(stringResource(R.string.hidden_title), onBack) {
            IconButton({ changing = true }, enabled = !state.busy) { Icon(Icons.Default.Edit, stringResource(R.string.hidden_change_code)) }
        }
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            ConnectionBanner(container)
            state.error?.let { Text(stringResource(it), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
            val list = chats ?: return@Column
            if (list.isEmpty()) Hint(stringResource(R.string.hidden_empty))
            LazyColumn(state = scroll) { items(list, key = { it.username }) { ChatRow(it) { onOpen(it.username) } } }
        }
    }
    if (changing) CodeDialog(R.string.hidden_change_code, R.string.save, { changing = false }) { code ->
        task.start { container.store.saveHiddenCode(code); "" }
    }
}

/** Zeile zum Verstecken oder Zeigen. Danach führt [KumpelfunkRoot] von selbst zur Chatliste. */
@Composable
fun HideRow(container: AppContainer, chat: String, hidden: Boolean) {
    val task = viewModel<TaskViewModel>(key = "hide/$chat")
    val state by task.state.collectAsStateWithLifecycle()
    val hasCode by produceState<Boolean?>(null) { value = withContext(Dispatchers.IO) { container.store.hasHiddenCode() } }
    var asking by rememberSaveable { mutableStateOf(false) }
    ActionRow(
        rememberVectorPainter(Icons.Default.Lock), stringResource(if (hidden) R.string.unhide_chat else R.string.hide_chat),
        stringResource(state.error ?: if (hidden) R.string.unhide_chat_hint else R.string.hide_chat_hint),
        enabled = !state.busy && hasCode != null,
    ) {
        if (hidden) task.start { container.unhide(chat); "" } else asking = true
    }
    if (!asking) return
    // Gruppen haben keinen Status.
    val note = if (Group.idOf(chat) == null) stringResource(R.string.hide_status) else null
    if (hasCode == false) CodeDialog(R.string.hidden_new_code, R.string.hide_confirm, { asking = false }, note) { code ->
        task.start { container.hide(chat, code); "" }
    } else ConfirmDialog(
        stringResource(R.string.hide_question), listOfNotNull(stringResource(R.string.hide_explain), note).joinToString("\n\n"),
        R.string.hide_confirm, { asking = false },
    ) {
        task.start { container.hide(chat, null); "" }
    }
}

/** Sieht immer gleich aus, damit die Seite nicht verrät, ob es versteckte Chats gibt. */
@Composable
fun HiddenSettings(container: AppContainer) {
    val task = viewModel<TaskViewModel>(key = "deleteHidden")
    val state by task.state.collectAsStateWithLifecycle()
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    ActionRow(
        rememberVectorPainter(Icons.Default.Lock), stringResource(R.string.hidden_title),
        stringResource(state.error ?: R.string.hidden_settings_hint), enabled = !state.busy,
    ) { asking = "info" }
    when (asking) {
        "info" -> AlertDialog(
            onDismissRequest = { asking = null }, title = { Text(stringResource(R.string.hidden_title)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(stringResource(R.string.hidden_info)) } },
            confirmButton = { TextButton({ asking = null }) { Text(stringResource(R.string.hidden_info_ok)) } },
            dismissButton = {
                TextButton({ asking = "delete" }) { Text(stringResource(R.string.hidden_forgot), color = MaterialTheme.colorScheme.error) }
            },
        )
        "delete" -> ConfirmDialog(
            stringResource(R.string.hidden_delete_question), stringResource(R.string.hidden_delete_explain), R.string.delete, { asking = null },
        ) { task.start { container.deleteHidden(); "" } }
    }
}

/** Zweimal eintippen, denn ein vertippter Code wäre wie ein vergessener. */
@Composable
private fun CodeDialog(title: Int, action: Int, onDismiss: () -> Unit, note: String? = null, onCode: (String) -> Unit) {
    // Bewusst nicht gesichert.
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    val code = HiddenCode.normalize(first)
    val same = code != null && code == HiddenCode.normalize(second)
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.hidden_code_explain))
                note?.let { Text(it) }
                // Als Passwort, damit die Tastatur ihn sich nicht merkt.
                val keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password)
                OutlinedTextField(
                    first, { first = it.take(HiddenCode.MAX_LENGTH) }, Modifier.testTag("code"), singleLine = true,
                    label = { Text(stringResource(R.string.hidden_code)) }, keyboardOptions = keyboard,
                    supportingText = { Text(stringResource(R.string.hidden_code_length, HiddenCode.MIN_LENGTH)) },
                )
                OutlinedTextField(
                    second, { second = it.take(HiddenCode.MAX_LENGTH) }, Modifier.testTag("codeAgain"), singleLine = true,
                    label = { Text(stringResource(R.string.hidden_code_again)) }, keyboardOptions = keyboard,
                    isError = second.length >= first.length && second.isNotEmpty() && !same,
                )
            }
        },
        confirmButton = {
            TextButton({ onDismiss(); onCode(first) }, Modifier.testTag("confirm"), enabled = same) { Text(stringResource(action)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

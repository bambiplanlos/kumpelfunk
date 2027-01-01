package de.kumpelfunk.app.ui

import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.content.Poll
import de.kumpelfunk.core.polls.MAX_POLL_OPTION
import de.kumpelfunk.core.polls.MAX_POLL_OPTIONS
import de.kumpelfunk.core.polls.MAX_POLL_QUESTION
import de.kumpelfunk.core.polls.cleanPoll
import de.kumpelfunk.core.store.Group as ChatGroup

/** Eine Umfrage für genau diesen Chat. */
@Composable
fun NewPollScreen(container: AppContainer, chat: String, onBack: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    var question by rememberSaveable { mutableStateOf("") }
    // Hinter der letzten ausgefüllten Antwort steht immer ein leeres Feld, solange noch eine dazu darf.
    var options by rememberSaveable { mutableStateOf(listOf("", "")) }
    var many by rememberSaveable { mutableStateOf(false) }
    val group by remember(chat) { container.store.observeGroup(ChatGroup.idOf(chat)) }.collectAsStateWithLifecycle(null)
    val task = viewModel<TaskViewModel>(key = "newPoll")
    val state by task.state.collectAsStateWithLifecycle()
    var entered by rememberSaveable { mutableStateOf(false) }
    if (!entered) LaunchedEffect(Unit) {
        // Von der letzten Umfrage kann noch ein Fehler dastehen oder ein Speichern laufen, das sonst diese Seite schlösse.
        task.cancel()
        entered = true
    }
    LaunchedEffect(state.result, entered) {
        if (entered && state.result != null) {
            task.reset()
            onDone()
        }
    }
    val filled = options.map { it.trim() }.filter { it.isNotEmpty() }
    val same = filled.distinctBy { it.lowercase() }.size < filled.size
    val poll = cleanPoll(Poll(question, filled, many))
    val send = @Composable {
        Button(
            {
                val new = poll!!
                val text = context.getString(R.string.poll_fallback, (listOf(new.question) + new.options).joinToString(" • "))
                task.start { container.client.createPoll(chat, new, text) }
            },
            Modifier.fillMaxWidth().padding(vertical = 12.dp).heightIn(min = 52.dp).testTag("pollSend"), enabled = poll != null && !state.busy,
        ) { Text(stringResource(R.string.poll_send)) }
    }
    // Quer nimmt die Tastatur fast alles weg, dann rollt der Knopf mit.
    val flat = LocalConfiguration.current.screenHeightDp < 480
    Scaffold(
        topBar = { PageBar(stringResource(R.string.poll_new), onBack) },
        containerColor = if (LocalBackdrop.current) Color.Transparent else MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().imePadding().testTag("newPollPage").padding(horizontal = 16.dp)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp), Arrangement.spacedBy(14.dp)) {
                val words = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Next)
                Group { Column(Modifier.padding(14.dp), Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        question, { question = it.replace('\n', ' ').take(MAX_POLL_QUESTION) }, Modifier.fillMaxWidth().testTag("pollQuestion"),
                        label = { Text(stringResource(R.string.poll_question)) }, maxLines = 3, keyboardOptions = words,
                    )
                    options.forEachIndexed { index, option ->
                        OutlinedTextField(
                            option, { text ->
                                val new = options.toMutableList().also { it[index] = text.replace('\n', ' ').take(MAX_POLL_OPTION) }
                                if (new.last().isNotBlank() && new.size < MAX_POLL_OPTIONS) new += ""
                                options = new
                            },
                            Modifier.fillMaxWidth().testTag("pollOption/$index"), singleLine = true, keyboardOptions = words,
                            label = { Text(if (index < 2 || option.isNotEmpty()) stringResource(R.string.poll_option, index + 1) else stringResource(R.string.poll_more)) },
                        )
                    }
                    if (same) Text(stringResource(R.string.poll_same), color = MaterialTheme.colorScheme.error)
                } }
                Group { Row(
                    Modifier.fillMaxWidth().toggleable(many, role = Role.Switch) { many = it }.testTag("pollMany").padding(14.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.poll_many_switch), fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.poll_many_hint), style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(many, null)
                } }
                StrangersWarning(container, group)
                Column(Modifier.padding(horizontal = 4.dp)) {
                    if (group != null) Text(stringResource(R.string.poll_group_hint), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.poll_versions), style = MaterialTheme.typography.bodySmall)
                }
                state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                if (flat) send()
            }
            if (!flat) send()
        }
    }
}

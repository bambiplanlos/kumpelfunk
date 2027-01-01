package de.kumpelfunk.app.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MAX_INTEREST
import de.kumpelfunk.core.store.MAX_INTERESTS

/** Die Wörter eines Kontakts. Sie sind nur zu lesen, ein Tippen tut nichts. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InterestWords(contact: Contact?) {
    if (contact == null || contact.request || !contact.listed || contact.interests.isEmpty()) return
    FlowRow(Modifier.testTag("interests"), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Arrangement.spacedBy(6.dp)) {
        for (word in contact.interests) Text(
            word, Modifier.border(1.dp, MaterialTheme.colorScheme.primary, CircleShape).padding(horizontal = 12.dp, vertical = 5.dp),
            color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge,
        )
    }
}

internal fun interestWords(text: String): List<String> = text.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }

@Composable
fun InterestSettings(container: AppContainer) {
    val words by remember { container.store.observeInterests() }.collectAsStateWithLifecycle(null)
    val task = viewModel<TaskViewModel>(key = "interests")
    val state by task.state.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf(false) }
    ActionRow(
        rememberVectorPainter(Icons.Default.Star), stringResource(R.string.interests), words?.joinToString()?.ifEmpty { null } ?: stringResource(R.string.interests_hint),
        enabled = !state.busy && words != null, modifier = Modifier.testTag("ownInterests"),
    ) { editing = true }
    state.error?.let { Text(stringResource(it), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
    if (!editing) return
    var text by rememberSaveable { mutableStateOf(words.orEmpty().joinToString()) }
    val now = interestWords(text)
    val wrong = now.size > MAX_INTERESTS || now.any { it.length > MAX_INTEREST }
    AlertDialog(
        { editing = false }, title = { Text(stringResource(R.string.interests)) },
        text = {
            OutlinedTextField(
                text, { text = it.take(200) }, Modifier.testTag("interestsField"), isError = wrong,
                supportingText = { Text(stringResource(R.string.interests_explain, MAX_INTERESTS, MAX_INTEREST)) }, keyboardOptions = KeyboardOptions(KeyboardCapitalization.Words),
            )
        },
        confirmButton = {
            TextButton({ editing = false; task.start { container.client.setInterests(now); "" } }, Modifier.testTag("interestsSave"), enabled = !wrong) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton({ editing = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

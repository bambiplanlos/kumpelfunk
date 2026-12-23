package de.kumpelfunk.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import de.kumpelfunk.core.crypto.ContactCode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddContactScreen(container: AppContainer, onBack: () -> Unit, onAdded: (String) -> Unit, onGroup: () -> Unit) {
    val task = viewModel<TaskViewModel>(key = "add")
    val state by task.state.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("") }
    var scanError by remember { mutableStateOf<Int?>(null) }
    val scan = LocalQrScanner.current { result ->
        scanError = null
        when (result) {
            ScanResult.Cancelled -> Unit
            ScanResult.CameraDenied -> scanError = R.string.scan_no_camera
            is ScanResult.Code -> {
                val code = ContactCode.decode(result.text)
                if (code == null) scanError = R.string.scan_not_kumpelfunk
                else task.start { container.client.addContact(code.first, code.second).username }
            }
        }
    }
    LaunchedEffect(state.result) {
        state.result?.let {
            task.reset()
            name = ""
            onAdded(it)
        }
    }

    Scaffold(topBar = {
        TopAppBar({ Text(stringResource(R.string.add_title)) }, navigationIcon = { BackButton(onBack) })
    }) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Group {
                ActionRow(
                    rememberVectorPainter(Icons.Default.Person), stringResource(R.string.group_new), stringResource(R.string.group_new_hint),
                    onClick = onGroup,
                )
            }
            OutlinedTextField(
                name, { name = it }, Modifier.fillMaxWidth().testTag("contact"),
                label = { Text(stringResource(R.string.register_username)) }, singleLine = true,
                supportingText = { Text(stringResource(R.string.add_name_hint)) },
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false),
            )
            (scanError ?: state.error)?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            Button(
                { scanError = null; task.start { container.client.addContact(name).username } },
                Modifier.fillMaxWidth(), enabled = name.isNotBlank() && !state.busy,
            ) { Text(stringResource(R.string.add_submit)) }
            OutlinedButton(scan, Modifier.fillMaxWidth(), enabled = !state.busy) { Text(stringResource(R.string.scan_code)) }
            Text(stringResource(R.string.own_code_hint), Modifier.padding(top = 16.dp))
            Box(Modifier.align(Alignment.CenterHorizontally)) { OwnCode(container) }
        }
    }
}

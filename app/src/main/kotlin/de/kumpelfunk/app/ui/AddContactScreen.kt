package de.kumpelfunk.app.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.images.ImagePreparer
import de.kumpelfunk.app.images.InvalidImageException
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import de.kumpelfunk.core.crypto.ContactCode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddContactScreen(container: AppContainer, onBack: () -> Unit, onAdded: (String) -> Unit, onGroup: () -> Unit) {
    val task = viewModel<TaskViewModel>(key = "add")
    val state by task.state.collectAsStateWithLifecycle()
    var scanError by remember { mutableStateOf<Int?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun add(text: String) {
        val code = ContactCode.decode(text)
        if (code == null) scanError = R.string.scan_not_kumpelfunk
        else task.start { container.addContact(code).username }
    }
    val scan = LocalQrScanner.current { result ->
        scanError = null
        when (result) {
            ScanResult.Cancelled -> Unit
            ScanResult.CameraDenied -> scanError = R.string.scan_no_camera
            is ScanResult.Code -> add(result.text)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        scanError = null
        if (uri != null) scope.launch {
            val text = withContext(Dispatchers.IO) {
                try {
                    val jpeg = ImagePreparer(context.contentResolver).prepare(uri).jpeg
                    readQr(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size))
                } catch (_: InvalidImageException) {
                    null
                }
            }
            if (text == null) scanError = R.string.scan_no_code else add(text)
        }
    }
    LaunchedEffect(state.result) {
        state.result?.let {
            task.reset()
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
            Text(stringResource(R.string.add_hint))
            (scanError ?: state.error)?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            Button(scan, Modifier.fillMaxWidth(), enabled = !state.busy) { Text(stringResource(R.string.scan_code)) }
            OutlinedButton(
                { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                Modifier.fillMaxWidth(), enabled = !state.busy,
            ) { Text(stringResource(R.string.scan_picture)) }
            Text(stringResource(R.string.own_code_hint), Modifier.padding(top = 16.dp))
            Box(Modifier.align(Alignment.CenterHorizontally)) { OwnCode(container) }
            OutlinedButton({
                scope.launch { withContext(Dispatchers.IO) { ownCodeText(container) }?.let { shareCode(context, it) } }
            }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.own_code_share)) }
            Text(
                stringResource(R.string.own_code_share_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

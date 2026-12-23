package de.kumpelfunk.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.core.backup.BackupCode
import androidx.compose.ui.text.input.KeyboardCapitalization
import de.kumpelfunk.core.store.MAX_NICKNAME
import de.kumpelfunk.core.store.cleanNickname
import java.io.FileNotFoundException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val DAY = 86_400_000L

/** Einmal im Monat, wenn man es eingeschaltet hat. Verschieben gilt eine Woche. */
fun backupDue(enabled: Boolean, last: Long, snoozedUntil: Long, now: Long): Boolean =
    enabled && now - last >= 30 * DAY && now >= snoozedUntil

@Composable
fun lastBackupText(last: Long): String =
    if (last == 0L) stringResource(R.string.backup_never)
    else stringResource(R.string.backup_last, DateFormat.getMediumDateFormat(LocalContext.current).format(Date(last)))

@Composable
fun BackupReminderCard(container: AppContainer, onBackup: () -> Unit) {
    val settings = container.settings
    val enabled by settings.backupReminder.collectAsStateWithLifecycle()
    val last by settings.lastBackup.collectAsStateWithLifecycle()
    val snooze by settings.backupSnooze.collectAsStateWithLifecycle()
    if (!backupDue(enabled, last, snooze, System.currentTimeMillis())) return
    Card(Modifier.fillMaxWidth().padding(12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.backup_due), style = MaterialTheme.typography.titleMedium)
            Text(lastBackupText(last))
            Row(Modifier.align(Alignment.End)) {
                TextButton({ settings.setBackupSnooze(System.currentTimeMillis() + 7 * DAY) }) { Text(stringResource(R.string.later)) }
                TextButton(onBackup) { Text(stringResource(R.string.backup)) }
            }
        }
    }
}

/** Der Code steht nie im gespeicherten Zustand der Oberfläche, denn den legt Android unverschlüsselt ab. */
class BackupDraft : ViewModel() {
    var newCode by mutableStateOf<String?>(null)
    var saveAfterwards = false
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(container: AppContainer, onBack: () -> Unit) {
    val task = viewModel<TaskViewModel>(key = "backup")
    val state by task.state.collectAsStateWithLifecycle()
    val draft = viewModel<BackupDraft>()
    val code by remember { container.store.observeBackupCode() }.collectAsStateWithLifecycle(null)
    val last by container.settings.lastBackup.collectAsStateWithLifecycle()
    val reminder by container.settings.backupReminder.collectAsStateWithLifecycle()
    val resolver = LocalContext.current.applicationContext.contentResolver
    val scope = rememberCoroutineScope()
    var showing by rememberSaveable { mutableStateOf(false) }
    var noPicker by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) task.start {
            // „wt“, sonst bliebe beim Überschreiben einer längeren Datei der alte Rest stehen.
            container.backup(
                { resolver.openOutputStream(uri, "wt") ?: throw FileNotFoundException() },
                { resolver.openInputStream(uri) ?: throw FileNotFoundException() },
            )
            "ok"
        }
    }
    fun save() {
        noPicker = false
        task.reset()
        try {
            picker.launch("Kumpelfunk-" + SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date()) + ".sicherung")
        } catch (_: ActivityNotFoundException) {
            noPicker = true
        }
    }
    fun ask(saveAfterwards: Boolean) {
        draft.saveAfterwards = saveAfterwards
        draft.newCode = BackupCode.create()
    }

    Scaffold(topBar = { TopAppBar({ Text(stringResource(R.string.backup)) }, navigationIcon = { BackButton(onBack) }) }) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp).fillMaxWidth(), Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.backup_explain))
            Text(lastBackupText(last), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button({ if (code == null) ask(true) else save() }, Modifier.fillMaxWidth(), enabled = !state.busy) {
                Text(stringResource(R.string.backup_now))
            }
            if (state.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stringResource(R.string.backup_running))
            }
            if (state.result != null) Text(stringResource(R.string.backup_done), color = MaterialTheme.colorScheme.primary)
            if (noPicker) Text(stringResource(R.string.backup_no_picker), color = MaterialTheme.colorScheme.error)
            state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            Group {
                if (code != null) {
                    ActionRow(
                        rememberVectorPainter(Icons.Default.Lock), stringResource(R.string.backup_code_show), enabled = !state.busy,
                    ) { showing = true }
                    GroupDivider()
                    ActionRow(
                        rememberVectorPainter(Icons.Default.Edit), stringResource(R.string.backup_code_new),
                        stringResource(R.string.backup_code_new_hint), enabled = !state.busy,
                    ) { ask(false) }
                    GroupDivider()
                }
                Row(
                    Modifier.fillMaxWidth().testTag("reminder").toggleable(reminder, role = Role.Switch, onValueChange = container.settings::setBackupReminder)
                        .heightIn(min = 56.dp).padding(horizontal = 16.dp),
                    Arrangement.SpaceBetween, Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.backup_reminder), Modifier.weight(1f))
                    Switch(reminder, onCheckedChange = null)
                }
            }
            Text(
                stringResource(R.string.backup_limits), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    val shown = code
    if (showing && shown != null) AlertDialog(
        onDismissRequest = { showing = false }, title = { Text(stringResource(R.string.backup_code)) }, text = { CodeText(shown) },
        confirmButton = { TextButton({ showing = false }) { Text(stringResource(R.string.close)) } },
    )
    draft.newCode?.let { fresh ->
        var written by remember(fresh) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { draft.newCode = null }, title = { Text(stringResource(R.string.backup_code)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(16.dp)) {
                    Text(stringResource(R.string.backup_code_explain))
                    CodeText(fresh)
                    Row(
                        Modifier.fillMaxWidth().testTag("written").toggleable(written, role = Role.Checkbox) { written = it }.padding(vertical = 8.dp),
                        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                    ) {
                        Checkbox(written, onCheckedChange = null)
                        Text(stringResource(R.string.backup_code_written))
                    }
                }
            },
            confirmButton = {
                TextButton(
                    {
                        draft.newCode = null
                        scope.launch {
                            withContext(Dispatchers.IO) { container.store.saveBackupCode(fresh) }
                            if (draft.saveAfterwards) save()
                        }
                    },
                    enabled = written,
                ) { Text(stringResource(R.string.next)) }
            },
            dismissButton = { TextButton({ draft.newCode = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** Drei Zeilen zu zehn Ziffern lassen sich gut abschreiben. */
@Composable
private fun CodeText(code: String) = Text(
    code.chunked(10).joinToString("\n") { it.chunked(5).joinToString(" ") }, Modifier.fillMaxWidth().testTag("code"),
    fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center,
)

/** Zeigt 5er-Gruppen, ohne dass die Leerzeichen zum Text gehören. */
object CodeGroups : VisualTransformation {
    override fun filter(text: AnnotatedString) = TransformedText(
        AnnotatedString(BackupCode.format(text.text)),
        object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = if (offset == 0) 0 else offset + (offset - 1) / 5
            override fun transformedToOriginal(offset: Int) = offset - offset / 6
        },
    )
}

class RestoreDraft : ViewModel() {
    var file by mutableStateOf<Uri?>(null)
    var fileName by mutableStateOf("")
    var code by mutableStateOf("")

    /** Benutzername aus der eingelesenen Sicherung. */
    var account by mutableStateOf<String?>(null)

    /** Das Konto gibt es nicht mehr, es braucht ein neues. */
    var gone by mutableStateOf(false)
}

private fun fileName(context: Context, uri: Uri): String = try {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
} catch (_: Exception) {
    null
} ?: uri.lastPathSegment.orEmpty()

/** Erst die Datei einlesen, dann das Konto holen. Reißt das Netz dazwischen ab, geht es beim zweiten Schritt weiter. */
@Composable
fun RestoreScreen(container: AppContainer, onBack: () -> Unit, onDone: () -> Unit) {
    val task = viewModel<TaskViewModel>(key = "restore")
    val state by task.state.collectAsStateWithLifecycle()
    val draft = viewModel<RestoreDraft>()
    val context = LocalContext.current.applicationContext
    var noPicker by rememberSaveable { mutableStateOf(false) }
    var stopping by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (!state.busy) draft.account = withContext(Dispatchers.IO) { restoringName(container) } }
    LaunchedEffect(state.result) {
        when (state.result) {
            "done" -> onDone()
            "stopped" -> onBack()
            else -> return@LaunchedEffect
        }
        task.reset()
        draft.file = null
        draft.code = ""
        draft.account = null
        draft.gone = false
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            draft.file = uri
            draft.fileName = fileName(context, uri)
            task.reset()
        }
    }
    val account = draft.account
    fun fetchAccount() = task.start {
        if (container.client.restoreAccount()) "done" else {
            draft.gone = true
            ""
        }
    }
    BackHandler { if (account != null) stopping = true else if (!state.busy) onBack() }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text(stringResource(R.string.restore), style = MaterialTheme.typography.headlineMedium)
        if (account == null) {
            Text(stringResource(R.string.restore_explain))
            OutlinedButton(
                {
                    noPicker = false
                    try {
                        picker.launch(arrayOf("*/*"))
                    } catch (_: ActivityNotFoundException) {
                        noPicker = true
                    }
                },
                Modifier.fillMaxWidth(), enabled = !state.busy,
            ) { Text(if (draft.file == null) stringResource(R.string.restore_choose) else draft.fileName) }
            if (noPicker) Text(stringResource(R.string.backup_no_picker), color = MaterialTheme.colorScheme.error)
            OutlinedTextField(
                draft.code, { text -> draft.code = text.filter { it in '0'..'9' }.take(BackupCode.LENGTH) },
                Modifier.fillMaxWidth().testTag("backupCode"), label = { Text(stringResource(R.string.backup_code)) },
                supportingText = { Text(stringResource(R.string.restore_digits, draft.code.length)) },
                visualTransformation = CodeGroups, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Number),
            )
            Text(stringResource(R.string.restore_old_phone), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (draft.gone) NewAccount(container, account, task, state) else Text(stringResource(R.string.restore_half, account))

        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        if (account == null) {
            Button(
                {
                    val uri = draft.file!!
                    val code = draft.code
                    task.start {
                        container.restore(code) { context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException() }
                        draft.account = restoringName(container)
                        if (container.client.restoreAccount()) "done" else {
                            draft.gone = true
                            ""
                        }
                    }
                },
                Modifier.fillMaxWidth(), enabled = draft.file != null && draft.code.length == BackupCode.LENGTH && !state.busy,
            ) { Text(stringResource(R.string.restore_start)) }
            TextButton(onBack, Modifier.align(Alignment.CenterHorizontally), enabled = !state.busy) { Text(stringResource(R.string.back)) }
        } else {
            if (!draft.gone) Button(::fetchAccount, Modifier.fillMaxWidth(), enabled = !state.busy) { Text(stringResource(R.string.next)) }
            TextButton({ stopping = true }, Modifier.align(Alignment.CenterHorizontally), enabled = !state.busy) {
                Text(stringResource(R.string.cancel))
            }
        }
    }
    if (stopping) ConfirmDialog(
        stringResource(R.string.restore_stop_question), stringResource(R.string.restore_stop_explain), R.string.delete, { stopping = false },
    ) { task.start { container.cancelRestore(); "stopped" } }
}

/** Sicherungen bis Version 1.10 kennen nur die Kennung. */
private fun restoringName(container: AppContainer) = container.client.restoring()?.let { container.store.displayName() ?: it }

@Composable
private fun NewAccount(container: AppContainer, before: String, task: TaskViewModel, state: TaskViewModel.State) {
    var invite by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf(before) }
    Text(stringResource(R.string.restore_gone, before))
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
    Button(
        { task.start { container.client.signUp(invite, name); "done" } }, Modifier.fillMaxWidth(),
        enabled = invite.isNotBlank() && cleanNickname(name) != null && !state.busy,
    ) { Text(stringResource(R.string.register_submit)) }
}

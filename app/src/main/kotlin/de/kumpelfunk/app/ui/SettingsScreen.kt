package de.kumpelfunk.app.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.kumpelfunk.app.BuildConfig
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.service.NotificationDetail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import de.kumpelfunk.core.store.MAX_NICKNAME
import de.kumpelfunk.core.store.cleanNickname

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    container: AppContainer, deviceSecure: Boolean, bottomBar: @Composable () -> Unit,
    onWallpaper: () -> Unit, onAppWallpaper: () -> Unit, onBackup: () -> Unit, onLicenses: () -> Unit,
) {
    val settings = container.settings
    val lock by settings.lockEnabled.collectAsStateWithLifecycle()
    val screenshots by settings.allowScreenshots.collectAsStateWithLifecycle()
    val username by produceState("") { value = withContext(Dispatchers.IO) { container.store.username().orEmpty() } }
    val name by remember { container.store.observeDisplayName() }.collectAsStateWithLifecycle(null)
    MainScaffold(topBar = {
        TopAppBar({ Text(stringResource(R.string.settings_title), fontWeight = FontWeight.Bold) }, colors = mainTopBarColors())
    }, bottomBar = bottomBar) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(username, 64.dp)
                Text(name.orEmpty(), style = MaterialTheme.typography.titleMedium)
            }
            Group { DisplayNameSettings(container, name.orEmpty()) }
            ProfilePictureSettings(container, username)
            AppearanceSettings(container, onWallpaper, onAppWallpaper)
            Group(stringResource(R.string.settings_security)) {
                SwitchRow(
                    R.string.settings_lock, if (deviceSecure) R.string.settings_lock_hint else R.string.settings_lock_missing,
                    "lock", lock && deviceSecure, deviceSecure, settings::setLockEnabled,
                )
                GroupDivider()
                SwitchRow(
                    R.string.settings_screenshots, R.string.settings_screenshots_hint,
                    "screenshots", screenshots, true, settings::setAllowScreenshots,
                )
                GroupDivider()
                HiddenSettings(container)
            }
            Group(stringResource(R.string.settings_notifications)) {
                NotificationSettings(container)
                GroupDivider()
                val callName by settings.callNameLocked.collectAsStateWithLifecycle()
                SwitchRow(R.string.settings_call_name, R.string.settings_call_name_hint, "callName", callName, true, settings::setCallNameLocked)
                FullScreenCallSetting()
            }
            Group {
                val last by settings.lastBackup.collectAsStateWithLifecycle()
                ActionRow(painterResource(R.drawable.ic_backup), stringResource(R.string.backup), lastBackupText(last), onClick = onBackup)
            }
            if (BuildConfig.DEBUG) ServerAddress(container)
            Group(stringResource(R.string.settings_more)) { Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                LegalLinks()
                TextButton(onLicenses) { Text(stringResource(R.string.licenses)) }
            } }
            DeleteAccount(container, name.orEmpty())
            SelectionContainer {
                Text(
                    stringResource(R.string.settings_id, username),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                stringResource(R.string.settings_about, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DisplayNameSettings(container: AppContainer, name: String) {
    val task = viewModel<TaskViewModel>(key = "displayName")
    val state by task.state.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf(false) }
    ActionRow(
        rememberVectorPainter(Icons.Default.Edit), stringResource(R.string.settings_name), stringResource(R.string.settings_name_hint),
        enabled = !state.busy && name.isNotEmpty(),
    ) { editing = true }
    state.error?.let { Text(stringResource(it), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
    if (editing) RenameDialog(stringResource(R.string.settings_name), name, MAX_NICKNAME, { editing = false }) {
        // Nur unsichtbare Zeichen sind kein Name.
        if (cleanNickname(it) != null) task.start { container.client.setDisplayName(it); "" }
    }
}

@Composable
private fun DeleteAccount(container: AppContainer, username: String) {
    val task = viewModel<TaskViewModel>(key = "deleteAccount")
    val state by task.state.collectAsStateWithLifecycle()
    var asking by rememberSaveable { mutableStateOf(false) }
    OutlinedButton({ asking = true }, Modifier.fillMaxWidth(), enabled = !state.busy) {
        Text(stringResource(R.string.delete_account), color = MaterialTheme.colorScheme.error)
    }
    state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    if (asking) {
        ConfirmDialog(
            stringResource(R.string.delete_account_question), stringResource(R.string.delete_account_explain, username),
            R.string.delete_account, onDismiss = { asking = false }, typedName = username,
        ) { task.start { container.deleteAccount(); "" } }
    }
}

@Composable
private fun NotificationSettings(container: AppContainer) {
    val detail by container.settings.notificationDetail.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        allowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
        onPauseOrDispose { }
    }
    Column(Modifier.selectableGroup().padding(16.dp)) {
        Text(
            stringResource(R.string.settings_notifications_hint), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!allowed) {
            Text(stringResource(R.string.settings_notifications_off), color = MaterialTheme.colorScheme.error)
            OutlinedButton({
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            }) { Text(stringResource(R.string.settings_notifications_enable)) }
        }
        for ((value, label) in listOf(
            NotificationDetail.NAME_AND_TEXT to R.string.detail_name_and_text,
            NotificationDetail.NAME to R.string.detail_name,
            NotificationDetail.NONE to R.string.detail_none,
        )) {
            Row(
                Modifier.fillMaxWidth().selectable(detail == value, role = Role.RadioButton) {
                    container.settings.setNotificationDetail(value)
                }.padding(vertical = 10.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                RadioButton(detail == value, onClick = null)
                Text(stringResource(label))
            }
        }
    }
}

@Composable
private fun ServerAddress(container: AppContainer) {
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf(container.settings.serverUrl) }
    var address by rememberSaveable { mutableStateOf(saved) }
    Column {
        OutlinedTextField(
            address, { address = it }, Modifier.fillMaxWidth().testTag("server"),
            label = { Text(stringResource(R.string.register_server)) }, singleLine = true,
            supportingText = { Text(stringResource(R.string.settings_server_hint)) },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
        )
        TextButton(
            {
                container.settings.serverUrl = address
                saved = container.settings.serverUrl
                address = saved
                scope.launch(Dispatchers.IO) { container.restartConnection() }
            },
            enabled = address.trim().startsWith("https://") && address != saved,
        ) { Text(stringResource(R.string.settings_server_apply)) }
    }
}

@Composable
private fun SwitchRow(title: Int, hint: Int, tag: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title))
            Text(
                stringResource(hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked, onChange, Modifier.testTag(tag), enabled = enabled)
    }

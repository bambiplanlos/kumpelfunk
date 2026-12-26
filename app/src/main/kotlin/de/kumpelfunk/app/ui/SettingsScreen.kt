package de.kumpelfunk.app.ui

import de.kumpelfunk.app.data.AppStyle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Info
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.service.NotificationDetail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.ui.res.painterResource
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import de.kumpelfunk.core.store.MAX_NICKNAME
import de.kumpelfunk.core.store.cleanNickname

/** Startseite der Einstellungen. Alles Weitere steht auf den Unterseiten. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    container: AppContainer, bottomBar: @Composable () -> Unit, onPage: (SettingsPage) -> Unit, onBackup: () -> Unit, onCode: () -> Unit,
) {
    val username = ownUsername(container)
    val name by remember { container.store.observeDisplayName() }.collectAsStateWithLifecycle(null)
    val last by container.settings.lastBackup.collectAsStateWithLifecycle()
    // Quer oder auf einem kleinen Handy nähme das Profil im festen Kopf den ganzen Platz.
    val profileInHeader = LocalStyle.current == AppStyle.SEAM && LocalConfiguration.current.screenHeightDp >= 560 && LocalDensity.current.fontScale < 1.5f
    val profile = @Composable { ink: Color, soft: Color ->
        ProfileRow(username, name.orEmpty(), ink, soft, { onPage(SettingsPage.ACCOUNT) }, onCode)
    }
    MainScaffold(topBar = {
        Column {
            GrowingTopBar({ Text(stringResource(R.string.settings_title), fontWeight = FontWeight.Bold) }, colors = mainTopBarColors())
            if (profileInHeader) Box(Modifier.padding(horizontal = 16.dp)) { mainTopBarColors().titleContentColor.let { profile(it, it) } }
        }
    }, bottomBar = bottomBar) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (!profileInHeader) MaterialTheme.colorScheme.let { profile(it.onSurface, it.onSurfaceVariant) }
            @Composable
            fun page(page: SettingsPage, icon: Painter, subtitle: Int, color: Int) = SettingsEntry(
                "settings/$page", icon, stringResource(page.title), stringResource(subtitle), AVATAR_COLORS[color],
            ) { onPage(page) }
            SettingsEntries(listOf(
                page(SettingsPage.APPEARANCE, painterResource(R.drawable.ic_palette), R.string.settings_appearance_hint, 3),
                // Immer derselbe Text, damit er nicht verrät, ob es versteckte Chats gibt.
                page(SettingsPage.PRIVACY, rememberVectorPainter(Icons.Default.Lock), R.string.settings_privacy_hint, 1),
                page(SettingsPage.NOTIFICATIONS, rememberVectorPainter(Icons.Default.Notifications), R.string.settings_notifications_row_hint, 4),
                page(SettingsPage.STATUS, painterResource(R.drawable.ic_status), R.string.settings_status_hint, 7),
                SettingsEntry("settings/BACKUP", painterResource(R.drawable.ic_backup), stringResource(R.string.backup), lastBackupText(last), AVATAR_COLORS[2], onBackup),
                page(SettingsPage.HELP, rememberVectorPainter(Icons.Default.Info), R.string.settings_help_hint, 5),
                page(SettingsPage.ACCOUNT, rememberVectorPainter(Icons.Default.Person), R.string.settings_account_hint, 6),
            ))
        }
    }
}

@Composable
internal fun DisplayNameSettings(container: AppContainer, name: String) {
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
internal fun DeleteAccount(container: AppContainer, username: String) {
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
internal fun NotificationSettings(container: AppContainer) {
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
internal fun ServerAddress(container: AppContainer) {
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
internal fun SwitchRow(title: Int, hint: Int, tag: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) =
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

package de.kumpelfunk.app.ui

import androidx.compose.ui.text.style.Hyphens
import androidx.compose.material3.LocalTextStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.BuildConfig
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.AppStyle
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SettingsPage(val title: Int) {
    APPEARANCE(R.string.appearance), PRIVACY(R.string.settings_privacy), NOTIFICATIONS(R.string.settings_notifications),
    STATUS(R.string.status), HELP(R.string.settings_help), ACCOUNT(R.string.settings_account),
}

/** Eine Zeile oder Kachel auf der Startseite der Einstellungen. */
class SettingsEntry(val tag: String, val icon: Painter, val title: String, val subtitle: String, val color: Color, val onClick: () -> Unit)

@Composable
fun ProfileRow(username: String, name: String, ink: Color, inkSoft: Color, onAccount: () -> Unit, onCode: () -> Unit) =
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onAccount).padding(vertical = 4.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            Avatar(username, 60.dp)
            Column {
                Text(name, color = ink, style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.settings_profile_hint), color = inkSoft, style = MaterialTheme.typography.bodyMedium)
            }
        }
        IconButton(onCode) { Icon(painterResource(R.drawable.ic_qr), stringResource(R.string.start_show_code), tint = ink) }
    }

@Composable
fun SettingsEntries(entries: List<SettingsEntry>) = when (LocalStyle.current) {
    AppStyle.TIDY -> Column { for (entry in entries) RoundEntry(entry) }
    AppStyle.SEAM, AppStyle.AURORA, AppStyle.NEON -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (pair in entries.chunked(2)) Group {
            for (entry in pair) ActionRow(
                entry.icon, entry.title, entry.subtitle, modifier = Modifier.testTag(entry.tag), onClick = entry.onClick,
            )
        }
    }
    AppStyle.COLORFUL -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Bei großer Schrift passen zwei Kacheln nicht mehr nebeneinander.
        val columns = if (LocalDensity.current.fontScale >= 1.3f) 1 else 2
        for (row in entries.chunked(columns)) Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(10.dp)) {
            for (entry in row) TileEntry(entry, Modifier.weight(1f).fillMaxHeight())
            if (row.size < columns) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun RoundEntry(entry: SettingsEntry) = Row(
    Modifier.fillMaxWidth().testTag(entry.tag).clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = entry.onClick)
        .padding(vertical = 10.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(42.dp).background(colors.primaryContainer, CircleShape), Alignment.Center) {
        Icon(entry.icon, null, tint = colors.onPrimaryContainer)
    }
    EntryText(entry)
}

@Composable
private fun TileEntry(entry: SettingsEntry, modifier: Modifier) = Column(
    modifier.testTag(entry.tag).clip(RoundedCornerShape(22.dp)).background(contactTint(entry.color, !MaterialTheme.colorScheme.isLight()))
        .clickable(role = Role.Button, onClick = entry.onClick).heightIn(min = 110.dp).padding(14.dp),
    Arrangement.spacedBy(12.dp),
) {
    Icon(entry.icon, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurface)
    EntryText(entry)
}

@Composable
private fun EntryText(entry: SettingsEntry) = Column {
    Text(
        entry.title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold,
        style = LocalTextStyle.current.copy(hyphens = Hyphens.Auto),
    )
    Text(entry.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun SettingsPageScreen(
    container: AppContainer, page: SettingsPage, deviceSecure: Boolean, onBack: () -> Unit,
    onWallpaper: () -> Unit, onAppWallpaper: () -> Unit, onLicenses: () -> Unit,
) {
    val settings = container.settings
    Scaffold(topBar = { PageBar(stringResource(page.title), onBack) }) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(20.dp),
        ) {
            when (page) {
                SettingsPage.APPEARANCE -> AppearanceSettings(container, onWallpaper, onAppWallpaper)
                SettingsPage.PRIVACY -> Group {
                    val lock by settings.lockEnabled.collectAsStateWithLifecycle()
                    val screenshots by settings.allowScreenshots.collectAsStateWithLifecycle()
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
                    val receipts by remember { container.store.observeMomentReceipts() }.collectAsStateWithLifecycle(null)
                    val scope = rememberCoroutineScope()
                    SwitchRow(R.string.moment_receipts, R.string.moment_receipts_hint, "momentReceipts", receipts == true, receipts != null) {
                        scope.launch(Dispatchers.IO + NonCancellable) { container.client.moments.setSeenReceipts(it) }
                    }
                    GroupDivider()
                    val mobileClips by settings.mobileClips.collectAsStateWithLifecycle()
                    SwitchRow(R.string.clips_mobile, R.string.clips_mobile_hint, "mobileClips", mobileClips, true, settings::setMobileClips)
                    GroupDivider()
                    HiddenSettings(container)
                }
                SettingsPage.NOTIFICATIONS -> Group {
                    NotificationSettings(container)
                    GroupDivider()
                    val callName by settings.callNameLocked.collectAsStateWithLifecycle()
                    SwitchRow(R.string.settings_call_name, R.string.settings_call_name_hint, "callName", callName, true, settings::setCallNameLocked)
                    GroupDivider()
                    val reminders by settings.meetingReminders.collectAsStateWithLifecycle()
                    SwitchRow(R.string.settings_meetings, R.string.settings_meetings_hint, "meetingReminders", reminders, true, settings::setMeetingReminders)
                    FullScreenCallSetting()
                }
                SettingsPage.STATUS -> StatusSettings(container)
                SettingsPage.HELP -> {
                    Group {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            LegalLinks()
                            TextButton(onLicenses) { Text(stringResource(R.string.licenses)) }
                        }
                    }
                    if (BuildConfig.DEBUG) ServerAddress(container)
                    Note(stringResource(R.string.settings_about, BuildConfig.VERSION_NAME))
                }
                SettingsPage.ACCOUNT -> {
                    val username = ownUsername(container)
                    val name by remember { container.store.observeDisplayName() }.collectAsStateWithLifecycle(null)
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Avatar(username, 88.dp)
                        Text(name.orEmpty(), style = MaterialTheme.typography.titleLarge)
                    }
                    Group {
                        DisplayNameSettings(container, name.orEmpty())
                        GroupDivider()
                        InterestSettings(container)
                    }
                    ProfilePictureSettings(container, username)
                    SelectionContainer { Note(stringResource(R.string.settings_id, username)) }
                    DeleteAccount(container, name.orEmpty())
                }
            }
        }
    }
}

@Composable
fun ownUsername(container: AppContainer): String =
    produceState("") { value = withContext(Dispatchers.IO) { container.store.username().orEmpty() } }.value

@Composable
internal fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

package de.kumpelfunk.app.ui

import android.graphics.Bitmap
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kumpelfunk.app.data.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import de.kumpelfunk.app.data.Wallpapers
import androidx.compose.runtime.collectAsState

private const val WELCOME = "welcome"
private const val REGISTER = "register"
private const val RESTORE = "restore"
private const val BACKUP = "backup"
private const val LICENSES = "licenses"
private const val CONTACT = "contact/"
const val CHATS = "chats"
const val CONTACTS = "contacts"
private const val ADD = "add"
/** Öffnet gleich die Kamera. */
private const val ADD_SCAN = "add/scan"
/** Dahinter steht, wohin „Zurück“ führt. */
private const val OWN_CODE = "owncode/"
private const val INVITE = "invite"
private const val INVITE_FROM_START = "invite/start"
const val SETTINGS = "settings"
private const val SETTINGS_PAGE = "settings/"
private const val CHAT = "chat/"
private const val VERIFY = "verify/"
private const val WALLPAPER = "wallpaper/"
private const val NEW_GROUP = "newgroup"
private const val ADD_MEMBERS = "members/"
private const val HIDDEN = "hidden"
private const val MOMENT = "moment"

/** Der Chat, dessen Inhalt oder Einstellungen dieser Bildschirm zeigt. Prüfen darf man auch aus einer gemeinsamen Gruppe. */
private fun chatOf(route: String): String? = when {
    route.startsWith(CHAT) -> route.removePrefix(CHAT)
    route.startsWith(CONTACT) -> route.removePrefix(CONTACT)
    route.startsWith(ADD_MEMBERS) -> "#" + route.removePrefix(ADD_MEMBERS)
    route.startsWith(WALLPAPER) -> route.removePrefix(WALLPAPER).takeIf { it.isNotEmpty() && it != Wallpapers.APP }
    else -> null
}

/** Zeigt den aktuellen Bildschirm. „Zurück“ führt zur Chatliste, vom Prüfen zum Chat. */
@Composable
fun KumpelfunkRoot(
    container: AppContainer,
    deviceSecure: Boolean = true,
    openChat: MutableState<String?> = remember { mutableStateOf(null) },
) {
    var route by rememberSaveable { mutableStateOf<String?>(null) }
    /** Über den Geheimcode hineingegangen. Dann gehört jeder weitere Bildschirm dazu, bis man wieder in der Liste ist. */
    var inside by rememberSaveable { mutableStateOf(false) }
    val open by container.door.open.collectAsState()
    val hidden by remember { container.store.observeHidden() }.collectAsStateWithLifecycle(null)
    val states = rememberSaveableStateHolder()
    var generation by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        container.store.observeAccount().collect { account ->
            if (account != null) {
                if (route == null) route = CHATS
            } else if (route !in setOf(WELCOME, REGISTER, RESTORE)) {
                // Beim ersten Start oder nachdem das Konto gelöscht wurde. Entwürfe gehören dann auch weg.
                if (route != null) generation++
                val restoring = withContext(Dispatchers.IO) { container.client.restoring() } != null
                route = if (restoring) RESTORE else if (container.settings.consented) REGISTER else WELCOME
            }
        }
    }
    LaunchedEffect(route) {
        withContext(Dispatchers.IO) { container.connect() }
    }

    // Antippen einer Benachrichtigung führt direkt in den Chat.
    LaunchedEffect(openChat.value, route == null) {
        val chat = openChat.value ?: return@LaunchedEffect
        if (route == null || route in setOf(REGISTER, WELCOME, RESTORE)) return@LaunchedEffect
        container.door.close()
        inside = false
        route = CHAT + chat
        openChat.value = null
    }

    val wanted = route ?: return
    val chat = chatOf(wanted)
    // Beim ersten Bild nach dem Start ist noch nicht bekannt, was versteckt ist.
    if (chat != null && hidden == null) return
    val shut = !open && (inside || wanted == HIDDEN || chat != null && chat in hidden.orEmpty())
    val current = if (shut) CHATS else wanted
    LaunchedEffect(shut, wanted) {
        if (shut) route = CHATS
        if (current in setOf(CHATS, CONTACTS, SETTINGS)) {
            inside = false
            container.door.close()
        }
    }
    val back = {
        route = when {
            current.startsWith(VERIFY) -> CHAT + current.removePrefix(VERIFY)
            current.startsWith(CONTACT) -> CHAT + current.removePrefix(CONTACT)
            current.startsWith(ADD_MEMBERS) -> "$CONTACT#" + current.removePrefix(ADD_MEMBERS)
            current == NEW_GROUP || current == INVITE -> ADD
            current == WALLPAPER || current == WALLPAPER + Wallpapers.APP -> SETTINGS_PAGE + SettingsPage.APPEARANCE
            current == LICENSES -> SETTINGS_PAGE + SettingsPage.HELP
            current == BACKUP || current.startsWith(SETTINGS_PAGE) -> SETTINGS
            current.startsWith(OWN_CODE) -> current.removePrefix(OWN_CODE)
            current.startsWith(WALLPAPER) -> CONTACT + current.removePrefix(WALLPAPER)
            current.startsWith(CHAT) && inside && chat in hidden.orEmpty() -> HIDDEN
            else -> CHATS
        }
    }
    BackHandler(enabled = current !in setOf(CHATS, REGISTER, WELCOME, RESTORE), onBack = back)
    val versions by remember { container.store.observePictures() }.collectAsStateWithLifecycle(emptyMap())
    val names by remember { container.store.observeNames() }.collectAsStateWithLifecycle(emptyMap())
    val cache = remember { LruCache<String, Bitmap>(80) }
    val pictures = remember(versions) { Pictures(versions, cache, container.store::picture) }
    val bottomBar = @Composable { BottomBar(current) { route = it } }
    CompositionLocalProvider(LocalPictures provides pictures, LocalNames provides names) { WithBackdrop(container, current in setOf(CHATS, CONTACTS, SETTINGS)) { states.SaveableStateProvider("$generation/$current") {
        when {
            current == WELCOME -> WelcomeScreen(onAccepted = {
                container.settings.consented = true
                route = REGISTER
            })
            current == REGISTER -> RegisterScreen(container, onRestore = { route = RESTORE }, onDone = { route = CHATS })
            current == RESTORE -> RestoreScreen(container, onBack = { route = REGISTER }, onDone = { route = CHATS })
            current == BACKUP -> BackupScreen(container, onBack = back)
            current == LICENSES -> LicensesScreen(onBack = back)
            current == CHATS -> ChatListScreen(
                container, bottomBar, onAdd = { route = ADD }, onBackup = { route = BACKUP },
                onHidden = {
                    container.door.open()
                    inside = true
                    route = HIDDEN
                },
                onShowCode = { route = OWN_CODE + CHATS }, onScan = {
                    // Sonst wüsste der Bildschirm noch vom letzten Mal, dass die Kamera schon offen war.
                    states.removeState("$generation/$ADD_SCAN")
                    route = ADD_SCAN
                },
                onInvite = { route = INVITE_FROM_START }, onShareMoment = { route = MOMENT },
                onOpen = { route = CHAT + it },
            )
            current == MOMENT -> ShareMomentScreen(container, onDone = back)
            current == HIDDEN -> HiddenScreen(container, onBack = back, onOpen = { route = CHAT + it })
            current == CONTACTS -> ContactsScreen(
                container, bottomBar, onAdd = { route = ADD }, onOpen = { route = CHAT + it },
            )
            current == SETTINGS -> SettingsScreen(
                container, bottomBar, onPage = { route = SETTINGS_PAGE + it }, onBackup = { route = BACKUP },
                onCode = { route = OWN_CODE + SETTINGS },
            )
            current.startsWith(SETTINGS_PAGE) -> SettingsPageScreen(
                container, SettingsPage.valueOf(current.removePrefix(SETTINGS_PAGE)), deviceSecure, onBack = back,
                onWallpaper = { route = WALLPAPER }, onAppWallpaper = { route = WALLPAPER + Wallpapers.APP }, onLicenses = { route = LICENSES },
            )
            current.startsWith(OWN_CODE) -> OwnCodeScreen(container, onBack = back)
            current.startsWith(WALLPAPER) -> WallpaperScreen(container, current.removePrefix(WALLPAPER).ifEmpty { null }, onDone = back)
            current == ADD || current == ADD_SCAN -> AddContactScreen(
                container, onBack = back, onAdded = { route = CHAT + it }, onGroup = { route = NEW_GROUP }, onInvite = { route = INVITE },
                scanNow = current == ADD_SCAN,
            )
            current == INVITE || current == INVITE_FROM_START -> InviteScreen(container, onBack = back, onJoined = { route = CHAT + it })
            current == NEW_GROUP -> PickMembersScreen(container, null, onBack = back, onDone = { route = CHAT + it })
            current.startsWith(ADD_MEMBERS) -> PickMembersScreen(
                container, current.removePrefix(ADD_MEMBERS), onBack = back, onDone = { route = CONTACT + it },
            )
            current.startsWith(CHAT) -> ChatScreen(
                container, current.removePrefix(CHAT), onBack = back,
                onVerify = { route = VERIFY + current.removePrefix(CHAT) },
                onContact = { route = CONTACT + current.removePrefix(CHAT) },
            )
            current.startsWith("$CONTACT#") -> GroupScreen(
                container, current.removePrefix("$CONTACT#"), onBack = back,
                onAdd = { route = ADD_MEMBERS + current.removePrefix("$CONTACT#") }, onOpen = { route = CHAT + it },
                onVerify = { route = VERIFY + it }, onGone = { route = CHATS },
                onWallpaper = { route = WALLPAPER + current.removePrefix(CONTACT) },
            )
            current.startsWith(CONTACT) -> ContactScreen(
                container, current.removePrefix(CONTACT), onBack = back,
                onVerify = { route = VERIFY + current.removePrefix(CONTACT) },
                onWallpaper = { route = WALLPAPER + current.removePrefix(CONTACT) },
            )
            current.startsWith(VERIFY) -> VerifyScreen(container, current.removePrefix(VERIFY), onBack = back)
        }
    } } }
}

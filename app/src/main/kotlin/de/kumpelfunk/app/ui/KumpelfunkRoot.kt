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

private const val WELCOME = "welcome"
private const val REGISTER = "register"
private const val CONTACT = "contact/"
const val CHATS = "chats"
const val CONTACTS = "contacts"
private const val ADD = "add"
const val SETTINGS = "settings"
private const val CHAT = "chat/"
private const val VERIFY = "verify/"
private const val WALLPAPER = "wallpaper/"
private const val NEW_GROUP = "newgroup"
private const val ADD_MEMBERS = "members/"

/** Zeigt den aktuellen Bildschirm. „Zurück“ führt zur Chatliste, vom Prüfen zum Chat. */
@Composable
fun KumpelfunkRoot(
    container: AppContainer,
    deviceSecure: Boolean = true,
    openChat: MutableState<String?> = remember { mutableStateOf(null) },
) {
    var route by rememberSaveable { mutableStateOf<String?>(null) }
    val states = rememberSaveableStateHolder()
    var generation by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        container.store.observeAccount().collect { account ->
            if (account != null) {
                if (route == null) route = CHATS
            } else if (route !in setOf(WELCOME, REGISTER)) {
                // Beim ersten Start oder nachdem das Konto gelöscht wurde. Entwürfe gehören dann auch weg.
                if (route != null) generation++
                route = if (container.settings.consented) REGISTER else WELCOME
            }
        }
    }
    LaunchedEffect(route) {
        withContext(Dispatchers.IO) { container.connect() }
    }

    // Antippen einer Benachrichtigung führt direkt in den Chat.
    LaunchedEffect(openChat.value, route == null) {
        val chat = openChat.value ?: return@LaunchedEffect
        if (route == null || route == REGISTER || route == WELCOME) return@LaunchedEffect
        route = CHAT + chat
        openChat.value = null
    }

    val current = route ?: return
    val back = {
        route = when {
            current.startsWith(VERIFY) -> CHAT + current.removePrefix(VERIFY)
            current.startsWith(CONTACT) -> CHAT + current.removePrefix(CONTACT)
            current.startsWith(ADD_MEMBERS) -> "$CONTACT#" + current.removePrefix(ADD_MEMBERS)
            current == NEW_GROUP -> ADD
            current == WALLPAPER -> SETTINGS
            current.startsWith(WALLPAPER) -> CONTACT + current.removePrefix(WALLPAPER)
            else -> CHATS
        }
    }
    BackHandler(enabled = current != CHATS && current != REGISTER && current != WELCOME, onBack = back)
    val versions by remember { container.store.observePictures() }.collectAsStateWithLifecycle(emptyMap())
    val cache = remember { LruCache<String, Bitmap>(80) }
    val pictures = remember(versions) { Pictures(versions, cache, container.store::picture) }
    val bottomBar = @Composable { BottomBar(current) { route = it } }
    CompositionLocalProvider(LocalPictures provides pictures) { states.SaveableStateProvider("$generation/$current") {
        when {
            current == WELCOME -> WelcomeScreen(onAccepted = {
                container.settings.consented = true
                route = REGISTER
            })
            current == REGISTER -> RegisterScreen(container, onDone = { route = CHATS })
            current == CHATS -> ChatListScreen(
                container, bottomBar, onAdd = { route = ADD }, onOpen = { route = CHAT + it },
            )
            current == CONTACTS -> ContactsScreen(
                container, bottomBar, onAdd = { route = ADD }, onOpen = { route = CHAT + it },
            )
            current == SETTINGS -> SettingsScreen(container, deviceSecure, bottomBar, onWallpaper = { route = WALLPAPER })
            current.startsWith(WALLPAPER) -> WallpaperScreen(container, current.removePrefix(WALLPAPER).ifEmpty { null }, onDone = back)
            current == ADD -> AddContactScreen(container, onBack = back, onAdded = { route = CHAT + it }, onGroup = { route = NEW_GROUP })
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
    } }
}

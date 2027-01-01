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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import de.kumpelfunk.app.data.Wallpapers
import de.kumpelfunk.app.data.glows
import androidx.compose.runtime.collectAsState

/** Der Chat, dessen Inhalt oder Einstellungen dieser Bildschirm zeigt. Prüfen darf man auch aus einer gemeinsamen Gruppe. */
private fun chatOf(route: String): String? = when {
    route.startsWith(CHAT) -> route.removePrefix(CHAT)
    route.startsWith(CONTACT) -> route.removePrefix(CONTACT)
    route.startsWith(ADD_MEMBERS) -> "#" + route.removePrefix(ADD_MEMBERS)
    route.startsWith(WALLPAPER) -> route.removePrefix(WALLPAPER).takeIf { it.isNotEmpty() && it != Wallpapers.APP }
    route.startsWith(POLL) -> route.removePrefix(POLL)
    route.startsWith(MEETING) -> route.removePrefix(MEETING).substringBefore('/').takeIf { it.isNotEmpty() }
    else -> null
}

/** Zeigt den aktuellen Bildschirm. Wohin „Zurück“ führt, sagt [backFrom]. */
@Composable
fun KumpelfunkRoot(
    container: AppContainer,
    deviceSecure: Boolean = true,
    openChat: MutableState<String?> = remember { mutableStateOf(null) },
    shared: MutableStateFlow<String?> = remember { MutableStateFlow(null) },
) {
    var route by rememberSaveable { mutableStateOf<String?>(null) }
    /** Über den Geheimcode hineingegangen. Dann gehört jeder weitere Bildschirm dazu, bis man wieder in der Liste ist. */
    var inside by rememberSaveable { mutableStateOf(false) }
    /** Die Hauptseite, von der aus man hierher kam. */
    var from by rememberSaveable { mutableStateOf<String?>(null) }
    val style by container.settings.style.collectAsStateWithLifecycle()
    val glows = style.glows
    val open by container.door.open.collectAsState()
    val hidden by remember { container.store.observeHidden() }.collectAsStateWithLifecycle(null)
    val states = rememberSaveableStateHolder()
    var generation by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        container.store.observeAccount().collect { account ->
            if (account != null) {
                if (route == null) route = homePage(container.settings.style.value.glows)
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
    var choosing by remember { mutableStateOf(false) }
    LaunchedEffect(route) {
        // Wer die Auswahl verlässt, egal wie, will den Text nicht mehr teilen. Er käme sonst später ungefragt wieder.
        if (choosing && route != SHARE) shared.value = null
        choosing = route == SHARE
    }

    // Antippen einer Benachrichtigung führt direkt in den Chat.
    LaunchedEffect(openChat.value, route == null) {
        val chat = openChat.value ?: return@LaunchedEffect
        if (route == null || route in setOf(REGISTER, WELCOME, RESTORE)) return@LaunchedEffect
        container.door.close()
        inside = false
        // Ein offener Moment ginge sonst beim Zurückkommen wieder auf.
        for (page in listOfNotNull(START, NEWS, CHATS, route?.takeIf(::isDraft))) states.removeState("$generation/$page")
        // Nach dem Entsperren steht die Auswahl noch da und holte sich die Seite gleich zurück.
        if (route == SHARE) shared.value = null
        route = CHAT + chat
        openChat.value = null
    }

    val sharing by shared.collectAsState()
    /** Chat und Text, bis er im Eingabefeld steht. */
    var handed by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(sharing, route == null) {
        if (shared.value == null || route == null) return@LaunchedEffect
        // Ohne Konto gibt es niemanden, dem man es schicken könnte.
        if (route in setOf(REGISTER, WELCOME, RESTORE)) return@LaunchedEffect shared.run { value = null }
        container.door.close()
        inside = false
        for (page in listOfNotNull(START, NEWS, CHATS, route?.takeIf(::isDraft))) states.removeState("$generation/$page")
        route = SHARE
    }

    val wanted = mainPage(route ?: return, glows)
    val chat = chatOf(wanted)
    // Beim ersten Bild nach dem Start ist noch nicht bekannt, was versteckt ist.
    if (chat != null && hidden == null) return
    val shut = !open && (inside || wanted == HIDDEN || chat != null && chat in hidden.orEmpty())
    val current = if (shut) CHATS else wanted
    LaunchedEffect(shut, wanted) {
        if (shut) {
            // Titel und Ort eines Treffens oder eine Frage sollen nicht im gemerkten Zustand liegen bleiben.
            if (isDraft(wanted)) states.removeState("$generation/$wanted")
            route = CHATS
        }
        if (current in MAIN_PAGES) {
            from = current
            inside = false
            container.door.close()
        }
    }
    /** Die Glocke fängt jedes Mal neu an, sonst stünde schon Gesehenes wieder unter „Neu“. */
    val go = { page: String ->
        if (page == NEWS) states.removeState("$generation/$NEWS")
        route = page
    }
    val back = {
        if (isDraft(current)) states.removeState("$generation/$current")
        route = backFrom(current, from, toHidden = inside && chat in hidden.orEmpty(), glows)
    }
    BackHandler(enabled = current !in setOf(homePage(glows), REGISTER, WELCOME, RESTORE), onBack = back)
    val versions by remember { container.store.observePictures() }.collectAsStateWithLifecycle(emptyMap())
    val names by remember { container.store.observeNames() }.collectAsStateWithLifecycle(emptyMap())
    val cache = remember { LruCache<String, Bitmap>(80) }
    val pictures = remember(versions) { Pictures(versions, cache, container.store::picture) }
    val bottomBar = @Composable { if (glows) GlowBar(container, current) { route = it } else BottomBar(current) { route = it } }
    CompositionLocalProvider(LocalPictures provides pictures, LocalNames provides names) { WithBackdrop(
        container, current in MAIN_PAGES, glow = glows && (current in MAIN_PAGES || current == NEWS || current == CLIP_NEW || current == MY_CLIPS || current.startsWith(MEETING) || current.startsWith(POLL) || current.startsWith(CONTACT) && !current.startsWith("$CONTACT#")),
    ) { states.SaveableStateProvider("$generation/$current") {
        when {
            current == WELCOME -> WelcomeScreen(onAccepted = {
                container.settings.consented = true
                route = REGISTER
            })
            current == REGISTER -> RegisterScreen(container, onRestore = { route = RESTORE }, onDone = { route = homePage(glows) })
            current == RESTORE -> RestoreScreen(container, onBack = { route = REGISTER }, onDone = { route = homePage(glows) })
            current == BACKUP -> BackupScreen(container, onBack = back)
            current == LICENSES -> LicensesScreen(onBack = back)
            current == START -> HomeScreen(
                container, bottomBar, onPage = go, onBackup = { route = BACKUP }, onShowCode = { route = OWN_CODE + START },
                onScan = {
                    states.removeState("$generation/$ADD_SCAN")
                    route = ADD_SCAN
                },
                onInvite = { route = INVITE_FROM_START }, onOpen = { route = CHAT + it },
            )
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
                onOpen = { route = CHAT + it }, onPage = go,
            )
            current == CALENDAR -> CalendarScreen(
                container, bottomBar, onPage = go,
                onNew = {
                    // Sonst stünde noch das letzte Treffen da.
                    states.removeState("$generation/$MEETING")
                    route = MEETING
                },
                onOpen = { route = CHAT + it }, onBack = back,
            )
            current == NEWS -> NewsScreen(container, onBack = back, onPage = go, onOpen = { route = CHAT + it })
            current.startsWith(MEETING) -> current.removePrefix(MEETING).let { rest ->
                NewMeetingScreen(container, rest.substringBefore('/').ifEmpty { null }, rest.substringAfter('/', "").ifEmpty { null }, onBack = back, onDone = back)
            }
            current.startsWith(POLL) -> NewPollScreen(container, current.removePrefix(POLL), onBack = back, onDone = back)
            current == SHARE -> {
                val leave = {
                    shared.value = null
                    back()
                }
                BackHandler(onBack = leave)
                // Nach einem Neustart der App ist der Text weg.
                val text = sharing ?: return@SaveableStateProvider LaunchedEffect(Unit) { back() }
                ShareScreen(container, text, onBack = leave) {
                    handed = it to text
                    shared.value = null
                    route = CHAT + it
                }
            }
            current == MOMENT -> ShareMomentScreen(container, onDone = back)
            current == CLIP_NEW -> ShareClipScreen(container, onBack = back, onShared = { route = MY_CLIPS })
            current == MY_CLIPS -> MyClipsScreen(container, onBack = back, onOpen = { route = MY_CLIP + it }, onNew = { route = CLIP_NEW })
            current.startsWith(MY_CLIP) -> ClipsScreen(container, current.removePrefix(MY_CLIP), own = true, onClose = back, onShare = {})
            current.startsWith(CLIPS) -> ClipsScreen(
                container, current.removePrefix(CLIPS), own = false, onClose = back,
                onShare = {
                    states.removeState("$generation/$current")
                    route = CLIP_NEW
                },
            )
            current == HIDDEN -> HiddenScreen(container, onBack = back, onOpen = { route = CHAT + it })
            current == CONTACTS -> ContactsScreen(
                container, bottomBar, onAdd = { route = ADD }, onOpen = { route = CHAT + it }, onPage = go,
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
                shared = handed?.takeIf { it.first == current.removePrefix(CHAT) }?.second, onShared = { handed = null },
                onMeeting = { id ->
                    val to = MEETING + current.removePrefix(CHAT) + if (id == null) "" else "/$id"
                    states.removeState("$generation/$to")
                    route = to
                },
                onPoll = {
                    val to = POLL + current.removePrefix(CHAT)
                    states.removeState("$generation/$to")
                    route = to
                },
            )
            current.startsWith("$CONTACT#") -> GroupScreen(
                container, current.removePrefix("$CONTACT#"), onBack = back,
                onAdd = { route = ADD_MEMBERS + current.removePrefix("$CONTACT#") }, onOpen = { route = CHAT + it },
                onVerify = { route = VERIFY + it }, onGone = { route = homePage(glows) },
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

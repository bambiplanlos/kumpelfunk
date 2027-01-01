package de.kumpelfunk.app.ui

import de.kumpelfunk.app.data.Wallpapers

internal const val WELCOME = "welcome"
internal const val REGISTER = "register"
internal const val RESTORE = "restore"
internal const val BACKUP = "backup"
internal const val LICENSES = "licenses"
internal const val CONTACT = "contact/"
const val CHATS = "chats"
const val CONTACTS = "contacts"
internal const val ADD = "add"
/** Öffnet gleich die Kamera. */
internal const val ADD_SCAN = "add/scan"
/** Dahinter steht, wohin „Zurück“ führt. */
internal const val OWN_CODE = "owncode/"
internal const val INVITE = "invite"
internal const val INVITE_FROM_START = "invite/start"
const val SETTINGS = "settings"
internal const val SETTINGS_PAGE = "settings/"
internal const val CHAT = "chat/"
internal const val VERIFY = "verify/"
internal const val WALLPAPER = "wallpaper/"
internal const val NEW_GROUP = "newgroup"
internal const val ADD_MEMBERS = "members/"
internal const val HIDDEN = "hidden"
internal const val MOMENT = "moment"
internal const val CLIP_NEW = "clip/new"
/** Dahinter, mit welchem es losgeht. */
internal const val CLIPS = "clips/"
internal const val MY_CLIPS = "myclips"
/** Dahinter die Kennung eines eigenen. */
internal const val MY_CLIP = "myclips/"
/** Nur in den leuchtenden Stilen, siehe [mainPage]. */
const val START = "start"
const val CALENDAR = "calendar"
/** Nur in den leuchtenden Stilen. */
const val NEWS = "news"
/** Text aus einer anderen App, für den noch ein Chat fehlt. */
internal const val SHARE = "share"
/** Dahinter der Chat, zu dem das Treffen gehört, und zum Ändern dessen Kennung. Ohne beides wählt man selbst. */
internal const val MEETING = "meeting/"

/** Dahinter der Chat, für den die Umfrage ist. */
internal const val POLL = "poll/"

/** Angefangenes, von dem nach dem Verlassen nichts im gemerkten Zustand bleiben soll. */
internal fun isDraft(route: String) = route.startsWith(MEETING) || route.startsWith(POLL) || route.startsWith(CLIPS) || route.startsWith(MY_CLIP)

/** Hier stehen die Leiste und nie etwas Verstecktes. Wer hierher kommt, hat den versteckten Bereich verlassen. */
val MAIN_PAGES = setOf(START, CHATS, CALENDAR, CONTACTS, SETTINGS)

/** Die erste Seite. Von ihr aus beendet „Zurück“ die App. */
fun homePage(glows: Boolean): String = if (glows) START else CHATS

/** Startseite und Glocke können noch gemerkt sein, wenn der Stil sie nicht mehr kennt. */
fun mainPage(route: String, glows: Boolean): String = if (route == START || route == NEWS && !glows) homePage(glows) else route

/** [from] ist die letzte Hauptseite. [toHidden]: Der Chat [route] wurde aus den versteckten geöffnet. */
fun backFrom(route: String, from: String?, toHidden: Boolean, glows: Boolean): String = mainPage(
    when {
        route.startsWith(VERIFY) -> CHAT + route.removePrefix(VERIFY)
        route.startsWith(CONTACT) -> CHAT + route.removePrefix(CONTACT)
        route.startsWith(ADD_MEMBERS) -> "$CONTACT#" + route.removePrefix(ADD_MEMBERS)
        route == NEW_GROUP || route == INVITE -> ADD
        route == WALLPAPER || route == WALLPAPER + Wallpapers.APP -> SETTINGS_PAGE + SettingsPage.APPEARANCE
        route == LICENSES -> SETTINGS_PAGE + SettingsPage.HELP
        route == BACKUP || route.startsWith(SETTINGS_PAGE) -> SETTINGS
        route.startsWith(OWN_CODE) -> route.removePrefix(OWN_CODE)
        route.startsWith(WALLPAPER) -> CONTACT + route.removePrefix(WALLPAPER)
        route.startsWith(POLL) -> CHAT + route.removePrefix(POLL)
        route == MEETING -> CALENDAR
        route.startsWith(MY_CLIP) -> MY_CLIPS
        route.startsWith(MEETING) -> CHAT + route.removePrefix(MEETING).substringBefore('/')
        route.startsWith(CHAT) && toHidden -> HIDDEN
        route == HIDDEN || !glows && (route == CALENDAR || from != CALENDAR) -> CHATS
        route in MAIN_PAGES || from !in MAIN_PAGES -> START
        else -> from!!
    }, glows,
)

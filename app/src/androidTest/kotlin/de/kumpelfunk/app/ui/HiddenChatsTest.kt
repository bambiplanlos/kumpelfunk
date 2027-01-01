package de.kumpelfunk.app.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.MessageState
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import androidx.compose.runtime.CompositionLocalProvider
import de.kumpelfunk.core.crypto.ContactCode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.After
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class HiddenChatsTest {
    @get:Rule
    val compose = createComposeRule(testContext())
    private val screen = TestScreen(compose)
    private val api = FakeServerApi()
    private val container = testContainer(api)
    private val store = container.store
    private var scan: ScanResult = ScanResult.Cancelled
    private val openChat = mutableStateOf<String?>(null)
    private val group = Group("0123456789abcdef", "Wandern", listOf("anna", "bob", "carla"), "carla", 1)

    @After
    fun closeScreen() = screen.close()

    private fun start() {
        for (name in listOf("bob", "carla")) store.saveContact(Contact(name, "acc", ByteArray(33)))
        store.saveGroup(group)
        store.saveMessage(message("1", "Treffen am Hafen", MessageState.RECEIVED))
        store.saveMessage(message("2", "Hafen ist schön", MessageState.RECEIVED, chat = "carla"))
        screen.show {
            CompositionLocalProvider(LocalQrScanner provides { onResult -> { onResult(scan) } }) {
                KumpelfunkTheme { KumpelfunkRoot(container, openChat = openChat) }
            }
        }
        compose.await("carla")
    }

    private fun back() = compose.onNodeWithContentDescription("Zurück").performClick()

    /** Zurück in der Chatliste. carla bleibt immer stehen: Erst mit ihr ist die Liste gelesen, vorher fehlte jeder. */
    private fun list() {
        compose.await(APP_NAME)
        compose.await("carla")
    }

    private fun search(text: String) {
        compose.onNodeWithContentDescription("Suchen").performClick()
        compose.onNodeWithTag("search").performTextInput(text)
    }

    private fun unlock(code: String = "apfel77") {
        search(code)
        compose.await("Versteckte Chats")
    }

    private fun gone(text: String) = compose.waitUntil(WAIT) { compose.count(text) == 0 }

    @Test
    fun versteckenSuchenOeffnenVerlassenZeigen() {
        start()
        compose.onNodeWithText("bob").performClick()
        compose.await("Treffen am Hafen")
        compose.onNodeWithText("bob").performClick()
        compose.awaitEnabled("Chat verstecken")
        compose.onNodeWithText("Chat verstecken").press()
        compose.await("Geheimcode festlegen")
        compose.await(STATUS_NOTE)
        compose.onNodeWithTag("code").performTextInput("Apfel77")
        compose.onNodeWithTag("confirm").assertIsNotEnabled()
        compose.onNodeWithTag("codeAgain").performTextInput("apfel78")
        compose.onNodeWithTag("confirm").assertIsNotEnabled()
        compose.onNodeWithTag("codeAgain").performTextReplacement("apfel77")
        compose.onNodeWithTag("confirm").press()

        // Von selbst zurück in der Liste, und dort fehlt er.
        list()
        gone("bob")
        assertTrue(store.isHidden("bob"))
        compose.onNodeWithTag("tab/contacts").performClick()
        compose.await("carla")
        assertEquals(0, compose.count("bob"))
        compose.onNodeWithTag("tab/chats").performClick()
        list()
        search("Hafen")
        compose.await("Hafen ist schön")
        assertEquals(0, compose.count("Treffen am Hafen"))
        compose.onNodeWithTag("search").performTextReplacement("bob")
        compose.await("Nichts gefunden")
        compose.onNodeWithTag("search").performTextReplacement("APFEL77")
        compose.await("Versteckte Chats")
        compose.await("bob")
        assertEquals(0, compose.count("carla"))

        // Aus dem Chat zurück in die versteckte Liste, beim Verlassen der App zu.
        compose.onNodeWithText("bob").performClick()
        compose.await("Treffen am Hafen")
        back()
        compose.await("Versteckte Chats")
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        compose.await("Treffen am Hafen")
        container.door.onLeave()
        list()
        assertEquals(0, compose.count("Treffen am Hafen"))
        assertEquals(0, compose.count("bob"))

        unlock()
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        compose.await("Treffen am Hafen")
        compose.onNodeWithText("bob").performClick()
        compose.awaitEnabled("Chat nicht mehr verstecken")
        compose.onNodeWithText("Chat nicht mehr verstecken").press()
        compose.await("Chat verstecken")
        back()
        compose.await("Treffen am Hafen")
        back()
        list()
        compose.await("bob")
        assertFalse(container.door.open.value)
    }

    @Test
    fun gruppeVersteckenUndZurueckSchliesst() {
        start()
        store.saveHiddenCode("apfel77")
        compose.onNodeWithText("Wandern").performClick()
        compose.waitUntil(WAIT) { compose.count(APP_NAME) == 0 && compose.count("Wandern") == 1 }
        compose.onNodeWithText("Wandern").performClick()
        compose.awaitEnabled("Chat verstecken")
        compose.onNodeWithText("Chat verstecken").press()
        compose.await("Chat verstecken?")
        assertTrue(compose.texts().none { "Status" in it })
        compose.onNodeWithTag("confirm").press()
        list()
        gone("Wandern")
        unlock()
        compose.await("Wandern")
        back()
        list()
        assertFalse(container.door.open.value)
        assertEquals(0, compose.count("Wandern"))
    }

    @Test
    fun keinWegFuehrtAmCodeVorbei() {
        store.saveHiddenCode("apfel77")
        start()
        store.setHidden("bob", true)
        gone("bob")
        // Eine alte Mitteilung, und jemand scannt den Code noch einmal.
        compose.runOnIdle { openChat.value = "bob" }
        compose.waitUntil(WAIT) { openChat.value == null }
        list()
        assertEquals(0, compose.count("Treffen am Hafen"))
        compose.onNodeWithText("Neuer Chat").performClick()
        scan = ScanResult.Code(ContactCode.encode("bob", ByteArray(33), "Bob"))
        compose.onNodeWithText("Code scannen").press()
        list()
        assertEquals(0, compose.count("Treffen am Hafen"))
        // Aus der gemeinsamen Gruppe heraus.
        compose.onNodeWithText("Wandern").performClick()
        compose.waitUntil(WAIT) { compose.count(APP_NAME) == 0 && compose.count("Wandern") == 1 }
        compose.onNodeWithText("Wandern").performClick()
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("member/bob").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag("member/bob").press()
        compose.onNodeWithText("Nachricht schreiben").press()
        list()
        assertEquals(0, compose.count("Treffen am Hafen"))
        assertTrue(store.isHidden("bob"))
        // Mitglieder für eine neue Gruppe.
        compose.onNodeWithText("Neuer Chat").performClick()
        compose.onNodeWithText("Neue Gruppe").press()
        compose.await("carla")
        assertEquals(0, compose.count("bob"))
    }

    @Test
    fun codeAendern() {
        store.saveHiddenCode("apfel77")
        start()
        unlock()
        compose.await("Hier ist gerade nichts versteckt.")
        compose.onNodeWithContentDescription("Geheimcode ändern").performClick()
        compose.onNodeWithTag("code").performTextInput("birne88")
        compose.onNodeWithTag("codeAgain").performTextInput("birne88")
        compose.onNodeWithTag("confirm").press()
        compose.waitUntil(WAIT) { store.isHiddenCode("birne88") }
        assertFalse(store.isHiddenCode("apfel77"))
    }

    @Test
    fun codeVergessenLoeschtVerstecktes() {
        store.saveHiddenCode("apfel77")
        start()
        store.setHidden("bob", true)
        store.setHidden(group.chat, true)
        compose.openSettings(SettingsPage.PRIVACY)
        compose.onNodeWithText("Versteckte Chats").press()
        compose.onNodeWithText("Code vergessen").press()
        compose.onNodeWithTag("confirm").press()
        compose.waitUntil(WAIT) { !store.hasHiddenCode() }
        assertTrue(store.messages("bob").isEmpty())
        assertFalse(store.contact("bob")!!.listed)
        assertNull(store.group(group.id))
        assertEquals(1, store.messages("carla").size)
        back()
        compose.onNodeWithTag("tab/chats").performClick()
        compose.await("carla")
        assertEquals(0, compose.count("bob") + compose.count("Wandern"))
    }

    /** Die Gruppe ist sichtbar, der Kumpel darin nicht. */
    @Test
    fun versteckterFaelltUeberGruppeNichtAuf() {
        start()
        store.saveHiddenCode("apfel77")
        store.saveMessage(message("3", "Komme zum Hafenfest", MessageState.RECEIVED, chat = group.chat, time = 2_000).copy(sender = "bob"))
        compose.await("bob: Komme zum Hafenfest")
        container.hide("bob", null)
        compose.await("Neue Nachricht")
        gone("bob")
        assertEquals(0, compose.count("bob: Komme zum Hafenfest"))
        search("Hafenfest")
        compose.await("Nachricht")
        compose.await("Wandern")
        // Im Suchfeld selbst steht das Wort natürlich.
        assertTrue(compose.texts().none { "bob" in it || "Komme" in it }, "${compose.texts()}")
    }
}

private const val STATUS_NOTE =
    "Teilst du deinen Status, bekommt dein Gegenüber keinen neuen mehr. Der letzte verschwindet spätestens nach 24 Stunden. Unser Server kann erkennen, dass es keinen mehr bekommt. Momente dieses Kontakts verschwinden bei dir, und neue von dir bekommt er nicht mehr. Schon erhaltene kann er noch bis zu 24 Stunden sehen. Auch seine Clips verschwinden bei dir. Deine behält er bis zu 7 Tage, neue bekommt er nicht. Treffen aus diesem Chat stehen nicht mehr im Kalender, und du wirst nicht an sie erinnert. Deine Interessen behält dein Gegenüber, Änderungen bekommt es nicht mehr."

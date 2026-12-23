package de.kumpelfunk.app.ui

import android.view.KeyEvent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import de.kumpelfunk.app.data.TextSize
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.currentReactions
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test

// Ohne diesen Dispatcher liefen Effekte nach withContext im Hintergrund-Thread weiter, anders als in der App.
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class ChatScreensTest {
    @get:Rule
    val compose = createComposeRule(StandardTestDispatcher())
    private val screen = TestScreen(compose)

    @After
    fun closeScreen() = screen.close()

    private val api = FakeServerApi()
    private val container = testContainer(api)

    private fun show() = screen.show { KumpelfunkTheme { KumpelfunkRoot(container) } }
    private fun described(text: String) = compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes().size

    private fun openBob() {
        container.store.saveContact(Contact("bob"))
        show()
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        compose.waitUntil(WAIT) { described("Sprachnachricht aufnehmen") == 1 }
    }

    @Test
    fun chatlisteZeigtVorschauUndUngelesene() {
        container.store.saveContact(Contact("bob", verified = true))
        container.store.saveMessage(message("1", "Moin", MessageState.RECEIVED))
        container.store.saveMessage(message("2", "Bis später!", MessageState.RECEIVED))
        show()
        compose.await("Bis später!")
        compose.onNodeWithText("2", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("geprüft", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("bob").performClick()
        compose.await("Moin")
        compose.waitUntil(WAIT) { container.store.messages("bob").all { it.read } }
    }

    @Test
    fun jederZustandIstErkennbar() {
        val states = listOf(
            MessageState.WAITING, MessageState.SENT, MessageState.DELIVERED, MessageState.NOT_DELIVERED,
            MessageState.BLOCKED_KEY_CHANGE,
        )
        for (state in states) container.store.saveMessage(message(state.name, state.name, state))
        container.store.saveMessage(message("x", null, MessageState.UNDECRYPTABLE))
        openBob()
        compose.await("WAITING")
        for (sign in listOf("wartet", "gesendet", "zugestellt")) assertEquals(1, described(sign), sign)
        compose.onNodeWithText("Nicht zugestellt. Erneut senden").assertIsDisplayed()
        compose.onNodeWithText("Wartet auf deine Bestätigung").assertIsDisplayed()
        compose.onNodeWithText("Diese Nachricht konnte nicht entschlüsselt werden.").assertIsDisplayed()
    }

    @Test
    fun leereUndZuLangeNachrichtenLassenSichNichtSenden() {
        openBob()
        val send = compose.onNodeWithContentDescription("Senden")
        assertEquals(0, described("Senden"))
        compose.onNodeWithTag("message").performTextInput("   ")
        send.assertIsNotEnabled()
        compose.onNodeWithTag("message").performTextReplacement("x".repeat(10_001))
        send.assertIsNotEnabled()
        compose.onNodeWithText("Zu lang: 10.001 von 10.000 Zeichen").assertIsDisplayed()
        compose.onNodeWithTag("message").performTextReplacement("Moin")
        send.assertIsEnabled().performClick()
        compose.waitUntil(WAIT) { container.store.messages("bob").size == 1 }
        compose.await("Moin")
    }

    private fun awaitDisplayed(text: String) = try {
        compose.waitUntil(WAIT) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 && compose.onNodeWithText(text).isDisplayed() }
    } catch (e: ComposeTimeoutException) {
        val visible = (1..43).map { "alt $it" }.filter { compose.count(it) == 1 && compose.onNodeWithText(it).isDisplayed() }
        throw AssertionError("$text fehlt, sichtbar: $visible", e)
    }

    @Test
    fun neueNachrichtenBleibenImVollenChatSichtbar() {
        for (n in 1..40) container.store.saveMessage(message("$n", "alt $n", MessageState.RECEIVED))
        openBob()
        compose.await("alt 40")
        container.store.saveMessage(message("41", "neu empfangen", MessageState.RECEIVED))
        compose.await("neu empfangen")
        compose.onNodeWithText("neu empfangen").assertIsDisplayed()

        compose.onNodeWithTag("messages").performScrollToIndex(35)
        awaitDisplayed("alt 5")
        container.store.saveMessage(message("42", "stört nicht", MessageState.RECEIVED))
        compose.waitUntil(WAIT) { container.store.messages("bob").all { it.read } }
        awaitDisplayed("alt 5")

        compose.onNodeWithTag("message").performTextInput("eigene")
        compose.onNodeWithContentDescription("Senden").performClick()
        compose.waitUntil(WAIT) { container.store.messages("bob").size == 43 }
        compose.waitUntil(WAIT) { compose.count("stört nicht") == 1 }
        awaitDisplayed("eigene")
    }

    /** Oben links, denn in der Mitte kann der Knopf „Erneut senden“ liegen. */
    private fun longPress(text: String) = compose.onNodeWithText(text).performTouchInput { longClick(Offset(20.dp.toPx(), 14.dp.toPx())) }
    private fun reactions() = currentReactions(container.store.reactions("bob"))

    @Test
    fun langesDrueckenReagiertErsetztUndNimmtZurueck() {
        // Ohne Konto gälte die Reaktion als nicht zugestellt und verschwände wieder.
        api.addUser("bob")
        container.store.saveMessage(message("1", "Moin", MessageState.RECEIVED))
        openBob()
        compose.await("Moin")
        for ((emoji, expected) in listOf("👍" to "👍", "❤️" to "❤️", "❤️" to null)) {
            longPress("Moin")
            compose.waitUntil(WAIT) { described("Mit $emoji reagieren") == 1 }
            compose.onNodeWithContentDescription("Mit $emoji reagieren").performClick()
            compose.waitUntil(WAIT) { reactions()["1"]?.own == expected }
            compose.waitUntil(WAIT) { described("Deine Reaktion: $emoji") == if (expected == null) 0 else 1 }
        }
        assertEquals(1, container.store.messages("bob").size)
    }

    @Test
    fun fremdeReaktionErscheintUndGiltAlsGelesen() {
        container.store.saveMessage(message("1", "Moin", MessageState.DELIVERED))
        container.store.saveMessage(message("r", null, MessageState.RECEIVED).copy(content = Content.Reaction("1", "😂")))
        openBob()
        compose.waitUntil(WAIT) { described("bob reagiert mit 😂") == 1 }
        compose.waitUntil(WAIT) { container.store.reactions("bob").all { it.read } }
    }

    @Test
    fun antwortenUeberMenueUndWischen() {
        container.store.saveMessage(message("1", "Kommst du?", MessageState.RECEIVED))
        openBob()
        compose.await("Kommst du?")
        longPress("Kommst du?")
        compose.await("Antworten")
        compose.onNodeWithText("Antworten").performClick()
        compose.waitUntil(WAIT) { described("Antwort abbrechen") == 1 }
        compose.onNodeWithContentDescription("Antwort abbrechen").performClick()
        compose.waitUntil(WAIT) { described("Antwort abbrechen") == 0 }

        compose.onNodeWithText("Kommst du?").performTouchInput { swipeRight(left, left + 120.dp.toPx()) }
        compose.waitUntil(WAIT) { described("Antwort abbrechen") == 1 }
        compose.onNodeWithTag("message").performTextInput("Ja klar")
        compose.onNodeWithContentDescription("Senden").performClick()
        compose.waitUntil(WAIT) { container.store.messages("bob").size == 2 }
        assertEquals("1", container.store.messages("bob").last().content?.replyTo)
        compose.waitUntil(WAIT) { described("Antwort abbrechen") == 0 }
        // Einmal als Nachricht, einmal als Zitat.
        compose.waitUntil(WAIT) { compose.count("Kommst du?") == 2 }
        container.store.deleteMessage(container.store.messages("bob").first())
        compose.await("Nachricht nicht mehr da")
        assertEquals(0, compose.count("Kommst du?"))
    }

    @Test
    fun zitatSpringtZurNachricht() {
        for (n in 1..40) container.store.saveMessage(message("$n", "alt $n", MessageState.RECEIVED))
        container.store.saveMessage(message("41", null, MessageState.RECEIVED).copy(content = Content.Text("dazu", replyTo = "5")))
        openBob()
        compose.await("dazu")
        longPress("alt 5")
        compose.await("Kopieren")
        compose.onNodeWithText("Kopieren").performClick()
        compose.waitUntil(WAIT) { compose.count("Kopieren") == 0 }
        compose.onNodeWithText("alt 5").performClick()
        compose.waitUntil(WAIT) { compose.count("alt 6") == 1 && compose.count("dazu") == 0 }
        awaitDisplayed("alt 5")
    }

    @Test
    fun nichtZugestellteUndBlockierteLassenSichNurKopieren() {
        container.store.saveMessage(message("1", "ging nicht", MessageState.NOT_DELIVERED))
        openBob()
        compose.await("ging nicht")
        longPress("ging nicht")
        compose.await("Kopieren")
        assertEquals(0, compose.count("Antworten") + described("Mit 👍 reagieren"))
        compose.onNodeWithText("Kopieren").performClick()
        container.store.saveMessage(message("2", "von bob", MessageState.RECEIVED))
        container.store.saveContact(Contact("bob", blocked = true))
        compose.await("Du hast bob blockiert.")
        compose.await("von bob")
        longPress("von bob")
        compose.await("Kopieren")
        assertEquals(0, compose.count("Antworten") + described("Mit 👍 reagieren"))
    }

    @Test
    fun leisteWechseltSeitenUndFehltImChat() {
        container.store.saveContact(Contact("bob", blocked = true))
        show()
        compose.await("bob")
        compose.onNodeWithTag("tab/contacts").performClick()
        compose.await("Blockiert")
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.await("Neuer Chat")
        compose.onNodeWithTag("tab/settings").performClick()
        compose.await("Kennung deines Kontos: anna")
        compose.onNodeWithTag("tab/contacts").performClick()
        compose.await("Blockiert")
        compose.onNodeWithText("bob").performClick()
        compose.await("Du hast bob blockiert.")
        compose.onNodeWithTag("tab/chats").assertDoesNotExist()
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.await("Neuer Chat")
    }

    @Test
    fun filterZeigtNurPassendeUndErklaertLeere() {
        for (name in listOf("bob", "carla")) container.store.saveContact(Contact(name))
        container.store.saveMessage(message("1", "Moin", MessageState.RECEIVED))
        show()
        compose.await("carla")
        compose.onNodeWithText("Ungelesen 1").performClick()
        compose.waitUntil(WAIT) { compose.count("carla") == 0 }
        compose.onNodeWithText("bob").assertIsDisplayed()
        container.markRead("bob")
        compose.await("Alles gelesen")
        compose.onNodeWithText("Geprüft").performClick()
        compose.await("Noch kein Kontakt geprüft")
        compose.onNodeWithText("Alle").performClick()
        compose.await("carla")
    }

    @Test
    fun sucheFindetNamenUndNachrichten() {
        for (name in listOf("bob", "carla")) container.store.saveContact(Contact(name))
        container.store.saveMessage(message("1", "Treffen am See", MessageState.RECEIVED))
        container.store.saveMessage(message("2", "zuletzt", MessageState.RECEIVED))
        show()
        compose.await("carla")
        compose.onNodeWithContentDescription("Suchen").performClick()
        compose.onNodeWithTag("search").performTextInput("SEE")
        compose.await("Treffen am See")
        assertEquals(0, compose.count("carla"))
        compose.onNodeWithTag("search").performTextReplacement("car")
        compose.await("carla")
        compose.onNodeWithTag("search").performTextReplacement("%")
        compose.await("Nichts gefunden")
        compose.onNodeWithContentDescription("Suche schließen").performClick()
        compose.await("zuletzt")
    }

    @Test
    fun trennerZeigenDenTag() {
        val now = System.currentTimeMillis()
        val day = 24 * 60 * 60_000L
        container.store.saveMessage(message("1", "vorgestern oder so", MessageState.RECEIVED, time = now - 40 * day))
        container.store.saveMessage(message("2", "eins", MessageState.RECEIVED, time = now - 1))
        container.store.saveMessage(message("3", "zwei", MessageState.RECEIVED, time = now))
        openBob()
        compose.await("zwei")
        assertEquals(1, compose.count("Heute"))
        assertEquals(0, compose.count("Gestern"))
    }

    @Test
    fun sehrGrosseSchriftBleibtBedienbar() {
        container.settings.setTextSize(TextSize.HUGE)
        container.store.saveContact(Contact("ein_ziemlich_langer_name", verified = true, timer = 604_800))
        screen.show {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                KumpelfunkTheme(container.settings) { KumpelfunkRoot(container) }
            }
        }
        compose.await("ein_ziemlich_langer_name")
        for (tab in listOf("contacts", "settings", "chats")) {
            compose.onNodeWithTag("tab/$tab").assertIsDisplayed().performClick()
            compose.onNodeWithTag("tab/$tab").assertIsSelected()
        }
        compose.onNodeWithText("Neuer Chat").assertIsDisplayed()
        compose.onNodeWithText("ein_ziemlich_langer_name").performClick()
        compose.onNodeWithTag("message").assertIsDisplayed().performTextInput("Hallo")
        compose.onNodeWithContentDescription("Senden").assertIsDisplayed().performClick()
        compose.waitUntil(WAIT) { container.store.messages("ein_ziemlich_langer_name").size == 1 }
    }

    @Test
    fun entwurfUeberlebtDrehen() {
        container.store.saveContact(Contact("bob"))
        val restoration = StateRestorationTester(compose)
        restoration.setContent { if (screen.visible) KumpelfunkTheme { KumpelfunkRoot(container) } }
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        compose.onNodeWithTag("message").performTextInput("halb fertig")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("message").assertTextContains("halb fertig")
    }

    private fun request(name: String = "Uwe") {
        container.store.saveContact(Contact("fremd", name = name, request = true))
        container.store.saveMessage(message("r", "Kauf das!", MessageState.RECEIVED, chat = "fremd"))
        container.store.savePicture("fremd", byteArrayOf(1))
    }

    @Test
    fun anfrageZeigtNichtsBisZumAnnehmen() {
        request()
        show()
        compose.await("Uwe möchte dir schreiben")
        assertEquals(0, compose.count("Kauf das!") + compose.count("Noch keine Chats"))
        compose.onNodeWithTag("tab/contacts").performClick()
        compose.await("Noch keine Kontakte")
        compose.onNodeWithTag("tab/chats").performClick()
        compose.onNodeWithText("Annehmen").press()
        compose.await("Kauf das!")
        assertEquals(0, compose.count("Uwe möchte dir schreiben"))
    }

    @Test
    fun ablehnenBlockiertUndLoescht() {
        request()
        show()
        compose.await("Uwe möchte dir schreiben")
        compose.onNodeWithText("Ablehnen").press()
        compose.await("Noch keine Chats")
        assertEquals(listOf("fremd" to true), api.blocks.toList())
        assertEquals(emptyList(), container.store.messages("fremd"))
        assertEquals(null, container.store.picture("fremd"))
    }

    @Test
    fun chatEinerAnfrageVerraetNichts() {
        request()
        val open = mutableStateOf<String?>("fremd")
        screen.show { KumpelfunkTheme { KumpelfunkRoot(container, openChat = open) } }
        compose.waitUntil(WAIT) { open.value == null }
        compose.await("Uwe möchte dir schreiben")
        assertEquals(0, compose.count("Kauf das!") + compose.count("Nachricht"))
        assertEquals(false, container.store.messages("fremd").single().read)
        compose.onNodeWithText("Annehmen").press()
        compose.await("Kauf das!")
    }

    @Test
    fun zweiGleicheNamenBleibenZweiChats() {
        for (id in listOf("eins", "zwei")) container.store.saveContact(Contact(id, name = "Uwe"))
        show()
        compose.waitUntil(WAIT) { compose.count("Uwe") == 2 }
    }

    @Test
    fun eigenenNamenAendern() {
        show()
        compose.await("Noch keine Chats")
        compose.onNodeWithTag("tab/settings").performClick()
        compose.await("Name ändern")
        compose.onNodeWithText("Name ändern").press()
        compose.onNodeWithTag("rename").performTextReplacement("Uwe")
        compose.onNodeWithText("Umbenennen").press()
        compose.await("Uwe")
        assertEquals("Uwe", container.store.displayName())
        assertEquals("anna", container.store.username())
    }

    @Test
    fun gesperrterWeckerWirdErklaertUndLaesstSichErneutVersuchen() {
        var allowed = false
        container.startPush = { if (allowed) container.onPushToken("a") else container.onPushUnavailable() }
        show()
        compose.await("Dieses Handy lässt sich nicht wecken")
        compose.onNodeWithText("firebaseinstallations.googleapis.com", substring = true).assertIsDisplayed()
        allowed = true
        compose.onNodeWithText("Erneut versuchen").performClick()
        compose.waitUntil(WAIT) { compose.count("Dieses Handy lässt sich nicht wecken") == 0 }
    }

    @Test
    fun hinweisVersperrtBeiSehrGrosserSchriftNichtDieChats() {
        container.startPush = container::onPushUnavailable
        for (i in 1..3) container.store.saveContact(Contact("chat$i"))
        screen.show {
            val density = LocalDensity.current
            // So wenig Platz hat ein kleines Handy mit größter Schrift und Anzeige.
            CompositionLocalProvider(LocalDensity provides Density(density.density * 1.2f, 2f)) {
                KumpelfunkTheme(container.settings) { KumpelfunkRoot(container) }
            }
        }
        compose.await("Dieses Handy lässt sich nicht wecken")
        // Mit dem Finger: performScrollToIndex() und performScrollToNode() bewegen diese Liste nicht.
        fun swipe(up: Boolean) = compose.onNodeWithTag("chatList").performTouchInput { if (up) swipeUp() else swipeDown() }
        var swipes = 0
        while (!(1..3).all { compose.onNodeWithText("chat$it").isDisplayed() }) {
            assertTrue(swipes++ < 8, "Chats nicht erreichbar")
            swipe(up = true)
        }
        while (!compose.onNodeWithText("Dieses Handy lässt sich nicht wecken").isDisplayed()) {
            assertTrue(swipes++ < 16, "Hinweis nicht mehr erreichbar")
            swipe(up = false)
        }
        compose.onNodeWithText("Dieses Handy lässt sich nicht wecken").assertIsDisplayed()
    }

    @Test
    fun ohneNetzErscheintHinweis() {
        api.offline = true
        show()
        compose.await("Keine Verbindung")
    }
}

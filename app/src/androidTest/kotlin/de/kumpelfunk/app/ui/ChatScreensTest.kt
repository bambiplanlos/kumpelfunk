package de.kumpelfunk.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MessageState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import androidx.compose.ui.test.ExperimentalTestApi
import org.junit.After
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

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

    @Test
    fun kontaktHinzufuegen() {
        api.addUser("bob")
        show()
        compose.await("Noch keine Chats")
        compose.onNodeWithContentDescription("Kontakt hinzufügen").performClick()
        compose.onNodeWithTag("contact").performTextInput("niemand")
        compose.onNodeWithText("Hinzufügen").performClick()
        compose.await("Diesen Benutzer gibt es nicht.")
        compose.onNodeWithTag("contact").performTextReplacement("anna")
        compose.onNodeWithText("Hinzufügen").performClick()
        compose.await("Das bist du selbst.")
        compose.onNodeWithTag("contact").performTextReplacement("Bob")
        compose.onNodeWithText("Hinzufügen").performClick()
        compose.waitUntil(WAIT) { described("Sprachnachricht aufnehmen") == 1 }
        compose.onNodeWithText("bob").assertIsDisplayed()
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
    fun ohneNetzErscheintHinweis() {
        api.offline = true
        show()
        compose.await("Keine Verbindung")
    }
}

package de.kumpelfunk.app.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import de.kumpelfunk.core.client.fingerprint
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test

// Ohne diesen Dispatcher liefen Effekte nach withContext im Hintergrund-Thread weiter, anders als in der App.
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class ContactScreenTest {
    @get:Rule
    val compose = createComposeRule(StandardTestDispatcher())
    private val screen = TestScreen(compose)
    private val api = FakeServerApi()
    private val container = testContainer(api)

    @After
    fun closeScreen() = screen.close()

    private fun openChat(contact: Contact = Contact("bob")) {
        container.store.saveContact(contact)
        screen.show { KumpelfunkTheme { KumpelfunkRoot(container) } }
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        compose.waitUntil(WAIT) { compose.count("bob") == 1 && compose.count(APP_NAME) == 0 }
    }

    private fun openContact() {
        openChat()
        compose.onNodeWithText("bob").performClick()
        compose.await("Kontakt blockieren")
    }

    private fun press(text: String) = compose.onNodeWithText(text).press()
    private fun confirm() = compose.onNodeWithTag("confirm").performClick()
    private fun blocked() = container.store.contact("bob")!!.blocked

    @Test
    fun eigenerNameUeberallMitBenutzernameDarunter() {
        openContact()
        press("Eigener Name")
        compose.onNodeWithTag("rename").performTextInput("Bob Arbeit")
        press("Speichern")
        compose.waitUntil(WAIT) { container.store.contact("bob")!!.nickname == "Bob Arbeit" }
        compose.waitUntil(WAIT) { compose.count("Bob Arbeit") == 2 && compose.count("bob") == 1 }
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.waitUntil(WAIT) { compose.count("Bob Arbeit") == 1 && compose.count("bob") == 1 }
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.await(APP_NAME)
        compose.waitUntil(WAIT) { compose.count("Bob Arbeit") == 1 && compose.count("bob") == 0 }
        compose.onNodeWithText("Bob Arbeit").performClick()
        compose.waitUntil(WAIT) { compose.count("Bob Arbeit") == 1 && compose.count("bob") == 1 }
        compose.onNodeWithText("Bob Arbeit").performClick()
        compose.await("Kontakt blockieren")
        press("Eigener Name")
        compose.onNodeWithTag("rename").performTextReplacement("")
        press("Speichern")
        compose.waitUntil(WAIT) { container.store.contact("bob")!!.nickname == null }
    }

    @Test
    fun blockierenUndAufheben() {
        openContact()
        press("Kontakt blockieren")
        compose.onNodeWithText("Abbrechen").performClick()
        assertFalse(blocked())
        press("Kontakt blockieren")
        confirm()
        compose.waitUntil(WAIT) { blocked() }
        assertEquals(listOf("bob" to true), api.blocks.toList())
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.await("Du hast bob blockiert.")
        assertEquals(0, compose.count("Nachricht"))
        compose.onNodeWithText("Blockierung aufheben").performClick()
        compose.waitUntil(WAIT) { !blocked() }
        compose.await("Nachricht")
    }

    @Test
    fun selbstloeschendEinUndAusschalten() {
        openContact()
        press("Selbstlöschende Nachrichten")
        compose.onNodeWithText("1 Woche").performClick()
        compose.waitUntil(WAIT) { container.store.contact("bob")!!.timer != null }
        compose.await("1 Woche")
        assertEquals(604_800, container.store.contact("bob")!!.timer)
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.await("Du hast selbstlöschende Nachrichten eingeschaltet: 1 Woche")
        compose.await("Selbstlöschend: 1 Woche")
        compose.onNodeWithText("bob").performClick()
        compose.await("1 Woche")
        press("Selbstlöschende Nachrichten")
        compose.onNodeWithText("Aus").performClick()
        compose.waitUntil(WAIT) { container.store.contact("bob")!!.timer == null }
        compose.await("Aus")
        assertNull(container.store.contact("bob")!!.timer)
    }

    @Test
    fun geleseneNachrichtVerschwindetVonSelbst() {
        container.store.saveContact(Contact("bob", timer = 2))
        container.store.saveMessage(
            StoredMessage("1", "bob", false, Content.Text("gleich weg", 2), MessageState.RECEIVED, 1, false),
        )
        screen.show { KumpelfunkTheme { KumpelfunkRoot(container) } }
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        compose.await("gleich weg")
        compose.waitUntil(10_000) { compose.count("gleich weg") == 0 }
        assertTrue(container.store.messages("bob").isEmpty())
    }

    @Test
    fun blockierenOhneNetzMeldetFehler() {
        openContact()
        api.offline = true
        press("Kontakt blockieren")
        confirm()
        compose.await("Keine Verbindung zum Server.")
        assertFalse(blocked())
    }

    @Test
    fun chatLoeschenNurNachRueckfrage() {
        container.store.saveMessage(message("1", "alt", MessageState.RECEIVED))
        openContact()
        press("Chat löschen")
        assertEquals(1, container.store.messages("bob").size)
        confirm()
        compose.waitUntil(WAIT) { container.store.messages("bob").isEmpty() }
        assertNotNull(container.store.contact("bob"))
    }

    @Test
    fun meldungEnthaeltNamenAberKeineNachrichten() {
        container.store.saveMessage(message("1", "GEHEIM", MessageState.RECEIVED))
        val uri = reportUri("Bob", "bob", "anna").toString()
        assertTrue(uri.startsWith("mailto:kontakt.kumpelfunk@gmail.com?"), uri)
        assertTrue("bob" in uri && "anna" in uri)
        assertFalse("GEHEIM" in uri)
    }

    @Test
    fun nichtZugestelltesErneutSenden() {
        api.addUser("bob")
        container.store.saveMessage(message("1", "nochmal", MessageState.NOT_DELIVERED))
        openChat()
        compose.await("Nicht zugestellt. Erneut senden")
        compose.onNodeWithText("Nicht zugestellt. Erneut senden").performClick()
        compose.waitUntil(WAIT) { container.store.outgoing("1")!!.state != MessageState.NOT_DELIVERED }
    }

    @Test
    fun einzelchatZeigtNurHinweisUndSendet() {
        val key = api.addUser("bob")
        val group = Group("gruppe-0123456789", "Wandern", listOf("anna", "bob", "uwe"), "uwe", 1, keys = mapOf("bob" to fingerprint(ByteArray(33))))
        container.store.saveGroup(group)
        openChat(Contact("bob", identityKey = key))
        val hint = "In einer gemeinsamen Gruppe passt der Schlüssel von bob nicht. Prüft euch per Code."
        compose.await(hint)
        assertEquals(0, compose.count("Trotzdem senden") + compose.count("Code scannen"))
        compose.onNodeWithTag("message").performTextInput("Hallo")
        compose.onNodeWithContentDescription("Senden").performClick()
        // Der Server im Test bestätigt nichts. Ist sie verschlüsselt, wurde sie nicht angehalten.
        compose.waitUntil(WAIT) { container.store.outbox().any { it.chat == "bob" && it.ciphertext != null } }
        assertFalse(container.store.messages("bob").last().state in setOf(MessageState.BLOCKED_KEY_CHANGE, MessageState.BLOCKED_GROUP_KEY))
        // Eine versteckte Gruppe darf sich hier nicht verraten.
        container.store.setHidden(group.chat, true)
        compose.waitUntil(WAIT) { compose.count(hint) == 0 }
        container.store.setHidden(group.chat, false)
        compose.await(hint)
        compose.onNodeWithText(hint).performClick()
        compose.await("Code von bob scannen")
    }

    @Test
    fun kontoLoeschenVerlangtDenEigenenNamen() {
        container.store.saveContact(Contact("bob"))
        screen.show { KumpelfunkTheme { KumpelfunkRoot(container) } }
        compose.await("bob")
        compose.onNodeWithTag("tab/settings").performClick()
        press("Konto löschen")
        compose.onNodeWithTag("confirm").assertIsNotEnabled()
        compose.onNodeWithTag("confirmName").performTextInput("bob")
        compose.onNodeWithTag("confirm").assertIsNotEnabled()
        compose.onNodeWithTag("confirmName").performTextReplacement("Anna")
        compose.onNodeWithTag("confirm").assertIsEnabled()
        api.offline = true
        confirm()
        compose.await("Keine Verbindung zum Server.")
        assertEquals("anna", container.store.username())

        api.offline = false
        press("Konto löschen")
        compose.onNodeWithTag("confirmName").performTextReplacement("anna")
        confirm()
        compose.await("Loslegen")
        assertNull(container.store.username())
        assertNull(container.store.contact("bob"))
        assertEquals(1, api.deletions)
    }

    @Test
    fun gesperrtesKontoKannSichNeuAnmelden() {
        api.revoked = true
        container.store.saveContact(Contact("bob"))
        screen.show { KumpelfunkTheme { KumpelfunkRoot(container) } }
        compose.waitUntil(20_000) { compose.count("Neu anmelden") == 1 }
        compose.onNodeWithText("Neu anmelden").performClick()
        compose.onNodeWithText("bob").assertIsDisplayed()
        confirm()
        compose.await("Loslegen")
        assertNull(container.store.username())
    }
}

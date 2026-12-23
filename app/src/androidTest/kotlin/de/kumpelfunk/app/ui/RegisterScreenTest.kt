package de.kumpelfunk.app.ui

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import de.kumpelfunk.core.net.ApiRejected
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import androidx.compose.ui.test.ExperimentalTestApi
import org.junit.After
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

// Ohne diesen Dispatcher liefen Effekte nach withContext im Hintergrund-Thread weiter, anders als in der App.
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class RegisterScreenTest {
    @get:Rule
    val compose = createComposeRule(StandardTestDispatcher())
    private val screen = TestScreen(compose)

    @After
    fun closeScreen() = screen.close()

    private val api = FakeServerApi()
    private val container = testContainer(api, registeredAs = null)

    private fun submit(name: String, send: Boolean = true) {
        screen.show { KumpelfunkTheme { KumpelfunkRoot(container) } }
        compose.waitUntil(WAIT) { compose.count("Loslegen") == 1 }
        compose.onNodeWithTag("invite").performTextInput("code")
        compose.onNodeWithTag("name").performTextInput(name)
        if (send) compose.onNodeWithText("Loslegen").press()
    }

    @Test
    fun freierNameUndZufaelligeKennung() {
        submit("Uwe Müller 😁")
        compose.await("Noch keine Chats")
        assertEquals("Uwe Müller 😁", container.store.displayName())
        assertTrue(Regex("k[a-z0-9]{23}").matches(api.registered.single()))
    }

    /** Bis Version 1.10 suchte man die Kennung selbst aus. Eine so angefangene Anmeldung darf nicht hängen bleiben. */
    @Test
    fun alteAngefangeneAnmeldungBleibtNichtHaengen() {
        api.offline = true
        assertFails { runBlocking { container.client.register("code", "uwe") } }
        api.offline = false
        api.taken += "uwe"
        submit("Uwe")
        compose.await("Noch keine Chats")
        assertTrue(api.registered.single() != "uwe")
    }

    @Test
    fun ungueltigeEinladung() {
        api.registerError = ApiRejected(403, "BAD_INVITE")
        submit("anna")
        compose.await("Diese Einladung ist ungültig, abgelaufen oder schon benutzt.")
    }

    @Test
    fun keineVerbindung() {
        api.offline = true
        submit("anna")
        compose.await("Keine Verbindung zum Server.")
    }

    @Test
    fun ungueltigerNameLaesstSichNichtAbsenden() {
        submit("  ", send = false)
        compose.onNodeWithText("Loslegen").assertIsNotEnabled()
        assertEquals(emptyList(), api.registered)
    }
}

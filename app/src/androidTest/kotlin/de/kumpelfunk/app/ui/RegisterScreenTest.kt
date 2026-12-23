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
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import kotlin.test.assertTrue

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
        compose.onNodeWithTag("username").performTextInput(name)
        if (send) compose.onNodeWithText("Loslegen").press()
    }

    @Test
    fun grossbuchstabenWerdenKleinUndChatlisteErscheint() {
        submit("Anna")
        compose.await("Noch keine Chats")
        assertEquals(listOf("anna"), api.registered)
    }

    @Test
    fun vergebenerName() {
        api.taken += "anna"
        submit("Anna")
        compose.await("„anna“ ist schon vergeben. Wie wäre es mit:")
        val names = compose.onAllNodesWithTag("suggestion")
        names.assertCountEquals(3)
        names[1].press()
        compose.waitUntil(WAIT) { compose.count("„anna“ ist schon vergeben. Wie wäre es mit:") == 0 }
        compose.onNodeWithText("Loslegen").press()
        compose.await("Noch keine Chats")
        assertTrue(Regex("anna_[0-9]{3}").matches(api.registered.single()))
    }

    @Test
    fun ungueltigeEinladung() {
        api.registerError = ApiRejected(403, "BAD_INVITE")
        submit("anna")
        compose.await("Einladungscode ungültig oder abgelaufen.")
    }

    @Test
    fun keineVerbindung() {
        api.offline = true
        submit("anna")
        compose.await("Keine Verbindung zum Server.")
    }

    @Test
    fun ungueltigerNameLaesstSichNichtAbsenden() {
        submit("a b", send = false)
        compose.onNodeWithText("Loslegen").assertIsNotEnabled()
        assertEquals(emptyList(), api.registered)
    }
}

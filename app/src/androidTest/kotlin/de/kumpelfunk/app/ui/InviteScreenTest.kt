package de.kumpelfunk.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import de.kumpelfunk.core.crypto.ContactCode
import de.kumpelfunk.core.net.ApiRejected
import de.kumpelfunk.core.wire.InviteCode
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test

// Ohne diesen Dispatcher liefen Effekte nach withContext im Hintergrund-Thread weiter, anders als in der App.
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class InviteScreenTest {
    @get:Rule
    val compose = createComposeRule(StandardTestDispatcher())
    private val screen = TestScreen(compose)

    @After
    fun closeScreen() = screen.close()

    private val api = FakeServerApi()
    private val bobKey = api.addUser("bob")

    private fun open() {
        val container = testContainer(api)
        screen.show { KumpelfunkTheme { KumpelfunkRoot(container) } }
        compose.await(EMPTY)
        compose.onNodeWithTag("tab/contacts").performClick()
        compose.onNodeWithContentDescription("Kontakt hinzufügen").performClick()
        compose.await("Jemanden einladen")
        compose.onNodeWithText("Jemanden einladen").performClick()
    }

    @Test
    fun zeigtDieselbeEinladungBisManEineNeueWill() {
        open()
        compose.await("Einladung als Bild teilen")
        compose.onNodeWithContentDescription("Einladung").assertExists()
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.await("Kontakt hinzufügen")
        compose.onNodeWithText("Jemanden einladen").performClick()
        compose.await("Einladung als Bild teilen")
        assertEquals(1, api.invites.size)
        compose.onNodeWithText("Neue Einladung für jemand anderen").press()
        compose.waitUntil(WAIT) { api.invites.toSet().size == 2 }
    }

    @Test
    fun grenzeUndAbgeschaltetUndAlterServerWerdenErklaert() {
        api.inviteError = ApiRejected(429, "INVITE_LIMIT", System.currentTimeMillis() + 3_600_000)
        open()
        compose.waitUntil(WAIT) {
            compose.onAllNodesWithText("Du hast in den letzten 7 Tagen schon 5 Einladungen erstellt.", substring = true).fetchSemanticsNodes().size == 1
         }
        api.inviteError = ApiRejected(403, "INVITES_OFF")
        compose.onNodeWithText("Noch einmal versuchen").press()
        compose.await("Neue Einladungen sind gerade abgeschaltet.")
        api.inviteError = ApiRejected(404, "")
        compose.onNodeWithText("Noch einmal versuchen").press()
        compose.await("Der Server kann noch keine Einladungen. Bitte versuche es später noch einmal.")
        api.inviteError = null
        compose.onNodeWithText("Noch einmal versuchen").press()
        compose.await("Einladung als Bild teilen")
    }

    @Test
    fun anmeldenMitGescannterEinladungVerbindetGleich() {
        val container = testContainer(api, registeredAs = null)
        var scanned = ContactCode.encode("bob", bobKey, "Bob")
        screen.show {
            CompositionLocalProvider(LocalQrScanner provides { onResult -> { onResult(ScanResult.Code(scanned)) } }) {
                KumpelfunkTheme { KumpelfunkRoot(container) }
            }
        }
        compose.await("Einladung scannen")
        compose.onNodeWithText("Einladung scannen").press()
        compose.await("Das ist ein Kontakt-Code, keine Einladung. Lass dir eine Einladung schicken.")
        scanned = ContactCode.encodeInvitation("bob", bobKey, "Bob", InviteCode.create(), ContactCode.newSecret())
        compose.onNodeWithText("Einladung scannen").press()
        compose.await("Einladung von Bob")
        compose.onNodeWithText("Loslegen").assertIsNotEnabled()
        compose.onNodeWithTag("name").performTextInput("Uwe")
        compose.onNodeWithText("Loslegen").assertIsEnabled()
        compose.onNodeWithText("Loslegen").press()
        compose.await("Neuer Chat")
        compose.await("Bob")
        assertTrue(container.store.contact("bob")!!.verified)
        assertEquals("Uwe", container.store.displayName())
    }

    @Test
    fun groessteEinladungBleibtLesbar() {
        val text = ContactCode.encodeInvitation("k".repeat(24), bobKey, "ß".repeat(40), InviteCode.create(), ContactCode.newSecret())
        assertEquals(text, readQr(qrBitmap(text)))
    }
}

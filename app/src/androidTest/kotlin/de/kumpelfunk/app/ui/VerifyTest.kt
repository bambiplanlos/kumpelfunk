package de.kumpelfunk.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import de.kumpelfunk.core.crypto.ContactCode
import de.kumpelfunk.core.store.MessageState
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import androidx.compose.ui.test.ExperimentalTestApi
import org.junit.After
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ohne diesen Dispatcher liefen Effekte nach withContext im Hintergrund-Thread weiter, anders als in der App.
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class VerifyTest {
    @get:Rule
    val compose = createComposeRule(StandardTestDispatcher())
    private val screen = TestScreen(compose)

    @After
    fun closeScreen() = screen.close()

    private val api = FakeServerApi()
    private val container = testContainer(api)
    private val bobKey = api.addUser("bob")
    private var scan: ScanResult = ScanResult.Cancelled

    private fun show() = screen.show {
        CompositionLocalProvider(LocalQrScanner provides { onResult -> { onResult(scan) } }) {
            KumpelfunkTheme { KumpelfunkRoot(container) }
        }
    }

    private fun openVerify() {
        runBlocking { container.client.addContact("bob") }
        show()
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        compose.waitUntil(WAIT) { compose.count("bob") == 1 }
        compose.onNodeWithText("bob").performClick()
        compose.await("Sicherheit prüfen")
        compose.onNodeWithText("Sicherheit prüfen").performClick()
        compose.await("Code von bob scannen")
    }

    private fun scanNow(code: String) {
        scan = ScanResult.Code(code)
        compose.onNodeWithText("Code von bob scannen").press()
    }

    private fun contact() = container.store.contact("bob")

    @Test
    fun passenderCodeErgibtGeprueft() {
        openVerify()
        compose.onNodeWithText("bob ist noch nicht geprüft.").assertIsDisplayed()
        scanNow(ContactCode.encode("bob", bobKey))
        compose.await("bob ist geprüft.")
        assertTrue(contact()!!.verified)
    }

    @Test
    fun falscherFremderUndVertauschterCode() {
        openVerify()
        scanNow(ContactCode.encode("bob", api.addUser("eve")))
        compose.await("Achtung: Der Schlüssel passt nicht zu bob.")
        scanNow("https://example.org")
        compose.await("Das ist kein Kumpelfunk-Code.")
        scanNow(ContactCode.encode("eve", bobKey))
        compose.await("Dieser Code gehört zu eve, nicht zu bob.")
        assertFalse(contact()!!.verified)
    }

    @Test
    fun hinzufuegenPerCodeGiltAlsGeprueft() {
        scan = ScanResult.Code(ContactCode.encode("bob", bobKey))
        show()
        compose.await("Noch keine Chats")
        compose.onNodeWithContentDescription("Kontakt hinzufügen").performClick()
        compose.onNodeWithText("Code scannen").performClick()
        compose.waitUntil(WAIT) { contact()?.verified == true }
    }

    @Test
    fun hinzufuegenMitFalschemSchluesselWarnt() {
        scan = ScanResult.Code(ContactCode.encode("bob", api.addUser("eve")))
        show()
        compose.await("Noch keine Chats")
        compose.onNodeWithContentDescription("Kontakt hinzufügen").performClick()
        compose.onNodeWithText("Code scannen").performClick()
        compose.await("Achtung: Der Schlüssel passt nicht zu diesem Namen.")
        assertNull(contact())
    }

    @Test
    fun ohneKameraGehtHinzufuegenPerName() {
        scan = ScanResult.CameraDenied
        show()
        compose.await("Noch keine Chats")
        compose.onNodeWithContentDescription("Kontakt hinzufügen").performClick()
        compose.onNodeWithText("Code scannen").performClick()
        compose.await("Kumpelfunk darf die Kamera nicht benutzen. Du kannst den Namen eintippen.")
        compose.onNodeWithTag("contact").performTextInput("bob")
        compose.onNodeWithText("Hinzufügen").performClick()
        compose.waitUntil(WAIT) { contact() != null }
    }

    private fun changeKey(): ByteArray {
        runBlocking { container.client.addContact("bob", bobKey) }
        val newKey = api.addUser("bob")
        container.store.saveContact(contact()!!.copy(pendingIdentityKey = newKey, verified = false))
        container.store.saveMessage(message("1", "wartet noch", MessageState.BLOCKED_KEY_CHANGE))
        container.store.putOutbox(de.kumpelfunk.core.store.OutboxItem("1", "bob", null))
        show()
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        compose.await(
            "Der Sicherheitsschlüssel von bob hat sich geändert. Das passiert bei einem neuen Handy, " +
                "kann aber auch ein Angriff sein.",
        )
        return newKey
    }

    @Test
    fun schluesselwechselSperrtBisZurBestaetigung() {
        changeKey()
        assertEquals(MessageState.BLOCKED_KEY_CHANGE, container.store.outgoing("1")!!.state)
        assertNotNull(contact()!!.pendingIdentityKey)
        compose.onNodeWithText("Trotzdem senden").performClick()
        compose.waitUntil(WAIT) { contact()!!.pendingIdentityKey == null }
        compose.waitUntil(WAIT) { compose.count("Trotzdem senden") == 0 }
        assertFalse(contact()!!.verified)
        assertEquals(MessageState.WAITING, container.store.outgoing("1")!!.state)
    }

    @Test
    fun neuPruefenBestaetigtNurDenGescanntenSchluessel() {
        val newKey = changeKey()
        compose.onNodeWithText("Neu prüfen").performClick()
        compose.await("Code von bob scannen")
        scanNow(ContactCode.encode("bob", bobKey))
        compose.await("Achtung: Der Schlüssel passt nicht zu bob.")
        assertNotNull(contact()!!.pendingIdentityKey)
        scanNow(ContactCode.encode("bob", newKey))
        compose.await("bob ist geprüft.")
        assertNull(contact()!!.pendingIdentityKey)
    }

    @Test
    fun eigenerCodeIstLesbar() {
        val text = ContactCode.encode("anna", bobKey)
        val bitmap = qrBitmap(text)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
        assertEquals(text, MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(source)), mapOf(DecodeHintType.PURE_BARCODE to true)).text)
    }
}

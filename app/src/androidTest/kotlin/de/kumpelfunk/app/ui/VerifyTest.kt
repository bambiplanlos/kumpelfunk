package de.kumpelfunk.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import de.kumpelfunk.core.crypto.ContactCode
import de.kumpelfunk.core.store.MessageState
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test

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
        scanNow(ContactCode.encode("bob", bobKey, "Bob"))
        compose.await("bob ist geprüft.")
        assertTrue(contact()!!.verified)
    }

    @Test
    fun falscherFremderUndVertauschterCode() {
        openVerify()
        scanNow(ContactCode.encode("bob", api.addUser("eve"), "Bob"))
        compose.await("Achtung: Der Schlüssel passt nicht zu bob.")
        scanNow("https://example.org")
        compose.await("Das ist kein Kumpelfunk-Code.")
        scanNow(ContactCode.encode("eve", bobKey, "Bob"))
        compose.await("Dieser Code gehört zu jemand anderem, nicht zu bob.")
        assertFalse(contact()!!.verified)
    }

    @Test
    fun hinzufuegenPerCodeGiltAlsGeprueft() {
        scan = ScanResult.Code(ContactCode.encode("bob", bobKey, "Bob"))
        show()
        compose.await("Noch keine Chats")
        compose.onNodeWithText("Neuer Chat").performClick()
        compose.onNodeWithText("Code scannen").performClick()
        compose.waitUntil(WAIT) { contact()?.verified == true }
        compose.await("Bob")
        assertEquals("Bob", contact()!!.name)
    }

    @Test
    fun hinzufuegenMitFalschemSchluesselWarnt() {
        scan = ScanResult.Code(ContactCode.encode("bob", api.addUser("eve"), "Bob"))
        show()
        compose.await("Noch keine Chats")
        compose.onNodeWithText("Neuer Chat").performClick()
        compose.onNodeWithText("Code scannen").performClick()
        compose.await("Achtung: Dieser Code passt nicht zum Schlüssel dieser Person.")
        assertNull(contact())
    }

    @Test
    fun ohneKameraHilftEinBild() {
        scan = ScanResult.CameraDenied
        show()
        compose.await("Noch keine Chats")
        compose.onNodeWithText("Neuer Chat").performClick()
        compose.onNodeWithText("Code scannen").performClick()
        compose.await("Kumpelfunk darf die Kamera nicht benutzen. Du kannst dir den Code als Bild schicken lassen.")
        compose.onNodeWithText("Bild mit Code öffnen").assertIsEnabled()
    }

    @Test
    fun codeAufEinemBildWirdErkannt() {
        val text = ContactCode.encode("k".repeat(24), bobKey, "ß".repeat(40))
        val code = qrBitmap(text)
        assertEquals(text, readQr(code))
        // Wie auf einem Bildschirmfoto: kleiner, versetzt, mit Farbe drumherum.
        val photo = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        Canvas(photo).apply {
            drawColor(Color.rgb(200, 120, 60))
            drawBitmap(code, null, Rect(240, 900, 840, 1500), null)
        }
        assertEquals(text, readQr(photo))
        assertNull(readQr(Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)))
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
            "Der Sicherheitsschlüssel von bob hat sich geändert. Das ist ungewöhnlich und kann ein Angriff sein. " +
                "Prüft euch neu, bevor du etwas schreibst.",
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
        scanNow(ContactCode.encode("bob", bobKey, "Bob"))
        compose.await("Achtung: Der Schlüssel passt nicht zu bob.")
        assertNotNull(contact()!!.pendingIdentityKey)
        scanNow(ContactCode.encode("bob", newKey, "Bob"))
        compose.await("bob ist geprüft.")
        assertNull(contact()!!.pendingIdentityKey)
    }

    @Test
    fun eigenerCodeIstLesbar() {
        val text = ContactCode.encode("anna", bobKey, "Anna")
        val bitmap = qrBitmap(text)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
        assertEquals(text, MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(source)), mapOf(DecodeHintType.PURE_BARCODE to true)).text)
    }
}

package de.kumpelfunk.app.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import de.kumpelfunk.app.data.BackupFileException
import de.kumpelfunk.core.backup.BackupCode
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MessageState
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test
import androidx.compose.ui.test.onAllNodesWithTag

// Ohne diesen Dispatcher liefen Effekte nach withContext im Hintergrund-Thread weiter, anders als in der App.
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class BackupScreensTest {
    @get:Rule
    val compose = createComposeRule(StandardTestDispatcher())
    private val screen = TestScreen(compose)
    private val api = FakeServerApi()
    private val file = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "test.sicherung")

    @After
    fun closeScreen() {
        screen.close()
        file.delete()
    }

    private fun press(text: String) = compose.onNodeWithText(text).press()

    /** Eine Sicherung von Anna, eingelesen auf einem leeren Handy. */
    private fun restoredPhone() = testContainer(api, registeredAs = null).also { phone ->
        val old = testContainer(api)
        old.store.saveContact(Contact("bob"))
        old.store.saveMessage(message("1", "aus der Sicherung", MessageState.RECEIVED))
        val code = BackupCode.create()
        old.store.saveBackupCode(code)
        old.backup(file::outputStream, file::inputStream)
        assertTrue(old.settings.lastBackup.value > 0)
        phone.restore(code, file::inputStream)
    }

    @Test
    fun codeMussErstAufgeschriebenSein() {
        val container = testContainer(api)
        screen.show { KumpelfunkTheme { BackupScreen(container, onBack = {}) } }
        compose.await("Noch keine Sicherung")
        press("Jetzt sichern")
        compose.await("Weiter")
        compose.onNodeWithText("Weiter").assertIsNotEnabled()
        compose.onNodeWithTag("written").performClick()
        press("Abbrechen")
        compose.waitForIdle()
        assertNull(container.store.backupCode())
        assertEquals(0, compose.count("Code anzeigen"))
    }

    @Test
    fun neuerCodeErsetztDenAlten() {
        val container = testContainer(api)
        val before = BackupCode.create()
        container.store.saveBackupCode(before)
        screen.show { KumpelfunkTheme { BackupScreen(container, onBack = {}) } }
        compose.await("Code anzeigen")
        press("Code anzeigen")
        compose.await(before.chunked(10).joinToString("\n") { it.chunked(5).joinToString(" ") })
        press("Schließen")
        press("Neuen Code erzeugen")
        compose.await("Weiter")
        compose.onNodeWithTag("written").performClick()
        press("Weiter")
        compose.waitUntil(WAIT) { container.store.backupCode() != before }
    }

    /** Sichern und Einspielen über die Dateiauswahl, die hier sofort mit [file] antwortet. */
    @Test
    fun ueberDieDateiauswahlSichernUndEinspielen() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val names = mutableListOf<String?>()
        val picker = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CREATE_DOCUMENT && intent.action != Intent.ACTION_OPEN_DOCUMENT) return null
                names += intent.getStringExtra(Intent.EXTRA_TITLE)
                return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
            }
        }
        // Eine längere alte Datei an derselben Stelle darf nichts übrig lassen.
        file.writeBytes(ByteArray(500_000))
        val old = testContainer(api)
        old.store.saveContact(Contact("bob"))
        old.store.saveMessage(message("1", "aus der Sicherung", MessageState.RECEIVED))
        val phone = testContainer(api, registeredAs = null)
        var moved by mutableStateOf(false)
        instrumentation.addMonitor(picker)
        try {
            screen.show {
                KumpelfunkTheme {
                    if (moved) RestoreScreen(phone, onBack = {}, onDone = {}) else BackupScreen(old, onBack = {})
                }
            }
            compose.await("Jetzt sichern")
            press("Jetzt sichern")
            compose.await("Weiter")
            compose.onNodeWithTag("written").performClick()
            press("Weiter")
            compose.await("Fertig. Die Sicherung ist gespeichert und geprüft.")
            assertTrue(names.single()!!.matches(Regex("Kumpelfunk-\\d{4}-\\d\\d-\\d\\d\\.sicherung")))
            compose.runOnIdle { moved = true }
            compose.await("Datei auswählen")
            press("Datei auswählen")
            compose.await(file.name)
            compose.onNodeWithTag("backupCode").performTextInput(BackupCode.create())
            press("Einspielen")
            compose.await("Der Code stimmt nicht, oder die Datei ist beschädigt.")
            compose.onNodeWithTag("backupCode").performTextReplacement(old.store.backupCode()!!)
            press("Einspielen")
            compose.waitUntil(WAIT) { phone.store.username() == "anna" }
            assertEquals("1", phone.store.messages("bob").single().id)
        } finally {
            instrumentation.removeMonitor(picker)
        }
    }

    @Test
    fun umzugOhneNetzGehtSpaeterWeiter() {
        val phone = restoredPhone()
        api.offline = true
        screen.show { KumpelfunkTheme { KumpelfunkRoot(phone) } }
        compose.await("Die Chats sind eingelesen. Jetzt fehlt noch dein Konto „anna“. Dafür braucht es kurz Internet.")
        press("Weiter")
        compose.await("Keine Verbindung zum Server.")
        assertNull(phone.store.username())
        api.offline = false
        press("Weiter")
        compose.await("aus der Sicherung")
        assertEquals(listOf("anna"), api.restored)
        assertEquals("anna", phone.store.username())
    }

    @Test
    fun geloeschtesKontoBekommtNeuenNamen() {
        val phone = restoredPhone()
        api.accountGone = true
        screen.show { KumpelfunkTheme { KumpelfunkRoot(phone) } }
        compose.await("Weiter")
        press("Weiter")
        compose.await("Loslegen")
        compose.onNodeWithTag("invite").performTextInput("code")
        api.taken += "anna"
        compose.onNodeWithTag("username").performTextInput("anna")
        press("Loslegen")
        compose.await("„anna“ ist schon vergeben. Wie wäre es mit:")
        compose.onAllNodesWithTag("suggestion")[0].press()
        press("Loslegen")
        compose.await("aus der Sicherung")
        assertEquals(api.registered.single(), phone.store.username())
    }

    @Test
    fun abbrechenLeertDasHandy() {
        val phone = restoredPhone()
        screen.show { KumpelfunkTheme { KumpelfunkRoot(phone) } }
        compose.await("Weiter")
        press("Abbrechen")
        compose.onNodeWithTag("confirm").performClick()
        compose.await("Loslegen")
        assertNull(phone.client.restoring())
        assertNull(phone.store.contact("bob"))
        press("Sicherung einspielen")
        compose.await("Datei auswählen")
        compose.onNodeWithText("Einspielen").assertIsNotEnabled()
        compose.onNodeWithTag("backupCode").performTextInput("12345-67890 x1")
        compose.await("11 von 30 Ziffern")
    }

    @Test
    fun fehlerAmSpeicherortHeisstNichtKeinNetz() {
        val container = testContainer(api)
        container.store.saveBackupCode(BackupCode.create())
        assertFailsWith<BackupFileException> { container.backup({ throw IOException("voll") }, file::inputStream) }
        assertFailsWith<BackupFileException> { container.backup(file::outputStream) { throw FileNotFoundException() } }
        assertFailsWith<BackupFileException> { container.backup(file::outputStream) { file.readBytes().dropLast(1).toByteArray().inputStream() } }
        assertEquals(0, container.settings.lastBackup.value)
        assertNotNull(container.store.username())
    }

    @Test
    fun erinnerungNurWennGewuenscht() {
        val container = testContainer(api)
        screen.show { KumpelfunkTheme { KumpelfunkRoot(container) } }
        compose.await("Noch keine Chats")
        assertEquals(0, compose.count("Zeit für eine neue Sicherung"))
        compose.runOnIdle { container.settings.setBackupReminder(true) }
        compose.await("Zeit für eine neue Sicherung")
        press("Später")
        compose.waitUntil(WAIT) { compose.count("Zeit für eine neue Sicherung") == 0 }
        compose.runOnIdle { container.settings.setBackupSnooze(0) }
        compose.await("Zeit für eine neue Sicherung")
        press("Chats sichern")
        compose.await("Jetzt sichern")
    }
}

package de.kumpelfunk.app.ui

import android.content.Context
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import de.kumpelfunk.app.BuildConfig
import de.kumpelfunk.app.data.Accent
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.data.ChatBackground
import de.kumpelfunk.app.data.Settings
import de.kumpelfunk.app.data.TextSize
import de.kumpelfunk.app.data.ThemeMode
import de.kumpelfunk.app.security.AppLock
import de.kumpelfunk.core.store.Contact
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

// Ohne diesen Dispatcher liefen Effekte nach withContext im Hintergrund-Thread weiter, anders als in der App.
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class SettingsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(StandardTestDispatcher())
    private val screen = TestScreen(compose)

    @After
    fun closeScreen() = screen.close()

    private val api = FakeServerApi()
    private val container = testContainer(api).also { it.store.saveContact(Contact("bob")) }
    private val lock = AppLock { 0 }
    private val asked = mutableListOf<Boolean>()

    private fun show(deviceSecure: Boolean, tooLate: Boolean = false) = screen.show {
        KumpelfunkTheme { AppGate(container, lock, deviceSecure, tooLate = tooLate, authenticate = { asked += it }) }
    }

    private fun secureFlag() =
        compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    @Test
    fun gesperrtIstKeinInhaltSichtbar() {
        show(deviceSecure = true)
        compose.await("Entsperren")
        assertEquals(0, compose.count("bob"))
        compose.waitUntil(WAIT) { asked.isNotEmpty() }
        compose.runOnIdle { lock.onUnlocked() }
        compose.await("bob")
        assertEquals(0, compose.count("Entsperren"))
    }

    @Test
    fun sperreFragtVonSelbstUndAufTastendruck() {
        show(deviceSecure = true)
        compose.await("Entsperren")
        compose.waitUntil(WAIT) { asked.isNotEmpty() }
        compose.onNodeWithText("Entsperren").performClick()
        compose.runOnIdle { assertEquals(listOf(true, false), asked) }
    }

    @Test
    fun zuSpaetWirdErklaertUndDieTasteBleibt() {
        show(deviceSecure = true, tooLate = true)
        compose.await("Das hat zu lange gedauert. Bitte noch einmal entsperren.")
        compose.waitUntil(WAIT) { asked.isNotEmpty() }
        compose.onNodeWithText("Entsperren").performClick()
        compose.runOnIdle { assertEquals(false, asked.last()) }
    }

    @Test
    fun empfangStartetAuchGesperrt() {
        show(deviceSecure = true)
        compose.await("Entsperren")
        compose.waitUntil(WAIT) { api.logins == 1 }
    }

    @Test
    fun serveradresseLaesstSichAendernUndVerbindetNeu() {
        assumeTrue("Das Feld gibt es nur in der Entwicklungsversion", BuildConfig.DEBUG)
        show(deviceSecure = false)
        compose.await("bob")
        compose.waitUntil(WAIT) { api.logins == 1 }
        compose.openSettings(SettingsPage.HELP)
        compose.onNodeWithTag("server").performTextReplacement("http://unsicher")
        compose.onNodeWithText("Adresse übernehmen").assertIsNotEnabled()
        compose.onNodeWithTag("server").performTextReplacement("https://192.168.1.5:8443/")
        compose.onNodeWithText("Adresse übernehmen").press()
        compose.waitUntil(WAIT) { api.logins == 2 }
        assertEquals("https://192.168.1.5:8443", container.settings.serverUrl)
    }

    @Test
    fun nichtStoerenUeberlebtDenNeustart() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(0L, container.settings.quietUntil.value)
        container.settings.setQuietUntil(Long.MAX_VALUE)
        val restarted = Settings(context, testName)
        assertEquals(Long.MAX_VALUE, restarted.quietUntil.value)
        assertEquals(true, restarted.isQuiet())
    }

    @Test
    fun abgeschalteteSperreFragtNicht() {
        container.settings.setLockEnabled(false)
        show(deviceSecure = true)
        compose.await("bob")
    }

    @Test
    fun ohneGeraetesperreHinweisStattAussperren() {
        show(deviceSecure = false)
        compose.await("bob")
        compose.openSettings(SettingsPage.PRIVACY)
        compose.onNodeWithTag("lock").assertIsNotEnabled().assertIsOff()
        compose.onNodeWithText("Richte zuerst in Android eine Bildschirmsperre ein.").assertExists()
    }

    @Test
    fun aussehenWirdGespeichert() {
        show(deviceSecure = false)
        compose.await("bob")
        compose.openSettings(SettingsPage.APPEARANCE)
        compose.onNodeWithText("Dunkel").performClick()
        compose.onNodeWithContentDescription("Blau").performClick().assertIsSelected()
        compose.onNodeWithText("Sehr groß").press()
        compose.waitForIdle()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val stored = context.getSharedPreferences("settings-aussehen", Context.MODE_PRIVATE)
        val own = container.settings
        assertEquals(
            listOf(ThemeMode.DARK, Accent.BLUE, TextSize.HUGE),
            listOf(own.themeMode.value, own.accent.value, own.textSize.value),
        )

        stored.edit().clear().commit()
        Settings(context, "aussehen").setAccent(Accent.PURPLE)
        assertEquals(Accent.PURPLE, Settings(context, "aussehen").accent.value)
        assertEquals(AppStyle.SEAM, Settings(context, "aussehen").style.value)
        Settings(context, "aussehen").setStyle(AppStyle.TIDY)
        assertEquals(AppStyle.TIDY, Settings(context, "aussehen").style.value)
        stored.edit().putString("accent", "GIBT_ES_NICHT").putString("textSize", "").putString("style", "GIBT_ES_NICHT").commit()
        assertEquals(AppStyle.SEAM, Settings(context, "aussehen").style.value)
        assertEquals(Accent.COPPER, Settings(context, "aussehen").accent.value)
        assertEquals(TextSize.NORMAL, Settings(context, "aussehen").textSize.value)
    }

    @Test
    fun jedeEinstellungIstErreichbar() {
        show(deviceSecure = true)
        compose.waitUntil(WAIT) { asked.isNotEmpty() }
        compose.runOnIdle { lock.onUnlocked() }
        compose.await("bob")
        fun page(page: SettingsPage, tags: List<String>, texts: List<String>) {
            compose.openSettings(page)
            for (tag in tags) compose.onNodeWithTag(tag).assertExists(page.name)
            for (text in texts) compose.await(text)
            compose.back()
        }
        page(SettingsPage.APPEARANCE, emptyList(), listOf("Stil", "Farbe", "Schriftgröße der Nachrichten", "Chat-Hintergrund", "App-Hintergrund"))
        page(SettingsPage.PRIVACY, listOf("lock", "screenshots"), listOf("Versteckte Chats"))
        page(SettingsPage.NOTIFICATIONS, listOf("callName"), emptyList())
        page(SettingsPage.STATUS, listOf("statusShare", "status/AUTO", "status/AWAY", "status/QUIET"), listOf("Status teilen"))
        page(SettingsPage.HELP, emptyList(), listOf("Lizenzen", "Datenschutzerklärung"))
        page(SettingsPage.ACCOUNT, emptyList(), listOf("Name ändern", "Bild wählen", "Kennung deines Kontos: anna", "Konto löschen"))
        compose.onNodeWithTag("settings/BACKUP").press()
        compose.await("Jetzt sichern")
    }

    @Test
    fun zurueckFuehrtZurUnterseite() {
        show(deviceSecure = false)
        compose.await("bob")
        compose.openSettings(SettingsPage.APPEARANCE)
        for (row in listOf("Chat-Hintergrund", "App-Hintergrund")) {
            compose.onNodeWithText(row).press()
            compose.await("Übernehmen")
            compose.back()
            compose.await("Schriftgröße der Nachrichten")
        }
        compose.back()
        compose.openPage(SettingsPage.HELP)
        compose.onNodeWithText("Lizenzen").press()
        compose.waitUntil(WAIT) { compose.count("Datenschutzerklärung") == 0 }
        compose.back()
        compose.await("Datenschutzerklärung")
        compose.back()
        compose.onNodeWithTag("settings/HELP").assertExists()
    }

    @Test
    fun privatsphaereVerraetNichts() {
        show(deviceSecure = false)
        compose.await("bob")
        compose.onNodeWithTag("tab/settings").performClick()
        compose.await("Sperre, Screenshots, Verstecken")
        compose.await("anna")
        val before = compose.texts()
        container.store.saveHiddenCode("apfel77")
        container.store.setHidden("bob", true)
        compose.onNodeWithTag("tab/chats").performClick()
        compose.await(EMPTY)
        compose.onNodeWithTag("tab/settings").performClick()
        compose.waitUntil(WAIT) { compose.texts() == before }
    }

    @Test
    fun screenshotsSindGesperrtBisManSieErlaubt() {
        show(deviceSecure = false)
        compose.await("bob")
        compose.waitUntil(WAIT) { secureFlag() }
        compose.openSettings(SettingsPage.PRIVACY)
        compose.onNodeWithTag("screenshots").assertIsOff().press()
        compose.waitUntil(WAIT) { !secureFlag() }
        compose.onNodeWithTag("screenshots").assertIsOn()
        compose.onNodeWithTag("screenshots").press()
        compose.waitUntil(WAIT) { secureFlag() }
    }

    @Test
    fun lizenzenNennenDieBausteine() {
        show(deviceSecure = false)
        compose.await("bob")
        compose.openSettings(SettingsPage.HELP)
        compose.onNodeWithText("Lizenzen").press()
        fun named(name: String) = compose.onAllNodesWithText(name, substring = true).fetchSemanticsNodes().isNotEmpty()
        compose.waitUntil(WAIT) { named("libsignal (org.signal)") }
        for (name in listOf("WebRTC (", "SQLCipher (")) assertEquals(true, named(name), name)
        val text = compose.activity.assets.open("licenses.txt").bufferedReader().readText()
        for (title in listOf("Apache License 2.0", "WebRTC", "SQLCipher", "GNU Affero General Public License 3")) {
            assertEquals(true, "=== $title ===" in text, title)
        }
    }

    @Test
    fun vollbildHinweisNurWennGesperrt() {
        var opened = 0
        var allowed by mutableStateOf(true)
        screen.show { KumpelfunkTheme { FullScreenCallHint(allowed) { opened++ } } }
        assertEquals(0, compose.count("Anrufe im Vollbild erlauben"))
        allowed = false
        compose.await("Anrufe im Vollbild erlauben")
        compose.onNodeWithText("Anrufe im Vollbild erlauben").performClick()
        assertEquals(1, opened)
    }
}

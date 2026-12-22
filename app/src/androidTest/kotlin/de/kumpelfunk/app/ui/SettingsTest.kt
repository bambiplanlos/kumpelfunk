package de.kumpelfunk.app.ui

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import de.kumpelfunk.app.BuildConfig
import de.kumpelfunk.app.security.AppLock
import de.kumpelfunk.core.store.Contact
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import androidx.compose.ui.test.ExperimentalTestApi
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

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
    private var onSuccess: (() -> Unit)? = null

    private fun show(deviceSecure: Boolean) = screen.show {
        KumpelfunkTheme { AppGate(container, lock, deviceSecure, authenticate = { onSuccess = it }) }
    }

    private fun secureFlag() =
        compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    @Test
    fun gesperrtIstKeinInhaltSichtbar() {
        show(deviceSecure = true)
        compose.await("Entsperren")
        assertEquals(0, compose.count("bob"))
        compose.waitUntil(WAIT) { onSuccess != null }
        compose.runOnIdle { onSuccess!!() }
        compose.await("bob")
        assertEquals(0, compose.count("Entsperren"))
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
        compose.onNodeWithContentDescription("Einstellungen").performClick()
        compose.onNodeWithTag("server").performTextReplacement("http://unsicher")
        compose.onNodeWithText("Adresse übernehmen").assertIsNotEnabled()
        compose.onNodeWithTag("server").performTextReplacement("https://192.168.1.5:8443/")
        compose.onNodeWithText("Adresse übernehmen").press()
        compose.waitUntil(WAIT) { api.logins == 2 }
        assertEquals("https://192.168.1.5:8443", container.settings.serverUrl)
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
        compose.onNodeWithContentDescription("Einstellungen").performClick()
        compose.onNodeWithTag("lock").assertIsNotEnabled().assertIsOff()
        compose.onNodeWithText("Richte zuerst in Android eine Bildschirmsperre ein.").assertIsDisplayed()
    }

    @Test
    fun screenshotsSindGesperrtBisManSieErlaubt() {
        show(deviceSecure = false)
        compose.await("bob")
        compose.waitUntil(WAIT) { secureFlag() }
        compose.onNodeWithContentDescription("Einstellungen").performClick()
        compose.onNodeWithTag("screenshots").assertIsOff().performClick()
        compose.waitUntil(WAIT) { !secureFlag() }
        compose.onNodeWithTag("screenshots").assertIsOn()
        compose.onNodeWithTag("screenshots").performClick()
        compose.waitUntil(WAIT) { secureFlag() }
    }
}

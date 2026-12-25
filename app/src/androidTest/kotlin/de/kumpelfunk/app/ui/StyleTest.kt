package de.kumpelfunk.app.ui

import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowInsetsControllerCompat
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.data.ChatBackground
import de.kumpelfunk.app.data.ThemeMode
import de.kumpelfunk.app.data.Wallpaper
import de.kumpelfunk.app.data.Wallpapers
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MessageState
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test

// Ohne diesen Dispatcher liefen Effekte nach withContext im Hintergrund-Thread weiter, anders als in der App.
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class StyleTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(StandardTestDispatcher())
    private val screen = TestScreen(compose)
    private val container = testContainer(FakeServerApi())
    private val settings = container.settings
    private var scans = 0

    @After
    fun closeScreen() = screen.close()

    @Composable
    private fun App(fontScale: Float) = CompositionLocalProvider(
        LocalDensity provides Density(LocalDensity.current.density, fontScale), LocalQrScanner provides { _ -> { scans++ } },
    ) { KumpelfunkTheme(settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }

    private fun show(style: AppStyle, bob: Boolean = true, fontScale: Float = 1f) {
        settings.setThemeMode(ThemeMode.LIGHT)
        settings.setStyle(style)
        if (bob) {
            container.store.saveContact(Contact("bob"))
            container.store.saveMessage(message("1", "Moin", MessageState.RECEIVED))
        }
        screen.show { App(fontScale) }
        compose.await(if (bob) "bob" else EMPTY)
    }

    private fun exists(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** Wartet, bis die Chatliste wirklich so aussieht. */
    private fun switch(style: AppStyle) {
        settings.setStyle(style)
        compose.waitUntil(WAIT) { exists("strata") == (style == AppStyle.SEAM) && compose.count("Suchen") == if (style == AppStyle.TIDY) 1 else 0 }
    }

    @Test
    fun uhrzeitAufDunklemKopfIstHell() {
        show(AppStyle.SEAM)
        fun darkSymbols() = compose.runOnUiThread {
            compose.activity.window.let { WindowInsetsControllerCompat(it, it.decorView).isAppearanceLightStatusBars }
        }
        compose.waitUntil(WAIT) { !darkSymbols() }
        compose.onNodeWithText("Neuer Chat").performClick()
        compose.waitUntil(WAIT) { darkSymbols() }
        compose.back()
        compose.waitUntil(WAIT) { !darkSymbols() }
        settings.setStyle(AppStyle.TIDY)
        compose.waitUntil(WAIT) { darkSymbols() }
    }

    @Test
    fun chatKopfHatDieFarbeDesKontakts() {
        show(AppStyle.COLORFUL)
        compose.onNodeWithText("bob").performClick()
        compose.waitUntil(WAIT) { exists("contactHeader") }
        val pixel = compose.onNodeWithTag("contactHeader").captureToImage().asAndroidBitmap().let { it.getPixel(it.width / 2, it.height - 3) }
        val wanted = avatarColor("bob").toArgb()
        for (shift in listOf(0, 8, 16)) assertTrue(abs((pixel shr shift and 255) - (wanted shr shift and 255)) <= 2, Integer.toHexString(pixel))
    }

    @Test
    fun appHintergrundHatVorrang() {
        show(AppStyle.SEAM)
        assertTrue(exists("strata"))
        container.wallpapers.set(Wallpapers.APP, Wallpaper(ChatBackground.FOREST))
        compose.waitUntil(WAIT) { exists("backdrop") }
        compose.waitUntil(WAIT) { !exists("strata") }
    }

    @Test
    fun sucheImmerSichtbar() {
        show(AppStyle.TIDY)
        compose.onNodeWithText("Suchen").press()
        compose.waitUntil(WAIT) { exists("search") }
        compose.onNodeWithTag("search").assertIsFocused()
    }

    @Test
    fun filterBleibenInJedemStil() {
        show(AppStyle.TIDY)
        for (style in AppStyle.entries) {
            switch(style)
            for (filter in listOf("ALL", "UNREAD", "VERIFIED")) compose.onNodeWithTag("filter/$filter").assertExists("$style $filter")
        }
    }

    @Test
    fun geheimcodeGehtInJedemStil() {
        container.store.saveHiddenCode("apfel77")
        show(AppStyle.TIDY)
        for (style in AppStyle.entries) {
            switch(style)
            if (style == AppStyle.TIDY) compose.onNodeWithText("Suchen").press()
            else compose.onNodeWithContentDescription("Suchen").performClick()
            compose.onNodeWithTag("search").performTextInput("apfel77")
            compose.await("Versteckte Chats")
            compose.back()
            compose.await("bob")
        }
    }

    @Test
    fun startbildZeigtBeideWege() {
        show(AppStyle.SEAM, bob = false)
        assertEquals(0, compose.count("Neuer Chat"))
        compose.onNodeWithText("Meinen Code zeigen").press()
        compose.waitUntil(WAIT) { compose.count(EMPTY) == 0 }
        compose.onNodeWithText("Lass deinen Kumpel diesen Code mit Kumpelfunk scannen.").assertExists()
        compose.back()
        compose.await(EMPTY)
    }

    @Test
    fun kameraOeffnetSichJedesMalGenauEinmal() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { if (screen.visible) App(1f) }
        for (n in 1..2) {
            compose.await(EMPTY)
            compose.onNodeWithText("Code scannen").press()
            compose.waitUntil(WAIT) { scans == n }
            restoration.emulateSavedInstanceStateRestore()
            compose.await("Bild mit Code öffnen")
            assertEquals(n, scans)
            compose.back()
        }
    }

    @Test
    fun nurVersteckteChatsWieLeer() {
        show(AppStyle.COLORFUL, bob = false)
        val empty = compose.texts()
        container.store.saveHiddenCode("apfel77")
        container.store.saveContact(Contact("bob"))
        compose.await("bob")
        container.store.setHidden("bob", true)
        compose.await(EMPTY)
        compose.waitUntil(WAIT) { compose.texts() == empty }
    }

    /** Mit dem Finger, wie im echten Leben: press() träfe auch, was gar nicht zu sehen ist. */
    private fun reach(text: String) {
        var swipes = 0
        while (!whole(compose.onNodeWithText(text))) {
            assertTrue(swipes++ < 8, "$text nicht erreichbar")
            compose.onNodeWithTag("chatList").performTouchInput { swipeUp(height * .7f, height * .4f) }
            // Erst ausrollen lassen, sonst hält das Tippen nur die Liste an.
            compose.mainClock.advanceTimeBy(2_000)
        }
        compose.onNodeWithText(text).performClick()
    }

    @Test
    fun einladenVomStartbildUndZurueck() {
        show(AppStyle.SEAM, bob = false)
        // Bei normaler Schrift ohne Rollen zu sehen, sonst findet es niemand.
        compose.waitUntil(WAIT) { whole(compose.onNodeWithText("Jemanden einladen")) }
        reach("Jemanden einladen")
        compose.await("Einladung als Bild teilen")
        assertEquals(0, compose.count(EMPTY))
        compose.back()
        compose.await(EMPTY)
        assertEquals(0, compose.count("Kontakt hinzufügen"))
        assertTrue(exists("chatList"))
    }

    /** So breit wie ein quer gehaltenes Handy. Dort schöbe ein mitwachsendes Bild alle Knöpfe aus dem Blick. */
    @Test
    fun startbildBleibtImQuerformatKlein() {
        settings.setStyle(AppStyle.SEAM)
        val density = compose.activity.resources.displayMetrics.widthPixels / 800f
        screen.show {
            CompositionLocalProvider(LocalDensity provides Density(density, 1f)) {
                KumpelfunkTheme(settings) { Surface(Modifier.fillMaxSize()) { StartPicture({}, {}, {}) } }
            }
        }
        compose.await(EMPTY)
        val top = compose.onNodeWithText(EMPTY).fetchSemanticsNode().boundsInRoot.top / density
        assertTrue(top < 300, "Titel erst bei $top dp")
    }

    @Test
    fun startbildMitGroesserSchrift() {
        show(AppStyle.SEAM, bob = false, fontScale = 2f)
        reach("Meinen Code zeigen")
        compose.await("Dein Code")
        compose.back()
        compose.waitUntil(WAIT) { exists("chatList") }
        reach("Code scannen")
        compose.waitUntil(WAIT) { scans == 1 }
    }

    /** Sichtbar in voller Höhe, nicht abgeschnitten. */
    private fun whole(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().let { it.size.height > 0 && it.boundsInRoot.height >= it.size.height - 1 }

    @Test
    fun kopfWaechstMitGrosserSchrift() {
        container.store.saveContact(Contact("bob", name = "Bob", nickname = "Bob vom Verein", timer = 604_800))
        container.store.saveMessage(message("1", "Moin", MessageState.RECEIVED))
        settings.setThemeMode(ThemeMode.LIGHT)
        screen.show { App(2f) }
        compose.await("Bob vom Verein")
        compose.onNodeWithText("Bob vom Verein").performClick()
        val timer = compose.onNodeWithText("Selbstlöschend", substring = true, useUnmergedTree = true)
        compose.waitUntil(WAIT) { exists("messages") }
        compose.waitUntil(WAIT) { whole(timer) }
        assertTrue(whole(compose.onNodeWithText("Bob vom Verein", useUnmergedTree = true)))
    }

    @Test
    fun hinweisErscheintUeberDemStartbild() {
        show(AppStyle.SEAM, bob = false, fontScale = 2f)
        settings.setBackupReminder(true)
        compose.await("Zeit für eine neue Sicherung")
        compose.onNodeWithText("Zeit für eine neue Sicherung").assertIsDisplayed()
    }

    @Test
    fun hinweisErscheintUeberNurAnfragen() {
        container.store.saveContact(Contact("eve", request = true))
        settings.setThemeMode(ThemeMode.LIGHT)
        screen.show { App(2f) }
        compose.await("eve möchte dir schreiben")
        assertEquals(0, compose.count(EMPTY))
        settings.setBackupReminder(true)
        compose.await("Zeit für eine neue Sicherung")
        compose.onNodeWithText("Zeit für eine neue Sicherung").assertIsDisplayed()
    }

    @Test
    fun kachelnEinspaltigBeiGrosserSchrift() {
        show(AppStyle.COLORFUL, fontScale = 1.5f)
        compose.onNodeWithTag("tab/settings").performClick()
        compose.waitUntil(WAIT) { exists("settings/PRIVACY") }
        fun left(page: SettingsPage) = compose.onNodeWithTag("settings/$page").fetchSemanticsNode().positionInRoot.x
        assertEquals(left(SettingsPage.APPEARANCE), left(SettingsPage.PRIVACY))
    }

    @Test
    fun stilWirktSofort() {
        show(AppStyle.SEAM)
        compose.openSettings(SettingsPage.APPEARANCE)
        compose.onNodeWithTag("style/SEAM").assertIsSelected()
        compose.onNodeWithTag("style/TIDY").performClick()
        assertEquals(AppStyle.TIDY, settings.style.value)
        compose.waitUntil(WAIT) { compose.onNodeWithTag("style/TIDY").fetchSemanticsNode().config[SemanticsProperties.Selected] }
        compose.back()
        compose.onNodeWithTag("tab/chats").performClick()
        compose.onNodeWithText("Suchen").assertExists()
    }
}

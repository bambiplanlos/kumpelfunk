package de.kumpelfunk.app.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.data.Settings
import de.kumpelfunk.app.data.ThemeMode
import de.kumpelfunk.app.security.AppLock
import de.kumpelfunk.core.status.OwnStatus
import de.kumpelfunk.core.status.StatusKeys
import de.kumpelfunk.core.status.StatusKind
import de.kumpelfunk.core.status.StatusSlip
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ServerFrame
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.After
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class StatusScreensTest {
    @get:Rule
    val compose = createComposeRule(testContext())
    private val screen = TestScreen(compose)

    @After
    fun closeScreen() = screen.close()

    private val api = FakeServerApi()
    private val container = testContainer(api)
    private val own = ByteArray(32) { 1 }
    private val theirs = ByteArray(32) { 2 }
    private var number = 0L

    private fun show() = screen.show { KumpelfunkTheme(container.settings) { KumpelfunkRoot(container) } }

    /** Wie nach einer fertigen Absprache: Beide teilen und kennen den Schlüssel des anderen. */
    private fun share(with: Contact = Contact("bob", accountId = "acc-bob"), on: AppContainer = container) {
        on.store.saveContact(with)
        on.store.saveMessage(message("m-${with.username}", "Moin", MessageState.SENT, with.username))
        on.store.saveStatusSharing(true)
        on.store.saveStatusKeys(StatusKeys(with.username, own, 0, theirs, 0, null))
    }

    private fun slip(kind: StatusKind, age: Long = 0, from: String = "bob") {
        api.frames.trySend(ServerFrame.Slip(from, "acc-$from", StatusSlip(kind, ++number, 0).seal(theirs, from, "anna"), age))
    }

    private fun dots(text: String) = compose.onAllNodesWithContentDescription(text, useUnmergedTree = true).fetchSemanticsNodes().size
    private fun awaitDot(text: String) = compose.waitUntil(WAIT) { dots(text) == 1 }

    @Test
    fun teilenIstAnfangsAus() {
        container.store.saveContact(Contact("bob"))
        show()
        compose.await("bob")
        compose.openSettings(SettingsPage.STATUS)
        compose.await("Status teilen")
        compose.onNodeWithTag("statusShare").assertIsOff()
        assertEquals(false, container.store.statusSharing())
        compose.onNodeWithTag("status/AUTO").assertIsSelected()
        compose.await("Du teilst deinen Status nicht. Was du hier wählst, sieht niemand.")
        compose.onNodeWithTag("statusShare").press()
        compose.waitUntil(WAIT) { container.store.statusSharing() }
        compose.waitUntil(WAIT) { compose.count("Du teilst deinen Status nicht. Was du hier wählst, sieht niemand.") == 0 }
        compose.onNodeWithTag("statusShare").assertIsOn()
    }

    @Test
    fun statusStehtUnterDemNamen() {
        share()
        show()
        compose.await("bob")
        slip(StatusKind.ONLINE)
        awaitDot("online")
        compose.onNodeWithText("bob").performClick()
        fun header(text: String) = compose.waitUntil(WAIT) {
            compose.onAllNodesWithTag("messages").fetchSemanticsNodes().isNotEmpty() && compose.texts().count { it == text } == 1
        }
        header("online")
        slip(StatusKind.LAST_SEEN)
        header("zuletzt online vor weniger als 1 Std.")
        slip(StatusKind.LAST_SEEN, age = 2 * 3_600_000 + 60_000)
        header("zuletzt online vor 2 Std.")
        slip(StatusKind.AWAY)
        header("abwesend")
        slip(StatusKind.QUIET)
        header("nicht stören")
    }

    @Test
    fun punktHatVorlesetext() {
        share()
        show()
        compose.await("bob")
        for (style in AppStyle.entries) for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
            container.settings.setStyle(style)
            container.settings.setThemeMode(mode)
            for ((kind, text) in listOf(StatusKind.ONLINE to "online", StatusKind.AWAY to "abwesend", StatusKind.QUIET to "nicht stören")) {
                slip(kind)
                awaitDot(text)
                compose.onNodeWithContentDescription(text, useUnmergedTree = true).assertIsDisplayed()
            }
        }
        slip(StatusKind.LAST_SEEN)
        compose.waitUntil(WAIT) { container.client.statuses.value["bob"]?.kind == StatusKind.LAST_SEEN }
        compose.waitUntil(WAIT) { listOf("online", "abwesend", "nicht stören").all { dots(it) == 0 } }
    }

    @Test
    fun ohneTeilenStehtNichts() {
        share()
        show()
        compose.await("bob")
        slip(StatusKind.ONLINE)
        awaitDot("online")
        container.client.setStatusSharing(false)
        compose.waitUntil(WAIT) { dots("online") == 0 }
        slip(StatusKind.ONLINE)
        compose.onNodeWithText("bob").performClick()
        compose.await("Moin")
        compose.settle()
        assertTrue("online" !in compose.texts())
    }

    @Test
    fun gruppeZeigtKeinenStatus() {
        share()
        container.store.saveGroup(Group("g1", "Verein", listOf("anna", "bob"), "anna", 1))
        show()
        compose.await("Verein")
        slip(StatusKind.ONLINE)
        // Genau einer, der am eigenen Chat mit bob.
        awaitDot("online")
        compose.onNodeWithText("Verein").performClick()
        compose.await("2 Personen")
        compose.settle()
        assertTrue("online" !in compose.texts())
        assertEquals(0, dots("online"))
    }

    @Test
    fun versteckterChatZeigtKeinenStatus() {
        share()
        container.store.saveHiddenCode("apfel77")
        show()
        compose.await("bob")
        slip(StatusKind.ONLINE)
        awaitDot("online")
        container.hide("bob", null)
        compose.await(EMPTY)
        slip(StatusKind.ONLINE)
        compose.onNodeWithContentDescription("Suchen").performClick()
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("search").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("search").performTextInput("apfel77")
        compose.await("bob")
        compose.settle()
        assertEquals(0, dots("online"))
        compose.onNodeWithText("bob").performClick()
        compose.await("Moin")
        compose.settle()
        assertTrue("online" !in compose.texts())
    }

    /** Am Client vorbei versteckt, er kennt den Status also noch. Trotzdem gibt ihn die versteckte Liste nicht weiter. */
    @Test
    fun versteckteListeZeigtAuchBekanntenStatusNicht() {
        share()
        container.store.saveHiddenCode("apfel77")
        show()
        compose.await("bob")
        slip(StatusKind.ONLINE)
        awaitDot("online")
        container.store.setHidden("bob", true)
        compose.await(EMPTY)
        compose.onNodeWithContentDescription("Suchen").performClick()
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("search").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("search").performTextInput("apfel77")
        compose.await("Versteckte Chats")
        compose.await("bob")
        compose.settle()
        assertEquals(0, dots("online"))
        // Sonst hätte die Liste gar nichts zu verschweigen gehabt.
        assertEquals(StatusKind.ONLINE, container.client.statuses.value["bob"]?.kind)
    }

    private fun kinds(api: FakeServerApi) =
        api.sent.filterIsInstance<ClientFrame.Slip>().map { StatusSlip.open(it.body, own, "anna", "bob")?.kind }

    private fun eventually(api: FakeServerApi, vararg kinds: StatusKind) {
        val end = System.currentTimeMillis() + 10_000
        while (kinds(api) != kinds.toList()) {
            assertTrue(System.currentTimeMillis() < end, "${kinds(api)}")
            Thread.sleep(50)
        }
    }

    /** Ohne Oberfläche: nur, was wirklich an den Server geht. */
    @Test
    fun gesperrteAppIstNichtOnline() {
        val lock = AppLock(SystemClock::elapsedRealtime)
        val api = FakeServerApi().apply { knowsSlips = true }
        val container = testContainer(api, lock = lock, deviceSecure = true)
        share(on = container)
        try {
            container.setVisible(true)
            Thread.sleep(1_500)
            assertEquals(emptyList(), kinds(api))
            lock.onUnlocked()
            eventually(api, StatusKind.ONLINE)
            // Noch einmal „sichtbar“ wie beim Drehen ändert nichts.
            container.setVisible(true)
            Thread.sleep(500)
            eventually(api, StatusKind.ONLINE)
            container.setVisible(false)
            eventually(api, StatusKind.ONLINE, StatusKind.LAST_SEEN)
        } finally {
            container.disconnect()
        }
    }

    /** Beim Start gilt sofort die gespeicherte Auswahl: kein „online“ und kein „zuletzt online“ dazwischen. */
    private fun startSendsOnly(kind: StatusKind, choose: (Settings) -> Unit) {
        val before = testContainer(FakeServerApi(), deviceSecure = true)
        share(on = before)
        choose(before.settings)
        val lock = AppLock(SystemClock::elapsedRealtime)
        val api = FakeServerApi().apply { knowsSlips = true }
        val container = restartedContainer(api, lock, deviceSecure = true)
        try {
            container.setVisible(true)
            lock.onUnlocked()
            eventually(api, kind)
            container.setVisible(false)
            Thread.sleep(1_500)
            assertEquals(listOf<StatusKind?>(kind), kinds(api))
        } finally {
            container.disconnect()
        }
    }

    @Test
    fun startMitAbwesendSchicktNurAbwesend() = startSendsOnly(StatusKind.AWAY) { it.setOwnStatus(OwnStatus.AWAY) }

    @Test
    fun startMitNichtStoerenSchicktNurNichtStoeren() = startSendsOnly(StatusKind.QUIET) { it.setQuietUntil(Long.MAX_VALUE) }

    /** Der eine Schalter: Seite, Hinweis in der Chatliste und Einstellung sagen immer dasselbe. */
    @Test
    fun nichtStoerenIstEinSchalter() {
        container.store.saveContact(Contact("bob"))
        show()
        compose.await("bob")
        compose.openSettings(SettingsPage.STATUS)
        compose.onNodeWithTag("status/AWAY").press()
        compose.waitUntil(WAIT) { container.settings.ownStatus.value == OwnStatus.AWAY }
        val before = System.currentTimeMillis()
        compose.onNodeWithTag("status/QUIET").press()
        compose.await("1 Stunde")
        compose.onNodeWithText("8 Stunden").assertIsDisplayed()
        compose.onNodeWithText("Bis zum Ausschalten").assertIsDisplayed()
        compose.onNodeWithText("1 Stunde").press()
        compose.waitUntil(WAIT) { container.settings.isQuiet() }
        assertTrue(container.settings.quietUntil.value - before in 3_600_000..3_660_000)
        compose.onNodeWithTag("status/QUIET").assertIsSelected()
        compose.back()
        compose.onNodeWithTag("tab/chats").performClick()
        compose.await("Nicht stören ist an")
        compose.onNodeWithText("Ausschalten").press()
        compose.waitUntil(WAIT) { !container.settings.isQuiet() }
        compose.openSettings(SettingsPage.STATUS)
        compose.onNodeWithTag("status/AWAY").assertIsSelected()
    }

    /** Hoch und quer, bei doppelter Schrift: Jede Zeile der Seite lässt sich herholen, im Chat bleiben Name und Status ganz. */
    private fun large(low: Boolean) {
        share(Contact("bob", accountId = "acc-bob", name = "Bob", nickname = "Bob vom Verein", timer = 604_800))
        screen.show {
            val app = @Composable { KumpelfunkTheme(container.settings) { KumpelfunkRoot(container) } }
            if (low) LowScreen(app) else CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f), app)
        }
        fun whole(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().let { it.size.height > 0 && it.boundsInRoot.height >= it.size.height - 1 }
        compose.await("Bob vom Verein")
        slip(StatusKind.LAST_SEEN)
        compose.waitUntil(WAIT) { container.client.statuses.value.isNotEmpty() }
        compose.onNodeWithText("Bob vom Verein").performClick()
        for (text in listOf("Bob vom Verein", "zuletzt online vor weniger als 1 Std.")) {
            compose.waitUntil(WAIT) { compose.texts().count { it == text } == 1 && whole(compose.onNodeWithText(text, useUnmergedTree = true)) }
        }
        compose.onNodeWithTag("message").assertIsDisplayed()
        compose.back()
        compose.openSettings(SettingsPage.STATUS)
        for (tag in listOf("statusShare", "status/AUTO", "status/AWAY", "status/QUIET")) compose.scrollTo(compose.onNodeWithTag(tag)).assertIsDisplayed()
        compose.scrollTo(compose.onNodeWithText("Beide brauchen mindestens Version 1.18.", substring = true)).assertIsDisplayed()
        compose.onNodeWithTag("status/QUIET").press()
        compose.await("Bis zum Ausschalten")
        compose.scrollTo(compose.onNodeWithText("Bis zum Ausschalten")).assertIsDisplayed().press()
        compose.waitUntil(WAIT) { container.settings.quietUntil.value == Long.MAX_VALUE }
    }

    @Test
    fun mitGrosserSchriftBleibtAllesErreichbar() = large(low = false)

    @Test
    fun querMitGrosserSchriftBleibtAllesErreichbar() = large(low = true)
}

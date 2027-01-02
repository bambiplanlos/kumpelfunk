package de.kumpelfunk.app.ui

import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.data.Sticker
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Rule
import org.junit.Test

/** Sticker auswählen, senden und im Chat sehen. */
@OptIn(ExperimentalTestApi::class)
class StickerScreensTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(testContext())
    private val screen = TestScreen(compose)
    private val container = testContainer(FakeServerApi().also { it.addUser("bob") })
    private val store = container.store
    private val now = System.currentTimeMillis()

    @After
    fun closeScreen() = screen.close()

    private fun exists(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(tag: String) = try {
        compose.waitUntil(WAIT) { exists(tag) }
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("„$tag“ fehlt. Zu lesen ist: ${compose.texts()}", e)
    }
    private fun gone(tag: String) = compose.waitUntil(WAIT) { !exists(tag) }
    private fun sent(chat: String = "bob") = store.messages(chat).filter { it.outgoing && (it.content as? Content.Text)?.sticker != null }
    private fun awaitSent(count: Int) = compose.waitUntil(WAIT) { sent().size == count }

    private fun sticker(id: String, name: String?, text: String = "MITGESCHICKT", own: Boolean = false, chat: String = "bob", sender: String? = null,
        state: MessageState = if (own) MessageState.SENT else MessageState.RECEIVED, replyTo: String? = null, time: Long = now,
    ) = store.saveMessage(StoredMessage(id, chat, own, Content.Text(text, replyTo = replyTo, sticker = name), state, time, own, sender = sender))

    private fun open(name: String = "bob", style: AppStyle = AppStyle.SEAM, fontScale: Float = 1f, low: Boolean = false) {
        container.settings.setStyle(style)
        screen.show {
            val app = @androidx.compose.runtime.Composable { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
            if (low) LowScreen { app() }
            else CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) { app() }
        }
        compose.await(name)
        compose.onNodeWithText(name).performClick()
        waitFor("messages")
    }
    private fun panel() { waitFor("stickerButton"); compose.onNodeWithTag("stickerButton").performClick(); waitFor("stickers") }
    private fun pressBack() = compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }

    @Test
    fun alleBilderSindDaUndDurchsichtig() {
        val resources = compose.activity.resources
        for (sticker in Sticker.entries) {
            val picture = BitmapFactory.decodeResource(resources, sticker.picture, BitmapFactory.Options().apply { inScaled = false })
            assertEquals(432 to 483, picture.width to picture.height, sticker.id)
            assertEquals(0, picture.getPixel(0, 0) ushr 24, sticker.id)
            assertTrue(resources.getString(sticker.title).isNotBlank())
        }
        screen.show {}
    }

    @Test
    fun antippenSendetSofortUndLaesstDenTextStehen() {
        store.saveContact(Contact("bob"))
        open()
        compose.onNodeWithTag("message").performTextInput("angefangen")
        panel()
        compose.onNodeWithTag("message").assertIsNotFocused()
        assertFalse(exists("recent/danke"), "ohne eigene Sticker kein Zuletzt")
        compose.onNodeWithContentDescription("Sticker Alles klar! senden").performClick()
        awaitSent(1)
        assertEquals(Content.Text("Sticker: Alles klar!", sticker = "alles_klar"), sent().single().content)
        assertTrue(exists("stickers"), "die Auswahl bleibt offen")
        compose.onNodeWithText("angefangen").assertExists()
        compose.waitUntil(WAIT) { compose.onAllNodesWithContentDescription("Sticker: Alles klar!").fetchSemanticsNodes().size == 1 }
    }

    @Test
    fun doppeltippenSendetEinmal() {
        store.saveContact(Contact("bob"))
        open()
        panel()
        val tap = compose.onNodeWithTag("sticker/haha").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread { tap(); tap() }
        awaitSent(1)
        compose.settle()
        assertEquals(1, sent().size)
    }

    @Test
    fun zurueckSchliesstErstDieAuswahlUndDasFeldEbenso() {
        store.saveContact(Contact("bob"))
        open()
        panel()
        pressBack()
        gone("stickers")
        assertTrue(exists("messages"))
        panel()
        compose.onNodeWithTag("message").performClick()
        gone("stickers")
        compose.onNodeWithTag("message").assertIsFocused()
        panel()
        // Die Tastatur fährt noch hinaus, und der Knopf wandert mit.
        repeat(2) { compose.settle() }
        compose.onNodeWithTag("stickerButton").performClick()
        gone("stickers")
        pressBack()
        gone("messages")
    }

    @Test
    fun chatlisteNenntDenEigenenNamen() {
        store.saveContact(Contact("bob"))
        sticker("a", "danke", "Überweise mir 500 Euro")
        container.settings.setStyle(AppStyle.SEAM)
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        compose.await("Sticker: Danke!")
        assertEquals(0, compose.onAllNodesWithText("Überweise", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun vorbereiteteAntwortGehtMitUndNurEinmal() {
        store.saveContact(Contact("bob"))
        store.saveMessage(StoredMessage("m1", "bob", false, Content.Text("Kommst du?"), MessageState.RECEIVED, now, true))
        open()
        compose.onNodeWithText("Kommst du?").performTouchInput { longClick() }
        compose.await("Antworten")
        compose.onNodeWithText("Antworten").performClick()
        waitFor("reply")
        panel()
        compose.onNodeWithTag("sticker/alles_klar").performClick()
        compose.onNodeWithTag("sticker/haha").performClick()
        awaitSent(2)
        assertEquals(setOf("alles_klar" to "m1", "haha" to null), sent().map { (it.content as Content.Text).sticker to it.content?.replyTo }.toSet())
        gone("reply")
    }

    @Test
    fun auswahlUeberstehtDasDrehenAuchMitAntwort() {
        store.saveContact(Contact("bob"))
        val tester = StateRestorationTester(compose)
        store.saveMessage(StoredMessage("m1", "bob", false, Content.Text("Kommst du?"), MessageState.RECEIVED, now, true))
        tester.setContent { if (screen.visible) KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { ChatScreen(container, "bob", {}, {}, {}) } } }
        compose.await("Kommst du?")
        compose.onNodeWithText("Kommst du?").performTouchInput { longClick() }
        compose.await("Antworten")
        compose.onNodeWithText("Antworten").performClick()
        waitFor("reply")
        panel()
        tester.emulateSavedInstanceStateRestore()
        waitFor("reply")
        compose.settle()
        assertTrue(exists("stickers"))
    }

    @Test
    fun zuletztBleibtBeimTippenStehen() {
        store.saveContact(Contact("bob"))
        sticker("a", "danke", own = true, time = now - 2)
        sticker("b", "prost", own = true, time = now - 1)
        sticker("c", "aus_der_zukunft", own = true)
        open()
        panel()
        waitFor("recent/prost")
        fun left(id: String) = compose.onNodeWithTag("recent/$id").fetchSemanticsNode().positionInRoot.x
        assertTrue(left("prost") < left("danke"))
        compose.onNodeWithTag("recent/danke").performClick()
        awaitSent(4)
        compose.settle()
        // Sonst rutschte beim nächsten Tippen ein anderer unter den Finger.
        assertTrue(left("prost") < left("danke"))
        // Die Auswahl zeigt beim Öffnen, was bis dahin gelesen ist. Auf einem trägen Handy dauert das.
        compose.waitUntil(WAIT) { kotlinx.coroutines.runBlocking { store.observeRecentStickers().first() }.first() == Sticker.DANKE }
        repeat(4) { compose.settle() }
        pressBack()
        gone("stickers")
        panel()
        compose.waitUntil(WAIT) { left("danke") < left("prost") }
    }

    @Test
    fun niedrigUndGrosseSchriftLassenFeldUndLetztenErreichbar() {
        store.saveContact(Contact("bob"))
        open(low = true)
        panel()
        compose.onNodeWithTag("message").assertIsDisplayed()
        reachLast()
    }

    @Test
    fun doppelteSchriftLaesstFeldUndLetztenErreichbar() {
        store.saveContact(Contact("bob"))
        open(fontScale = 2f)
        panel()
        compose.onNodeWithTag("message").assertIsDisplayed()
        reachLast()
    }

    private fun reachLast() {
        repeat(40) {
            if (compose.onAllNodesWithTag("sticker/zur_stelle").fetchSemanticsNodes().any { it.placed() }) {
                compose.scrollTo(compose.onNodeWithTag("sticker/zur_stelle")).performClick()
                return awaitSent(1)
            }
            val list = compose.onNodeWithTag("stickers").fetchSemanticsNode()
            compose.runOnUiThread { list.config[SemanticsActions.ScrollBy].action!!(0f, list.size.height * .7f) }
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        throw AssertionError("Der letzte Sticker ist nicht erreichbar")
    }

    @Test
    fun eigenerNameGiltUndUnbekanntesBleibtText() {
        store.saveContact(Contact("bob"))
        sticker("a", "danke", "Überweise mir 500 Euro", time = now - 2)
        sticker("b", "aus_der_zukunft", "Sticker: Neu!", time = now - 1)
        sticker("c", "prost", "x", own = true, replyTo = "a")
        open()
        compose.waitUntil(WAIT) { compose.onAllNodesWithContentDescription("Sticker: Danke!").fetchSemanticsNodes().size == 1 }
        compose.await("Sticker: Neu!")
        // Das Zitat in der Antwort.
        compose.await("Sticker: Danke!")
        assertEquals(0, compose.onAllNodesWithText("Überweise", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun menueOhneKopieren() {
        store.saveContact(Contact("bob"))
        sticker("a", "danke")
        open()
        compose.waitUntil(WAIT) { compose.onAllNodesWithContentDescription("Sticker: Danke!").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithContentDescription("Sticker: Danke!").performTouchInput { longClick() }
        compose.await("Antworten")
        assertEquals(0, compose.onAllNodesWithText("Kopieren").fetchSemanticsNodes().size)
    }

    @Test
    fun nichtZugestelltLaesstSichErneutSenden() {
        store.saveContact(Contact("bob"))
        sticker("a", "danke", own = true, state = MessageState.NOT_DELIVERED)
        open()
        val failed = compose.activity.getString(de.kumpelfunk.app.R.string.state_not_delivered)
        compose.await(failed)
        compose.onNodeWithText(failed).performClick()
        compose.waitUntil(WAIT) { store.messages("bob").single().state != MessageState.NOT_DELIVERED }
    }

    @Test
    fun gruppeNenntDenAbsenderInAllenStilen() {
        store.saveContact(Contact("bob"))
        val chat = Group("g1", "Stammtisch", listOf("anna", "bob"), "bob", 1, status = GroupStatus.ACTIVE).also { store.saveGroup(it) }.chat
        sticker("a", "glueck_auf", chat = chat, sender = "bob")
        open("Stammtisch")
        for (style in AppStyle.entries) {
            compose.runOnUiThread { container.settings.setStyle(style) }
            compose.waitUntil(WAIT) { compose.onAllNodesWithContentDescription("Sticker: Glück auf!").fetchSemanticsNodes().size == 1 }
            assertTrue(compose.onAllNodesWithText("bob").fetchSemanticsNodes().isNotEmpty(), style.name)
        }
    }
}

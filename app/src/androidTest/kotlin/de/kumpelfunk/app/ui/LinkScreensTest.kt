package de.kumpelfunk.app.ui

import android.content.Intent
import android.text.SpannedString
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.MessageState
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Rule
import org.junit.Test

/** Links antippen und Text aus anderen Apps annehmen. */
@OptIn(ExperimentalTestApi::class)
class LinkScreensTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(testContext())
    private val screen = TestScreen(compose)
    private val container = testContainer(FakeServerApi())
    private val store = container.store
    private val shared = MutableStateFlow<String?>(null)

    @After
    fun closeScreen() = screen.close()

    private fun exists(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(tag: String) = compose.waitUntil(WAIT) { exists(tag) }

    private fun show(style: AppStyle = AppStyle.SEAM) {
        container.settings.setStyle(style)
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container, shared = shared) } } }
    }

    @Test
    fun antippenFragtErstUndLangesDrueckenOeffnetDasMenue() {
        store.saveContact(Contact("bob"))
        store.saveMessage(message("1", "https://bank.de@müller.example/a", MessageState.RECEIVED))
        show()
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        // Die Sprechblase fasst ihre Teile zusammen. Vorlesen soll den Link trotzdem öffnen können.
        fun link() = compose.onNodeWithTag("links", useUnmergedTree = true)
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("links", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val spoken = compose.onNodeWithText("https://bank.de@müller.example/a").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Link öffnen: https://bank.de@müller.example/a"), spoken.map { it.label })
        // In die erste Zeile. Bricht der Link um, ist die Mitte schon die zweite, und die kann zu kurz sein.
        link().performTouchInput { click(androidx.compose.ui.geometry.Offset(width / 4f, 8.dp.toPx())) }
        waitFor("linkHost")
        compose.onNodeWithTag("linkHost").assertTextEquals("Die Seite gehört zu: xn--mller-kva.example")
        compose.onNodeWithTag("linkUrl").assertTextEquals("https://xn--mller-kva.example/a")
        compose.onNodeWithText("Abbrechen").performClick()
        compose.waitUntil(WAIT) { !exists("linkHost") }
        link().performTouchInput { longClick() }
        compose.await("Antworten")
    }

    @Test
    fun geteilterTextLandetHinterDemEntwurfUndWirdNichtGesendet() {
        for (name in listOf("bob", "carl", "dora")) store.saveContact(Contact(name, hidden = name == "carl", blocked = name == "dora"))
        store.saveGroup(Group("g1", "Stammtisch", listOf("anna", "bob"), "bob", 1, status = GroupStatus.ACTIVE))
        store.saveGroup(Group("g2", "Geheimbund", listOf("anna", "bob"), "bob", 1, status = GroupStatus.ACTIVE, hidden = true))
        store.saveMessage(message("1", "Moin", MessageState.RECEIVED))
        show()
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        waitFor("message")
        compose.onNodeWithTag("message").performTextInput("Guck mal")
        compose.runOnIdle { shared.value = "https://a.de/video" }
        waitFor("shareTo/bob")
        assertTrue(!exists("shareTo/carl") && !exists("shareTo/dora"))
        compose.onNodeWithTag("area/true").performClick()
        waitFor("shareTo/#g1")
        assertTrue(!exists("shareTo/#g2"))
        compose.onNodeWithTag("area/false").performClick()
        waitFor("shareTo/bob")
        compose.onNodeWithTag("shareTo/bob").performClick()
        compose.await("Guck mal\nhttps://a.de/video")
        assertEquals(1, store.messages("bob").size)
        assertNull(shared.value)
    }

    @Test
    fun zurueckVerwirftDenText() {
        store.saveContact(Contact("bob"))
        show(AppStyle.AURORA)
        waitFor("home")
        compose.runOnIdle { shared.value = "Hallo" }
        waitFor("share")
        compose.back()
        waitFor("home")
        assertNull(shared.value)
    }

    @Test
    fun nurTextWirdAngenommen() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        fun offers(type: String) = context.packageManager.queryIntentActivities(Intent(Intent.ACTION_SEND).setType(type).setPackage(context.packageName), 0).size
        assertEquals(1, offers("text/plain"))
        assertEquals(0, offers("image/jpeg"))
        fun send(text: CharSequence?) = sharedText(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, text))
        assertEquals("https://a.de", send(SpannedString(" https://a.de ")))
        assertNull(send("  "))
        assertNull(send(null))
        assertNull(sharedText(Intent(Intent.ACTION_VIEW).putExtra(Intent.EXTRA_TEXT, "x")))
    }

    /** Compose stürzt mit einer Bedienungshilfe ab 32 eigenen Aktionen ab. */
    @Test
    fun vieleLinksBringenNichtsZumAbsturz() {
        store.saveContact(Contact("bob"))
        store.saveMessage(message("1", (1..40).joinToString(" ") { "https://a$it.de" }, MessageState.RECEIVED))
        show()
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        compose.waitUntil(WAIT) { compose.onAllNodesWithTag("links", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val actions = compose.onNodeWithTag("links", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertTrue(actions.size in 1..31, "${actions.size}")
    }

    @Test
    fun werWoandersHingehtVerwirftDenText() {
        store.saveContact(Contact("bob"))
        store.saveMessage(message("1", "Moin", MessageState.RECEIVED))
        container.settings.setStyle(AppStyle.SEAM)
        val openChat = mutableStateOf<String?>(null)
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container, openChat = openChat, shared = shared) } } }
        compose.await("bob")
        compose.runOnIdle { shared.value = "Hallo" }
        waitFor("share")
        compose.runOnIdle { openChat.value = "bob" }
        waitFor("message")
        compose.waitUntil(WAIT) { shared.value == null }
        // Derselbe Text noch einmal muss wieder zur Auswahl führen.
        compose.runOnIdle { shared.value = "Hallo" }
        waitFor("share")
    }

    /** Wie bei der App-Sperre: Die Oberfläche verschwindet und kommt mit gemerktem Zustand wieder. */
    @Test
    fun mitteilungNachDemEntsperrenGehtVorDerAuswahl() {
        store.saveContact(Contact("bob"))
        store.saveMessage(message("1", "Moin", MessageState.RECEIVED))
        container.settings.setStyle(AppStyle.SEAM)
        val openChat = mutableStateOf<String?>(null)
        val open = mutableStateOf(true)
        screen.show {
            val states = rememberSaveableStateHolder()
            KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) {
                if (open.value) states.SaveableStateProvider("app") { KumpelfunkRoot(container, openChat = openChat, shared = shared) }
            } }
        }
        compose.await("bob")
        compose.runOnIdle { shared.value = "Hallo" }
        waitFor("share")
        compose.runOnIdle { open.value = false }
        compose.settle()
        compose.runOnIdle { openChat.value = "bob"; open.value = true }
        waitFor("message")
        compose.settle()
        assertEquals(null, shared.value)
        assertTrue(compose.onAllNodesWithTag("share").fetchSemanticsNodes().isEmpty())
    }
}

package de.kumpelfunk.app.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.kumpelfunk.core.content.MomentAction
import de.kumpelfunk.core.content.MomentKind
import de.kumpelfunk.core.moments.MomentState
import de.kumpelfunk.core.moments.Moments
import de.kumpelfunk.core.moments.StoredMoment
import java.io.ByteArrayOutputStream
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.unit.Density
import de.kumpelfunk.app.R
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.app.data.ChatBackground
import de.kumpelfunk.app.data.Wallpaper
import de.kumpelfunk.app.data.Wallpapers
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test

/** Startseite, Leiste und Kontaktseite der leuchtenden Stile. */
@OptIn(ExperimentalTestApi::class)
class GlowScreensTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(testContext())
    private val screen = TestScreen(compose)
    private val container = testContainer(FakeServerApi())
    private val store = container.store
    private val styles = listOf(AppStyle.AURORA, AppStyle.NEON)

    @After
    fun closeScreen() = screen.close()

    private fun exists(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(tag: String) = compose.waitUntil(WAIT) { exists(tag) }
    private fun gone(tag: String) = compose.waitUntil(WAIT) { !exists(tag) }
    private fun tap(tag: String) { waitFor(tag); compose.onNodeWithTag(tag).performClick() }

    private fun person(name: String, text: String = "Moin von $name", hidden: Boolean = false, blocked: Boolean = false) {
        store.saveContact(Contact(name, hidden = hidden, blocked = blocked))
        store.saveMessage(StoredMessage("m-$name", name, false, Content.Text(text), MessageState.RECEIVED, System.currentTimeMillis(), true))
    }

    private fun show(style: AppStyle = AppStyle.AURORA, fontScale: Float = 1f) {
        container.settings.setStyle(style)
        screen.show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } }
            }
        }
    }

    @Test
    fun tippenAufDieBahnOeffnetDenChatUndZurueckFuehrtZuStart() {
        person("bob")
        show()
        tap("orbit/bob")
        waitFor("messages")
        compose.back()
        waitFor("orbit/bob")
        tap("tab/contacts")
        gone("home")
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        waitFor("messages")
        compose.back()
        compose.waitUntil(WAIT) { !exists("messages") && exists("tab/contacts") && !exists("home") }
        // Hauptseiten haben keinen Knopf dafür, nur die Geste.
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitFor("home")
    }

    @Test
    fun verstecktesUndBlockierteFehlenAuchWennEsGeradeErstPassiert() {
        for (name in listOf("anna", "bob", "carl")) person(name)
        show()
        for (name in listOf("anna", "bob", "carl")) waitFor("orbit/$name")
        for (name in listOf("bob", "carl")) moment(name)
        compose.waitUntil(WAIT) { compose.onAllNodesWithContentDescription("bob", substring = true).fetchSemanticsNodes().size >= 2 }
        compose.await("3")
        store.saveContact(store.contact("bob")!!.copy(hidden = true))
        gone("orbit/bob")
        store.saveContact(store.contact("carl")!!.copy(blocked = true))
        gone("orbit/carl")
        assertTrue(exists("orbit/anna"))
        for (name in listOf("bob", "carl")) assertEquals(0, compose.onAllNodesWithText(name, substring = true).fetchSemanticsNodes().size, name)
        compose.await("1")
        compose.await("Gerade keine")
    }

    /** Antippen lässt sich die Karte erst, wenn die Momente gelesen sind. */
    private fun openMoments() {
        compose.waitUntil(WAIT) { compose.onAllNodes(hasTestTag("freshMoments") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        tap("freshMoments")
        waitFor("moment")
    }

    private fun moment(owner: String) {
        val now = System.currentTimeMillis()
        val jpeg = ByteArrayOutputStream().also { Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        store.saveMoment(StoredMoment(
            owner, "m-$owner", Content.Moment("m-$owner", MomentAction.SHARE, MomentKind.PHOTO, "c".repeat(43), ByteArray(32), ByteArray(32), jpeg.size, 40, 60, 0, jpeg, ""),
            now, now + Moments.LIFETIME, false, MomentState.RECEIVED,
        ))
    }

    /** Kurz die App verlassen: Der offene Moment und die Rollstelle bleiben. */
    @Test
    fun offenerMomentBleibtNachDemVerlassenOffen() {
        person("bob")
        moment("bob")
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        fun move(state: Lifecycle.State) = compose.runOnUiThread { owner.registry.currentState = state }
        move(Lifecycle.State.RESUMED)
        container.settings.setStyle(AppStyle.AURORA)
        screen.show { CompositionLocalProvider(LocalLifecycleOwner provides owner) { KumpelfunkTheme(container.settings) { KumpelfunkRoot(container) } } }
        openMoments()
        move(Lifecycle.State.CREATED)
        gone("home")
        move(Lifecycle.State.RESUMED)
        waitFor("home")
        waitFor("moment")
    }

    /** Wer zwischendurch über eine Benachrichtigung in einen Chat ging, will danach nicht wieder im alten Moment landen. */
    @Test
    fun benachrichtigungBeendetDasAnsehen() {
        person("bob")
        moment("bob")
        val openChat = mutableStateOf<String?>(null)
        container.settings.setStyle(AppStyle.AURORA)
        screen.show { KumpelfunkTheme(container.settings) { KumpelfunkRoot(container, openChat = openChat) } }
        openMoments()
        compose.runOnIdle { openChat.value = "bob" }
        waitFor("messages")
        compose.back()
        waitFor("home")
        compose.settle()
        assertTrue(!exists("moment"))
    }

    /** Dasselbe in der Chatliste, die in den alten Stilen die Startseite ist. */
    @Test
    fun benachrichtigungBeendetDasAnsehenAuchInDerChatliste() {
        person("bob")
        moment("bob")
        val openChat = mutableStateOf<String?>(null)
        container.settings.setStyle(AppStyle.SEAM)
        screen.show { KumpelfunkTheme(container.settings) { KumpelfunkRoot(container, openChat = openChat) } }
        tap("moments/bob")
        waitFor("moment")
        compose.runOnIdle { openChat.value = "bob" }
        waitFor("messages")
        compose.back()
        gone("messages")
        compose.settle()
        assertTrue(!exists("moment"))
    }

    @Test
    fun gruppeNenntKeinVerstecktesMitglied() {
        person("anna")
        person("carl", hidden = true)
        val group = Group("g1", "Runde", listOf("ich", "anna", "carl"), "anna", 1, status = GroupStatus.ACTIVE)
        store.saveGroup(group)
        store.saveMessage(StoredMessage("g", group.chat, false, Content.Text("geheimer Satz"), MessageState.RECEIVED, System.currentTimeMillis() + 1000, false, sender = "carl"))
        show()
        compose.await("Neue Nachricht")
        for (text in listOf("geheimer", "carl")) assertEquals(0, compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size, text)
    }

    @Test
    fun startbildAuchWennAlleVerstecktSind() {
        person("carl", hidden = true)
        show()
        compose.await("Hol deinen ersten Kumpel dazu")
        assertTrue(!exists("orbit"))
    }

    @Test
    fun startSchliesstDenVerstecktenBereich() {
        store.saveHiddenCode("apfel77")
        person("anna")
        person("carl", hidden = true)
        show()
        tap("tab/chats")
        compose.await("anna")
        compose.onNodeWithContentDescription("Suchen").performClick()
        waitFor("search")
        compose.onNodeWithTag("search").performTextInput("apfel77")
        compose.await("carl")
        compose.onNodeWithText("carl").performClick()
        waitFor("messages")
        // Die gemerkte Hauptseite ist Chats. Zurück geht es über die versteckten dorthin, von dort zu Start.
        compose.back()
        compose.await("Versteckte Chats")
        assertTrue(container.door.open.value)
        compose.back()
        compose.await("anna")
        compose.waitUntil(WAIT) { !container.door.open.value }
        container.door.open()
        tap("tab/start")
        waitFor("home")
        compose.waitUntil(WAIT) { !container.door.open.value }
    }

    @Test
    fun stilwechselAufDerStartseiteLaesstNichtsLeer() {
        person("bob")
        show()
        waitFor("home")
        container.settings.setStyle(AppStyle.SEAM)
        waitFor("chatList")
        container.settings.setStyle(AppStyle.NEON)
        tap("tab/start")
        waitFor("home")
    }

    @Test
    fun appHintergrundRuhtUndKommtZurueck() {
        person("bob")
        container.wallpapers.set(Wallpapers.APP, Wallpaper(ChatBackground.FOREST))
        for (style in styles) {
            container.settings.setStyle(style)
            if (style == styles.first()) show(style)
            waitFor("glow")
            assertTrue(!exists("backdrop"))
        }
        container.settings.setStyle(AppStyle.TIDY)
        waitFor("backdrop")
        gone("glow")
    }

    @Test
    fun grosseSchriftSchneidetNichtsAb() {
        val long = "Maximiliane-Friederike von und zu Hintertupfingen"
        store.saveContact(Contact("bob", nickname = long.take(40)))
        person("🐟")
        show(AppStyle.NEON, fontScale = 2f)
        waitFor("home")
        compose.scrollTo(compose.onNodeWithText("Neue Momente")).assertIsDisplayed()
        compose.scrollTo(compose.onNodeWithTag("orbit"))
        compose.scrollTo(compose.onNodeWithText("Letzte Chats")).assertIsDisplayed()
    }

    @Test
    fun kontaktseiteZaehltUndBehaeltAlleEinstellungen() {
        person("bob")
        store.saveMessage(StoredMessage("b2", "bob", true, Content.Text("Hallo"), MessageState.SENT, System.currentTimeMillis(), true))
        show(AppStyle.NEON)
        tap("orbit/bob")
        waitFor("messages")
        compose.onNodeWithText("bob").performClick()
        waitFor("stats")
        compose.scrollTo(compose.onNodeWithText("Ihr zwei")).assertIsDisplayed()
        // Einmal im Kreis, einmal am Balken. Bis gezählt ist, stehen dort Striche.
        compose.waitUntil(WAIT) { compose.count("2") == 2 }
        compose.waitUntil(WAIT) { exists("muteMoments") }
        waitFor("days")
        for (text in listOf(
            R.string.nickname, R.string.contact_verify, R.string.timer_title, R.string.chat_background, R.string.block, R.string.report, R.string.delete_chat,
        ).map(compose.activity::getString)) compose.scrollTo(compose.onNodeWithText(text)).assertIsDisplayed()
        waitFor("muteMoments")
    }
}

package de.kumpelfunk.app.ui

import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.platform.LocalConfiguration
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import de.kumpelfunk.app.data.AppStyle
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.Poll
import de.kumpelfunk.core.content.Vote
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test

/** Umfragen anlegen, abstimmen und beenden. */
@OptIn(ExperimentalTestApi::class)
class PollScreensTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(testContext())
    private val screen = TestScreen(compose)
    private val container = testContainer(FakeServerApi().also { api -> listOf("bob", "carl", "fremd").forEach { api.addUser(it) } })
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
    private fun press(tag: String) { waitFor(tag); compose.waitUntil(WAIT) { runCatching { compose.onNodeWithTag(tag).press() }.isSuccess } }

    private fun people(vararg names: String) = names.forEach { store.saveContact(Contact(it)) }
    private fun group(vararg members: String) =
        Group("g1", "Stammtisch", listOf("anna", *members), members.first(), 1, status = GroupStatus.ACTIVE).also { store.saveGroup(it) }.chat
    private fun poll(chat: String, sender: String? = null, own: Boolean = false, many: Boolean = false, closed: Boolean = false) = store.saveMessage(StoredMessage(
        "m", chat, own, Content.Text("ALTER-TEXT", poll = Poll("Was grillen wir?", listOf("Bratwurst", "Steak", "Gemüse"), many, closed)),
        if (own) MessageState.SENT else MessageState.RECEIVED, now, own, sender = sender,
    ))
    private fun vote(chat: String, from: String, vararg choices: Int) =
        store.saveMessage(StoredMessage("v$from", chat, false, Content.Reaction("m", null, vote = Vote(choices.toList())), MessageState.RECEIVED, now, true, sender = from))
    private fun mine(chat: String) = store.reactions(chat).lastOrNull { it.outgoing }?.let { (it.content as Content.Reaction).vote?.choices }
    private fun none(text: String) = assertEquals(0, compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size, text)

    private fun open(name: String, style: AppStyle = AppStyle.SEAM, fontScale: Float = 1f) {
        container.settings.setStyle(style)
        screen.show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } }
            }
        }
        compose.await(name)
        compose.onNodeWithText(name).performClick()
        waitFor("messages")
    }
    private fun newPoll() {
        compose.onNodeWithContentDescription("Foto, Video und mehr senden").performClick()
        compose.await("Umfrage")
        compose.onNodeWithText("Umfrage").performClick()
        waitFor("newPollPage")
    }

    @Test
    fun sendenErstMitFrageUndZweiAntworten() {
        people("bob")
        open("bob")
        newPoll()
        val send = compose.onNodeWithTag("pollSend")
        send.assertIsNotEnabled()
        compose.onNodeWithTag("pollQuestion").performTextInput("Was grillen wir?")
        compose.onNodeWithTag("pollOption/0").performTextInput("Bratwurst")
        send.assertIsNotEnabled()
        compose.onNodeWithTag("pollOption/1").performTextInput("bratwurst")
        send.assertIsNotEnabled()
        compose.await("Zwei Antworten sind gleich.")
        compose.onNodeWithTag("pollOption/1").performTextReplacement("Steak")
        // Das nächste leere Feld ist schon da und zählt nicht mit.
        waitFor("pollOption/2")
        send.assertIsEnabled()
        press("pollMany")
        press("pollSend")
        gone("newPollPage")
        val text = store.messages("bob").single().content as Content.Text
        assertEquals(Poll("Was grillen wir?", listOf("Bratwurst", "Steak"), many = true), text.poll)
        assertEquals("Umfrage: Was grillen wir? • Bratwurst • Steak. Abstimmen geht ab Version 1.22.", text.text)
        compose.await("Mehrere Antworten möglich")
        none("Abstimmen geht ab")
    }

    @Test
    fun hoechstensZehnAntworten() {
        people("bob")
        open("bob")
        newPoll()
        for (i in 0 until 10) {
            waitFor("pollOption/$i")
            compose.scrollTo(compose.onNodeWithTag("pollOption/$i")).performTextInput("Antwort $i")
        }
        compose.settle()
        assertFalse(exists("pollOption/10"))
    }

    @Test
    fun fremdeInDerGruppeStehenVorDemSendenDa() {
        people("bob")
        store.saveContact(Contact("carl", hidden = true))
        group("bob", "carl", "fremd")
        open("Stammtisch")
        newPoll()
        // Ein versteckter Kontakt zählt wie ein Fremder.
        compose.await("Auch 2 Leute, die nicht deine Kontakte sind, sehen das.")
        compose.await("In der Gruppe sieht jeder, wer wie gestimmt hat.")
    }

    @Test
    fun abstimmenWechselnZuruecknehmen() {
        people("bob", "carl")
        val chat = group("bob", "carl")
        poll(chat, sender = "bob")
        vote(chat, "carl", 1)
        open("Stammtisch")
        compose.await("Einer hat abgestimmt")
        press("vote/m/0")
        compose.waitUntil(WAIT) { mine(chat) == listOf(0) }
        compose.await("2 haben abgestimmt")
        compose.onNodeWithTag("vote/m/0").assertIsSelected()
        press("vote/m/1")
        compose.waitUntil(WAIT) { mine(chat) == listOf(1) }
        press("pollWho/m")
        waitFor("pollVoters")
        assertTrue(compose.texts().any { "carl" in it && "Du" in it }, "${compose.texts()}")
        compose.onNodeWithText("OK").performClick()
        press("vote/m/1")
        compose.await("Einer hat abgestimmt")
        none("ALTER-TEXT")
        assertFalse(exists("pollEnd/m"), "beenden darf nur, wer fragt")
    }

    /** TalkBack liest die Gesichter vor. Der eigene Name wäre dort nur verwirrend. */
    @Test
    fun vorgelesenHeisstManSelbstDu() {
        people("bob", "carl")
        val chat = group("bob", "carl")
        poll(chat, sender = "bob")
        vote(chat, "carl", 0)
        open("Stammtisch")
        fun read(index: Int) = compose.onNodeWithTag("vote/m/$index").fetchSemanticsNode().config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
        waitFor("vote/m/0")
        compose.waitUntil(WAIT) { read(0) == listOf("carl") }
        press("vote/m/0")
        compose.waitUntil(WAIT) { read(0) == listOf("carl, Du") }
        assertEquals(emptyList(), read(1))
        assertEquals(0, compose.onAllNodesWithContentDescription("anna", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun mehrereAntworten() {
        people("bob")
        poll("bob", many = true)
        open("bob")
        press("vote/m/0")
        compose.waitUntil(WAIT) { mine("bob") == listOf(0) }
        press("vote/m/2")
        compose.waitUntil(WAIT) { mine("bob") == listOf(0, 2) }
        compose.await("Einer hat abgestimmt")
    }

    @Test
    fun werFragtKannBeenden() {
        people("bob")
        poll("bob", own = true)
        open("bob")
        press("vote/m/0")
        press("pollEnd/m")
        press("confirm")
        compose.await("Beendet")
        gone("pollEnd/m")
        assertTrue((store.messages("bob").single().content as Content.Text).poll!!.closed)
        compose.waitUntil(WAIT) { SemanticsProperties.Disabled in compose.onNodeWithTag("vote/m/1").fetchSemanticsNode().config }
    }

    /** Was ältere Versionen lesen, steht hier nirgends. */
    @Test
    fun listeSucheUndZitatZeigenDieFrage() {
        people("bob", "carl")
        poll("bob")
        store.saveMessage(message("z", "Moin", MessageState.RECEIVED, chat = "carl", time = now - 5))
        container.settings.setStyle(AppStyle.SEAM)
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } } }
        compose.await("Umfrage: Was grillen wir?")
        none("ALTER-TEXT")
        compose.onNodeWithContentDescription("Suchen").performClick()
        waitFor("search")
        compose.onNodeWithTag("search").performTextInput("steak")
        compose.await("Umfrage: Was grillen wir?")
        compose.onNodeWithTag("search").performTextReplacement("ALTER")
        compose.await("Nichts gefunden")
        store.saveMessage(StoredMessage("q", "bob", true, Content.Text("Ich komme", replyTo = "m"), MessageState.SENT, now + 1, true))
        compose.onNodeWithTag("search").performTextReplacement("bob")
        compose.await("Ich komme".let { "Du: $it" })
        compose.onNodeWithText("Du: Ich komme").performClick()
        compose.await("Umfrage: Was grillen wir?")
        none("ALTER-TEXT")
    }

    @Test
    fun jederStilUndDoppelteSchrift() {
        people("bob", "carl")
        val chat = group("bob", "carl")
        poll(chat, sender = "bob")
        vote(chat, "carl", 1)
        open("Stammtisch", fontScale = 2f)
        for (style in AppStyle.entries) {
            container.settings.setStyle(style)
            for (tag in listOf("vote/m/0", "vote/m/2", "pollWho/m")) {
                waitFor(tag)
                compose.scrollTo(compose.onNodeWithTag(tag))
            }
        }
        newPoll()
        compose.scrollTo(compose.onNodeWithTag("pollMany"))
        compose.onNodeWithTag("pollSend").assertOnScreen()
        compose.back()
        waitFor("messages")
    }

    @Test
    fun angefangeneUmfrageBleibtNichtLiegen() {
        people("bob")
        open("bob")
        newPoll()
        compose.onNodeWithTag("pollQuestion").performTextInput("Geheim")
        compose.back()
        waitFor("messages")
        newPoll()
        compose.settle()
        none("Geheim")
    }

    /** Sonst gäbe man beim Löschen oder Antworten aus Versehen eine Stimme ab. */
    @Test
    fun langesDrueckenOeffnetDasMenueUndStimmtNichtAb() {
        people("bob")
        poll("bob")
        open("bob")
        waitFor("vote/m/0")
        compose.onNodeWithTag("vote/m/0").performTouchInput { longClick() }
        compose.await("Antworten")
        compose.settle()
        assertEquals(null, mine("bob"))
    }

    /** Die Frage ist so lang wie erlaubt und die Schrift doppelt so groß. */
    @Test
    fun werWieLaesstSichImmerSchliessen() {
        people("bob")
        store.saveMessage(StoredMessage(
            "m", "bob", false, Content.Text("x", poll = Poll("Wollen wir grillen ".repeat(7).take(119) + "?", List(10) { "Antwort $it" })), MessageState.RECEIVED, now, true,
        ))
        vote("bob", "bob", 9)
        open("bob", fontScale = 2f)
        waitFor("pollWho/m")
        compose.scrollTo(compose.onNodeWithTag("pollWho/m")).performClick()
        waitFor("pollVoters")
        compose.onNodeWithText("OK").assertOnScreen()
        assertTrue(compose.onNodeWithTag("pollVoters").fetchSemanticsNode().boundsInRoot.height > 150, "für die Namen bleibt kein Platz")
    }

    /** Quer nimmt die Tastatur fast alles weg. Dann muss der Knopf mitrollen. */
    @Test
    fun querRolltDerKnopfMit() {
        people("bob")
        container.settings.setStyle(AppStyle.SEAM)
        screen.show {
            val flat = Configuration(LocalConfiguration.current).apply { screenHeightDp = 360 }
            CompositionLocalProvider(LocalConfiguration provides flat) {
                KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { NewPollScreen(container, "bob", {}, {}) } }
            }
        }
        waitFor("pollSend")
        compose.onNode(hasTestTag("pollSend") and hasAnyAncestor(hasScrollAction())).assertExists()
    }
}

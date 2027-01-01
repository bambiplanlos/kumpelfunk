package de.kumpelfunk.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
import de.kumpelfunk.core.content.Answer
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.Meeting
import de.kumpelfunk.core.content.MeetingSign
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test

/** Kalender, Karte im Chat, Glocke und Interessen. */
@OptIn(ExperimentalTestApi::class)
class MeetingScreensTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(testContext())
    private val screen = TestScreen(compose)
    private val api = FakeServerApi()
    private val container = testContainer(api)
    private val store = container.store
    private val day = 86_400_000L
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
    private fun tap(tag: String) { waitFor(tag); compose.onNodeWithTag(tag).performClick() }
    /** Manche Knöpfe sind gesperrt, bis gelesen ist, was sie brauchen. */
    private fun press(tag: String) { waitFor(tag); compose.waitUntil(WAIT) { runCatching { compose.onNodeWithTag(tag).press() }.isSuccess } }
    private fun none(text: String) = assertEquals(0, compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size, text)

    private fun people(vararg names: String) = names.forEach {
        // Sonst gilt nach einem Augenblick alles als nicht zugestellt.
        api.addUser(it)
        store.saveContact(Contact(it))
    }
    private fun group(vararg members: String) =
        Group("g1", "Stammtisch", listOf("anna", *members), members.first(), 1, status = GroupStatus.ACTIVE).also { store.saveGroup(it) }.chat

    private fun meeting(chat: String, id: String, title: String, sender: String? = null, own: Boolean = false, at: Long = now + 2 * day, place: String = "") =
        store.saveMessage(StoredMessage(
            id, chat, own, Content.Text("Treffen: $title", meeting = Meeting(title, at, place, MeetingSign.GRILL)), if (own) MessageState.SENT else MessageState.RECEIVED,
            now, own, sender = sender,
        ))

    private fun answers(chat: String, id: String) =
        store.reactions(chat).filter { it.outgoing }.mapNotNull { row -> (row.content as? Content.Reaction)?.takeIf { it.target == id }?.answer?.going }

    private fun show(style: AppStyle = AppStyle.AURORA, fontScale: Float = 1f) {
        container.settings.setStyle(style)
        screen.show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } }
            }
        }
    }

    @Test
    fun anlegenKarteImChatUndKalender() {
        people("bob")
        show()
        tap("tab/calendar")
        tap("newMeeting")
        waitFor("what")
        compose.onNodeWithTag("what").performTextInput("Kinoabend")
        press("sign/CINEMA")
        press("with/bob")
        press("propose")
        waitFor("month")
        compose.await("mit bob")
        val sent = (store.messages("bob").single().content as Content.Text).meeting!!
        assertEquals("Kinoabend" to MeetingSign.CINEMA, sent.title to sent.sign)
        assertTrue(sent.at > now)
        compose.scrollTo(compose.onNodeWithTag("plan/${store.messages("bob").single().id}")).performClick()
        compose.await("Von dir vorgeschlagen")
    }

    @Test
    fun zusagenImChatUndZuruecknehmen() {
        people("bob")
        meeting("bob", "m", "Grillen", place = "See")
        show(AppStyle.SEAM)
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        press("answer/m/true")
        compose.waitUntil(WAIT) { answers("bob", "m") == listOf(true) }
        compose.await("✓ Dabei")
        press("answer/m/true")
        compose.await("Dabei")
        compose.waitUntil(WAIT) { answers("bob", "m").isEmpty() }
        press("place")
        compose.await("Der Anbieter der Karten-App erfährt dann diesen Ort: See")
    }

    @Test
    fun eigenesTreffenAendernUndAbsagen() {
        people("bob")
        meeting("bob", "m", "Grillen", own = true)
        show()
        tap("tab/chats")
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        press("change/m")
        waitFor("what")
        compose.waitUntil(WAIT) { compose.onAllNodesWithText("Grillen").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("what").performTextReplacement("Pizza")
        press("propose")
        waitFor("messages")
        compose.await("Pizza")
        press("cancel/m")
        press("confirm")
        compose.await("Abgesagt")
        gone("change/m")
        assertTrue((store.messages("bob").single().content as Content.Text).meeting!!.cancelled)
    }

    @Test
    fun gruppenUndKumpelsStehenGetrennt() {
        people("bob", "carl")
        val chat = group("bob", "fremd")
        meeting("bob", "m1", "Kino")
        meeting(chat, "m2", "Grillabend", sender = "bob")
        show(AppStyle.SEAM)
        tap("openCalendar")
        for (style in AppStyle.entries) {
            container.settings.setStyle(style)
            press("area/false")
            waitFor("plan/m1")
            assertTrue(!exists("plan/m2"), "$style")
            press("area/true")
            waitFor("plan/m2")
            assertTrue(!exists("plan/m1"), "$style")
            compose.await("Gruppe: Stammtisch")
        }
    }

    @Test
    fun verstecktesUndBlockierteVerschwindenSofort() {
        people("bob", "carl")
        meeting("bob", "m1", "Kino")
        meeting("carl", "m2", "Pizza")
        show()
        waitFor("plan/m1")
        waitFor("bellDot")
        tap("tab/calendar")
        waitFor("plan/m2")
        store.saveContact(store.contact("bob")!!.copy(hidden = true))
        gone("plan/m1")
        store.saveContact(store.contact("carl")!!.copy(blocked = true))
        gone("plan/m2")
        gone("bellDot")
        for (text in listOf("bob", "carl", "Kino", "Pizza")) none(text)
        tap("bell")
        compose.await("Gerade nichts Neues")
    }

    @Test
    fun antwortImKalenderLeertDenHinweis() {
        people("bob")
        meeting("bob", "m", "Kino")
        show()
        tap("tab/calendar")
        press("answer/m/false")
        compose.await("Du kannst nicht")
        gone("answer/m/false")
        assertEquals(listOf(false), answers("bob", "m"))
    }

    @Test
    fun glockeZeigtNeuesUndMerktSichDasAnsehen() {
        people("bob")
        val chat = group("bob")
        meeting(chat, "m", "Grillabend", own = true)
        store.saveMessage(StoredMessage("a", chat, false, Content.Reaction("m", null, answer = Answer(true)), MessageState.RECEIVED, now, true, sender = "bob"))
        show()
        waitFor("bellDot")
        tap("bell")
        compose.await("bob ist dabei")
        compose.await("Neu")
        compose.settle()
        val looked = container.settings.newsLooked.value
        compose.settle()
        assertEquals(looked, container.settings.newsLooked.value, "merkt es sich nur einmal")
        assertTrue(compose.texts().any { "Gruppe: Stammtisch" in it })
        compose.back()
        waitFor("home")
        gone("bellDot")
        tap("bell")
        compose.await("Früher")
        tap("news/GOING/a")
        waitFor("messages")
    }

    @Test
    fun absageImOffenenChatBleibtNichtUnbemerkt() {
        people("bob")
        meeting("bob", "m", "Kino")
        for (i in 1..40) store.saveMessage(message("t$i", "Text $i", MessageState.RECEIVED, time = now + i))
        show(AppStyle.SEAM)
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        compose.await("Text 40")
        assertTrue(!exists("meetingHint"))
        val old = store.messages("bob").first { it.id == "m" }
        val text = old.content as Content.Text
        store.saveMessage(old.copy(read = false, content = text.copy(meeting = text.meeting!!.copy(revision = 2, cancelled = true, changedAt = now))))
        tap("meetingHint")
        compose.await("Abgesagt")
        gone("meetingHint")
    }

    @Test
    fun beimAnlegenStehtWerEsNochSieht() {
        people("bob")
        store.saveContact(Contact("carl", timer = 60))
        // Ein versteckter Kontakt zählt wie ein Fremder.
        store.saveContact(Contact("fremd2", hidden = true))
        group("bob", "fremd1", "fremd2")
        show()
        tap("tab/calendar")
        tap("newMeeting")
        press("area/true")
        press("with/#g1")
        compose.await("Auch 2 Leute, die nicht deine Kontakte sind, sehen das.")
        press("area/false")
        press("with/bob")
        compose.settle()
        assertTrue(!exists("warning"))
        press("with/carl")
        waitFor("warning")
    }

    @Test
    fun ausVerstecktemChatSchliesstSichDieSeiteMit() {
        store.saveHiddenCode("apfel77")
        people("anna2")
        store.saveContact(Contact("carl", hidden = true))
        store.saveMessage(message("1", "Moin", MessageState.RECEIVED, chat = "carl"))
        meeting("anna2", "x", "Kino")
        show(AppStyle.SEAM)
        compose.await("anna2")
        compose.onNodeWithContentDescription("Suchen").performClick()
        waitFor("search")
        compose.onNodeWithTag("search").performTextInput("apfel77")
        compose.await("carl")
        compose.onNodeWithText("carl").performClick()
        waitFor("messages")
        compose.onNodeWithContentDescription("Foto, Video und mehr senden").performClick()
        compose.await("Treffen vorschlagen")
        compose.onNodeWithText("Treffen vorschlagen").performClick()
        waitFor("newMeetingPage")
        compose.runOnUiThread { container.door.close() }
        waitFor("chatList")
        none("carl")
    }

    @Test
    fun interessenEintragen() {
        people("bob")
        show()
        compose.openSettings(SettingsPage.ACCOUNT)
        press("ownInterests")
        waitFor("interestsField")
        compose.onNodeWithTag("interestsField").performTextInput("Fußball, Musik")
        press("interestsSave")
        compose.await("Fußball, Musik")
        assertEquals(listOf("Fußball", "Musik"), store.interests())
    }

    @Test
    fun interessenAufDerKontaktseite() {
        store.saveContact(Contact("bob", interests = listOf("Angeln", "Kino"), knowsInterests = true))
        screen.show { KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { ContactScreen(container, "bob", {}, {}, {}) } } }
        for (style in listOf(AppStyle.NEON, AppStyle.SEAM)) {
            container.settings.setStyle(style)
            waitFor("interests")
            compose.await("Angeln")
        }
        store.saveContact(store.contact("bob")!!.copy(interests = emptyList()))
        gone("interests")
    }

    /** Bei doppelter Schrift muss alles erreichbar bleiben. */
    @Test
    fun doppelteSchrift() {
        people("bob")
        meeting("bob", "m", "Grillabend mit allen", place = "Grillplatz am See")
        show(fontScale = 2f)
        for (style in listOf(AppStyle.AURORA, AppStyle.NEON)) {
            container.settings.setStyle(style)
            tap("tab/calendar")
            waitFor("answer/m/true")
            compose.scrollTo(compose.onNodeWithTag("answer/m/false"))
            compose.scrollTo(compose.onNodeWithTag("month"))
            compose.scrollTo(compose.onNodeWithTag("newMeeting")).performClick()
            waitFor("propose")
            compose.scrollTo(compose.onNodeWithTag("propose"))
            compose.back()
        }
    }

    @Test
    fun tagUndUhrzeitWaehlen() {
        people("bob")
        show()
        tap("tab/calendar")
        tap("newMeeting")
        tap("day")
        compose.await("OK")
        compose.onNodeWithText("OK").performClick()
        tap("time")
        tap("timeOk")
        gone("timeOk")
        compose.await("18 Uhr")
        assertNull(store.messages("bob").firstOrNull())
    }
}

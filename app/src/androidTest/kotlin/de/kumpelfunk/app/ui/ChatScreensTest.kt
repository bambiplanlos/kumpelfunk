package de.kumpelfunk.app.ui

import android.view.KeyEvent
import android.os.SystemClock
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollConfiguration
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.kumpelfunk.app.data.TextSize
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.currentReactions
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.After
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class ChatScreensTest {
    @get:Rule
    val compose = createComposeRule(testContext())
    private val screen = TestScreen(compose)

    @After
    fun closeScreen() = screen.close()

    private val api = FakeServerApi()
    private val container = testContainer(api)

    private fun show() = screen.show { KumpelfunkTheme { KumpelfunkRoot(container) } }
    private fun described(text: String) = compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes().size

    private fun openBob() {
        container.store.saveContact(Contact("bob"))
        show()
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        compose.waitUntil(WAIT) { described("Sprachnachricht aufnehmen") == 1 }
    }

    @Test
    fun chatlisteZeigtVorschauUndUngelesene() {
        container.store.saveContact(Contact("bob", verified = true))
        container.store.saveMessage(message("1", "Moin", MessageState.RECEIVED))
        container.store.saveMessage(message("2", "Bis später!", MessageState.RECEIVED))
        show()
        compose.await("Bis später!")
        compose.onNodeWithText("2", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("geprüft", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("bob").performClick()
        compose.await("Moin")
        compose.waitUntil(WAIT) { container.store.messages("bob").all { it.read } }
    }

    @Test
    fun jederZustandIstErkennbar() {
        val states = listOf(
            MessageState.WAITING, MessageState.SENT, MessageState.DELIVERED, MessageState.NOT_DELIVERED,
            MessageState.BLOCKED_KEY_CHANGE,
        )
        for (state in states) container.store.saveMessage(message(state.name, state.name, state))
        container.store.saveMessage(message("x", null, MessageState.UNDECRYPTABLE))
        openBob()
        compose.await("WAITING")
        for (sign in listOf("wartet", "gesendet", "zugestellt")) assertEquals(1, described(sign), sign)
        compose.onNodeWithText("Nicht zugestellt. Erneut senden").assertIsDisplayed()
        compose.onNodeWithText("Wartet auf deine Bestätigung").assertIsDisplayed()
        compose.onNodeWithText("Diese Nachricht konnte nicht entschlüsselt werden.").assertIsDisplayed()
    }

    @Test
    fun leereUndZuLangeNachrichtenLassenSichNichtSenden() {
        openBob()
        val send = compose.onNodeWithContentDescription("Senden")
        assertEquals(0, described("Senden"))
        compose.onNodeWithTag("message").performTextInput("   ")
        send.assertIsNotEnabled()
        compose.onNodeWithTag("message").performTextReplacement("x".repeat(10_001))
        send.assertIsNotEnabled()
        compose.onNodeWithText("Zu lang: 10.001 von 10.000 Zeichen").assertIsDisplayed()
        compose.onNodeWithTag("message").performTextReplacement("Moin")
        send.assertIsEnabled().performClick()
        compose.waitUntil(WAIT) { container.store.messages("bob").size == 1 }
        compose.await("Moin")
    }

    private fun awaitDisplayed(text: String) = try {
        compose.waitUntil(WAIT) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 && compose.onNodeWithText(text).isDisplayed() }
    } catch (e: ComposeTimeoutException) {
        val visible = (1..43).map { "alt $it" }.filter { compose.count(it) == 1 && compose.onNodeWithText(it).isDisplayed() }
        throw AssertionError("$text fehlt, sichtbar: $visible", e)
    }

    @Test
    fun neueNachrichtenBleibenImVollenChatSichtbar() {
        for (n in 1..40) container.store.saveMessage(message("$n", "alt $n", MessageState.RECEIVED))
        openBob()
        compose.await("alt 40")
        container.store.saveMessage(message("41", "neu empfangen", MessageState.RECEIVED))
        compose.await("neu empfangen")
        compose.onNodeWithText("neu empfangen").assertIsDisplayed()

        compose.onNodeWithTag("messages").performScrollToIndex(35)
        awaitDisplayed("alt 5")
        container.store.saveMessage(message("42", "stört nicht", MessageState.RECEIVED))
        compose.waitUntil(WAIT) { container.store.messages("bob").all { it.read } }
        awaitDisplayed("alt 5")

        compose.onNodeWithTag("message").performTextInput("eigene")
        compose.onNodeWithContentDescription("Senden").performClick()
        compose.waitUntil(WAIT) { container.store.messages("bob").size == 43 }
        compose.waitUntil(WAIT) { compose.count("stört nicht") == 1 }
        awaitDisplayed("eigene")
    }

    /** Oben links, denn in der Mitte kann der Knopf „Erneut senden“ liegen. */
    private fun longPress(text: String) = compose.onNodeWithText(text).performTouchInput { longClick(Offset(20.dp.toPx(), 14.dp.toPx())) }
    private fun reactions() = currentReactions(container.store.reactions("bob"))

    @Test
    fun langesDrueckenReagiertErsetztUndNimmtZurueck() {
        // Ohne Konto gälte die Reaktion als nicht zugestellt und verschwände wieder.
        api.addUser("bob")
        container.store.saveMessage(message("1", "Moin", MessageState.RECEIVED))
        openBob()
        compose.await("Moin")
        for ((emoji, expected) in listOf("👍" to "👍", "❤️" to "❤️", "❤️" to null)) {
            longPress("Moin")
            compose.waitUntil(WAIT) { described("Mit $emoji reagieren") == 1 }
            compose.onNodeWithContentDescription("Mit $emoji reagieren").performClick()
            compose.waitUntil(WAIT) { reactions()["1"]?.own == expected }
            compose.waitUntil(WAIT) { described("Deine Reaktion: $emoji") == if (expected == null) 0 else 1 }
        }
        assertEquals(1, container.store.messages("bob").size)
    }

    @Test
    fun fremdeReaktionErscheintUndGiltAlsGelesen() {
        container.store.saveMessage(message("1", "Moin", MessageState.DELIVERED))
        container.store.saveMessage(message("r", null, MessageState.RECEIVED).copy(content = Content.Reaction("1", "😂")))
        openBob()
        compose.waitUntil(WAIT) { described("bob reagiert mit 😂") == 1 }
        compose.waitUntil(WAIT) { container.store.reactions("bob").all { it.read } }
    }

    @Test
    fun antwortenUeberMenueUndWischen() {
        container.store.saveMessage(message("1", "Kommst du?", MessageState.RECEIVED))
        openBob()
        compose.await("Kommst du?")
        longPress("Kommst du?")
        compose.await("Antworten")
        compose.onNodeWithText("Antworten").performClick()
        compose.waitUntil(WAIT) { described("Antwort abbrechen") == 1 }
        compose.onNodeWithContentDescription("Antwort abbrechen").performClick()
        compose.waitUntil(WAIT) { described("Antwort abbrechen") == 0 }

        compose.onNodeWithText("Kommst du?").performTouchInput { swipeRight(left, left + 120.dp.toPx()) }
        compose.waitUntil(WAIT) { described("Antwort abbrechen") == 1 }
        compose.onNodeWithTag("message").performTextInput("Ja klar")
        compose.onNodeWithContentDescription("Senden").performClick()
        compose.waitUntil(WAIT) { container.store.messages("bob").size == 2 }
        assertEquals("1", container.store.messages("bob").last().content?.replyTo)
        compose.waitUntil(WAIT) { described("Antwort abbrechen") == 0 }
        // Einmal als Nachricht, einmal als Zitat.
        compose.waitUntil(WAIT) { compose.count("Kommst du?") == 2 }
        container.store.deleteMessage(container.store.messages("bob").first())
        compose.await("Nachricht nicht mehr da")
        assertEquals(0, compose.count("Kommst du?"))
    }

    @Test
    fun zitatSpringtZurNachricht() {
        for (n in 1..40) container.store.saveMessage(message("$n", "alt $n", MessageState.RECEIVED))
        container.store.saveMessage(message("41", null, MessageState.RECEIVED).copy(content = Content.Text("dazu", replyTo = "5")))
        openBob()
        compose.await("dazu")
        longPress("alt 5")
        compose.await("Kopieren")
        compose.onNodeWithText("Kopieren").performClick()
        compose.waitUntil(WAIT) { compose.count("Kopieren") == 0 }
        compose.onNodeWithText("alt 5").performClick()
        compose.waitUntil(WAIT) { compose.count("alt 6") == 1 && compose.count("dazu") == 0 }
        awaitDisplayed("alt 5")
    }

    /** Eine Kopie in der Zwischenablage überlebte die Nachricht. */
    @Test
    fun selbstloeschendesLaesstSichNichtKopieren() {
        val vanishing = message("1", null, MessageState.RECEIVED).copy(content = Content.Text("gleich weg", expiresAfter = 3_600))
        container.store.saveMessage(vanishing)
        container.store.saveMessage(vanishing.copy(id = "2", outgoing = true, state = MessageState.SENT, content = Content.Text("auch weg", expiresAfter = 3_600)))
        // Gegenprobe: Sonst fiele nicht auf, wenn der Test „Kopieren“ gar nicht finden könnte.
        container.store.saveMessage(message("3", "bleibt da", MessageState.RECEIVED))
        openBob()
        for ((text, copies) in listOf("gleich weg" to 0, "auch weg" to 0, "bleibt da" to 1)) {
            compose.await(text)
            longPress(text)
            compose.await("Antworten")
            assertEquals(copies, compose.count("Kopieren"), text)
            compose.onNodeWithText("Antworten").performClick()
            compose.waitUntil(WAIT) { compose.count("Antworten") == 0 }
        }
    }

    @Test
    fun nichtZugestellteUndBlockierteLassenSichNurKopieren() {
        container.store.saveMessage(message("1", "ging nicht", MessageState.NOT_DELIVERED))
        openBob()
        compose.await("ging nicht")
        longPress("ging nicht")
        compose.await("Kopieren")
        assertEquals(0, compose.count("Antworten") + described("Mit 👍 reagieren"))
        compose.onNodeWithText("Kopieren").performClick()
        container.store.saveMessage(message("2", "von bob", MessageState.RECEIVED))
        container.store.saveContact(Contact("bob", blocked = true))
        compose.await("Du hast bob blockiert.")
        compose.await("von bob")
        longPress("von bob")
        compose.await("Kopieren")
        assertEquals(0, compose.count("Antworten") + described("Mit 👍 reagieren"))
    }

    @Test
    fun leisteWechseltSeitenUndFehltImChat() {
        container.store.saveContact(Contact("bob", blocked = true))
        show()
        compose.await("bob")
        compose.onNodeWithTag("tab/contacts").performClick()
        compose.await("Blockiert")
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.await("Neuer Chat")
        compose.onNodeWithTag("tab/settings").performClick()
        compose.await("Name und Bild ändern")
        compose.onNodeWithTag("tab/contacts").performClick()
        compose.await("Blockiert")
        compose.onNodeWithText("bob").performClick()
        compose.await("Du hast bob blockiert.")
        compose.onNodeWithTag("tab/chats").assertDoesNotExist()
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.await("Neuer Chat")
    }

    @Test
    fun filterZeigtNurPassendeUndErklaertLeere() {
        for (name in listOf("bob", "carla")) container.store.saveContact(Contact(name))
        container.store.saveMessage(message("1", "Moin", MessageState.RECEIVED))
        show()
        compose.await("carla")
        compose.onNodeWithText("Ungelesen 1").performClick()
        compose.waitUntil(WAIT) { compose.count("carla") == 0 }
        compose.onNodeWithText("bob").assertIsDisplayed()
        container.markRead("bob")
        compose.await("Alles gelesen")
        compose.onNodeWithText("Geprüft").performClick()
        compose.await("Noch kein Kontakt geprüft")
        compose.onNodeWithText("Alle").performClick()
        compose.await("carla")
    }

    @Test
    fun sucheFindetNamenUndNachrichten() {
        for (name in listOf("bob", "carla")) container.store.saveContact(Contact(name))
        container.store.saveMessage(message("1", "Treffen am See", MessageState.RECEIVED))
        container.store.saveMessage(message("2", "zuletzt", MessageState.RECEIVED))
        show()
        compose.await("carla")
        compose.onNodeWithContentDescription("Suchen").performClick()
        compose.onNodeWithTag("search").performTextInput("SEE")
        compose.await("Treffen am See")
        assertEquals(0, compose.count("carla"))
        compose.onNodeWithTag("search").performTextReplacement("car")
        compose.await("carla")
        compose.onNodeWithTag("search").performTextReplacement("%")
        compose.await("Nichts gefunden")
        compose.onNodeWithContentDescription("Suche schließen").performClick()
        compose.await("zuletzt")
    }

    /** Selbstlöschende Nachrichten laufen auch bei offener Suche ab. Die letzte im Chat bleibt hier dieselbe. */
    @Test
    fun geloeschtesVerschwindetAusDerSuche() {
        container.store.saveContact(Contact("bob"))
        val old = message("1", "Treffen am See", MessageState.RECEIVED).copy(read = true)
        container.store.saveMessage(old)
        container.store.saveMessage(message("2", "zuletzt", MessageState.RECEIVED).copy(read = true))
        show()
        compose.await("zuletzt")
        compose.onNodeWithContentDescription("Suchen").performClick()
        compose.onNodeWithTag("search").performTextInput("See")
        compose.await("Treffen am See")
        container.store.deleteMessage(old)
        compose.await("Nichts gefunden")
        assertEquals(0, compose.count("Treffen am See"))
    }

    /** Zeigt die App mit eigenem Lebenszyklus. Die Rückgabe legt sie in den Hintergrund und holt sie zurück. */
    private fun showMovable(): (Lifecycle.State) -> Unit {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        val move = { state: Lifecycle.State -> compose.runOnUiThread { owner.registry.currentState = state } }
        move(Lifecycle.State.RESUMED)
        screen.show { CompositionLocalProvider(LocalLifecycleOwner provides owner) { KumpelfunkTheme { KumpelfunkRoot(container) } } }
        return move
    }

    private fun awaitGone(text: String) = compose.waitUntil(WAIT) { compose.count(text) == 0 }

    private fun read(id: String, text: String, chat: String = "bob") =
        message(id, text, MessageState.RECEIVED, chat = chat).copy(read = true)

    private fun searchFor(words: String) {
        compose.onNodeWithContentDescription("Suchen").performClick()
        compose.onNodeWithTag("search").performTextInput(words)
    }

    /** Bild für Bild: Auch nicht eines darf nach der Rückkehr noch Gelöschtes zeigen, weder als Treffer noch in der Liste. */
    private fun nachRueckkehrKeinBildMit(search: Boolean) {
        container.store.saveContact(Contact("bob"))
        val secret = read("1", "unterm Stein")
        container.store.saveMessage(secret)
        val move = showMovable()
        compose.await("unterm Stein")
        if (search) {
            searchFor("Stein")
            compose.await("unterm Stein")
        }
        move(Lifecycle.State.CREATED)
        awaitGone("unterm Stein")
        compose.settle()
        container.store.deleteMessage(secret)
        // Ohne sie wäre der Test auch grün, wenn nach der Rückkehr gar nichts gezeichnet wird.
        container.store.saveMessage(read("2", "Stein bleibt"))
        compose.mainClock.autoAdvance = false
        move(Lifecycle.State.RESUMED)
        repeat(120) { frame ->
            compose.mainClock.advanceTimeByFrame()
            assertEquals(0, compose.count("unterm Stein"), "Bild $frame")
            // Damit auch das Lesen aus dem Speicher zwischen zwei Bildern fertig werden kann.
            SystemClock.sleep(5)
        }
        compose.mainClock.autoAdvance = true
        compose.await("Stein bleibt")
    }

    @Test
    fun nachRueckkehrKeinBildMitGeloeschtemTreffer() = nachRueckkehrKeinBildMit(search = true)

    @Test
    fun nachRueckkehrKeinBildMitGeloeschtemTextInDerListe() = nachRueckkehrKeinBildMit(search = false)

    @Test
    fun sucheRuhtImHintergrund() {
        container.store.saveContact(Contact("bob"))
        container.store.saveMessage(read("1", "Treffen am See"))
        val move = showMovable()
        compose.await("Treffen am See")
        searchFor("See")
        compose.await("Treffen am See")
        move(Lifecycle.State.CREATED)
        // Beim Verlassen ist die Trefferliste leer, der Suchtext bleibt.
        awaitGone("Treffen am See")
        compose.onNodeWithTag("search").assertTextContains("See")
        container.store.saveMessage(read("2", "Baden im See"))
        // Länger als die Pause der Suche. Sie läuft in echter Zeit, nicht auf der Testuhr.
        Thread.sleep(1_000)
        compose.waitForIdle()
        assertEquals(0, compose.count("Baden im See"))
        move(Lifecycle.State.RESUMED)
        compose.await("Baden im See")
    }

    /** Die Namenstreffer sind bei der Rückkehr zuerst da. Auf der kurzen Liste ginge die Stelle verloren. */
    @Test
    fun sucheBehaeltNachDerRueckkehrDieStelle() {
        container.store.saveContact(Contact("bob", nickname = "Seebär"))
        for (n in 1..40) container.store.saveMessage(read("$n", "See Nummer $n"))
        val move = showMovable()
        compose.await("Seebär")
        searchFor("See")
        compose.await("See Nummer 40")
        compose.scrollTo("hits", "See Nummer 10")
        move(Lifecycle.State.CREATED)
        awaitGone("See Nummer 10")
        move(Lifecycle.State.RESUMED)
        compose.await("See Nummer 10")
        compose.onNodeWithText("See Nummer 10").assertIsDisplayed()
    }

    @Test
    fun langDrueckenBietetLoeschen() {
        container.store.saveMessage(message("1", "meins", MessageState.SENT))
        openBob()
        compose.await("meins")
        longPress("meins")
        compose.onNodeWithText("Löschen").performClick()
        compose.await("Bei mir löschen")
        compose.onNodeWithText("Bei mir löschen").performClick()
        awaitGone("meins")
        assertTrue(container.store.messages("bob").isEmpty())
    }

    @Test
    fun fremdeNachrichtNurBeiMir() {
        container.store.saveMessage(message("1", "seins", MessageState.RECEIVED))
        openBob()
        compose.await("seins")
        longPress("seins")
        compose.onNodeWithText("Löschen").performClick()
        compose.await("Bei mir löschen")
        assertEquals(0, compose.count("Für alle löschen"))
    }

    @Test
    fun fuerAlleZeigtHinweisUndLaesstDenPlatzStehen() {
        container.store.saveMessage(message("1", "falsch", MessageState.SENT))
        openBob()
        compose.await("falsch")
        longPress("falsch")
        compose.onNodeWithText("Löschen").performClick()
        compose.await("Für alle löschen")
        compose.onNodeWithText("Was schon gelesen, kopiert oder gespeichert wurde, bleibt. Ältere Versionen löschen nicht mit.")
            .assertIsDisplayed()
        compose.onNodeWithText("Für alle löschen").performClick()
        compose.await("Nachricht gelöscht")
        awaitGone("falsch")
    }

    @Test
    fun zitatZeigtGeloescht() {
        container.store.saveMessage(message("1", null, MessageState.RECEIVED).copy(content = Content.Deleted))
        container.store.saveMessage(
            message("2", "Antwort", MessageState.RECEIVED).copy(content = Content.Text("Antwort", replyTo = "1")),
        )
        openBob()
        compose.await("Antwort")
        assertEquals(2, compose.count("Nachricht gelöscht"))
    }

    @Test
    fun kennzeichnungSichtbar() {
        container.store.saveMessage(message("1", "seltsam", MessageState.RECEIVED).copy(unsettled = true))
        openBob()
        compose.await("Kam bei ungeklärtem Schlüssel")
    }

    /** Die Testuhr steht noch vor der Tipp-Pause, die neue Suche hat also noch nicht begonnen. */
    @Test
    fun tippenUndSofortVerlassenLaesstKeineTrefferStehen() {
        container.store.saveContact(Contact("bob"))
        container.store.saveMessage(read("1", "Treffen am See"))
        container.store.saveMessage(read("2", "zuletzt"))
        val move = showMovable()
        compose.await("zuletzt")
        searchFor("See")
        compose.await("Treffen am See")
        compose.onNodeWithTag("search").performTextReplacement("am See")
        move(Lifecycle.State.CREATED)
        awaitGone("Treffen am See")
    }

    @Test
    fun imHintergrundGeloeschtesStehtNichtMehrInDerChatliste() {
        container.store.saveContact(Contact("bob"))
        val secret = read("1", "unterm Stein")
        container.store.saveMessage(secret)
        val move = showMovable()
        compose.await("unterm Stein")
        move(Lifecycle.State.CREATED)
        awaitGone("unterm Stein")
        // Weder alter Stand noch „noch keine Chats“, bis frisch gelesen ist.
        compose.settle()
        assertEquals(0, compose.count("bob") + compose.count(EMPTY))
        container.store.deleteMessage(secret)
        move(Lifecycle.State.RESUMED)
        compose.await("bob")
        assertEquals(0, compose.count("unterm Stein"))
    }

    @Test
    fun imHintergrundVersteckterChatBlitztNichtAuf() {
        for (name in listOf("bob", "uwe")) container.store.saveContact(Contact(name))
        container.store.saveMessage(read("1", "nur für uns"))
        container.store.saveMessage(read("2", "bis morgen", chat = "uwe"))
        val move = showMovable()
        compose.await("nur für uns")
        move(Lifecycle.State.CREATED)
        awaitGone("nur für uns")
        container.store.setHidden("bob", true)
        move(Lifecycle.State.RESUMED)
        compose.await("bis morgen")
        assertEquals(0, compose.count("nur für uns") + compose.count("bob"))
    }

    @Test
    fun offenerChatIstNachDerRueckkehrFrischUndBehaeltDieStelle() {
        container.store.saveContact(Contact("bob"))
        for (n in 1..40) container.store.saveMessage(read("$n", "Nummer $n"))
        val move = showMovable()
        compose.await("Nummer 40")
        compose.onNodeWithText("bob").performClick()
        compose.await("Nummer 40")
        compose.scrollTo("messages", "Nummer 10")
        move(Lifecycle.State.CREATED)
        awaitGone("Nummer 10")
        container.store.deleteMessage(container.store.messages("bob").first { it.id == "11" })
        move(Lifecycle.State.RESUMED)
        compose.await("Nummer 10")
        compose.onNodeWithText("Nummer 10").assertIsDisplayed()
        assertEquals(0, compose.count("Nummer 11"))
    }

    @Test
    fun antwortAufDieEinzigeNachrichtEndetMitIhr() {
        val row = message("1", "Kommst du?", MessageState.RECEIVED)
        container.store.saveMessage(row)
        openBob()
        compose.await("Kommst du?")
        longPress("Kommst du?")
        compose.await("Antworten")
        compose.onNodeWithText("Antworten").performClick()
        compose.waitUntil(WAIT) { described("Antwort abbrechen") == 1 }
        container.store.deleteMessage(row)
        compose.waitUntil(WAIT) { compose.count("Kommst du?") == 0 }
        compose.onNodeWithTag("message").performTextInput("Moin")
        compose.onNodeWithContentDescription("Senden").performClick()
        compose.waitUntil(WAIT) { container.store.messages("bob").size == 1 }
        assertEquals(null, container.store.messages("bob").single().content?.replyTo)
    }

    @Test
    fun trennerZeigenDenTag() {
        val now = System.currentTimeMillis()
        val day = 24 * 60 * 60_000L
        container.store.saveMessage(message("1", "vorgestern oder so", MessageState.RECEIVED, time = now - 40 * day))
        container.store.saveMessage(message("2", "eins", MessageState.RECEIVED, time = now - 1))
        container.store.saveMessage(message("3", "zwei", MessageState.RECEIVED, time = now))
        openBob()
        compose.await("zwei")
        assertEquals(1, compose.count("Heute"))
        assertEquals(0, compose.count("Gestern"))
    }

    @Test
    fun sehrGrosseSchriftBleibtBedienbar() {
        container.settings.setTextSize(TextSize.HUGE)
        container.store.saveContact(Contact("ein_ziemlich_langer_name", verified = true, timer = 604_800))
        screen.show {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                KumpelfunkTheme(container.settings) { KumpelfunkRoot(container) }
            }
        }
        compose.await("ein_ziemlich_langer_name")
        for (tab in listOf("contacts", "settings", "chats")) {
            compose.onNodeWithTag("tab/$tab").assertIsDisplayed().performClick()
            compose.onNodeWithTag("tab/$tab").assertIsSelected()
        }
        compose.await("ein_ziemlich_langer_name")
        compose.onNodeWithText("Neuer Chat").assertIsDisplayed()
        compose.onNodeWithText("ein_ziemlich_langer_name").performClick()
        compose.onNodeWithTag("message").assertIsDisplayed().performTextInput("Hallo")
        compose.onNodeWithContentDescription("Senden").assertIsDisplayed().performClick()
        compose.waitUntil(WAIT) { container.store.messages("ein_ziemlich_langer_name").size == 1 }
    }

    @Test
    fun entwurfUeberlebtDrehen() {
        container.store.saveContact(Contact("bob"))
        val restoration = StateRestorationTester(compose)
        restoration.setContent { if (screen.visible) KumpelfunkTheme { KumpelfunkRoot(container) } }
        compose.await("bob")
        compose.onNodeWithText("bob").performClick()
        compose.onNodeWithTag("message").performTextInput("halb fertig")
        restoration.emulateSavedInstanceStateRestore()
        // Nach dem Drehen liest die App den Kontakt erst wieder.
        compose.waitUntil(WAIT) { compose.count("halb fertig") == 1 }
        compose.onNodeWithTag("message").assertTextContains("halb fertig")
    }

    private fun request(name: String = "Uwe") {
        container.store.saveContact(Contact("fremd", name = name, request = true))
        container.store.saveMessage(message("r", "Kauf das!", MessageState.RECEIVED, chat = "fremd"))
        container.store.savePicture("fremd", byteArrayOf(1))
    }

    @Test
    fun anfrageZeigtNichtsBisZumAnnehmen() {
        request()
        show()
        compose.await("Uwe möchte dir schreiben")
        compose.settle()
        assertEquals(0, compose.count("Kauf das!") + compose.count(EMPTY))
        compose.onNodeWithTag("tab/contacts").performClick()
        compose.await("Noch keine Kontakte")
        compose.onNodeWithTag("tab/chats").performClick()
        compose.await("Annehmen")
        compose.onNodeWithText("Annehmen").press()
        compose.await("Kauf das!")
        // Chats und Anfragen werden getrennt gelesen.
        awaitGone("Uwe möchte dir schreiben")
    }

    @Test
    fun ablehnenBlockiertUndLoescht() {
        request()
        show()
        compose.await("Uwe möchte dir schreiben")
        compose.onNodeWithText("Ablehnen").press()
        compose.await(EMPTY)
        assertEquals(listOf("fremd" to true), api.blocks.toList())
        assertEquals(emptyList(), container.store.messages("fremd"))
        assertEquals(null, container.store.picture("fremd"))
    }

    @Test
    fun chatEinerAnfrageVerraetNichts() {
        request()
        val open = mutableStateOf<String?>("fremd")
        screen.show { KumpelfunkTheme { KumpelfunkRoot(container, openChat = open) } }
        compose.waitUntil(WAIT) { open.value == null }
        compose.await("Uwe möchte dir schreiben")
        compose.settle()
        assertEquals(0, compose.count("Kauf das!") + compose.count("Nachricht"))
        assertEquals(false, container.store.messages("fremd").single().read)
        compose.onNodeWithText("Annehmen").press()
        compose.await("Kauf das!")
    }

    @Test
    fun zweiGleicheNamenBleibenZweiChats() {
        for (id in listOf("eins", "zwei")) container.store.saveContact(Contact(id, name = "Uwe"))
        show()
        compose.waitUntil(WAIT) { compose.count("Uwe") == 2 }
    }

    @Test
    fun eigenenNamenAendern() {
        show()
        compose.await(EMPTY)
        compose.openSettings(SettingsPage.ACCOUNT)
        compose.await("Name ändern")
        // Antippen lässt es sich erst, wenn der bisherige Name gelesen ist.
        compose.waitUntil(WAIT) { runCatching { compose.onNodeWithText("Name ändern").assertIsEnabled() }.isSuccess }
        compose.onNodeWithText("Name ändern").press()
        compose.onNodeWithTag("rename").performTextReplacement("Uwe")
        compose.onNodeWithText("Umbenennen").press()
        compose.await("Uwe")
        assertEquals("Uwe", container.store.displayName())
        assertEquals("anna", container.store.username())
    }

    @Test
    fun gesperrterWeckerWirdErklaertUndLaesstSichErneutVersuchen() {
        var allowed = false
        container.startPush = { if (allowed) container.onPushToken("a") else container.onPushUnavailable() }
        show()
        compose.await("Dieses Handy lässt sich nicht wecken")
        compose.onNodeWithText("firebaseinstallations.googleapis.com", substring = true).assertIsDisplayed()
        allowed = true
        compose.onNodeWithText("Erneut versuchen").performClick()
        compose.waitUntil(WAIT) { compose.count("Dieses Handy lässt sich nicht wecken") == 0 }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun hinweisVersperrtBeiSehrGrosserSchriftNichtDieChats() {
        container.startPush = container::onPushUnavailable
        for (i in 1..3) container.store.saveContact(Contact("chat$i"))
        screen.show {
            val density = LocalDensity.current
            // So wenig Platz hat ein kleines Handy mit größter Schrift und Anzeige.
            // Ohne Dehnen am Rand: Mit der Testuhr kommt es selten nie zur Ruhe, mit echten Wischern schon (40 von 40).
            CompositionLocalProvider(LocalDensity provides Density(density.density * 1.2f, 2f), LocalOverscrollConfiguration provides null) {
                KumpelfunkTheme(container.settings) { KumpelfunkRoot(container) }
            }
        }
        compose.await("Dieses Handy lässt sich nicht wecken")
        // Mit dem Finger, denn darum geht es.
        fun swipe(up: Boolean) = compose.onNodeWithTag("chatList").performTouchInput { if (up) swipeUp() else swipeDown() }
        var swipes = 0
        while (!(1..3).all { compose.onNodeWithText("chat$it").isDisplayed() }) {
            assertTrue(swipes++ < 8, "Chats nicht erreichbar")
            swipe(up = true)
        }
        while (!compose.onNodeWithText("Dieses Handy lässt sich nicht wecken").isDisplayed()) {
            assertTrue(swipes++ < 16, "Hinweis nicht mehr erreichbar")
            swipe(up = false)
        }
        compose.onNodeWithText("Dieses Handy lässt sich nicht wecken").assertIsDisplayed()
    }

    /**
     * Beide Hinweise zusammen brauchen bei sehr großer Schrift viel mehr Platz, als der Bildschirm hat. [low]: siehe
     * [LowScreen]. Mit dem Finger müssen trotzdem Chats, „Ausschalten“ und der Weck-Hinweis erreichbar sein.
     */
    @OptIn(ExperimentalFoundationApi::class)
    private fun quietHintLeavesRoom(low: Boolean, push: Boolean) {
        if (push) container.startPush = container::onPushUnavailable
        container.settings.setQuietUntil(System.currentTimeMillis() + 3_600_000)
        for (i in 1..3) container.store.saveContact(Contact("chat$i"))
        screen.show {
            val app = @Composable { KumpelfunkTheme(container.settings) { KumpelfunkRoot(container) } }
            CompositionLocalProvider(LocalOverscrollConfiguration provides null) {
                if (low) LowScreen(app)
                else CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density * 1.2f, 2f), app)
            }
        }
        compose.await("Nicht stören ist an")
        if (push) compose.await("Dieses Handy lässt sich nicht wecken")
        fun reach(text: String, up: Boolean) {
            var swipes = 0
            while (!compose.onNodeWithText(text).let { it.isDisplayed() && it.fetchSemanticsNode().run { boundsInRoot.height >= size.height - 1 } }) {
                assertTrue(swipes++ < 40, "$text nicht erreichbar")
                // Kurz wischen und ausrollen lassen, sonst springt die Liste über das Gesuchte hinweg.
                compose.onNodeWithTag("chatList").performTouchInput {
                    if (up) swipeUp(height * .7f, height * .3f, 400) else swipeDown(height * .3f, height * .7f, 400)
                }
                compose.mainClock.advanceTimeBy(2_000)
            }
        }
        for (i in 1..3) reach("chat$i", up = true)
        if (push) reach("Erneut versuchen", up = false)
        reach("Ausschalten", up = false)
        compose.onNodeWithText("Ausschalten").press()
        compose.waitUntil(WAIT) { compose.count("Nicht stören ist an") == 0 }
        assertEquals(0L, container.settings.quietUntil.value)
    }

    @Test
    fun hinweisNichtStoerenMitSehrGrosserSchrift() = quietHintLeavesRoom(low = false, push = false)

    @Test
    fun hinweisNichtStoerenMitSehrGrosserSchriftUndWeckHinweis() = quietHintLeavesRoom(low = false, push = true)

    @Test
    fun hinweisNichtStoerenImQuerformat() = quietHintLeavesRoom(low = true, push = false)

    @Test
    fun hinweisNichtStoerenImQuerformatMitWeckHinweis() = quietHintLeavesRoom(low = true, push = true)

    @Test
    fun hinweisNichtStoerenLaesstSichAusschalten() {
        container.store.saveContact(Contact("bob"))
        container.settings.setQuietUntil(Long.MAX_VALUE)
        show()
        compose.await("Nicht stören ist an")
        compose.onNodeWithText("Ausschalten").press()
        compose.waitUntil(WAIT) { compose.count("Nicht stören ist an") == 0 }
        assertEquals(0L, container.settings.quietUntil.value)
    }

    @Test
    fun nichtStoerenEndetVonSelbst() {
        container.store.saveContact(Contact("bob"))
        container.settings.setQuietUntil(System.currentTimeMillis() + 3_000)
        show()
        compose.await("Nicht stören ist an")
        compose.waitUntil(10_000) { compose.count("Nicht stören ist an") == 0 }
        assertTrue(!container.settings.isQuiet())
    }

    @Test
    fun ohneNetzErscheintHinweis() {
        api.offline = true
        show()
        compose.await("Keine Verbindung")
    }
}

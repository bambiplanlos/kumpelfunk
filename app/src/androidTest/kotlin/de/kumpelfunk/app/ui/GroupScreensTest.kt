package de.kumpelfunk.app.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import de.kumpelfunk.core.client.fingerprint
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Delivery
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupPeer
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class GroupScreensTest {
    @get:Rule
    val compose = createComposeRule(StandardTestDispatcher())
    private val screen = TestScreen(compose)
    private val api = FakeServerApi().apply { for (name in listOf("bob", "carla", "dora")) addUser(name) }
    private val container = testContainer(api)
    private val store get() = container.store
    private val id = "gruppe-0123456789"
    private val chat = "#$id"

    @After
    fun closeScreen() = screen.close()

    private fun show() = screen.show {
        KumpelfunkTheme(container.settings) { Surface(Modifier.fillMaxSize()) { KumpelfunkRoot(container) } }
    }
    private fun described(text: String) = compose.onAllNodesWithContentDescription(text, useUnmergedTree = true).fetchSemanticsNodes().size
    private fun press(text: String) { compose.await(text); compose.onNodeWithText(text).press() }
    private fun confirm() = compose.onNodeWithTag("confirm").performClick()

    private fun contacts(vararg names: String) { for (name in names) store.saveContact(Contact(name)) }

    private fun group(admin: String = "anna", status: GroupStatus = GroupStatus.ACTIVE) {
        store.saveGroup(Group(id, "Wandern", listOf("anna", "bob", "carla"), admin, 1, status = status))
    }

    private fun say(messageId: String, sender: String?, text: String, content: Content = Content.Text(text)) = store.saveMessage(
        StoredMessage(
            messageId, chat, sender == null, content, if (sender == null) MessageState.SENT else MessageState.RECEIVED,
            System.currentTimeMillis(), false, sender = sender,
        ),
    )

    private fun openGroup() {
        show()
        compose.await("Wandern")
        compose.onNodeWithText("Wandern").performClick()
        compose.waitUntil(WAIT) { compose.count(APP_NAME) == 0 }
    }

    private fun openInfo() {
        openGroup()
        compose.onNodeWithText("Wandern").performClick()
        compose.await("Mitglieder")
    }

    @Test
    fun gruppeAnlegenUndSchreiben() {
        contacts("bob", "carla", "dora")
        show()
        compose.await("Neuer Chat")
        compose.onNodeWithText("Neuer Chat").performClick()
        press("Neue Gruppe")
        compose.await("dora")
        compose.onNodeWithText("Gruppe erstellen").assertIsNotEnabled()
        compose.onNodeWithTag("groupName").performTextInput("Wandern")
        compose.onNodeWithText("Gruppe erstellen").assertIsNotEnabled()
        compose.onNodeWithText("bob").performClick()
        compose.onNodeWithText("dora").performClick()
        press("Gruppe erstellen (2)")
        compose.await("Du hast die Gruppe erstellt.")
        compose.await("3 Personen")
        val group = store.groups().single()
        assertEquals(listOf("anna", "bob", "dora"), group.members)
        compose.onNodeWithTag("message").performTextInput("Hallo alle")
        compose.onNodeWithContentDescription("Senden").performClick()
        compose.await("Hallo alle")
        assertEquals(setOf("bob", "dora"), store.deliveries(group.chat, store.messages(group.chat).last().id).map { it.member }.toSet())
    }

    @Test
    fun verlaufZeigtNamenReaktionenUndZustellung() {
        contacts("bob", "carla")
        group()
        say("1", "bob", "Wer kommt?")
        say("2", "bob", "Ich bringe Kuchen")
        say("3", "carla", "Ich")
        say("4", null, "Ich auch")
        say("r1", "bob", "", Content.Reaction("4", "👍"))
        say("r2", "carla", "", Content.Reaction("4", "👍"))
        store.saveDelivery(Delivery("e1", chat, "4", "bob", MessageState.DELIVERED))
        store.saveDelivery(Delivery("e2", chat, "4", "carla", MessageState.SENT))
        show()
        compose.await("Du: Ich auch")
        compose.onNodeWithText("Wandern").performClick()
        compose.await("Ich bringe Kuchen")
        // Zwei Nachrichten hintereinander: Der Name steht nur über der ersten.
        assertEquals(1, compose.count("bob"))
        assertEquals(1, compose.count("carla"))
        compose.onNodeWithContentDescription("bob reagiert mit 👍, carla reagiert mit 👍").assertIsDisplayed()
        compose.onNodeWithContentDescription("gesendet", useUnmergedTree = true).performClick()
        compose.await("Angekommen bei")
        compose.await("Noch unterwegs zu")
        compose.onNodeWithText("Schließen").performClick()
        compose.onNodeWithText("Ich").performTouchInput { longClick(Offset(10.dp.toPx(), 10.dp.toPx())) }
        press("Antworten")
        compose.waitUntil(WAIT) { described("Antwort abbrechen") == 1 }
        compose.onNodeWithTag("message").performTextInput("Prima")
        compose.onNodeWithContentDescription("Senden").performClick()
        compose.waitUntil(WAIT) { store.messages(chat).last().content?.replyTo == "3" }
        compose.waitUntil(WAIT) { compose.count("carla") == 2 }
    }

    @Test
    fun verwalten() {
        contacts("bob", "carla", "dora")
        group()
        openInfo()
        press("Gruppe umbenennen")
        compose.onNodeWithTag("rename").performTextReplacement("Radfahren")
        compose.onNodeWithText("Umbenennen").performClick()
        compose.waitUntil(WAIT) { store.group(id)!!.name == "Radfahren" }
        press("Stummschalten")
        compose.waitUntil(WAIT) { store.group(id)!!.muted }
        press("Leute hinzufügen")
        compose.await("Hinzufügen")
        compose.waitUntil(WAIT) { compose.count("dora") == 1 }
        assertEquals(0, compose.count("bob"))
        compose.onNodeWithText("dora").performClick()
        press("Hinzufügen (1)")
        compose.await("4 Personen")
        compose.onNodeWithTag("member/bob").press()
        press("Aus der Gruppe entfernen")
        confirm()
        compose.waitUntil(WAIT) { store.group(id)!!.members == listOf("anna", "carla", "dora") }
        press("Gruppe verlassen")
        confirm()
        compose.waitUntil(WAIT) { store.group(id)!!.status == GroupStatus.LEFT }
        press("Gruppe löschen")
        confirm()
        compose.await("Neuer Chat")
        assertNull(store.group(id))
        assertEquals(0, compose.count("Radfahren"))
    }

    @Test
    fun mitgliedDarfNichtVerwalten() {
        contacts("bob")
        store.saveContact(Contact("carla", listed = false))
        group(admin = "bob")
        openInfo()
        assertEquals(0, compose.count("Gruppe umbenennen") + compose.count("Leute hinzufügen"))
        compose.onNodeWithText("Selbstlöschende Nachrichten", useUnmergedTree = false).assertIsNotEnabled()
        compose.onNodeWithTag("member/carla").press()
        compose.await("Nachricht schreiben")
        assertEquals(0, compose.count("Aus der Gruppe entfernen"))
        compose.onNodeWithText("Nachricht schreiben").performClick()
        compose.waitUntil(WAIT) { compose.count("Mitglieder") == 0 && compose.count("carla") == 1 }
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.await("Neuer Chat")
        // Aus der Gruppe bekannt, aber kein Kontakt.
        assertEquals(0, compose.count("carla"))
    }

    @Test
    fun einladungAnnehmen() {
        store.saveContact(Contact("bob", listed = false))
        group(admin = "bob", status = GroupStatus.INVITED)
        openGroup()
        compose.await("bob lädt dich in die Gruppe „Wandern“ ein.")
        compose.onNodeWithTag("message").assertDoesNotExist()
        press("Beitreten")
        compose.waitUntil(WAIT) { store.group(id)!!.status == GroupStatus.ACTIVE }
        compose.waitUntil(WAIT) { described("Sprachnachricht aufnehmen") == 1 }
    }

    @Test
    fun einladungAblehnen() {
        // So legt die App beim Empfang einer Einladung alle an, die man nicht kennt.
        for (name in listOf("bob", "carla")) store.saveContact(Contact(name, listed = false))
        group(admin = "bob", status = GroupStatus.INVITED)
        openGroup()
        press("Ablehnen")
        compose.await(EMPTY)
        assertNull(store.group(id))
        assertEquals(0, compose.count("Wandern"))
    }

    @Test
    fun geloeschteGruppeSchliesstSich() {
        contacts("bob")
        group()
        openGroup()
        compose.waitUntil(WAIT) { described("Sprachnachricht aufnehmen") == 1 }
        store.deleteGroup(id)
        compose.await("Neuer Chat")
    }

    @Test
    fun entferntUndFilter() {
        contacts("dora")
        group(admin = "bob", status = GroupStatus.REMOVED)
        show()
        compose.await("dora")
        compose.onNodeWithText("Gruppen").performClick()
        compose.waitUntil(WAIT) { compose.count("dora") == 0 }
        compose.onNodeWithText("Wandern").performClick()
        compose.await("Du bist nicht mehr in dieser Gruppe.")
        compose.onNodeWithTag("message").assertDoesNotExist()
    }

    @Test
    fun neuerSchluesselInDerGruppe() {
        contacts("bob")
        store.saveContact(Contact("carla", identityKey = ByteArray(33), pendingIdentityKey = ByteArray(33) { 1 }, listed = false))
        // Als Verwalterin nennt man selbst den alten Schlüssel, und der neue passt dann nicht.
        group(admin = "bob")
        openGroup()
        compose.await("Neuer Schlüssel bei carla. Tippe hier, damit deine Nachrichten dort ankommen.")
        compose.onNodeWithText("Neuer Schlüssel bei carla. Tippe hier, damit deine Nachrichten dort ankommen.").performClick()
        compose.await("Trotzdem senden")
    }

    private fun key(number: Int) = ByteArray(33) { number.toByte() }
    private fun known(name: String, number: Int, verified: Boolean = false, pending: Int? = null) =
        store.saveContact(Contact(name, identityKey = key(number), verified = verified, pendingIdentityKey = pending?.let(::key)))

    /** [keys] nennt der Verwalter. Verwaltet man selbst, ergänzt die App sie beim Start. */
    private fun keyGroup(vararg keys: Pair<String, Int>, admin: String = "bob") = store.saveGroup(
        Group(id, "Wandern", listOf("anna", "bob", "uwe", "eve"), admin, 1, keys = keys.associate { (name, number) -> name to fingerprint(key(number)) }),
    )

    private val stopped = "Der Schlüssel von uwe passt nicht zu dem, den der Verwalter kennt. Deine Gruppennachrichten an uwe " +
        "und die Antworten an dich warten. Scannt gegenseitig eure Codes."

    @Test
    fun jedesMitgliedZeigtSeinenStand() {
        known("bob", 1)
        known("uwe", 2, verified = true)
        known("eve", 3)
        keyGroup("bob" to 1, "eve" to 3)
        openInfo()
        compose.await("2 von 3 hast du noch nicht geprüft")
        fun shows(name: String, text: String) = compose.onNodeWithTag("member/$name").assert(hasText(text))
        shows("anna", "Du")
        shows("bob", "Verwalter, noch nicht von dir geprüft")
        shows("uwe", "Von dir geprüft")
        shows("eve", "Passt zum Verwalter")
        assertEquals(1, described("geprüft"))
        assertEquals(1, described("nicht geprüft"))

        keyGroup("bob" to 1)
        compose.await("Noch nicht geprüft, der Verwalter hat nichts bestätigt")
        shows("eve", "Noch nicht geprüft, der Verwalter hat nichts bestätigt")
        assertEquals(2, described("nicht geprüft"))

        keyGroup("bob" to 1, "eve" to 4)
        compose.await("Schlüssel passt nicht")
        shows("eve", "Schlüssel passt nicht")
        assertEquals(1, described("Achtung"))

        known("bob", 1, verified = true)
        known("eve", 3, verified = true)
        compose.await("Verwaltet die Gruppe · Von dir geprüft")
        compose.waitUntil(WAIT) { described("geprüft") == 3 }
        assertEquals(0, compose.count("2 von 3 hast du noch nicht geprüft") + compose.count("0 von 3 hast du noch nicht geprüft"))
    }

    @Test
    fun karteBeimAnhaltenOhneTrotzdemSenden() {
        known("bob", 1)
        known("uwe", 2, pending = 3)
        keyGroup("uwe" to 2)
        store.saveMessage(
            StoredMessage("1", chat, true, Content.Text("Hallo"), MessageState.BLOCKED_GROUP_KEY, System.currentTimeMillis(), true),
        )
        store.saveDelivery(Delivery("e1", chat, "1", "uwe", MessageState.BLOCKED_GROUP_KEY))
        openGroup()
        compose.await(stopped)
        compose.await("Wartet, weil der Schlüssel nicht passt")
        assertEquals(0, compose.count("Wartet auf deine Bestätigung") + compose.count("Trotzdem senden"))
        assertEquals(0, compose.count("Neuer Schlüssel bei uwe. Tippe hier, damit deine Nachrichten dort ankommen."))
        compose.onNodeWithTag("message").performTextInput("Entwurf")
        compose.onNodeWithText("Code scannen").press()
        compose.await("Code von uwe scannen")
        compose.onNodeWithContentDescription("Zurück").performClick()
        // Zurück in der Gruppe, und der Entwurf steht noch da.
        compose.await(stopped)
        compose.await("Entwurf")

        compose.onNodeWithText("Wandern").performClick()
        compose.await("Mitglieder")
        compose.await(stopped)
        assertEquals(0, compose.count("Trotzdem senden"))
        // Ohne Angabe des Verwalters bleibt es bei der bisherigen Frage.
        keyGroup()
        compose.await("Trotzdem senden")
        assertEquals(0, compose.count(stopped))
    }

    @Test
    fun hinweisLaesstSichAusblenden() {
        known("bob", 1)
        known("uwe", 2, verified = true)
        known("eve", 3)
        keyGroup()
        store.saveGroupPeer(GroupPeer(id, "eve", report = mapOf("uwe" to fingerprint(key(4)))))
        openGroup()
        compose.await("eve sollte uwe neu prüfen.")
        press("Ausblenden")
        compose.waitUntil(WAIT) { compose.count("eve sollte uwe neu prüfen.") == 0 }

        fun report(vararg keys: Pair<String, Int>) = store.saveGroupPeer(
            (store.groupPeer(id, "eve") ?: GroupPeer(id, "eve")).copy(report = keys.associate { (name, number) -> name to fingerprint(key(number)) }),
        )
        known("uwe", 2)
        report("uwe" to 5)
        compose.await("eve sieht bei uwe einen anderen Schlüssel als du. Prüft euch gegenseitig.")
        report("eve" to 5)
        compose.await("Dein Schlüssel für eve passt nicht zu dem, den eve selbst nennt. Scannt gegenseitig eure Codes.")
        report("anna" to 5)
        compose.await("eve hat einen falschen Schlüssel für dich. Scannt gegenseitig eure Codes.")
        // Beim eigenen Schlüssel hilft nur der Code dessen, der ihn falsch kennt.
        press("Prüfen")
        compose.await("Code von eve scannen")
    }

    @Test
    fun menueBeimAntippenBleibt() {
        api.addUser("uwe")
        api.addUser("eve")
        contacts("bob", "eve")
        known("uwe", 2)
        keyGroup("uwe" to 3, admin = "anna")
        openInfo()
        compose.await("Schlüssel passt nicht")
        compose.onNodeWithTag("member/uwe").assert(hasText("Schlüssel passt nicht")).press()
        compose.await("Nachricht schreiben")
        assertEquals(1, compose.count("Sicherheit prüfen"))
        assertEquals(1, compose.count("Aus der Gruppe entfernen"))
        // Verwaltet man selbst, wäre „Passt zum Verwalter“ sinnlos.
        assertEquals(0, compose.count("Passt zum Verwalter"))
        press("Sicherheit prüfen")
        compose.await("Code von uwe scannen")
    }
}

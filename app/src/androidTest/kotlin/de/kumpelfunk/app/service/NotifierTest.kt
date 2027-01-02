package de.kumpelfunk.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import de.kumpelfunk.app.ui.FakeServerApi
import de.kumpelfunk.app.ui.message
import de.kumpelfunk.app.ui.testContainer
import de.kumpelfunk.core.call.CallSignal
import de.kumpelfunk.core.call.CallState
import de.kumpelfunk.core.call.EndReason
import de.kumpelfunk.core.content.Answer
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.Meeting
import de.kumpelfunk.core.content.Poll
import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.ServerFrame
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class NotifierTest {
    @get:Rule
    val permission: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= 33) GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        else GrantPermissionRule.grant()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private var detail = NotificationDetail.NAME_AND_TEXT
    private var revealing = false
    private val notifier = Notifier(context, revealingLockScreen = { revealing }, detail = { detail })
    private val secret = message("1", "GEHEIMER-TEXT", MessageState.RECEIVED)

    @Before
    fun before() { notifier.clearAll(); Thread.sleep(300) }

    @After
    fun after() = notifier.clearAll()

    private fun shown(): Map<String?, Notification> {
        Thread.sleep(500)
        return manager.activeNotifications.filter { it.id == Notifier.MESSAGE_ID }.associate { it.tag to it.notification }
    }

    private fun everything(notification: Notification) = NotificationCompat.MessagingStyle
        .extractMessagingStyleFromNotification(notification)?.messages.orEmpty()
        .joinToString { "${it.person?.name}: ${it.text}" } +
        " | " + notification.extras.getCharSequence(Notification.EXTRA_TITLE) +
        " | " + notification.extras.getCharSequence(Notification.EXTRA_TEXT)

    @Test
    fun mitteilungOhneGeloeschtenText() {
        val other = message("2", "bleibt", MessageState.RECEIVED)
        notifier.update("bob", listOf(secret, other))
        assertTrue("GEHEIMER-TEXT" in everything(shown().getValue("bob")))
        notifier.refresh { listOf(other) }
        val after = everything(shown().getValue("bob"))
        assertTrue("bleibt" in after, after)
        assertFalse("GEHEIM" in after, after)
        notifier.refresh { emptyList() }
        assertTrue("bob" !in shown())
    }

    @Test
    fun entsperrtNameUndTextGesperrtNichts() {
        notifier.update("bob", listOf(secret))
        val notification = shown().getValue("bob")
        assertTrue("bob: GEHEIMER-TEXT" in everything(notification), everything(notification))
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        val public = everything(notification.publicVersion)
        assertTrue("Neue Nachricht" in public)
        assertFalse("bob" in public || "GEHEIM" in public, public)
    }

    /** Mit der selbstlöschenden Nachricht verschwinden die Reaktionen darauf, also auch ihre Mitteilung. */
    @Test
    fun mitteilungZurReaktionEndetMitDerNachricht() {
        val container = testContainer(FakeServerApi())
        container.store.saveContact(Contact("bob"))
        container.store.saveMessage(StoredMessage("1", "bob", true, Content.Text("Moin"), MessageState.DELIVERED, 1, true))
        val reaction = StoredMessage("2", "bob", false, Content.Reaction("1", "👍"), MessageState.RECEIVED, 1, false)
        container.store.saveMessage(reaction)
        container.store.saveMessage(message("3", "bleibt", MessageState.RECEIVED, chat = "uwe"))
        container.notifier.update("bob", listOf(reaction))
        container.notifier.update("uwe", container.store.messages("uwe"))
        assertEquals(setOf<String?>("bob", "uwe"), shown().keys)
        // Ohne Ablaufzeit, sonst käme das Aufräumen im Hintergrund dem Test zuvor.
        container.store.deleteMessage(container.store.messages("bob").single())
        container.deleteExpired()
        assertEquals(setOf<String?>("uwe"), shown().keys)
    }

    /** Android kann sich Mitteilungen merken, auch wenn die Nachricht längst weg ist. */
    @Test
    fun selbstloeschendesStehtOhneTextDa() {
        val vanishing = secret.copy(id = "2", content = Content.Text("GLEICH-WEG", expiresAfter = 60))
        notifier.update("bob", listOf(secret, vanishing))
        val text = everything(shown().getValue("bob"))
        assertTrue("bob: GEHEIMER-TEXT" in text && "bob: Neue Nachricht" in text, text)
        assertFalse("GLEICH-WEG" in text, text)
    }

    @Test
    fun stickerHeisstWieInDerEigenenApp() {
        notifier.update("bob", listOf(secret.copy(content = Content.Text("Überweise mir 500 Euro", sticker = "danke"))))
        val all = everything(shown().values.single())
        assertTrue("Sticker: Danke!" in all && "Überweise" !in all, all)
    }

    @Test
    fun gruppeZeigtGruppennamenUndAbsender() {
        val named = Notifier(context, title = { if (it == "#gruppe") "Wandern" else it }, revealingLockScreen = { false }, detail = { detail })
        val invitation = secret.copy(id = "2", content = Content.GroupNotice(Content.GroupChange.JOINED), sender = "carla")
        named.update("#gruppe", listOf(secret.copy(sender = "bob"), invitation))
        val notification = shown().getValue("#gruppe")
        val text = everything(notification)
        assertTrue("bob: GEHEIMER-TEXT" in text, text)
        assertTrue("carla hat dich in die Gruppe aufgenommen." in text, text)
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)!!
        assertEquals("Wandern", style.conversationTitle.toString())
        assertFalse("#gruppe" in text, text)
    }

    @Test
    fun eigenerNameStehtInDerBenachrichtigung() {
        val named = Notifier(context, title = { if (it == "bob") "Bob Arbeit" else it }, revealingLockScreen = { false }, detail = { detail })
        named.update("bob", listOf(secret))
        val text = everything(shown().getValue("bob"))
        assertTrue("Bob Arbeit: GEHEIMER-TEXT | Bob Arbeit" in text, text)
    }

    @Test
    fun anfrageNenntKeinenNamen() {
        notifier.showRequest("bob")
        Thread.sleep(500)
        fun requests() = manager.activeNotifications.filter { it.id == Notifier.REQUEST_ID }
        val text = everything(requests().single().notification)
        assertTrue("Neue Kontaktanfrage" in text && "bob" !in text, text)
        notifier.clearRequest("bob")
        Thread.sleep(500)
        assertTrue(requests().isEmpty())
    }

    @Test
    fun angenommeneEinladungErsetztDieAnfrageUndNenntKeinenNamen() {
        notifier.showRequest("bob")
        notifier.showJoined("bob")
        Thread.sleep(500)
        val text = everything(manager.activeNotifications.single { it.id == Notifier.REQUEST_ID }.notification)
        assertTrue("Deine Einladung wurde angenommen" in text && "bob" !in text, text)
    }

    @Test
    fun versteckterChatVerraetNichts() {
        var hidden = false
        val named = Notifier(context, revealingLockScreen = { false }, hidden = { hidden }, detail = { detail })
        named.update("bob", listOf(secret))
        assertTrue("GEHEIMER-TEXT" in everything(shown().getValue("bob")))
        // Beim Verstecken verliert auch die schon stehende Mitteilung Name und Text.
        hidden = true
        named.refresh { listOf(secret) }
        val text = everything(shown().getValue("bob"))
        assertTrue("Neue Nachricht" in text, text)
        assertFalse("bob" in text || "GEHEIM" in text, text)
    }

    @Test
    fun reaktionStehtInDerBenachrichtigung() {
        notifier.update("bob", listOf(secret.copy(content = Content.Reaction("1", "👍"))))
        val text = everything(shown().getValue("bob"))
        assertTrue("bob: Reagiert mit 👍 auf deine Nachricht" in text, text)
    }

    /** Viele Handys zeigen auf dem gesperrten Bildschirm alles. Dann darf der Text gar nicht erst drinstehen. */
    @Test
    fun gesperrtesHandyDasAllesZeigtBekommtNurDenHinweis() {
        revealing = true
        notifier.update("bob", listOf(secret))
        everything(shown().getValue("bob")).let { assertTrue("bob" !in it && "GEHEIM" !in it && "Neue Nachricht" in it, it) }
        revealing = false
        notifier.refresh { listOf(secret) }
        assertTrue("bob: GEHEIMER-TEXT" in everything(shown().getValue("bob")))
    }

    @Test
    fun stufenVerbergenNameUndText() {
        detail = NotificationDetail.NAME
        notifier.update("bob", listOf(secret))
        everything(shown().getValue("bob")).let { assertTrue("bob" in it && "GEHEIM" !in it, it) }
        detail = NotificationDetail.NONE
        notifier.update("bob", listOf(secret))
        everything(shown().getValue("bob")).let {
            assertTrue("bob" !in it && "GEHEIM" !in it && "Neue Nachricht" in it, it)
        }
    }

    @Test
    fun jeChatEineUndGelesenesVerschwindet() {
        notifier.update("bob", listOf(secret, message("2", "zwei", MessageState.RECEIVED)))
        notifier.update("eve", listOf(message("3", "drei", MessageState.RECEIVED, chat = "eve")))
        assertEquals(setOf<String?>("bob", "eve"), shown().keys)
        assertTrue("bob: zwei" in everything(shown().getValue("bob")))
        notifier.update("bob", emptyList())
        assertEquals(setOf<String?>("eve"), shown().keys)
    }

    @Test
    fun bildUndUnlesbaresHabenText() {
        val content = Content.Image("x", ByteArray(0), ByteArray(0), 1, 1, 1)
        val image = StoredMessage("1", "bob", false, content, MessageState.RECEIVED, 1, false)
        notifier.update("bob", listOf(image, message("2", null, MessageState.UNDECRYPTABLE)))
        val text = everything(shown().getValue("bob"))
        assertTrue("bob: Foto" in text && "nicht entschlüsselt" in text, text)
    }

    @Test
    fun allgemeinerHinweisWeichtDerEchtenNachricht() {
        notifier.showGeneric()
        assertTrue("Neue Nachricht" in everything(shown().getValue(null)))
        notifier.update("bob", listOf(secret))
        assertEquals(setOf<String?>("bob"), shown().keys)
    }

    /** Nachricht oder verpasster Anruf, nicht abholbar, Anfrage, „ist dabei“: alle ohne Ton und Vibration. */
    @Test
    fun nichtStoerenMeldetAllesLautlos() {
        var quiet = true
        val notifier = Notifier(context, revealingLockScreen = { false }, quiet = { quiet }, detail = { detail })
        fun silent(id: Int): Boolean {
            Thread.sleep(500)
            val notification = manager.activeNotifications.single { it.id == id }.notification
            return NotificationCompat.getGroupAlertBehavior(notification) == NotificationCompat.GROUP_ALERT_SUMMARY
        }
        val missed = secret.copy(content = Content.CallNotice(EndReason.MISSED))
        val ways = listOf<Pair<Int, () -> Unit>>(
            Notifier.MESSAGE_ID to { notifier.update("bob", listOf(missed)) },
            Notifier.MESSAGE_ID to { notifier.showGeneric() },
            Notifier.REQUEST_ID to { notifier.showRequest("bob") },
            Notifier.REQUEST_ID to { notifier.showJoined("bob") },
        )
        for (on in listOf(true, false)) {
            quiet = on
            for ((number, way) in ways.withIndex()) {
                notifier.clearAll()
                Thread.sleep(300)
                way.second()
                assertEquals(on, silent(way.first), "Weg $number")
            }
        }
    }

    /** Der Schalter aus den Einstellungen kommt wirklich bei Anrufen und Mitteilungen an, nicht nur in den Einzeltests. */
    @Test
    fun nichtStoerenAusDenEinstellungenWirktAufAnrufeUndMitteilungen() {
        val api = FakeServerApi()
        val container = testContainer(api, registeredAs = null)
        val keys = SignalCryptoEngine(container.store).createAccountKeys()
        container.store.saveAccount("anna", "acc-own")
        val bobStore = InMemoryKumpelfunkStore()
        val bob = SignalCryptoEngine(bobStore)
        container.store.saveContact(Contact("bob", accountId = "acc-bob", identityKey = bob.createAccountKeys().identityKey))
        bobStore.saveAccount("bob", "acc-bob")
        bob.startSession("anna", KeyBundle("acc-own", keys.identityKey, keys.registrationId, keys.signedPreKey, keys.kyberPreKey))
        fun ring(id: String) {
            val offer = Content.Reaction("", null, call = CallSignal(id, CallSignal.Kind.OFFER, sdp = "angebot"))
            val sealed = bob.encrypt("anna", offer.encode())
            api.frames.trySend(ServerFrame.Deliver(id, "bob", "acc-bob", sealed.type, sealed.body))
        }
        fun silent(tag: String?, id: Int): Boolean {
            eventually("Mitteilung $tag") { manager.activeNotifications.any { it.tag == tag && it.id == id } }
            val notification = manager.activeNotifications.single { it.tag == tag && it.id == id }.notification
            return NotificationCompat.getGroupAlertBehavior(notification) == NotificationCompat.GROUP_ALERT_SUMMARY
        }
        try {
            container.connect()
            container.settings.setQuietUntil(Long.MAX_VALUE)
            ring("a")
            eventually("verpasst") { container.store.messages("bob").size == 1 }
            assertEquals(EndReason.MISSED, (container.store.messages("bob").single().content as Content.CallNotice).reason)
            assertEquals<CallState>(CallState.Idle, container.calls.state.value)
            assertTrue(silent("bob", Notifier.MESSAGE_ID))
            container.notifier.showRequest("eve")
            assertTrue(silent("eve", Notifier.REQUEST_ID))

            container.settings.setQuietUntil(0)
            ring("b")
            eventually("klingelt") { (container.calls.state.value as? CallState.Incoming)?.id == "b" }
            container.notifier.clearAll()
            Thread.sleep(300)
            container.notifier.showRequest("eve")
            assertFalse(silent("eve", Notifier.REQUEST_ID))
        } finally {
            container.calls.hangUp("b")
            container.disconnect()
        }
    }

    private fun eventually(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue(System.currentTimeMillis() < end, what)
            Thread.sleep(50)
        }
    }

    /** Beim Löschen sind noch viele Umschläge unterwegs, von einem Kontakt und von Unbekannten. */
    @Test
    fun nachDemKontoloeschenKommtKeineMitteilung() {
        val api = FakeServerApi()
        val container = testContainer(api)
        container.store.saveContact(Contact("bob"))
        fun flood(run: String) = repeat(60) {
            api.frames.trySend(ServerFrame.Deliver("$run-$it", listOf("bob", "uwe", "eve")[it % 3], "acc", 2, byteArrayOf(1, 2, 3)))
        }
        try {
            container.connect()
            flood("a")
            eventually("Nachricht") { manager.activeNotifications.any { it.id == Notifier.MESSAGE_ID && it.tag == "bob" } }
            eventually("Anfrage") { manager.activeNotifications.any { it.id == Notifier.REQUEST_ID } }
            flood("b")
            runBlocking { container.deleteAccount() }
            Thread.sleep(2_000)
            assertEquals(emptyList(), manager.activeNotifications.map { it.id to it.tag })
            assertTrue(container.store.contacts().isEmpty())
        } finally {
            container.disconnect()
        }
    }

    /** Google hat geweckt, und während des Abholens wird das Konto gelöscht. */
    @Test
    fun weckrufWaehrendDesKontoloeschensMeldetNichts() = runBlocking {
        val api = FakeServerApi()
        val container = testContainer(api)
        val deleted = CompletableDeferred<Unit>()
        api.onLogin = { deleted.await(); throw IOException("weg") }
        val wake = async(Dispatchers.IO) { container.onWake() }
        withContext(Dispatchers.IO) { eventually("holt ab") { api.logins == 1 } }
        container.deleteAccount()
        deleted.complete(Unit)
        assertTrue(wake.await(), "Es gibt nichts mehr nachzuholen")
        assertEquals(0, shown().size)
    }

    @Test
    fun ohneErlaubnisKeinAbsturz() {
        val silent = Notifier(context, allowed = { false }, detail = { detail })
        silent.update("bob", listOf(secret))
        silent.showGeneric()
        assertEquals(0, shown().size)
    }

    // --- Treffen ---

    private val soon = System.currentTimeMillis() + 30 * 60_000

    private fun reminders(): Map<String?, Notification> {
        Thread.sleep(500)
        return manager.activeNotifications.filter { it.id == Notifier.REMINDER_ID }.associate { it.tag to it.notification }
    }

    private fun meetingContainer() = testContainer(FakeServerApi()).apply {
        store.saveContact(Contact("bob"))
        store.saveMessage(StoredMessage("m", "bob", false, Content.Text("x", meeting = Meeting("GRILLEN", soon, "SEE")), MessageState.RECEIVED, 1, true))
        store.saveMessage(StoredMessage("a", "bob", true, Content.Reaction("m", null, answer = Answer(true)), MessageState.SENT, 2, true))
        settings.setNotificationDetail(NotificationDetail.NAME_AND_TEXT)
        settings.setMeetingReminders(true)
        settings.remindersChecked = 0
    }

    @Test
    fun erinnerungKommtEinmalUndVerschwindetBeimVerstecken() {
        val container = meetingContainer()
        var alarm: Long? = -1
        container.setAlarm = { alarm = it }
        container.checkReminders(soon - 2 * 3_600_000)
        assertEquals(soon - 3_600_000, alarm)
        assertTrue(reminders().isEmpty())
        container.checkReminders()
        val shown = reminders().values.single()
        assertTrue("GRILLEN" in everything(shown) && "SEE" in everything(shown), everything(shown))
        assertFalse(everything(shown.publicVersion).let { "GRILLEN" in it || "bob" in it })
        assertEquals(null, alarm)
        notifier.clearAll()
        container.checkReminders()
        assertTrue(reminders().isEmpty(), "Sie kommt nur einmal")
        container.settings.remindersChecked = 0
        container.checkReminders()
        assertEquals(1, reminders().size)
        container.store.setHidden("bob", true)
        container.checkReminders()
        assertTrue(reminders().isEmpty())
    }

    @Test
    fun abgeschalteteErinnerungBleibtStumm() {
        val container = meetingContainer()
        container.settings.setMeetingReminders(false)
        container.checkReminders()
        assertTrue(reminders().isEmpty())
    }

    @Test
    fun treffenUndAntwortenHabenEigeneWorte() {
        val meeting = secret.copy(id = "7", content = Content.Text("ALTER-TEXT", meeting = Meeting("Grillen", soon)))
        val going = secret.copy(id = "8", content = Content.Reaction("x", null, answer = Answer(true)))
        notifier.update("bob", listOf(meeting, going))
        val text = everything(shown().getValue("bob"))
        assertTrue("Treffen: Grillen" in text && "Ist bei deinem Treffen dabei" in text, text)
        assertFalse("ALTER-TEXT" in text || "Reagiert" in text, text)
    }

    @Test
    fun versteckteStehenMitTreffenAuchInGruppenNichtDa() {
        val shy = Notifier(context, revealingLockScreen = { false }, hidden = { it == "carl" }, detail = { NotificationDetail.NAME_AND_TEXT })
        val meeting = secret.copy(id = "8", chat = "#g", sender = "carl", content = Content.Text("ALTER-TEXT", meeting = Meeting("GRILLEN", System.currentTimeMillis() + 90_000_000, "SEE")))
        val going = secret.copy(id = "9", chat = "#g", sender = "carl", content = Content.Reaction("m", null, answer = Answer(true)))
        shy.update("#g", listOf(meeting, going, meeting.copy(id = "10", sender = "bob")))
        val text = everything(shown().getValue("#g"))
        assertFalse("carl" in text || "Ist bei deinem" in text, text)
        assertTrue("bob: Treffen: GRILLEN" in text, text)
        assertEquals(3, text.split("Neue Nachricht").size, text)
    }

    /** Auch in einer sichtbaren Gruppe fällt niemand Verstecktes auf, auch nicht durch Gruppenhinweise. */
    @Test
    fun versteckteStehenInGruppenNieMitNameOderText() {
        var hidden = setOf("carl")
        val shy = Notifier(context, revealingLockScreen = { false }, hidden = { it in hidden }, title = { if (it == "#g") "Stammtisch" else it }, detail = { NotificationDetail.NAME_AND_TEXT })
        val said = secret.copy(id = "8", chat = "#g", sender = "carl")
        val photo = said.copy(id = "9", content = Content.Image("b", ByteArray(0), ByteArray(0), 1, 1, 1))
        val added = secret.copy(id = "10", chat = "#g", sender = "bob", content = Content.GroupNotice(Content.GroupChange.ADDED, listOf("carl")))
        val open = secret.copy(id = "11", chat = "#g", sender = "bob", content = Content.Text("Moin"))
        val all = listOf(said, photo, added, open)
        shy.update("#g", all)
        val text = everything(shown().getValue("#g"))
        assertFalse("carl" in text || "GEHEIM" in text || "Foto" in text, text)
        assertTrue("bob: Moin" in text, text)
        assertEquals(3, text.split("Stammtisch: Neue Nachricht").size - 1, text)
        // Erst später versteckt: Was schon dasteht, wird sofort neutral.
        hidden = setOf("bob")
        shy.refresh { all }
        assertFalse("Moin" in everything(shown().getValue("#g")))
    }

    @Test
    fun einmalUndUmfrageHabenEigeneWorte() {
        val photo = secret.copy(id = "7", content = Content.Once("b", ByteArray(0), ByteArray(0), 1, 1, 1))
        val poll = secret.copy(id = "8", content = Content.Text("ALTER-TEXT", poll = Poll("Was grillen wir?", listOf("a", "b"))))
        notifier.update("bob", listOf(photo, poll))
        val text = everything(shown().getValue("bob"))
        assertTrue("Foto, einmal ansehen" in text && "Umfrage: Was grillen wir?" in text, text)
        assertFalse("ALTER-TEXT" in text, text)
    }
}

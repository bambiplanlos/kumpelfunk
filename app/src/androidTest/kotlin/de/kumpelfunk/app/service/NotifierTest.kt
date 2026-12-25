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
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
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

    @Test
    fun ohneErlaubnisKeinAbsturz() {
        val silent = Notifier(context, allowed = { false }, detail = { detail })
        silent.update("bob", listOf(secret))
        silent.showGeneric()
        assertEquals(0, shown().size)
    }
}

package de.kumpelfunk.server

import de.kumpelfunk.core.client.AttachmentUnavailableException
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.MomentKind
import de.kumpelfunk.core.moments.MomentAudience
import de.kumpelfunk.core.moments.MomentException
import de.kumpelfunk.core.moments.MomentMedia
import de.kumpelfunk.core.moments.MomentState
import de.kumpelfunk.core.moments.StoredMoment
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ServerFrame
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

class MomentEndToEndTest {
    private val hour = Duration.ofHours(1)
    private val photo = MomentMedia(MomentKind.PHOTO, ByteArray(5_000) { it.toByte() }, 40, 30, ByteArray(50) { 7 })
    private val all = MomentAudience()

    private fun Device.sees(owner: String): List<StoredMoment> = client.moments.visible().filter { it.owner == owner }
    private fun Device.own() = sees(name)
    private fun Device.momentsTo(to: String) = api.sent.filterIsInstance<ClientFrame.Send>().filter { it.moment && it.to == to }
    private suspend fun Device.share(audience: MomentAudience = all, text: String = "") = client.moments.share(photo, text, audience)
    private suspend fun pause(millis: Long = 400) = withContext(Dispatchers.Default) { delay(millis) }
    private fun ServerTest.files() = dir.resolve("blobs").toFile().list()!!.size

    private suspend fun ServerTest.friends(scope: CoroutineScope, vararg names: String): List<Device> = people(scope, *names).also { all ->
        settled(*all.toTypedArray())
        eventually("Server kennt Momente") { all.all { it.client.moments.available.value } }
    }

    @Test
    fun teilenAnsehenUndNichtsImChat() = e2e { scope ->
        val (anna, bob, carla) = friends(scope, "anna", "bob", "carla")
        val before = bob.store.messages("anna").size
        val told = CopyOnWriteArrayList<ServerFrame.Deliver>()
        bob.api.onIncoming = { frame -> frame.also { if (it is ServerFrame.Deliver) told += it } }
        val id = anna.share(text = "Hallo")
        eventually("beide haben ihn") { bob.sees("anna").size == 1 && carla.sees("anna").size == 1 }
        eventually("geteilt") { anna.own().single().state == MomentState.SHARED }
        assertEquals(1, anna.api.uploads, "nur einmal hochgeladen")
        assertTrue(anna.momentsTo("bob").all { it.quiet }, "weckt kein Handy")
        val moment = bob.sees("anna").single()
        assertEquals("Hallo", moment.content.text)
        assertFalse(moment.seen)
        assertContentEquals(photo.data, bob.client.moments.load("anna", id))
        assertContentEquals(photo.data, carla.client.moments.load("anna", id), "Laden nimmt ihn niemandem weg")
        assertEquals(1, files())
        bob.client.moments.markSeen("anna", id)
        assertTrue(bob.sees("anna").single().seen)
        assertEquals(before, bob.store.messages("anna").size)
        assertTrue(bob.store.messages("anna").none { !it.read })
        settled(anna, bob, carla)
        assertTrue(anna.store.messages("!moment:$id").isEmpty(), "nichts bleibt im Postausgang")
        assertTrue(anna.own().single().seenBy.isEmpty(), "gesehen ist anfangs aus")
    }

    /** Beide Uhren stehen falsch, und das Handy war lange aus. */
    @Test
    fun ablaufNach24StundenAuchNachWartezeit() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        bob.stop()
        val id = anna.share()
        eventually("geteilt") { anna.own().single().state == MomentState.SHARED }
        clock.advance(hour.multipliedBy(20))
        bob.start(scope)
        eventually("angekommen") { bob.sees("anna").size == 1 }
        bob.client.moments.load("anna", id)
        assertEquals(1, bob.images.names().size)
        val left = bob.sees("anna").single().expiresAt - clock.millis()
        assertTrue(left in 1..hour.toMillis() * 4, "Restzeit $left")
        clock.advance(hour.multipliedBy(4))
        assertTrue(bob.sees("anna").isEmpty(), "schon vor dem Aufräumen")
        assertFailsWith<AttachmentUnavailableException> { bob.client.moments.load("anna", id) }
        for (device in listOf(anna, bob)) {
            device.client.deleteExpired()
            assertTrue(device.store.moments().isEmpty())
            assertTrue(device.images.names().isEmpty())
        }
    }

    /** Der fertige Umschlag kam nie an und geht erst 20 Stunden später hinaus. */
    @Test
    fun spaeterNeuVersuchVerlaengertNichts() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.api.lost = { it is ClientFrame.Send && it.moment }
        anna.share()
        eventually("versucht") { anna.momentsTo("bob").size == 1 }
        anna.stop()
        clock.advance(hour.multipliedBy(20))
        anna.api.lost = { false }
        anna.start(scope)
        eventually("angekommen") { bob.sees("anna").size == 1 }
        val left = bob.sees("anna").single().expiresAt - clock.millis()
        assertTrue(left in 1..hour.toMillis() * 4, "Restzeit $left")
        eventually("geteilt") { anna.own().single().state == MomentState.SHARED }
    }

    /** Sonst stünde ein versteckter Chat mit Namen in der eigenen Ansicht. */
    @Test
    fun eigenerMomentNenntKeineVersteckten() = e2e { scope ->
        val (anna, bob, carla) = friends(scope, "anna", "bob", "carla")
        for (device in listOf(anna, bob, carla)) device.client.moments.setSeenReceipts(true)
        val id = anna.share()
        eventually("da") { bob.sees("anna").size == 1 && carla.sees("anna").size == 1 && anna.own().single().state == MomentState.SHARED }
        for (device in listOf(bob, carla)) device.client.moments.markSeen("anna", id)
        eventually("gesehen") { anna.own().single().seenBy == setOf("bob", "carla") }
        anna.client.setHidden("bob", true)
        assertEquals(listOf("carla"), anna.own().single().recipients)
        assertEquals(setOf("carla"), anna.own().single().seenBy)
        anna.client.deleteHidden()
        assertEquals(listOf("carla"), anna.own().single().recipients)
    }

    @Test
    fun geteiltNenntNurWenEsErreichtHat() = e2e { scope ->
        val (anna, bob, carla) = friends(scope, "anna", "bob", "carla")
        anna.api.duringUpload = { runBlocking { anna.client.setBlocked("bob", true) } }
        anna.share()
        eventually("geteilt") { anna.own().single().state == MomentState.SHARED }
        assertEquals(listOf("carla"), anna.own().single().recipients)
        eventually("carla hat ihn") { carla.sees("anna").size == 1 }
        assertTrue(bob.store.moments().isEmpty())
    }

    @Test
    fun zurueckgestellteUhrVerlaengertNichts() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.share()
        eventually("angekommen") { bob.sees("anna").size == 1 }
        bob.stop(); anna.stop()
        clock.advance(Duration.ofDays(-365))
        assertTrue(bob.sees("anna").isEmpty())
        bob.client.deleteExpired()
        assertTrue(bob.store.moments().isEmpty())
    }

    @Test
    fun loeschenNimmtIhnAllenWeg() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        val id = anna.share()
        eventually("angekommen") { bob.sees("anna").size == 1 && anna.own().single().state == MomentState.SHARED }
        bob.client.moments.load("anna", id)
        anna.client.moments.delete(id)
        eventually("weg") { bob.store.moments().isEmpty() }
        assertTrue(bob.images.names().isEmpty())
        assertTrue(anna.store.moments().isEmpty() && anna.images.names().isEmpty())
        assertEquals(0, files())
    }

    @Test
    fun loeschenWaehrendDesHochladens() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.api.duringUpload = { runBlocking { anna.client.moments.delete(anna.own().single().id) } }
        anna.share()
        eventually("hochgeladen") { anna.api.uploads == 1 }
        pause()
        settled(anna, bob)
        assertEquals(0, files(), "auch auf dem Server ist nichts übrig")
        assertEquals(0, anna.momentsTo("bob").size)
    }

    @Test
    fun werIhnBekommt() = e2e { scope ->
        val (anna, bob, carla, dora) = friends(scope, "anna", "bob", "carla", "dora")
        anna.client.setHidden("carla", true)
        anna.client.setBlocked("dora", true)
        val moments = anna.client.moments
        assertEquals(listOf("bob"), moments.recipients(all))
        assertEquals(listOf("bob"), moments.people().map { it.username })
        assertEquals(listOf("bob"), moments.recipients(MomentAudience(people = listOf("bob", "carla", "dora", "fremd"))))
        anna.share()
        eventually("bob") { bob.sees("anna").size == 1 }
        pause()
        assertTrue(carla.store.moments().isEmpty() && dora.store.moments().isEmpty())
        assertFailsWith<MomentException> { anna.share(MomentAudience(people = listOf("carla"))) }
        assertEquals(all, moments.audience(), "eine misslungene Wahl wird nicht gemerkt")
        assertEquals(1, anna.images.names().size, "und lässt keine Datei liegen")
    }

    @Test
    fun gruppeHeisstNurEigeneKontakte() = e2e { scope ->
        val (anna, bob, carla) = friends(scope, "anna", "bob", "carla")
        val group = anna.client.createGroup("Runde", listOf("bob", "carla"))
        val id = group.removePrefix("#")
        eventually("Gruppe") { bob.group(group) != null && carla.group(group) != null }
        assertEquals(listOf("bob", "carla"), anna.client.moments.recipients(MomentAudience(group = id)))
        assertTrue(bob.client.moments.recipients(MomentAudience(group = id)).none { it == "carla" }, "nur aus der Gruppe bekannt")
    }

    /** Blockiert oder versteckt, während der Moment noch wartet. */
    @Test
    fun werInzwischenBlockiertIstBekommtNichts() = e2e { scope ->
        val (anna, bob, carla) = friends(scope, "anna", "bob", "carla")
        anna.api.duringUpload = { anna.client.setHidden("bob", true) }
        anna.share()
        eventually("carla hat ihn") { carla.sees("anna").size == 1 }
        eventually("geteilt") { anna.own().single().state == MomentState.SHARED }
        assertEquals(0, anna.momentsTo("bob").size)
        val id = anna.own().single().id
        anna.client.moments.delete(id)
        settled(anna, carla)
        assertEquals(0, anna.momentsTo("bob").size, "auch kein Löschauftrag")
        assertTrue(bob.store.moments().isEmpty())
    }

    @Test
    fun versteckenUndBlockierenLoeschtFremdeMomente() = e2e { scope ->
        val (anna, bob, carla) = friends(scope, "anna", "bob", "carla")
        val id = bob.share(); carla.share()
        eventually("beide da") { anna.sees("bob").size == 1 && anna.sees("carla").size == 1 }
        anna.client.moments.load("bob", id)
        anna.client.setHidden("bob", true)
        anna.client.setBlocked("carla", true)
        assertTrue(anna.store.moments().isEmpty() && anna.images.names().isEmpty())
        bob.share()
        settled(bob, anna)
        assertTrue(anna.store.moments().isEmpty(), "Versteckte Chats zeigen keine Momente")
    }

    @Test
    fun vonFremdenKommtNichtsUndKeineAnfrage() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.store.saveContact(anna.store.contact("bob")!!.copy(listed = false))
        bob.share()
        eventually("verschickt") { bob.own().single().state == MomentState.SHARED }
        settled(bob, anna)
        assertTrue(anna.store.moments().isEmpty())
        assertFalse(anna.store.contact("bob")!!.let { it.listed || it.request })
    }

    @Test
    fun alterServerHaeltNachrichtenNichtAuf() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.api.onIncoming = { if (it is ServerFrame.Drained) ServerFrame.Drained(it.pushRegistered, it.slips) else it }
        anna.share()
        eventually("geteilt") { anna.own().single().state == MomentState.SHARED }
        anna.stop()
        anna.share()
        anna.start(scope)
        eventually("bemerkt") { !anna.client.moments.available.value }
        anna.client.sendText("bob", "geht trotzdem")
        eventually("Text ist da") { "geht trotzdem" in bob.texts("anna") }
        assertEquals(1, bob.sees("anna").size)
        assertFailsWith<MomentException> { anna.share() }
        anna.stop()
        anna.api.onIncoming = { it }
        anna.start(scope)
        eventually("jetzt auch der zweite") { bob.sees("anna").size == 2 }
    }

    @Test
    fun gesehenNurWennBeideEsWollen() = e2e { scope ->
        val (anna, bob, carla) = friends(scope, "anna", "bob", "carla")
        val quiet = anna.share()
        anna.client.moments.setSeenReceipts(true)
        bob.client.moments.setSeenReceipts(true)
        val loud = anna.share()
        eventually("beide da") { bob.sees("anna").size == 2 && carla.sees("anna").size == 2 }
        settled(anna, bob, carla)
        val before = bob.momentsTo("anna").size
        for (device in listOf(bob, carla)) for (id in listOf(quiet, loud)) device.client.moments.markSeen("anna", id)
        eventually("bob gemeldet") { anna.own().single { it.id == loud }.seenBy == setOf("bob") }
        settled(anna, bob, carla)
        assertEquals(before + 1, bob.momentsTo("anna").size, "für den ersten Moment verlässt nichts das Handy")
        assertEquals(0, carla.momentsTo("anna").size)
        assertTrue(anna.own().single { it.id == quiet }.seenBy.isEmpty())
    }

    @Test
    fun hoechstensZehnUndHoechstens200Zeichen() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        assertFailsWith<IllegalArgumentException> { anna.share(text = "x".repeat(201)) }
        repeat(10) { anna.share() }
        assertEquals(MomentException.Reason.TOO_MANY, assertFailsWith<MomentException> { anna.share() }.reason)
        eventually("alle da") { bob.sees("anna").size == 10 }
        assertEquals(10, anna.images.names().size)
    }

    @Test
    fun unsinnigeAngabenWerdenVerworfen() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.share()
        eventually("da") { bob.sees("anna").size == 1 }
        val good = anna.own().single().content
        fun change(id: String, text: String = "", blobId: String = good.blobId, age: Long = 0, size: Int = good.size, preview: ByteArray = good.preview) =
            Content.Moment(id, good.action, good.kind, blobId, good.key, good.sha256, size, 4, 3, 0, preview, text, age)
        val bad = listOf(
            change("a", text = "x".repeat(201)), change("b", blobId = "../x"), change("c", age = Long.MAX_VALUE), change("d", size = -1),
            change("e", preview = ByteArray(21_000)), change("", text = "leer"),
        )
        for ((index, moment) in bad.withIndex()) anna.send("bob", "bad$index", Content.Reaction("", null, moment = moment))
        anna.send("bob", "ok", Content.Reaction("", null, moment = change("neu", age = -5)))
        eventually("der gültige") { bob.sees("anna").size == 2 }
        assertEquals(setOf("neu", good.id), bob.sees("anna").map { it.id }.toSet())
        assertTrue(bob.sees("anna").all { it.expiresAt <= clock.millis() + 24 * hour.toMillis() })
    }

    /** Schickt an der App vorbei, was ein verändertes Programm schicken könnte. */
    private fun Device.send(to: String, id: String, content: Content) {
        store.transaction {
            store.saveMessage(de.kumpelfunk.core.store.StoredMessage(id, to, true, content, de.kumpelfunk.core.store.MessageState.WAITING, 1, true))
            store.putOutbox(de.kumpelfunk.core.store.OutboxItem(id, to, null))
        }
        client.retryNow(); client.networkChanged()
    }

    @Test
    fun aufraeumenLaesstMomenteLiegen() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.client.sendText("bob", "hallo")
        val id = anna.share()
        eventually("da") { bob.sees("anna").size == 1 && bob.texts("anna").size == 1 }
        bob.client.moments.load("anna", id)
        for (device in listOf(anna, bob)) {
            device.client.deleteOrphanedFiles()
            assertEquals(1, device.images.names().size)
        }
    }

    @Test
    fun sicherungOhneMomente() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        bob.share(); anna.share()
        eventually("da") { anna.sees("bob").size == 1 && anna.own().single().state == MomentState.SHARED }
        anna.client.moments.load("bob", anna.sees("bob").single().id)
        val file = anna.backup()
        anna.stop()
        val fresh = empty("anna")
        fresh.backups.restore(file.inputStream(), testCode)
        assertTrue(fresh.store.moments().isEmpty())
        assertTrue(fresh.images.names().isEmpty())
    }

    @Test
    fun antwortStehtImEinzelchat() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        bob.client.sendText("anna", "schön!", toMoment = true)
        eventually("da") { anna.received("bob").isNotEmpty() }
        assertTrue((anna.received("bob").single().content as Content.Text).toMoment)
    }

    @Test
    fun kontoLoeschenNimmtAllesMit() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.share()
        eventually("da") { bob.sees("anna").size == 1 && files() == 1 }
        anna.stop()
        anna.client.deleteAccount()
        assertEquals(0, files())
        assertTrue(anna.store.moments().isEmpty() && anna.images.names().isEmpty())
        assertNull(anna.store.username())
    }

    /** Der Versteckte bekommt keinen Löschauftrag und könnte die Datei sonst noch einen Tag lang laden. */
    @Test
    fun ohneNetzGeloeschtVerschwindetSpaeterAuchVomServer() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        val id = anna.share()
        eventually("angekommen") { bob.sees("anna").size == 1 && anna.own().single().state == MomentState.SHARED }
        anna.stop()
        anna.client.setHidden("bob", true)
        anna.api.onDeleteBlob = { throw java.io.IOException("offline") }
        anna.client.moments.delete(id)
        assertEquals(1, files())
        anna.api.onDeleteBlob = {}
        anna.start(scope)
        eventually("auch auf dem Server weg") { files() == 0 }
    }

    @Test
    fun versteckteLoeschenVergisstAuchAuswahlUndAusgeblendete() = e2e { scope ->
        val (anna, _, _) = friends(scope, "anna", "bob", "carla")
        anna.share(MomentAudience(people = listOf("bob", "carla")))
        anna.client.moments.mute("bob", true)
        anna.client.setHidden("bob", true)
        anna.client.deleteHidden()
        assertEquals(listOf("carla"), anna.client.moments.audience().people)
        assertTrue(anna.store.mutedMoments().isEmpty())
    }
}

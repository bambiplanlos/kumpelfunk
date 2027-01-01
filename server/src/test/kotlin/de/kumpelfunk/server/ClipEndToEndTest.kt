package de.kumpelfunk.server

import de.kumpelfunk.core.client.AttachmentUnavailableException
import de.kumpelfunk.core.client.VideoTooLargeException
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.MomentKind
import de.kumpelfunk.core.moments.MomentAudience
import de.kumpelfunk.core.moments.MomentException
import de.kumpelfunk.core.moments.MomentException.Reason
import de.kumpelfunk.core.moments.MomentMedia
import de.kumpelfunk.core.moments.MomentState
import de.kumpelfunk.core.net.ApiRejected
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ServerFrame
import java.time.Duration
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

class ClipEndToEndTest {
    private val day = Duration.ofDays(1)
    private fun film(size: Int = 3_000, millis: Int = 20_000): MomentMedia = MomentMedia(MomentKind.CLIP, mp4("ORT", size), 720, 1280, ByteArray(50) { 7 }, millis)
    private val photo = MomentMedia(MomentKind.PHOTO, ByteArray(500) { it.toByte() }, 40, 30, ByteArray(50) { 7 })

    private fun Device.clips(owner: String) = client.moments.visibleClips().filter { it.owner == owner }
    private fun Device.own() = clips(name)
    private suspend fun Device.clip(audience: MomentAudience = MomentAudience()): String = client.moments.share(film(), "", audience)
    private fun Device.state(id: String) = own().single { it.id == id }.state
    private fun Device.clipFramesTo(to: String) = api.sent.filterIsInstance<ClientFrame.Send>().filter { it.clip && it.to == to }
    private suspend fun pause(millis: Long = 500) = withContext(Dispatchers.Default) { delay(millis) }
    private fun ServerTest.files() = dir.resolve("blobs").toFile().list()!!.size

    private suspend fun ServerTest.friends(scope: CoroutineScope, vararg names: String): List<Device> = people(scope, *names).also { all ->
        settled(*all.toTypedArray())
        eventually("Server kennt Clips") { all.all { it.client.moments.clipsAvailable.value } }
    }

    private suspend fun ServerTest.shared(from: Device, vararg to: Device): String {
        val id = from.clip()
        eventually("alle haben ihn") { to.all { device -> device.clips(from.name).any { it.id == id } } && from.state(id) == MomentState.SHARED }
        return id
    }

    // --- Teilen und Frist ---

    @Test
    fun clipKommtAnUndBleibtSiebenTage() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        val id = shared(anna, bob)
        assertEquals(1, anna.api.uploads)
        assertTrue(anna.clipFramesTo("bob").all { it.quiet && it.moment }, "weckt kein Handy")
        assertTrue(bob.client.moments.visible().isEmpty(), "steht nicht bei den Momenten")
        assertTrue(bob.store.visibleMoments(clock.millis()).isEmpty())
        assertTrue(bob.client.moments.load("anna", id).isNotEmpty())
        // Eine veränderte App könnte darum bitten. Auch dann erfährt niemand etwas.
        bob.client.moments.setSeenReceipts(true)
        bob.store.moment("anna", id)!!.let { bob.store.saveMoment(it.copy(content = with(it.content) { Content.Moment(id, action, kind, blobId, key, sha256, size, width, height, durationMillis, preview, text, asks = true) })) }
        bob.client.moments.markSeen("anna", id)
        assertTrue(bob.store.outbox().isEmpty(), "angesehen wird nie gemeldet")
        settled(anna, bob)
        assertTrue(bob.clipFramesTo("anna").isEmpty())
        clock.advance(day.multipliedBy(6))
        assertEquals(1, bob.clips("anna").size)
        clock.advance(day)
        assertTrue(bob.clips("anna").isEmpty() && anna.own().isEmpty())
        bob.client.deleteExpired(); anna.client.deleteExpired()
        assertTrue(bob.images.names().isEmpty() && anna.images.names().isEmpty())
    }

    @Test
    fun langeOfflineVerlaengertNichts() = e2e { scope ->
        val (anna, bob, carla) = friends(scope, "anna", "bob", "carla")
        bob.stop(); carla.stop()
        anna.clip()
        eventually("verschickt") { anna.store.outbox().isEmpty() }
        clock.advance(day.multipliedBy(6))
        bob.start(scope)
        eventually("nach 6 Tagen noch da") { bob.clips("anna").size == 1 }
        clock.advance(day)
        assertTrue(bob.clips("anna").isEmpty(), "zusammen nie mehr als 7 Tage")
        carla.start(scope)
        eventually("verbunden") { carla.client.moments.clipsAvailable.value }
        pause()
        assertTrue(carla.store.moments().isEmpty())
    }

    @Test
    fun grenzenBeimTeilen() = e2e { scope ->
        val (anna, _) = friends(scope, "anna", "bob")
        suspend fun reason() = assertFailsWith<MomentException> { anna.clip() }.reason
        assertFailsWith<IllegalArgumentException> { anna.client.moments.share(film(millis = 31_001), "", MomentAudience()) }
        assertFailsWith<VideoTooLargeException> { anna.client.moments.share(film(size = 8 * 1024 * 1024 + 1), "", MomentAudience()) }
        repeat(3) { anna.clip() }
        assertEquals(Reason.TOO_MANY_TODAY, reason())
        repeat(10) { anna.client.moments.share(photo, "", MomentAudience()) }
        eventually("alle geteilt") { anna.own().all { it.state == MomentState.SHARED } }
        anna.client.moments.delete(anna.own().first().id)
        anna.clip()
        repeat(6) { clock.advance(day); repeat(3) { anna.clip() } }
        assertEquals(21, anna.own().size)
        clock.advance(Duration.ofHours(23))
        assertEquals(Reason.TOO_MANY, reason())
    }

    @Test
    fun alterServerNimmtMomenteAberKeineClips() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        anna.stop()
        anna.clip()
        anna.api.onIncoming = { if (it is ServerFrame.Drained) ServerFrame.Drained(it.pushRegistered, it.slips, it.moments) else it }
        anna.start(scope)
        eventually("bemerkt") { !anna.client.moments.clipsAvailable.value }
        anna.client.moments.share(photo, "", MomentAudience())
        eventually("Moment geht") { bob.client.moments.visible().size == 1 }
        assertEquals(Reason.UNAVAILABLE, assertFailsWith<MomentException> { anna.clip() }.reason)
        assertTrue(anna.clipFramesTo("bob").isEmpty() && bob.store.moments().none { it.isClip })
    }

    // --- Löschen ---

    @Test
    fun loeschenErreichtAuchWerDreiTageOfflineWar() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        val id = shared(anna, bob)
        bob.client.moments.load("anna", id)
        bob.stop()
        anna.client.moments.delete(id)
        eventually("auf dem Server weg") { files() == 0 }
        clock.advance(day.multipliedBy(3))
        cleanupMoments(db, clock.instant())
        bob.start(scope)
        eventually("bei Bob weg") { bob.store.moments().isEmpty() && bob.images.names().isEmpty() }
    }

    @Test
    fun nachloeschenGibtNichtNachEinemTagAuf() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        val id = shared(anna, bob)
        anna.stop()
        anna.api.onDeleteBlob = { throw java.io.IOException("offline") }
        anna.client.moments.delete(id)
        assertTrue(anna.client.moments.discardsWaiting())
        clock.advance(day.multipliedBy(3))
        anna.api.onDeleteBlob = {}
        anna.start(scope)
        eventually("auf dem Server weg") { files() == 0 }
    }

    // --- Normale Nachrichten gehen vor ---

    @Test
    fun textWartetNichtAufDenUpload() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        val gate = CompletableDeferred<Unit>()
        anna.api.beforeClip = { gate.await() }
        val id = anna.clip()
        eventually("lädt hoch") { anna.api.uploads == 1 }
        anna.client.sendText("bob", "schneller")
        eventually("Text ist da") { "schneller" in bob.texts("anna") }
        assertEquals(MomentState.SHARING, anna.state(id))
        gate.complete(Unit)
        eventually("Clip auch") { bob.clips("anna").size == 1 }
    }

    @Test
    fun vollesClipPostfachHaeltKeinenTextAuf() = e2e(Limits(waitingClipsPerSender = 1)) { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        bob.stop()
        anna.clip()
        eventually("erster liegt beim Server") { anna.store.outbox().isEmpty() }
        anna.clip()
        pause()
        anna.client.sendText("bob", "trotzdem")
        eventually("Text liegt beim Server") { anna.store.outbox().size == 1 }
        bob.start(scope)
        eventually("alles da") { bob.clips("anna").size == 2 && "trotzdem" in bob.texts("anna") }
    }

    @Test
    fun vollerSpeicherMeldetSichUndLaesstBilderDurch() = e2e(Limits(clipBytesTotal = 100)) { scope ->
        val (anna, bob, _) = friends(scope, "anna", "bob", "carla")
        val id = anna.clip()
        eventually("sagt warum") { anna.state(id) == MomentState.NO_ROOM }
        assertTrue(anna.store.outbox().isEmpty())
        assertEquals(1, anna.api.uploads, "nicht je Empfänger")
        anna.client.sendImage("bob", byteArrayOf(5), 1, 1)
        eventually("Bild ist da") { bob.received("anna").size == 1 }
    }

    // --- Blockieren, Verstecken, Umzug ---

    @Test
    fun blockierenNimmtDieClipsNurIhmWeg() = e2e { scope ->
        val (anna, bob, carla) = friends(scope, "anna", "bob", "carla")
        val id = shared(anna, bob, carla)
        bob.client.moments.load("anna", id)
        anna.client.moments.share(photo, "", MomentAudience())
        eventually("Moment da") { bob.client.moments.visible().size == 1 }
        anna.client.setBlocked("bob", true)
        eventually("bei Bob weg") { bob.clips("anna").isEmpty() && bob.store.moments().none { it.isClip } }
        assertEquals(1, bob.client.moments.visible().size, "der Moment bleibt")
        settled(anna, carla)
        assertEquals(1, carla.clips("anna").size)
        assertEquals(1, anna.own().size)
        assertTrue(anna.store.contact("bob")!!.blocked)
    }

    @Test
    fun versteckenLaesstSieErstBlockierenNichtMehr() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        shared(anna, bob)
        anna.client.setHidden("bob", true)
        settled(anna, bob)
        assertEquals(1, bob.clips("anna").size)
        assertTrue(anna.own().single().recipients.isEmpty(), "zeigt nicht, dass es ihn gibt")
        anna.client.setBlocked("bob", true)
        eventually("weg") { bob.clips("anna").isEmpty() }
    }

    @Test
    fun verstecktGeloeschtDannBlockiert() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        val id = shared(anna, bob)
        anna.client.setHidden("bob", true)
        anna.client.moments.delete(id)
        settled(anna, bob)
        assertEquals(1, bob.clips("anna").size, "Versteckte bekommen keinen Löschauftrag")
        anna.client.setBlocked("bob", true)
        eventually("weg") { bob.clips("anna").isEmpty() }
    }

    @Test
    fun ohneNetzGeloeschtUndBlockiert() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        val id = shared(anna, bob)
        bob.stop(); anna.stop()
        anna.client.moments.delete(id)
        anna.client.setBlocked("bob", true)
        anna.start(scope)
        eventually("liegt beim Server") { anna.store.outbox().isEmpty() }
        clock.advance(day.multipliedBy(3))
        cleanupMoments(db, clock.instant())
        bob.start(scope)
        eventually("weg") { bob.clips("anna").isEmpty() && bob.store.moments().isEmpty() }
    }

    @Test
    fun beimHochladenBlockiertKommtNieAn() = e2e { scope ->
        val (anna, bob, carla) = friends(scope, "anna", "bob", "carla")
        val gate = CompletableDeferred<Unit>()
        anna.api.beforeClip = { gate.await() }
        anna.clip()
        eventually("lädt hoch") { anna.api.uploads == 1 }
        anna.client.setBlocked("bob", true)
        anna.client.setBlocked("bob", false)
        gate.complete(Unit)
        eventually("Carla hat ihn") { carla.clips("anna").size == 1 }
        settled(anna, bob, carla)
        assertTrue(bob.store.moments().isEmpty(), "auch nicht nach dem Entsperren")
        val second = anna.clip()
        eventually("der neue kommt") { bob.clips("anna").map { it.id } == listOf(second) }
    }

    @Test
    fun gleichWiederEntsperrtNimmtNurDieAltenWeg() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        shared(anna, bob)
        bob.stop()
        anna.client.setBlocked("bob", true)
        anna.client.setBlocked("bob", false)
        val fresh = anna.clip()
        eventually("alles beim Server") { anna.store.outbox().isEmpty() }
        bob.start(scope)
        eventually("nur der neue") { bob.clips("anna").map { it.id } == listOf(fresh) }
    }

    @Test
    fun ohneClipsUndBeiAnfragenGehtKeinAuftragHinaus() = e2e { scope ->
        val (anna, bob, carla) = friends(scope, "anna", "bob", "carla")
        anna.client.setBlocked("carla", true)
        settled(anna, bob)
        assertTrue(anna.clipFramesTo("carla").isEmpty(), "nie ein Clip geteilt")
        anna.clip()
        anna.store.saveContact(anna.store.contact("bob")!!.copy(request = true))
        eventually("erledigt") { anna.store.outbox().isEmpty() }
        val before = anna.clipFramesTo("bob").size
        anna.client.declineRequest("bob")
        pause()
        assertEquals(before, anna.clipFramesTo("bob").size, "ein Abgelehnter erfährt nichts")
    }

    @Test
    fun auftragMachtNiemandenZurAnfrage() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        shared(anna, bob)
        bob.store.saveContact(bob.store.contact("anna")!!.copy(listed = false))
        anna.client.setBlocked("bob", true)
        eventually("weg") { bob.store.moments().isEmpty() }
        assertFalse(bob.store.contact("anna")!!.let { it.listed || it.request })
    }

    @Test
    fun umzugRaeumtUeberallAuf() = e2e { scope ->
        val (anna, bob, carla) = friends(scope, "anna", "bob", "carla")
        anna.client.sendText("bob", "hallo")
        eventually("Text da") { "hallo" in bob.texts("anna") }
        anna.client.setHidden("carla", false)
        val file = anna.backup()
        shared(anna, bob, carla)
        anna.client.setHidden("carla", true)
        anna.stop()
        val phone = empty("anna")
        phone.backups.restore(file.inputStream(), testCode)
        assertTrue(phone.client.restoreAccount())
        assertEquals(0, files(), "die Datei löscht der Server beim Umzug")
        phone.start(scope)
        eventually("bei allen weg") { bob.clips("anna").isEmpty() && carla.clips("anna").isEmpty() }
    }

    @Test
    fun wartenderRueckzugUeberlebtDenUmzug() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        shared(anna, bob)
        bob.stop()
        anna.client.setBlocked("bob", true)
        eventually("liegt beim Server") { anna.store.outbox().isEmpty() }
        val file = anna.backup()
        anna.stop()
        empty("anna").let { it.backups.restore(file.inputStream(), testCode); assertTrue(it.client.restoreAccount()) }
        bob.start(scope)
        eventually("weg") { bob.clips("anna").isEmpty() }
    }

    @Test
    fun kontoLoeschenNimmtDieDateienMit() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        shared(anna, bob)
        anna.stop()
        anna.client.deleteAccount()
        assertEquals(0, files())
    }

    // --- Laden und Platz ---

    @Test
    fun vorladenHaeltDenGezeigtenNichtAuf() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        val first = shared(anna, bob)
        val second = shared(anna, bob)
        val blob = bob.clips("anna").single { it.id == first }.content.blobId
        val gate = CompletableDeferred<Unit>()
        bob.api.beforeDownload = { if (it == blob) gate.await() }
        val ahead = listOf(1, 2).map { scope.async(Dispatchers.Default) { bob.client.moments.load("anna", first) } }
        eventually("hängt") { blob in bob.api.downloads }
        assertTrue(bob.client.moments.load("anna", second).isNotEmpty())
        gate.complete(Unit)
        ahead.forEach { assertTrue(it.await().isNotEmpty()) }
        assertEquals(1, bob.api.downloads.count { it == blob }, "zweimal gefragt, einmal geladen")
    }

    @Test
    fun aeltesteAngeseheneMachenPlatz() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        val ids = List(3) { shared(anna, bob).also { clock.advance(Duration.ofMinutes(1)) } }
        val data = ids.map { bob.client.moments.load("anna", it) }
        bob.client.moments.markSeen("anna", ids[0]); bob.client.moments.markSeen("anna", ids[1])
        bob.client.moments.trimClips(data[1].size + data[2].size.toLong())
        assertEquals(2, bob.images.names().size)
        bob.client.moments.trimClips(0)
        assertEquals(1, bob.images.names().size, "nicht angesehene bleiben")
        val before = bob.api.downloads.size
        assertContentEquals(data[0], bob.client.moments.load("anna", ids[0]))
        assertEquals(before + 1, bob.api.downloads.size)
        anna.client.moments.trimClips(0)
        assertEquals(3, anna.images.names().size, "eigene bleiben")
    }

    @Test
    fun derGezeigteBleibtBeimPlatzmachen() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        val ids = List(2) { shared(anna, bob).also { clock.advance(Duration.ofMinutes(1)) } }
        for (id in ids) { bob.client.moments.load("anna", id); bob.client.moments.markSeen("anna", id) }
        bob.client.moments.trimClips(0, keep = "anna" to ids[0])
        assertEquals(listOf(true, false), ids.map { bob.client.moments.isLoaded("anna", it) })
    }

    /** Die Größe steht auf dem Bildschirm, bevor jemand mobil lädt. Eine veränderte App könnte dort lügen. */
    @Test
    fun falscheGroesseWirdNichtAngenommen() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        val id = shared(anna, bob)
        val real = bob.store.moment("anna", id)!!
        for (size in listOf(10, real.content.size - 1, real.content.size + 1)) {
            bob.store.saveMoment(real.copy(content = with(real.content) { Content.Moment(id, action, kind, blobId, key, sha256, size, width, height, durationMillis, preview, text) }))
            assertFailsWith<AttachmentUnavailableException> { bob.client.moments.load("anna", id) }
            assertTrue(bob.images.names().isEmpty())
        }
    }

    @Test
    fun abgebrochenesTeilenGehtNichtHinaus() = e2e { scope ->
        val (anna, _) = friends(scope, "anna", "bob")
        withContext(Dispatchers.Default) {
            launch {
                coroutineContext.cancel()
                anna.clip()
            }.join()
        }
        assertTrue(anna.own().isEmpty() && anna.store.outbox().isEmpty() && anna.images.names().isEmpty())
    }

    @Test
    fun verstellteUhrVerhindertDenRueckzugNicht() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        val first = shared(anna, bob)
        clock.advance(day.multipliedBy(-10))
        anna.clip()
        eventually("verschickt") { anna.store.outbox().isEmpty() }
        clock.advance(day.multipliedBy(10))
        assertTrue(bob.clips("anna").any { it.id == first })
        anna.client.setBlocked("bob", true)
        eventually("weg") { bob.clips("anna").isEmpty() }
    }

    @Test
    fun bittetDerServerUmGeduldWartenAlle() = e2e { scope ->
        val (anna, _) = friends(scope, "anna", "bob")
        anna.api.beforeClip = { throw ApiRejected(429, "") }
        anna.client.moments.share(film(3_000), "", MomentAudience())
        clock.advance(Duration.ofSeconds(1))
        anna.client.moments.share(film(3_100), "", MomentAudience())
        eventually("mehrere Versuche") { anna.api.clipSizes.size >= 4 }
        assertEquals(1, anna.api.clipSizes.distinct().size, "der zweite wartet hinter dem ersten")
        anna.api.beforeClip = {}
        eventually("beide oben") { anna.own().all { it.state == MomentState.SHARED } }
    }

    @Test
    fun antwortNenntDenClip() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        bob.client.sendText("anna", "stark", toClip = true)
        eventually("da") { anna.received("bob").isNotEmpty() }
        assertTrue((anna.received("bob").single().content as Content.Text).toClip)
    }

    @Test
    fun clipsStehenNieInDerSicherung() = e2e { scope ->
        val (anna, bob) = friends(scope, "anna", "bob")
        shared(anna, bob)
        val fresh = empty("anna")
        fresh.backups.restore(anna.backup().inputStream(), testCode)
        assertTrue(fresh.store.moments().isEmpty() && fresh.images.names().isEmpty())
    }
}

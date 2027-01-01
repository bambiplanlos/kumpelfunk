package de.kumpelfunk.server

import de.kumpelfunk.core.client.AttachmentUnavailableException
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import java.io.IOException
import java.time.Duration
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

class OnceEndToEndTest {
    private val photo = ByteArray(2_000) { (it % 7).toByte() }
    private val limit = Duration.ofDays(14)

    private fun Device.once(chat: String) = store.messages(chat).filter { it.content is Content.Once }
    private val StoredMessage.once get() = content as Content.Once
    private fun Device.files() = images.names()
    private fun blobs(test: ServerTest) = test.count("blobs")
    private suspend fun pause(millis: Long = 500) = withContext(Dispatchers.Default) { delay(millis) }

    private suspend fun ServerTest.pair(scope: CoroutineScope): Pair<Device, Device> = people(scope, "anna", "bob").let { it[0] to it[1] }

    private suspend fun ServerTest.trio(scope: CoroutineScope): Pair<List<Device>, String> {
        val all = people(scope, "anna", "bob", "uwe")
        val chat = all[0].client.createGroup("Runde", listOf("bob", "uwe"))
        eventually("Gruppe") { all.all { it.group(chat) != null } }
        return all to chat
    }

    /** Anna hat Bob ein Foto geschickt, und es liegt verschlossen bei ihm. */
    private suspend fun ServerTest.delivered(scope: CoroutineScope): Triple<Device, Device, StoredMessage> {
        val (anna, bob) = pair(scope)
        anna.client.sendOncePhoto("bob", photo, 3, 4)
        eventually("liegt da") { bob.files().size == 1 && blobs(this) == 0 }
        return Triple(anna, bob, bob.once("anna").single())
    }

    // --- Senden und Holen ---

    @Test
    fun fotoKommtVerschlossenAnUndVerschwindetBeimAbsender() = e2e { scope ->
        val (anna, bob, message) = delivered(scope)
        assertEquals(listOf<Any?>(3, 4, 0, false), message.once.run { listOf<Any?>(width, height, durationMillis, gone) })
        val stored = bob.images.read(bob.files().single())!!
        assertFalse(stored.contentEquals(photo))
        assertFalse(String(stored, Charsets.ISO_8859_1).contains(String(photo.copyOf(50), Charsets.ISO_8859_1)))
        eventually("beim Absender weg") { anna.files().isEmpty() && anna.once("bob").single().once.gone }
        assertEquals(0, anna.once("bob").single().once.key.size)
        // Nichts davon steht später noch in dem, was er gespeichert hat.
        assertFailsWith<AttachmentUnavailableException> { anna.client.loadAttachment(anna.once("bob").single()) }
    }

    @Test
    fun videoWartetAufDenChatUndVerliertVersteckteAngaben() = e2e { scope ->
        val (anna, bob) = pair(scope)
        anna.client.sendOnceVideo("bob", mp4("GEHEIMER ORT", 1_000), 720, 1280, 61_000)
        eventually("Kachel") { bob.once("anna").size == 1 }
        pause()
        assertTrue(bob.files().isEmpty())
        assertEquals(1, blobs(this))
        val message = bob.once("anna").single()
        bob.client.fetchOnce(message)
        assertEquals(0, blobs(this))
        val plain = bob.client.openOnce(message)!!
        assertFalse(String(plain, Charsets.ISO_8859_1).contains("GEHEIM"))
        assertTrue(String(plain, Charsets.ISO_8859_1).contains("moov"))
    }

    @Test
    fun vonAnfragenWirdNichtsGeholt() = e2e { scope ->
        val (anna, _) = pair(scope)
        val uwe = device("uwe").start(scope)
        uwe.client.addContact("anna")
        uwe.client.sendOncePhoto("anna", photo, 1, 1)
        eventually("Anfrage") { anna.once("uwe").size == 1 }
        pause()
        assertTrue(anna.api.downloads.isEmpty() && anna.files().isEmpty())
    }

    @Test
    fun inDerGruppeBleibtEsBisNiemandMehrWartet() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        settled(anna, bob, uwe)
        uwe.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke("uwe")
        val newUwe = device("uwe").start(scope)
        newUwe.client.addContact("anna")
        newUwe.client.sendText("anna", "neu")
        eventually("Warnung") { anna.store.contact("uwe")!!.pendingIdentityKey != null }
        val id = anna.client.sendOncePhoto(chat, photo, 1, 1)
        fun state(member: String) = anna.store.deliveries(chat, id).single { it.member == member }.state
        eventually("bob hat es") { state("bob") == MessageState.DELIVERED && bob.files().size == 1 }
        assertEquals(1, anna.files().size)
        assertFalse(anna.once(chat).single().once.gone)
        assertTrue(anna.client.confirmNewKey("uwe"))
        assertTrue(anna.client.verify("uwe", newUwe.store.identityKeyPair.publicKey.serialize()))
        eventually("uwe auch") { state("uwe") == MessageState.DELIVERED }
        eventually("weg") { anna.files().isEmpty() && anna.once(chat).single().once.gone }
        // Die Datei auf dem Server gehört allen, die sie noch nicht geholt haben.
        assertEquals(1, blobs(this))
    }

    @Test
    fun nachVierzehnTagenGehtNichtsMehrHinaus() = e2e { scope ->
        val (anna, bob) = pair(scope)
        settled(anna, bob)
        bob.stop()
        Accounts(db, clock, NameHash.load(dir)).revoke("bob")
        val newBob = device("bob").start(scope)
        newBob.client.addContact("anna")
        newBob.client.sendText("anna", "neu")
        eventually("Warnung") { anna.store.contact("bob")!!.pendingIdentityKey != null }
        anna.client.sendOncePhoto("bob", photo, 1, 1)
        eventually("hängt") { anna.once("bob").single().state == MessageState.BLOCKED_KEY_CHANGE }
        clock.advance(limit.minusMinutes(1)); anna.client.deleteExpired()
        assertEquals(1, anna.files().size)
        clock.advance(Duration.ofMinutes(2)); anna.client.deleteExpired()
        assertTrue(anna.files().isEmpty())
        assertEquals(listOf(MessageState.NOT_DELIVERED to true), anna.once("bob").map { it.state to it.once.gone })
        assertTrue(anna.store.outbox().none { it.messageId == anna.once("bob").single().id })
        // Ohne Datei geht auch kein zweiter Versuch.
        anna.client.resend(anna.once("bob").single().id)
        assertEquals(MessageState.NOT_DELIVERED, anna.once("bob").single().state)
    }

    @Test
    fun alleinInDerGruppeBleibtNichtsLiegen() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        for (other in listOf(bob, uwe)) other.client.leaveGroup(chat.substring(1))
        eventually("allein") { anna.group(chat)!!.members == listOf("anna") }
        anna.client.sendOncePhoto(chat, photo, 1, 1)
        assertTrue(anna.files().isEmpty())
        assertTrue(anna.once(chat).single().once.gone)
    }

    @Test
    fun fuerAlleLoeschenEntferntAuchDieServerdatei() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob, uwe) = all
        anna.client.sendOncePhoto(chat, photo, 1, 1)
        eventually("da") { bob.files().size == 1 && uwe.files().size == 1 }
        eventually("beim Absender weg") { anna.once(chat).single().once.gone }
        assertEquals(1, blobs(this))
        anna.client.deleteForEveryone(anna.once(chat).single())
        eventually("überall weg") { listOf(bob, uwe).all { it.files().isEmpty() && it.store.messages(chat).any { m -> m.content == Content.Deleted } } }
        assertEquals(0, blobs(this))
        // Der Platzhalter ist ein gewöhnlicher, die Frist fürs Ungeöffnete gilt für ihn nicht mehr.
        assertTrue(all.all { device -> device.store.messages(chat).single { it.content == Content.Deleted }.expiresAt == null })
    }

    @Test
    fun selbstloeschenRaeumtAuchBeimAbsender() = e2e { scope ->
        val (anna, bob) = pair(scope)
        anna.client.setTimer("bob", 60)
        anna.client.sendOncePhoto("bob", photo, 1, 1)
        eventually("liegt da") { bob.files().size == 1 }
        eventually("Zeit läuft") { anna.once("bob").single().expiresAt == clock.millis() + 60_000 }
        clock.advance(Duration.ofSeconds(61)); anna.client.deleteExpired(); bob.client.markRead("anna"); bob.client.deleteExpired()
        assertTrue(anna.once("bob").isEmpty())
        // Beim Empfänger läuft sie erst ab dem Öffnen.
        assertEquals(1, bob.once("anna").size)
    }

    @Test
    fun fremdeAngabenZurFristGeltenNicht() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob) = all
        anna.forge("bob", chat.substring(1), "f1", Content.Once("b", ByteArray(32), ByteArray(32), 1, 1, 1, gone = true, until = 5))
        anna.client.sendText(chat, "danach")
        eventually("danach") { bob.groupTexts(chat).any { it.second == "danach" } }
        val message = bob.once(chat).single()
        assertFalse(message.once.gone)
        assertEquals(clock.millis() + limit.toMillis(), message.expiresAt)
    }

    // --- Öffnen ---

    @Test
    fun oeffnenGehtEinmalUndOhneServer() = e2e { scope ->
        val (anna, bob, message) = delivered(scope)
        settled(anna, bob)
        bob.api.offline = true
        val sent = bob.api.sent.size
        val asked = bob.api.downloads.size
        assertContentEquals(photo, bob.client.openOnce(message))
        assertTrue(bob.files().isEmpty())
        val now = bob.once("anna").single()
        assertEquals(listOf<Any?>(true, 0, "", null, true), listOf<Any?>(now.once.gone, now.once.key.size, now.once.blobId, now.expiresAt, now.read))
        assertNull(bob.client.openOnce(message))
        pause(300)
        assertEquals(sent to asked, bob.api.sent.size to bob.api.downloads.size)
        clock.advance(limit.plusDays(1)); bob.client.deleteExpired()
        assertEquals(1, bob.once("anna").size)
    }

    @Test
    fun zweiGleichzeitigeOeffnenNurEinmal() = e2e { scope ->
        val (_, bob, message) = delivered(scope)
        val got = withContext(Dispatchers.Default) { List(8) { async { bob.client.openOnce(message) } }.awaitAll() }
        assertEquals(1, got.count { it != null })
    }

    @Test
    fun nichtMehrZuSehenVerbrauchtNichts() = e2e { scope ->
        val (_, bob, message) = delivered(scope)
        assertNull(bob.client.openOnce(message) { false })
        assertEquals(1, bob.files().size)
        assertContentEquals(photo, bob.client.openOnce(message))
    }

    @Test
    fun gewoehnlichesLadenGibtEsNichtHer() = e2e { scope ->
        val (_, bob, message) = delivered(scope)
        assertFailsWith<AttachmentUnavailableException> { bob.client.loadAttachment(message) }
        assertEquals(1, bob.files().size)
    }

    @Test
    fun selbstloeschenLaeuftErstAbDemOeffnen() = e2e { scope ->
        val (anna, bob) = pair(scope)
        anna.client.setTimer("bob", 60)
        anna.client.sendOncePhoto("bob", photo, 1, 1)
        eventually("liegt da") { bob.files().size == 1 }
        bob.client.markRead("anna")
        assertEquals(clock.millis() + limit.toMillis(), bob.once("anna").single().expiresAt)
        clock.advance(Duration.ofHours(1))
        assertNotNull(bob.client.openOnce(bob.once("anna").single()))
        assertEquals(clock.millis() + 60_000, bob.once("anna").single().expiresAt)
    }

    @Test
    fun ungeoeffnetVerschwindetNachVierzehnTagen() = e2e { scope ->
        val (_, bob, message) = delivered(scope)
        bob.client.markRead("anna")
        clock.advance(limit)
        assertNull(bob.client.openOnce(message))
        bob.client.deleteExpired()
        assertTrue(bob.once("anna").isEmpty() && bob.files().isEmpty())
    }

    /** Nicht Geholtes verschwindet auch auf dem Server, sobald das Handy verbunden ist. */
    @Test
    fun nieGeholtesWirdAuchAufDemServerGeloescht() = e2e { scope ->
        val (anna, bob) = pair(scope)
        suspend fun video() {
            anna.client.sendOnceVideo("bob", mp4("x", 1_000), 1, 1, 1_000)
            eventually("Kachel") { bob.once("anna").size == 1 && blobs(this) == 1 }
        }
        video(); bob.client.delete(bob.once("anna").single())
        eventually("einzeln") { blobs(this) == 0 }
        video(); bob.client.deleteChat("anna")
        eventually("Chat") { blobs(this) == 0 }
        video(); clock.advance(limit); bob.client.deleteExpired()
        eventually("abgelaufen") { blobs(this) == 0 }
        video(); bob.store.saveContact(bob.store.contact("anna")!!.copy(hidden = true)); bob.client.deleteHidden()
        eventually("versteckt") { blobs(this) == 0 }
    }

    /** Offline gelöscht: Der Auftrag wartet auf das nächste Netz, auch über einen Neustart der App. */
    @Test
    fun loeschenAufDemServerWartetAufsNetz() = e2e { scope ->
        val (anna, bob) = pair(scope)
        anna.client.sendOnceVideo("bob", mp4("x", 1_000), 1, 1, 1_000)
        eventually("Kachel") { bob.once("anna").size == 1 }
        bob.reopen()
        bob.client.deleteChat("anna")
        assertEquals(1, blobs(this))
        bob.start(scope)
        eventually("nachgeholt") { blobs(this) == 0 }
    }

    @Test
    fun inDerGruppeLoeschtNiemandDieDateiDerAnderen() = e2e { scope ->
        val (all, chat) = trio(scope)
        val (anna, bob) = all
        anna.client.sendOnceVideo(chat, mp4("x", 1_000), 1, 1, 1_000)
        eventually("Kachel") { bob.once(chat).size == 1 }
        val message = bob.once(chat).single()
        bob.client.fetchOnce(message)
        assertNotNull(bob.client.openOnce(message))
        bob.client.delete(bob.once(chat).single())
        pause()
        assertEquals(1, blobs(this))
    }

    @Test
    fun zurueckgehaltenesVerfaelltAbDemEmpfang() = e2e { scope ->
        val (anna, bob) = pair(scope)
        val uwe = device("uwe").start(scope)
        uwe.client.addContact("anna"); uwe.client.addContact("bob")
        bob.client.sendText("anna", "hallo")
        eventually("hallo") { "hallo" in anna.texts("bob") }
        val chat = uwe.client.createGroup("Runde", listOf("anna", "bob"))
        eventually("eingeladen") { anna.group(chat) != null }
        uwe.client.sendOncePhoto(chat, photo, 1, 1)
        uwe.client.sendOncePhoto(chat, photo, 2, 2)
        settled(anna, uwe)
        val start = clock.millis()
        clock.advance(Duration.ofDays(10))
        anna.client.acceptGroup(chat.substring(1))
        assertEquals(List(2) { start + limit.toMillis() }, anna.once(chat).map { it.expiresAt })
        clock.advance(Duration.ofDays(4)); anna.client.deleteExpired()
        assertTrue(anna.once(chat).isEmpty())
    }

    /** Was niemand annimmt, soll samt Schlüssel verschwinden. */
    @Test
    fun auchWartendesVerschwindet() = e2e { scope ->
        val (anna, bob) = pair(scope)
        val uwe = device("uwe").start(scope)
        uwe.client.addContact("anna"); uwe.client.addContact("bob")
        bob.client.sendText("anna", "hallo")
        eventually("hallo") { "hallo" in anna.texts("bob") }
        val chat = uwe.client.createGroup("Runde", listOf("anna", "bob"))
        eventually("eingeladen") { anna.group(chat) != null }
        uwe.client.sendOncePhoto(chat, photo, 1, 1)
        settled(anna, uwe)
        fun held() = anna.store.messages("?" + chat.substring(1))
        assertEquals(1, held().size)
        clock.advance(limit); anna.client.deleteExpired()
        assertTrue(held().isEmpty())
    }

    @Test
    fun waehrendDesLadensGeloeschtZeigtNichts() = e2e { scope ->
        val (anna, bob) = pair(scope)
        anna.client.sendOnceVideo("bob", mp4("x", 1_000), 1, 1, 1_000)
        eventually("Kachel") { bob.once("anna").size == 1 }
        val message = bob.once("anna").single()
        bob.api.downloadDelay = 800
        val loading = scope.async(Dispatchers.IO) { runCatching { bob.client.fetchOnce(message) } }
        pause(200)
        bob.client.delete(message)
        assertTrue(loading.await().exceptionOrNull() is AttachmentUnavailableException)
        assertTrue(bob.files().isEmpty())
        assertNull(bob.client.openOnce(message))
        eventually("auch dort weg") { blobs(this) == 0 }
    }

    // --- Wenn etwas dazwischenkommt ---

    /** Ohne Netz und ohne dass die App vorher aufräumen konnte. */
    @Test
    fun dieFristGiltAuchBeimSendenSelbst() = e2e { scope ->
        val (anna, bob) = pair(scope)
        settled(anna, bob)
        anna.stop()
        anna.client.sendOncePhoto("bob", photo, 1, 1)
        clock.advance(limit.plusHours(1))
        anna.start(scope)
        eventually("aufgegeben") { anna.once("bob").single().let { it.state == MessageState.NOT_DELIVERED && it.once.gone } }
        pause()
        assertTrue(bob.once("anna").isEmpty())
        assertTrue(anna.files().isEmpty())
        assertEquals(0, blobs(this))
    }

    @Test
    fun beimHochladenAbgelaufenKommtNichtZurueck() = e2e { scope ->
        val (all, chat) = trio(scope)
        val anna = all[0]
        anna.api.duringUpload = {
            anna.api.duringUpload = {}
            clock.advance(limit.plusHours(1))
            anna.client.deleteExpired()
        }
        anna.client.sendOncePhoto(chat, photo, 1, 1)
        eventually("aufgegeben") { anna.once(chat).single().state == MessageState.NOT_DELIVERED }
        pause()
        val left = anna.once(chat).single()
        assertEquals(MessageState.NOT_DELIVERED, left.state)
        assertTrue(left.once.gone && left.once.key.isEmpty())
        assertEquals(0, blobs(this))
        assertTrue(all.drop(1).all { it.once(chat).isEmpty() })
    }

    /** Gleich nach dem Holen reißt das Netz ab. Dann räumt die nächste Verbindung den Server auf. */
    @Test
    fun derServerWirdSpaeterAufgeraeumt() = e2e { scope ->
        val (anna, bob) = pair(scope)
        var broken = true
        bob.api.onDeleteBlob = { if (broken) throw IOException("offline") }
        anna.client.sendOncePhoto("bob", photo, 1, 1)
        eventually("liegt da") { bob.files().size == 1 }
        pause()
        assertEquals(1, blobs(this))
        assertNotNull(bob.client.openOnce(bob.once("anna").single()))
        assertTrue(bob.client.discardsWaiting())
        broken = false
        bob.stop(); bob.start(scope)
        eventually("aufgeräumt") { blobs(this) == 0 && !bob.client.discardsWaiting() }
    }

    /** Endet die App genau beim Öffnen, ist es entweder noch ganz da oder schon vermerkt. */
    @Test
    fun dieDateiGehtErstWennDasOeffnenVermerktIst() = e2e { scope ->
        val (_, bob, message) = delivered(scope)
        var there = -1
        bob.afterTransaction = { there = bob.files().size }
        assertContentEquals(photo, bob.client.openOnce(message))
        assertEquals(1, there)
        assertTrue(bob.files().isEmpty())
    }
}

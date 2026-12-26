package de.kumpelfunk.core.status

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.wire.ClientFrame
import java.time.Clock
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.junit.jupiter.api.Test

class StatusSharingTest {
    private val store = InMemoryKumpelfunkStore()
    private val sharing = StatusSharing(store, Clock.systemUTC(), { 0 }, 1_000, { it.pendingIdentityKey == null }) { _, _ -> }
    private val old = byteArrayOf(1)
    private val new = byteArrayOf(2)
    private fun key(value: Int) = Content.StatusKey(ByteArray(32) { value.toByte() })

    @Test
    fun abspracheGiltNurUnterDemBestaetigtenSchluessel() {
        store.saveStatusSharing(true)
        store.saveContact(Contact("bob", identityKey = old))
        sharing.receiveKey("bob", key(1), old)
        assertContentEquals(key(1).key, store.statusKeys("bob")?.theirs)

        // Zwischen Lesen und Verarbeiten wurde ein neuer Schlüssel bestätigt.
        store.saveContact(Contact("bob", identityKey = new))
        sharing.receiveKey("bob", key(2), old)
        sharing.receiveKey("bob", Content.StatusKey(), old)
        assertContentEquals(key(1).key, store.statusKeys("bob")?.theirs)
        sharing.receiveKey("bob", key(3), new)
        assertContentEquals(key(3).key, store.statusKeys("bob")?.theirs)

        // Ungeklärt zählt keiner von beiden.
        store.saveContact(Contact("bob", identityKey = new, pendingIdentityKey = old))
        for (key in listOf(old, new)) sharing.receiveKey("bob", Content.StatusKey(), key)
        assertContentEquals(key(3).key, store.statusKeys("bob")?.theirs)
    }

    /** Am Client vorbei versteckt: Die Schlüssel sind noch da, neue Zettel zählen trotzdem nicht. */
    @Test
    fun zettelEinesVerstecktenKontaktsWirdVerworfen() {
        store.saveAccount("anna", "a")
        store.saveStatusSharing(true)
        for (name in listOf("bob", "uwe")) {
            store.saveContact(Contact(name, identityKey = old))
            store.saveStatusKeys(StatusKeys(name, key(1).key, 0, key(2).key, 0, null))
        }
        fun slip(from: String, number: Long) =
            sharing.receiveSlip(from, StatusSlip(StatusKind.ONLINE, number, 0).seal(key(2).key!!, from, "anna"), 0)
        store.setHidden("bob", true)
        for (name in listOf("bob", "uwe")) slip(name, 1)
        assertEquals(setOf("uwe"), sharing.statuses.value.keys)
        assertContentEquals(key(2).key, store.statusKeys("bob")?.theirs)
        assertEquals(0L, store.statusKeys("bob")?.theirNumber)

        // Gegenprobe: Nur das Verstecken stand im Weg.
        store.setHidden("bob", false)
        slip("bob", 1)
        assertEquals(setOf("bob", "uwe"), sharing.statuses.value.keys)
    }

    private fun own(id: String, chat: String) = StoredMessage(id, chat, true, Content.Text("hallo"), MessageState.SENT, 1, true)

    @Test
    fun einUnlesbarerEintragHaeltDieAnderenNichtAuf() {
        val broken = object : InMemoryKumpelfunkStore() {
            var on = false
            var stuck = false
            override fun deleteMessages(chat: String) = if (stuck && chat.endsWith("anna")) error("unlesbar") else super.deleteMessages(chat)
            override fun hasOutgoing(chat: String) = if (on && chat.endsWith("bob")) error("unlesbar") else super.hasOutgoing(chat)
            override fun hasContacted(chat: String) = if (on && chat.endsWith("bob")) error("unlesbar") else super.hasContacted(chat)
            override fun messages(chat: String): List<StoredMessage> = error("liest den ganzen Chat")
        }
        val offered = mutableListOf<String>()
        val sharing = StatusSharing(broken, Clock.systemUTC(), { 0 }, 1_000, { !it.blocked }) { to, _ -> offered += to }
        for (name in listOf("anna", "bob", "uwe")) {
            broken.saveContact(Contact(name, identityKey = old))
            broken.saveMessage(own("1", name))
        }
        broken.saveStatusSharing(true)
        broken.on = true
        sharing.settle()
        assertEquals(listOf("anna", "uwe"), offered)

        // Auch das Entziehen kommt bei den anderen an.
        broken.on = false
        sharing.settle()
        assertEquals(listOf("anna", "uwe", "bob"), offered)
        for (name in listOf("anna", "bob", "uwe")) broken.saveContact(broken.contact(name)!!.copy(blocked = true))
        broken.stuck = true
        sharing.settle()
        assertEquals(listOf("anna"), broken.allStatusKeys().map { it.username })
        broken.stuck = false
        sharing.settle()
        assertTrue(broken.allStatusKeys().isEmpty())
    }

    /** Liest alle Kontakte, deshalb nur mit Anlass. Was dabei scheitert, ist beim nächsten Mal wieder dran. */
    @Test
    fun prueftAlleKontakteNurMitAnlass() {
        var rounds = 0
        var fail = false
        val store = object : InMemoryKumpelfunkStore() {
            override fun contacts(): List<Contact> { rounds++; return super.contacts() }
            override fun hasContacted(chat: String) = if (fail && chat == "bob") error("kurz gestört") else super.hasContacted(chat)
        }
        for (name in listOf("anna", "bob")) { store.saveContact(Contact(name, identityKey = old)); store.saveMessage(own("1", name)) }
        store.saveStatusSharing(true)
        val sent = mutableListOf<Pair<String, Content.StatusKey>>()
        val sharing = sharing(store, sent)
        fail = true
        // Der erste Durchgang nach dem Start braucht keinen Anlass.
        sharing.settleIfDue()
        assertEquals(listOf("anna"), sent.map { it.first })
        fail = false
        sharing.settleIfDue()
        assertEquals(listOf("anna", "bob"), sent.map { it.first })
        assertEquals(2, rounds)

        // Wer schon einen Schlüssel hat oder keinen bekommen darf, ist kein Anlass.
        sharing.wrote("bob")
        store.saveContact(Contact("uwe", identityKey = old, hidden = true)); store.saveMessage(own("1", "uwe"))
        sharing.wrote("uwe")
        repeat(3) { sharing.settleIfDue() }
        assertEquals(2, rounds)

        store.saveContact(Contact("eve", identityKey = old)); store.saveMessage(own("1", "eve"))
        sharing.wrote("eve")
        sharing.settleIfDue()
        assertEquals("eve", sent.last().first)
        // Ohne Schlüssel, zum Beispiel nach einem unlesbaren Eintrag, folgt ein neues Angebot.
        sharing.revoke("bob")
        sharing.settleIfDue()
        assertEquals("bob", sent.last().first)
        sharing.unsettled()
        sharing.settleIfDue()
        assertEquals(5 to 4, rounds to sent.size)
    }

    /** Registrieren und Wiederherstellen räumen die alten Schlüssel weg, auch wenn sie sich nicht mehr lesen lassen. */
    @Test
    fun unlesbareEintraegeHaltenEinNeuesKontoNichtAuf() {
        val store = object : InMemoryKumpelfunkStore() {
            override fun statusKeys(username: String): StatusKeys? = error("unlesbar")
            override fun allStatusKeys(): List<StatusKeys> = error("unlesbar")
        }
        store.saveStatusKeys(StatusKeys("bob", null, 0, null, 0, "konto"))
        store.resetLocalKeys(IdentityKeyPair.generate(), 1, ECKeyPair.generate())
        assertTrue(store.statusNames().isEmpty())
    }

    private fun sharing(store: InMemoryKumpelfunkStore, sent: MutableList<Pair<String, Content.StatusKey>>) =
        StatusSharing(store, Clock.systemUTC(), { 0 }, 1_000, { !it.blocked }) { to, key -> sent += to to key }

    @Test
    fun einVoruebergehenderLesefehlerKostetKeinenEintrag() {
        var fail = 0
        val store = object : InMemoryKumpelfunkStore() {
            override fun statusKeys(username: String) = if (fail-- > 0) error("kurz gestört") else super.statusKeys(username)
        }
        store.saveContact(Contact("bob", identityKey = old, blocked = false))
        store.saveStatusSharing(true)
        store.saveStatusKeys(StatusKeys("bob", ByteArray(32) { 1 }, 3, ByteArray(32) { 2 }, 4, null))
        fail = 1
        sharing(store, mutableListOf()).settle()
        val kept = store.statusKeys("bob")!!
        assertContentEquals(ByteArray(32) { 1 }, kept.own)
        assertContentEquals(ByteArray(32) { 2 }, kept.theirs)
    }

    @Test
    fun abbruchGehtBeimPruefenDerRuecknahmeWeiter() {
        val store = object : InMemoryKumpelfunkStore() {
            override fun statusKeys(username: String): StatusKeys? = throw CancellationException("abgebrochen")
        }
        store.saveContact(Contact("bob", identityKey = old))
        assertFailsWith<CancellationException> { sharing(store, mutableListOf()).stillValid("bob", Content.StatusKey()) }
    }

    /** Ob der Kontakt je einen Schlüssel hatte, ist bei kaputtem Eintrag unbekannt, also bekommt er die Absage. */
    @Test
    fun ausschaltenSagtAuchBeiUnlesbaremEintragAb() {
        val broken = mutableSetOf("anna", "bob", "uwe", "eve")
        val store = object : InMemoryKumpelfunkStore() {
            override fun statusKeys(username: String) = if (username in broken) error("unlesbar") else super.statusKeys(username)
            override fun saveStatusKeys(keys: StatusKeys) { super.saveStatusKeys(keys); broken -= keys.username }
            override fun deleteStatusKeys(username: String) { super.deleteStatusKeys(username); broken -= username }
        }
        store.saveStatusSharing(true)
        for (name in listOf("anna", "bob", "uwe", "eve")) {
            store.saveContact(Contact(name, accountId = "konto-$name", identityKey = old, blocked = name == "bob", hidden = name == "uwe"))
            // Eve wurde nie angeschrieben.
            if (name != "eve") store.saveMessage(own("1", name))
            store.saveStatusKeys(StatusKeys(name, null, 0, null, 0, null))
            broken += name
        }
        val sent = mutableListOf<Pair<String, Content.StatusKey>>()
        sharing(store, sent).setSharing(false)
        assertEquals(listOf("anna"), sent.map { it.first })
        assertTrue(sent.single().second.key == null)
        assertFalse(store.statusSharing())
    }

    /** Zwei Handys schalten in beliebiger Reihenfolge aus und an, während Absprachen unterwegs sind. */
    @Test
    fun umschaltenEndetImmerMitFrischenSchluesseln() {
        repeat(300) { seed ->
            val random = Random(seed)
            class Phone(val me: String, val other: String) {
                val store = InMemoryKumpelfunkStore()
                val outbox = mutableListOf<Content.StatusKey>()
                val arriving = ArrayDeque<Content.StatusKey>()
                val sharing: StatusSharing = StatusSharing(store, Clock.systemUTC(), { 0 }, 1_000, { true }) { _, key -> outbox += key }
                var sent = 0
                /** Jeder Schlüssel des anderen, der hier einmal galt. */
                val used = mutableListOf<ByteArray>()
                init {
                    store.saveAccount(me, me)
                    store.saveContact(Contact(other, accountId = other, identityKey = old))
                    store.saveMessage(own("1", other))
                }
            }
            val a = Phone("anna", "bob"); val b = Phone("bob", "anna")
            fun send(from: Phone, to: Phone) {
                val waiting = from.outbox.toList().also { from.outbox.clear() }
                for (key in waiting) if (from.sharing.stillValid(from.other, key)) { to.arriving += key; from.sent++ }
            }
            fun receive(phone: Phone) {
                val before = phone.store.statusKeys(phone.other)?.theirs
                phone.sharing.receiveKey(phone.other, phone.arriving.removeFirstOrNull() ?: return, old)
                val now = phone.store.statusKeys(phone.other)?.theirs ?: return
                if (now.contentEquals(before)) return
                assertTrue(phone.used.none { it.contentEquals(now) }, "alter Schlüssel gilt wieder, Lauf $seed")
                phone.used += now
            }
            var toggles = 2
            a.sharing.setSharing(true); b.sharing.setSharing(true)
            repeat(40) {
                val (one, two) = if (random.nextBoolean()) a to b else b to a
                when (random.nextInt(5)) {
                    0 -> { one.sharing.setSharing(!one.store.statusSharing()); toggles++ }
                    1, 2 -> { one.sharing.settle(); send(one, two) }
                    else -> receive(one)
                }
            }
            for (one in listOf(a, b)) if (!one.store.statusSharing()) { one.sharing.setSharing(true); toggles++ }
            var rounds = 0
            while (listOf(a, b).any { it.outbox.isNotEmpty() || it.arriving.isNotEmpty() }) {
                assertTrue(rounds++ < 100, "hört nicht auf, Lauf $seed")
                send(a, b); send(b, a); receive(a); receive(b)
            }
            assertNotNull(a.store.statusKeys("bob")?.own)
            assertContentEquals(a.store.statusKeys("bob")!!.own, b.store.statusKeys("anna")?.theirs, "Lauf $seed")
            assertContentEquals(b.store.statusKeys("anna")!!.own, a.store.statusKeys("bob")?.theirs, "Lauf $seed")
            // Je Umschalten höchstens eine Absage oder ein Angebot und eine Antwort.
            assertTrue(a.sent + b.sent <= 2 * toggles, "zu viele Absprachen, Lauf $seed")
        }
    }

    /** Beantwortet und verbraucht: Sonst sammelten sich die Nachfragen, solange die Verbindung hält. */
    @Test
    fun verbrauchteNachfrageWirdVergessen(): Unit = runBlocking {
        val probes = CopyOnWriteArrayList<String>()
        for (name in listOf("bob", "uwe")) store.saveStatusKeys(StatusKeys(name, null, 0, null, 0, name))
        val serving = launch(Dispatchers.Default) { sharing.serve(false) { if (it is ClientFrame.Send) probes += it.id } }
        suspend fun until(condition: () -> Boolean) = withTimeout(10_000) { while (!condition()) delay(10) }
        until { probes.size == 1 }
        // Eine Nachfrage gilt für alle, die in derselben Runde an der Reihe waren.
        assertTrue(sharing.answered(probes[0]))
        until { store.allStatusKeys().isEmpty() }
        until { !sharing.answered(probes[0]) }

        // Eine noch offene bleibt, auch wenn dazwischen aufgeräumt wird.
        store.saveStatusKeys(StatusKeys("bob", null, 0, null, 0, "b2"))
        sharing.wake()
        until { probes.size == 2 }
        store.saveStatusKeys(StatusKeys("uwe", null, 0, null, 0, "u2"))
        sharing.wake()
        until { probes.size == 3 }
        assertTrue(sharing.answered(probes[2]))
        until { store.allStatusKeys().size == 1 }
        assertTrue(sharing.answered(probes[1]))
        until { store.allStatusKeys().isEmpty() }
        serving.cancelAndJoin()
    }

    /** Ein Zettel unter dem alten Schlüssel kann noch beim Server liegen. */
    @Test
    fun neuerSchluesselNimmtDenAltenZettelZurueck() {
        store.saveStatusSharing(true)
        store.saveContact(Contact("bob", accountId = "b", identityKey = old))
        store.saveStatusKeys(StatusKeys("bob", key(1).key, 5, key(2).key, 7, null))
        sharing.receiveKey("bob", Content.StatusKey(key(3).key, ask = true), old)
        val now = store.statusKeys("bob")!!
        assertFalse(now.own.contentEquals(key(1).key))
        assertEquals(listOf(0L, 0L), listOf(now.ownNumber, now.theirNumber))
        assertEquals("b", now.dropAccount)
    }

    /** Bis 1.17.1 ging das Profilbild auch mit einer Reaktion hinaus. Für den Status genügt es deshalb nicht. */
    @Test
    fun reaktionTimerUndProfilbildReichenNicht() {
        val contents = mapOf("anna" to Content.Reaction("1", "👍"), "bob" to Content.Timer(60), "uwe" to null, "eve" to Content.Text("hallo"))
        for ((name, content) in contents) {
            store.saveContact(Contact(name, identityKey = old, hasPicture = true))
            store.saveMessage(StoredMessage("1", name, true, content, MessageState.SENT, 1, true))
        }
        val sent = mutableListOf<Pair<String, Content.StatusKey>>()
        sharing(store, sent).setSharing(true)
        assertEquals(listOf("eve"), sent.map { it.first })
    }

    /** Wer den Status schon bekommt, behält ihn, wenn die letzte Nachricht abläuft. Nach dem Ausschalten zählt nur, was noch da ist. */
    @Test
    fun abgelaufeneNachrichtBeendetDasTeilenNicht() {
        store.saveContact(Contact("bob", identityKey = old))
        store.saveMessage(own("1", "bob"))
        val sent = mutableListOf<Pair<String, Content.StatusKey>>()
        val sharing = sharing(store, sent)
        sharing.setSharing(true)
        val key = store.statusKeys("bob")!!.own
        store.deleteMessage(store.messages("bob").single())
        sharing.settle()
        assertContentEquals(key, store.statusKeys("bob")!!.own)
        sharing.setSharing(false)
        sharing.setSharing(true)
        assertEquals(listOf(true, false), sent.map { it.second.key != null })
    }
}

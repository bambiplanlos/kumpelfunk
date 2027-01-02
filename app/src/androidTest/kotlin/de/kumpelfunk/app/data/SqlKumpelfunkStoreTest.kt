package de.kumpelfunk.app.data

import de.kumpelfunk.core.content.MomentAction
import de.kumpelfunk.core.content.MomentKind
import de.kumpelfunk.core.moments.MomentState
import de.kumpelfunk.core.moments.StoredMoment
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.kumpelfunk.core.call.EndReason
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.Ciphertext
import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.status.StatusKeys
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Delivery
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupPeer
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import de.kumpelfunk.core.store.Reactions
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.currentReactions
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.KeyUpload
import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SqlKumpelfunkStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dir = File(context.cacheDir, "store-test")
    private val key = ByteArray(32) { it.toByte() }

    @Before
    fun before() { dir.deleteRecursively(); dir.mkdirs() }

    @After
    fun after() { dir.deleteRecursively() }

    private fun open(name: String = "a", key: ByteArray = this.key) = SqlKumpelfunkStore(File(dir, "$name.db"), key)

    private fun text(id: String, text: String, outgoing: Boolean = false, time: Long = 1, chat: String = "bob") =
        StoredMessage(
            id, chat, outgoing, Content.Text(text),
            if (outgoing) MessageState.WAITING else MessageState.RECEIVED, time, read = outgoing,
        )

    private fun bundle(name: String, keys: KeyUpload) = KeyBundle(
        "acc-$name", keys.identityKey, keys.registrationId, keys.signedPreKey, keys.kyberPreKey, keys.oneTimeKeys[0],
    )

    private fun sticker(id: String, name: String, chat: String = "bob", outgoing: Boolean = true, timer: Int? = null, expiresAt: Long? = null) = StoredMessage(
        id, chat, outgoing, Content.Text("Sticker: Danke!", timer, sticker = name), if (outgoing) MessageState.WAITING else MessageState.RECEIVED, 1, true, expiresAt = expiresAt,
    )

    @Test
    fun zuletztNurEigenesSichtbaresUndBleibendes() = open().use { store ->
        fun recent() = runBlocking { store.observeRecentStickers().first() }
        store.saveContact(Contact("bob"))
        store.saveContact(Contact("carla"))
        store.saveGroup(Group("g", "Runde", listOf("anna", "bob"), "anna", 1, status = GroupStatus.ACTIVE))
        assertEquals(emptyList(), recent())
        store.saveMessage(text("t", "\"sticker\":\"danke\"", outgoing = true))
        store.saveMessage(sticker("1", "danke"))
        store.saveMessage(sticker("2", "prost", chat = "carla"))
        store.saveMessage(sticker("3", "danke"))
        store.saveMessage(sticker("4", "haha", outgoing = false))
        // Wartet noch, seine Zeit läuft erst ab dem Senden.
        store.saveMessage(sticker("5", "psst", timer = 60))
        store.saveMessage(sticker("6", "buuuh", timer = 60, expiresAt = Long.MAX_VALUE))
        store.saveMessage(sticker("7", "aus_der_zukunft"))
        store.saveMessage(sticker("8", "super", chat = "#g"))
        assertEquals(listOf(Sticker.SUPER, Sticker.DANKE, Sticker.PROST), recent())
        store.setHidden("carla", true)
        store.saveGroup(store.group("g")!!.copy(hidden = true))
        assertEquals(listOf(Sticker.DANKE), recent())
        for (name in listOf("piep", "montag", "ins_all", "magisch")) store.saveMessage(sticker(name, name))
        assertEquals(listOf(Sticker.MAGISCH, Sticker.INS_ALL, Sticker.MONTAG, Sticker.PIEP), recent())
    }

    @Test
    fun sucheUebergehtNurBekannteSticker() = open().use { store ->
        store.saveContact(Contact("bob"))
        store.saveMessage(text("1", "Danke dir"))
        store.saveMessage(sticker("2", "danke"))
        store.saveMessage(sticker("3", "aus_der_zukunft"))
        assertEquals(listOf("3", "1"), store.search("danke").map { it.id })
    }

    /** Die offene Suche rechnet nur bei Nachrichten, Verstecktem und Anfragen neu, auch wenn das in einer Transaktion geschah. */
    @Test
    fun offeneSucheFolgtNachrichtenVerstecktemUndAnfragen() = open().use { store ->
        store.saveContact(Contact("bob"))
        store.saveMessage(text("1", "Hafen"))
        runBlocking {
            val found = Channel<List<String>>(Channel.UNLIMITED)
            val run = launch { store.observeHits("Hafen").collect { hits -> found.send(hits.map { it.message.id }) } }
            suspend fun next() = withTimeout(5_000) { found.receive() }
            assertEquals(listOf("1"), next())
            store.savePicture("bob", byteArrayOf(1))
            delay(1_000)
            assertTrue(found.tryReceive().isFailure, "Ein Profilbild ändert an den Treffern nichts")
            store.transaction { store.saveMessage(text("2", "Hafen", time = 2)) }
            assertEquals(listOf("2", "1"), next())
            store.setHidden("bob", true)
            assertEquals(emptyList(), next())
            store.setHidden("bob", false)
            assertEquals(listOf("2", "1"), next())
            store.saveContact(Contact("bob", request = true))
            assertEquals(emptyList(), next())
            store.saveContact(Contact("bob"))
            assertEquals(listOf("2", "1"), next())
            store.deleteMessages("bob")
            assertEquals(emptyList(), next())
            run.cancel()
        }
    }

    /** Schlief das Handy über die Frist, steht Abgelaufenes noch in der Datenbank, aber nirgends mehr auf dem Bildschirm. */
    @Test
    fun abgelaufenesIstNirgendsMehrZuSehen() = runBlocking {
        var now = 99L
        SqlKumpelfunkStore(File(dir, "a.db"), key) { now }.use { store ->
            store.saveContact(Contact("bob"))
            store.saveContact(Contact("uwe"))
            store.saveMessage(text("1", "Hafen alt"))
            val over = text("2", "Hafen geheim", time = 2).copy(expiresAt = 100)
            store.saveMessage(over)
            store.saveMessage(text("3", "Hafen", chat = "uwe").copy(expiresAt = 100))
            store.saveMessage(StoredMessage("r", "bob", false, Content.Reaction("2", "👍"), MessageState.RECEIVED, 3, false))
            suspend fun chats() = store.observeChats().first().associate { it.username to (it.last?.id to it.unread) }
            assertEquals(mapOf("bob" to ("2" to 2), "uwe" to ("3" to 1)), chats())
            assertEquals(listOf("3", "2", "1"), store.search("Hafen").map { it.id })
            assertEquals(listOf("r"), store.observeReactions("bob").first().map { it.id })
            assertTrue(store.observePresent(over).first())
            now = 100
            assertEquals(mapOf("bob" to ("1" to 1), "uwe" to (null to 0)), chats(), "die letzte noch gültige zählt")
            assertEquals(listOf("1"), store.search("Hafen").map { it.id })
            assertEquals(listOf("1"), store.observeMessages("bob").first().map { it.id })
            assertTrue(store.observeReactions("bob").first().isEmpty())
            assertFalse(store.observePresent(over).first())
            assertEquals(listOf("2", "3"), store.expired(now).map { it.id }, "zum Löschen bleibt es auffindbar")
        }
    }

    @Test
    fun sucheNimmtZeichenWoertlich() = open().use { store ->
        for ((id, words) in listOf("1" to "100% sicher", "2" to "100 Meter", "3" to "Ärger im Schacht", "4" to "a_b", "5" to "axb")) {
            store.saveMessage(text(id, words))
        }
        store.saveMessage(StoredMessage("6", "bob", false, null, MessageState.UNDECRYPTABLE, 3, false))
        fun found(words: String) = store.search(words).map { it.id }
        assertEquals(listOf("1"), found("100%"))
        assertEquals(listOf("4"), found("A_B"))
        assertEquals(listOf("3"), found("ÄRGER"))
        assertEquals(listOf("2", "1"), found(" 100 "))
        assertEquals(emptyList(), found("  "))
    }

    @Test
    fun einzelchatLoeschenLaesstGruppenpostUnterwegs() = open().use { store ->
        store.saveMessage(text("1", "nur an bob", outgoing = true))
        store.putOutbox(OutboxItem("1", "bob", null))
        store.saveDelivery(Delivery("umschlag", "#g", "2", "bob", MessageState.WAITING))
        store.putOutbox(OutboxItem("umschlag", "bob", null))
        store.deleteMessages("bob")
        assertEquals(listOf("umschlag"), store.outbox().map { it.messageId })
        store.deleteMessages("#g")
        assertTrue(store.outbox().isEmpty())
    }

    @Test
    fun verstecktesFehltInListenUndSuche() {
        val group = Group("g", "Wandern", listOf("anna", "bob"), "bob", 1)
        open().use { store ->
            for (name in listOf("bob", "carla")) store.saveContact(Contact(name))
            store.saveGroup(group)
            for (chat in listOf("bob", "carla", group.chat)) store.saveMessage(text("1", "Hafen", chat = chat))
            // Gegenprobe: Bis zum Verstecken dürfte sein Status zu sehen sein.
            assertEquals(setOf("bob", "carla"), runBlocking { store.observeChats().first() }.filter { it.showsStatus }.map { it.username }.toSet())
            store.setHidden("bob", true)
            store.setHidden(group.chat, true)
        }
        open().use { store ->
            assertTrue(store.isHidden("bob") && store.isHidden(group.chat) && !store.isHidden("carla") && !store.isHidden("dora"))
            runBlocking {
                assertEquals(setOf("bob", group.chat), store.observeHidden().first())
                assertEquals(listOf("carla"), store.observeChats().first().map { it.username })
                val hidden = store.observeChats(hidden = true).first()
                assertEquals(setOf("bob", group.chat), hidden.map { it.username }.toSet())
                assertTrue(hidden.none { it.showsStatus })
                assertEquals(listOf("carla"), store.observeContacts().first().map { it.username })
            }
            assertEquals(listOf("carla"), store.search("hafen").map { it.chat })
            store.setHidden("bob", false)
            assertEquals(setOf("bob", "carla"), store.search("hafen").map { it.chat }.toSet())
        }
    }

    @Test
    fun allesUeberlebtSchliessenUndOeffnen() {
        val image = Content.Image("blob", byteArrayOf(1), byteArrayOf(2), 3, 4, 5)
        open().use { store ->
            store.saveAccount("anna", "acc")
            store.saveContact(Contact("bob", "b", byteArrayOf(1), true, byteArrayOf(2)))
            store.saveMessage(text("1", "hallo"))
            store.saveMessage(StoredMessage("2", "bob", true, image, MessageState.SENT, 2, true))
            store.saveMessage(StoredMessage("3", "bob", false, null, MessageState.UNDECRYPTABLE, 3, false))
            store.putOutbox(OutboxItem("2", "bob", Ciphertext(3, byteArrayOf(9))))
            store.putOutbox(OutboxItem("4", "bob", null))
        }
        open().use { store ->
            assertEquals("anna", store.username())
            val contact = store.contact("bob")!!
            assertTrue(contact.verified)
            assertContentEquals(byteArrayOf(2), contact.pendingIdentityKey)
            val messages = store.messages("bob")
            assertEquals(listOf("1", "2", "3"), messages.map { it.id })
            assertEquals(Content.Text("hallo"), messages[0].content)
            assertEquals(5, (messages[1].content as Content.Image).height)
            assertNull(messages[2].content)
            assertEquals(listOf("2", "4"), store.outbox().map { it.messageId })
            assertContentEquals(byteArrayOf(9), store.outbox()[0].ciphertext!!.body)
            assertNull(store.outbox()[1].ciphertext)
        }
    }

    @Test
    fun datenbankAusVersion11BehaeltAllesUndKannLoeschen() {
        System.loadLibrary("sqlcipher")
        val raw = "x'" + key.joinToString("") { "%02x".format(it) } + "'"
        SQLiteDatabase.openOrCreateDatabase(File(dir, "a.db"), raw.toByteArray(), null, null, null).use { db ->
            for (sql in listOf(
                "CREATE TABLE key_values (kind TEXT, name TEXT, value BLOB NOT NULL, PRIMARY KEY (kind, name))",
                """CREATE TABLE contacts (username TEXT PRIMARY KEY, account_id TEXT, identity_key BLOB,
                    verified INTEGER NOT NULL, pending_identity_key BLOB, blocked INTEGER NOT NULL)""",
                """CREATE TABLE messages (seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL,
                    chat TEXT NOT NULL, outgoing INTEGER NOT NULL, content BLOB, state TEXT NOT NULL,
                    time INTEGER NOT NULL, read INTEGER NOT NULL, UNIQUE (chat, outgoing, id))""",
                """CREATE TABLE outbox (seq INTEGER PRIMARY KEY AUTOINCREMENT, message_id TEXT NOT NULL UNIQUE,
                    chat TEXT NOT NULL, type INTEGER, body BLOB)""",
                "INSERT INTO contacts VALUES ('bob', 'acc', x'01', 1, NULL, 0)",
                "INSERT INTO messages VALUES (1, '1', 'bob', 0, CAST('{\"t\":\"text\",\"text\":\"alt\"}' AS BLOB), 'RECEIVED', 5, 1)",
                "PRAGMA user_version = 1",
            )) db.execSQL(sql)
        }
        repeat(2) {
            open().use { store ->
                assertTrue(store.contact("bob")!!.verified)
                assertNull(store.contact("bob")!!.timer)
                assertTrue(store.contact("bob")!!.listed)
                assertNull(store.messages("bob").first().sender)
                assertNull(store.contact("bob")!!.nickname)
                assertFalse(store.contact("bob")!!.hidden)
                assertEquals(Content.Text("alt"), store.messages("bob").first().content)
                store.saveMessage(text("2", "neu").copy(expiresAt = 100))
            }
        }
        open().use { store ->
            assertTrue(store.expired(99).isEmpty())
            assertEquals(listOf("2"), store.expired(100).map { it.id })
            store.expired(100).forEach(store::deleteMessage)
            assertEquals(listOf("1"), store.messages("bob").map { it.id })
        }
    }

    @Test
    fun erneutesMerkenFrischtDieZeitAuf() = open().use { store ->
        store.markSeen("bob", "1", 0)
        store.markSeen("bob", "1", 40)
        store.forgetSeen(20)
        assertTrue(store.wasSeen("bob", "1"))
    }

    @Test
    fun umstiegVon12Auf13ZaehltVorhandeneNichtAlsNeu() {
        open().use {
            it.saveContact(Contact("bob", nickname = "Bobby"))
            it.saveContact(Contact("fremd", request = true))
            it.saveContact(Contact("gruppe", listed = false))
        }
        val raw = "x'" + key.joinToString("") { "%02x".format(it) } + "'"
        SQLiteDatabase.openOrCreateDatabase(File(dir, "a.db"), raw.toByteArray(), null, null, null).use { db ->
            for (sql in listOf("ALTER TABLE contacts DROP COLUMN interests", "ALTER TABLE contacts DROP COLUMN knows_interests", "ALTER TABLE contacts DROP COLUMN added_at", "PRAGMA user_version = 12")) db.execSQL(sql)
        }
        repeat(2) {
            open().use { store ->
                assertEquals(0L, store.contact("bob")!!.addedAt)
                assertEquals("Bobby", store.contact("bob")!!.nickname)
                assertNull(store.contact("fremd")!!.addedAt)
                assertNull(store.contact("gruppe")!!.addedAt)
                assertTrue(store.contact("bob")!!.interests.isEmpty())
            }
        }
        open().use { store ->
            val contact = Contact("eva", interests = listOf("Kino", "Angeln am See"), knowsInterests = true, addedAt = 7)
            store.saveContact(contact)
            assertEquals(contact, store.contact("eva"))
        }
    }

    @Test
    fun umstiegVon8Auf9BehaeltGruppen() {
        val group = Group("g", "Gruppe", listOf("anna", "bob"), "anna", 3, 60, GroupStatus.ACTIVE, muted = true, hidden = true)
        open().use { it.saveGroup(group) }
        val raw = "x'" + key.joinToString("") { "%02x".format(it) } + "'"
        SQLiteDatabase.openOrCreateDatabase(File(dir, "a.db"), raw.toByteArray(), null, null, null).use { db ->
            for (sql in listOf(
                "ALTER TABLE contacts DROP COLUMN interests", "ALTER TABLE contacts DROP COLUMN knows_interests", "ALTER TABLE contacts DROP COLUMN added_at", "ALTER TABLE chat_groups DROP COLUMN key_marks", "DROP TABLE group_peers", "DROP TABLE moments", "DROP TABLE status_keys", "ALTER TABLE messages DROP COLUMN unsettled",
                "PRAGMA user_version = 8",
            )) db.execSQL(sql)
        }
        repeat(2) { open().use { assertEquals(group, it.group("g")) } }
    }

    @Test
    fun gruppeUndPeersUeberlebenNeustartUndGehenZusammen() {
        val group = Group("g", "Gruppe", listOf("anna", "bob"), "anna", 1, keys = mapOf("anna" to "k1", "bob" to "k2"))
        val peer = GroupPeer("g", "bob", mapOf("anna" to "k3"), "gesagt", 7, "weg")
        open().use { store ->
            store.saveGroup(group)
            store.saveGroupPeer(peer.copy(report = null, dismissed = null))
            store.saveGroupPeer(peer)
            store.saveGroupPeer(GroupPeer("h", "bob"))
        }
        open().use { store ->
            assertEquals(group, store.group("g"))
            assertEquals(peer, store.groupPeer("g", "bob"))
            assertEquals(listOf(peer), store.groupPeers("g"))
            assertNull(store.groupPeer("g", "anna"))
            store.deleteGroup("g")
            assertTrue(store.groupPeers("g").isEmpty())
            assertEquals(GroupPeer("h", "bob"), store.groupPeer("h", "bob"))
            store.wipe()
            assertNull(store.groupPeer("h", "bob"))
        }
    }

    @Test
    fun statusSchluesselUeberlebenNeustartUndVerschwindenBeimZuruecksetzen() {
        val own = ByteArray(32) { 1 }
        val theirs = ByteArray(32) { 2 }
        open().use { store ->
            store.saveAccount("anna", "acc")
            store.saveContact(Contact("bob", "b", byteArrayOf(1), verified = true))
            store.saveMessage(text("1", "bleibt"))
        }
        // Der Stand von Version 9, noch ohne Statusschlüssel.
        System.loadLibrary("sqlcipher")
        val raw = "x'" + key.joinToString("") { "%02x".format(it) } + "'"
        SQLiteDatabase.openOrCreateDatabase(File(dir, "a.db"), raw.toByteArray(), null, null, null).use { db ->
            for (sql in listOf("ALTER TABLE contacts DROP COLUMN interests", "ALTER TABLE contacts DROP COLUMN knows_interests", "ALTER TABLE contacts DROP COLUMN added_at", "DROP TABLE moments", "DROP TABLE status_keys", "ALTER TABLE messages DROP COLUMN unsettled", "PRAGMA user_version = 9")) db.execSQL(sql)
        }
        open().use { store ->
            assertEquals("anna", store.username())
            assertTrue(store.contact("bob")!!.verified)
            assertEquals(Content.Text("bleibt"), store.messages("bob").single().content)
            assertFalse(store.statusSharing())
            assertTrue(store.allStatusKeys().isEmpty())
            store.saveStatusSharing(true)
            store.saveStatusKeys(StatusKeys("bob", own, 7, null, 0, null))
            store.saveStatusKeys(StatusKeys("bob", own, Long.MAX_VALUE, theirs, 9, "b"))
            store.saveStatusKeys(StatusKeys("uwe", null, 0, null, 0, null))
            store.saveContact(store.contact("bob")!!.copy(blocked = true))
        }
        open().use { store ->
            assertTrue(store.statusSharing())
            val bob = store.statusKeys("bob")!!
            assertContentEquals(own, bob.own)
            assertContentEquals(theirs, bob.theirs)
            assertEquals(Long.MAX_VALUE, bob.ownNumber)
            assertEquals(9, bob.theirNumber)
            assertEquals("b", bob.dropAccount)
            val uwe = store.statusKeys("uwe")!!
            assertNull(uwe.own)
            assertNull(uwe.theirs)
            assertNull(uwe.dropAccount)
            assertEquals(listOf("bob", "uwe"), store.allStatusKeys().map { it.username })
            assertEquals(listOf("bob", "uwe"), store.statusNames())
            store.deleteStatusKeys("uwe")
            assertNull(store.statusKeys("uwe"))
            store.saveStatusSharing(false)
            assertFalse(store.statusSharing())
            store.saveStatusSharing(true)
            // Ein neues Konto über alten Chats fängt ohne Status an.
            SignalCryptoEngine(store).createAccountKeys()
            assertFalse(store.statusSharing())
            assertTrue(store.allStatusKeys().isEmpty())
            store.saveStatusSharing(true)
            store.saveStatusKeys(StatusKeys("bob", own, 1, theirs, 1, null))
            store.wipe()
        }
        open().use { store ->
            assertFalse(store.statusSharing())
            assertTrue(store.allStatusKeys().isEmpty())
        }
    }

    private fun reaction(id: String, emoji: String?, outgoing: Boolean) =
        text(id, "", outgoing).copy(content = Content.Reaction("1", emoji))

    @Test
    fun reaktionenStehenNebenDemVerlauf() {
        open().use { store ->
            store.saveContact(Contact("bob"))
            store.saveMessage(text("1", "Moin"))
            store.saveMessage(reaction("r1", "👍", outgoing = true))
            store.saveMessage(reaction("r2", "😂", outgoing = false).copy(read = false))
            store.putOutbox(OutboxItem("r1", "bob", null))
        }
        open().use { store ->
            assertEquals(listOf("1"), store.messages("bob").map { it.id })
            assertEquals(mapOf("1" to Reactions("👍", mapOf("bob" to "😂"))), currentReactions(store.reactions("bob")))
            val chat = runBlocking { store.observeChats().first() }.single()
            assertEquals("1", chat.last?.id)
            store.saveMessage(store.messages("bob").single().copy(read = true))
            assertEquals(0, runBlocking { store.observeChats().first() }.single().unread)
            assertTrue(store.hasIncoming("bob", "r2"))
            store.deleteMessage(store.messages("bob").single())
            assertTrue(store.reactions("bob").isEmpty())
            assertTrue(store.outbox().isEmpty())
        }
    }

    /** Dieselbe Prüfung wie im InMemoryKumpelfunkStoreTest. */
    @Test
    fun eigeneNachrichtWirdAuchOhneLesbarenInhaltGefunden() = open().use { store ->
        store.saveMessage(text("1", "von bob"))
        store.saveMessage(reaction("2", "👍", outgoing = false))
        assertFalse(store.hasOutgoing("bob"))
        store.saveMessage(reaction("3", "👍", outgoing = true))
        assertTrue(store.hasOutgoing("bob"))
        store.saveMessage(text("4", "", outgoing = true, chat = "uwe").copy(content = null))
        assertTrue(store.hasOutgoing("uwe"))
        store.deleteMessages("bob")
        assertFalse(store.hasOutgoing("bob"))
    }

    /** Dieselbe Prüfung wie im InMemoryKumpelfunkStoreTest: Reaktion, Selbstlöschen und Hinweise sind kein Schreiben. */
    @Test
    fun geschriebenOderAngerufenZaehltNurEchtes() = open().use { store ->
        val blob = ByteArray(32)
        val contact = mapOf(
            "text" to Content.Text("hallo"), "image" to Content.Image("b", blob, blob, 1, 1, 1),
            "voice" to Content.Voice("b", blob, blob, 1, 1), "video" to Content.Video("b", blob, blob, 1, 1, 1, 1, ByteArray(20_000)),
            "call" to Content.CallNotice(EndReason.HANGUP),
        )
        val service = mapOf(
            "reaction" to Content.Reaction("1", "👍"), "timer" to Content.Timer(60), "none" to null, "unknown" to Content.Unknown,
            "notice" to Content.GroupNotice(Content.GroupChange.TIMER_UNSURE),
            "invitation" to Content.GroupState("Runde", listOf("anna"), "anna", 1),
        )
        for ((chat, content) in contact + service) {
            store.saveMessage(text("in", "", chat = chat).copy(content = content))
            assertFalse(store.hasContacted(chat), "fremdes: $chat")
            store.saveMessage(text("out", "", outgoing = true, chat = chat).copy(content = content))
            assertEquals(chat in contact, store.hasContacted(chat), chat)
        }
        store.deleteMessages("text")
        assertFalse(store.hasContacted("text"))
    }

    @Test
    fun ersetzenAendertDiePositionNicht() = open().use { store ->
        store.saveMessage(text("1", "eins", outgoing = true))
        store.saveMessage(text("2", "zwei", outgoing = true))
        store.putOutbox(OutboxItem("1", "bob", null))
        store.putOutbox(OutboxItem("2", "bob", null))
        store.saveMessage(text("1", "eins neu", outgoing = true))
        store.putOutbox(OutboxItem("1", "bob", Ciphertext(2, byteArrayOf(1))))
        store.setState("2", MessageState.DELIVERED)
        assertEquals(listOf(Content.Text("eins neu"), Content.Text("zwei")), store.messages("bob").map { it.content })
        assertEquals(listOf("1", "2"), store.outbox().map { it.messageId })
        assertEquals(MessageState.DELIVERED, store.outgoing("2")!!.state)
        store.removeOutbox("1")
        assertEquals(listOf("2"), store.outbox().map { it.messageId })
    }

    @Test
    fun gleicheKennungVerschiedenerAbsenderKollidiertNicht() = open().use { store ->
        store.saveMessage(text("1", "eigene", outgoing = true))
        store.saveMessage(text("1", "von bob"))
        store.saveMessage(text("1", "von eve", chat = "eve"))
        store.setState("1", MessageState.DELIVERED)
        assertTrue(store.hasIncoming("bob", "1"))
        assertFalse(store.hasIncoming("carl", "1"))
        assertEquals(listOf(MessageState.DELIVERED, MessageState.RECEIVED), store.messages("bob").map { it.state })
    }

    @Test
    fun abgebrocheneTransaktionMachtNachrichtUndSitzungRueckgaengig() {
        val anna = open("anna")
        val bob = open("bob")
        val annaEngine = SignalCryptoEngine(anna).also { it.createAccountKeys() }
        val bobEngine = SignalCryptoEngine(bob)
        val bobKeys = bobEngine.createAccountKeys()
        anna.saveAccount("anna", "acc-anna")
        bob.saveAccount("bob", "acc-bob")
        annaEngine.startSession("bob", bundle("bob", bobKeys))
        val message = annaEngine.encrypt("bob", "Moin".toByteArray())
        assertFails {
            bob.transaction {
                bobEngine.decrypt("anna", message)
                bob.saveMessage(text("1", "Moin", chat = "anna"))
                error("Absturz")
            }
        }
        assertFalse(bobEngine.hasSession("anna"))
        assertTrue(bob.messages("anna").isEmpty())

        assertEquals("Moin", String(bobEngine.decrypt("anna", message).plain))
        val reply = bobEngine.encrypt("anna", "zurück".toByteArray())
        assertEquals("zurück", String(annaEngine.decrypt("bob", reply).plain))
        anna.close()
        bob.close()
    }

    @Test
    fun gruppenUeberlebenUndHaltenOrdnung() {
        val group = Group("gruppe-0123456789", "Wandern", listOf("anna", "bob", "eve"), "anna", 3, 60, GroupStatus.ACTIVE, muted = true)
        val delivery = Delivery("e1", group.chat, "g1", "bob", MessageState.WAITING)
        open().use { store ->
            store.saveContact(Contact("bob"))
            store.saveContact(Contact("eve", listed = false))
            store.saveGroup(group)
            store.saveGroup(group.copy(id = "gruppe-ohne-zeit-1", name = "Zweite", timer = null, status = GroupStatus.LEFT))
            store.saveMessage(text("g1", "an alle", outgoing = true, chat = group.chat, time = 2))
            store.saveMessage(text("g2", "von eve", chat = group.chat, time = 3).copy(sender = "eve"))
            store.saveMessage(text("h", "wartet von eve", chat = "?" + group.id).copy(sender = "eve"))
            store.saveDelivery(delivery)
            store.putOutbox(OutboxItem("e1", "bob", null))
            store.markSeen("eve", "s1", 5)
        }
        open().use { store ->
            assertEquals(group, store.group(group.id))
            assertEquals(listOf(null, 60), store.groups().map { it.timer }.sortedBy { it ?: 0 })
            assertEquals(delivery, store.delivery("e1"))
            assertEquals("eve", store.messages(group.chat).last().sender)
            assertTrue(store.wasSeen("eve", "s1"))
            assertFalse(store.wasSeen("bob", "s1"))
            store.forgetSeen(6)
            assertFalse(store.wasSeen("eve", "s1"))
            val chats = runBlocking { store.observeChats().first() }
            assertEquals(listOf("Wandern", "Zweite", "bob"), chats.map { it.title }.sorted())
            assertEquals("g2", chats.first().last?.id)
            assertEquals(1, chats.first().unread)
            assertEquals(listOf("bob"), runBlocking { store.observeContacts().first() }.map { it.username })
            assertEquals(listOf("bob", "eve"), runBlocking { store.observeMembers(group.id).first() }.map { it.username })
            assertEquals(listOf("g2"), store.search("eve").map { it.id })

            store.deleteMessage(store.messages(group.chat).first())
            assertTrue(store.outbox().isEmpty())
            assertNull(store.delivery("e1"))
            store.saveDelivery(delivery)
            store.putOutbox(OutboxItem("e1", "bob", null))
            store.deleteMessages(group.chat)
            assertTrue(store.outbox().isEmpty() && store.deliveries(group.chat, "g1").isEmpty())
            store.wipe()
            assertTrue(store.groups().isEmpty())
        }
    }

    /** An einer Nachricht hängende Reaktionen sind einzeln unterwegs und müssen mit ihr verschwinden. */
    @Test
    fun geloeschteGruppennachrichtNimmtIhreReaktionenMit() = open().use { store ->
        val chat = "#gruppe-0123456789"
        store.saveMessage(text("1", "Moin", chat = chat).copy(sender = "bob"))
        store.saveMessage(StoredMessage("r", chat, true, Content.Reaction("1", "👍"), MessageState.WAITING, 2, true))
        store.saveDelivery(Delivery("e", chat, "r", "bob", MessageState.WAITING))
        store.putOutbox(OutboxItem("e", "bob", null))
        store.deleteMessage(store.messages(chat).single())
        assertTrue(store.reactions(chat).isEmpty() && store.outbox().isEmpty())
        assertNull(store.delivery("e"))
    }

    /** Der Speicher im Arbeitsspeicher muss es genauso machen, sonst sehen die Tests am PC Fehler nicht. */
    @Test
    fun ersetzenBehaeltAbsenderPlatzUndZiel() = open().use { store ->
        val chat = "?gruppe-0123456789"
        store.saveMessage(text("1", "erste", chat = chat).copy(sender = "bob"))
        store.saveMessage(text("2", "zweite", chat = chat).copy(sender = "bob"))
        store.saveMessage(text("1", "ersetzt", time = 7, chat = chat).copy(sender = "eve", read = true, expiresAt = 9))
        val first = store.messages(chat).first()
        assertEquals("1" to "bob", first.id to first.sender)
        assertEquals(Content.Text("ersetzt"), first.content)
        assertEquals(listOf<Long?>(7, 9), listOf(first.timestamp, first.expiresAt))
        assertTrue(first.read)
        // Was als Nachricht begann, bleibt eine, und eine Reaktion bleibt bei ihrem Ziel.
        store.saveMessage(StoredMessage("2", chat, false, Content.Reaction("1", "👍"), MessageState.RECEIVED, 2, true, sender = "eve"))
        assertEquals(listOf("1", "2"), store.messages(chat).map { it.id })
        store.saveMessage(StoredMessage("r", chat, false, Content.Reaction("1", "👍"), MessageState.RECEIVED, 2, true, sender = "bob"))
        store.saveMessage(StoredMessage("r", chat, false, Content.Reaction("2", null), MessageState.RECEIVED, 3, true, sender = "eve"))
        assertEquals("bob", store.reactions(chat).single().sender)
        store.deleteMessage(first)
        assertEquals(listOf("2"), store.messages(chat).map { it.id })
        assertTrue(store.reactions(chat).isEmpty())
    }

    @Test
    fun stripEntferntReaktionenUndPostausgang() = open().use { store ->
        val own = text("1", "weg", outgoing = true)
        store.saveMessage(own)
        store.saveMessage(StoredMessage("r", "bob", false, Content.Reaction("1", "👍"), MessageState.RECEIVED, 2, true))
        store.putOutbox(OutboxItem("1", "bob", null))
        store.strip(own)
        assertEquals(listOf("1"), store.messages("bob").map { it.id })
        assertTrue(store.reactions("bob").isEmpty())
        assertTrue(store.outbox().isEmpty())
    }

    @Test
    fun umstiegVon10Auf11BehaeltNachrichten() {
        open().use { it.saveMessage(text("1", "bleibt")) }
        System.loadLibrary("sqlcipher")
        val raw = "x'" + key.joinToString("") { "%02x".format(it) } + "'"
        SQLiteDatabase.openOrCreateDatabase(File(dir, "a.db"), raw.toByteArray(), null, null, null).use { db ->
            for (sql in listOf("ALTER TABLE contacts DROP COLUMN interests", "ALTER TABLE contacts DROP COLUMN knows_interests", "ALTER TABLE contacts DROP COLUMN added_at", "DROP TABLE moments", "ALTER TABLE messages DROP COLUMN unsettled", "PRAGMA user_version = 10")) db.execSQL(sql)
        }
        repeat(2) { open().use { assertFalse(it.messages("bob").single().unsettled) } }
    }

    @Test
    fun umstiegVon11Auf12BehaeltAllesUndMomenteUeberlebenNeustart() {
        val moment = StoredMoment(
            "anna", "m1", Content.Moment("m1", MomentAction.SHARE, MomentKind.PHOTO, "b".repeat(43), byteArrayOf(1), byteArrayOf(2), 3, 4, 5, 0, byteArrayOf(6), "Moin", asks = true),
            10, 500, true, MomentState.SHARED, listOf("bob", "eve"), setOf("bob"),
        )
        open().use { store ->
            store.saveAccount("anna", "acc")
            store.saveMessage(text("1", "bleibt").copy(expiresAt = 700))
        }
        System.loadLibrary("sqlcipher")
        val raw = "x'" + key.joinToString("") { "%02x".format(it) } + "'"
        SQLiteDatabase.openOrCreateDatabase(File(dir, "a.db"), raw.toByteArray(), null, null, null).use { db ->
            for (sql in listOf("ALTER TABLE contacts DROP COLUMN interests", "ALTER TABLE contacts DROP COLUMN knows_interests", "ALTER TABLE contacts DROP COLUMN added_at", "DROP TABLE moments", "PRAGMA user_version = 11")) db.execSQL(sql)
        }
        open().use { store ->
            assertEquals(Content.Text("bleibt"), store.messages("bob").single().content)
            assertEquals(700, runBlocking { store.observeNextExpiry().first() })
            store.saveMoment(moment.copy(seen = false, state = MomentState.SHARING, seenBy = emptySet()))
            store.saveMoment(moment)
            store.saveMoment(moment.copy(owner = "bob", expiresAt = 400, recipients = emptyList(), seenBy = emptySet()))
        }
        open().use { store ->
            val read = store.moment("anna", "m1")!!
            assertEquals(moment.copy(content = read.content), read)
            assertEquals("Moin", read.content.text)
            assertTrue(read.content.asks)
            assertEquals(listOf("bob", "anna"), store.moments().map { it.owner })
            assertEquals(400, runBlocking { store.observeNextExpiry().first() })
            store.deleteMoment("bob", "m1")
            assertEquals(500, runBlocking { store.observeNextExpiry().first() })
            store.wipe()
            assertTrue(store.moments().isEmpty())
            assertNull(runBlocking { store.observeNextExpiry().first() })
        }
    }

    @Test
    fun speicherBehaeltDieKennzeichnung() = open().use { store ->
        store.saveMessage(text("1", "eins").copy(unsettled = true))
        store.saveMessage(text("2", "zwei"))
        store.saveMessage(store.messages("bob")[0].copy(read = true))
        assertEquals(listOf(true, false), store.messages("bob").map { it.unsettled })
    }

    @Test
    fun chatUndAllesLoeschen() = open().use { store ->
        store.saveAccount("anna", "acc")
        store.saveContact(Contact("bob", blocked = true))
        store.saveMessage(text("1", "weg", outgoing = true))
        store.saveMessage(text("2", "bleibt", chat = "eve"))
        store.putOutbox(OutboxItem("1", "bob", null))
        store.deleteMessages("bob")
        assertTrue(store.messages("bob").isEmpty())
        assertTrue(store.outbox().isEmpty())
        assertTrue(store.contact("bob")!!.blocked)
        assertEquals(1, store.messages("eve").size)
        store.wipe()
        assertNull(store.username())
        assertNull(store.contact("bob"))
        assertTrue(store.messages("eve").isEmpty())
    }

    @Test
    fun profilbilderBleibenUndMeldenAenderungen() {
        open().use { store ->
            store.saveContact(Contact("bob", hasPicture = true))
            store.savePicture("bob", byteArrayOf(1))
            store.savePicture("anna", byteArrayOf(2))
        }
        open().use { store ->
            assertTrue(store.contact("bob")!!.hasPicture)
            assertEquals(listOf("bob"), store.contacts().map { it.username })
            assertContentEquals(byteArrayOf(1), store.picture("bob"))
            val before = runBlocking { store.observePictures().first() }
            store.savePicture("bob", byteArrayOf(3))
            val after = runBlocking { store.observePictures().first() }
            assertTrue(after.getValue("bob") > before.getValue("bob"))
            assertEquals(before["anna"], after["anna"])
            store.savePicture("bob", null)
            assertNull(store.picture("bob"))
            store.wipe()
            assertNull(store.picture("anna"))
        }
    }

    @Test
    fun eigeneNamenBleibenUndSortieren() = runBlocking {
        open().use { store ->
            store.saveContact(Contact("bob", nickname = "Zacharias"))
            store.saveContact(Contact("carl"))
            store.saveContact(Contact("fremd", name = "Uwe", request = true, knowsName = true))
            store.savePicture("fremd", byteArrayOf(1))
            store.saveMessage(text("9", "Werbung", chat = "fremd"))
        }
        open().use { store ->
            val stranger = store.contact("fremd")!!
            assertEquals(listOf("Uwe", true, true), listOf(stranger.name, stranger.request, stranger.knowsName))
            assertEquals(listOf("fremd"), store.observeRequests().first().map { it.username })
            assertEquals(emptyList(), store.search("Werbung"))
            assertEquals(emptyList(), store.observeMessages("fremd").first())
            assertEquals(emptyMap(), store.observePictures().first())
            assertEquals("Zacharias", store.contact("bob")!!.nickname)
            assertEquals(listOf("carl", "bob"), store.observeContacts().first().map { it.username })
            assertEquals(mapOf("bob" to "Zacharias", "fremd" to "Uwe"), store.observeNames().first())
            assertEquals(setOf("Zacharias", "carl"), store.observeChats().first().map { it.title }.toSet())
        }
    }

    @Test
    fun dateiIstVerschluesselt() {
        open().use { it.saveMessage(text("1", "KLARTEXT-PROBE-7431")) }
        for (file in dir.listFiles()!!) {
            val content = String(file.readBytes(), Charsets.ISO_8859_1)
            assertFalse("SQLite format 3" in content)
            assertFalse("KLARTEXT-PROBE" in content)
        }
        assertFails { open(key = ByteArray(32)).use { it.messages("bob") } }
        open().use { assertEquals(1, it.messages("bob").size) }
    }

    @Test
    fun uebersichtZeigtLetzteNachrichtUndUngelesene() = runBlocking {
        val store = open()
        store.saveContact(Contact("carl"))
        store.saveContact(Contact("bob", verified = true))
        store.saveMessage(text("1", "alt", time = 10))
        store.saveMessage(text("2", "neu", time = 20))
        store.saveContact(Contact("eve"))
        store.saveMessage(text("3", "neuer", time = 30, chat = "eve"))
        var chats = store.observeChats().first()
        assertEquals(listOf("eve", "bob", "carl"), chats.map { it.username })
        assertEquals(Content.Text("neu"), chats[1].last!!.content)
        assertEquals(2, chats[1].unread)
        assertTrue(chats[1].verified)
        assertNull(chats[2].last)

        for (message in store.messages("bob")) store.saveMessage(message.copy(read = true))
        chats = store.observeChats().first { it[1].unread == 0 }
        assertNotNull(chats)
        assertEquals(2, store.observeMessages("bob").first().size)
        store.close()
    }

    @Test
    fun schluesselBleibtGleichUndLiegtNichtOffen() {
        val vaultDir = File(dir, "keys")
        val first = KeyVault(vaultDir).key("test")
        assertEquals(32, first.size)
        assertContentEquals(first, KeyVault(vaultDir).key("test"))
        assertFalse(first.contentEquals(KeyVault(vaultDir).key("anderer")))
        val stored = String(File(vaultDir, "test").readBytes(), Charsets.ISO_8859_1)
        assertFalse(String(first, Charsets.ISO_8859_1) in stored)
    }

    /** Danach richtet sich, welche Dateien bleiben. Fehlte hier etwas, ginge ein Bild verloren. */
    @Test
    fun jedeNachrichtWirdGenannt() {
        val store = SqlKumpelfunkStore(File(dir, "alle.db"), key)
        val rows = listOf(
            StoredMessage("1", "bob", true, Content.Text("a"), MessageState.SENT, 1, true),
            StoredMessage("1", "bob", false, null, MessageState.UNDECRYPTABLE, 1, true),
            StoredMessage("2", "bob", false, Content.Reaction("1", "👍"), MessageState.RECEIVED, 1, true),
            StoredMessage("3", "#gruppe", false, Content.Text("b"), MessageState.RECEIVED, 1, true, sender = "uwe"),
            StoredMessage("4", "?key:eve", false, Content.Timer(5), MessageState.RECEIVED, 1, true),
        )
        rows.forEach(store::saveMessage)
        val found = mutableListOf<Triple<String, Boolean, String>>()
        store.forEachMessage { chat, outgoing, id -> found += Triple(chat, outgoing, id) }
        assertEquals(rows.map { Triple(it.chat, it.outgoing, it.id) }.toSet(), found.toSet())
        assertEquals(rows.size, found.size)
        store.close()
    }

    @Test
    fun bilderLiegenVerschluesselt() {
        val files = EncryptedImageFiles(File(dir, "images"), key)
        val jpeg = "JPEG-INHALT-7431".toByteArray()
        assertEquals(emptySet(), files.names())
        files.write("abc", jpeg)
        assertEquals(setOf("abc"), files.names())
        assertContentEquals(jpeg, files.read("abc"))
        assertNull(files.read("fehlt"))
        val stored = File(dir, "images").listFiles()!!.single()
        assertFalse("JPEG-INHALT" in String(stored.readBytes(), Charsets.ISO_8859_1))
        stored.writeBytes(byteArrayOf(1, 2, 3))
        assertNull(files.read("abc"))
    }

    @Test
    fun startseiteNimmtDenLetztenEchtenAustausch() = runBlocking {
        val store = open()
        fun say(chat: String, id: String, content: Content, time: Long, expiresAt: Long? = null) =
            store.saveMessage(StoredMessage(id, chat, false, content, MessageState.RECEIVED, time, true, expiresAt))
        for (name in listOf("anna", "bob", "carl", "dora")) store.saveContact(Contact(name))
        store.saveContact(Contact("eva", hidden = true))
        say("bob", "1", Content.Text("a"), 1)
        say("anna", "2", Content.CallNotice(EndReason.MISSED), 2)
        // Weder Hinweise noch Gelöschtes oder Abgelaufenes zählen als Austausch.
        say("carl", "3", Content.Timer(60), 3)
        say("carl", "4", Content.Deleted, 4)
        say("dora", "5", Content.Text("weg"), 5, expiresAt = 6)
        say("eva", "7", Content.Text("geheim"), 7)
        store.saveMessage(StoredMessage("8", "carl", false, Content.Reaction("3", "👍"), MessageState.RECEIVED, 8, true))
        val stats = listOf("anna", "bob", "carl", "dora").map { store.observeContactStats(it).first().total }
        assertEquals(listOf(1, 1, 0, 0), stats)
        val home = store.observeHome().first()
        assertEquals(4, home.friends)
        assertEquals(listOf("anna", "bob", "carl", "dora"), home.orbit.map { it.username })
        assertFalse(home.recent.any { it.chat.username == "eva" || it.chat.username == "dora" })
        store.close()
    }

    @Test
    fun gruppenVerratenInListeUndSucheKeineVersteckten() = open().use { store ->
        store.saveAccount("anna", "acc")
        for (name in listOf("bob", "carl")) store.saveContact(Contact(name))
        store.saveGroup(Group("g", "Runde", listOf("anna", "bob", "carl"), "bob", 1))
        fun say(id: String, content: Content, sender: String) =
            store.saveMessage(StoredMessage(id, "#g", false, content, MessageState.RECEIVED, id.toLong(), false, sender = sender))
        fun concealed(hidden: Boolean = false) = runBlocking { store.observeChats(hidden).first() }.single { it.isGroup }.concealed
        fun hits() = runBlocking { store.observeHits("Hafen").first() }.associate { it.message.id to it.concealed }
        say("1", Content.Text("Hafen"), "bob")
        say("2", Content.Text("Hafen"), "carl")
        assertFalse(concealed())
        store.saveContact(Contact("carl", hidden = true))
        assertTrue(concealed())
        assertEquals(mapOf("2" to true, "1" to false), hits())
        say("3", Content.Text("Moin"), "bob")
        assertFalse(concealed())
        say("4", Content.GroupNotice(Content.GroupChange.ADDED, listOf("carl")), "bob")
        assertTrue(concealed())
        store.saveContact(Contact("carl", blocked = true, listed = false))
        assertTrue(concealed())
        // Im geöffneten versteckten Bereich bleibt alles lesbar.
        store.saveGroup(store.group("g")!!.copy(hidden = true))
        assertFalse(concealed(hidden = true))
    }

    @Test
    fun einmalZaehltUndSeineFristStoertDenVergleichNicht() = open().use { store ->
        store.saveContact(Contact("bob"))
        val day = 86_400_000L
        val now = System.currentTimeMillis()
        val none = ByteArray(0)
        store.saveMessage(text("1", "a", time = now - 40 * day))
        store.saveMessage(StoredMessage("2", "bob", false, Content.Once("b", none, none, 1, 1, 1, until = now + day), MessageState.RECEIVED, now, true, now + day))
        val stats = runBlocking { store.observeContactStats("bob").first() }
        assertEquals(1, stats.media)
        assertEquals(0, stats.change)
        store.saveMessage(StoredMessage("3", "bob", false, Content.Text("weg", expiresAfter = 60), MessageState.RECEIVED, now, true, now + day))
        assertEquals(null, runBlocking { store.observeContactStats("bob").first() }.change)
    }
}

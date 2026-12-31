package de.kumpelfunk.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.kumpelfunk.app.data.AppContainer
import de.kumpelfunk.app.data.ChatBackground
import de.kumpelfunk.app.data.Wallpaper
import de.kumpelfunk.core.backup.BackupCode
import de.kumpelfunk.core.client.ConnectionState
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.net.ApiRejected
import de.kumpelfunk.core.net.HttpServerApi
import de.kumpelfunk.core.net.ServerApi
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.currentReactions
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.KeyBundle
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Update von 1.17 bis 1.18.1 auf die nächste Version mit echten Daten. Braucht den Testserver auf dem PC (adb reverse tcp:8080 tcp:8080),
 * und zwar beide Male denselben mit denselben Daten. Er muss schon 1.18 sein, sonst gibt es am Ende keinen Status.
 *
 * 1. In der alten App: -e update prepare -e invite <Code für 4 Personen>
 * 2. Die neue App samt Tests darüber installieren, nichts löschen.
 * 3. In der neuen App: -e update check
 *
 * In den Ordner der alten App gehört nur diese Datei. Sie muss unverändert auch mit 1.17 und 1.17.1 kompilieren, was es
 * erst ab 1.18 gibt, prüft [AfterUpdate]. Nach einem Fehler in Schritt 3 bleiben die Daten liegen,
 * für einen neuen Versuch muss es aber wieder bei Schritt 1 losgehen.
 */
@RunWith(AndroidJUnit4::class)
class UpdateTest {
    /** Erst beim Prüfen gesucht, denn in der alten App gibt es die Klasse nicht. Fehlt sie danach, scheitert Schritt 3. */
    private fun afterUpdate() =
        Class.forName("de.kumpelfunk.app.StatusAfterUpdate").getDeclaredConstructor().newInstance() as AfterUpdate

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val arguments = InstrumentationRegistry.getArguments()
    private val notes = File(context.noBackupFilesDir, PREFIX + "notizen")

    /** Verschluckt auf Wunsch, was hinausgeht. So bleibt Verschlüsseltes im Postausgang. */
    private class Line(private val real: ServerApi) : ServerApi by real {
        @Volatile var swallow = false
        override suspend fun send(frame: ClientFrame) { if (!swallow || frame !is ClientFrame.Send) real.send(frame) }
    }

    private inner class Phone(val name: String) {
        val line = Line(HttpServerApi.create { "http://127.0.0.1:8080" })
        val container = AppContainer(context, line, PREFIX + name)
        val client get() = container.client
        val store get() = container.store
        val key: ByteArray get() = store.identityKeyPair.publicKey.serialize()

        suspend fun online() {
            container.connect()
            eventually("$name ist verbunden") { client.connection.value == ConnectionState.ONLINE }
        }

        /** Danach schreibt hier niemand mehr. */
        suspend fun stop() {
            container.disconnect()
            eventually("$name ist getrennt") { client.connection.value == ConnectionState.OFFLINE }
        }

        /** Holt alles ab, was wartet, und trennt sich wieder. */
        suspend fun fetch() = withTimeout(LONG) { while (!client.fetchOnce(30.seconds)) delay(1_000) }

        fun texts(chat: String) = store.messages(chat).mapNotNull { (it.content as? Content.Text)?.text }
        fun groupTexts(chat: String) =
            store.messages(chat).mapNotNull { message -> (message.content as? Content.Text)?.let { message.sender to it.text } }
        fun unreadable(chat: String) = store.messages(chat).filter { it.state == MessageState.UNDECRYPTABLE }
        fun group(chat: String) = store.group(chat.substring(1))
        fun state(chat: String, text: String) = store.messages(chat).single { it.outgoing && (it.content as? Content.Text)?.text == text }.state
        suspend fun unread(chat: String) = store.observeChats().first().single { it.username == chat }.unread
    }

    /** Das frühere Handy von [account] mit eigenem Schlüssel. Schreibt an der App vorbei. */
    private class OldPhone(private val account: Phone, private val to: String, private val bundle: KeyBundle) {
        private val store = InMemoryKumpelfunkStore()
        private val engine = SignalCryptoEngine(store)

        init {
            engine.createAccountKeys()
            store.saveAccount(account.name, "account")
            engine.startSession(to, bundle)
        }

        val key: ByteArray = store.identityKeyPair.publicKey.serialize()

        suspend fun send(id: String, content: Content) {
            val message = engine.encrypt(to, content.encode())
            account.line.send(ClientFrame.Send(id, to, bundle.accountId, message.type, message.body))
        }
    }

    // --- 1.17 oder 1.17.1 ---

    @Test
    fun vorDemUpdate(): Unit = runBlocking {
        assumeTrue(arguments.getString("update") == "prepare")
        val invite = assertNotNull(arguments.getString("invite"), "-e invite fehlt")
        assertTrue(version() in VERSION_1_17..VERSION_1_18_1, "Vorbereitet wird in der alten App, 1.17 bis 1.18.1")
        val keeps = version() >= VERSION_1_17_1
        removeEverything()
        val names = listOf("anna", "bob", "uwe", "eve").map { it + "_" + Random.nextInt(100_000, 999_999) }
        val phones = names.map(::Phone)
        val (a, b, u, e) = phones
        val (anna, bob, uwe, eve) = names
        try {
            for ((phone, title) in phones.zip(listOf("Anna", "Bob", "Uwe", "Eve"))) {
                patiently { phone.client.register(invite, phone.name, title) }
                phone.online()
            }

            // Nacheinander: Mit sich kreuzenden ersten Nachrichten kann 1.17 stehen bleiben.
            a.client.addContact(bob, b.key)
            eventually("Bob kennt Anna") { b.store.contact(anna)?.name == "Anna" }
            b.client.addContact(anna)
            eventually("Anna kennt Bobs Namen") { a.store.contact(bob)?.name == "Bob" }
            assertTrue(a.store.contact(bob)!!.verified)

            val hello = a.client.sendText(bob, "Glück auf")
            eventually("Glück auf") { "Glück auf" in b.texts(anna) && a.store.outgoing(hello)?.state == MessageState.DELIVERED }
            b.client.sendText(anna, "Danke", replyTo = hello)
            b.client.react(anna, hello, "👍")
            b.client.sendImage(anna, IMAGE, 10, 10)
            eventually("Bild bei Anna") {
                currentReactions(a.store.reactions(bob))[hello]?.others == mapOf(bob to "👍") &&
                    a.store.messages(bob).any { it.content is Content.Image && a.client.hasAttachment(it) }
            }
            a.client.setPicture(PICTURE)
            eventually("Profilbild") { b.store.picture(anna).contentEquals(PICTURE) }
            a.client.setTimer(bob, WEEK)
            eventually("Frist bei Bob") { b.store.contact(anna)?.timer == WEEK }
            b.client.sendText(anna, "mit Frist")
            eventually("mit Frist") { "mit Frist" in a.texts(bob) }
            a.container.markRead(bob)
            b.client.sendText(anna, "ungelesen")
            eventually("ungelesen") { "ungelesen" in a.texts(bob) }
            assertEquals(1, a.unread(bob))

            a.client.setNickname(bob, "Bob Arbeit")
            a.container.wallpapers.set(bob, Wallpaper(ChatBackground.PHOTO, dim = 20), byteArrayOf(1, 2, 3))
            a.container.settings.setLockEnabled(false)
            a.store.saveBackupCode(BackupCode.create())

            b.client.addContact(uwe)
            eventually("Uwe kennt Bob") { u.store.contact(bob)?.name == "Bob" }
            u.client.addContact(bob)
            eventually("Bob kennt Uwes Namen") { b.store.contact(uwe)?.name == "Uwe" }
            b.client.sendText(uwe, "nur für uns")
            eventually("nur für uns") { "nur für uns" in u.texts(bob) }

            val hike = b.client.createGroup("Wandern", listOf(anna, uwe))
            eventually("Gruppe da") { listOf(a, u).all { it.group(hike)?.status == GroupStatus.ACTIVE } }
            a.client.sendText(hike, "Treffpunkt Hafen")
            eventually("Treffpunkt Hafen") { listOf(b, u).all { anna to "Treffpunkt Hafen" in it.groupTexts(hike) } }
            u.client.sendText(hike, "Bin dabei")
            eventually("Bin dabei") { listOf(a, b).all { uwe to "Bin dabei" in it.groupTexts(hike) } }
            b.container.hide(uwe, SECRET)

            // Uwe ist für Anna nur eine Anfrage, also bleibt seine Einladung offen.
            u.client.addContact(anna)
            eventually("Uwes Anfrage") { a.store.contact(uwe)?.request == true }
            val round = u.client.createGroup("Runde", listOf(anna, bob))
            eventually("eingeladen") { a.group(round) != null && b.group(round)?.status == GroupStatus.ACTIVE }
            assertEquals(GroupStatus.INVITED, a.group(round)!!.status)
            for (text in listOf("wartet 1", "wartet 2")) b.client.sendText(round, text)
            u.client.sendText(round, "wartet 3")
            val shelf = "?" + round.substring(1)
            eventually("drei warten") { a.store.messages(shelf).size == 3 }
            assertEquals(
                setOf("$bob ${digest(b.key)}", "$uwe ${digest(u.key)}").map { if (keeps) "3 $it" else it }.toSet(),
                a.store.messages(shelf).map { it.sender }.toSet(), "Vermerk nicht wie in dieser Version",
            )
            assertEquals(1, a.unread(round), "nur die Einladung")

            // Anna lernt Eve mit ihrem früheren Handy kennen, dann meldet sich das jetzige.
            val old = OldPhone(e, anna, e.line.keyBundle(anna))
            old.send("frueher", Content.Text("vom alten Handy"))
            eventually("vom alten Handy") { "vom alten Handy" in a.texts(eve) }
            assertContentEquals(old.key, a.store.contact(eve)!!.identityKey)
            e.client.addContact(anna)
            e.client.sendText(anna, "vom neuen Handy")
            e.client.setTimer(anna, 3_600)
            eventually("Eves Frist wartet") { a.store.messages("?key:$eve").any { it.content is Content.Timer } }
            assertEquals(
                (if (keeps) "3 " else "2 ") + digest(e.key), a.store.messages("?key:$eve").single().sender, "Vermerk nicht wie in dieser Version",
            )
            assertContentEquals(e.key, a.store.contact(eve)!!.pendingIdentityKey)
            assertNull(a.store.contact(eve)!!.timer)
            a.container.acceptRequest(eve)
            val blocked = a.client.sendText(eve, "wartet auf Bestätigung")
            eventually("wartet auf Bestätigung") { a.store.outgoing(blocked)?.state == MessageState.BLOCKED_KEY_CHANGE }

            // Eine verschlüsselte und eine unverschlüsselte Nachricht bleiben im Postausgang, drei liegen beim Server.
            eventually("alles an Bob ist zugestellt") {
                a.store.outbox().none { it.chat != eve } && a.store.messages(bob).none { it.outgoing && it.state != MessageState.DELIVERED }
            }
            a.line.swallow = true
            val sealed = a.client.sendText(bob, "schon verschlüsselt")
            eventually("schon verschlüsselt") { a.store.outbox(sealed)?.ciphertext != null }
            a.stop()
            a.client.sendText(bob, "noch nicht verschlüsselt")
            b.client.sendText(anna, "liegt beim Server")
            b.client.sendText(round, "liegt für die Runde beim Server")
            b.client.sendText(hike, "liegt für Wandern beim Server")
            eventually("beim Server") { b.store.outbox().isEmpty() }
            eventually("bei Uwe") { listOf(hike, round).all { chat -> u.groupTexts(chat).count { it.first == bob } == if (chat == hike) 1 else 3 } }

            for (phone in phones) phone.stop()
            // Die App schreibt Einstellungen nebenbei, und der Prozess endet gleich.
            assertTrue(context.getSharedPreferences("settings-$PREFIX$anna", Context.MODE_PRIVATE).edit().commit())
            notes.mkdirs()
            for (phone in phones) File(notes, phone.name).writeText(phone.inventory().joinToString("\n"))
            // Zuletzt, denn daran erkennt Schritt 3, dass alles fertig ist.
            File(notes, NAMES).writeText((names + listOf(hike, round, version().toString())).joinToString("\n"))
        } finally {
            for (phone in phones) phone.container.disconnect()
        }
    }

    // --- 1.18 ---

    @Test
    fun nachDemUpdate(): Unit = runBlocking {
        assumeTrue(arguments.getString("update") == "check")
        val saved = File(notes, NAMES)
        assertTrue(saved.isFile, "Zuerst muss -e update prepare durchlaufen, und die Daten müssen beim Update bleiben")
        val lines = saved.readLines()
        val names = lines.take(4)
        val (hike, round, before) = lines.drop(4)
        assertTrue(version() > VERSION_1_17_1, "Es läuft noch die alte App")
        // Was in 1.17 wartete, kann falsch zugeordnet sein und verfällt sichtbar. Ab 1.17.1 stimmt der Vermerk, und alles kommt an.
        val keeps = before.toInt() >= VERSION_1_17_1
        val status = afterUpdate()
        val (anna, bob, uwe, eve) = names
        var phones = names.map(::Phone)
        try {
            val (a, b, u, e) = phones

            // Noch ohne Verbindung: Nichts fehlt, nichts hat sich verändert.
            for (phone in phones) assertEquals(File(notes, phone.name).readText(), phone.inventory().joinToString("\n"), phone.name)
            status.untouched(phones.map { it.container })
            assertTrue(a.store.contact(bob)!!.verified)
            assertEquals("Bob Arbeit", a.store.contact(bob)!!.nickname)
            assertEquals(listOf("Glück auf", "Danke", "mit Frist", "ungelesen", "schon verschlüsselt", "noch nicht verschlüsselt"), a.texts(bob))
            assertContentEquals(IMAGE, a.client.loadAttachment(a.store.messages(bob).single { it.content is Content.Image }))
            assertContentEquals(IMAGE, b.client.loadAttachment(b.store.messages(anna).single { it.content is Content.Image }))
            assertContentEquals(PICTURE, b.store.picture(anna))
            assertEquals(WEEK, a.store.contact(bob)!!.timer)
            assertNotNull(a.store.messages(bob).single { (it.content as? Content.Text)?.text == "mit Frist" }.expiresAt)
            assertEquals(1, a.unread(bob))
            assertEquals(20, a.container.wallpapers.of(bob).dim)
            assertContentEquals(byteArrayOf(1, 2, 3), a.container.wallpapers.export()[a.container.wallpapers.of(bob).photo])
            assertFalse(a.container.settings.lockEnabled.value)
            assertEquals(listOf(anna to "Treffpunkt Hafen", uwe to "Bin dabei"), a.groupTexts(hike).map { (it.first ?: anna) to it.second })
            assertTrue(b.store.isHidden(uwe) && b.store.isHiddenCode(SECRET))
            assertTrue(b.store.observeChats().first().none { it.username == uwe })
            assertEquals("nur für uns", b.texts(uwe).single())
            assertTrue(b.store.search("nur für uns").isEmpty())

            // Was in der alten App hängen blieb, kommt an.
            for (phone in phones) phone.online()
            eventually("Annas Postausgang") { b.texts(anna).takeLast(2).toSet() == setOf("schon verschlüsselt", "noch nicht verschlüsselt") }
            eventually("Annas Postausgang zugestellt") { a.state(bob, "schon verschlüsselt") == MessageState.DELIVERED }
            val shelf = "?" + round.substring(1)
            eventually("vom Server") {
                "liegt beim Server" in a.texts(bob) && bob to "liegt für Wandern beim Server" in a.groupTexts(hike) &&
                    a.store.messages(shelf).size == 4
            }
            assertEquals(2, a.unread(bob))

            // In beide Richtungen, auch Bilder und in der Gruppe.
            a.client.sendText(bob, "neu von Anna")
            eventually("neu von Anna") { "neu von Anna" in b.texts(anna) && a.state(bob, "neu von Anna") == MessageState.DELIVERED }
            b.client.sendText(anna, "neu von Bob")
            eventually("neu von Bob") { "neu von Bob" in a.texts(bob) }
            val image = Random.nextBytes(50_000)
            b.client.sendImage(anna, image, 20, 20)
            eventually("neues Bild") { a.store.messages(bob).count { it.content is Content.Image } == 2 }
            assertContentEquals(image, a.client.loadAttachment(a.store.messages(bob).last { it.content is Content.Image }))
            a.client.sendText(hike, "Wandern von Anna")
            eventually("Wandern von Anna") { listOf(b, u).all { anna to "Wandern von Anna" in it.groupTexts(hike) } }
            u.client.sendText(hike, "Wandern von Uwe")
            eventually("Wandern von Uwe") { listOf(a, b).all { uwe to "Wandern von Uwe" in it.groupTexts(hike) } }

            // Die offene Einladung.
            assertEquals(GroupStatus.INVITED, a.group(round)!!.status)
            assertEquals(1, a.unread(round), "vor dem Beitritt nur die Einladung")
            a.client.acceptGroup(round.substring(1))
            assertEquals(GroupStatus.ACTIVE, a.group(round)!!.status)
            val lost = a.unreadable(round)
            assertEquals(if (keeps) 0 else 3, lost.size)
            assertTrue(lost.all { it.content == null && it.sender == null && !it.read && !it.outgoing })
            val kept = if (keeps) listOf(bob to "wartet 1", bob to "wartet 2", uwe to "wartet 3") else emptyList()
            val expected: List<Pair<String?, String>> = kept + (bob to "liegt für die Runde beim Server")
            assertEquals(expected.size, a.groupTexts(round).size)
            assertEquals(expected.toSet(), a.groupTexts(round).toSet())
            assertEquals(5, a.unread(round), "Einladung, drei von vorher, eine neue")
            assertTrue(a.store.messages(shelf).isEmpty())
            b.client.sendText(round, "nach dem Beitritt")
            eventually("nach dem Beitritt") { listOf(a, u).all { bob to "nach dem Beitritt" in it.groupTexts(round) } }
            u.client.sendText(round, "willkommen")
            eventually("willkommen") { listOf(a, b).all { uwe to "willkommen" in it.groupTexts(round) } }
            assertEquals(7, a.unread(round))
            assertEquals(lost.size, a.unreadable(round).size)
            a.container.markRead(round)
            assertEquals(0, a.unread(round))
            a.client.sendText(round, "Anna ist da")
            eventually("Anna ist da") { listOf(b, u).all { anna to "Anna ist da" in it.groupTexts(round) } }

            // Uwes Anfrage.
            assertTrue(a.store.contact(uwe)!!.request)
            a.container.acceptRequest(uwe)
            a.client.sendText(uwe, "angenommen")
            eventually("angenommen") { "angenommen" in u.texts(anna) }
            u.client.sendText(anna, "danke fürs Annehmen")
            eventually("danke fürs Annehmen") { "danke fürs Annehmen" in a.texts(uwe) }

            // Eves neuer Schlüssel.
            assertContentEquals(e.key, a.store.contact(eve)!!.pendingIdentityKey)
            assertEquals(MessageState.BLOCKED_KEY_CHANGE, a.state(eve, "wartet auf Bestätigung"))
            assertTrue(patiently { a.client.confirmNewKey(eve) })
            assertContentEquals(e.key, a.store.contact(eve)!!.identityKey)
            // Eves Frist gilt jetzt, oder ein ungelesener Hinweis sagt, dass sie unklar ist.
            val timer = if (keeps) 3_600 else null
            assertEquals(timer, a.store.contact(eve)!!.timer)
            assertEquals(if (keeps) emptyList() else listOf(false), a.timerNotices(eve).map { it.read })
            assertEquals(if (keeps) 1 else 0, a.store.messages(eve).count { it.content is Content.Timer })
            assertTrue(a.store.messages("?key:$eve").isEmpty())
            assertEquals(if (keeps) 2 else 3, a.unread(eve), "zwei Texte und vielleicht der Hinweis")
            eventually("wartet auf Bestätigung") { "wartet auf Bestätigung" in e.texts(anna) }
            e.client.sendText(anna, "bestätigt")
            eventually("bestätigt") { "bestätigt" in a.texts(eve) }
            assertEquals(timer, a.store.contact(eve)!!.timer)

            // Niemand warnt vor einem neuen Schlüssel, und Bob ist weiter geprüft.
            for (phone in phones) {
                for (contact in phone.store.contacts()) assertNull(contact.pendingIdentityKey, "${phone.name} bei ${contact.username}")
                for (group in phone.store.groups()) assertEquals(emptyList(), phone.client.groupWarnings(group.id), "${phone.name} in ${group.name}")
            }
            assertTrue(a.store.contact(bob)!!.verified)
            for (chat in listOf(bob, uwe, eve, hike)) assertTrue(a.unreadable(chat).isEmpty(), chat)
            for (phone in listOf(b, u, e)) for (chat in phone.chats()) assertTrue(phone.unreadable(chat).isEmpty(), "${phone.name} in $chat")

            // Neustart: nichts doppelt, nichts weg, und es geht weiter.
            eventually("alles verschickt") { phones.all { it.store.outbox().isEmpty() } }
            for (phone in phones) phone.stop()
            val history = phones.map { it.history() }
            phones = names.map(::Phone)
            for (phone in phones) phone.fetch()
            phones.forEachIndexed { n, phone -> assertEquals(history[n], phone.history(), "nach dem Neustart bei ${phone.name}") }
            assertEquals(if (keeps) 0 else 1, phones[0].timerNotices(eve).size)
            assertEquals(lost.size, phones[0].unreadable(round).size)
            for (phone in phones) phone.online()
            for ((n, from) in listOf(1 to bob, 3 to eve)) {
                phones[n].client.sendText(anna, "nach dem Neustart")
                eventually("nach dem Neustart von $from") { "nach dem Neustart" in phones[0].texts(from) }
                phones[0].client.sendText(from, "auch nach dem Neustart")
                eventually("auch nach dem Neustart an $from") { "auch nach dem Neustart" in phones[n].texts(anna) }
            }

            // Bis hierher hat niemand etwas eingeschaltet, also teilt auch niemand. Erst auf Wunsch geht es, bei Anna und Bob.
            status.untouched(phones.map { it.container })
            status.use(phones[0].container, phones[1].container, phones.drop(2).map { it.container })

            // Nur wenn alles stimmt.
            for (phone in phones) phone.container.deleteAccount()
            removeEverything()
        } finally {
            for (phone in phones) phone.container.disconnect()
        }
    }

    // --- Hilfen ---

    private fun Phone.timerNotices(chat: String) =
        store.messages(chat).filter { (it.content as? Content.GroupNotice)?.change == Content.GroupChange.TIMER_UNSURE }

    private fun Phone.chats(): List<String> = store.contacts().map { it.username } + store.groups().map { it.chat }

    /** Was in den Chats steht, ohne Zustand und Fristen. Die ändern sich noch, wenn Quittungen kommen. */
    private fun Phone.history(): List<String> = chats().flatMap { chat ->
        (store.messages(chat) + store.reactions(chat)).map { "$chat ${it.outgoing} ${it.id} ${it.sender} ${text(it)}" }
    }

    private fun text(message: StoredMessage) = message.content?.encode()?.decodeToString()

    /** Alles Gespeicherte Feld für Feld, auch was wartet und nirgends zu sehen ist. */
    private fun Phone.inventory(): List<String> = buildList {
        add("Konto ${store.username()} ${store.accountId()} ${store.displayName()} ${digest(key)} ${store.backupCode()}")
        for (it in store.contacts()) add(
            "Kontakt ${it.username} ${it.accountId} ${digest(it.identityKey)} geprüft=${it.verified} neu=${digest(it.pendingIdentityKey)} " +
                "blockiert=${it.blocked} Frist=${it.timer} sichtbar=${it.listed} hatBild=${it.hasPicture} Spitzname=${it.nickname} " +
                "versteckt=${it.hidden} Name=${it.name} Anfrage=${it.request} kenntName=${it.knowsName} Bild=${digest(store.picture(it.username))}",
        )
        for (it in store.groups()) {
            add("Gruppe ${it.id} ${it.name} ${it.members} ${it.admin} ${it.revision} ${it.timer} ${it.status.name} ${it.muted} ${it.hidden} ${it.keys}")
            for (peer in store.groupPeers(it.id)) add("Angaben ${peer.group} ${peer.member} ${peer.report} ${peer.told} ${peer.toldAt} ${peer.dismissed}")
        }
        val shelves = store.contacts().map { "?key:" + it.username } +
            store.groups().flatMap { group -> group.members.map { "?vouch:${group.id}:$it" } + "?${group.id}" + "!${group.id}" }
        for (chat in chats() + shelves) for (it in store.messages(chat) + store.reactions(chat)) add(
            "Nachricht $chat ${it.outgoing} ${it.id} ${it.state.name} ${it.timestamp} gelesen=${it.read} bis=${it.expiresAt} von=${it.sender} ${text(it)}",
        )
        for (it in store.outbox()) add("Postausgang ${it.messageId} ${it.chat} ${it.ciphertext?.type} ${digest(it.ciphertext?.body)}")
    }

    private fun digest(bytes: ByteArray?) =
        bytes?.let { data -> MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) } }

    @Suppress("DEPRECATION")
    private fun version() = context.packageManager.getPackageInfo(context.packageName, 0).versionCode

    private fun removeEverything() {
        val old = context.noBackupFilesDir.listFiles { file -> file.name.startsWith(PREFIX) }.orEmpty()
        for (dir in old) {
            context.deleteSharedPreferences("settings-" + dir.name)
            dir.deleteRecursively()
        }
    }

    /** Der Server begrenzt Anmeldungen je Minute, und beide Handys zählen für ihn als ein Anschluss. */
    private suspend fun <T> patiently(call: suspend () -> T): T {
        repeat(20) {
            try {
                return call()
            } catch (e: ApiRejected) {
                if (e.status != 429) throw e
                delay(5_000)
            }
        }
        return call()
    }

    private companion object {
        const val VERSION_1_17 = 26
        const val VERSION_1_17_1 = 27
        const val VERSION_1_18_1 = 29

        /** Nicht „ui-test“, das räumen die Oberflächentests weg. */
        const val PREFIX = "update-test-"
        const val NAMES = "namen"
        const val LONG = 90_000L
        const val WEEK = 7 * 24 * 60 * 60
        const val SECRET = "Flöz Sonnenschein"
        val IMAGE = ByteArray(60_000) { (it * 31 + it / 256).toByte() }
        val PICTURE = ByteArray(2_000) { (it * 7).toByte() }

        suspend fun eventually(what: String, condition: () -> Boolean) = try {
            withTimeout(LONG) { while (!condition()) delay(100) }
        } catch (e: TimeoutCancellationException) {
            throw AssertionError("nicht eingetreten: $what", e)
        }
    }
}

/** Was erst die neue App kann. Nur mit dem, was es auch in der alten gibt, damit diese Datei dort kompiliert. */
interface AfterUpdate {
    /** Das Update hat bei niemandem etwas eingeschaltet. */
    fun untouched(phones: List<AppContainer>)

    /** Eingeschaltet wirkt es bei [one] und [other], die einander schon geschrieben haben, und bei sonst niemandem. */
    suspend fun use(one: AppContainer, other: AppContainer, uninvolved: List<AppContainer>)
}

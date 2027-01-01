package de.kumpelfunk.server

import de.kumpelfunk.core.backup.BackupCode
import de.kumpelfunk.core.backup.Backups
import de.kumpelfunk.core.client.KumpelfunkClient
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.Ciphertext
import de.kumpelfunk.core.crypto.CryptoEngine
import de.kumpelfunk.core.crypto.Decrypted
import de.kumpelfunk.core.crypto.SignalCryptoEngine
import de.kumpelfunk.core.net.HttpServerApi
import de.kumpelfunk.core.net.ServerApi
import de.kumpelfunk.core.store.ImageFiles
import de.kumpelfunk.core.status.StatusKeys
import de.kumpelfunk.core.store.InMemoryImageFiles
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.KeyUpload
import de.kumpelfunk.core.wire.RegisterRequest
import de.kumpelfunk.core.wire.ServerFrame
import de.kumpelfunk.core.wire.SignedKeysUpload
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Echte Verbindung, in die sich Störungen einbauen lassen. */
internal class FaultyApi(private val real: ServerApi) : ServerApi by real {
    var onIncoming: suspend (ServerFrame) -> ServerFrame? = { it }

    /** Alles, was dieses Handy auf die Leitung gegeben hat. */
    val sent = CopyOnWriteArrayList<ClientFrame>()

    /** Läuft, wenn alle Prüfungen vorbei sind, der Frame aber noch nicht hinaus ist. */
    var beforeSend: (ClientFrame) -> Unit = {}

    /** Diese Frames gehen in eine tote Leitung, ohne dass es jemand merkt. */
    var lost: (ClientFrame) -> Boolean = { false }

    override suspend fun send(frame: ClientFrame) { beforeSend(frame); sent += frame; if (!lost(frame)) real.send(frame) }

    var downloadDelay = 0L

    /** Hängt genau diesen Download auf. */
    var beforeDownload: suspend (String) -> Unit = {}

    /** Das Netz ist weg, ohne dass es jemand merkt: Nichts kommt mehr an. */
    var deaf = false
    var onSignedKeys: () -> Unit = {}
    var uploads = 0
    var duringUpload: () -> Unit = {}

    override suspend fun uploadBlob(data: ByteArray): String { uploads++; duringUpload(); return real.uploadBlob(data) }

    override suspend fun uploadMoment(data: ByteArray): String { uploads++; duringUpload(); return real.uploadMoment(data) }

    val clipSizes = CopyOnWriteArrayList<Int>()
    var beforeClip: suspend () -> Unit = {}
    override suspend fun uploadClip(data: ByteArray): String { uploads++; clipSizes += data.size; beforeClip(); return real.uploadClip(data) }

    var onDeleteBlob: () -> Unit = {}
    override suspend fun deleteBlob(id: String) { onDeleteBlob(); real.deleteBlob(id) }

    var logins = 0
    override suspend fun login(username: String, sign: (ByteArray) -> ByteArray) =
        if (offline) throw IOException("offline") else real.login(username, sign).also { logins++ }


    override suspend fun uploadSignedKeys(keys: SignedKeysUpload) { onSignedKeys(); real.uploadSignedKeys(keys) }

    var offline = false

    override suspend fun deleteAccount() = if (offline) throw IOException("offline") else real.deleteAccount()

    var afterRegister: () -> Unit = {}
    var afterInvite: () -> Unit = {}
    override suspend fun createInvite(code: String) = real.createInvite(code).also { afterInvite() }
    var onBundle: (KeyBundle) -> KeyBundle = { it }

    override suspend fun register(request: RegisterRequest) = real.register(request).also { afterRegister() }
    var afterRestore: () -> Unit = {}
    override suspend fun restoreAccount(username: String, authKey: ByteArray, keys: KeyUpload, sign: (ByteArray) -> ByteArray) =
        real.restoreAccount(username, authKey, keys, sign).also { afterRestore() }
    override suspend fun keyBundle(username: String) = onBundle(real.keyBundle(username))

    val downloads = CopyOnWriteArrayList<String>()

    override suspend fun downloadBlob(id: String, max: Long): ByteArray {
        if (offline) throw IOException("offline")
        downloads += id
        beforeDownload(id)
        delay(downloadDelay)
        return real.downloadBlob(id, max)
    }

    override suspend fun connect(onOpen: suspend () -> Unit, onFrame: suspend (ServerFrame) -> Unit) =
        real.connect(onOpen) { frame -> if (!deaf) onIncoming(frame)?.let { onFrame(it) } }
}

/** Bilder auf dem Handy, mit Eingriff genau beim Schreiben und beim Auflisten. */
internal class WatchedImages(private val real: ImageFiles = InMemoryImageFiles()) : ImageFiles by real {
    var afterWrite: () -> Unit = {}
    var beforeNames: () -> Unit = {}
    override fun write(name: String, jpeg: ByteArray) { real.write(name, jpeg); afterWrite() }
    override fun names(): Set<String> { beforeNames(); return real.names() }
}

internal class Device(test: ServerTest, val name: String) {
    var beforeSave: () -> Unit = {}

    /** Der Eintrag zum Status dieses Kontakts lässt sich nicht lesen, bis er überschrieben oder gelöscht wird. */
    @Volatile var unreadableStatus: String? = null

    /** Läuft einmal gleich nach der nächsten Transaktion, auch nach einer gescheiterten. */
    @Volatile var afterTransaction: (() -> Unit)? = null
    var unreadableMessages = false
    val contactedAsked = AtomicInteger()

    /** Der Vermerk über schon gesendete „abwesend“-Zettel ist kein JSON. */
    @Volatile var unreadableSent = false

    /** Läuft einmal, nachdem das Aufräumen die Nachrichten gelesen hat. */
    var afterMessagesRead: (() -> Unit)? = null
    val store = object : InMemoryKumpelfunkStore() {
        override fun saveMessage(message: StoredMessage) { beforeSave(); super.saveMessage(message) }
        override fun forEachMessage(visit: (chat: String, outgoing: Boolean, id: String) -> Unit) {
            if (unreadableMessages) error("unlesbar") else {
                super.forEachMessage(visit)
                afterMessagesRead?.let { afterMessagesRead = null; it() }
            }
        }
        override fun <T> transaction(block: () -> T): T = try {
            super.transaction(block)
        } finally {
            afterTransaction?.let { afterTransaction = null; it() }
        }
        /** Fragt nur der Status, einmal je Kontakt ohne Schlüssel. */
        override fun hasContacted(chat: String) = super.hasContacted(chat).also { contactedAsked.incrementAndGet() }
        override fun statusKeys(username: String) = if (username == unreadableStatus) error("unlesbar") else super.statusKeys(username)

        override fun get(kind: Kind, key: String) =
            if (unreadableSent && key == "statusSent") "kein json".toByteArray() else super.get(kind, key)

        /** Wie beim Lesen aus der Datenbank: Eine kaputte Zeile verdirbt auch die ganze Liste. */
        override fun allStatusKeys() = super.allStatusKeys().also { all -> check(all.none { it.username == unreadableStatus }) { "unlesbar" } }
        override fun saveStatusKeys(keys: StatusKeys) {
            super.saveStatusKeys(keys)
            if (keys.username == unreadableStatus) unreadableStatus = null
        }
        override fun deleteStatusKeys(username: String) {
            super.deleteStatusKeys(username)
            if (username == unreadableStatus) unreadableStatus = null
        }
    }
    val images = WatchedImages()
    val api = FaultyApi(HttpServerApi(test.http) { "http://localhost" })

    /** Alles, was dieses Handy entschlüsseln konnte, auch was die App nie anzeigt. */
    val opened = CopyOnWriteArrayList<String>()
    private val clock = test.clock
    private fun newCrypto(real: CryptoEngine = SignalCryptoEngine(store, clock)) = object : CryptoEngine by real {
        override fun decrypt(username: String, message: Ciphertext) = real.decrypt(username, message).also { opened += it.decodeToString() }
    }
    private var crypto: CryptoEngine = newCrypto()
    var backups = Backups(store, crypto, images, clock)
        private set

    /** Vergangene Zeit dieses Handys, unabhängig von der Uhr. */
    @Volatile var elapsed = 0L
    private fun newClient() = KumpelfunkClient(
        store, crypto, api, images, clock, busyRetryMillis = 300, elapsedMillis = { elapsed }, statusTickMillis = 50,
    )
    var client = newClient()
        private set

    /** Android hat die App beendet: Nur was gespeichert ist, bleibt. */
    suspend fun reopen() {
        stop()
        crypto = newCrypto()
        backups = Backups(store, crypto, images, clock)
        client = newClient()
    }
    private var job: Job? = null

    fun start(scope: CoroutineScope) = apply { job = scope.launch(Dispatchers.Default) { client.run() } }
    suspend fun stop() { job?.cancelAndJoin(); job = null }

    fun received(from: String) = store.messages(from).filter { !it.outgoing }
    fun texts(from: String) = received(from).map { (it.content as? Content.Text)?.text }
    fun sent(to: String) = store.messages(to).filter { it.outgoing }
}

internal fun e2e(limits: Limits = Limits(), block: suspend ServerTest.(CoroutineScope) -> Unit) = serverTest(limits) {
    coroutineScope {
        block(this)
        coroutineContext[Job]!!.children.forEach { it.cancel() }
    }
}

internal suspend fun ServerTest.device(name: String, code: String = invite()) =
    Device(this, name).also { it.client.register(code, name) }

internal suspend fun eventually(what: String, seconds: Int = 10, condition: () -> Boolean) = withContext(Dispatchers.Default) {
    try {
        withTimeout(seconds * 1_000L) { while (!condition()) delay(20) }
    } catch (_: Exception) {
        error("nicht eingetreten: $what")
    }
}

/**
 * Alles Verschickte ist beim Gegenüber verarbeitet und quittiert, nichts wartet mehr. Erst dann darf ein Test hinter
 * den laufenden Apps in die Speicher greifen: Schon der Name nach dem Hinzufügen bringt sonst eine Sitzung zurück.
 */
internal suspend fun settled(vararg devices: Device) = eventually("Ruhe") {
    fun quiet() = devices.all { device ->
        val done = device.api.sent.mapNotNull { (it as? ClientFrame.ReceiptAck)?.id }.toSet()
        // Ohne Empfänger ist es nur eine Nachfrage des Status beim Server, dafür gibt es keine Quittung.
        device.store.outbox().isEmpty() && device.api.sent.all { it !is ClientFrame.Send || it.to.isEmpty() || it.id in done }
    }
    fun count() = devices.map { it.api.sent.size }
    // Zweimal, denn die letzte Nachricht des einen kann beim anderen noch eine auslösen.
    val before = count()
    quiet() && quiet() && count() == before
}

internal fun states(messages: List<StoredMessage>) = messages.map { it.state }.toSet()

internal fun Device.group(chat: String) = store.group(chat.substring(1))
internal fun Device.groupTexts(chat: String) =
    store.messages(chat).mapNotNull { message -> (message.content as? Content.Text)?.let { (message.sender ?: "ich") to it.text } }
internal fun Device.changes(chat: String) =
    store.messages(chat).mapNotNull { (it.content as? Content.GroupNotice)?.change }

/** Anna kennt alle, alle kennen Anna, aber sonst niemand niemanden. */
internal suspend fun ServerTest.people(scope: CoroutineScope, vararg names: String): List<Device> {
    val all = names.map { device(it).start(scope) }
    for (other in all.drop(1)) {
        all[0].client.addContact(other.name)
        other.client.addContact(all[0].name)
    }
    return all
}

/** Schickt an der App vorbei, was ein verändertes Programm schicken könnte. */
internal fun Device.forge(to: String, group: String, id: String, content: Content) {
    // Sonst überschreibt die gleichzeitig sendende App den Eintrag.
    store.transaction {
        store.saveMessage(StoredMessage(id, to, true, Content.InGroup(group, id, content), MessageState.WAITING, 1, true))
        store.putOutbox(OutboxItem(id, to, null))
    }
    client.retryNow()
}

private fun Decrypted.decodeToString() = plain.decodeToString()

internal val testCode = BackupCode.create()

internal fun Device.backup(extras: Map<String, ByteArray> = emptyMap()) =
    ByteArrayOutputStream().also { backups.write(it, testCode, extras) }.toByteArray()

internal fun ServerTest.empty(name: String) = Device(this, name)

/** Bob hat Anna als Kontakt, dann meldet sich unter ihrem Namen ein fremder Schlüssel. */
internal suspend fun ServerTest.replaced(anna: Device, scope: CoroutineScope): Device {
    anna.stop()
    Accounts(db, clock, NameHash.load(dir)).revoke("anna")
    return device("anna").start(scope).also { it.client.addContact("bob") }
}

/** Kleinstes MP4, das der Reiniger annimmt, mit [secret] als versteckter Angabe und [size] Bytes Bilddaten. */
internal fun mp4(secret: String, size: Int = 10): ByteArray {
    fun box(type: String, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { all, part -> all + part }
        return java.nio.ByteBuffer.allocate(8).putInt(8 + body.size).put(type.toByteArray()).array() + body
    }
    val handler = box("hdlr", ByteArray(8), "vide".toByteArray(), ByteArray(13))
    return box("moov", box("udta", secret.toByteArray()), box("trak", box("mdia", handler))) + box("mdat", ByteArray(size) { 7 })
}

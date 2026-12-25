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
import de.kumpelfunk.core.store.InMemoryImageFiles
import de.kumpelfunk.core.store.InMemoryKumpelfunkStore
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.KeyUpload
import de.kumpelfunk.core.wire.RegisterRequest
import de.kumpelfunk.core.wire.ServerFrame
import de.kumpelfunk.core.wire.SignedKeysUpload
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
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

    var downloadDelay = 0L

    /** Das Netz ist weg, ohne dass es jemand merkt: Nichts kommt mehr an. */
    var deaf = false
    var onSignedKeys: () -> Unit = {}
    var uploads = 0
    var duringUpload: () -> Unit = {}

    override suspend fun uploadBlob(data: ByteArray): String { uploads++; duringUpload(); return real.uploadBlob(data) }

    override suspend fun login(username: String, sign: (ByteArray) -> ByteArray) =
        if (offline) throw IOException("offline") else real.login(username, sign)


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

    override suspend fun downloadBlob(id: String): ByteArray {
        if (offline) throw IOException("offline")
        delay(downloadDelay)
        return real.downloadBlob(id)
    }

    override suspend fun connect(onOpen: suspend () -> Unit, onFrame: suspend (ServerFrame) -> Unit) =
        real.connect(onOpen) { frame -> if (!deaf) onIncoming(frame)?.let { onFrame(it) } }
}

internal class Device(test: ServerTest, val name: String) {
    var beforeSave: () -> Unit = {}
    val store = object : InMemoryKumpelfunkStore() {
        override fun saveMessage(message: StoredMessage) { beforeSave(); super.saveMessage(message) }
    }
    val images = InMemoryImageFiles()
    val api = FaultyApi(HttpServerApi(test.http) { "http://localhost" })

    /** Alles, was dieses Handy entschlüsseln konnte, auch was die App nie anzeigt. */
    val opened = CopyOnWriteArrayList<String>()
    private val crypto = object : CryptoEngine by SignalCryptoEngine(store, test.clock) {
        private val real = SignalCryptoEngine(store, test.clock)
        override fun decrypt(username: String, message: Ciphertext) = real.decrypt(username, message).also { opened += it.decodeToString() }
    }
    val backups = Backups(store, crypto, images, test.clock)
    val client = KumpelfunkClient(store, crypto, api, images, test.clock, busyRetryMillis = 300)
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

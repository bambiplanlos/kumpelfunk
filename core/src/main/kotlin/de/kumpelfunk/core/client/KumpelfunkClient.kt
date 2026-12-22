package de.kumpelfunk.core.client

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.BlobCipher
import de.kumpelfunk.core.crypto.Ciphertext
import de.kumpelfunk.core.crypto.CryptoEngine
import de.kumpelfunk.core.crypto.IdentityChangedException
import de.kumpelfunk.core.crypto.InvalidBundleException
import de.kumpelfunk.core.crypto.SessionExpiredException
import de.kumpelfunk.core.crypto.UndecryptableException
import de.kumpelfunk.core.net.ApiRejected
import de.kumpelfunk.core.net.ServerApi
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.ImageFiles
import de.kumpelfunk.core.store.KumpelfunkStore
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.currentReactions
import de.kumpelfunk.core.store.imageName
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ErrorCodes
import de.kumpelfunk.core.wire.ReceiptKind
import de.kumpelfunk.core.wire.RegisterRequest
import de.kumpelfunk.core.wire.ServerFrame
import de.kumpelfunk.core.wire.Username
import de.kumpelfunk.core.wire.WireJson
import java.io.IOException
import java.security.MessageDigest
import java.time.Clock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

enum class ConnectionState { OFFLINE, CONNECTING, ONLINE, ACCOUNT_REVOKED }

class ContactException(val reason: Reason) : Exception(reason.name) {
    enum class Reason { INVALID_NAME, OWN_NAME, UNKNOWN_USER, KEY_MISMATCH }
}

class ImageTooLargeException : Exception("image too large")

private class FetchedEverything : Exception()
private class Yielded : Exception()
private class Reconnect : Exception()

private class InFlight(val account: String, val chat: String)

/** Bild oder Sprachnachricht ist auf dem Server abgelaufen oder beschädigt. */
class AttachmentUnavailableException : Exception("attachment unavailable")

/**
 * Sendet und empfängt zuverlässig: Alles wird zuerst gespeichert, dann verschickt, und erst nach
 * dem Speichern bestätigt. Methoden greifen auf den Speicher zu und gehören nicht in den UI-Thread.
 */
class KumpelfunkClient(
    private val store: KumpelfunkStore,
    private val crypto: CryptoEngine,
    private val api: ServerApi,
    private val images: ImageFiles,
    private val clock: Clock,
    private val busyRetryMillis: Long = 60_000,
) {
    private val connectionState = MutableStateFlow(ConnectionState.OFFLINE)
    val connection: StateFlow<ConnectionState> = connectionState.asStateFlow()

    private val incomingMessages = MutableSharedFlow<StoredMessage>(extraBufferCapacity = 64)
    val incoming: SharedFlow<StoredMessage> = incomingMessages.asSharedFlow()

    private val outboxWake = Channel<Unit>(Channel.CONFLATED)
    private val imageLoading = Mutex()

    /** Es gibt immer höchstens eine Verbindung. */
    private val connecting = Mutex()
    @Volatile private var appWaiting = false
    private val reconnect = Channel<Unit>(Channel.CONFLATED)
    private val drains = MutableStateFlow(0)
    private val pushState = MutableStateFlow<Boolean?>(null)

    /** Ob der Server dieses Handy wecken kann, null vor der ersten Verbindung. */
    val pushRegistered: StateFlow<Boolean?> = pushState.asStateFlow()

    private val drainedEvents = MutableSharedFlow<Boolean>(extraBufferCapacity = 8)

    /** Nichts wartet mehr. Der Wert sagt, ob der Server dieses Handy wecken kann. */
    val drained: SharedFlow<Boolean> = drainedEvents.asSharedFlow()
    @Volatile private var lastActivity = 0L
    private val working = AtomicInteger()
    private val retry = Channel<Unit>(Channel.CONFLATED)

    /** Gesendet, aber noch nicht angenommen. Gilt je Verbindung. */
    private val inFlight = ConcurrentHashMap<String, InFlight>()

    /** Chats, in denen gerade eine Nachricht unterwegs ist oder der Server um Geduld bittet. */
    private val occupied: MutableSet<String> = ConcurrentHashMap.newKeySet()

    suspend fun register(inviteCode: String, username: String) {
        check(store.username() == null) { "already registered" }
        val name = Username.normalize(username) ?: throw ContactException(ContactException.Reason.INVALID_NAME)
        // Ging nur die Antwort verloren, kennt der Server das Konto schon. Dann zählen dieselben Schlüssel.
        val pending = store.pendingRegistration()
            ?.let { WireJson.decodeFromString(RegisterRequest.serializer(), it.decodeToString()) }
            ?.takeIf { it.username == name }
        val request = if (pending != null) {
            RegisterRequest(inviteCode.trim(), name, pending.authKey, pending.keys)
        } else store.transaction {
            val keys = crypto.createAccountKeys(clock.millis())
            RegisterRequest(inviteCode.trim(), name, crypto.authPublicKey(), keys).also {
                store.savePendingRegistration(WireJson.encodeToString(RegisterRequest.serializer(), it).toByteArray())
            }
        }
        store.saveAccount(name, api.register(request).accountId)
    }

    // --- Kontakte ---

    suspend fun addContact(username: String, scannedKey: ByteArray? = null): Contact {
        val name = Username.normalize(username) ?: throw ContactException(ContactException.Reason.INVALID_NAME)
        if (name == store.username()) throw ContactException(ContactException.Reason.OWN_NAME)
        if (store.contact(name)?.identityKey == null) {
            val bundle = try {
                authorized { api.keyBundle(name) }
            } catch (e: ApiRejected) {
                if (e.status == 404) throw ContactException(ContactException.Reason.UNKNOWN_USER) else throw e
            }
            if (scannedKey != null && !scannedKey.contentEquals(bundle.identityKey)) {
                throw ContactException(ContactException.Reason.KEY_MISMATCH)
            }
            store.transaction {
                crypto.startSession(name, bundle)
                store.saveContact(store.contact(name)!!.copy(accountId = bundle.accountId))
            }
        }
        if (scannedKey != null && !verifyScan(name, scannedKey)) {
            throw ContactException(ContactException.Reason.KEY_MISMATCH)
        }
        return store.contact(name)!!
    }

    /** true und „geprüft“, wenn der gescannte Schlüssel der aktuell verwendete ist. */
    fun verify(username: String, scannedKey: ByteArray): Boolean = store.transaction {
        val contact = store.contact(username)
        val matches = contact?.pendingIdentityKey == null && contact?.identityKey.contentEquals(scannedKey)
        if (matches) store.saveContact(contact!!.copy(verified = true))
        matches
    }

    /**
     * Wie [verify], erkennt aber auch ein neues Handy: Stimmt der gescannte Schlüssel mit dem aktuellen
     * des Kontos überein, wird er übernommen. Sicherer als ein Scan vor Ort geht es nicht.
     */
    suspend fun verifyScan(username: String, scannedKey: ByteArray): Boolean {
        if (verify(username, scannedKey)) return true
        if (!store.contact(username)?.pendingIdentityKey.contentEquals(scannedKey)) {
            val current = authorized { api.keyBundle(username) }.identityKey
            if (!current.contentEquals(scannedKey)) return false
            store.transaction {
                val contact = store.contact(username) ?: Contact(username)
                store.saveContact(contact.copy(pendingIdentityKey = scannedKey, verified = false))
            }
        }
        return confirmNewKey(username) && verify(username, scannedKey)
    }

    /**
     * Übernimmt den neuen Schlüssel und verschickt wartende Nachrichten. false, wenn sich der
     * Schlüssel inzwischen noch einmal geändert hat und erneut bestätigt werden muss.
     */
    suspend fun confirmNewKey(username: String): Boolean {
        val bundle = authorized { api.keyBundle(username) }
        val accepted = store.transaction {
            val contact = store.contact(username) ?: return@transaction false
            val pending = contact.pendingIdentityKey ?: return@transaction true
            when {
                bundle.identityKey.contentEquals(pending) -> {
                    crypto.acceptIdentity(username, pending)
                    if (!crypto.hasSession(username)) crypto.startSession(username, bundle)
                    store.saveContact(store.contact(username)!!.copy(accountId = bundle.accountId))
                }
                bundle.identityKey.contentEquals(contact.identityKey) ->
                    store.saveContact(contact.copy(pendingIdentityKey = null, accountId = bundle.accountId))
                else -> {
                    store.saveContact(contact.copy(pendingIdentityKey = bundle.identityKey))
                    return@transaction false
                }
            }
            for (item in store.outbox()) {
                if (item.chat == username) store.setState(item.messageId, MessageState.WAITING)
            }
            true
        }
        outboxWake.trySend(Unit)
        return accepted
    }

    /** Braucht Netz, denn erst der Server hält Nachrichten wirklich auf. */
    suspend fun setBlocked(username: String, blocked: Boolean) {
        try {
            authorized { api.setBlocked(username, blocked) }
        } catch (e: ApiRejected) {
            if (e.status != 404) throw e // Das Konto gibt es nicht mehr, es genügt, sich den Namen zu merken.
        }
        store.transaction {
            store.saveContact((store.contact(username) ?: Contact(username)).copy(blocked = blocked))
        }
    }

    /** Löscht Nachrichten und Bilder eines Chats auf diesem Handy. Der Kontakt bleibt. */
    fun deleteChat(username: String) {
        val messages = store.messages(username)
        store.deleteMessages(username)
        for (message in messages) images.delete(imageName(message.chat, message.outgoing, message.id))
    }

    /** Ab jetzt läuft bei selbstlöschenden Nachrichten die Zeit. */
    fun markRead(chat: String) = store.transaction {
        for (message in store.messages(chat) + store.reactions(chat)) {
            if (!message.read) store.saveMessage(startExpiry(message.copy(read = true)))
        }
    }

    /** Gilt für neue Nachrichten in beide Richtungen. Das Gegenüber erfährt davon. */
    fun setTimer(username: String, seconds: Int?) {
        require(seconds == null || seconds > 0) { "invalid timer" }
        requireNotBlocked(username)
        store.transaction {
            val contact = store.contact(username) ?: Contact(username)
            if (contact.timer == seconds) return@transaction
            store.saveContact(contact.copy(timer = seconds))
            enqueue(username, Content.Timer(seconds))
        }
    }

    fun deleteExpired() {
        val messages = store.transaction { store.expired(clock.millis()).onEach(store::deleteMessage) }
        for (message in messages) images.delete(imageName(message.chat, message.outgoing, message.id))
    }

    private fun startExpiry(message: StoredMessage): StoredMessage {
        // Die Angabe kommt vom Absender und kann Unsinn sein.
        val seconds = message.content?.expiresAfter?.takeIf { it > 0 } ?: return message
        return if (message.expiresAt != null) message else message.copy(expiresAt = clock.millis() + seconds * 1000L)
    }

    private fun timer(username: String) = store.contact(username)?.timer

    // --- Konto ---

    /** Erst der Server, dann das Handy: Scheitert der Server, bleibt alles, wie es war. */
    suspend fun deleteAccount() {
        try {
            authorized { api.deleteAccount() }
        } catch (e: ApiRejected) {
            // Beim letzten Versuch unterbrochen: Auf dem Server gibt es das Konto schon nicht mehr.
            if (e.status != 401) throw e
        }
        resetLocal()
    }

    /** Macht die App wieder frisch, z. B. nachdem das Konto gesperrt wurde. Verbindung vorher beenden. */
    fun resetLocal() {
        store.wipe()
        images.clear()
        connectionState.value = ConnectionState.OFFLINE
    }

    // --- Senden ---

    suspend fun sendText(to: String, text: String, replyTo: String? = null): String {
        require(text.isNotBlank() && text.length <= MAX_TEXT) { "invalid text length" }
        requireNotBlocked(to)
        return enqueue(to, Content.Text(text, timer(to), replyTo))
    }

    suspend fun sendImage(to: String, jpeg: ByteArray, width: Int, height: Int, replyTo: String? = null): String {
        if (jpeg.size > MAX_ATTACHMENT) throw ImageTooLargeException()
        val image = Content.Image(NOT_UPLOADED, ByteArray(0), ByteArray(0), jpeg.size, width, height, timer(to), replyTo)
        return sendAttachment(to, jpeg, image)
    }

    suspend fun sendVoice(to: String, audio: ByteArray, durationMillis: Int, replyTo: String? = null): String {
        require(audio.isNotEmpty() && audio.size <= MAX_ATTACHMENT && durationMillis > 0) { "invalid recording" }
        val voice = Content.Voice(NOT_UPLOADED, ByteArray(0), ByteArray(0), audio.size, durationMillis, timer(to), replyTo)
        return sendAttachment(to, audio, voice)
    }

    /** Hochgeladen wird erst beim Senden, deshalb fehlt in [content] die Kennung noch. */
    private fun sendAttachment(to: String, data: ByteArray, content: Content.Attachment): String {
        requireNotBlocked(to)
        val id = UUID.randomUUID().toString()
        images.write(imageName(to, true, id), data)
        return enqueue(to, content, id)
    }

    /** Setzt oder ersetzt die eigene Reaktion. Dieselbe noch einmal nimmt sie zurück. */
    fun react(chat: String, target: String, emoji: String) {
        require(emoji in Content.REACTIONS) { "unknown reaction" }
        requireNotBlocked(chat)
        store.transaction {
            if (store.messages(chat).none { it.id == target }) return@transaction
            val current = currentReactions(store.reactions(chat))[target]?.own
            enqueue(chat, Content.Reaction(target, emoji.takeIf { it != current }))
        }
    }

    private fun requireNotBlocked(username: String) =
        require(store.contact(username)?.blocked != true) { "contact is blocked" }

    /** Nur für nicht zugestellte Nachrichten, alles andere bleibt unverändert. */
    fun resend(messageId: String) {
        store.transaction {
            val message = store.outgoing(messageId) ?: return@transaction
            if (message.state != MessageState.NOT_DELIVERED) return@transaction
            store.saveMessage(
                message.copy(content = message.content?.let(::withoutUpload), state = MessageState.WAITING, expiresAt = null),
            )
            store.putOutbox(OutboxItem(message.id, message.chat, null))
        }
        outboxWake.trySend(Unit)
    }

    /** Eine früher hochgeladene Datei kann abgelaufen sein, also wird sie beim Senden neu hochgeladen. */
    private fun withoutUpload(content: Content): Content =
        if (content is Content.Attachment) content.withBlob(NOT_UPLOADED, ByteArray(0), ByteArray(0)) else content

    /** Lädt Bild oder Sprachnachricht einmalig vom Server und danach nur noch vom Gerät. */
    suspend fun loadAttachment(message: StoredMessage): ByteArray {
        val name = imageName(message.chat, message.outgoing, message.id)
        images.read(name)?.let { return it }
        // Nur ein Abruf zur Zeit: Der erste löscht die Datei vom Server, der zweite fände nichts mehr.
        return imageLoading.withLock { images.read(name) ?: download(message, name) }
    }

    private suspend fun download(message: StoredMessage, name: String): ByteArray {
        val content = message.content as? Content.Attachment
        if (message.outgoing || content == null || !BLOB_ID.matches(content.blobId)) throw AttachmentUnavailableException()
        val data = try {
            authorized { api.downloadBlob(content.blobId) }
        } catch (e: ApiRejected) {
            if (e.status == 404) throw AttachmentUnavailableException() else throw e
        }
        if (!sha256(data).contentEquals(content.sha256)) throw AttachmentUnavailableException()
        val plain = try {
            BlobCipher.decrypt(content.key, data)
        } catch (_: UndecryptableException) {
            throw AttachmentUnavailableException()
        }
        images.write(name, plain)
        try {
            api.deleteBlob(content.blobId)
        } catch (_: ApiRejected) {
        } catch (_: IOException) {
            // Der Server löscht es spätestens nach 30 Tagen selbst.
        }
        return plain
    }

    private suspend fun upload(message: StoredMessage, content: Content.Attachment) {
        val plain = images.read(imageName(message.chat, true, message.id)) ?: throw AttachmentUnavailableException()
        val (key, data) = BlobCipher.encrypt(plain)
        val blobId = authorized { api.uploadBlob(data) }
        store.saveMessage(message.copy(content = content.withBlob(blobId, key, sha256(data))))
    }

    private fun sha256(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)

    private fun outgoing(item: OutboxItem) =
        checkNotNull(store.outgoing(item.messageId))

    private fun enqueue(to: String, content: Content, id: String = UUID.randomUUID().toString()): String {
        store.transaction {
            store.saveMessage(StoredMessage(id, to, true, content, MessageState.WAITING, clock.millis(), read = true))
            store.putOutbox(OutboxItem(id, to, null))
        }
        outboxWake.trySend(Unit)
        return id
    }

    private suspend fun flushOutbox() {
        val skipped = mutableSetOf<String>()
        for (item in store.outbox()) {
            // Je Chat nur eine Nachricht zur Zeit, sonst könnte eine spätere eine abgewiesene überholen.
            if (item.chat in skipped || item.chat in occupied) continue
            val frame = prepare(item)
            if (frame == null) {
                // Reihenfolge wahren: Nach einer wartenden Nachricht keine spätere vorziehen.
                if (store.outbox().any { it.messageId == item.messageId }) skipped += item.chat
                continue
            }
            inFlight[item.messageId] = InFlight(frame.toAccountId, item.chat)
            occupied += item.chat
            api.send(frame)
        }
    }

    /** null, wenn die Nachricht gerade nicht gesendet werden kann. */
    private suspend fun prepare(item: OutboxItem): ClientFrame.Send? {
        try {
            if (store.contact(item.chat)?.pendingIdentityKey != null) throw IdentityChangedException(item.chat)
            ensureSession(item.chat)
            val message = outgoing(item)
            if (message.content is Content.Attachment && message.content.blobId == NOT_UPLOADED) upload(message, message.content)
            return store.transaction {
                val ciphertext = item.ciphertext ?: run {
                    crypto.encrypt(item.chat, outgoing(item).content!!.encode())
                        .also { store.putOutbox(OutboxItem(item.messageId, item.chat, it)) }
                }
                val account = store.contact(item.chat)!!.accountId!!
                ClientFrame.Send(item.messageId, item.chat, account, ciphertext.type, ciphertext.body)
            }
        } catch (_: IdentityChangedException) {
            block(item.chat)
        } catch (_: AttachmentUnavailableException) {
            fail(item.messageId)
        } catch (_: InvalidBundleException) {
            // Das Konto des Empfängers ist defekt. Das darf andere Chats nicht aufhalten.
            fail(item.messageId)
        } catch (_: SessionExpiredException) {
            crypto.endSession(item.chat)
            return prepare(item)
        } catch (e: ApiRejected) {
            if (e.status != 404) throw e
            fail(item.messageId)
        } catch (e: RuntimeException) {
            // Ein Fehler in einem Chat darf die anderen nicht aufhalten. Die Nachricht wartet weiter.
            if (e is CancellationException) throw e
        }
        return null
    }

    private suspend fun ensureSession(username: String) {
        if (store.contact(username)?.accountId != null && crypto.hasSession(username)) return
        val bundle = authorized { api.keyBundle(username) }
        val changed = store.transaction {
            val known = store.contact(username)?.identityKey
            val sameKey = known != null && known.contentEquals(bundle.identityKey)
            if (!sameKey || !crypto.hasSession(username)) {
                // Der Schlüsselwechsel muss gespeichert bleiben, also nicht aus der Transaktion werfen.
                try {
                    crypto.startSession(username, bundle)
                } catch (_: IdentityChangedException) {
                    return@transaction true
                }
            }
            store.saveContact(store.contact(username)!!.copy(accountId = bundle.accountId))
            false
        }
        if (changed) throw IdentityChangedException(username)
    }

    private fun block(chat: String) = store.transaction {
        for (item in store.outbox()) {
            if (item.chat != chat) continue
            store.putOutbox(OutboxItem(item.messageId, chat, null))
            val message = outgoing(item)
            store.saveMessage(message.copy(content = message.content?.let(::withoutUpload)))
            store.setState(item.messageId, MessageState.BLOCKED_KEY_CHANGE)
        }
    }

    private fun fail(id: String) = finish(id, MessageState.NOT_DELIVERED)

    private fun finish(id: String, state: MessageState) = store.transaction {
        store.setState(id, state)
        if (state != MessageState.NOT_DELIVERED) store.outgoing(id)?.let { store.saveMessage(startExpiry(it)) }
        store.removeOutbox(id)
    }

    // --- Verbindung ---

    /** Verbindung sofort neu versuchen, z. B. wenn das Netz wieder da ist. */
    fun retryNow() { retry.trySend(Unit) }

    /** Hält die Verbindung, bis die Coroutine endet oder das Konto gesperrt wurde. */
    suspend fun run() {
        // Die geöffnete App hat Vorrang, ein laufendes Abholen gibt die Verbindung dann sofort frei.
        appWaiting = true
        try {
            connecting.lock()
        } finally {
            appWaiting = false
        }
        try {
            stayConnected()
        } finally {
            connecting.unlock()
        }
    }

    private suspend fun stayConnected() {
        var wait = 1L
        var loginFailures = 0
        while (true) {
            connectionState.value = ConnectionState.CONNECTING
            try {
                session {
                    loginFailures = 0
                    launch { delay(STABLE_MILLIS); wait = 1 }
                    launch {
                        reconnect.receive()
                        throw Reconnect()
                    }
                }
            } catch (_: Reconnect) {
                currentCoroutineContext().ensureActive()
                continue
            } catch (e: Exception) {
                // Auch unerwartete Fehler führen nur zu einem neuen Versuch, nie zum Absturz.
                currentCoroutineContext().ensureActive()
                if (e is ApiRejected && e.status == 401 && ++loginFailures >= MAX_LOGIN_FAILURES) {
                    connectionState.value = ConnectionState.ACCOUNT_REVOKED
                    return
                }
            } finally {
                if (connectionState.value != ConnectionState.ACCOUNT_REVOKED) {
                    connectionState.value = ConnectionState.OFFLINE
                }
            }
            withTimeoutOrNull(wait * 1_000) { retry.receive() }
            wait = (wait * 2).coerceAtMost(MAX_WAIT_SECONDS)
        }
    }

    /** Nach einem Netzwechsel hängt die alte Verbindung oft unbemerkt am verschwundenen Netz. */
    fun networkChanged() {
        if (connectionState.value == ConnectionState.ONLINE) reconnect.trySend(Unit) else retryNow()
    }

    /**
     * Nach einem Weckruf: verbinden, alles abholen und verschicken, dann wieder trennen.
     * true nur, wenn der Server gemeldet hat, dass nichts mehr wartet. Besteht schon eine Verbindung,
     * wird sie erneuert: Wer geweckt wird, hat über die alte offenbar nichts bekommen.
     */
    suspend fun fetchOnce(timeout: Duration, idleMillis: Long = 500): Boolean {
        val before = drains.value
        if (connecting.isLocked) networkChanged()
        withTimeoutOrNull(timeout) {
            while (drains.value == before) {
                if (appWaiting || !connecting.tryLock()) {
                    delay(50)
                    continue
                }
                val yielded = try {
                    fetchLocked(before, idleMillis)
                } finally {
                    connecting.unlock()
                }
                if (!yielded) break
            }
        }
        return drains.value != before
    }

    /** true, wenn die App geöffnet wurde und übernehmen will. */
    private suspend fun fetchLocked(before: Int, idleMillis: Long): Boolean = try {
        coroutineScope {
            val watcher = launch {
                while (!appWaiting && !everythingDone(before, idleMillis)) delay(50)
                throw if (appWaiting) Yielded() else FetchedEverything()
            }
            session { }
            watcher.cancel()
        }
        false
    } catch (_: Yielded) {
        true
    } catch (_: FetchedEverything) {
        false
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        false
    } finally {
        connectionState.value = ConnectionState.OFFLINE
    }

    private fun everythingDone(before: Int, idleMillis: Long) =
        drains.value != before && working.get() == 0 && inFlight.isEmpty() && idleSince() >= idleMillis

    private fun idleSince() = (System.nanoTime() - lastActivity) / 1_000_000

    /** Eine Verbindung von der Anmeldung bis zum Abriss. */
    private suspend fun session(onOnline: CoroutineScope.() -> Unit) {
        login()
        coroutineScope {
            inFlight.clear()
            occupied.clear()
            reconnect.tryReceive() // Ein alter Wunsch gilt nicht für die neue Verbindung.
            api.connect(
                onOpen = {
                    connectionState.value = ConnectionState.ONLINE
                    onOnline()
                    launch { renewKeys() }
                    launch {
                        while (true) {
                            work { flushOutbox() }
                            outboxWake.receive()
                        }
                    }
                },
                onFrame = {
                    lastActivity = System.nanoTime()
                    work { handle(it) }
                },
            )
            coroutineContext.job.cancelChildren()
        }
    }

    /** Solange gearbeitet wird, trennt sich [fetchOnce] nicht. */
    private suspend fun <T> work(block: suspend () -> T): T {
        working.incrementAndGet()
        try {
            return block()
        } finally {
            lastActivity = System.nanoTime()
            working.decrementAndGet()
        }
    }

    suspend fun setPushToken(token: String?) = authorized { api.setPushToken(token) }

    private suspend fun renewKeys() {
        val keys = crypto.rotateSignedKeys(clock.millis()) ?: return
        authorized { api.uploadSignedKeys(keys) }
        crypto.signedKeysUploaded(clock.millis())
    }

    private suspend fun login() {
        val username = checkNotNull(store.username()) { "not registered" }
        api.login(username) { nonce -> crypto.signChallenge(username, nonce) }
    }

    /** Wiederholt den Aufruf einmal mit neuer Anmeldung, wenn die alte abgelaufen ist. */
    private suspend fun <T> authorized(call: suspend () -> T): T = try {
        call()
    } catch (e: ApiRejected) {
        if (e.status != 401) throw e
        login()
        call()
    }

    // --- Empfangen ---

    private suspend fun CoroutineScope.handle(frame: ServerFrame) {
        when (frame) {
            is ServerFrame.Deliver -> if (store.contact(frame.from)?.blocked == true) {
                // Neues Konto unter einem blockierten Namen. Nicht bestätigen, sonst sähe der Absender „zugestellt“.
                launch {
                    work {
                        try {
                            authorized { api.setBlocked(frame.from, true) }
                        } catch (e: ApiRejected) {
                            // Das Konto gibt es schon nicht mehr, übrig ist nur sein Umschlag.
                            if (e.status == 404) api.send(ClientFrame.Ack(frame.from, frame.id)) else throw e
                        }
                    }
                }
            } else {
                val message = receive(frame)
                api.send(ClientFrame.Ack(frame.from, frame.id))
                if (message?.content is Content.Attachment) {
                    launch {
                        try {
                            work { loadAttachment(message) }
                        } catch (_: AttachmentUnavailableException) {
                        } catch (_: ApiRejected) {
                        } catch (_: IOException) {
                            // Wird beim Ansehen erneut versucht.
                        }
                    }
                }
                if (message != null) {
                    incomingMessages.tryEmit(message)
                    outboxWake.trySend(Unit)
                }
            }
            is ServerFrame.Accepted -> {
                release(frame.id)
                // Die Quittung kann die Annahme überholen. Dann ist der Postausgang schon leer.
                store.transaction {
                    if (store.outbox().any { it.messageId == frame.id }) finish(frame.id, MessageState.SENT)
                }
                outboxWake.trySend(Unit)
            }
            is ServerFrame.Receipt -> {
                release(frame.id)
                finish(
                    frame.id,
                    if (frame.kind == ReceiptKind.DELIVERED) MessageState.DELIVERED else MessageState.NOT_DELIVERED,
                )
                api.send(ClientFrame.ReceiptAck(frame.id))
            }
            is ServerFrame.Rejected -> {
                if (frame.code == ErrorCodes.BUSY) {
                    val chat = inFlight.remove(frame.id)?.chat ?: return
                    launch {
                        delay(busyRetryMillis)
                        occupied -= chat
                        outboxWake.trySend(Unit)
                    }
                } else {
                    val account = release(frame.id)?.account
                    if (frame.code == ErrorCodes.ACCOUNT_CHANGED) accountChanged(frame.id, account) else fail(frame.id)
                    outboxWake.trySend(Unit)
                }
            }
            is ServerFrame.Drained -> {
                pushState.value = frame.pushRegistered
                drains.value++
                drainedEvents.tryEmit(frame.pushRegistered)
            }
            ServerFrame.Unknown -> Unit
            is ServerFrame.KeysLow -> launch {
                val keys = crypto.createOneTimeKeys((ONE_TIME_KEYS - frame.remaining).coerceIn(1, ONE_TIME_KEYS))
                authorized { api.uploadOneTimeKeys(keys) }
            }
        }
    }

    private fun release(messageId: String): InFlight? =
        inFlight.remove(messageId)?.also { occupied -= it.chat }

    private fun accountChanged(messageId: String, sentTo: String?) = store.transaction {
        val item = store.outbox().firstOrNull { it.messageId == messageId } ?: return@transaction
        store.putOutbox(OutboxItem(item.messageId, item.chat, null))
        val contact = store.contact(item.chat) ?: return@transaction
        if (contact.accountId == sentTo) store.saveContact(contact.copy(accountId = null))
    }

    /** Entschlüsselt und speichert in einer Transaktion. null, wenn die Nachricht schon da ist. */
    private fun receive(frame: ServerFrame.Deliver): StoredMessage? {
        if (store.hasIncoming(frame.from, frame.id)) return null
        return try {
            store.transaction {
                val plain = crypto.decrypt(frame.from, Ciphertext(frame.type, frame.body))
                val content = try {
                    Content.decode(plain)
                } catch (e: IllegalArgumentException) {
                    throw UndecryptableException(e)
                }
                val contact = store.contact(frame.from)!!
                if (contact.accountId == null && contact.pendingIdentityKey == null) {
                    store.saveContact(contact.copy(accountId = frame.fromAccountId))
                }
                if (content is Content.Timer) {
                    store.saveContact(store.contact(frame.from)!!.copy(timer = content.seconds?.takeIf { it > 0 }))
                }
                if (content is Content.Reaction) saveReaction(frame, content) else save(frame, content, MessageState.RECEIVED)
            }
        } catch (_: UndecryptableException) {
            store.transaction {
                if (store.contact(frame.from) == null) store.saveContact(Contact(frame.from))
                save(frame, null, MessageState.UNDECRYPTABLE)
            }
        }
    }

    private fun saveReaction(frame: ServerFrame.Deliver, reaction: Content.Reaction): StoredMessage {
        val target = store.messages(frame.from).firstOrNull { it.id == reaction.target }
        val valid = target != null && (reaction.emoji == null || reaction.emoji in Content.REACTIONS)
        // Auch Ungültiges wird gemerkt, sonst hielte die App eine wiederholte Zustellung für unlesbar.
        val content = if (valid) reaction else Content.Reaction("", null)
        if (valid) for (old in store.reactions(frame.from)) {
            // Von einer ersetzten Reaktion soll keine Benachrichtigung stehen bleiben.
            if (!old.outgoing && !old.read && (old.content as Content.Reaction).target == reaction.target) {
                store.saveMessage(old.copy(read = true))
            }
        }
        val news = valid && target!!.outgoing && reaction.emoji != null
        return StoredMessage(frame.id, frame.from, false, content, MessageState.RECEIVED, clock.millis(), read = !news)
            .also(store::saveMessage)
    }

    private fun save(frame: ServerFrame.Deliver, content: Content?, state: MessageState) =
        StoredMessage(frame.id, frame.from, false, content, state, clock.millis(), read = false)
            .also(store::saveMessage)

    private companion object {
        const val MAX_TEXT = 10_000
        const val MAX_ATTACHMENT = 10 * 1024 * 1024
        const val NOT_UPLOADED = ""
        val BLOB_ID = Regex("[A-Za-z0-9_-]{43}")
        const val ONE_TIME_KEYS = 100
        const val MAX_WAIT_SECONDS = 60L
        const val STABLE_MILLIS = 10_000L
        const val MAX_LOGIN_FAILURES = 3
    }
}

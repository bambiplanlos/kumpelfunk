package de.kumpelfunk.core.client

import de.kumpelfunk.core.call.CallSignal
import de.kumpelfunk.core.call.EndReason
import de.kumpelfunk.core.call.IncomingSignal
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.BlobCipher
import de.kumpelfunk.core.crypto.ScannedCode
import de.kumpelfunk.core.crypto.Ciphertext
import de.kumpelfunk.core.crypto.CryptoEngine
import de.kumpelfunk.core.crypto.IdentityChangedException
import de.kumpelfunk.core.crypto.InvalidBundleException
import de.kumpelfunk.core.crypto.PendingRestore
import de.kumpelfunk.core.crypto.SessionExpiredException
import de.kumpelfunk.core.crypto.UndecryptableException
import de.kumpelfunk.core.net.ApiRejected
import de.kumpelfunk.core.net.ServerApi
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Delivery
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.ImageFiles
import de.kumpelfunk.core.store.KumpelfunkStore
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.cleanNickname
import de.kumpelfunk.core.store.combinedState
import de.kumpelfunk.core.store.currentReactions
import de.kumpelfunk.core.store.imageName
import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ErrorCodes
import de.kumpelfunk.core.wire.ReceiptKind
import de.kumpelfunk.core.wire.RegisterRequest
import de.kumpelfunk.core.wire.RelayResponse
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
import de.kumpelfunk.core.media.Mp4Cleaner
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.Serializable
import de.kumpelfunk.core.wire.InviteCode
import de.kumpelfunk.core.crypto.ContactCode

enum class ConnectionState { OFFLINE, CONNECTING, ONLINE, ACCOUNT_REVOKED }

class ContactException(val reason: Reason) : Exception(reason.name) {
    enum class Reason { INVALID_NAME, OWN_NAME, UNKNOWN_USER, KEY_MISMATCH }
}

/** Zu viele Einladungen. Ab [until] geht es wieder. */
class InviteLimitException(val until: Long) : Exception("invite limit")

/** Der gescannte Code ist ein Kontakt, lädt aber nicht ein. */
class NoInvitationException : Exception("not an invitation")

/** Eine Einladung für eine Person. Ohne [expiresAt] hat der Server sie noch nicht bestätigt. */
@Serializable
class Invitation(val code: String, val secret: String, val expiresAt: Long? = null)

class ImageTooLargeException : Exception("image too large")

class VideoTooLargeException : Exception("video too large")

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

    private val requestEvents = MutableSharedFlow<String>(extraBufferCapacity = 64)

    /** Jemand Unbekanntes hat sich zum ersten Mal gemeldet. */
    val requests: SharedFlow<String> = requestEvents.asSharedFlow()

    private val joinedEvents = MutableSharedFlow<String>(extraBufferCapacity = 64)

    /** Jemand hat eine eigene Einladung benutzt und ist jetzt Kontakt. */
    val joined: SharedFlow<String> = joinedEvents.asSharedFlow()

    private val callSignals = MutableSharedFlow<List<IncomingSignal>>(extraBufferCapacity = 64)

    /**
     * Anrufsignale von Kontakten, erst wenn nichts mehr wartet. So liegt neben einem Anruf schon sein Ende,
     * falls er längst vorbei ist.
     */
    val calls: SharedFlow<List<IncomingSignal>> = callSignals.asSharedFlow()

    /** Signale aus dem Rückstand. Erst wenn der Server meldet, dass nichts mehr wartet, gehen sie weiter. */
    private val waitingSignals = mutableListOf<IncomingSignal>()
    @Volatile private var caughtUp = false

    @Volatile private var justJoined: String? = null
    private val inviting = Mutex()
    private val greeting = Mutex()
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
    @Volatile private var slowDown = false

    /** Gesendet, aber noch nicht angenommen. Gilt je Verbindung. */
    private val inFlight = ConcurrentHashMap<String, InFlight>()

    /** Chats, in denen gerade eine Nachricht unterwegs ist oder der Server um Geduld bittet. */
    private val occupied: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Legt ein Konto mit zufälliger Kennung an. [name] darf es beliebig oft geben. */
    suspend fun signUp(inviteCode: String, name: String) = signUp(inviteCode, name, null)

    /** Wie oben, und die einladende Person ist danach Kontakt. Fehlt dafür gerade das Netz, holt [run] es nach. */
    suspend fun signUp(invitation: ScannedCode, name: String) {
        val invite = invitation.invite ?: throw NoInvitationException()
        val inviter = ContactCode.encodeInvitation(
            invitation.username, invitation.identityKey, invitation.name.orEmpty(), invite, invitation.secret!!,
        )
        signUp(invite, name, inviter)
        greetInviter()
    }

    private suspend fun greetInviter() = greeting.withLock {
        val code = store.inviter()?.let(ContactCode::decode) ?: return@withLock
        try {
            work { addContact(code) }
        } catch (_: ContactException) {
            // Das Konto gibt es nicht mehr, oder der Schlüssel passt nicht. Daran ändert Warten nichts.
        } catch (_: ApiRejected) {
            return@withLock
        } catch (_: IOException) {
            return@withLock
        }
        store.saveInviter(null)
    }

    private suspend fun signUp(inviteCode: String, name: String, inviter: String?) {
        val chosen = cleanNickname(name) ?: throw ContactException(ContactException.Reason.INVALID_NAME)
        // Nach einer verlorenen Antwort gehört die angefangene Kennung vielleicht schon zu diesem Konto.
        val pending = pendingUsername()
        try {
            register(inviteCode, pending ?: Username.random(), chosen, inviter)
        } catch (e: ApiRejected) {
            // Bis Version 1.10 suchte man die Kennung selbst aus, und die kann vergeben sein.
            if (pending == null || e.code != ErrorCodes.NAME_TAKEN) throw e
            register(inviteCode, Username.random(), chosen, inviter)
        }
    }

    private fun pendingUsername() = store.pendingRegistration()
        ?.let { WireJson.decodeFromString(RegisterRequest.serializer(), it.decodeToString()).username }

    suspend fun register(inviteCode: String, username: String, displayName: String? = null, inviter: String? = null) {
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
        val account = api.register(request).accountId
        store.transaction {
            pendingRestore()?.let { startOver(it.username, name) }
            store.saveAccount(name, account)
            displayName?.let(store::saveDisplayName)
            inviter?.let(store::saveInviter)
        }
    }

    // --- Sicherung ---

    /** Benutzername einer eingelesenen Sicherung, deren Konto noch zurückzuholen ist. */
    fun restoring(): String? = pendingRestore()?.username

    private fun pendingRestore() =
        store.pendingRestore()?.let { WireJson.decodeFromString(PendingRestore.serializer(), it.decodeToString()) }

    /**
     * Holt das Konto nach dem Einlesen auf dieses Handy, das alte ist damit abgemeldet. false, wenn es das Konto
     * nicht mehr gibt. Dann bleiben die Chats, und [register] legt ein neues an.
     */
    suspend fun restoreAccount(): Boolean {
        val pending = checkNotNull(pendingRestore()) { "nothing to restore" }
        val account = try {
            api.restoreAccount(pending.username, pending.authKey, pending.keys) { nonce ->
                crypto.signRestore(pending.username, nonce)
            }.accountId
        } catch (e: ApiRejected) {
            if (e.status == 401) return false else throw e
        }
        store.transaction {
            store.saveAccount(pending.username, account)
            greet()
        }
        return true
    }

    /**
     * Die anderen haben noch eine Sitzung mit dem alten Handy, die hier niemand lesen kann. Eine leere Reaktion
     * beginnt eine neue und bleibt überall unsichtbar.
     */
    private fun greet() {
        val hello = Content.Reaction("", null)
        val reachable = store.contacts().filter { it.identityKey != null && it.pendingIdentityKey == null && !it.blocked }
        val direct = reachable.map { it.username }.filter { store.messages(it).isNotEmpty() || store.reactions(it).isNotEmpty() }
        if (direct.isNotEmpty()) enqueueGroup(HELLO, direct, hello)
        val greeted = direct.toMutableSet()
        for (group in store.groups()) {
            if (group.status != GroupStatus.ACTIVE) continue
            // Wer einen nur aus der Gruppe kennt, soll keinen leeren Einzelchat bekommen.
            val rest = reachable.map { it.username }.filter { it in group.members && greeted.add(it) }
            if (rest.isNotEmpty()) enqueueGroup(CONTROL + group.id, rest, hello)
        }
    }

    /** Neues Konto über den Chats aus einer Sicherung: Die Gruppen kennen den neuen Namen nicht. */
    private fun startOver(before: String, name: String) {
        for (group in store.groups()) if (group.status in PRESENT) store.saveGroup(group.copy(status = GroupStatus.REMOVED))
        for (contact in store.contacts()) store.saveContact(contact.copy(hasPicture = false, knowsName = false))
        if (before != name) {
            store.picture(before)?.let { store.savePicture(name, it) }
            store.savePicture(before, null)
        }
    }

    // --- Einladungen ---

    /** Die offene Einladung oder eine neue, mit [fresh] immer eine neue. */
    suspend fun invitation(fresh: Boolean = false): Invitation = inviting.withLock {
        val open = store.transaction { openInvitations() }
        if (!fresh) open.lastOrNull { it.expiresAt != null }?.let { return@withLock it }
        // Ging nur die Antwort verloren, zählt derselbe Code beim Server nicht noch einmal.
        val next = open.lastOrNull { it.expiresAt == null } ?: Invitation(InviteCode.create(), ContactCode.newSecret()).also {
            store.transaction { saveInvitations(openInvitations() + it) }
        }
        val expires = try {
            authorized { api.createInvite(next.code) }
        } catch (e: ApiRejected) {
            throw if (e.code == ErrorCodes.INVITE_LIMIT) InviteLimitException(e.until ?: clock.millis()) else e
        }
        Invitation(next.code, next.secret, expires).also { done ->
            store.transaction { saveInvitations(openInvitations().filter { it.code != done.code } + done) }
        }
    }

    private fun openInvitations(): List<Invitation> =
        store.invitations()?.let { WireJson.decodeFromString(INVITATIONS, it.decodeToString()) }.orEmpty()
            .filter { it.expiresAt == null || it.expiresAt > clock.millis() }

    private fun saveInvitations(list: List<Invitation>) =
        store.saveInvitations(WireJson.encodeToString(INVITATIONS, list).toByteArray())

    /** true, wenn [secret] zu einer eigenen Einladung gehört. Danach gilt es nicht mehr. */
    private fun redeem(secret: String?): Boolean {
        val open = openInvitations()
        val used = open.firstOrNull { it.expiresAt != null && it.secret == secret } ?: return false
        saveInvitations(open - used)
        return true
    }

    // --- Kontakte ---

    /** Nur auf diesem Handy. null oder leer zeigt wieder den Benutzernamen. */
    fun setNickname(username: String, nickname: String?) = store.transaction {
        store.contact(username)?.let { store.saveContact(it.copy(nickname = nickname?.let(::cleanNickname))) }
        Unit
    }

    /** Ein gescannter Code. Das Gegenüber erfährt davon und kann annehmen oder ablehnen. Hebt eine Blockierung auf. */
    suspend fun addContact(code: ScannedCode): Contact {
        val contact = addContact(code.username, code.identityKey, code.name, code.secret)
        if (!contact.blocked) return contact
        setBlocked(code.username, false)
        store.transaction { tellName(code.username, code.secret) }
        outboxWake.trySend(Unit)
        return store.contact(code.username)!!
    }

    suspend fun addContact(
        username: String, scannedKey: ByteArray? = null, displayName: String? = null, secret: String? = null,
    ): Contact {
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
        val contact = store.transaction {
            val before = store.contact(name)!!
            store.saveContact(before.copy(listed = true, request = false, name = before.name ?: displayName?.let(::cleanNickname)))
            tellName(name, secret)
            store.contact(name)!!
        }
        outboxWake.trySend(Unit)
        return contact
    }

    // --- Anfragen ---

    fun acceptRequest(username: String) {
        store.transaction {
            val contact = store.contact(username)?.takeIf { it.request } ?: return@transaction
            store.saveContact(contact.copy(request = false))
            tellName(username)
        }
        outboxWake.trySend(Unit)
    }

    /** Blockiert und vergisst alles. Wer die Person später doch will, scannt ihren Code. */
    suspend fun declineRequest(username: String) {
        setBlocked(username, true)
        deleteChat(username)
        store.transaction {
            store.savePicture(username, null)
            store.deleteMessages(UNCONFIRMED + username)
            store.contact(username)?.let { store.saveContact(it.copy(listed = false, request = false)) }
        }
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
                    // Ein neues Handy hat das Profilbild nicht mehr. Es geht mit der nächsten Nachricht mit.
                    store.saveContact(store.contact(username)!!.copy(hasPicture = false, knowsName = false))
                    if (!crypto.hasSession(username)) crypto.startSession(username, bundle)
                    store.saveContact(store.contact(username)!!.copy(accountId = bundle.accountId))
                    releaseConfirmed(username, pending)
                }
                bundle.identityKey.contentEquals(contact.identityKey) -> {
                    store.saveContact(contact.copy(pendingIdentityKey = null, accountId = bundle.accountId))
                    store.deleteMessages(UNCONFIRMED + username)
                }
                else -> {
                    store.saveContact(contact.copy(pendingIdentityKey = bundle.identityKey))
                    return@transaction false
                }
            }
            for (item in store.outbox()) {
                if (item.chat == username) mark(item, MessageState.WAITING)
            }
            // Ein neu eingerichtetes Handy kennt die Gruppen nicht mehr. Auf dem alten ändert die Nachricht nichts.
            announceGroupsTo(username)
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
            store.saveContact((store.contact(username) ?: Contact(username)).copy(blocked = blocked, listed = true))
        }
    }

    /** Löscht Nachrichten und Bilder eines Chats auf diesem Handy. Der Kontakt bleibt. */
    fun deleteChat(username: String) {
        val messages = store.messages(username)
        store.transaction {
            store.deleteMessages(username)
            // Wer nicht mehr dabei ist, wird damit auch die Gruppe los.
            Group.idOf(username)?.let { id ->
                if (store.group(id)?.status == GroupStatus.ACTIVE) return@let
                store.deleteMessages(HELD + id)
                store.deleteGroup(id)
            }
        }
        for (message in messages) images.delete(imageName(message.chat, message.outgoing, message.id))
    }

    /**
     * Für einen vergessenen Geheimcode. Danach verrät nichts mehr, wer versteckt war: Die Kontakte stehen nicht mehr
     * in der Liste, die Gruppen sind verlassen.
     */
    fun deleteHidden() {
        for (group in store.groups()) if (group.hidden) declineGroup(group.id)
        for (contact in store.contacts()) if (contact.hidden) {
            deleteChat(contact.username)
            store.transaction {
                store.deleteMessages(UNCONFIRMED + contact.username)
                store.contact(contact.username)?.let { store.saveContact(it.copy(hidden = false, listed = false, nickname = null)) }
            }
        }
        store.removeHiddenCode()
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
        Group.idOf(username)?.let { return changeGroup(it) { group -> group.copy(timer = seconds) } }
        store.transaction {
            val contact = store.contact(username) ?: Contact(username)
            if (contact.timer == seconds) return@transaction
            store.saveContact(contact.copy(timer = seconds))
            enqueue(username, Content.Timer(seconds))
        }
    }

    fun deleteExpired() {
        val messages = store.transaction {
            store.forgetSeen(clock.millis() - KEEP_SEEN_MILLIS)
            store.expired(clock.millis()).onEach(store::deleteMessage)
        }
        for (message in messages) images.delete(imageName(message.chat, message.outgoing, message.id))
    }

    private fun startExpiry(message: StoredMessage): StoredMessage {
        // Die Angabe kommt vom Absender und kann Unsinn sein.
        val seconds = message.content?.expiresAfter?.takeIf { it > 0 } ?: return message
        return if (message.expiresAt != null) message else message.copy(expiresAt = clock.millis() + seconds * 1000L)
    }

    private fun timer(chat: String) = Group.idOf(chat)?.let { store.group(it)?.timer } ?: store.contact(chat)?.timer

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

    /** Verschickt nur, was [Mp4Cleaner] von versteckten Angaben befreien konnte. */
    suspend fun sendVideo(
        to: String, mp4: ByteArray, width: Int, height: Int, durationMillis: Int, preview: ByteArray, replyTo: String? = null,
    ): String {
        if (mp4.size > MAX_VIDEO) throw VideoTooLargeException()
        require(preview.size in 1..MAX_PREVIEW && durationMillis > 0) { "invalid video" }
        val clean = Mp4Cleaner.clean(mp4)
        val video = Content.Video(
            NOT_UPLOADED, ByteArray(0), ByteArray(0), clean.size, width, height, durationMillis, preview, timer(to), replyTo,
        )
        return sendAttachment(to, clean, video)
    }

    /** Ob die Datei schon auf dem Handy liegt. */
    fun hasAttachment(message: StoredMessage): Boolean = images.exists(imageName(message.chat, message.outgoing, message.id))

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

    private fun requireNotBlocked(chat: String) {
        val group = Group.idOf(chat)
        if (group != null) require(store.group(group)?.status == GroupStatus.ACTIVE) { "not in this group" }
        else require(store.contact(chat)?.blocked != true) { "contact is blocked" }
    }

    /** Nur für nicht zugestellte Nachrichten, alles andere bleibt unverändert. */
    fun resend(messageId: String) {
        store.transaction {
            val message = store.outgoing(messageId) ?: return@transaction
            if (message.state != MessageState.NOT_DELIVERED) return@transaction
            store.saveMessage(
                message.copy(content = message.content?.let(::withoutUpload), state = MessageState.WAITING, expiresAt = null),
            )
            if (Group.idOf(message.chat) == null) store.putOutbox(OutboxItem(message.id, message.chat, null))
            else for (delivery in store.deliveries(message.chat, message.id)) {
                store.saveDelivery(delivery.copy(state = MessageState.WAITING))
                store.putOutbox(OutboxItem(delivery.envelopeId, delivery.member, null))
            }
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
        // In einer Gruppe brauchen die anderen die Datei noch. Der Server löscht sie nach 30 Tagen.
        if (Group.idOf(message.chat) != null) return plain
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
        checkNotNull(store.outgoing(store.delivery(item.messageId)?.messageId ?: item.messageId))

    /** Was der Empfänger dieses Umschlags zu lesen bekommt. */
    private fun payload(item: OutboxItem): Content {
        val message = outgoing(item)
        val content = message.content!!
        val delivery = store.delivery(item.messageId) ?: return content
        if (content is Content.Reaction && content.call != null) {
            return content.copy(call = content.call.copy(waited = (clock.millis() - message.timestamp).coerceAtLeast(0)))
        }
        if (delivery.chat == PICTURE || delivery.chat == HELLO || delivery.chat == NAME || delivery.chat == CALL) return content
        return Content.InGroup(delivery.chat.substring(1), delivery.messageId, content, store.displayName())
    }

    private fun mark(item: OutboxItem, state: MessageState) {
        val delivery = store.delivery(item.messageId) ?: return store.setState(item.messageId, state)
        store.saveDelivery(delivery.copy(state = state))
        combine(delivery)
    }

    private fun combine(delivery: Delivery) {
        val states = store.deliveries(delivery.chat, delivery.messageId).map { it.state }
        val message = store.outgoing(delivery.messageId) ?: return
        val state = combinedState(states)
        if (delivery.chat.startsWith(CONTROL)) {
            if (states.none { it == MessageState.WAITING || it == MessageState.BLOCKED_KEY_CHANGE }) store.deleteMessage(message)
            return
        }
        val sent = state == MessageState.SENT || state == MessageState.DELIVERED
        store.saveMessage(message.copy(state = state).let { if (sent) startExpiry(it) else it })
    }

    private fun enqueue(to: String, content: Content, id: String = UUID.randomUUID().toString()): String {
        Group.idOf(to)?.let { return enqueueGroup(to, checkNotNull(store.group(it)).let(::others), content, id) }
        store.transaction {
            // Wer jemandem aus einer Gruppe direkt schreibt, hat ihn ab dann als Kontakt.
            store.contact(to)?.takeIf { !it.listed || it.request }?.let { store.saveContact(it.copy(listed = true, request = false)) }
            // Vor der Nachricht, damit das Gegenüber gleich sieht, von wem sie ist.
            tellName(to)
            store.saveMessage(StoredMessage(id, to, true, content, MessageState.WAITING, clock.millis(), read = true))
            store.putOutbox(OutboxItem(id, to, null))
            if (store.contact(to)?.hasPicture == false) store.picture(store.username()!!)?.let { sendPicture(it, listOf(to)) }
        }
        outboxWake.trySend(Unit)
        return id
    }

    // --- eigener Name ---

    fun setDisplayName(name: String) {
        val chosen = requireNotNull(cleanNickname(name)) { "invalid name" }
        store.transaction {
            if (chosen == store.displayName()) return@transaction
            store.saveDisplayName(chosen)
            // Was noch vom alten Namen unterwegs ist, braucht niemand mehr.
            store.deleteMessages(NAME)
            for (contact in store.contacts()) {
                if (contact.knowsName) store.saveContact(contact.copy(knowsName = false))
                // Auch wer den alten Namen nie bekam: Bis Version 1.10 gab es nur die Kennung.
                if (contact.listed && !contact.blocked && !contact.request) tellName(contact.username)
            }
        }
        outboxWake.trySend(Unit)
    }

    /**
     * Einmal je Kontakt, bis sich der Name ändert. Nur in einer Transaktion. Mit dem [secret] einer Einladung
     * nimmt das Gegenüber einen ohne Nachfrage an.
     */
    private fun tellName(to: String, secret: String? = null) {
        val name = store.displayName() ?: return
        val contact = store.contact(to) ?: return
        if (contact.knowsName && secret == null || contact.blocked) return
        store.saveContact(contact.copy(knowsName = true))
        enqueueGroup(NAME, listOf(to), Content.Reaction("", null, name = name, invite = secret))
    }

    private fun receiveName(from: String, name: String?) {
        val clean = name?.let(::cleanNickname) ?: return
        store.contact(from)?.takeIf { it.name != clean }?.let { store.saveContact(it.copy(name = clean)) }
    }

    // --- Profilbild ---

    /**
     * null entfernt es. Es bekommen nur Kontakte, denen man schon einmal geschrieben hat. Wer einem nur
     * selbst schreibt oder in derselben Gruppe ist, bekommt es nicht.
     */
    fun setPicture(jpeg: ByteArray?) {
        require(jpeg == null || jpeg.size in 1..MAX_PICTURE) { "invalid picture" }
        store.transaction {
            store.savePicture(store.username()!!, jpeg)
            // Was noch vom alten Bild unterwegs ist, braucht niemand mehr.
            store.deleteMessages(PICTURE)
            val to = store.contacts().filter { contact ->
                contact.listed && !contact.blocked && if (jpeg == null) contact.hasPicture else
                    contact.hasPicture || (store.messages(contact.username) + store.reactions(contact.username)).any { it.outgoing }
            }
            if (to.isNotEmpty()) sendPicture(jpeg, to.map { it.username })
        }
        outboxWake.trySend(Unit)
    }

    private fun sendPicture(jpeg: ByteArray?, to: List<String>) {
        enqueueGroup(PICTURE, to, Content.Reaction("", null, Content.Picture(jpeg)))
        for (name in to) store.saveContact(store.contact(name)!!.copy(hasPicture = jpeg != null))
    }

    private fun receivePicture(from: String, picture: Content.Picture, known: Boolean) {
        val jpeg = picture.jpeg
        if (known && (jpeg == null || jpeg.size in 1..MAX_PICTURE)) store.savePicture(from, jpeg)
    }

    // --- Anrufe ---

    /** false, wenn dieser Kontakt gerade nicht angerufen werden kann. */
    fun sendCall(to: String, signal: CallSignal): Boolean {
        val possible = store.transaction {
            canCall(to).also { if (it) enqueueGroup(CALL, listOf(to), Content.Reaction("", null, call = signal)) }
        }
        if (possible) outboxWake.trySend(Unit)
        return possible
    }

    /** Zugang zum Vermittler, null, wenn der Server gerade keine Anrufe anbietet. */
    suspend fun callRelay(): RelayResponse? = try {
        authorized { api.callRelay() }
    } catch (e: ApiRejected) {
        // 404 kommt von einem Server, der noch keine Anrufe kennt.
        if (e.status == 404 || e.status == 503) null else throw e
    }

    /** Eintrag im Chat. Nur ein verpasster Anruf meldet sich wie eine neue Nachricht. */
    fun noteCall(peer: String, outgoing: Boolean, reason: EndReason, seconds: Int?, video: Boolean = false) {
        val missed = !outgoing && reason == EndReason.MISSED
        val note = store.transaction {
            if (store.contact(peer) == null) return@transaction null
            val message = StoredMessage(
                UUID.randomUUID().toString(), peer, outgoing, Content.CallNotice(reason, seconds, timer(peer), video),
                if (outgoing) MessageState.DELIVERED else MessageState.RECEIVED, clock.millis(), read = !missed,
            )
            (if (missed) message else startExpiry(message)).also(store::saveMessage)
        }
        if (missed && note != null) incomingMessages.tryEmit(note)
    }

    /** Nur angenommene Kontakte, deren Schlüssel feststeht. Gilt in beide Richtungen. */
    fun canCall(name: String) =
        store.contact(name)?.let { it.listed && !it.request && !it.blocked && it.pendingIdentityKey == null } == true

    private fun passOnCalls() {
        if (!caughtUp || waitingSignals.isEmpty()) return
        callSignals.tryEmit(waitingSignals.toList())
        waitingSignals.clear()
    }

    private fun others(group: Group) = group.members - store.username()!!

    private fun enqueueGroup(chat: String, to: List<String>, content: Content, id: String = UUID.randomUUID().toString()): String {
        store.transaction {
            store.saveMessage(
                StoredMessage(id, chat, true, content, combinedState(to.map { MessageState.WAITING }), clock.millis(), read = true),
            )
            for (member in to) {
                val envelope = UUID.randomUUID().toString()
                store.saveDelivery(Delivery(envelope, chat, id, member, MessageState.WAITING))
                store.putOutbox(OutboxItem(envelope, member, null))
            }
        }
        outboxWake.trySend(Unit)
        return id
    }

    /** true, wenn der Server bei den Schlüsseln um Geduld bittet. */
    private suspend fun flushOutbox(): Boolean {
        slowDown = false
        val skipped = mutableSetOf<String>()
        for (waiting in store.outbox()) {
            // Je Chat nur eine Nachricht zur Zeit, sonst könnte eine spätere eine abgewiesene überholen.
            // Wird der Chat während des Durchlaufs frei, ist trotzdem erst beim nächsten Mal die älteste dran.
            if (waiting.chat in occupied) skipped += waiting.chat
            if (waiting.chat in skipped) continue
            // Inzwischen kann sie zugestellt oder gelöscht sein.
            val item = store.outbox(waiting.messageId) ?: continue
            val frame = prepare(item)
            if (frame == null) {
                // Reihenfolge wahren: Nach einer wartenden Nachricht keine spätere vorziehen.
                if (store.outbox(item.messageId) != null) skipped += item.chat
                continue
            }
            inFlight[item.messageId] = InFlight(frame.toAccountId, item.chat)
            occupied += item.chat
            api.send(frame)
        }
        return slowDown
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
                    crypto.encrypt(item.chat, payload(item).encode())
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
            when (e.status) {
                404 -> fail(item.messageId)
                413 -> failAll(item.messageId)
                429 -> slowDown = true
                else -> throw e
            }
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
            if (!sameKey || crypto.sessionDevice(username) != bundle.registrationId) {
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
            // Eine Datei für die Gruppe bleibt hochgeladen, die anderen Mitglieder laden sie gerade.
            if (store.delivery(item.messageId) == null) {
                val message = outgoing(item)
                store.saveMessage(message.copy(content = message.content?.let(::withoutUpload)))
            }
            mark(item, MessageState.BLOCKED_KEY_CHANGE)
        }
    }

    private fun fail(id: String) = finish(id, MessageState.NOT_DELIVERED)

    /** Die Datei nimmt der Server nicht an. In einer Gruppe betrifft das jeden, sonst ginge sie für jedes Mitglied neu hinauf. */
    private fun failAll(id: String) {
        val delivery = store.delivery(id) ?: return fail(id)
        for (other in store.deliveries(delivery.chat, delivery.messageId)) if (other.state == MessageState.WAITING) fail(other.envelopeId)
    }

    private fun finish(id: String, state: MessageState) = store.transaction {
        val delivery = store.delivery(id)
        if (delivery != null) {
            store.removeOutbox(id)
            store.saveDelivery(delivery.copy(state = state))
            combine(delivery)
            return@transaction
        }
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
            caughtUp = false
            reconnect.tryReceive() // Ein alter Wunsch gilt nicht für die neue Verbindung.
            api.connect(
                onOpen = {
                    connectionState.value = ConnectionState.ONLINE
                    onOnline()
                    launch { renewKeys() }
                    launch { greetInviter() }
                    launch {
                        while (true) {
                            if (work { flushOutbox() }) launch {
                                delay(busyRetryMillis)
                                outboxWake.trySend(Unit)
                            }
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
            is ServerFrame.Deliver -> if (Username.normalize(frame.from) != frame.from || frame.id.length !in 1..MAX_ID) {
                // So etwas verschickt keine App. Interne Namen wie „#…“ dürfen von außen nie ankommen.
                api.send(ClientFrame.Ack(frame.from, frame.id))
            } else if (store.contact(frame.from)?.blocked == true) {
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
                val requested = isRequest(frame.from)
                val message = receive(frame)
                api.send(ClientFrame.Ack(frame.from, frame.id))
                passOnCalls()
                // Videos sind groß. Die lädt erst der Chat, unterwegs nur auf Antippen. Von Unbekannten kommt gar nichts ungefragt.
                if (message?.content is Content.Attachment && message.content !is Content.Video && !isRequest(message.chat)) {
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
                justJoined?.let {
                    justJoined = null
                    joinedEvents.tryEmit(it)
                    outboxWake.trySend(Unit)
                }
                if (!requested && isRequest(frame.from)) requestEvents.tryEmit(frame.from)
                if (message != null) {
                    incomingMessages.tryEmit(message)
                    outboxWake.trySend(Unit)
                }
            }
            is ServerFrame.Accepted -> {
                release(frame.id)
                // Die Quittung kann die Annahme überholen. Dann ist der Postausgang schon leer.
                store.transaction {
                    if (store.outbox(frame.id) != null) finish(frame.id, MessageState.SENT)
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
                caughtUp = true
                passOnCalls()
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

    private fun isRequest(chat: String) = store.contact(chat)?.request == true

    private fun release(messageId: String): InFlight? =
        inFlight.remove(messageId)?.also { occupied -= it.chat }

    private fun accountChanged(messageId: String, sentTo: String?) = store.transaction {
        val item = store.outbox(messageId) ?: return@transaction
        store.putOutbox(OutboxItem(item.messageId, item.chat, null))
        val contact = store.contact(item.chat) ?: return@transaction
        if (contact.accountId == sentTo) store.saveContact(contact.copy(accountId = null))
    }

    /** Entschlüsselt und speichert in einer Transaktion. null, wenn die Nachricht schon da ist. */
    private fun receive(frame: ServerFrame.Deliver): StoredMessage? {
        if (store.hasIncoming(frame.from, frame.id) || store.wasSeen(frame.from, frame.id)) return null
        return try {
            store.transaction {
                // Erst hier fragen: Scannen sich zwei gleichzeitig, darf das eigene Hinzufügen nicht verloren gehen.
                val listed = store.contact(frame.from)?.listed == true
                // Eine offene Anfrage zählt noch nicht: Sie bringt niemanden ungefragt in eine Gruppe.
                val known = listed && !isRequest(frame.from)
                val deviceBefore = crypto.sessionDevice(frame.from)
                val plain = crypto.decrypt(frame.from, Ciphertext(frame.type, frame.body))
                val content = try {
                    Content.decode(plain).let {
                        when (it) {
                            // Einträge und Hinweise schreibt nur das eigene Handy, Verwaltung gehört in eine Gruppe.
                            is Content.CallNotice, is Content.GroupNotice, is Content.GroupState, Content.GroupLeave -> Content.Unknown
                            else -> it
                        }
                    }
                } catch (e: IllegalArgumentException) {
                    throw UndecryptableException(e)
                }
                val contact = store.contact(frame.from)!!
                // Die neue Kontonummer zählt erst mit einer Sitzung zum neuen Handy. Nach einem Umzug tragen sie auch
                // Nachrichten, die noch das alte geschickt hat.
                if (contact.accountId != frame.fromAccountId && contact.pendingIdentityKey == null &&
                    crypto.sessionDevice(frame.from) != deviceBefore
                ) {
                    store.saveContact(contact.copy(accountId = frame.fromAccountId))
                    // Gleicher Schlüssel, neues Handy: aus einer Sicherung. Deren Gruppen können veraltet sein.
                    if (contact.accountId != null) announceGroupsTo(frame.from)
                }
                val pending = store.contact(frame.from)!!.pendingIdentityKey
                if (pending != null && needsTrust(content)) {
                    store.markSeen(frame.from, frame.id, clock.millis())
                    if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = false))
                    holdUntilConfirmed(frame.from, frame.id, content, pending)
                    return@transaction null
                }
                if (content is Content.InGroup) {
                    store.markSeen(frame.from, frame.id, clock.millis())
                    if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = false))
                    if (pending == null) receiveName(frame.from, content.name)
                    else holdName(frame.from, frame.id, content.name, pending)
                    return@transaction receiveInGroup(frame.from, content, known)
                }
                if (content is Content.Reaction && content.picture != null) {
                    store.markSeen(frame.from, frame.id, clock.millis())
                    if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = false))
                    receivePicture(frame.from, content.picture, listed)
                    return@transaction null
                }
                if (content is Content.Reaction && content.call != null) {
                    store.markSeen(frame.from, frame.id, clock.millis())
                    // Ein Anruf allein macht niemanden zur Anfrage, sonst könnte jeder Fremde so auf sich aufmerksam machen.
                    if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = false))
                    if (canCall(frame.from) && content.call.id.length in 1..MAX_ID) waitingSignals += IncomingSignal(frame.from, content.call, content.call.waited + frame.age)
                    return@transaction null
                }
                if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = true, request = true))
                if (content is Content.Reaction && content.name != null) {
                    store.markSeen(frame.from, frame.id, clock.millis())
                    receiveName(frame.from, content.name)
                    if (isRequest(frame.from) && redeem(content.invite)) {
                        store.saveContact(store.contact(frame.from)!!.copy(request = false))
                        tellName(frame.from)
                        justJoined = frame.from
                    }
                    return@transaction null
                }
                if (content is Content.Timer) {
                    store.saveContact(store.contact(frame.from)!!.copy(timer = content.seconds?.takeIf { it > 0 }))
                }
                if (content is Content.Reaction) saveReaction(frame.from, frame.id, null, content) else save(frame, content, MessageState.RECEIVED)
            }
        } catch (_: UndecryptableException) {
            store.transaction {
                val contact = store.contact(frame.from) ?: Contact(frame.from)
                store.saveContact(contact.copy(listed = true, request = contact.request || store.contact(frame.from)?.listed != true))
                save(frame, null, MessageState.UNDECRYPTABLE)
            }
        }
    }

    /** Was eine Gruppe oder das Bild eines Kontakts ändert, soll niemand mit einem unbestätigten Schlüssel können. */
    private fun needsTrust(content: Content): Boolean = when (content) {
        is Content.InGroup -> content.content is Content.GroupState || content.content is Content.GroupLeave
        is Content.Reaction -> content.picture != null || content.name != null
        is Content.Timer -> true
        else -> false
    }

    /** Der Name reist bei jeder Gruppennachricht mit. Er wartet nur einmal, sonst wäre bald kein Platz mehr. */
    private fun holdName(from: String, id: String, name: String?, key: ByteArray) {
        if (name == null) return
        val waiting = store.reactions(UNCONFIRMED + from).filter { it.sender == keyName(key) }.mapNotNull { (it.content as? Content.Reaction)?.name }
        if (waiting.lastOrNull() != name) holdUntilConfirmed(from, id, Content.Reaction("", null, name = name), key)
    }

    /** Wartet unsichtbar. [StoredMessage.sender] merkt sich, für welchen Schlüssel. */
    private fun holdUntilConfirmed(from: String, id: String, content: Content, key: ByteArray) {
        val chat = UNCONFIRMED + from
        if (store.messages(chat).size + store.reactions(chat).size >= MAX_HELD) return
        store.saveMessage(StoredMessage(id, chat, false, content, MessageState.RECEIVED, clock.millis(), true, sender = keyName(key)))
    }

    private fun keyName(key: ByteArray) = sha256(key).joinToString("") { "%02x".format(it) }

    /** Nur was unter genau dem bestätigten Schlüssel kam, gilt jetzt. */
    private fun releaseConfirmed(username: String, key: ByteArray) {
        val chat = UNCONFIRMED + username
        val waiting = (store.messages(chat) + store.reactions(chat)).filter { it.sender == keyName(key) }
        store.deleteMessages(chat)
        val listed = store.contact(username)?.listed == true
        for (message in waiting) when (val content = message.content) {
            is Content.InGroup -> {
                receiveName(username, content.name)
                receiveInGroup(username, content, listed && !isRequest(username))
            }
            is Content.Reaction -> {
                content.picture?.let { receivePicture(username, it, listed) }
                content.name?.let { receiveName(username, it) }
            }
            is Content.Timer -> {
                // Was man seitdem selbst eingestellt hat oder erst jetzt hinausgeht, bekommt das Gegenüber zuletzt. Es gilt auf beiden Seiten.
                val outdated = store.messages(username).any {
                    it.outgoing && it.content is Content.Timer &&
                        (it.timestamp >= message.timestamp || it.state == MessageState.WAITING || it.state == MessageState.BLOCKED_KEY_CHANGE)
                }
                if (!outdated) {
                    store.saveContact(store.contact(username)!!.copy(timer = content.seconds?.takeIf { it > 0 }))
                    store.saveMessage(message.copy(chat = username, sender = null, timestamp = clock.millis()))
                }
            }
            else -> Unit
        }
    }

    private fun saveReaction(chat: String, id: String, sender: String?, reaction: Content.Reaction): StoredMessage {
        val target = store.messages(chat).firstOrNull { it.id == reaction.target }
        val valid = target != null && (reaction.emoji == null || reaction.emoji in Content.REACTIONS)
        // Auch Ungültiges wird gemerkt, sonst hielte die App eine wiederholte Zustellung für unlesbar.
        val content = if (valid) reaction else Content.Reaction("", null)
        if (valid) for (old in store.reactions(chat)) {
            // Von einer ersetzten Reaktion soll keine Benachrichtigung stehen bleiben.
            if (!old.outgoing && !old.read && old.sender == sender && (old.content as Content.Reaction).target == reaction.target) {
                store.saveMessage(old.copy(read = true))
            }
        }
        val news = valid && target!!.outgoing && reaction.emoji != null
        return StoredMessage(id, chat, false, content, MessageState.RECEIVED, clock.millis(), read = !news, sender = sender)
            .also(store::saveMessage)
    }

    private fun save(frame: ServerFrame.Deliver, content: Content?, state: MessageState) =
        StoredMessage(frame.id, frame.from, false, content, state, clock.millis(), read = false)
            .also(store::saveMessage)

    // --- Gruppen ---

    /** Alle [members] müssen Kontakte sein. Gibt den Namen des neuen Chats zurück. */
    fun createGroup(name: String, members: Collection<String>): String {
        val me = store.username()!!
        val all = (listOf(me) + members).distinct()
        require(all.size in 2..Group.MAX_MEMBERS) { "invalid group size" }
        requireContacts(all - me)
        val group = Group(newGroupId(), groupName(name), all, me, 1)
        store.transaction {
            store.saveGroup(group)
            announce(group, all - me)
            notice(group.chat, Content.GroupNotice(Content.GroupChange.JOINED), me)
        }
        return group.chat
    }

    fun renameGroup(id: String, name: String) = changeGroup(id) { it.copy(name = groupName(name)) }

    fun addMembers(id: String, members: Collection<String>) = changeGroup(id) {
        requireContacts(members)
        val all = (it.members + members).distinct()
        require(all.size <= Group.MAX_MEMBERS) { "group is full" }
        it.copy(members = all)
    }

    fun removeMember(id: String, member: String) = changeGroup(id) {
        require(member != it.admin) { "admin has to leave" }
        it.copy(members = it.members - member)
    }

    fun muteGroup(id: String, muted: Boolean) = store.transaction {
        store.group(id)?.let { store.saveGroup(it.copy(muted = muted)) } ?: Unit
    }

    fun acceptGroup(id: String) = store.transaction {
        val group = store.group(id) ?: return@transaction
        if (group.status != GroupStatus.INVITED) return@transaction
        val joined = group.copy(status = GroupStatus.ACTIVE)
        store.saveGroup(joined)
        releaseHeld(joined)
    }

    fun declineGroup(id: String) {
        leaveGroup(id)
        store.group(id)?.let { deleteChat(it.chat) }
    }

    /** Geht der Verwalter, übernimmt das nächste Mitglied der Liste. */
    fun leaveGroup(id: String) = store.transaction {
        val group = store.group(id) ?: return@transaction
        if (group.status != GroupStatus.ACTIVE && group.status != GroupStatus.INVITED) return@transaction
        val me = store.username()!!
        val rest = others(group)
        if (group.admin == me && rest.isNotEmpty()) {
            announce(group.copy(members = rest, admin = rest.first(), revision = group.revision + 1), rest)
        } else if (rest.isNotEmpty()) enqueueGroup(CONTROL + id, rest, Content.GroupLeave)
        store.saveGroup(group.copy(members = rest, status = GroupStatus.LEFT))
        notice(group.chat, Content.GroupNotice(Content.GroupChange.LEFT), me)
    }

    private fun requireContacts(names: Collection<String>) =
        require(names.all { name -> store.contact(name)?.let { it.listed && !it.blocked && !it.request } == true }) { "not a contact" }

    private fun groupName(name: String) =
        name.trim().also { require(it.isNotEmpty() && it.length <= Group.MAX_NAME) { "invalid group name" } }

    private fun newGroupId() = UUID.randomUUID().toString()

    private fun changeGroup(id: String, change: (Group) -> Group) = store.transaction {
        val before = checkNotNull(store.group(id)) { "no such group" }
        val me = store.username()!!
        require(before.status == GroupStatus.ACTIVE && before.admin == me) { "not the admin" }
        val after = change(before)
        if (after == before) return@transaction
        val next = after.copy(revision = before.revision + 1)
        store.saveGroup(next)
        // Auch Entfernte erfahren davon.
        announce(next, (before.members + next.members).distinct() - me)
        notices(before, next, me)
    }

    private fun announceGroupsTo(username: String) {
        for (group in store.groups()) {
            if (group.status == GroupStatus.ACTIVE && group.admin == store.username() && username in group.members) {
                announce(group, listOf(username))
            }
        }
    }

    private fun announce(group: Group, to: List<String>) {
        // Nur wie sich jemand selbst nennt. Eigene Namen für Kontakte bleiben auf diesem Handy.
        val names = group.members.mapNotNull { member -> store.contact(member)?.name?.let { member to it } }.toMap()
        enqueueGroup(
            CONTROL + group.id, to, Content.GroupState(group.name, group.members, group.admin, group.revision, group.timer, names),
        )
    }

    private fun notice(chat: String, content: Content.GroupNotice, actor: String): StoredMessage {
        val own = actor == store.username()
        return StoredMessage(
            UUID.randomUUID().toString(), chat, own, content, if (own) MessageState.DELIVERED else MessageState.RECEIVED,
            clock.millis(),
            // Nur die Einladung meldet sich, alles andere steht still im Verlauf.
            read = own || content.change != Content.GroupChange.JOINED, sender = actor.takeIf { !own },
        ).also(store::saveMessage)
    }

    private fun notices(before: Group, after: Group, actor: String): StoredMessage? {
        val gone = before.members - after.members.toSet()
        val added = after.members - before.members.toSet()
        return listOfNotNull(
            if (before.name != after.name) Content.GroupNotice(Content.GroupChange.RENAMED, listOf(after.name)) else null,
            if (actor in gone) Content.GroupNotice(Content.GroupChange.LEFT) else null,
            (gone - actor).takeIf { it.isNotEmpty() }?.let { Content.GroupNotice(Content.GroupChange.REMOVED, it) },
            added.takeIf { it.isNotEmpty() }?.let { Content.GroupNotice(Content.GroupChange.ADDED, it) },
            if (before.admin != after.admin) Content.GroupNotice(Content.GroupChange.ADMIN, listOf(after.admin)) else null,
            if (before.timer != after.timer) Content.GroupNotice(Content.GroupChange.TIMER, seconds = after.timer) else null,
        ).map { notice(after.chat, it, actor) }.lastOrNull()
    }

    private fun receiveInGroup(from: String, message: Content.InGroup, known: Boolean): StoredMessage? {
        if (!GROUP_ID.matches(message.group) || message.id.length !in 1..MAX_ID) return null
        val group = store.group(message.group)
        val member = group != null && from in group.members
        return when (val content = message.content) {
            is Content.GroupState -> if (valid(content)) applyState(from, message.group, group, content, known) else null
            Content.GroupLeave -> if (member) memberLeft(group!!, from) else null
            is Content.InGroup, is Content.GroupNotice, is Content.CallNotice, is Content.Timer -> null
            else -> when {
                group == null || group.status == GroupStatus.INVITED -> hold(from, message)
                group.status != GroupStatus.ACTIVE -> null
                !member -> hold(from, message)
                else -> saveInGroup(group.chat, from, message.id, content)
            }
        }
    }

    private fun saveInGroup(chat: String, from: String, id: String, content: Content): StoredMessage? {
        // Die Kennung kommt vom Absender. Niemand darf damit die Nachricht eines anderen ersetzen.
        if (store.hasIncoming(chat, id) || store.outgoing(id) != null) return null
        if (content is Content.Reaction) return saveReaction(chat, id, from, content)
        return StoredMessage(id, chat, false, content, MessageState.RECEIVED, clock.millis(), read = false, sender = from)
            .also(store::saveMessage)
    }

    /**
     * Die Nachricht eines neuen Mitglieds kann die Nachricht des Verwalters überholen, die es ankündigt.
     * Sie wartet unsichtbar, bis klar ist, dass der Absender dazugehört. Ebenso wartet alles, solange
     * man eine Einladung noch nicht angenommen hat.
     */
    private fun hold(from: String, message: Content.InGroup): StoredMessage? {
        val chat = HELD + message.group
        if (store.messages(chat).size + store.reactions(chat).size < MAX_HELD && !store.hasIncoming(chat, message.id)) {
            store.saveMessage(
                StoredMessage(message.id, chat, false, message.content, MessageState.RECEIVED, clock.millis(), true, sender = from),
            )
        }
        return null
    }

    private fun releaseHeld(group: Group): StoredMessage? {
        if (group.status == GroupStatus.INVITED) return null
        val chat = HELD + group.id
        val waiting = store.messages(chat) + store.reactions(chat)
        if (waiting.isEmpty()) return null
        store.deleteMessages(chat)
        if (group.status != GroupStatus.ACTIVE) return null
        return waiting.filter { it.sender in group.members }.mapNotNull { saveInGroup(group.chat, it.sender!!, it.id, it.content!!) }
            .lastOrNull { !it.read }
    }

    private fun valid(state: Content.GroupState) = state.name.isNotBlank() && state.name.length <= Group.MAX_NAME &&
        state.members.size in 1..Group.MAX_MEMBERS && state.members.distinct().size == state.members.size &&
        state.members.all { Username.normalize(it) == it } && state.admin in state.members && state.revision > 0 &&
        (state.timer == null || state.timer > 0)

    private fun applyState(from: String, id: String, before: Group?, state: Content.GroupState, known: Boolean): StoredMessage? {
        if (before != null && state.revision <= before.revision) return null
        val me = store.username()!!
        if (before == null || before.status !in PRESENT) {
            // Neu oder wieder dabei. Einladen darf nur, wer die Gruppe selbst verwaltet.
            if (state.admin != from || me !in state.members) return null
            val status = if (known) GroupStatus.ACTIVE else GroupStatus.INVITED
            val group = Group(id, state.name, state.members, state.admin, state.revision, state.timer, status, before?.muted == true, before?.hidden == true)
            save(group, state.names)
            val joined = notice(group.chat, Content.GroupNotice(Content.GroupChange.JOINED), from)
            return releaseHeld(group) ?: joined
        }
        if (from != before.admin) return null
        val after = before.copy(
            name = state.name, members = state.members, admin = state.admin, revision = state.revision, timer = state.timer,
            status = if (me in state.members) before.status else GroupStatus.REMOVED,
        )
        if (after.status == GroupStatus.REMOVED && before.status == GroupStatus.INVITED) {
            store.deleteMessages(before.chat)
            store.deleteMessages(HELD + id)
            store.deleteGroup(id)
            return null
        }
        save(after, state.names)
        val change = notices(before, after, from)
        return releaseHeld(after) ?: change
    }

    private fun save(group: Group, names: Map<String, String>) {
        val me = store.username()
        for (member in group.members) if (member != me) {
            val contact = store.contact(member) ?: Contact(member, listed = false).also(store::saveContact)
            // Was jemand selbst über sich sagt, geht vor.
            if (contact.name == null) names[member]?.let(::cleanNickname)?.let { store.saveContact(contact.copy(name = it)) }
        }
        store.saveGroup(group)
    }

    private fun memberLeft(group: Group, from: String): StoredMessage? {
        // Der Verwalter geht nur, indem er übergibt.
        if (from == group.admin || group.status !in PRESENT) return null
        val me = store.username()!!
        val after = group.copy(members = group.members - from)
        if (group.admin == me) {
            val next = after.copy(revision = group.revision + 1)
            store.saveGroup(next)
            announce(next, others(next))
        } else store.saveGroup(after)
        return notice(group.chat, Content.GroupNotice(Content.GroupChange.LEFT), from)
    }

    companion object {
        /** Vorsilben für unsichtbare Chats: eigene Verwaltungsnachrichten und solche, die noch auf ihre Gruppe warten. */
        private const val CONTROL = "!"
        private const val PICTURE = CONTROL + "picture"
        private const val HELLO = CONTROL + "hello"
        private const val NAME = CONTROL + "name"
        private const val CALL = CONTROL + "call"
        private val INVITATIONS = ListSerializer(Invitation.serializer())

        /** Muss mit Verschlüsselung und Kodierung in einen Umschlag von 64 KB passen. */
        const val MAX_PICTURE = 40 * 1024

        /** Mit der Verschlüsselung noch unter der Grenze des Servers. */
        const val MAX_VIDEO = 29 * 1024 * 1024
        const val MAX_PREVIEW = 20 * 1024
        private const val HELD = "?"
        /** Wartet auf die Bestätigung eines neuen Schlüssels. Der Doppelpunkt kommt in keiner Gruppenkennung vor. */
        private const val UNCONFIRMED = HELD + "key:"
        private const val MAX_HELD = 100
        private const val MAX_ID = 64
        private val GROUP_ID = Regex("[A-Za-z0-9_-]{16,64}")
        private val PRESENT = setOf(GroupStatus.ACTIVE, GroupStatus.INVITED)

        /** Der Server stellt höchstens 30 Tage lang zu. */
        private const val KEEP_SEEN_MILLIS = 45L * 24 * 60 * 60 * 1000
        private const val MAX_TEXT = 10_000
        private const val MAX_ATTACHMENT = 10 * 1024 * 1024
        private const val NOT_UPLOADED = ""
        private val BLOB_ID = Regex("[A-Za-z0-9_-]{43}")
        private const val ONE_TIME_KEYS = 100
        private const val MAX_WAIT_SECONDS = 60L
        private const val STABLE_MILLIS = 10_000L
        private const val MAX_LOGIN_FAILURES = 3
    }
}

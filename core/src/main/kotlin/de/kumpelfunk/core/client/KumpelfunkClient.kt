package de.kumpelfunk.core.client

import de.kumpelfunk.core.call.CallSignal
import de.kumpelfunk.core.call.EndReason
import de.kumpelfunk.core.call.IncomingSignal
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.cleanSticker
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
import de.kumpelfunk.core.status.OwnStatus
import de.kumpelfunk.core.status.SeenStatus
import de.kumpelfunk.core.status.StatusSharing
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Delivery
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupPeer
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.ImageFiles
import de.kumpelfunk.core.store.KumpelfunkStore
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.cleanInterests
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
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import de.kumpelfunk.core.content.Answer
import de.kumpelfunk.core.content.Meeting
import de.kumpelfunk.core.content.Poll
import de.kumpelfunk.core.content.Vote
import de.kumpelfunk.core.polls.MAX_POLL_OPTIONS
import de.kumpelfunk.core.polls.cleanPoll
import de.kumpelfunk.core.polls.cleanVote
import de.kumpelfunk.core.content.MomentAction
import de.kumpelfunk.core.content.MomentKind
import de.kumpelfunk.core.meetings.cleanMeeting
import de.kumpelfunk.core.media.Mp4Cleaner
import de.kumpelfunk.core.moments.Moments
import de.kumpelfunk.core.store.reachable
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
    /** Läuft gleichmäßig weiter, auch wenn jemand die Uhr verstellt. Auf dem Handy muss sie im Tiefschlaf mitzählen. */
    elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    statusTickMillis: Long = 30_000,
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

    /** Für sich, denn ein großes Video lädt auch weiter, wenn man den Chat verlässt, und hielte sonst jedes Foto auf. */
    private val videoLoading = Mutex()

    /** Anhänge, die gerade geschrieben werden. Zu eigenen gibt es dabei noch keine Nachricht. */
    private val writing: MutableSet<String> = ConcurrentHashMap.newKeySet()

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
    /** Wann der Schlüssel eines Kontakts zuletzt vom Server kam. */
    private val keyAsked = ConcurrentHashMap<String, Long>()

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
            // Auch an Versteckte, sonst verriete die Lücke dem Server, wer das ist.
            moments.withdrawAfterMove(store.contacts().filter { it.listed && !it.request && !it.blocked && it.identityKey != null && it.pendingIdentityKey == null }.map { it.username })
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
        // Seit der Sicherung kann jemand ein Bild bekommen haben, von dem hier nichts steht. Es ließe sich nie mehr entfernen.
        val unsure = direct.filter { store.contact(it)?.hasPicture == false }
        if (unsure.isNotEmpty()) sendPicture(null, unsure)
        // Auch ohne Chat: Interessen gehen an alle Kontakte.
        for (contact in store.contacts()) if (contact.identityKey != null && contact.pendingIdentityKey == null) interestsForNewDevice(contact.username)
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
        for (contact in store.contacts()) store.saveContact(contact.copy(hasPicture = false, knowsName = false, knowsInterests = false))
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
            if (!before.listed || before.request) renewPicture(name)
            store.contact(name)!!
        }
        offerStatus()
        return contact
    }

    // --- Anfragen ---

    fun acceptRequest(username: String) {
        store.transaction {
            val contact = store.contact(username)?.takeIf { it.request } ?: return@transaction
            store.saveContact(contact.copy(request = false))
            tellName(username)
            renewPicture(username)
        }
        offerStatus()
    }

    /** Blockiert und vergisst alles. Wer die Person später doch will, scannt ihren Code. */
    suspend fun declineRequest(username: String) {
        setBlocked(username, true)
        deleteChat(username)
        store.transaction {
            store.savePicture(username, null)
            store.deleteMessages(UNCONFIRMED + username)
            store.contact(username)?.let { store.saveContact(it.copy(listed = false, request = false, interests = emptyList(), addedAt = null)) }
        }
    }

    /** true und „geprüft“, wenn der gescannte Schlüssel der aktuell verwendete ist. */
    fun verify(username: String, scannedKey: ByteArray): Boolean = store.transaction {
        val contact = store.contact(username)
        val matches = contact?.pendingIdentityKey == null && contact?.identityKey.contentEquals(scannedKey)
        if (matches) {
            store.saveContact(contact!!.copy(verified = true))
            releaseUnvouched()
            outboxWake.trySend(Unit)
        }
        matches
    }.also { announceErased() }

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
                // Schon jetzt, denn das Bestätigen kann noch scheitern.
                status.check(username)
            }
            status.wake()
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
                    dropOrphans(username)
                    status.revoke(username)
                    crypto.acceptIdentity(username, pending)
                    // Ein neues Handy hat das Profilbild nicht mehr. Es geht mit der nächsten Nachricht mit, wenn nicht schon eins wartet.
                    store.saveContact(store.contact(username)!!.copy(hasPicture = pictureWaiting(username), knowsName = false))
                    if (!crypto.hasSession(username)) crypto.startSession(username, bundle)
                    store.saveContact(store.contact(username)!!.copy(accountId = bundle.accountId))
                    releaseConfirmed(username, pending)
                    renewInterests(username)
                }
                bundle.identityKey.contentEquals(contact.identityKey) -> keepConfirmed(contact, bundle.accountId)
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
        announceErased()
        offerStatus()
        return accepted
    }

    /** Der Server nennt wieder den Schlüssel, den man schon kennt. Der andere war falsch oder gilt nicht mehr. */
    private fun keepConfirmed(contact: Contact, account: String) {
        val username = contact.username
        store.saveContact(contact.copy(pendingIdentityKey = null, accountId = account))
        if (!crypto.sessionKey(username).contentEquals(contact.identityKey)) crypto.endSession(username)
        // Was inzwischen unter dem richtigen Schlüssel kam, gilt jetzt auch.
        releaseConfirmed(username, contact.identityKey!!)
        offerStatus()
    }

    /** Braucht Netz, denn erst der Server hält Nachrichten wirklich auf. */
    suspend fun setBlocked(username: String, blocked: Boolean) {
        try {
            authorized { api.setBlocked(username, blocked) }
        } catch (e: ApiRejected) {
            if (e.status != 404) throw e // Das Konto gibt es nicht mehr, es genügt, sich den Namen zu merken.
        }
        store.transaction {
            // Wer vorher nicht in der Liste stand, kommt auch durch das Aufheben nicht hinein.
            val before = store.contact(username) ?: Contact(username, listed = false)
            // Kann das Gegenüber seine Interessen jetzt leeren, käme das hier nicht mehr an.
            store.saveContact(before.copy(blocked = blocked, interests = if (blocked) emptyList() else before.interests))
            if (blocked && before.listed && !before.request) {
                // Ein noch nicht hochgeladener ginge sonst nach dem Entsperren doch noch hinaus.
                for (item in store.outbox()) if (item.chat == username && item.ciphertext == null && clip(item)?.action == MomentAction.SHARE) fail(item.messageId)
                moments.withdrawClips(listOf(username))
            }
            if (before.blocked && !blocked) {
                renewPicture(username)
                renewInterests(username)
            }
            status.check(username)
            moments.check(username)
        }
        status.wake()
        if (blocked) outboxWake.trySend(Unit) else offerStatus()
    }

    /** Löscht Nachrichten und Bilder eines Chats auf diesem Handy. Der Kontakt bleibt. */
    fun deleteChat(username: String) {
        val messages = store.transaction {
            val messages = store.messages(username)
            messages.forEach(::discardUnfetched)
            store.deleteMessages(username)
            dropMeetingOrders(username)
            // Wer nicht mehr dabei ist, wird damit auch die Gruppe los.
            Group.idOf(username)?.let { id ->
                if (store.group(id)?.status == GroupStatus.ACTIVE) return@let
                store.group(id)?.let(::forgetGroup)
            }
            status.chatDeleted(username)
            messages
        }
        status.wake()
        outboxWake.trySend(Unit)
        for (message in messages) images.delete(imageName(message.chat, message.outgoing, message.id))
    }

    /**
     * Für einen vergessenen Geheimcode. Danach verrät nichts mehr, wer versteckt war: Die Kontakte stehen nicht mehr
     * in der Liste, die Gruppen sind verlassen.
     */
    fun deleteHidden() {
        for (group in store.groups()) if (group.hidden) {
            declineGroup(group.id)
            store.transaction { moments.check(group.chat) }
        }
        for (contact in store.contacts()) if (contact.hidden) {
            deleteChat(contact.username)
            store.transaction {
                store.deleteMessages(UNCONFIRMED + contact.username)
                store.contact(contact.username)?.let { store.saveContact(it.copy(hidden = false, listed = false, nickname = null, interests = emptyList(), addedAt = null)) }
                status.check(contact.username)
                moments.check(contact.username)
            }
            status.wake()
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
        moments.deleteExpired()
        val messages = store.transaction {
            store.forgetSeen(clock.millis() - KEEP_SEEN_MILLIS)
            store.expired(clock.millis()).forEach(::giveUpOnce)
            store.expired(clock.millis()).onEach(::discardUnfetched).onEach(store::deleteMessage).also { gone -> gone.map { it.chat }.toSet().forEach(::dropMeetingOrders) }
        }
        if (messages.isNotEmpty()) outboxWake.trySend(Unit)
        for (message in messages) images.delete(imageName(message.chat, message.outgoing, message.id))
    }

    /** Löscht [message] nur auf diesem Handy, spurlos. Was noch nicht hinaus ist, geht nicht mehr hinaus. */
    suspend fun delete(message: StoredMessage) {
        val upload = store.transaction {
            val current = stored(message) ?: return@transaction null
            val unsent = unsentUpload(current)
            discardUnfetched(current)
            store.deleteMessage(current)
            dropMeetingOrders(current.chat)
            // In der Transaktion: Wird die App gleich danach beendet, bliebe die Datei sonst liegen.
            images.delete(imageName(current.chat, current.outgoing, current.id))
            if (current.outgoing) takeBackContact(current.chat)
            unsent
        }
        status.wake()
        outboxWake.trySend(Unit)
        if (upload != null) discardUpload(upload)
    }

    /** Nur eigene Texte, Bilder, Videos und Sprachnachrichten, und nur, wo man noch schreiben darf. */
    fun mayDeleteForEveryone(message: StoredMessage): Boolean {
        if (!message.outgoing || message.content !is Content.Text && message.content !is Content.Attachment) return false
        val group = Group.idOf(message.chat)
        return if (group != null) store.group(group)?.status == GroupStatus.ACTIVE else store.contact(message.chat)?.blocked != true
    }

    /**
     * Löscht [message] hier und schickt allen den Auftrag dazu. Eine Zeitgrenze gibt es nicht. Wer eine ältere
     * Version hat, behält die Nachricht.
     */
    suspend fun deleteForEveryone(message: StoredMessage) {
        val upload = store.transaction {
            val current = stored(message) ?: return@transaction null
            if (!mayDeleteForEveryone(current)) return@transaction null
            val order = Content.Reaction(current.id, null, delete = true)
            val group = Group.idOf(current.chat)
            // An alle, die sie bekommen haben, auch wenn sie inzwischen nicht mehr dabei sind.
            val recipients = if (group == null) listOf(current.chat)
            else store.deliveries(current.chat, current.id).map { it.member }.let { reached ->
                // Ein Treffen kann auch erst durch eine Änderung angekommen sein. Blockierte hatten es nie.
                // Ebenso Blockierte eine Umfrage, auch wenn sie es erst vor dem Absenden wurden.
                if (current.poll != null) store.deliveries(current.chat, current.id)
                    .filter { it.state != MessageState.NOT_DELIVERED || store.contact(it.member)?.blocked != true }.map { it.member }
                else if (current.meeting != null) (reached + unblocked(store.group(group)!!)).distinct()
                else reached.ifEmpty { others(store.group(group)!!) }
            }
            store.strip(current)
            // Vor dem Senden war noch keine Frist gesetzt, der Platzhalter soll sie trotzdem haben.
            val state = if (recipients.isEmpty()) MessageState.SENT else MessageState.WAITING
            store.saveMessage(startExpiry(withoutLimit(current)).copy(content = Content.Deleted, state = state))
            images.delete(imageName(current.chat, true, current.id))
            dropMeetingOrders(current.chat)
            // Ältere Versionen haben aus jeder Änderung eines Treffens eine eigene Nachricht gemacht.
            for (id in listOf(current.id) + current.meeting?.notes.orEmpty()) {
                if (recipients.isNotEmpty()) enqueueGroup(if (group == null) DELETE else DELETE + group, recipients, order.copy(target = id))
            }
            takeBackContact(current.chat)
            // Hier soll die Datei für niemanden mehr da sein, auch wenn sie schon hinaus ist.
            (current.content as? Content.Attachment)?.blobId?.takeIf { it != NOT_UPLOADED }
        }
        status.wake()
        if (upload != null) discardUpload(upload)
    }

    /**
     * War das Gelöschte alles, was man [chat] je geschrieben hat, gilt: als hätte man nie geschrieben. Der Status
     * wird zurückgenommen, und ein Profilbild, das noch nicht hinaus ist, bleibt hier. Nur in einer Transaktion.
     */
    private fun takeBackContact(chat: String) {
        if (Group.idOf(chat) != null) return
        status.chatDeleted(chat)
        if (store.hasContacted(chat)) return
        for (item in store.outbox()) {
            if (item.chat != chat || item.ciphertext != null) continue
            val delivery = store.delivery(item.messageId)?.takeIf { it.chat == PICTURE } ?: continue
            if ((store.outgoing(delivery.messageId)?.content as? Content.Reaction)?.picture?.jpeg == null) continue
            fail(item.messageId)
            store.contact(chat)?.let { store.saveContact(it.copy(hasPicture = false)) }
        }
    }

    /** Platzhalter, die noch gemeldet werden müssen, damit stehende Mitteilungen neu gebaut werden. */
    private val erased = ConcurrentLinkedQueue<StoredMessage>()

    /** Erst nach der Transaktion, sonst liest die Mitteilung noch den alten Stand. */
    private fun announceErased() {
        while (true) incomingMessages.tryEmit(erased.poll() ?: return)
    }

    /**
     * Ein Auftrag von [from]. Er trifft nur, was [from] selbst geschrieben hat. Ist die Nachricht noch nicht da,
     * wird gemerkt, dass sie nicht mehr erscheinen soll. Nur in einer Transaktion.
     */
    private fun applyDelete(chat: String, from: String, target: String): StoredMessage? {
        if (target.length !in 1..MAX_ID) return null
        val message = store.messages(chat).firstOrNull { !it.outgoing && it.id == target }
        if (message == null) {
            store.markSeen(from, deletedMark(chat, target), clock.millis())
            return null
        }
        if (Group.idOf(chat) != null && message.sender != from) return null
        val content = message.content
        if (content !is Content.Text && content !is Content.Attachment && content != Content.Unknown) return null
        store.strip(message)
        val placeholder = startExpiry(withoutLimit(message)).copy(content = Content.Deleted, read = true)
        store.saveMessage(placeholder)
        images.delete(imageName(chat, false, target))
        erased += placeholder
        return placeholder
    }

    private fun deletedMark(chat: String, id: String) = "x:$chat:$id"

    private fun stored(message: StoredMessage) =
        store.messages(message.chat).firstOrNull { it.id == message.id && it.outgoing == message.outgoing }

    /**
     * Die Datei auf dem Server, die nie jemand laden wird. Ist die Nachricht schon hinaus oder gerade unterwegs,
     * gehört die Datei dem Empfänger. Eine Gruppe räumt der Server nach 30 Tagen.
     */
    private fun unsentUpload(message: StoredMessage): String? {
        if (!message.outgoing || Group.idOf(message.chat) != null || inFlight.containsKey(message.id)) return null
        if (message.state != MessageState.WAITING && message.state != MessageState.NOT_DELIVERED) return null
        // Versiegelt heißt: vielleicht schon beim Server, auch wenn dessen Antwort ausblieb.
        if (store.outbox(message.id)?.ciphertext != null) return null
        return (message.content as? Content.Attachment)?.blobId?.takeIf { it != NOT_UPLOADED }
    }

    private fun startExpiry(message: StoredMessage): StoredMessage {
        // Die Angabe kommt vom Absender und kann Unsinn sein.
        val seconds = message.content?.expiresAfter?.takeIf { it > 0 } ?: return message
        if (message.content is Content.Once && !message.content.gone) {
            // Beim Empfänger läuft sie erst ab dem Öffnen, sonst wäre ein Foto weg, bevor es jemand sehen konnte.
            if (!message.outgoing) return message
            // Eine eigene wartet vielleicht noch auf jemanden. Es gilt, was zuerst kommt.
            return message.copy(expiresAt = minOf(message.expiresAt ?: Long.MAX_VALUE, clock.millis() + seconds * 1000L))
        }
        return if (message.expiresAt != null) message else message.copy(expiresAt = clock.millis() + seconds * 1000L)
    }

    // --- Einmal ansehen ---

    /** Was gerade angekommen ist. Die Frist zählt ab jetzt, auch wenn es hier noch auf etwas wartet, und was der Absender dazu sagt, gilt nicht. */
    private fun arriving(content: Content): Content = when {
        content is Content.Once -> content.arrived(clock.millis() + KEEP_ONCE_MILLIS)
        content is Content.InGroup && content.content is Content.Once -> content.copy(content = arriving(content.content))
        else -> content
    }

    private fun onceUntil(content: Content?): Long? = when (content) {
        is Content.Once -> content.until
        is Content.InGroup -> onceUntil(content.content)
        else -> null
    }

    private fun limited(message: StoredMessage) = onceUntil(message.content)?.let { message.copy(expiresAt = it) } ?: message

    private fun sendLimit(content: Content, timestamp: Long) = if (content is Content.Once) timestamp + KEEP_ONCE_MILLIS else null

    /** Die Frist fürs Ungeöffnete gilt nicht für das, was danach davon übrig bleibt. */
    private fun withoutLimit(message: StoredMessage): StoredMessage {
        val once = (message.content as? Content.Once)?.takeIf { !it.gone } ?: return message
        return message.copy(content = once.opened(), expiresAt = null)
    }

    /** Ist eine eigene hinaus und wartet niemand mehr darauf, gehen Datei und Schlüssel. Nur in einer Transaktion. */
    private fun clearOnce(id: String) {
        val message = store.outgoing(id) ?: return
        if ((message.content as? Content.Once)?.gone != false) return
        val states = if (Group.idOf(message.chat) == null) listOf(message.state) else store.deliveries(message.chat, id).map { it.state }
        if (states.any { it in UNSENT } || states.isNotEmpty() && states.none { it in ARRIVED }) return
        store.saveMessage(startExpiry(cleared(message)))
        images.delete(imageName(message.chat, true, id))
    }

    /** Eine schon laufende Zeit vom Selbstlöschen bleibt. */
    private fun cleared(message: StoredMessage) = message.copy(
        content = (message.content as Content.Once).cleared(), expiresAt = message.expiresAt?.takeIf { it < message.timestamp + KEEP_ONCE_MILLIS },
    )

    private fun onceOver(message: StoredMessage) =
        message.outgoing && (message.content as? Content.Once)?.gone == false && clock.millis() >= message.timestamp + KEEP_ONCE_MILLIS

    /** Eine eigene, die nach der Frist noch auf jemanden wartet, geht dort nicht mehr hin. Nur in einer Transaktion. */
    private fun giveUpOnce(message: StoredMessage) {
        if (!onceOver(message)) return
        unsentUpload(message)?.let(::discardLater)
        if (Group.idOf(message.chat) == null) {
            if (message.state in UNSENT) fail(message.id)
        } else for (delivery in store.deliveries(message.chat, message.id)) if (delivery.state in UNSENT) fail(delivery.envelopeId)
        val left = store.outgoing(message.id)?.takeIf { (it.content as? Content.Once)?.gone == false } ?: return
        store.saveMessage(cleared(left))
        images.delete(imageName(message.chat, true, message.id))
    }

    /** Was im Einzelchat hier niemand mehr holt, braucht auch der Server nicht mehr. Nur in einer Transaktion. */
    private fun discardUnfetched(message: StoredMessage) {
        val once = (message.content as? Content.Once)?.takeIf { !message.outgoing && !it.gone } ?: return
        // Auch von denen, die noch unsichtbar warten, ist keine im Einzelchat.
        if (store.contact(message.chat) == null || !BLOB_ID.matches(once.blobId)) return
        if (!images.exists(imageName(message.chat, false, message.id))) discardLater(once.blobId)
    }

    /** Ob auf dem Server noch etwas zu löschen ist, sobald wieder Netz da ist. */
    fun discardsWaiting(): Boolean = store.onceDiscards().isNotEmpty()

    private fun discardLater(blobId: String) = store.saveOnceDiscards(store.onceDiscards() + (blobId to clock.millis()))

    private suspend fun discardPending(only: String? = null) {
        for ((blobId, since) in store.onceDiscards()) {
            if (only != null && blobId != only) continue
            // Nach 30 Tagen hat der Server sie selbst gelöscht.
            if (clock.millis() - since < KEEP_BLOB_MILLIS && !discardFile(blobId)) continue
            store.transaction { store.saveOnceDiscards(store.onceDiscards() - blobId) }
        }
    }

    /**
     * Holt die Datei, lässt sie aber verschlossen. Getrennt vom Öffnen, damit niemand am Abruf sieht, wann geöffnet wird.
     * [beforeStart] wie bei [loadAttachment].
     */
    suspend fun fetchOnce(message: StoredMessage, beforeStart: () -> Unit = {}) {
        val once = message.content as? Content.Once
        if (message.outgoing || once == null || isOver(message)) throw AttachmentUnavailableException()
        val name = imageName(message.chat, false, message.id)
        (if (once.isFilm) videoLoading else imageLoading).withLock {
            if (stored(message)?.let { (it.content as? Content.Once)?.gone } != false) throw AttachmentUnavailableException()
            if (images.exists(name)) return
            beforeStart()
            download(message, name) { }
        }
    }

    /**
     * Öffnet, was [fetchOnce] geholt hat, und spricht dabei nicht mit dem Server. Danach gibt es hier weder Schlüssel noch
     * Datei. null, wenn es nichts (mehr) zu öffnen gibt oder [stillVisible] gerade nein sagt. Dann bleibt alles, wie es ist.
     */
    fun openOnce(message: StoredMessage, stillVisible: () -> Boolean = { true }): ByteArray? {
        val name = imageName(message.chat, false, message.id)
        val plain = unlockOnce(message, name, stillVisible) ?: return null
        // Erst jetzt, sonst wäre nach einem Absturz dazwischen das Bild ungesehen weg. Ohne Schlüssel ist ein Rest unlesbar.
        images.delete(name)
        return plain
    }

    private fun unlockOnce(message: StoredMessage, name: String, stillVisible: () -> Boolean): ByteArray? = store.transaction {
        val current = stored(message)?.takeIf { !it.outgoing && !isOver(it) } ?: return@transaction null
        val once = (current.content as? Content.Once)?.takeIf { !it.gone } ?: return@transaction null
        val data = images.read(name) ?: return@transaction null
        val plain = try {
            BlobCipher.decrypt(once.key, data)
        } catch (_: UndecryptableException) {
            throw AttachmentUnavailableException()
        }
        if (!stillVisible()) return@transaction null
        store.saveMessage(startExpiry(withoutLimit(current).copy(read = true)))
        plain
    }

    private fun timer(chat: String) = Group.idOf(chat)?.let { store.group(it)?.timer } ?: store.contact(chat)?.timer

    // --- Status ---

    private val status = StatusSharing(store, clock, elapsedMillis, statusTickMillis, ::mayCall) { to, key ->
        enqueueGroup(StatusSharing.CHAT + to, listOf(to), Content.Reaction("", null, status = key))
    }

    /** Status der Kontakte, die ihren teilen. Leer, solange man selbst nicht teilt. Steht nur im Arbeitsspeicher. */
    val statuses: StateFlow<Map<String, SeenStatus>> = status.statuses

    /** Nur wer teilt, sieht den Status anderer. Beim Ausschalten bekommen alle, die den Schlüssel haben, eine Absage. */
    fun setStatusSharing(on: Boolean) = status.setSharing(on)

    /**
     * Gilt bis zum nächsten Aufruf, [validMinutes] ist die Restdauer. Die Auswahl merkt sich die App und nennt sie nach
     * jedem Start. Vorher geht nichts hinaus, sonst verriete ein Start „online“, obwohl „abwesend“ gewählt ist.
     */
    fun setOwnStatus(status: OwnStatus, validMinutes: Int? = null) = this.status.setOwn(status, validMinutes)

    /** Ob man die App gerade offen und entsperrt vor sich hat. */
    fun setPresent(present: Boolean) = status.setPresent(present)

    /** Wer versteckt ist, bekommt keinen Status mehr, erfährt davon aber nichts. */
    fun setHidden(chat: String, hidden: Boolean) {
        store.transaction {
            val before = store.contact(chat)?.hidden
            store.setHidden(chat, hidden)
            if (before == true && !hidden) renewInterests(chat)
            status.check(chat)
            moments.check(chat)
        }
        status.wake()
        if (hidden) outboxWake.trySend(Unit) else offerStatus()
    }

    /** Jemand darf den Status jetzt vielleicht bekommen. Das Angebot macht der nächste Durchgang des Postausgangs. */
    private fun offerStatus() {
        welcome()
        status.unsettled()
        outboxWake.trySend(Unit)
    }

    // --- Momente ---

    val moments = Moments(
        store, images, clock, writing, { kind, data -> authorized { if (kind == MomentKind.CLIP) api.uploadClip(data) else api.uploadMoment(data) } }, { id, max -> authorized { api.downloadBlob(id, max) } },
        ::discardFile, { chat, to, moment -> enqueueGroup(chat, to, Content.Reaction("", null, moment = moment)) },
        { outboxWake.trySend(Unit); clipWake.trySend(Unit) },
    )

    /** Ob die Datei sicher weg ist oder der Server sie nicht (mehr) hergibt. */
    private suspend fun discardFile(blobId: String): Boolean = try {
        authorized { api.deleteBlob(blobId) }
        true
    } catch (e: ApiRejected) {
        e.status == 403 || e.status == 404
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        false
    }

    private fun isMoment(item: OutboxItem) = moments.owns(store.delivery(item.messageId)?.chat)

    /** Was hier zu einem Clip gehört, null bei allem anderen. */
    private fun clip(item: OutboxItem): Content.Moment? {
        val delivery = store.delivery(item.messageId)?.takeIf { moments.owns(it.chat) } ?: return null
        return (store.outgoing(delivery.messageId)?.content as? Content.Reaction)?.moment?.takeIf { it.kind == MomentKind.CLIP }
    }

    /** Für diese Kontakte nimmt der Server gerade keinen Clip mehr an. Nachrichten gehen weiter. */
    private val clipsBusy: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Läuft [uploadClips] schon in dieser Verbindung? */
    private var uploading = false
    private val clipWake = Channel<Unit>(Channel.CONFLATED)

    /** Lädt wartende Clips nacheinander hoch, bis die Verbindung endet. */
    private suspend fun uploadClips() {
        while (true) {
            var later = false
            if (moments.clipsReady) for (id in moments.clipsToUpload()) {
                var patience = false
                work {
                    try {
                        moments.ensureUploaded(id)
                        outboxWake.trySend(Unit)
                    } catch (_: AttachmentUnavailableException) {
                        failClip(moments.shareChat(id))
                    } catch (e: ApiRejected) {
                        patience = e.status == 429
                        if (e.status == 413) failClip(moments.noRoom(id)) else later = true
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        later = true
                    }
                }
                // Der Server bittet um Geduld. Das gilt auch für die übrigen.
                if (patience) break
            }
            if (later) delay(busyRetryMillis) else clipWake.receive()
        }
    }

    private fun failClip(chat: String) =
        store.outbox().firstOrNull { store.delivery(it.messageId)?.chat == chat }?.let { failAll(it.messageId) }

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
        status.reset()
        connectionState.value = ConnectionState.OFFLINE
    }

    // --- Senden ---

    /** [toMoment], [toClip]: Antwort auf einen Moment oder Clip. Sie steht als normale Nachricht im Einzelchat. */
    suspend fun sendText(to: String, text: String, replyTo: String? = null, toMoment: Boolean = false, toClip: Boolean = false): String {
        require(text.isNotBlank() && text.length <= MAX_TEXT) { "invalid text length" }
        requireNotBlocked(to)
        return enqueue(to, Content.Text(text, timer(to), replyTo, toMoment, toClip))
    }

    /** [text] lesen Versionen, die noch keine Sticker kennen. */
    suspend fun sendSticker(to: String, sticker: String, text: String, replyTo: String? = null): String {
        require(cleanSticker(sticker) != null) { "invalid sticker" }
        require(text.isNotBlank() && text.length <= MAX_TEXT) { "invalid text length" }
        requireNotBlocked(to)
        return enqueue(to, Content.Text(text, timer(to), replyTo, sticker = sticker))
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

    /** Der Empfänger kann es nur einmal öffnen. */
    suspend fun sendOncePhoto(to: String, jpeg: ByteArray, width: Int, height: Int, replyTo: String? = null): String {
        if (jpeg.size > MAX_ATTACHMENT) throw ImageTooLargeException()
        return sendAttachment(to, jpeg, Content.Once(NOT_UPLOADED, ByteArray(0), ByteArray(0), jpeg.size, width, height, 0, expiresAfter = timer(to), replyTo = replyTo))
    }

    suspend fun sendOnceVideo(to: String, mp4: ByteArray, width: Int, height: Int, durationMillis: Int, replyTo: String? = null): String {
        if (mp4.size > MAX_VIDEO) throw VideoTooLargeException()
        require(durationMillis > 0) { "invalid video" }
        val clean = Mp4Cleaner.clean(mp4)
        return sendAttachment(to, clean, Content.Once(NOT_UPLOADED, ByteArray(0), ByteArray(0), clean.size, width, height, durationMillis, expiresAfter = timer(to), replyTo = replyTo))
    }

    /** Ob die Datei schon auf dem Handy liegt. */
    fun hasAttachment(message: StoredMessage): Boolean = images.exists(imageName(message.chat, message.outgoing, message.id))

    /** Hochgeladen wird erst beim Senden, deshalb fehlt in [content] die Kennung noch. */
    private fun sendAttachment(to: String, data: ByteArray, content: Content.Attachment): String {
        requireNotBlocked(to)
        val id = UUID.randomUUID().toString()
        val name = imageName(to, true, id)
        return whileWriting(name) {
            images.write(name, data)
            enqueue(to, content, id)
        }
    }

    /** Setzt oder ersetzt die eigene Reaktion. Dieselbe noch einmal nimmt sie zurück. */
    fun react(chat: String, target: String, emoji: String) {
        require(emoji in Content.REACTIONS) { "unknown reaction" }
        requireNotBlocked(chat)
        store.transaction {
            if (store.messages(chat).none { it.id == target && it.content != Content.Deleted }) return@transaction
            val current = currentReactions(store.reactions(chat))[target]?.own
            enqueue(chat, Content.Reaction(target, emoji.takeIf { it != current }))
        }
    }

    // --- Treffen ---

    /** [text] lesen Versionen, die noch keine Treffen kennen. Gibt die Kennung zurück. */
    fun proposeMeeting(chat: String, meeting: Meeting, text: String): String {
        val clean = requireNotNull(cleanMeeting(meeting.copy(revision = 1, asked = 1, cancelled = false, of = null))) { "invalid meeting" }
        require(text.isNotBlank() && text.length <= MAX_TEXT) { "invalid text length" }
        requireNotBlocked(chat)
        return store.transaction {
            enqueueUnblocked(chat, Content.Text(text, timer(chat), meeting = clean)).also { rememberTarget(chat, it) }
        }
    }

    /** Nur für eigene, nicht abgesagte Treffen. Eine neue Zeit oder ein neuer Ort leert die Antworten. */
    fun changeMeeting(chat: String, id: String, meeting: Meeting, text: String) = updateMeeting(chat, id, text) { old ->
        val new = requireNotNull(cleanMeeting(meeting.copy(revision = 1, asked = 1))) { "invalid meeting" }
        val next = old.copy(title = new.title, at = new.at, place = new.place, sign = new.sign)
        if (next == old) null
        else next.copy(revision = old.revision + 1, asked = if (new.at != old.at || new.place != old.place) old.revision + 1 else old.asked)
    }

    fun cancelMeeting(chat: String, id: String, text: String) =
        updateMeeting(chat, id, text) { it.copy(revision = it.revision + 1, cancelled = true) }

    private fun updateMeeting(chat: String, id: String, text: String, change: (Meeting) -> Meeting?) {
        require(text.isNotBlank() && text.length <= MAX_TEXT) { "invalid text length" }
        requireNotBlocked(chat)
        store.transaction {
            val message = store.messages(chat).firstOrNull { it.outgoing && it.id == id }
            val old = message?.meeting
            require(old != null && !old.cancelled) { "no such meeting" }
            val new = change(old) ?: return@transaction
            val changed = message.copy(content = (message.content as Content.Text).copy(text = text, meeting = new))
            store.saveMessage(changed)
            dropAnswers(chat, id) { it.revision < new.asked }
            sendMeetingChange(changed)
        }
    }

    /** Der Auftrag nennt nur das Treffen. Was darin steht, setzt [payload] beim Senden ein, also immer den letzten Stand. */
    private fun sendMeetingChange(message: StoredMessage, only: String? = null) {
        val group = Group.idOf(message.chat)
        val chat = MEETING + group.orEmpty()
        // Eine Wiederholung für einen allein nimmt den anderen nichts weg.
        if (group == null || only == null) for (old in store.reactions(chat)) if ((old.content as? Content.Reaction)?.target == message.id) store.deleteMessage(old)
        val to = if (group == null) listOf(message.chat) else unblocked(store.group(group)!!).filter { only == null || it == only }
        if (to.isEmpty()) return
        // Der Name bleibt hier, [payload] schickt ihn nicht mit. Er sagt [combine], dass es nur eine Wiederholung ist.
        val order = enqueueGroup(chat, to, Content.Reaction(message.id, null, name = only.takeIf { group != null }))
        // Im Einzelchat trägt sie beim Empfänger die Kennung ihres Umschlags.
        val note = if (group == null) store.deliveries(chat, order).single().envelopeId else order
        val content = message.content as Content.Text
        store.saveMessage(message.copy(content = content.copy(meeting = content.meeting!!.let { it.copy(notes = it.notes + note) }), state = if (only == null) MessageState.WAITING else message.state))
    }

    /** Eine Sicherung kennt den Stand von damals. Mit einer alten Uhrzeit zählte auch die Zusage nicht. Nur in einer Transaktion. */
    private fun meetingsForNewDevice(name: String) {
        val chats = listOf(name) + store.groups().filter { it.status == GroupStatus.ACTIVE && name in it.members }.map { it.chat }
        for (chat in chats) for (message in store.messages(chat)) {
            val meeting = message.meeting?.takeIf { message.outgoing } ?: continue
            if (meeting.revision > 1 && meeting.at > clock.millis()) sendMeetingChange(message, only = name)
        }
    }

    /** Aufträge, deren Treffen es nicht mehr gibt. Wer einen blockiert hat, bestätigt sie nie, und sein Name bliebe liegen. Nur in einer Transaktion. */
    private fun dropMeetingOrders(chat: String) {
        for (order in store.reactions(MEETING + Group.idOf(chat).orEmpty())) if (changedMeeting(order) == null) store.deleteMessage(order)
    }

    /** null nimmt die Antwort zurück. Wie beim Lesen läuft ab jetzt die Zeit, wenn sich das Treffen selbst löscht. */
    fun answerMeeting(chat: String, id: String, going: Boolean?) {
        requireNotBlocked(chat)
        require(Group.idOf(chat) != null || !isRequest(chat)) { "contact is not accepted" }
        store.transaction {
            val message = store.messages(chat).firstOrNull { !it.outgoing && it.id == id }
            val meeting = message?.meeting
            require(meeting != null && !meeting.cancelled) { "no such meeting" }
            store.saveMessage(startExpiry(message.copy(read = true)))
            val rows = store.reactions(chat).filter { it.outgoing && it.answerTo(id) != null }
            val valid = rows.lastOrNull { it.state != MessageState.NOT_DELIVERED }
            if (valid?.answerTo(id)?.takeIf { it.revision >= meeting.asked }?.going == going) return@transaction
            // Was der andere schon hat, gilt weiter, falls die neue nicht ankommt. Danach räumt [dropOlderAnswers] auf.
            for (row in rows) if (row !== valid || row.state !in ARRIVED) store.deleteMessage(row)
            enqueueUnblocked(chat, Content.Reaction(id, ownSmiley(chat, id), answer = Answer(going, meeting.revision)))
        }
    }

    // --- Umfragen ---

    /** [text] lesen Versionen, die noch keine Umfragen kennen. Gibt die Kennung zurück. */
    fun createPoll(chat: String, poll: Poll, text: String): String {
        val clean = requireNotNull(cleanPoll(poll.copy(closed = false))) { "invalid poll" }
        require(text.isNotBlank() && text.length <= MAX_TEXT) { "invalid text length" }
        requireNotBlocked(chat)
        return store.transaction {
            enqueueUnblocked(chat, Content.Text(text, timer(chat), poll = clean)).also { rememberTarget(chat, it) }
        }
    }

    /** Ersetzt die eigene Stimme. Nichts gewählt nimmt sie zurück. */
    fun vote(chat: String, id: String, choices: Set<Int>) {
        requireNotBlocked(chat)
        require(Group.idOf(chat) != null || !isRequest(chat)) { "contact is not accepted" }
        store.transaction {
            val message = store.messages(chat).firstOrNull { it.id == id && it.poll != null }
            val poll = message?.poll
            require(poll != null && !poll.closed) { "no such poll" }
            val vote = requireNotNull(cleanVote(Vote(choices.toList()), poll)) { "invalid vote" }
            // Wie beim Lesen läuft ab jetzt die Zeit, wenn sich die Umfrage selbst löscht.
            if (!message.outgoing) store.saveMessage(startExpiry(message.copy(read = true)))
            val rows = store.reactions(chat).filter { it.outgoing && it.voteOn(id) != null }
            val valid = rows.lastOrNull { it.state != MessageState.NOT_DELIVERED }
            if ((valid?.voteOn(id) ?: Vote()) == vote) return@transaction
            // Was die anderen schon haben, gilt weiter, falls die neue nicht ankommt. Danach räumt [dropOlderAnswers] auf.
            for (row in rows) if (row !== valid || row.state !in ARRIVED) store.deleteMessage(row)
            enqueueUnblocked(chat, Content.Reaction(id, ownSmiley(chat, id), vote = vote))
        }
    }

    /** Wählt [choice] dazu oder ab. Geht vom Gespeicherten aus, damit schnelles Tippen keine Stimme verliert. */
    fun toggleVote(chat: String, id: String, choice: Int) = store.transaction {
        val many = store.messages(chat).firstOrNull { it.id == id }?.poll?.many == true
        val own = store.reactions(chat).lastOrNull { it.outgoing && it.state != MessageState.NOT_DELIVERED && it.voteOn(id) != null }
            ?.voteOn(id)?.choices.orEmpty().toSet()
        vote(chat, id, if (choice in own) own - choice else if (many) own + choice else setOf(choice))
    }

    /** Nur für eigene. Was danach noch an Stimmen kommt, zählt nicht mehr. */
    fun closePoll(chat: String, id: String) {
        requireNotBlocked(chat)
        store.transaction {
            val message = store.messages(chat).firstOrNull { it.outgoing && it.id == id }
            require(message?.poll?.closed == false) { "no such poll" }
            close(message)
            enqueueUnblocked(chat, Content.Reaction(id, ownSmiley(chat, id), pollEnd = true))
        }
    }

    /** Das Smiley reist mit, denn ältere Versionen lesen nur das und nähmen es sonst zurück. */
    private fun ownSmiley(chat: String, id: String) = currentReactions(store.reactions(chat))[id]?.own

    private fun close(message: StoredMessage) {
        val content = message.content as Content.Text
        store.saveMessage(message.copy(content = content.copy(poll = content.poll!!.copy(closed = true))))
    }

    /**
     * Stimme von [from]. In einer Gruppe kann sie vor der Umfrage da sein, dann wartet sie. Je Person bleibt nur die
     * letzte liegen. Meldet nichts, denn in einer großen Gruppe käme sonst für jede Stimme eine Mitteilung. Nur in einer Transaktion.
     */
    private fun saveVote(chat: String, id: String, from: String, reaction: Content.Reaction) {
        val target = reaction.target
        val sender = from.takeIf { Group.idOf(chat) != null }
        if (target.length !in 1..MAX_ID) return
        val message = store.messages(chat).firstOrNull { it.id == target }
        val vote = if (message == null) {
            if (sender == null || knewTarget(chat, target)) return
            reaction.vote!!.takeIf { it.choices.size <= MAX_POLL_OPTIONS } ?: return
        } else message.poll?.takeIf { !it.closed }?.let { cleanVote(reaction.vote!!, it) } ?: return
        store.reactions(chat).filter { !it.outgoing && it.sender == sender && it.voteOn(target) != null }.forEach(store::deleteMessage)
        if (vote.choices.isEmpty()) return
        store.saveMessage(
            StoredMessage(
                id, chat, false, Content.Reaction(target, null, vote = vote), MessageState.RECEIVED, clock.millis(), read = true,
                expiresAt = if (message == null) waitingLimit(chat) else null, sender = sender,
            ),
        )
    }

    private fun takePollReaction(chat: String, id: String, from: String, reaction: Content.Reaction) {
        if (reaction.vote != null) saveVote(chat, id, from, reaction)
        if (reaction.pollEnd) applyPollEnd(chat, from, reaction.target)
    }

    /** [from] beendet seine Umfrage. Die eines anderen läuft weiter. Nur in einer Transaktion. */
    private fun applyPollEnd(chat: String, from: String, target: String) {
        val sender = from.takeIf { Group.idOf(chat) != null }
        store.messages(chat).firstOrNull { !it.outgoing && it.id == target && it.sender == sender && it.poll?.closed == false }?.let(::close)
    }

    /** Kommt das, worauf sich eine Antwort bezieht, nie, soll sie nicht liegen bleiben. */
    private fun waitingLimit(chat: String) = clock.millis() + minOf((timer(chat) ?: Int.MAX_VALUE) * 1000L, KEEP_ANSWER_MILLIS)

    private val StoredMessage.poll: Poll? get() = (content as? Content.Text)?.poll

    private fun StoredMessage.voteOn(id: String): Vote? = (content as? Content.Reaction)?.takeIf { it.target == id }?.vote

    private val StoredMessage.meeting: Meeting? get() = (content as? Content.Text)?.meeting

    private fun StoredMessage.answerTo(id: String): Answer? = (content as? Content.Reaction)?.takeIf { it.target == id }?.answer

    private fun dropOlderAnswers(message: StoredMessage) {
        val id = (message.content as? Content.Reaction)?.takeIf { it.answer != null || it.vote != null }?.target ?: return
        for (row in store.reactions(message.chat).takeWhile { !it.outgoing || it.id != message.id }) {
            if (row.outgoing && (row.answerTo(id) != null || row.voteOn(id) != null)) store.deleteMessage(row)
        }
    }

    private fun dropAnswers(chat: String, id: String, which: (Answer) -> Boolean) {
        for (row in store.reactions(chat)) if (row.answerTo(id)?.let(which) == true) store.deleteMessage(row)
    }

    /** Wen man blockiert hat, der erfährt auch in einer Gruppe nichts von eigenen Treffen und Antworten. */
    private fun unblocked(group: Group) = others(group).filter { store.contact(it)?.blocked != true }

    private fun enqueueUnblocked(chat: String, content: Content): String =
        Group.idOf(chat)?.let { enqueueGroup(chat, unblocked(checkNotNull(store.group(it))), content) } ?: enqueue(chat, content)

    /** Damit eine Änderung oder Stimme ein hier gelöschtes oder abgelaufenes Treffen und eine solche Umfrage nicht zurückbringt. */
    private fun rememberTarget(chat: String, id: String) {
        store.markSeen(chat, "m:$id", clock.millis())
        // Ab jetzt enden wartende Antworten mit dem Treffen.
        for (row in store.reactions(chat)) if (row.expiresAt != null && (row.answerTo(id) != null || row.voteOn(id) != null)) store.saveMessage(row.copy(expiresAt = null))
    }
    private fun knewTarget(chat: String, id: String) = store.wasSeen(chat, "m:$id")

    /** Ein Vorschlag oder Sticker, wie er gespeichert wird. Unbrauchbare Angaben fallen weg, der Text bleibt. */
    private fun received(chat: String, id: String, content: Content): Content {
        if (content !is Content.Text) return content
        if (content.poll != null) return content.copy(meeting = null, sticker = null, poll = cleanPoll(content.poll)?.also { rememberTarget(chat, id) })
        val meeting = content.meeting ?: return content.copy(sticker = content.sticker?.let(::cleanSticker))
        return content.copy(sticker = null, meeting = cleanMeeting(meeting)?.also { rememberTarget(chat, id) })
    }

    /**
     * Änderung oder Absage von [from]. Sie wird in den Vorschlag eingearbeitet und erscheint nie als eigene Nachricht.
     * [id] ist ihre eigene Kennung. Nur in einer Transaktion.
     */
    private fun applyMeeting(chat: String, from: String, id: String, content: Content.Text): StoredMessage? {
        val of = content.meeting?.of ?: return null
        if (of.length !in 1..MAX_ID || store.wasSeen(from, deletedMark(chat, of)) || store.outgoing(of) != null) return null
        val sent = cleanMeeting(content.meeting)?.copy(of = null) ?: return null
        val sender = from.takeIf { Group.idOf(chat) != null }
        val known = store.messages(chat).firstOrNull { !it.outgoing && it.id == of }
        if (known == null) {
            if (sent.cancelled || knewTarget(chat, of) || store.hasIncoming(chat, of)) return null
            rememberTarget(chat, of)
            return StoredMessage(of, chat, false, content.copy(meeting = sent.copy(changedAt = clock.millis()), poll = null, sticker = null), MessageState.RECEIVED, clock.millis(), read = false, sender = sender)
                .also(store::saveMessage)
        }
        if (known.sender != sender) return null
        val before = known.content as? Content.Text ?: return null
        // Kam der Vorschlag noch in einer älteren Version an, steht hier nur sein Text. Dann bleibt es auch jetzt beim Text.
        val old = before.meeting ?: return StoredMessage(
            id, chat, false, Content.Text(content.text, content.expiresAfter), MessageState.RECEIVED, clock.millis(), read = false, sender = sender,
        ).also(store::saveMessage)
        if (old.cancelled || sent.revision <= old.revision) return null
        val moved = sent.at != old.at || sent.place != old.place
        // Eine Zusage gilt nie für eine andere Zeit, auch wenn der Absender das behauptet.
        val new = if (moved && sent.asked <= old.revision) sent.copy(asked = sent.revision) else sent
        dropAnswers(chat, of) { it.revision < new.asked }
        rememberTarget(chat, of)
        return known.copy(content = before.copy(text = content.text, meeting = new.copy(changedAt = clock.millis())), read = false).also(store::saveMessage)
    }

    /**
     * Antwort von [from] auf ein Treffen. In einer Gruppe kann sie vor dem Vorschlag da sein, dann wartet sie. Je Person
     * bleibt nur die letzte liegen. Nur in einer Transaktion.
     */
    private fun saveAnswer(chat: String, id: String, from: String, reaction: Content.Reaction): StoredMessage? {
        val answer = reaction.answer ?: return null
        val target = reaction.target
        val sender = from.takeIf { Group.idOf(chat) != null }
        if (target.length !in 1..MAX_ID) return null
        val message = store.messages(chat).firstOrNull { it.id == target }
        if (message == null) {
            // Im Einzelchat gehört das Treffen einem selbst. Fehlt es, ist es gelöscht.
            if (sender == null || knewTarget(chat, target)) return null
        } else {
            val meeting = message.meeting ?: return null
            if (!message.outgoing && message.sender == sender || answer.revision < meeting.asked) return null
        }
        val limit = if (message == null) waitingLimit(chat) else null
        val before = store.reactions(chat).filter { !it.outgoing && it.sender == sender && it.answerTo(target) != null }
        if (before.any { it.answerTo(target)!!.revision > answer.revision }) return null
        before.forEach(store::deleteMessage)
        val news = message?.outgoing == true && answer.going != null
        return StoredMessage(
            id, chat, false, Content.Reaction(target, null, answer = answer), MessageState.RECEIVED, clock.millis(), read = !news, expiresAt = limit, sender = sender,
        ).also(store::saveMessage)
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
            if (message.state != MessageState.NOT_DELIVERED || message.content == Content.Deleted) return@transaction
            // Ihre Datei gibt es nicht mehr.
            if ((message.content as? Content.Once)?.gone == true) return@transaction
            // Vielleicht fehlt nur die letzte Änderung. Sie legt das Treffen auch an, wo es noch gar nicht ist.
            if ((message.meeting?.revision ?: 1) > 1) return@transaction sendMeetingChange(message)
            val group = Group.idOf(message.chat)
            // Wer nicht mehr dabei ist, bekommt es auch beim zweiten Versuch nicht.
            val open = store.deliveries(message.chat, message.id).filter { it.member in group?.let(store::group)?.members.orEmpty() }
            if (group != null && open.isEmpty()) return@transaction
            store.saveMessage(
                message.copy(content = message.content?.let(::withoutUpload), state = MessageState.WAITING, expiresAt = message.content?.let { sendLimit(it, message.timestamp) }),
            )
            if (group == null) store.putOutbox(OutboxItem(message.id, message.chat, null))
            else for (delivery in open) {
                store.saveDelivery(delivery.copy(state = MessageState.WAITING))
                store.putOutbox(OutboxItem(delivery.envelopeId, delivery.member, null))
            }
        }
        outboxWake.trySend(Unit)
    }

    /** Eine früher hochgeladene Datei kann abgelaufen sein, also wird sie beim Senden neu hochgeladen. */
    private fun withoutUpload(content: Content): Content =
        if (content is Content.Attachment) content.withBlob(NOT_UPLOADED, ByteArray(0), ByteArray(0)) else content

    /**
     * Lädt Bild oder Sprachnachricht einmalig vom Server und danach nur noch vom Gerät. [beforeStart] kommt erst, wenn
     * kein anderes Laden mehr vorher dran ist, und kann es mit einer Ausnahme noch verhindern.
     */
    suspend fun loadAttachment(message: StoredMessage, beforeStart: () -> Unit = {}): ByteArray {
        // Hier läge sonst entschlüsselt, was sich nur einmal öffnen lassen soll.
        if (message.content is Content.Once || isOver(message)) throw AttachmentUnavailableException()
        val name = imageName(message.chat, message.outgoing, message.id)
        images.read(name)?.let { return it }
        // Nur ein Abruf zur Zeit: Der erste löscht die Datei vom Server, der zweite fände nichts mehr.
        val loading = if (message.content is Content.Video) videoLoading else imageLoading
        return loading.withLock {
            images.read(name) ?: run {
                beforeStart()
                lateinit var plain: ByteArray
                download(message, name) { plain = it }
                plain
            }
        }
    }

    /** Ob die Zeit um, aber noch nichts gelöscht ist. Fragt den Speicher, denn [message] kann von vor dem Lesen sein. */
    private fun isOver(message: StoredMessage) = store.expired(clock.millis())
        .any { it.chat == message.chat && it.outgoing == message.outgoing && it.id == message.id }

    /** [opened] bekommt den Inhalt. Bleibt er verschlossen, liegt auch die Datei so da, wie sie vom Server kam. */
    private suspend fun download(message: StoredMessage, name: String, opened: (ByteArray) -> Unit) {
        val content = message.content as? Content.Attachment
        if (message.outgoing || content == null || !BLOB_ID.matches(content.blobId)) throw AttachmentUnavailableException()
        val data = try {
            authorized { api.downloadBlob(content.blobId) }
        } catch (e: ApiRejected) {
            if (e.status == 404) throw AttachmentUnavailableException() else throw e
        }
        if (!sha256(data).contentEquals(content.sha256)) throw AttachmentUnavailableException()
        val kept = if (content is Content.Once) data else try {
            BlobCipher.decrypt(content.key, data)
        } catch (_: UndecryptableException) {
            throw AttachmentUnavailableException()
        }
        whileWriting(name) { images.write(name, kept) }
        // Vorgemerkt, falls das Löschen unten nicht klappt. Das hängt nur am Holen und verrät nichts über das Öffnen.
        val once = content is Content.Once && Group.idOf(message.chat) == null
        if (once) store.transaction { discardLater(content.blobId) }
        // Beim Laden gelöscht oder abgelaufen: Dann darf auch die Datei nicht bleiben, weder hier noch auf dem Server.
        val gone = store.messages(message.chat).none { !it.outgoing && it.id == message.id && it.content != Content.Deleted } || isOver(message)
        if (gone) images.delete(name)
        // In einer Gruppe brauchen die anderen die Datei noch. Der Server löscht sie nach 30 Tagen.
        // Hier liegt sie schon, also auch dann, wenn das Laden gerade abgebrochen wird.
        if (once) withContext(NonCancellable) { discardPending(content.blobId) }
        else if (Group.idOf(message.chat) == null) try {
            withContext(NonCancellable) { api.deleteBlob(content.blobId) }
        } catch (_: ApiRejected) {
        } catch (_: IOException) {
            // Der Server löscht es spätestens nach 30 Tagen selbst.
        }
        if (gone) throw AttachmentUnavailableException()
        opened(kept)
    }

    /** Gibt die Kennung auf dem Server zurück. */
    private suspend fun upload(message: StoredMessage, content: Content.Attachment): String {
        val plain = images.read(imageName(message.chat, true, message.id)) ?: throw AttachmentUnavailableException()
        val (key, data) = BlobCipher.encrypt(plain)
        val blobId = authorized { api.uploadBlob(data) }
        store.transaction {
            // Beim Hochladen gelöscht: Speichern brächte die Nachricht zurück.
            if (stillThere(message.id)) store.saveMessage(store.outgoing(message.id)!!.copy(content = content.withBlob(blobId, key, sha256(data))))
        }
        return blobId
    }

    private fun stillThere(id: String) =
        store.outgoing(id).let { it != null && it.content != Content.Deleted && (it.content as? Content.Once)?.gone != true }

    private suspend fun discardUpload(blobId: String) {
        try {
            authorized { api.deleteBlob(blobId) }
        } catch (_: Exception) {
            // Der Server löscht es spätestens nach 30 Tagen selbst.
            currentCoroutineContext().ensureActive()
        }
    }

    /**
     * Räumt verschlüsselte Dateien weg, zu denen es keine Nachricht mehr gibt, etwa nach einem Absturz beim Löschen.
     * Gelöschtes kommt nicht wieder, deshalb bleibt im Zweifel alles liegen. Wirft, wenn sich die Nachrichten nicht lesen lassen.
     */
    fun deleteOrphanedFiles() {
        // Erst die Dateien, dann was gerade entsteht, zuletzt die Nachrichten: Was dazwischen dazukommt, steht nicht auf der Liste.
        val files = images.names().filter(ATTACHMENT_FILE::matches)
        if (files.isEmpty()) return
        // In der Transaktion kann niemand zugleich eine Sicherung einlesen oder das Konto löschen.
        store.transaction {
            if (store.username() == null) return@transaction
            val busy = writing.toSet()
            val used = mutableSetOf<String>()
            store.forEachMessage { chat, outgoing, id -> used += imageName(chat, outgoing, id) }
            // Dateien, aber keine einzige Nachricht: Das sieht eher nach einem Fehler aus.
            if (used.isEmpty()) return@transaction
            used += moments.fileNames()
            for (file in files) {
                val name = file.removeSuffix(PART)
                // Eine halb geschriebene liest niemand mehr, auch wenn es die Nachricht noch gibt. Vor jedem Löschen
                // noch einmal fragen: Ein gerade begonnenes Laden nutzt vielleicht den Namen eines Rests.
                if (name !in busy && name !in writing && (file != name || name !in used)) images.delete(file)
            }
        }
    }

    private fun <T> whileWriting(name: String, block: () -> T): T {
        writing += name
        try {
            return block()
        } finally {
            writing -= name
        }
    }

    private fun sha256(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)

    private fun outgoing(item: OutboxItem) =
        checkNotNull(store.outgoing(store.delivery(item.messageId)?.messageId ?: item.messageId))

    /** Was nur dieses Handy an einem Treffen vermerkt. */
    private fun withoutNotes(content: Content): Content =
        if (content is Content.Text && content.meeting != null) content.copy(meeting = content.meeting.copy(notes = emptyList())) else content

    /** Was der Empfänger dieses Umschlags zu lesen bekommt. */
    private fun payload(item: OutboxItem): Content {
        val message = outgoing(item)
        val content = withoutNotes(message.content!!)
        val delivery = store.delivery(item.messageId) ?: return content
        if (content is Content.Reaction && content.call != null) {
            return content.copy(call = content.call.copy(waited = (clock.millis() - message.timestamp).coerceAtLeast(0)))
        }
        if (moments.owns(delivery.chat)) return (content as Content.Reaction).let { it.copy(moment = moments.outgoing(it.moment!!)) }
        if (delivery.chat == INTERESTS) {
            // Ab hier kann er sie haben, auch wenn die Bestätigung ausbleibt.
            if (interestsIn(delivery).orEmpty().isNotEmpty()) store.saveContact(store.contact(item.chat)!!.copy(knowsInterests = true))
            return content
        }
        if (delivery.chat == PICTURE || delivery.chat == HELLO || delivery.chat == NAME || delivery.chat == CALL || agreement(delivery)) return content
        if (delivery.chat == DELETE) return content
        if (delivery.chat.startsWith(MEETING)) {
            val change = changedMeeting(message)!!
            return if (delivery.chat == MEETING) change else Content.InGroup(groupOf(delivery.chat), delivery.messageId, change, store.displayName())
        }
        val group = groupOf(delivery.chat)
        val keys = Group.idOf(delivery.chat)?.let { tell(it, delivery.member) }
        return Content.InGroup(group, delivery.messageId, content, store.displayName(), keys, if (keys != null) store.group(group)?.revision else null)
    }

    private fun agreement(delivery: Delivery?) = delivery?.chat?.startsWith(StatusSharing.CHAT) == true

    /** Treffen, Umfragen und Antworten darauf gehen nicht an Blockierte und Ehemalige, auch wenn sie das erst nach dem Einreihen wurden. */
    private fun unwanted(item: OutboxItem): Boolean {
        val delivery = store.delivery(item.messageId)
        val message = store.outgoing(delivery?.messageId ?: item.messageId) ?: return false
        val reaction = message.content as? Content.Reaction
        if (message.meeting == null && message.poll == null && reaction?.answer == null && reaction?.vote == null && reaction?.pollEnd != true &&
            delivery?.chat?.startsWith(MEETING) != true
        ) return false
        if (store.contact(item.chat)?.blocked == true) return true
        val group = delivery?.chat?.let(::groupOf).orEmpty()
        return group.isNotEmpty() && item.chat !in store.group(group)?.members.orEmpty()
    }

    /** Was die Änderung [order] mitteilt. null, wenn es das Treffen nicht mehr gibt. */
    private fun changedMeeting(order: StoredMessage): Content.Text? {
        val id = (order.content as? Content.Reaction)?.target ?: return null
        val content = store.outgoing(id)?.content as? Content.Text ?: return null
        return content.meeting?.let { content.copy(meeting = it.copy(of = id, notes = emptyList())) }
    }

    /**
     * true, wenn das eine Absprache über den Status oder etwas zu einem Moment ist, das der Empfänger nicht mehr
     * bekommen darf. Dann ist es weg.
     */
    private fun withdrawn(item: OutboxItem): Boolean {
        if (isMoment(item)) {
            val message = store.outgoing(store.delivery(item.messageId)!!.messageId)
            if (!moments.withdrawn(item.chat, (message?.content as? Content.Reaction)?.moment, message?.timestamp ?: 0)) return false
            fail(item.messageId)
            return true
        }
        if (unwanted(item)) {
            fail(item.messageId)
            return true
        }
        val once = store.outgoing(store.delivery(item.messageId)?.messageId ?: item.messageId)
        if (once != null && onceOver(once)) {
            store.transaction { giveUpOnce(once) }
            return true
        }
        val waiting = store.delivery(item.messageId) ?: return false
        if (waiting.chat.startsWith(MEETING) && store.outgoing(waiting.messageId)?.let(::changedMeeting) == null) {
            fail(item.messageId)
            return true
        }
        if (waiting.chat == INTERESTS && interestsIn(waiting).orEmpty().isNotEmpty()) {
            val contact = store.contact(item.chat)
            if (contact?.let(::mayGetInterests) == true) return false
            store.transaction {
                store.outgoing(waiting.messageId)?.let(store::deleteMessage)
                if (contact?.knowsInterests == true) sendInterests(emptyList(), item.chat)
            }
            return true
        }
        val delivery = waiting.takeIf(::agreement) ?: return false
        val key = (store.outgoing(delivery.messageId)?.content as? Content.Reaction)?.status
        if (key != null && status.stillValid(item.chat, key)) return false
        store.transaction { store.deleteMessages(delivery.chat) }
        return true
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
        // Am Platzhalter steht, wie weit sein Löschauftrag ist.
        if (delivery.chat.startsWith(DELETE)) (message.content as? Content.Reaction)?.let { order ->
            store.outgoing(order.target)?.takeIf { it.content == Content.Deleted }?.let {
                // Fertig ist das Löschen erst, wenn niemand mehr wartet. Einer allein genügt hier nicht.
                val open = states.firstOrNull { s -> s != MessageState.SENT && s != MessageState.DELIVERED }
                store.saveMessage(it.copy(state = if (MessageState.WAITING in states) MessageState.WAITING else open ?: state))
            }
        }
        // Ebenso steht am Treffen, wie weit seine letzte Änderung ist.
        if (delivery.chat.startsWith(MEETING)) (message.content as? Content.Reaction)?.let { order ->
            store.outgoing(order.target)?.takeIf { it.meeting != null }?.let { meeting ->
                // Eine Wiederholung für einen allein sagt nichts darüber, wie weit die anderen sind.
                if (order.name == null) store.saveMessage(sentAs(meeting, state))
                else if (state == MessageState.DELIVERED) repeated(delivery.chat, meeting, order.name)
                // Wer es erst so bekam, den muss auch das Löschen erreichen.
                val known = store.deliveries(meeting.chat, meeting.id).map { it.member }
                if (delivery.chat != MEETING) for (one in store.deliveries(delivery.chat, delivery.messageId)) {
                    if (one.state in ARRIVED && one.member !in known) store.saveDelivery(Delivery(UUID.randomUUID().toString(), meeting.chat, meeting.id, one.member, MessageState.DELIVERED))
                }
            }
        }
        if (delivery.chat.startsWith(CONTROL)) {
            // Eine Änderung wartet auch auf die Bestätigung der Zustellung, denn ihr Stand steht am Treffen.
            // Ebenso das Leeren der Interessen.
            val clears = delivery.chat == INTERESTS && interestsIn(delivery)?.isEmpty() == true
            if (clears) for (one in store.deliveries(delivery.chat, delivery.messageId)) if (one.state == MessageState.DELIVERED) {
                store.contact(one.member)?.let { store.saveContact(it.copy(knowsInterests = false)) }
            }
            val open = if (delivery.chat.startsWith(MEETING) || clears) UNSENT + MessageState.SENT else UNSENT
            if (states.none { it in open }) {
                // Erst danach löschen, denn mit der Nachricht gehen auch die Angaben je Empfänger.
                moments.settled(delivery.chat, reached = store.deliveries(delivery.chat, delivery.messageId).filter { it.state != MessageState.NOT_DELIVERED }.map { it.member })
                store.deleteMessage(message)
            }
            return
        }
        // Wie weit ein geändertes Treffen ist, sagt seine Änderung, nicht mehr der erste Vorschlag.
        if (message.meeting != null && changing(message)) return
        store.saveMessage(sentAs(message, state))
        clearOnce(message.id)
        if (state in ARRIVED) dropOlderAnswers(message)
    }

    /** Bei [name] ist die Änderung jetzt angekommen. Was an das alte Handy ging, meldet der Server als nicht zugestellt, das gilt damit nicht mehr. */
    private fun repeated(chat: String, meeting: StoredMessage, name: String) {
        if (meeting.state == MessageState.NOT_DELIVERED) store.saveMessage(sentAs(meeting, MessageState.SENT))
        for (order in store.reactions(chat)) {
            val change = order.content as? Content.Reaction ?: continue
            if (change.target != meeting.id || change.name != null) continue
            val old = store.deliveries(chat, order.id).firstOrNull { it.member == name && it.state == MessageState.SENT } ?: continue
            store.saveDelivery(old.copy(state = MessageState.DELIVERED))
            combine(old)
        }
    }

    private fun changing(message: StoredMessage) = store.reactions(MEETING + Group.idOf(message.chat).orEmpty()).any { (it.content as? Content.Reaction)?.target == message.id }

    private fun sentAs(message: StoredMessage, state: MessageState): StoredMessage {
        val sent = state == MessageState.SENT || state == MessageState.DELIVERED
        return message.copy(state = state).let { if (sent) startExpiry(it) else it }
    }

    private fun enqueue(to: String, content: Content, id: String = UUID.randomUUID().toString()): String {
        Group.idOf(to)?.let { return enqueueGroup(to, checkNotNull(store.group(it)).let(::others), content, id) }
        store.transaction {
            // Wer jemandem aus einer Gruppe direkt schreibt, hat ihn ab dann als Kontakt.
            val joins = store.contact(to)?.takeIf { !it.listed || it.request }
            if (joins != null) store.saveContact(joins.copy(listed = true, request = false))
            // Vor der Nachricht, damit das Gegenüber gleich sieht, von wem sie ist.
            tellName(to)
            val now = clock.millis()
            val message = StoredMessage(id, to, true, content, MessageState.WAITING, now, read = true, expiresAt = sendLimit(content, now))
            store.saveMessage(message)
            store.putOutbox(OutboxItem(id, to, null))
            if (joins != null) renewPicture(to)
            if (message.isWritten && store.contact(to)?.hasPicture == false) ownPicture()?.let { sendPicture(it, listOf(to)) }
            if (message.isContact) status.wrote(to)
            if (joins != null) welcome()
            if (message.isWritten) repeatInterests(to)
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

    // --- Interessen ---

    /**
     * Neue bekommen nur, wer angenommen und nicht versteckt ist. Das Leeren erreicht jeden, der welche hat, auch
     * inzwischen Blockierte und Versteckte.
     */
    fun setInterests(words: List<String>) {
        val chosen = cleanInterests(words)
        store.transaction {
            if (chosen == store.interests()) return@transaction
            store.saveInterests(chosen)
            val clearing = store.outbox().filter { item -> store.delivery(item.messageId)?.takeIf { it.chat == INTERESTS }?.let(::interestsIn)?.isEmpty() == true }
                .map { it.chat }.toSet()
            // Was noch vom alten Stand unterwegs ist, braucht niemand mehr.
            store.deleteMessages(INTERESTS)
            for (contact in store.contacts()) {
                if (chosen.isNotEmpty() && mayGetInterests(contact)) sendInterests(chosen, contact.username)
                else if (contact.username in clearing || chosen.isEmpty() && contact.knowsInterests) sendInterests(emptyList(), contact.username)
            }
        }
        outboxWake.trySend(Unit)
    }

    private fun receiveInterests(from: String, words: List<String>, known: Boolean) {
        if (known) store.contact(from)?.let { store.saveContact(it.copy(interests = cleanInterests(words))) }
    }

    private fun mayGetInterests(contact: Contact) = contact.listed && !contact.request && !contact.blocked && !contact.hidden

    /**
     * Je Kontakt ein eigener Auftrag, der einen älteren ersetzt. Ob jemand welche haben kann, vermerkt erst [payload], und erst die
     * bestätigte Zustellung des Leerens nimmt das zurück, siehe [combine]. Nur in einer Transaktion.
     */
    private fun sendInterests(words: List<String>, to: String) {
        for (old in store.reactions(INTERESTS)) if (store.deliveries(INTERESTS, old.id).any { it.member == to }) store.deleteMessage(old)
        enqueueGroup(INTERESTS, listOf(to), Content.Reaction("", null, interests = words))
        store.markSeen(to, interestsMark(), clock.millis())
    }

    private fun interestsMark() = "i:${clock.millis() / WEEK_MILLIS}"

    private fun interestsIn(delivery: Delivery) = (store.outgoing(delivery.messageId)?.content as? Content.Reaction)?.interests

    /** Nach dem Aufheben, Einblenden oder einem neuen Schlüssel: Inzwischen kann sich etwas geändert haben. Nur in einer Transaktion. */
    private fun renewInterests(name: String) {
        val contact = store.contact(name)?.takeIf(::mayGetInterests) ?: return
        if (contact.knowsInterests || store.interests().isNotEmpty()) sendInterests(store.interests(), name)
    }

    /**
     * Vermerkt, wer neu dazugekommen ist, und schickt ihm die Interessen. Ging das Leeren verloren, geht es einmal in der Woche
     * wieder hinaus. Mehrfach aufrufen schadet nicht.
     */
    private fun welcome() = store.transaction {
        val words = store.interests()
        for (contact in store.contacts()) {
            val new = contact.listed && !contact.request && contact.addedAt == null
            if (new) store.saveContact(contact.copy(addedAt = clock.millis()))
            val due = if (words.isEmpty()) contact.knowsInterests && !store.wasSeen(contact.username, interestsMark()) else new && mayGetInterests(contact)
            if (due) sendInterests(words, contact.username)
        }
    }

    /**
     * Ältere Versionen überlesen die Interessen, darum gehen sie höchstens einmal in der Woche noch einmal mit, wenn man jemandem ohnehin
     * schreibt. Gingen sie von allein an alle zugleich, sähe der Server daran, wer die Kontakte sind und wer davon versteckt ist.
     */
    private fun repeatInterests(to: String) {
        val words = store.interests()
        if (words.isNotEmpty() && store.contact(to)?.let(::mayGetInterests) == true && !store.wasSeen(to, interestsMark())) sendInterests(words, to)
    }

    /** Eine Sicherung kann alte Interessen zurückbringen, auch längst geleerte. Wer keine haben soll, bekommt das Leeren. Nur in einer Transaktion. */
    private fun interestsForNewDevice(name: String) {
        val contact = store.contact(name) ?: return
        if (mayGetInterests(contact)) sendInterests(store.interests(), name)
        else if (contact.listed && !contact.request || contact.knowsInterests) sendInterests(emptyList(), name)
    }

    // --- Profilbild ---

    /**
     * null entfernt es, und zwar bei jedem, der es hat, auch bei Blockierten und Vergessenen. Ein neues bekommen nur
     * Kontakte, die schon eins haben oder denen man geschrieben hat. Eine Reaktion oder ein Anruf genügt nicht, ebenso
     * wenig, dass jemand selbst schreibt oder in derselben Gruppe ist.
     */
    fun setPicture(jpeg: ByteArray?) {
        require(jpeg == null || jpeg.size in 1..MAX_PICTURE) { "invalid picture" }
        store.transaction {
            store.savePicture(store.username()!!, jpeg)
            // Wer noch auf das Entfernen wartet, hat vielleicht noch ein altes, obwohl hier keins mehr vermerkt ist.
            val removing = waitingPictures().filter { (_, picture) -> picture.jpeg == null }.map { (name, _) -> name }.toSet()
            // Was noch vom alten Bild unterwegs ist, braucht niemand mehr.
            store.deleteMessages(PICTURE)
            val contacts = store.contacts()
            val to = if (jpeg == null) emptyList() else contacts.filter { contact ->
                mayGetPicture(contact) && (contact.hasPicture || store.messages(contact.username).any { it.isWritten })
            }.map { it.username }
            val without = contacts.filter { it.username in removing || jpeg == null && it.hasPicture }.map { it.username } - to.toSet()
            if (to.isNotEmpty()) sendPicture(jpeg, to)
            if (without.isNotEmpty()) sendPicture(null, without)
        }
        outboxWake.trySend(Unit)
    }

    private fun ownPicture() = store.username()?.let(store::picture)

    private fun mayGetPicture(contact: Contact) = contact.listed && !contact.request && !contact.blocked

    /** Wer eins hat und jetzt wieder Kontakt ist, hat vielleicht ein neues verpasst. Nur in einer Transaktion. */
    private fun renewPicture(name: String) {
        if (store.contact(name)?.let { it.hasPicture && mayGetPicture(it) } == true) ownPicture()?.let { sendPicture(it, listOf(name)) }
    }

    /**
     * Das Gegenüber ist mit einer Sicherung umgezogen. Darin kann ein altes Bild stehen, auch eins, das längst entfernt
     * ist. Wer keins haben soll, bekommt deshalb das Entfernen noch einmal. Nur in einer Transaktion.
     */
    private fun pictureForNewDevice(name: String) {
        val contact = store.contact(name)?.takeIf(::mayGetPicture) ?: return
        sendPicture(if (contact.hasPicture) ownPicture() else null, listOf(name))
    }

    /** Ob an ihn noch ein Bild wartet. Es geht auch nach einem Schlüsselwechsel hinaus. */
    private fun pictureWaiting(name: String) = waitingPictures().any { (to, picture) -> to == name && picture.jpeg != null }

    /** Wer noch auf ein Bild oder das Entfernen wartet. */
    private fun waitingPictures(): List<Pair<String, Content.Picture>> = store.outbox().mapNotNull { item ->
        val delivery = store.delivery(item.messageId)?.takeIf { it.chat == PICTURE } ?: return@mapNotNull null
        (store.outgoing(delivery.messageId)?.content as? Content.Reaction)?.picture?.let { item.chat to it }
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
            (if (missed) message else startExpiry(message)).also(store::saveMessage).also { if (it.isContact) status.wrote(peer) }
        }
        if (outgoing) outboxWake.trySend(Unit)
        if (missed && note != null) incomingMessages.tryEmit(note)
    }

    /** Nur angenommene Kontakte, deren Schlüssel feststeht. Gilt in beide Richtungen. */
    fun canCall(name: String) = store.contact(name)?.let(::mayCall) == true

    private fun mayCall(contact: Contact) = contact.reachable

    private fun passOnCalls() {
        if (!caughtUp || waitingSignals.isEmpty()) return
        callSignals.tryEmit(waitingSignals.toList())
        waitingSignals.clear()
    }

    private fun others(group: Group) = group.members - store.username()!!

    private fun enqueueGroup(chat: String, to: List<String>, content: Content, id: String = UUID.randomUUID().toString()): String {
        store.transaction {
            // Ohne Empfänger gilt sie sofort als zugestellt.
            val state = combinedState(to.map { MessageState.WAITING })
            val now = clock.millis()
            store.saveMessage(sentAs(StoredMessage(id, chat, true, content, state, now, read = true, expiresAt = sendLimit(content, now)), state))
            for (member in to) {
                val envelope = UUID.randomUUID().toString()
                store.saveDelivery(Delivery(envelope, chat, id, member, MessageState.WAITING))
                store.putOutbox(OutboxItem(envelope, member, null))
            }
            clearOnce(id)
        }
        outboxWake.trySend(Unit)
        return id
    }

    /** true, wenn der Server bei den Schlüsseln um Geduld bittet. */
    private suspend fun flushOutbox(): Boolean {
        slowDown = false
        refreshVouching()
        quietly { status.settleIfDue() }
        val skipped = mutableSetOf<String>()
        // Ein Moment lädt vielleicht erst ein Video hoch. Was jetzt schon wartet, geht deshalb vorher hinaus.
        for (waiting in store.outbox().sortedBy(::isMoment)) {
            // Der Server löscht ihn vielleicht nicht rechtzeitig. Nachrichten an denselben Kontakt gehen trotzdem weiter.
            if (isMoment(waiting)) {
                val clip = clip(waiting)
                if (!(if (clip != null) moments.clipsReady else moments.ready)) continue
                // Hält den Chat nicht auf: Nur dieser Clip wartet noch auf seine Datei oder auf Platz.
                if (clip != null && (waiting.chat in clipsBusy || clip.action == MomentAction.SHARE && !moments.uploaded(clip.id) && store.outbox(waiting.messageId)?.let(::withdrawn) == false)) continue
            }
            // Je Chat nur eine Nachricht zur Zeit, sonst könnte eine spätere eine abgewiesene überholen.
            // Wird der Chat während des Durchlaufs frei, ist trotzdem erst beim nächsten Mal die älteste dran.
            if (waiting.chat in occupied) skipped += waiting.chat
            if (waiting.chat in skipped) continue
            // Inzwischen kann sie zugestellt oder gelöscht sein.
            val item = store.outbox(waiting.messageId) ?: continue
            if (mismatched(item)) {
                // Nur diese Gruppe wartet. Einzelchat und andere Gruppen gehen weiter.
                holdBack(item)
                if (store.outbox(item.messageId) == null) continue
                askForKey(item.chat)
                if (mismatched(item)) continue
            }
            val frame = prepare(item)
            if (frame == null) {
                if (mismatched(item)) continue
                // Reihenfolge wahren: Nach einer wartenden Nachricht keine spätere vorziehen.
                if (store.outbox(item.messageId) != null) skipped += item.chat
                continue
            }
            inFlight[item.messageId] = InFlight(frame.toAccountId, item.chat)
            occupied += item.chat
            api.send(frame)
        }
        discardPending()
        return slowDown
    }

    /** null, wenn die Nachricht gerade nicht gesendet werden kann. */
    private suspend fun prepare(item: OutboxItem): ClientFrame.Send? {
        try {
            if (withdrawn(item)) return null
            if (store.contact(item.chat)?.pendingIdentityKey != null) throw IdentityChangedException(item.chat)
            ensureSession(item.chat)
            // Beim ersten Kontakt kennt man den Schlüssel erst jetzt.
            if (mismatched(item)) {
                holdBack(item)
                return null
            }
            // Inzwischen gelöscht.
            val message = store.outgoing(store.delivery(item.messageId)?.messageId ?: item.messageId) ?: return null
            (message.content as? Content.Reaction)?.moment?.let { if (it.action == MomentAction.SHARE) moments.ensureUploaded(it.id) }
            val uploaded = if (message.content is Content.Attachment && message.content.blobId == NOT_UPLOADED) {
                upload(message, message.content)
            } else null
            var frame: ClientFrame.Send? = null
            try {
                frame = seal(item)
            } finally {
                // Diese Kennung kennt noch niemand. Ist die Nachricht inzwischen gelöscht, braucht die Datei auch niemand mehr.
                if (uploaded != null && frame == null && !stillThere(message.id)) discardUpload(uploaded)
            }
            return frame
        } catch (_: IdentityChangedException) {
            block(item.chat)
            withdrawn(item)
        } catch (_: AttachmentUnavailableException) {
            fail(item.messageId)
        } catch (_: InvalidBundleException) {
            // Das Konto des Empfängers ist defekt. Das darf andere Chats nicht aufhalten.
            fail(item.messageId)
        } catch (_: SessionExpiredException) {
            // Gilt gerade keine, bleiben die abgelegten: Es kann noch etwas unterwegs sein.
            if (crypto.hasSession(item.chat)) crypto.endSession(item.chat)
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

    /** Hochladen dauert, und inzwischen kann sich alles geändert haben. null, wenn die Nachricht nicht mehr hinausdarf. */
    private fun seal(item: OutboxItem): ClientFrame.Send? = store.transaction {
        val current = store.outbox(item.messageId) ?: return@transaction null
        if (withdrawn(item)) return@transaction null
        if (mismatched(item)) {
            holdBack(item)
            return@transaction null
        }
        // Bei einem Moment steht sein Alter darin. Ein alter Umschlag machte ihn beim Empfänger wieder jung, also jedes Mal ein neuer.
        // Der alte bleibt bis dahin liegen: Ohne ihn hielte das Löschen den Moment für nie verschickt.
        val ciphertext = current.ciphertext?.takeUnless { isMoment(item) } ?: run {
            crypto.encrypt(item.chat, payload(item).encode())
                .also { store.putOutbox(OutboxItem(item.messageId, item.chat, it)) }
        }
        val account = store.contact(item.chat)!!.accountId!!
        ClientFrame.Send(
            item.messageId, item.chat, account, ciphertext.type, ciphertext.body,
            quiet = agreement(store.delivery(item.messageId)) || isMoment(item), moment = isMoment(item), clip = clip(item) != null,
        )
    }

    /**
     * Nennt der Verwalter einen anderen Schlüssel als den, den man hat? Betrifft alles aus der Gruppe, auch die
     * Verwaltung: Name und Mitglieder sind ebenso privat wie die Nachrichten.
     */
    private fun mismatched(item: OutboxItem): Boolean {
        val chat = store.delivery(item.messageId)?.chat ?: return false
        return mismatched(groupOf(chat), item.chat)
    }

    /** Zu welcher Gruppe ein Umschlag gehört. */
    private fun groupOf(chat: String) = when {
        chat.startsWith(DELETE) -> chat.removePrefix(DELETE)
        chat.startsWith(MEETING) -> chat.removePrefix(MEETING)
        else -> chat.substring(1)
    }

    private fun mismatched(group: String, member: String) =
        store.group(group)?.let { keyStanding(it, store.contact(member)) } == KeyStanding.MISMATCH

    private fun holdBack(item: OutboxItem) {
        val sealed = store.outbox(item.messageId)?.ciphertext != null
        // Jede Transaktion lässt offene Bildschirme neu lesen, also nur wenn nötig.
        val delivery = store.delivery(item.messageId) ?: return
        // Bei Ehemaligen gibt es nichts mehr zu klären.
        // Ein Löschauftrag soll auch Ehemalige erreichen, deshalb wartet er wie alles andere auf die Klärung.
        if (!delivery.chat.startsWith(DELETE) && item.chat !in store.group(groupOf(delivery.chat))?.members.orEmpty()) return fail(item.messageId)
        if (!sealed && delivery.state == MessageState.BLOCKED_GROUP_KEY) return
        store.transaction {
            if (sealed) {
                store.putOutbox(OutboxItem(item.messageId, item.chat, null))
                forgetTold(item)
            }
            mark(item, MessageState.BLOCKED_GROUP_KEY)
        }
    }

    /** Was aus [group] an diese Mitglieder noch wartet, geht nicht mehr hinaus. */
    private fun dropWaiting(group: String, to: (String) -> Boolean) {
        for (item in store.outbox()) {
            val chat = store.delivery(item.messageId)?.chat ?: continue
            if (groupOf(chat) == group && to(item.chat)) fail(item.messageId)
        }
    }

    /**
     * Ohne die Gruppe lässt sich später kein Schlüssel mehr prüfen. Was an ein Mitglied mit fraglichem Schlüssel wartet,
     * verfällt deshalb, auch der eigene Abschied.
     */
    private fun forgetGroup(group: Group) {
        dropWaiting(group.id) { member ->
            val contact = store.contact(member)
            contact?.pendingIdentityKey != null || contact?.identityKey == null && member in group.keys || mismatched(group.id, member)
        }
        store.deleteMessages(HELD + group.id)
        dropUnvouched(group)
        store.deleteGroup(group.id)
        moments.check(group.chat)
    }

    /** Reste gelöschter Gruppen bekommt kein neuer Schlüssel. */
    private fun dropOrphans(username: String) {
        for (item in store.outbox()) if (item.chat == username) {
            val id = store.delivery(item.messageId)?.chat?.let(::groupOf) ?: continue
            if (GROUP_ID.matches(id) && store.group(id) == null) fail(item.messageId)
        }
    }

    /** Sonst erführe man nie, dass der Server inzwischen den richtigen Schlüssel nennt. */
    private suspend fun askForKey(username: String) {
        if (clock.millis() - (keyAsked[username] ?: 0) < KEY_AGAIN_MILLIS) return
        keyAsked[username] = clock.millis()
        val bundle = try {
            authorized { api.keyBundle(username) }
        } catch (e: ApiRejected) {
            // Beim nächsten Mal. Hier wartet nur, was ohnehin nicht hinausdarf.
            return
        }
        store.transaction {
            val contact = store.contact(username) ?: return@transaction
            if (bundle.identityKey.contentEquals(contact.pendingIdentityKey ?: contact.identityKey)) return@transaction
            if (bundle.identityKey.contentEquals(contact.identityKey)) return@transaction keepConfirmed(contact, bundle.accountId)
            try {
                crypto.startSession(username, bundle)
            } catch (_: IdentityChangedException) {
            } catch (_: InvalidBundleException) {
            }
        }
        quietly { status.check(username) }
    }

    private suspend fun ensureSession(username: String) {
        if (store.contact(username)?.accountId != null && crypto.hasSession(username)) return
        val bundle = authorized { api.keyBundle(username) }
        keyAsked[username] = clock.millis()
        var newDevice = false
        var accountBefore: String? = null
        val changed = store.transaction {
            val before = store.contact(username)
            val known = before?.identityKey
            val sameKey = known != null && known.contentEquals(bundle.identityKey)
            val device = crypto.sessionDevice(username)
            if (!sameKey || device != bundle.registrationId) {
                // Der Schlüsselwechsel muss gespeichert bleiben, also nicht aus der Transaktion werfen.
                try {
                    crypto.startSession(username, bundle)
                } catch (_: IdentityChangedException) {
                    return@transaction true
                }
            }
            // Nach einem Umzug ist die Kontonummer eine andere oder schon vergessen, auch wenn keine Sitzung mehr gilt.
            val moved = before?.accountId != bundle.accountId || device != null && device != bundle.registrationId
            newDevice = sameKey && moved
            accountBefore = before?.accountId
            store.saveContact(store.contact(username)!!.copy(accountId = bundle.accountId))
            if (newDevice) {
                pictureForNewDevice(username)
                interestsForNewDevice(username)
                meetingsForNewDevice(username)
            }
            // Vielleicht verwaltet man eine Gruppe mit diesem Kontakt und kann jetzt bürgen.
            if (known == null) outboxWake.trySend(Unit)
            false
        }
        if (changed) throw IdentityChangedException(username)
        if (newDevice) quietly { status.newDevice(username, accountBefore) }
    }

    private fun block(chat: String) = store.transaction {
        status.check(chat)
        for (item in store.outbox()) {
            if (item.chat != chat) continue
            if (mismatched(item)) {
                holdBack(item)
                continue
            }
            if (item.ciphertext != null) forgetTold(item)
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
            if (state == MessageState.NOT_DELIVERED) forgetTold(delivery)
            combine(delivery)
            return@transaction
        }
        if (store.outgoing(id)?.let { it.meeting != null && changing(it) } != true) store.setState(id, state)
        if (state != MessageState.NOT_DELIVERED) store.outgoing(id)?.let {
            store.saveMessage(startExpiry(it))
            dropOlderAnswers(it)
            clearOnce(id)
        }
        store.removeOutbox(id)
    }

    // --- Verbindung ---

    /** Verbindung sofort neu versuchen, z. B. wenn das Netz wieder da ist. */
    fun retryNow() { retry.trySend(Unit) }

    /** Hält die Verbindung, bis die Coroutine endet oder das Konto gesperrt wurde. */
    suspend fun run() {
        welcome()
        // Die geöffnete App hat Vorrang, ein laufendes Abholen gibt die Verbindung dann sofort frei.
        appWaiting = true
        try {
            connecting.lock()
        } finally {
            appWaiting = false
        }
        try {
            coroutineScope {
                val aging = launch { status.keepCurrent() }
                stayConnected()
                aging.cancel()
            }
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
            session(background = true) { }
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
    private suspend fun session(background: Boolean = false, onOnline: CoroutineScope.() -> Unit) {
        login()
        coroutineScope {
            var knowsSlips = false
            inFlight.clear()
            occupied.clear()
            clipsBusy.clear()
            uploading = false
            caughtUp = false
            moments.disconnected()
            // Sicherheitsnetz, falls ein Anlass fehlte.
            status.unsettled()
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
                    // Ein älterer Server trennt bei einem Frame, den er nicht kennt.
                    if (it is ServerFrame.Drained && it.slips && !knowsSlips) {
                        knowsSlips = true
                        launch { status.serve(background, api::send) }
                    }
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
                // Erst nach dem Speichern. Ein neuer Schlüssel beendet den Status, noch bevor man ihn bestätigt.
                quietly { status.check(frame.from) }
                api.send(ClientFrame.Ack(frame.from, frame.id))
                passOnCalls()
                // Videos sind groß. Die lädt erst der Chat, unterwegs nur auf Antippen. Von Unbekannten kommt gar nichts ungefragt.
                if (message?.content is Content.Attachment && !message.content.isFilm && !isRequest(message.chat)) {
                    launch {
                        try {
                            work { if (message.content is Content.Once) fetchOnce(message) else loadAttachment(message) }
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
            is ServerFrame.Accepted -> if (!status.answered(frame.id)) {
                release(frame.id)
                val agreed = agreement(store.delivery(frame.id))
                // Die Quittung kann die Annahme überholen. Dann ist der Postausgang schon leer.
                store.transaction {
                    if (store.outbox(frame.id) != null) finish(frame.id, MessageState.SENT)
                }
                if (agreed) status.wake()
                outboxWake.trySend(Unit)
            }
            is ServerFrame.Receipt -> {
                release(frame.id)
                val agreed = agreement(store.delivery(frame.id))
                finish(
                    frame.id,
                    if (frame.kind == ReceiptKind.DELIVERED) MessageState.DELIVERED else MessageState.NOT_DELIVERED,
                )
                if (agreed) status.wake()
                api.send(ClientFrame.ReceiptAck(frame.id))
            }
            is ServerFrame.Rejected -> if (!status.answered(frame.id)) {
                if (frame.code == ErrorCodes.BUSY) {
                    val clip = store.outbox(frame.id)?.let(::clip) != null
                    val chat = inFlight.remove(frame.id)?.chat ?: return
                    if (clip) {
                        clipsBusy += chat
                        occupied -= chat
                        outboxWake.trySend(Unit)
                        launch {
                            delay(busyRetryMillis)
                            clipsBusy -= chat
                            outboxWake.trySend(Unit)
                        }
                        return
                    }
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
                moments.connected(frame.moments, frame.clips)
                if (!uploading) {
                    uploading = true
                    launch { uploadClips() }
                }
                launch { work { moments.discardPending() } }
                passOnCalls()
                drains.value++
                drainedEvents.tryEmit(frame.pushRegistered)
            }
            is ServerFrame.Slip -> quietly { status.receiveSlip(frame.from, frame.body, frame.age) }
            ServerFrame.Unknown -> Unit
            is ServerFrame.KeysLow -> launch {
                val keys = crypto.createOneTimeKeys((ONE_TIME_KEYS - frame.remaining).coerceIn(1, ONE_TIME_KEYS))
                authorized { api.uploadOneTimeKeys(keys) }
            }
        }
    }

    /** Ein Fehler beim Status darf Nachrichten nie aufhalten. Nicht innerhalb einer Transaktion, die wäre sonst halb fertig. */
    private fun quietly(block: () -> Unit) {
        try {
            block()
        } catch (_: RuntimeException) {
        }
    }

    private fun isRequest(chat: String) = store.contact(chat)?.request == true

    private fun release(messageId: String): InFlight? =
        inFlight.remove(messageId)?.also { occupied -= it.chat }

    private fun accountChanged(messageId: String, sentTo: String?) = store.transaction {
        val item = store.outbox(messageId) ?: return@transaction
        store.putOutbox(OutboxItem(item.messageId, item.chat, null))
        forgetTold(item)
        val contact = store.contact(item.chat) ?: return@transaction
        if (contact.accountId == sentTo) store.saveContact(contact.copy(accountId = null))
    }

    /** Entschlüsselt und speichert in einer Transaktion. null, wenn die Nachricht schon da ist. */
    private fun receive(frame: ServerFrame.Deliver): StoredMessage? {
        if (store.hasIncoming(frame.from, frame.id) || store.wasSeen(frame.from, frame.id)) return null
        var newDevice = false
        var accountBefore: String? = null
        var agreement: Pair<Content.StatusKey, ByteArray>? = null
        val message = try {
            store.transaction {
                // Erst hier fragen: Scannen sich zwei gleichzeitig, darf das eigene Hinzufügen nicht verloren gehen.
                val listed = store.contact(frame.from)?.listed == true
                // Eine offene Anfrage zählt noch nicht: Sie bringt niemanden ungefragt in eine Gruppe.
                val known = listed && !isRequest(frame.from)
                val deviceBefore = crypto.sessionDevice(frame.from)
                val message = crypto.decrypt(frame.from, Ciphertext(frame.type, frame.body))
                // Erst jetzt steht ein neuer Schlüssel beim Kontakt. Über abgelegte Sitzungen kann aber auch noch jemand
                // schreiben, dessen Schlüssel nicht oder nicht mehr gilt.
                if (store.contact(frame.from)?.uses(message.identityKey) != true) throw UndecryptableException()
                val key = keyName(message.identityKey)
                val content = try {
                    Content.decode(message.plain).let {
                        when (it) {
                            // Einträge und Hinweise schreibt nur das eigene Handy, Verwaltung gehört in eine Gruppe.
                            is Content.CallNotice, is Content.GroupNotice, is Content.GroupState, Content.GroupLeave, Content.Deleted,
                            -> Content.Unknown
                            else -> arriving(it)
                        }
                    }
                } catch (e: IllegalArgumentException) {
                    throw UndecryptableException(e)
                }
                val contact = store.contact(frame.from)!!
                // Die neue Kontonummer zählt erst mit einer Sitzung zum neuen Handy. Nach einem Umzug tragen sie auch
                // Nachrichten, die noch das alte geschickt hat. Gilt danach gar keine Sitzung, ist das kein neues Handy.
                val device = crypto.sessionDevice(frame.from)
                if (contact.accountId != frame.fromAccountId && contact.pendingIdentityKey == null &&
                    device != null && device != deviceBefore
                ) {
                    store.saveContact(contact.copy(accountId = frame.fromAccountId))
                    newDevice = true
                    accountBefore = contact.accountId
                    // Gleicher Schlüssel, neues Handy: aus einer Sicherung. Deren Gruppen können veraltet sein.
                    if (contact.accountId != null) announceGroupsTo(frame.from)
                    if (contact.accountId != null) meetingsForNewDevice(frame.from)
                    // Nicht bei Fremden: Vom Speichern des Schlüssels stehen sie hier schon als Kontakt.
                    if (known) {
                        pictureForNewDevice(frame.from)
                        interestsForNewDevice(frame.from)
                    }
                    // Auch was man ihm über Schlüssel gesagt hat, kann dort fehlen.
                    for (group in store.groups()) forgetTold(group.id, frame.from)
                }
                if (content is Content.InGroup) {
                    store.markSeen(frame.from, frame.id, clock.millis())
                    if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = false))
                    return@transaction takeInGroup(frame.from, frame.id, content, key, known)
                }
                val pending = store.contact(frame.from)!!.pendingIdentityKey
                if (content is Content.Reaction && content.status != null) {
                    // Macht niemanden zur Anfrage. Ob sie zählt, entscheidet sich nach dem Speichern.
                    store.markSeen(frame.from, frame.id, clock.millis())
                    if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = false))
                    agreement = content.status to message.identityKey
                    return@transaction null
                }
                if (content is Content.Reaction && content.moment != null) {
                    // Auch das macht niemanden zur Anfrage.
                    store.markSeen(frame.from, frame.id, clock.millis())
                    if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = false))
                    moments.receive(frame.from, content.moment, frame.age)
                    return@transaction null
                }
                if (pending != null && needsTrust(content)) {
                    store.markSeen(frame.from, frame.id, clock.millis())
                    if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = false))
                    holdUntilConfirmed(frame.from, frame.id, content, key)
                    return@transaction null
                }
                if (content is Content.Reaction && content.delete) {
                    // Macht niemanden zur Anfrage.
                    store.markSeen(frame.from, frame.id, clock.millis())
                    if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = false))
                    return@transaction applyDelete(frame.from, frame.from, content.target)
                }
                if (content is Content.Reaction && content.picture != null) {
                    store.markSeen(frame.from, frame.id, clock.millis())
                    if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = false))
                    receivePicture(frame.from, content.picture, listed)
                    return@transaction null
                }
                if (content is Content.Reaction && content.interests != null) {
                    store.markSeen(frame.from, frame.id, clock.millis())
                    if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = false))
                    receiveInterests(frame.from, content.interests, listed)
                    return@transaction null
                }
                if (content is Content.Reaction && content.call != null) {
                    store.markSeen(frame.from, frame.id, clock.millis())
                    // Ein Anruf allein macht niemanden zur Anfrage, sonst könnte jeder Fremde so auf sich aufmerksam machen.
                    if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = false))
                    if (canCall(frame.from) && content.call.id.length in 1..MAX_ID) waitingSignals += IncomingSignal(frame.from, content.call, content.call.waited + frame.age)
                    return@transaction null
                }
                if (content is Content.Reaction && content.answer != null) {
                    store.markSeen(frame.from, frame.id, clock.millis())
                    if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = false))
                    return@transaction saveAnswer(frame.from, frame.id, frame.from, content)
                }
                if (content is Content.Reaction && (content.vote != null || content.pollEnd)) {
                    store.markSeen(frame.from, frame.id, clock.millis())
                    if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = false))
                    takePollReaction(frame.from, frame.id, frame.from, content)
                    return@transaction null
                }
                if ((content is Content.Text || content is Content.Attachment || content == Content.Unknown) &&
                    store.wasSeen(frame.from, deletedMark(frame.from, frame.id))
                ) {
                    // Schon zurückgenommen, bevor sie ankam. Auch der Umschlag wird gemerkt, sonst gälte eine erneute Zustellung als unlesbar.
                    store.markSeen(frame.from, frame.id, clock.millis())
                    if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = false))
                    return@transaction null
                }
                if (!listed) store.saveContact(store.contact(frame.from)!!.copy(listed = true, request = true))
                if (content is Content.Reaction && content.name != null) {
                    store.markSeen(frame.from, frame.id, clock.millis())
                    receiveName(frame.from, content.name)
                    if (isRequest(frame.from) && redeem(content.invite)) {
                        store.saveContact(store.contact(frame.from)!!.copy(request = false))
                        tellName(frame.from)
                        renewPicture(frame.from)
                        offerStatus()
                        justJoined = frame.from
                    }
                    return@transaction null
                }
                if (content is Content.Timer) {
                    store.saveContact(store.contact(frame.from)!!.copy(timer = content.seconds?.takeIf { it > 0 }))
                }
                if (content is Content.Text && content.meeting?.of != null) {
                    store.markSeen(frame.from, frame.id, clock.millis())
                    return@transaction applyMeeting(frame.from, frame.from, frame.id, content)
                }
                if (content is Content.Reaction) saveReaction(frame.from, frame.id, null, content)
                else save(frame, received(frame.from, frame.id, content), MessageState.RECEIVED, unsettled = pending != null && (content is Content.Text || content is Content.Attachment))
            }
        } catch (_: UndecryptableException) {
            newDevice = false
            store.transaction {
                // Inzwischen ist das Konto auf diesem Handy gelöscht. Dann entsteht hier nichts mehr.
                if (store.username() == null) return@transaction null
                val contact = store.contact(frame.from) ?: Contact(frame.from)
                store.saveContact(contact.copy(listed = true, request = contact.request || store.contact(frame.from)?.listed != true))
                save(frame, null, MessageState.UNDECRYPTABLE)
            }
        }
        announceErased()
        if (newDevice) quietly { status.newDevice(frame.from, accountBefore) }
        agreement?.let { (key, cameUnder) -> quietly { status.receiveKey(frame.from, key, cameUnder) } }
        return message
    }

    /** Was eine Gruppe oder das Bild eines Kontakts ändert, soll niemand mit einem unbestätigten Schlüssel können. */
    private fun needsTrust(content: Content): Boolean = when (content) {
        is Content.InGroup -> content.content is Content.GroupState || content.content is Content.GroupLeave ||
            (content.content as? Content.Reaction)?.let { it.delete || !it.isSmiley } == true ||
            (content.content as? Content.Text)?.meeting?.of != null
        is Content.Reaction -> content.picture != null || content.name != null || content.delete || !content.isSmiley || content.interests != null
        is Content.Text -> content.meeting?.of != null
        is Content.Timer -> true
        else -> false
    }

    /** Der Name reist bei jeder Gruppennachricht mit. Er wartet nur einmal, sonst wäre bald kein Platz mehr. */
    private fun holdName(from: String, id: String, name: String?, key: String) {
        if (name == null) return
        val waiting = store.reactions(UNCONFIRMED + from).filter { it.sender == HELD_FOR + key }.mapNotNull { (it.content as? Content.Reaction)?.name }
        if (waiting.lastOrNull() != name) holdUntilConfirmed(from, id, Content.Reaction("", null, name = name), key)
    }

    /** Wartet unsichtbar. [StoredMessage.sender] merkt sich, für welchen Schlüssel. */
    private fun holdUntilConfirmed(from: String, id: String, content: Content, key: String) {
        val chat = UNCONFIRMED + from
        val waiting = store.messages(chat) + store.reactions(chat)
        val sender = HELD_FOR + key
        // Eine vorhandene bliebe für ihren alten Schlüssel vermerkt, nur mit neuem Inhalt.
        if (waiting.any { it.id == id } || isFull(waiting, sender)) return
        store.saveMessage(limited(StoredMessage(id, chat, false, content, MessageState.RECEIVED, clock.millis(), true, sender = sender)))
    }

    /** Eine Flut unter einem falschen Schlüssel nimmt dem echten nicht den Platz, und was ohnehin verfällt, niemandem. */
    private fun isFull(waiting: List<StoredMessage>, sender: String) =
        waiting.count(::reliable) >= 3 * MAX_HELD || waiting.count { it.sender == sender } >= MAX_HELD

    /** Ob der gemerkte Schlüssel einer wartenden Nachricht sicher der ist, unter dem sie kam. */
    private fun reliable(message: StoredMessage) = message.sender.orEmpty().startsWith(HELD_FOR)

    /** Der bestätigte Schlüssel und der neue, über den noch zu entscheiden ist. */
    private fun Contact.currentKeys() = listOfNotNull(identityKey, pendingIdentityKey)
    private fun Contact.uses(key: ByteArray) = currentKeys().any { it.contentEquals(key) }

    private fun keyName(key: ByteArray) = hex(sha256(key))
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    /** Nur was unter genau dem bestätigten Schlüssel kam, gilt jetzt. */
    private fun releaseConfirmed(username: String, key: ByteArray) {
        val chat = UNCONFIRMED + username
        val (marked, old) = (store.messages(chat) + store.reactions(chat)).partition(::reliable)
        val waiting = marked.filter { it.sender == HELD_FOR + keyName(key) }
        store.deleteMessages(chat)
        // Der andere glaubt vielleicht, dass sich hier alles löscht. Das darf nicht unbemerkt verloren gehen.
        old.lastOrNull { it.content is Content.Timer }?.let {
            store.saveMessage(
                it.copy(chat = username, sender = null, content = Content.GroupNotice(Content.GroupChange.TIMER_UNSURE), timestamp = clock.millis(), read = false),
            )
        }
        releaseUnvouched()
        val listed = store.contact(username)?.listed == true
        for (message in waiting) when (val content = message.content) {
            is Content.InGroup -> takeInGroup(username, message.id, content, keyName(key), listed && !isRequest(username))
            is Content.Reaction -> {
                if (content.delete) applyDelete(username, username, content.target)
                if (content.answer != null) saveAnswer(username, message.id, username, content)
                takePollReaction(username, message.id, username, content)
                content.picture?.let { receivePicture(username, it, listed) }
                content.name?.let { receiveName(username, it) }
                content.interests?.let { receiveInterests(username, it, listed) }
            }
            is Content.Text -> applyMeeting(username, username, message.id, content)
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
        val valid = target != null && target.content != Content.Deleted && (reaction.emoji == null || reaction.emoji in Content.REACTIONS)
        // Auch Ungültiges wird gemerkt, sonst hielte die App eine wiederholte Zustellung für unlesbar.
        val content = if (valid) reaction else Content.Reaction("", null)
        if (valid) for (old in store.reactions(chat)) {
            // Von einer ersetzten Reaktion soll keine Benachrichtigung stehen bleiben.
            if (!old.outgoing && !old.read && old.sender == sender && (old.content as Content.Reaction).let { it.target == reaction.target && it.isSmiley }) {
                store.saveMessage(old.copy(read = true))
            }
        }
        val news = valid && target!!.outgoing && reaction.emoji != null
        return StoredMessage(id, chat, false, content, MessageState.RECEIVED, clock.millis(), read = !news, sender = sender)
            .also(store::saveMessage)
    }

    private fun save(frame: ServerFrame.Deliver, content: Content?, state: MessageState, unsettled: Boolean = false) =
        StoredMessage(frame.id, frame.from, false, content, state, clock.millis(), read = false, unsettled = unsettled)
            .let(::limited).also(store::saveMessage)

    // --- Gruppen ---

    /** Alle [members] müssen Kontakte sein. Gibt den Namen des neuen Chats zurück. */
    fun createGroup(name: String, members: Collection<String>): String {
        val me = store.username()!!
        val all = (listOf(me) + members).distinct()
        require(all.size in 2..Group.MAX_MEMBERS) { "invalid group size" }
        requireContacts(all - me)
        val group = Group(newGroupId(), groupName(name), all, me, 1).let { it.copy(keys = vouch(it, me to ownKey(), store::contact)) }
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
        moments.check(group.chat)
        notice(group.chat, Content.GroupNotice(Content.GroupChange.LEFT), me)
    }

    /** Wo andere Mitglieder einen anderen Schlüssel sehen als man selbst. [group] ist die Kennung der Gruppe. */
    fun groupWarnings(group: String): List<KeyWarning> {
        // Nur lesen, ohne Transaktion: Die meldete eine Änderung, und der Bildschirm fragte endlos neu.
        val current = store.group(group)?.takeIf { it.status == GroupStatus.ACTIVE } ?: return emptyList()
        val me = store.username()!!
        val reports = store.groupPeers(group).mapNotNull { peer -> peer.report?.let { peer.member to it } }.toMap() +
            (if (current.admin == me) emptyMap() else mapOf(current.admin to current.keys))
        // Wessen eigener Schlüssel fraglich ist, dessen Wort zählt nicht.
        val trusted = reports.filterKeys { store.contact(it)?.pendingIdentityKey == null && !mismatched(group, it) }
        return keyWarnings(current, me, trusted, ownView(current, me to ownKey(), store::contact))
            { it.id in store.groupPeer(group, it.subject)?.dismissed.orEmpty().split(' ') }
            .filter { !mismatched(group, it.subject) }
    }

    fun dismissWarning(group: String, warning: KeyWarning) = store.transaction {
        val peer = store.groupPeer(group, warning.subject) ?: GroupPeer(group, warning.subject)
        val all = peer.dismissed.orEmpty().split(' ').filter { it.isNotEmpty() && it != warning.id } + warning.id
        store.saveGroupPeer(peer.copy(dismissed = all.takeLast(MAX_DISMISSED).joinToString(" ")))
    }

    /** true, wenn von diesem Mitglied nichts mehr aufbewahrt wird, bis sein Schlüssel geklärt ist. */
    fun heldIsFull(group: String, member: String): Boolean = store.messages(unvouched(group, member)).let { waiting ->
        waiting.filter(::reliable).mapNotNull { it.sender }.distinct().any { isFull(waiting, it) }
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
        val after = change(before).let { it.copy(keys = vouch(it, me to ownKey(), store::contact)) }
        if (after == before) return@transaction
        val next = after.copy(revision = before.revision + 1)
        store.saveGroup(next)
        // Auch Entfernte erfahren davon, außer hinter dem Schlüssel steckt vielleicht jemand anderes.
        announce(next, (before.members + next.members).distinct().filter { it != me && (it in next.members || !mismatched(id, it)) })
        dropFormer(before, next)
        notices(before, next, me)
    }

    /** Kennt der Verwalter einen Schlüssel neu oder hat er ihn geprüft, erfahren es alle. Sonst passiert nichts. */
    private fun refreshVouching() {
        val me = store.username() ?: return
        for (group in store.groups()) if (group.status == GroupStatus.ACTIVE && group.admin == me) {
            if (vouch(group, me to ownKey(), store::contact) != group.keys) changeGroup(group.id) { it }
        }
    }

    private fun ownKey() = store.identityKeyPair.publicKey.serialize()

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
            CONTROL + group.id, to, Content.GroupState(group.name, group.members, group.admin, group.revision, group.timer, names, group.stated()),
        )
    }

    /** Über Ehemalige erfährt niemand etwas. */
    private fun Group.stated() = keys.filterKeys { it in members }

    /** Entfernen hebt den Halt nicht auf: Was an einen fraglichen Schlüssel wartete, verfällt. */
    private fun dropFormer(before: Group, after: Group) {
        val gone = before.members - after.members.toSet()
        for (member in gone) store.deleteMessages(unvouched(after.id, member))
        dropWaiting(after.id) { it in gone && mismatched(after.id, it) }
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

    private fun unvouched(group: String, member: String) = "$UNVOUCHED$group:$member"

    /** Prüft erst, ob der Schlüssel des Absenders in dieser Gruppe gilt. */
    private fun takeInGroup(from: String, id: String, message: Content.InGroup, key: String, known: Boolean): StoredMessage? {
        val group = store.group(message.group)
        if (group != null && from in group.members && !trusts(group, from, key)) {
            // Auch Austritt, Verwaltung und Name warten: Vielleicht spricht hier der Server.
            keepUnvouched(from, id, message, key)
            return null
        }
        val confirmed = key == store.contact(from)!!.identityKey?.let(::keyName)
        if (!confirmed && needsTrust(message)) {
            holdUntilConfirmed(from, id, message, key)
            return null
        }
        if (confirmed) {
            receiveName(from, message.name)
            message.keys?.let { receiveKeys(from, message.group, it, message.revision ?: 0) }
        } else holdName(from, id, message.name, key)
        return receiveInGroup(from, message, key, known)
    }

    /** Es zählt der Schlüssel, unter dem die Nachricht wirklich kam, nicht der zuletzt gesehene. */
    private fun trusts(group: Group, member: String, key: String): Boolean {
        val contact = store.contact(member) ?: return false
        // Seit die Nachricht kam, kann ihr Schlüssel abgelehnt oder abgelöst worden sein.
        if (contact.currentKeys().none { keyName(it) == key }) return false
        if (contact.verified && contact.pendingIdentityKey == null) return true
        val stated = group.keys[member] ?: return true
        return key == hex(Base64.getDecoder().decode(stated))
    }

    private fun keepUnvouched(from: String, id: String, message: Content.InGroup, key: String) {
        val chat = unvouched(message.group, from)
        val sender = HELD_FOR + key
        // Eine vorhandene bliebe für ihren alten Schlüssel vermerkt, nur mit neuem Inhalt.
        if (store.hasIncoming(chat, id) || isFull(store.messages(chat), sender)) return
        store.saveMessage(limited(StoredMessage(id, chat, false, message, MessageState.RECEIVED, clock.millis(), true, sender = sender)))
    }

    /** Was unter dem jetzt gültigen Schlüssel kam, erscheint. Alles andere war nie echt. */
    private fun releaseUnvouched() {
        for (group in store.groups()) for (member in group.members) {
            val chat = unvouched(group.id, member)
            val waiting = store.messages(chat)
            if (waiting.isEmpty()) continue
            val contact = store.contact(member) ?: continue
            val current = store.group(group.id) ?: break
            val key = (contact.pendingIdentityKey ?: contact.identityKey)?.let(::keyName) ?: continue
            val (due, other) = waiting.partition { trusts(current, member, it.sender!!.removePrefix(HELD_FOR)) }
            val (real, lapsed) = due.partition(::reliable)
            val settled = trusts(current, member, key)
            if (due.isEmpty() && !settled) continue
            store.deleteMessages(chat)
            if (!settled) other.forEach(store::saveMessage)
            for (message in real) {
                val from = message.sender!!.removePrefix(HELD_FOR)
                takeInGroup(member, message.id, message.content as Content.InGroup, from, contact.listed && !contact.request)
            }
            for (message in lapsed) lapse(current, member, (message.content as Content.InGroup).content)
        }
    }

    /**
     * Statt einer wartenden Nachricht ohne [HELD_FOR] oder unter einem Schlüssel, der nicht mehr gilt: Dass etwas
     * fehlt, soll man sehen. Von wem sie wirklich war, ist unklar, deshalb steht kein Absender dabei.
     */
    private fun lapse(group: Group, member: String, content: Content): StoredMessage? {
        val visible = when (content) {
            is Content.GroupState, Content.GroupLeave, is Content.InGroup, is Content.GroupNotice, is Content.CallNotice, is Content.Timer,
            is Content.Reaction,
            -> false
            is Content.Text -> content.meeting?.of == null
            else -> true
        }
        if (!visible) return null
        val id = UUID.randomUUID().toString()
        val now = clock.millis()
        // Vor dem Beitritt erscheint nichts. Ohne die Marke verfällt es auch dort.
        if (group.status == GroupStatus.INVITED) {
            store.saveMessage(limited(StoredMessage(id, HELD + group.id, false, content, MessageState.RECEIVED, now, true, sender = member)))
        }
        if (group.status != GroupStatus.ACTIVE) return null
        return StoredMessage(id, group.chat, false, null, MessageState.UNDECRYPTABLE, now, read = false).also(store::saveMessage)
    }

    private fun dropUnvouched(group: Group) { for (member in group.members) store.deleteMessages(unvouched(group.id, member)) }

    // --- Schlüssel vergleichen ---

    private fun receiveKeys(from: String, id: String, keys: Map<String, String>, revision: Int) {
        val group = store.group(id) ?: return
        if (from !in group.members) return
        val clean = cleanKeys(keys, group.members)
        val peer = store.groupPeer(id, from) ?: GroupPeer(id, from)
        // Eine verspätete Angabe des Verwalters gilt nicht mehr. Der Server könnte sie absichtlich zurückgehalten haben.
        val outdated = from == group.admin && revision < group.revision
        store.saveGroupPeer(
            // Wer sich zum ersten Mal meldet, hatte vorher vielleicht eine ältere Version und unsere Angaben überlesen.
            peer.copy(report = if (outdated) peer.report else clean, told = if (peer.report == null) null else peer.told),
        )
        if (outdated || from != group.admin) return
        val merged = mergeKeys(group.keys, clean, group.members)
        if (merged == group.keys) return
        store.saveGroup(group.copy(keys = merged))
        releaseUnvouched()
        outboxWake.trySend(Unit)
    }

    /**
     * Reist mit einer Nachricht mit, die ohnehin hinausgeht. Wer noch nie etwas angegeben hat, benutzt vielleicht eine
     * ältere Version und bekommt es einmal am Tag wieder.
     */
    private fun tell(id: String, member: String): Map<String, String>? {
        val group = store.group(id) ?: return null
        val me = store.username()!!
        val keys = if (group.admin == me) group.stated() else ownView(group, me to ownKey(), store::contact)
        val mark = fingerprint(keys.toSortedMap().toString().toByteArray())
        val peer = store.groupPeer(id, member) ?: GroupPeer(id, member)
        val again = peer.report == null && clock.millis() - peer.toldAt >= TELL_AGAIN_MILLIS
        if (peer.told == mark && !again) return null
        store.saveGroupPeer(peer.copy(told = mark, toldAt = clock.millis()))
        return keys
    }

    /** Die Nachricht kam nicht an, also auch nicht, was sie über die Schlüssel sagte. */
    private fun forgetTold(item: OutboxItem) = forgetTold(store.delivery(item.messageId))

    private fun forgetTold(delivery: Delivery?) {
        delivery?.chat?.let(Group::idOf)?.let { forgetTold(it, delivery.member) }
    }

    private fun forgetTold(group: String, member: String) {
        store.groupPeer(group, member)?.takeIf { it.told != null }?.let { store.saveGroupPeer(it.copy(told = null)) }
    }

    private fun receiveInGroup(from: String, message: Content.InGroup, key: String, known: Boolean): StoredMessage? {
        if (!GROUP_ID.matches(message.group) || message.id.length !in 1..MAX_ID) return null
        val group = store.group(message.group)
        val member = group != null && from in group.members
        // Zurücknehmen darf der Absender auch, wenn einer von beiden nicht mehr dabei ist.
        (message.content as? Content.Reaction)?.takeIf { it.delete }?.let { order ->
            if (group != null && group.status != GroupStatus.INVITED) return applyDelete(group.chat, from, order.target)
        }
        return when (val content = message.content) {
            is Content.GroupState -> if (valid(content)) applyState(from, message.group, group, content, known) else null
            Content.GroupLeave -> if (member) memberLeft(group!!, from) else null
            is Content.InGroup, is Content.GroupNotice, is Content.CallNotice, is Content.Timer, Content.Deleted -> null
            else -> when {
                group == null || group.status == GroupStatus.INVITED -> hold(from, message, key)
                group.status != GroupStatus.ACTIVE -> null
                !member -> hold(from, message, key)
                else -> saveInGroup(group.chat, from, message.id, content)
            }
        }
    }

    private fun saveInGroup(chat: String, from: String, id: String, content: Content): StoredMessage? {
        // Die Kennung kommt vom Absender. Niemand darf damit die Nachricht eines anderen ersetzen.
        if (store.hasIncoming(chat, id) || store.outgoing(id) != null) return null
        if (content is Content.Reaction && content.delete) return applyDelete(chat, from, content.target)
        if (store.wasSeen(from, deletedMark(chat, id))) return null
        if (content is Content.Text && content.meeting?.of != null) return applyMeeting(chat, from, id, content)
        if (content is Content.Reaction && content.answer != null) return saveAnswer(chat, id, from, content)
        if (content is Content.Reaction && !content.isSmiley) {
            takePollReaction(chat, id, from, content)
            return null
        }
        if (content is Content.Reaction) return saveReaction(chat, id, from, content)
        return StoredMessage(id, chat, false, received(chat, id, content), MessageState.RECEIVED, clock.millis(), read = false, sender = from)
            .let(::limited).also(store::saveMessage)
    }

    /**
     * Die Nachricht eines neuen Mitglieds kann die Nachricht des Verwalters überholen, die es ankündigt.
     * Sie wartet unsichtbar, bis klar ist, dass der Absender dazugehört. Ebenso wartet alles, solange
     * man eine Einladung noch nicht angenommen hat. Der Schlüssel wird mitgemerkt und erst mit der Gruppe geprüft.
     */
    private fun hold(from: String, message: Content.InGroup, key: String): StoredMessage? {
        val chat = HELD + message.group
        val waiting = store.messages(chat) + store.reactions(chat)
        if (waiting.count(::reliable) >= MAX_HELD) return null
        waiting.firstOrNull { it.id == message.id }?.let {
            // Nur ein eigener Eintrag aus einer älteren Version macht Platz, sonst gälte dessen Vermerk weiter.
            if (reliable(it) || it.sender!!.substringBefore(' ') != from) return null
            store.deleteMessage(it)
        }
        store.saveMessage(
            limited(StoredMessage(message.id, chat, false, message.content, MessageState.RECEIVED, clock.millis(), true, sender = "$HELD_FOR$from $key")),
        )
        return null
    }

    private fun releaseHeld(group: Group): StoredMessage? {
        if (group.status == GroupStatus.INVITED) return null
        val chat = HELD + group.id
        val waiting = store.messages(chat) + store.reactions(chat)
        if (waiting.isEmpty()) return null
        store.deleteMessages(chat)
        if (group.status != GroupStatus.ACTIVE) return null
        return waiting.mapNotNull {
            val sender = it.sender!!.removePrefix(HELD_FOR)
            val from = sender.substringBefore(' ')
            val key = sender.substringAfter(' ', "")
            when {
                from !in group.members -> null
                !reliable(it) || store.contact(from)?.currentKeys().orEmpty().none { known -> keyName(known) == key } ->
                    lapse(group, from, it.content!!)
                trusts(group, from, key) -> saveInGroup(group.chat, from, it.id, it.content!!)
                else -> {
                    keepUnvouched(from, it.id, Content.InGroup(group.id, it.id, it.content!!), key)
                    null
                }
            }
        }.lastOrNull { !it.read }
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
            val group = Group(
                id, state.name, state.members, state.admin, state.revision, state.timer, status, before?.muted == true, before?.hidden == true,
                mergeKeys(before?.keys.orEmpty(), cleanKeys(state.keys, state.members), state.members),
            )
            // Was von früher noch an einen fraglichen Schlüssel wartet, gibt eine neue Einladung nicht frei.
            dropWaiting(id) { mismatched(id, it) }
            save(group, state.names)
            if (before != null) dropFormer(before, group)
            val joined = notice(group.chat, Content.GroupNotice(Content.GroupChange.JOINED), from)
            releaseUnvouched()
            return releaseHeld(group) ?: joined
        }
        if (from != before.admin) return null
        val after = before.copy(
            name = state.name, members = state.members, admin = state.admin, revision = state.revision, timer = state.timer,
            status = if (me in state.members) before.status else GroupStatus.REMOVED,
            // Fehlt eine Angabe, gilt die frühere weiter.
            keys = mergeKeys(before.keys, cleanKeys(state.keys, state.members), state.members),
        )
        if (after.status == GroupStatus.REMOVED && before.status == GroupStatus.INVITED) {
            store.deleteMessages(before.chat)
            forgetGroup(before)
            return null
        }
        save(after, state.names)
        val change = notices(before, after, from)
        dropFormer(before, after)
        releaseUnvouched()
        outboxWake.trySend(Unit)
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
        dropFormer(group, after)
        return notice(group.chat, Content.GroupNotice(Content.GroupChange.LEFT), from)
    }

    companion object {
        /** Vorsilben für unsichtbare Chats: eigene Verwaltungsnachrichten und solche, die noch auf ihre Gruppe warten. */
        private const val CONTROL = "!"
        private const val PICTURE = CONTROL + "picture"
        private const val HELLO = CONTROL + "hello"
        private const val NAME = CONTROL + "name"
        private const val INTERESTS = CONTROL + "interests"
        private const val CALL = CONTROL + "call"
        /** Löschaufträge. Bei einer Gruppe steht ihre Kennung dahinter. */
        private const val DELETE = CONTROL + "delete:"
        /** Änderungen an eigenen Treffen, bei einer Gruppe ebenso. */
        private const val MEETING = CONTROL + "meeting:"
        private val INVITATIONS = ListSerializer(Invitation.serializer())

        /** Muss mit Verschlüsselung und Kodierung in einen Umschlag von 64 KB passen. */
        const val MAX_PICTURE = 40 * 1024

        /** Mit der Verschlüsselung noch unter der Grenze des Servers. */
        const val MAX_VIDEO = 29 * 1024 * 1024
        const val MAX_PREVIEW = 20 * 1024
        private const val HELD = "?"
        /** Wartet auf die Bestätigung eines neuen Schlüssels. Der Doppelpunkt kommt in keiner Gruppenkennung vor. */
        private const val UNCONFIRMED = HELD + "key:"
        /** Vor Absender und Schlüssel von allem, was wartet. Ohne diese Marke stammt es aus einer älteren Version, kann falsch zugeordnet sein und verfällt. */
        private const val HELD_FOR = "3 "
        /** Wartet, weil der Schlüssel eines Mitglieds nicht zur Angabe des Verwalters passt. Je Gruppe und Mitglied. */
        private const val UNVOUCHED = HELD + "vouch:"
        private const val KEY_AGAIN_MILLIS = 60L * 60 * 1000
        private const val TELL_AGAIN_MILLIS = 24L * 60 * 60 * 1000
        private val UNSENT = setOf(MessageState.WAITING, MessageState.BLOCKED_KEY_CHANGE, MessageState.BLOCKED_GROUP_KEY)
        private val ARRIVED = setOf(MessageState.SENT, MessageState.DELIVERED)
        private const val WEEK_MILLIS = 7L * 24 * 60 * 60 * 1000
        private const val KEEP_ANSWER_MILLIS = 30L * 24 * 60 * 60 * 1000
        /** So lange lässt sich öffnen, was nur einmal anzusehen ist, und so lange wartet es beim Absender. */
        private const val KEEP_ONCE_MILLIS = 14L * 24 * 60 * 60 * 1000
        private const val KEEP_BLOB_MILLIS = 30L * 24 * 60 * 60 * 1000
        private const val MAX_HELD = 100
        private const val MAX_DISMISSED = 20
        private const val MAX_ID = 64
        private val GROUP_ID = Regex("[A-Za-z0-9_-]{16,64}")
        private val PRESENT = setOf(GroupStatus.ACTIVE, GroupStatus.INVITED)

        /** Der Server stellt höchstens 30 Tage lang zu. */
        private const val KEEP_SEEN_MILLIS = 45L * 24 * 60 * 60 * 1000
        private const val MAX_TEXT = 10_000
        private const val MAX_ATTACHMENT = 10 * 1024 * 1024
        private const val NOT_UPLOADED = ""

        /** So heißen nur Anhänge, siehe [imageName]. Mit [PART] ist die Datei noch nicht fertig geschrieben. */
        private val ATTACHMENT_FILE = Regex("[0-9a-f]{64}(\\.part)?")
        private const val PART = ".part"
        private val BLOB_ID = Regex("[A-Za-z0-9_-]{43}")
        private const val ONE_TIME_KEYS = 100
        private const val MAX_WAIT_SECONDS = 60L
        private const val STABLE_MILLIS = 10_000L
        private const val MAX_LOGIN_FAILURES = 3
    }
}

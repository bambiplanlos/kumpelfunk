package de.kumpelfunk.core.store

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.moments.MomentAudience
import de.kumpelfunk.core.moments.StoredMoment
import de.kumpelfunk.core.status.StatusKeys
import de.kumpelfunk.core.wire.WireJson
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.ReusedBaseKeyException
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.ecc.ECPrivateKey
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.groups.state.SenderKeyRecord
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SessionRecord
import org.signal.libsignal.protocol.state.SignalProtocolStore
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import java.util.UUID

fun signalAddress(username: String) = SignalProtocolAddress(username, 1)

/**
 * Speicher für Schlüssel, Kontakte und Nachrichten. Unterklassen liefern nur die Ablage,
 * die Regeln für Signal-Schlüssel stehen einmalig hier.
 */
abstract class KumpelfunkStore : SignalProtocolStore {
    private companion object { const val DISCARDS = "momentDiscards"; const val CLIP_DISCARDS = "clipDiscards"; const val CLIPS_OUT = "clipsOutUntil"; const val ONCE_DISCARDS = "onceDiscards"; const val UNFINISHED = "unfinishedMoments"; const val PENDING = "pendingRegistration"; const val RESTORE = "pendingRestore"; const val CODE = "backupCode"; const val HIDDEN = "hiddenCode"; const val NAME = "displayName"; const val INTERESTS = "interests"; const val INVITATIONS = "invitations"; const val INVITER = "inviter"; const val SHARING = "statusSharing"; const val STATUS_SENT = "statusSent"; const val RECEIPTS = "momentReceipts"; const val AUDIENCE = "momentAudience"; const val MUTED = "momentsMuted" }

    protected enum class Kind { LOCAL, SESSION, PRE_KEY, SIGNED_PRE_KEY, KYBER_PRE_KEY, USED_BASE_KEY }

    protected abstract fun get(kind: Kind, key: String): ByteArray?
    protected abstract fun put(kind: Kind, key: String, value: ByteArray)
    protected abstract fun remove(kind: Kind, key: String)
    protected abstract fun all(kind: Kind): Map<String, ByteArray>

    /** Alles oder nichts. Darf geschachtelt werden. */
    abstract fun <T> transaction(block: () -> T): T

    abstract fun contact(username: String): Contact?
    abstract fun saveContact(contact: Contact)
    abstract fun saveMessage(message: StoredMessage)

    /** Ändert den Zustand einer eigenen Nachricht. */
    abstract fun setState(id: String, state: MessageState)
    abstract fun hasIncoming(from: String, id: String): Boolean
    /** Ohne Reaktionen. */
    abstract fun messages(chat: String): List<StoredMessage>

    /** Alle Reaktionen eines Chats in Schreibreihenfolge, auch ersetzte. */
    abstract fun reactions(chat: String): List<StoredMessage>

    /**
     * Für alles, was jemand zu sehen bekommt, auch Mitteilungen: [messages] ohne die, deren Zeit [now] um ist.
     * [now] kommt von derselben Uhr wie beim Löschen.
     */
    fun visibleMessages(chat: String, now: Long): List<StoredMessage> = messages(chat).filterNot { it.isOver(now) }

    /** Ebenso [reactions], denn mit einer Nachricht enden auch die Reaktionen darauf. */
    fun visibleReactions(chat: String, now: Long): List<StoredMessage> {
        val over = messages(chat).filter { it.isOver(now) }.map { it.id }.toSet()
        return reactions(chat).filterNot { it.isOver(now) || (it.content as? Content.Reaction)?.target in over }
    }
    abstract fun outgoing(id: String): StoredMessage?

    /** Ob in diesem Chat eine eigene Nachricht oder Reaktion steht. Entschlüsselt keinen Inhalt. */
    abstract fun hasOutgoing(chat: String): Boolean

    /**
     * Ob in diesem Chat etwas steht, das [StoredMessage.isContact] ist. Fragt nur nach dem Anfang des Inhalts, damit
     * niemand dafür den ganzen Chat lesen muss.
     */
    abstract fun hasContacted(chat: String): Boolean

    /** Löscht Nachrichten und Postausgang eines Chats, nicht den Kontakt. Was aus Gruppen an ihn unterwegs ist, bleibt. */
    abstract fun deleteMessages(chat: String)

    /** Löscht auch die Reaktionen darauf und alles, was davon noch zu senden wäre. */
    abstract fun deleteMessage(message: StoredMessage)

    /**
     * Nimmt alles weg, was an [message] hängt: Reaktionen, Zustellungen und was davon noch hinaus soll.
     * Die Nachricht selbst bleibt an ihrem Platz. [deleteMessage] nimmt auch sie.
     */
    abstract fun strip(message: StoredMessage)

    /** Wirklich jede Zeile, auch Reaktionen und unsichtbare Chats. Liest keinen Inhalt, ein kaputter stört also nicht. */
    abstract fun forEachMessage(visit: (chat: String, outgoing: Boolean, id: String) -> Unit)

    /** Nachrichten, deren Zeit abgelaufen ist. */
    abstract fun expired(now: Long): List<StoredMessage>

    /** Löscht alles: Konto, Schlüssel, Kontakte, Nachrichten. */
    abstract fun wipe()

    /** In Schreibreihenfolge. */
    abstract fun outbox(): List<OutboxItem>
    abstract fun outbox(messageId: String): OutboxItem?

    /** Ersetzt einen vorhandenen Eintrag, ohne seine Position zu ändern. */
    abstract fun putOutbox(item: OutboxItem)
    abstract fun removeOutbox(messageId: String)

    // --- Profilbilder ---

    /** Auch das eigene, unter dem eigenen Namen. */
    abstract fun picture(username: String): ByteArray?
    /** null entfernt es. */
    abstract fun savePicture(username: String, jpeg: ByteArray?)
    abstract fun contacts(): List<Contact>

    // --- Gruppen ---

    abstract fun group(id: String): Group?
    abstract fun groups(): List<Group>
    abstract fun saveGroup(group: Group)

    abstract fun groupPeer(group: String, member: String): GroupPeer?
    abstract fun groupPeers(group: String): List<GroupPeer>
    abstract fun saveGroupPeer(peer: GroupPeer)

    /** Die Gruppe und was ihre Mitglieder über Schlüssel gesagt haben, nicht ihre Nachrichten. */
    abstract fun deleteGroup(id: String)

    abstract fun delivery(envelopeId: String): Delivery?
    abstract fun deliveries(chat: String, messageId: String): List<Delivery>
    abstract fun saveDelivery(delivery: Delivery)

    /**
     * Schon verarbeitete Umschläge. Bei Gruppen steht die Umschlag-Kennung nicht an der Nachricht, und eine
     * wiederholte Zustellung sähe sonst aus wie eine unlesbare Nachricht.
     */
    abstract fun wasSeen(from: String, envelopeId: String): Boolean
    abstract fun markSeen(from: String, envelopeId: String, now: Long)
    abstract fun forgetSeen(before: Long)

    // --- Status ---

    /** Ob der eigene Status geteilt wird. Anfangs nicht, und nach jedem Zurücksetzen wieder nicht. */
    fun statusSharing(): Boolean = get(Kind.LOCAL, SHARING) != null
    fun saveStatusSharing(on: Boolean) = if (on) put(Kind.LOCAL, SHARING, ByteArray(0)) else remove(Kind.LOCAL, SHARING)

    /** Wer wann zuletzt „abwesend“ oder „nicht stören“ bekam. */
    internal fun statusSent(): ByteArray? = get(Kind.LOCAL, STATUS_SENT)
    internal fun saveStatusSent(sent: ByteArray?) =
        if (sent == null) remove(Kind.LOCAL, STATUS_SENT) else put(Kind.LOCAL, STATUS_SENT, sent)

    /** Getrennt von den Kontakten, damit deren Ersetzen keine Schlüssel verliert. */
    abstract fun statusKeys(username: String): StatusKeys?
    abstract fun allStatusKeys(): List<StatusKeys>

    /** Nur die Namen, damit ein unlesbarer Eintrag nicht die ganze Liste verdirbt. */
    abstract fun statusNames(): List<String>
    abstract fun saveStatusKeys(keys: StatusKeys)
    abstract fun deleteStatusKeys(username: String)

    // --- Momente ---

    abstract fun moment(owner: String, id: String): StoredMoment?

    /** Auch abgelaufene, ältester zuerst. Für alles Sichtbare [visibleMoments] nehmen. */
    abstract fun moments(): List<StoredMoment>
    abstract fun saveMoment(moment: StoredMoment)
    abstract fun deleteMoment(owner: String, id: String)

    /** Ohne Abgelaufenes und ohne alles, dessen Absender gerade nicht erreichbar oder versteckt ist. */
    fun visibleMoments(now: Long): List<StoredMoment> = visible(now).filter { !it.isClip }

    /** Ebenso für Clips. */
    fun visibleClips(now: Long): List<StoredMoment> = visible(now).filter { it.isClip }

    internal fun visible(now: Long): List<StoredMoment> {
        val me = username()
        return moments().filter { !it.isOver(now) && (it.owner == me || contact(it.owner)?.let { c -> c.reachable && !c.hidden } == true) }
    }

    /** Ob man sehen will, wer die eigenen Momente gesehen hat, und dafür selbst gesehen meldet. Anfangs nicht. */
    fun momentReceipts(): Boolean = get(Kind.LOCAL, RECEIPTS) != null
    internal fun saveMomentReceipts(on: Boolean) = if (on) put(Kind.LOCAL, RECEIPTS, ByteArray(0)) else remove(Kind.LOCAL, RECEIPTS)

    internal fun momentAudience(): MomentAudience =
        get(Kind.LOCAL, AUDIENCE)?.let { WireJson.decodeFromString(MomentAudience.serializer(), it.decodeToString()) } ?: MomentAudience()
    internal fun saveMomentAudience(audience: MomentAudience) =
        put(Kind.LOCAL, AUDIENCE, WireJson.encodeToString(MomentAudience.serializer(), audience).toByteArray())

    /** Wessen Momente ausgeblendet sind. */
    fun mutedMoments(): Set<String> =
        get(Kind.LOCAL, MUTED)?.decodeToString()?.split(' ')?.filter { it.isNotEmpty() }?.toSet().orEmpty()
    internal fun saveMutedMoments(names: Set<String>) = put(Kind.LOCAL, MUTED, names.joinToString(" ").toByteArray())

    /** Dateien gelöschter Momente, die der Server noch hat, mit dem Zeitpunkt des Löschens. */
    internal fun momentDiscards(): Map<String, Long> = discards(DISCARDS)
    internal fun saveMomentDiscards(files: Map<String, Long>) = saveDiscards(DISCARDS, files)

    /** Ebenso für Clips. Getrennt, denn die behält der Server länger. */
    internal fun clipDiscards(): Map<String, Long> = discards(CLIP_DISCARDS)
    internal fun saveClipDiscards(files: Map<String, Long>) = saveDiscards(CLIP_DISCARDS, files)

    /** Bis dahin kann noch jemand einen eigenen Clip haben. Wer das ist, merkt sich das Handy bewusst nicht. */
    internal fun clipsOutUntil(): Long = get(Kind.LOCAL, CLIPS_OUT)?.decodeToString()?.toLongOrNull() ?: 0
    internal fun saveClipsOutUntil(time: Long) = put(Kind.LOCAL, CLIPS_OUT, time.toString().toByteArray())

    /** Ebenso Dateien zum einmal Ansehen, die hier niemand mehr holt. */
    internal fun onceDiscards(): Map<String, Long> = discards(ONCE_DISCARDS)
    internal fun saveOnceDiscards(files: Map<String, Long>) = saveDiscards(ONCE_DISCARDS, files)

    private fun discards(key: String): Map<String, Long> =
        get(Kind.LOCAL, key)?.decodeToString()?.lines()?.filter { it.isNotEmpty() }?.mapNotNull { line -> line.substringAfter(' ').toLongOrNull()?.let { line.substringBefore(' ') to it } }?.toMap().orEmpty()
    private fun saveDiscards(key: String, files: Map<String, Long>) =
        if (files.isEmpty()) remove(Kind.LOCAL, key) else put(Kind.LOCAL, key, files.entries.joinToString("\n") { "${it.key} ${it.value}" }.toByteArray())

    /** Dateien auf diesem Handy, zu denen der Eintrag noch fehlt. */
    internal fun unfinishedMoments(): Set<String> =
        get(Kind.LOCAL, UNFINISHED)?.decodeToString()?.split(' ')?.filter { it.isNotEmpty() }?.toSet().orEmpty()
    internal fun saveUnfinishedMoments(names: Set<String>) =
        if (names.isEmpty()) remove(Kind.LOCAL, UNFINISHED) else put(Kind.LOCAL, UNFINISHED, names.joinToString(" ").toByteArray())

    // --- eigenes Konto ---

    fun username(): String? = get(Kind.LOCAL, "username")?.decodeToString()
    fun accountId(): String? = get(Kind.LOCAL, "accountId")?.decodeToString()

    /** Der frei gewählte eigene Name. Er muss nicht einmalig sein. Konten bis Version 1.10 heißen wie ihre Kennung. */
    fun displayName(): String? = get(Kind.LOCAL, NAME)?.decodeToString() ?: username()
    fun saveDisplayName(name: String) = put(Kind.LOCAL, NAME, name.toByteArray())

    /** Die eigenen Interessen. */
    fun interests(): List<String> = get(Kind.LOCAL, INTERESTS)?.decodeToString()?.lines()?.filter { it.isNotEmpty() }.orEmpty()
    internal fun saveInterests(words: List<String>) =
        if (words.isEmpty()) remove(Kind.LOCAL, INTERESTS) else put(Kind.LOCAL, INTERESTS, words.joinToString("\n").toByteArray())

    fun saveAccount(username: String, accountId: String) = transaction {
        put(Kind.LOCAL, "username", username.toByteArray())
        put(Kind.LOCAL, "accountId", accountId.toByteArray())
        remove(Kind.LOCAL, PENDING)
        remove(Kind.LOCAL, RESTORE)
    }

    /** Angefangene Registrierung, deren Antwort noch aussteht. Enthält nur öffentliche Schlüssel. */
    internal fun pendingRegistration(): ByteArray? = get(Kind.LOCAL, PENDING)
    internal fun savePendingRegistration(request: ByteArray) = put(Kind.LOCAL, PENDING, request)

    /** Eingelesene Sicherung, deren Konto der Server noch nicht bestätigt hat. */
    internal fun pendingRestore(): ByteArray? = get(Kind.LOCAL, RESTORE)
    internal fun savePendingRestore(restore: ByteArray) = put(Kind.LOCAL, RESTORE, restore)

    /** Eigene offene Einladungen. */
    internal fun invitations(): ByteArray? = get(Kind.LOCAL, INVITATIONS)
    internal fun saveInvitations(list: ByteArray) = put(Kind.LOCAL, INVITATIONS, list)

    /** Einladung, mit der dieses Konto entstand, bis die Verbindung zur einladenden Person steht. */
    internal fun inviter(): String? = get(Kind.LOCAL, INVITER)?.decodeToString()
    internal fun saveInviter(code: String?) =
        if (code == null) remove(Kind.LOCAL, INVITER) else put(Kind.LOCAL, INVITER, code.toByteArray())

    internal fun lastKeyId(): Int = get(Kind.LOCAL, "nextKeyId")?.decodeToString()?.toInt() ?: 0
    internal fun skipKeyIds(last: Int) = put(Kind.LOCAL, "nextKeyId", last.toString().toByteArray())

    fun backupCode(): String? = get(Kind.LOCAL, CODE)?.decodeToString()
    fun saveBackupCode(code: String) = put(Kind.LOCAL, CODE, code.toByteArray())

    // --- versteckte Chats ---

    internal fun hiddenCode(): ByteArray? = get(Kind.LOCAL, HIDDEN)
    internal fun saveSealedHiddenCode(sealed: ByteArray) = put(Kind.LOCAL, HIDDEN, sealed)

    fun hasHiddenCode(): Boolean = hiddenCode() != null
    /** Rechnet absichtlich lange, gehört nicht in den UI-Thread. */
    fun saveHiddenCode(code: String) =
        saveSealedHiddenCode(HiddenCode.seal(requireNotNull(HiddenCode.normalize(code)) { "invalid code" }))
    /** Rechnet absichtlich lange, gehört nicht in den UI-Thread. */
    fun isHiddenCode(text: String): Boolean = hiddenCode()?.let { HiddenCode.matches(text, it) } == true
    fun removeHiddenCode() = remove(Kind.LOCAL, HIDDEN)

    fun isHidden(chat: String): Boolean = Group.idOf(chat)?.let { group(it)?.hidden } ?: contact(chat)?.hidden ?: false

    fun setHidden(chat: String, hidden: Boolean) = transaction {
        val id = Group.idOf(chat)
        if (id != null) group(id)?.let { saveGroup(it.copy(hidden = hidden)) }
        else contact(chat)?.let { saveContact(it.copy(hidden = hidden)) }
        Unit
    }

    internal fun resetLocalKeys(identity: IdentityKeyPair, registrationId: Int, auth: ECKeyPair) {
        for (kind in Kind.entries) for (key in all(kind).keys) {
            // Ein neues Konto über alten Chats behält die gemerkten Codes und die eigenen Interessen.
            if (kind != Kind.LOCAL || key != CODE && key != RESTORE && key != HIDDEN && key != INTERESTS) remove(kind, key)
        }
        // Die Statusschlüssel gehören zum alten Konto. Der Schalter ist oben schon mit entfernt.
        for (name in statusNames()) deleteStatusKeys(name)
        for (moment in moments()) deleteMoment(moment.owner, moment.id)
        put(Kind.LOCAL, "identity", identity.serialize())
        put(Kind.LOCAL, "registrationId", registrationId.toString().toByteArray())
        put(Kind.LOCAL, "authPrivate", auth.privateKey.serialize())
        put(Kind.LOCAL, "authPublic", auth.publicKey.serialize())
    }

    internal fun authKeyPair() = ECKeyPair(
        ECPublicKey(checkNotNull(get(Kind.LOCAL, "authPublic"))),
        ECPrivateKey(checkNotNull(get(Kind.LOCAL, "authPrivate"))),
    )

    internal fun nextKeyId(): Int {
        val id = (get(Kind.LOCAL, "nextKeyId")?.decodeToString()?.toInt() ?: 0) + 1
        put(Kind.LOCAL, "nextKeyId", id.toString().toByteArray())
        return id
    }

    internal fun signedKeysUploadedAt(id: Int): Long? = get(Kind.LOCAL, "uploaded.$id")?.decodeToString()?.toLong()
    internal fun markSignedKeysUploaded(id: Int, now: Long) = put(Kind.LOCAL, "uploaded.$id", now.toString().toByteArray())

    internal fun removeSignedKeys(id: Int) {
        remove(Kind.SIGNED_PRE_KEY, id.toString())
        remove(Kind.KYBER_PRE_KEY, id.toString())
        remove(Kind.LOCAL, "uploaded.$id")
        for (key in all(Kind.USED_BASE_KEY).keys) if (key.startsWith("$id:")) remove(Kind.USED_BASE_KEY, key)
    }

    override fun getIdentityKeyPair() = IdentityKeyPair(checkNotNull(get(Kind.LOCAL, "identity")))
    override fun getLocalRegistrationId() = checkNotNull(get(Kind.LOCAL, "registrationId")).decodeToString().toInt()

    // --- Schlüssel der Kontakte ---

    override fun saveIdentity(address: SignalProtocolAddress, key: IdentityKey): IdentityKeyStore.IdentityChange {
        val contact = contact(address.name) ?: Contact(address.name)
        val bytes = key.serialize()
        return when {
            contact.identityKey == null -> {
                saveContact(contact.copy(identityKey = bytes))
                IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED
            }
            contact.identityKey.contentEquals(bytes) -> IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED
            else -> {
                saveContact(contact.copy(pendingIdentityKey = bytes, verified = false))
                IdentityKeyStore.IdentityChange.REPLACED_EXISTING
            }
        }
    }

    override fun isTrustedIdentity(
        address: SignalProtocolAddress,
        key: IdentityKey,
        direction: IdentityKeyStore.Direction,
    ): Boolean {
        if (direction == IdentityKeyStore.Direction.RECEIVING) return true
        val contact = contact(address.name) ?: return true
        if (contact.pendingIdentityKey != null) return false
        return contact.identityKey == null || contact.identityKey.contentEquals(key.serialize())
    }

    override fun getIdentity(address: SignalProtocolAddress): IdentityKey? =
        contact(address.name)?.identityKey?.let { IdentityKey(it) }

    // --- Sitzungen ---

    override fun loadSession(address: SignalProtocolAddress): SessionRecord =
        get(Kind.SESSION, address.name)?.let { SessionRecord(it) } ?: SessionRecord()

    override fun loadExistingSessions(addresses: List<SignalProtocolAddress>): List<SessionRecord> =
        addresses.map { address ->
            SessionRecord(get(Kind.SESSION, address.name) ?: throw NoSessionException(address, "no session"))
        }

    override fun getSubDeviceSessions(name: String): List<Int> = emptyList()
    override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) =
        put(Kind.SESSION, address.name, record.serialize())
    override fun containsSession(address: SignalProtocolAddress) = get(Kind.SESSION, address.name) != null
    override fun deleteSession(address: SignalProtocolAddress) = remove(Kind.SESSION, address.name)
    override fun deleteAllSessions(name: String) = remove(Kind.SESSION, name)

    // --- eigene Vorab-Schlüssel ---

    private fun require(kind: Kind, id: Int) =
        get(kind, id.toString()) ?: throw InvalidKeyIdException("no key $id")

    override fun loadPreKey(id: Int) = PreKeyRecord(require(Kind.PRE_KEY, id))
    override fun storePreKey(id: Int, record: PreKeyRecord) = put(Kind.PRE_KEY, id.toString(), record.serialize())
    override fun containsPreKey(id: Int) = get(Kind.PRE_KEY, id.toString()) != null
    override fun removePreKey(id: Int) = remove(Kind.PRE_KEY, id.toString())

    override fun loadSignedPreKey(id: Int) = SignedPreKeyRecord(require(Kind.SIGNED_PRE_KEY, id))
    override fun loadSignedPreKeys() = all(Kind.SIGNED_PRE_KEY).values.map { SignedPreKeyRecord(it) }
    override fun storeSignedPreKey(id: Int, record: SignedPreKeyRecord) =
        put(Kind.SIGNED_PRE_KEY, id.toString(), record.serialize())
    override fun containsSignedPreKey(id: Int) = get(Kind.SIGNED_PRE_KEY, id.toString()) != null
    override fun removeSignedPreKey(id: Int) = remove(Kind.SIGNED_PRE_KEY, id.toString())

    override fun loadKyberPreKey(id: Int) = KyberPreKeyRecord(require(Kind.KYBER_PRE_KEY, id))
    override fun loadKyberPreKeys() = all(Kind.KYBER_PRE_KEY).values.map { KyberPreKeyRecord(it) }
    override fun storeKyberPreKey(id: Int, record: KyberPreKeyRecord) =
        put(Kind.KYBER_PRE_KEY, id.toString(), record.serialize())
    override fun containsKyberPreKey(id: Int) = get(Kind.KYBER_PRE_KEY, id.toString()) != null

    /** Der Kyber-Schlüssel wird mehrfach verwendet, deshalb darf kein Basisschlüssel zweimal vorkommen. */
    override fun markKyberPreKeyUsed(kyberId: Int, signedId: Int, baseKey: ECPublicKey) {
        val key = "$kyberId:$signedId:" + baseKey.serialize().joinToString("") { "%02x".format(it) }
        if (get(Kind.USED_BASE_KEY, key) != null) throw ReusedBaseKeyException()
        put(Kind.USED_BASE_KEY, key, ByteArray(0))
    }

    // Gruppen verschlüsseln für jedes Mitglied einzeln und brauchen keinen gemeinsamen Schlüssel.
    override fun storeSenderKey(sender: SignalProtocolAddress, id: UUID, record: SenderKeyRecord) =
        throw UnsupportedOperationException()
    override fun loadSenderKey(sender: SignalProtocolAddress, id: UUID): SenderKeyRecord =
        throw UnsupportedOperationException()
}

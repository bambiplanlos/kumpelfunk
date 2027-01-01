package de.kumpelfunk.core.moments

import de.kumpelfunk.core.client.AttachmentUnavailableException
import de.kumpelfunk.core.client.ImageTooLargeException
import de.kumpelfunk.core.client.KumpelfunkClient
import de.kumpelfunk.core.client.VideoTooLargeException
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.content.MomentAction
import de.kumpelfunk.core.content.MomentKind
import de.kumpelfunk.core.crypto.BlobCipher
import de.kumpelfunk.core.crypto.UndecryptableException
import de.kumpelfunk.core.media.Mp4Cleaner
import de.kumpelfunk.core.net.AnswerTooLargeException
import de.kumpelfunk.core.net.ApiRejected
import de.kumpelfunk.core.net.MAX_BLOB
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.ImageFiles
import de.kumpelfunk.core.store.KumpelfunkStore
import de.kumpelfunk.core.store.imageName
import de.kumpelfunk.core.store.reachable
import java.security.MessageDigest
import java.time.Clock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** [preview] ist ein kleines JPEG. Bei Fotos ist [durationMillis] 0. */
class MomentMedia(
    val kind: MomentKind, val data: ByteArray, val width: Int, val height: Int, val preview: ByteArray, val durationMillis: Int = 0,
)

class MomentException(val reason: Reason, val clip: Boolean = false) : Exception(reason.name) {
    /** UNAVAILABLE: Dieser Server löscht Momente oder Clips nicht rechtzeitig, also geht keiner hinaus. */
    enum class Reason { NOBODY, TOO_MANY, TOO_MANY_TODAY, UNAVAILABLE }
}

/**
 * Bilder und kurze Videos für die eigenen Kontakte, die nach 24 Stunden verschwinden, und Clips, die 7 Tage bleiben. Eigene stehen im Speicher unter
 * dem eigenen Benutzernamen. Der Postausgang verweist nur darauf: Fehlt der Moment, geht auch nichts mehr hinaus.
 */
class Moments internal constructor(
    private val store: KumpelfunkStore,
    private val images: ImageFiles,
    private val clock: Clock,
    /** Dateien, die gerade geschrieben werden und noch zu keinem Eintrag gehören. */
    private val writing: MutableSet<String>,
    private val upload: suspend (MomentKind?, ByteArray) -> String,
    private val download: suspend (String, Long) -> ByteArray,
    /** false, wenn es später noch einmal versucht werden muss. */
    private val discard: suspend (String) -> Boolean,
    private val enqueue: (chat: String, to: List<String>, moment: Content.Moment) -> Unit,
    private val wake: () -> Unit,
) {
    private val availableState = MutableStateFlow(false)

    /** Ob der Server Momente kennt. Bleibt nach einem Abriss, wie es zuletzt war. */
    val available: StateFlow<Boolean> = availableState.asStateFlow()

    private val clipsState = MutableStateFlow(false)

    /** Ebenso für Clips. */
    val clipsAvailable: StateFlow<Boolean> = clipsState.asStateFlow()

    /** Ob die Datei schon auf dem Handy liegt. */
    fun isLoaded(owner: String, id: String): Boolean = images.exists(fileName(owner, id))

    /** Gilt nur für die laufende Verbindung. Vorher wartet alles, was zu einem Moment gehört. */
    @Volatile internal var ready = false
        private set

    @Volatile internal var clipsReady = false
        private set

    /** Je Datei eine: Ein Vorladen darf nie das aufhalten, was gerade gezeigt wird. */
    private val loading = ConcurrentHashMap<String, Mutex>()

    internal fun disconnected() {
        ready = false
        clipsReady = false
    }

    internal fun connected(known: Boolean, clips: Boolean) {
        ready = known
        clipsReady = clips
        availableState.value = known
        clipsState.value = clips
        if (known || clips) wake()
    }

    // --- Wer ihn bekommt ---

    /** Dieselbe Regel wie bei Anrufen, aber nie für versteckte Chats. */
    private fun allowed(contact: Contact) = contact.reachable && !contact.hidden
    private fun allowed(name: String) = store.contact(name)?.let(::allowed) == true

    fun people(): List<Contact> = store.contacts().filter(::allowed)

    /** Nur Gruppen, aus denen ihn überhaupt jemand bekäme. */
    fun groups(): List<Group> {
        val names = people().map { it.username }.toSet()
        return store.groups().filter { it.status == GroupStatus.ACTIVE && !it.hidden && it.members.any(names::contains) }
    }

    fun recipients(audience: MomentAudience): List<String> {
        val names = people().map { it.username }
        return when {
            audience.group != null -> groups().firstOrNull { it.id == audience.group }?.members.orEmpty().let { names.filter(it::contains) }
            audience.people != null -> names.filter(audience.people::contains)
            else -> names
        }
    }

    /** Die letzte Wahl. Anfangs alle. Gibt es die Gruppe hier nicht mehr, ist niemand vorausgewählt, nie stattdessen alle. */
    fun audience(): MomentAudience {
        val last = store.momentAudience()
        return if (last.group == null || groups().any { it.id == last.group }) last else NOBODY
    }

    // --- Eigene ---

    fun full(): Boolean = store.username()?.let { crowded(it, MomentKind.PHOTO) } != null

    /** Warum gerade kein Clip geht, null, wenn doch. */
    fun clipsFull(): MomentException.Reason? = store.username()?.let { crowded(it, MomentKind.CLIP) }

    private fun crowded(me: String, kind: MomentKind): MomentException.Reason? {
        val now = clock.millis()
        val own = store.moments().filter { it.owner == me && it.isClip == (kind == MomentKind.CLIP) && !it.isOver(now) }
        if (kind != MomentKind.CLIP) return MomentException.Reason.TOO_MANY.takeIf { own.size >= MAX_OWN }
        // Was niemanden erreicht hat, verbraucht nichts vom Tag.
        val today = own.count { it.receivedAt > now - LIFETIME && it.state != MomentState.FAILED && it.state != MomentState.NO_ROOM }
        return when {
            own.size >= MAX_CLIPS -> MomentException.Reason.TOO_MANY
            today >= MAX_CLIPS_A_DAY -> MomentException.Reason.TOO_MANY_TODAY
            else -> null
        }
    }

    suspend fun share(media: MomentMedia, text: String, audience: MomentAudience): String {
        require(text.length <= MAX_TEXT) { "text too long" }
        require(media.preview.size in 1..KumpelfunkClient.MAX_PREVIEW && media.data.isNotEmpty()) { "invalid moment" }
        val clip = media.kind == MomentKind.CLIP
        if (!(if (clip) clipsAvailable else available).value) throw MomentException(MomentException.Reason.UNAVAILABLE, clip)
        val data = if (media.kind != MomentKind.PHOTO) {
            require(media.durationMillis in 1..MAX_VIDEO_MILLIS + 1_000) { "video too long" }
            if (media.data.size > if (clip) MAX_CLIP else KumpelfunkClient.MAX_VIDEO) throw VideoTooLargeException()
            Mp4Cleaner.clean(media.data)
        } else media.data.also { if (it.size > MAX_PHOTO) throw ImageTooLargeException() }
        val id = UUID.randomUUID().toString()
        val me = checkNotNull(store.username()) { "not registered" }
        val name = fileName(me, id)
        val sharing = currentCoroutineContext()
        writing += name
        try {
            // Stürzt die App vor dem Eintrag ab, findet deleteExpired die Datei darüber.
            store.transaction { store.saveUnfinishedMoments(store.unfinishedMoments() + name) }
            images.write(name, data)
            store.transaction {
                // Wer inzwischen zurückgegangen ist, will nicht mehr teilen.
                sharing.ensureActive()
                val to = recipients(audience)
                if (to.isEmpty()) throw MomentException(MomentException.Reason.NOBODY, clip)
                val now = clock.millis()
                crowded(me, media.kind)?.let { throw MomentException(it, clip) }
                val content = Content.Moment(
                    id, MomentAction.SHARE, media.kind, "", ByteArray(0), ByteArray(0), data.size, media.width, media.height,
                    media.durationMillis, media.preview, text.trim(), asks = !clip && store.momentReceipts(),
                )
                store.saveMoment(StoredMoment(me, id, content, now, now + lifetime(media.kind), true, MomentState.SHARING, to))
                store.saveMomentAudience(audience)
                enqueue(SHARE + id, to, Content.Moment(id, MomentAction.SHARE, media.kind))
                if (clip) store.saveClipsOutUntil(maxOf(store.clipsOutUntil(), now + CLIP_LIFETIME))
                store.saveUnfinishedMoments(store.unfinishedMoments() - name)
            }
        } catch (e: Throwable) {
            images.delete(name)
            store.transaction { store.saveUnfinishedMoments(store.unfinishedMoments() - name) }
            throw e
        } finally {
            writing -= name
        }
        wake()
        return id
    }

    /** Löscht einen eigenen Moment hier, auf dem Server und bei allen, die ihn schon haben können. */
    suspend fun delete(id: String) {
        store.transaction {
            val moment = own(id) ?: return@transaction
            // Noch nicht versiegelt heißt: sicher nie verschickt.
            val unsent = store.outbox().filter { it.ciphertext == null && store.delivery(it.messageId)?.chat == SHARE + id }.map { it.chat }
            remove(moment)
            // Wer inzwischen blockiert oder versteckt ist, bekommt auch keinen Löschauftrag. Beim Blockieren räumt [withdrawClips] auf.
            val to = (moment.recipients - unsent.toSet()).filter(::allowed)
            if (to.isNotEmpty()) enqueue(DELETE, to, Content.Moment(id, MomentAction.DELETE, moment.content.kind))
            // Gemerkt, bis es geklappt hat: Wer keinen Löschauftrag bekommt, könnte die Datei sonst weiter laden.
            if (moment.content.blobId.isNotEmpty()) discardLater(moment.content)
        }
        wake()
        discardPending()
    }

    /**
     * Nimmt bei [to] alle eigenen Clips auf einmal zurück. Nennt keinen einzelnen und fragt nicht, wer je einen bekam:
     * Auch bei Versteckten und nach einem Umzug weiß dieses Handy das nicht. Nur in einer Transaktion.
     */
    internal fun withdrawClips(to: List<String>) {
        if (to.isNotEmpty() && store.clipsOutUntil() > clock.millis()) enqueue(WITHDRAW, to, Content.Moment(UUID.randomUUID().toString(), MomentAction.WITHDRAW, MomentKind.CLIP))
    }

    /** Nach dem Umzug weiß niemand hier, ob das alte Handy noch Clips geteilt hat. */
    internal fun withdrawAfterMove(to: List<String>) {
        store.saveClipsOutUntil(clock.millis() + CLIP_LIFETIME)
        withdrawClips(to)
    }

    /** Nur in einer Transaktion. */
    private fun discardLater(content: Content.Moment) {
        val entry = content.blobId to clock.millis()
        if (content.kind == MomentKind.CLIP) store.saveClipDiscards(store.clipDiscards() + entry) else store.saveMomentDiscards(store.momentDiscards() + entry)
    }

    /** Ob auf dem Server noch Dateien gelöschter Momente liegen können. */
    fun discardsWaiting(): Boolean = store.momentDiscards().isNotEmpty() || store.clipDiscards().isNotEmpty()

    /** Löscht auf dem Server, was dort noch von gelöschten Momenten liegt. Was nicht klappt, kommt bei der nächsten Verbindung dran. */
    internal suspend fun discardPending() {
        for ((blobId, since) in store.momentDiscards()) {
            // Nach 24 Stunden hat der Server sie selbst gelöscht.
            if (clock.millis() - since < LIFETIME && !discard(blobId)) continue
            store.transaction { store.saveMomentDiscards(store.momentDiscards() - blobId) }
        }
        for ((blobId, since) in store.clipDiscards()) {
            if (clock.millis() - since < CLIP_LIFETIME && !discard(blobId)) continue
            store.transaction { store.saveClipDiscards(store.clipDiscards() - blobId) }
        }
    }

    private fun own(id: String) = store.username()?.let { store.moment(it, id) }

    // --- Postausgang ---

    internal fun owns(chat: String?) = chat?.startsWith(PREFIX) == true

    /** true, wenn [to] das nicht (mehr) bekommen darf oder es nichts mehr zu schicken gibt. */
    internal fun withdrawn(to: String, moment: Content.Moment?, since: Long): Boolean {
        if (moment == null) return true
        val now = clock.millis()
        // Der geht gerade an Blockierte und Versteckte.
        if (moment.action == MomentAction.WITHDRAW) return now - since >= CLIP_LIFETIME
        if (!allowed(to)) return true
        if (moment.action != MomentAction.SHARE) return now - since >= lifetime(moment.kind)
        return own(moment.id)?.isOver(now) != false
    }

    /** Was wirklich hinausgeht, mit dem Alter beim Absenden. */
    internal fun outgoing(moment: Content.Moment): Content.Moment {
        if (moment.action != MomentAction.SHARE) return moment
        val stored = checkNotNull(own(moment.id))
        return stored.content.copy(age = (clock.millis() - stored.receivedAt).coerceIn(0, lifetime(stored.content.kind)))
    }

    /** Ein Clip lädt getrennt vom Postausgang hoch, damit Nachrichten nicht auf ihn warten. */
    internal fun clipsToUpload(): List<String> {
        val me = store.username() ?: return emptyList()
        val now = clock.millis()
        return store.moments().filter { it.owner == me && it.isClip && it.state == MomentState.SHARING && it.content.blobId.isEmpty() && !it.isOver(now) }.map { it.id }
    }

    internal fun uploaded(id: String) = own(id)?.content?.blobId?.isNotEmpty() == true

    /** Der Server nimmt die Datei nicht an. Gibt den unsichtbaren Chat zurück, dessen Umschläge damit erledigt sind. */
    internal fun noRoom(id: String): String {
        store.transaction { own(id)?.let { store.saveMoment(it.copy(state = MomentState.NO_ROOM)) } }
        return SHARE + id
    }

    internal fun shareChat(id: String) = SHARE + id

    /** Lädt die Datei hoch, wenn sie es noch nicht ist. Alle Empfänger bekommen dieselbe. */
    internal suspend fun ensureUploaded(id: String) {
        val moment = own(id) ?: return
        if (moment.content.blobId.isNotEmpty()) return
        val plain = images.read(fileName(moment.owner, id)) ?: throw AttachmentUnavailableException()
        val (key, data) = BlobCipher.encrypt(plain)
        val blobId = upload(moment.content.kind, data)
        val kept = store.transaction {
            // Beim Hochladen gelöscht: Speichern brächte ihn zurück.
            val current = own(id)
            if (current == null) {
                discardLater(moment.content.copy(blobId = blobId))
                return@transaction false
            }
            store.saveMoment(current.copy(content = current.content.copy(blobId = blobId, key = key, sha256 = sha256(data))))
            true
        }
        if (!kept) discardPending()
    }

    /** Kein Empfänger wartet mehr. Ab jetzt gelten nur noch die, bei denen er angekommen sein kann. */
    internal fun settled(chat: String, reached: List<String>) {
        if (!chat.startsWith(SHARE)) return
        val moment = own(chat.removePrefix(SHARE)) ?: return
        store.saveMoment(moment.copy(
            state = if (reached.isNotEmpty()) MomentState.SHARED else if (moment.state == MomentState.NO_ROOM) moment.state else MomentState.FAILED, recipients = moment.recipients.filter(reached::contains),
        ))
    }

    // --- Fremde ---

    /** Nur in einer Transaktion. [waited] ist die Zeit, die der Umschlag beim Server lag. Was nicht passt, fällt still weg. */
    internal fun receive(from: String, moment: Content.Moment, waited: Long) {
        if (moment.id.length !in 1..MAX_ID) return
        when (moment.action) {
            MomentAction.SHARE -> add(from, moment, waited)
            MomentAction.DELETE -> store.moment(from, moment.id)?.let(::remove)
            MomentAction.SEEN -> {
                val mine = own(moment.id) ?: return
                if (!mine.content.asks || !store.momentReceipts() || from !in mine.recipients || !allowed(from)) return
                store.saveMoment(mine.copy(seenBy = mine.seenBy + from))
            }
            MomentAction.WITHDRAW -> store.moments().filter { it.owner == from && it.isClip }.forEach(::remove)
            // Aus einer neueren Version.
            null -> Unit
        }
    }

    private fun add(from: String, moment: Content.Moment, waited: Long) {
        // Beide Angaben kommen von außen. Erst begrenzen, dann zusammenzählen.
        val lifetime = lifetime(moment.kind)
        val clip = moment.kind == MomentKind.CLIP
        val age = moment.age.coerceIn(0, lifetime) + waited.coerceIn(0, lifetime)
        val valid = moment.kind != null && moment.text.length <= MAX_TEXT && moment.size in 1..(if (clip) MAX_CLIP else KumpelfunkClient.MAX_VIDEO) &&
            moment.preview.size in 1..KumpelfunkClient.MAX_PREVIEW && BLOB_ID.matches(moment.blobId) && moment.width > 0 && moment.height > 0
        if (!valid || age >= lifetime || !allowed(from)) return
        val now = clock.millis()
        if (store.moment(from, moment.id) != null || store.moments().count { it.owner == from && it.isClip == clip } >= (if (clip) MAX_CLIPS_FROM_ONE else MAX_FROM_ONE)) return
        store.saveMoment(StoredMoment(from, moment.id, moment, now, now + lifetime - age, false, MomentState.RECEIVED))
    }

    /** Alles, was gerade zu sehen sein darf, ältestes zuerst. */
    fun visible(): List<StoredMoment> = store.visibleMoments(clock.millis())

    fun visibleClips(): List<StoredMoment> = store.visibleClips(clock.millis())

    private fun visible(owner: String, id: String) = store.visible(clock.millis()).firstOrNull { it.owner == owner && it.id == id }

    /** Holt die Datei beim ersten Ansehen vom Server und danach nur noch vom Handy. */
    suspend fun load(owner: String, id: String): ByteArray {
        val moment = visible(owner, id) ?: throw AttachmentUnavailableException()
        val name = fileName(owner, id)
        images.read(name)?.let { return it }
        if (owner == store.username()) throw AttachmentUnavailableException()
        return loading.getOrPut(name) { Mutex() }.withLock { images.read(name) ?: fetch(moment, name) }
    }

    private suspend fun fetch(moment: StoredMoment, name: String): ByteArray {
        val data = try {
            // Die genannte Größe steht auf dem Bildschirm, bevor jemand mobil lädt. Mehr kommt deshalb auch nicht.
            download(moment.content.blobId, if (moment.isClip) moment.content.size + BlobCipher.OVERHEAD.toLong() else MAX_BLOB)
        } catch (_: AnswerTooLargeException) {
            throw AttachmentUnavailableException()
        } catch (e: ApiRejected) {
            if (e.status == 404) throw AttachmentUnavailableException() else throw e
        }
        if (!sha256(data).contentEquals(moment.content.sha256)) throw AttachmentUnavailableException()
        val plain = try {
            BlobCipher.decrypt(moment.content.key, data)
        } catch (_: UndecryptableException) {
            throw AttachmentUnavailableException()
        }
        if (moment.isClip && plain.size != moment.content.size) throw AttachmentUnavailableException()
        writing += name
        try {
            images.write(name, plain)
            // Beim Laden gelöscht oder abgelaufen: Dann darf auch die Datei nicht bleiben.
            if (visible(moment.owner, moment.id) == null) {
                images.delete(name)
                throw AttachmentUnavailableException()
            }
        } finally {
            writing -= name
        }
        return plain
    }

    /** Merkt sich, dass er angesehen ist, und meldet es nur, wenn beide das eingeschaltet haben, bei Clips nie, auch wenn jemand darum bittet. */
    fun markSeen(owner: String, id: String) {
        val tell = store.transaction {
            val moment = store.moment(owner, id)?.takeIf { !it.seen } ?: return@transaction false
            store.saveMoment(moment.copy(seen = true))
            val tell = moment.content.asks && !moment.isClip && store.momentReceipts() && allowed(owner)
            if (tell) enqueue(SEEN, listOf(owner), Content.Moment(id, MomentAction.SEEN))
            tell
        }
        if (tell) wake()
    }

    fun setSeenReceipts(on: Boolean) = store.saveMomentReceipts(on)

    /** Blendet die Momente von [owner] aus oder wieder ein. Davon erfährt niemand etwas. */
    fun mute(owner: String, muted: Boolean) = store.transaction {
        store.saveMutedMoments(store.mutedMoments().let { if (muted) it + owner else it - owner })
    }

    // --- Aufräumen ---

    /** Nach dem Blockieren oder Verstecken ist von [name] nichts mehr da. Ein ungeklärter Schlüssel blendet nur aus. */
    internal fun check(name: String) {
        Group.idOf(name)?.let { id ->
            val group = store.group(id)
            // Sonst verriete die Vorauswahl, dass es eine versteckte Gruppe gibt.
            if (store.momentAudience().group == id && (group == null || group.hidden || group.status != GroupStatus.ACTIVE)) store.saveMomentAudience(NOBODY)
            return
        }
        val contact = store.contact(name) ?: return
        if (contact.listed && !contact.blocked && !contact.hidden) return
        store.moments().filter { it.owner == name }.forEach(::remove)
        // Auch die eigenen Momente dürfen nicht mehr zeigen, dass es diesen Kontakt gibt.
        if (contact.hidden || !contact.listed) for (moment in store.moments()) {
            if (name in moment.recipients) store.saveMoment(moment.copy(recipients = moment.recipients - name, seenBy = moment.seenBy - name))
        }
        if (!contact.listed) {
            val last = store.momentAudience()
            // Bleibt niemand übrig, ist auch niemand vorausgewählt, nie stattdessen alle.
            if (last.people != null && name in last.people) store.saveMomentAudience(last.copy(people = last.people - name))
            if (name in store.mutedMoments()) store.saveMutedMoments(store.mutedMoments() - name)
        }
    }

    internal fun deleteExpired() = store.transaction {
        val now = clock.millis()
        store.moments().filter { it.isOver(now) }.forEach(::remove)
        val left = store.unfinishedMoments().filter { it !in writing }
        if (left.isNotEmpty()) {
            for (name in left) {
                images.delete(name)
                // So heißt die Datei, solange sie noch geschrieben wird.
                images.delete("$name.part")
            }
            store.saveUnfinishedMoments(store.unfinishedMoments() - left.toSet())
        }
    }

    /**
     * Lässt von den angesehenen Clips anderer höchstens [limit] Bytes auf dem Handy, die neuesten zuerst. Die Einträge
     * bleiben, und der Server hat die Dateien noch. [keep] ist der gerade gezeigte, aus Absender und Kennung.
     */
    fun trimClips(limit: Long = MAX_CLIP_BYTES, keep: Pair<String, String>? = null) {
        val me = store.username()
        var used = 0L
        for (clip in store.moments().filter { it.isClip && it.owner != me }.sortedByDescending { it.receivedAt }) {
            val name = fileName(clip.owner, clip.id)
            if (!images.exists(name)) continue
            used += clip.content.size
            if (clip.seen && used > limit && clip.owner to clip.id != keep) images.delete(name)
        }
    }

    /** Erst die Datei: Bricht es dazwischen ab, räumt der nächste Versuch den Eintrag weg, und keine Datei bleibt liegen. */
    private fun remove(moment: StoredMoment) {
        images.delete(fileName(moment.owner, moment.id))
        store.deleteMoment(moment.owner, moment.id)
        if (moment.owner == store.username()) store.deleteMessages(SHARE + moment.id)
    }

    internal fun fileNames(): Set<String> = store.moments().map { fileName(it.owner, it.id) }.toSet()

    private fun fileName(owner: String, id: String) = imageName("$PREFIX/$owner", false, id)
    private fun sha256(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)

    companion object {
        private val NOBODY = MomentAudience(people = emptyList())
        const val LIFETIME = 24L * 60 * 60 * 1000
        const val MAX_OWN = 10
        const val CLIP_LIFETIME = 7 * LIFETIME
        const val MAX_CLIPS = 21
        const val MAX_CLIPS_A_DAY = 3
        const val MAX_CLIP = 8 * 1024 * 1024
        const val MAX_CLIP_BYTES = 300L * 1024 * 1024
        const val MAX_TEXT = 200
        const val MAX_VIDEO_MILLIS = 30_000

        /** Etwas mehr als [MAX_OWN], denn ein Löschauftrag kann noch unterwegs sein. */
        private const val MAX_FROM_ONE = 20
        private const val MAX_CLIPS_FROM_ONE = 30
        fun lifetime(kind: MomentKind?) = if (kind == MomentKind.CLIP) CLIP_LIFETIME else LIFETIME

        private const val MAX_PHOTO = 10 * 1024 * 1024
        private const val MAX_ID = 64
        private val BLOB_ID = Regex("[A-Za-z0-9_-]{43}")

        /** Vorsilben unsichtbarer Chats, siehe KumpelfunkClient. */
        private const val PREFIX = "!moment"
        private const val SHARE = "$PREFIX:"
        private const val DELETE = PREFIX + "Delete"
        private const val SEEN = PREFIX + "Seen"
        private const val WITHDRAW = PREFIX + "Withdraw"
    }
}

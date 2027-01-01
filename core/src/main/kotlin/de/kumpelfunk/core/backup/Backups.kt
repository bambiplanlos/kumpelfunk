package de.kumpelfunk.core.backup

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.CryptoEngine
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Delivery
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupPeer
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.ImageFiles
import de.kumpelfunk.core.store.KumpelfunkStore
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import de.kumpelfunk.core.store.combinedState
import de.kumpelfunk.core.store.imageName
import de.kumpelfunk.core.wire.Bytes
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.time.Clock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@Serializable
private class Head(
    val username: String, val created: Long, val identity: Bytes, val nextKeyId: Int,
    /** Fehlt bis Version 1.7, ebenso [ContactRow.hidden] und [GroupRow.hidden]. */
    val hiddenCode: Bytes? = null,
    /** Fehlt bis Version 1.10, ebenso [ContactRow.name] und die beiden danach. */
    val name: String? = null,
    /** Fehlt bis Version 1.20, ebenso die letzten drei Felder von [ContactRow]. */
    val interests: List<String> = emptyList(),
)

@Serializable
private class ContactRow(
    val username: String, val accountId: String?, val identityKey: Bytes?, val verified: Boolean, val pending: Bytes?,
    val blocked: Boolean, val timer: Int?, val listed: Boolean, val hasPicture: Boolean, val nickname: String?,
    val hidden: Boolean = false, val name: String? = null, val request: Boolean = false, val knowsName: Boolean = false,
    val interests: List<String> = emptyList(), val knowsInterests: Boolean = false, val addedAt: Long? = null,
)

@Serializable
private class GroupRow(
    val id: String, val name: String, val members: List<String>, val admin: String, val revision: Int, val timer: Int?,
    val status: GroupStatus, val muted: Boolean, val hidden: Boolean = false,
    /** Fehlt bis Version 1.14, ebenso [reports]. */
    val keys: Map<String, String> = emptyMap(), val reports: Map<String, Map<String, String>> = emptyMap(),
    val dismissed: Map<String, String> = emptyMap(),
)

@Serializable
private class MessageRow(
    val id: String, val chat: String, val outgoing: Boolean, val content: Bytes?, val state: MessageState, val time: Long,
    val read: Boolean, val sender: String?, val unsettled: Boolean = false,
)

@Serializable
private class DeliveryRow(val envelope: String, val chat: String, val message: String, val member: String, val state: MessageState)

/** Der Inhalt folgt getrennt, damit große Dateien nicht durch JSON müssen. */
@Serializable
private class FileRow(val kind: FileKind, val name: String)

@Serializable
private enum class FileKind { ATTACHMENT, PICTURE, EXTRA }

class BackupInfo(val username: String, val created: Long)

/** [extras] sind die weiteren Dateien der App. */
class Restored(val info: BackupInfo, val extras: Map<String, ByteArray>)

/**
 * Schreibt und liest Sicherungen. Sitzungen und Vorab-Schlüssel fehlen mit Absicht: Ein zweites Mal
 * benutzt, würden sie die Verschlüsselung schwächen. Gehört nicht in den UI-Thread.
 */
class Backups(
    private val store: KumpelfunkStore, private val crypto: CryptoEngine, private val images: ImageFiles, private val clock: Clock,
) {
    /** [extras] sind weitere Dateien der App. [out] wird geschlossen. */
    fun write(out: OutputStream, code: String, extras: Map<String, ByteArray> = emptyMap()) {
        val attachments = mutableListOf<String>()
        DataOutputStream(BackupOutput(out, code)).use { data ->
            // Nur die Texte in der Transaktion, damit die App währenddessen benutzbar bleibt.
            val rows = store.transaction { collect(attachments) }
            for (row in rows) row(data)
            for (name in attachments) images.read(name)?.let { data.file(FileKind.ATTACHMENT, name, it) }
            for ((name, bytes) in extras) data.file(FileKind.EXTRA, name, bytes)
            data.writeByte(END)
        }
    }

    private fun collect(attachments: MutableList<String>): List<(DataOutputStream) -> Unit> = buildList {
        val me = checkNotNull(store.username()) { "not registered" }
        val head = Head(me, clock.millis(), store.identityKeyPair.serialize(), store.lastKeyId(), store.hiddenCode(), store.displayName(), store.interests())
        add { it.json(HEAD, Head.serializer(), head) }
        val contacts = store.contacts()
        for (c in contacts) {
            val row = ContactRow(c.username, c.accountId, c.identityKey, c.verified, c.pendingIdentityKey, c.blocked, c.timer, c.listed, c.hasPicture, c.nickname, c.hidden, c.name, c.request, c.knowsName, c.interests, c.knowsInterests, c.addedAt)
            add { it.json(CONTACT, ContactRow.serializer(), row) }
        }
        val groups = store.groups()
        for (g in groups) {
            val peers = store.groupPeers(g.id)
            val row = GroupRow(
                g.id, g.name, g.members, g.admin, g.revision, g.timer, g.status, g.muted, g.hidden, g.keys,
                peers.mapNotNull { p -> p.report?.let { p.member to it } }.toMap(),
                peers.mapNotNull { p -> p.dismissed?.let { p.member to it } }.toMap(),
            )
            add { it.json(GROUP, GroupRow.serializer(), row) }
        }
        for (chat in contacts.map { it.username } + groups.map { it.chat }) {
            // Selbstlöschendes darf in keiner Sicherung überleben.
            val all = store.messages(chat)
            // Und vergangene Treffen sollen nirgends zum Protokoll werden.
            val now = clock.millis()
            val (kept, vanishing) = all.partition {
                // Auch nicht, was sich nur einmal ansehen lassen soll.
                it.content !is Content.Once && it.expiresAt == null && it.content?.expiresAfter == null && ((it.content as? Content.Text)?.meeting?.at ?: now) >= now
            }
            val gone = vanishing.map { it.id }.toSet()
            for (message in kept + store.reactions(chat).filter { it.expiresAt == null && (it.content as? Content.Reaction)?.target !in gone }) {
                val deliveries = if (message.outgoing && Group.idOf(chat) != null) store.deliveries(chat, message.id) else emptyList()
                // Der Postausgang fehlt in der Sicherung, also bleibt Wartendes liegen, bis man es erneut sendet.
                // An einem Treffen steht auch, wie weit seine letzte Änderung ist. Die kennen die Zustellungen nicht.
                val state = if (deliveries.isEmpty() || (message.content as? Content.Text)?.meeting != null) settled(message.state)
                else combinedState(deliveries.map { settled(it.state) })
                val row = MessageRow(
                    message.id, chat, message.outgoing, message.content?.encode(), state, message.timestamp, message.read, message.sender, message.unsettled,
                )
                add { it.json(MESSAGE, MessageRow.serializer(), row) }
                for (d in deliveries) {
                    val delivery = DeliveryRow(d.envelopeId, d.chat, d.messageId, d.member, settled(d.state))
                    add { it.json(DELIVERY, DeliveryRow.serializer(), delivery) }
                }
                // Videos würden die Sicherung riesig machen. Vorschaubild und Länge bleiben.
                if (message.content is Content.Attachment && message.content !is Content.Video) attachments += imageName(chat, message.outgoing, message.id)
            }
        }
        for (name in contacts.map { it.username } + me) {
            val jpeg = store.picture(name) ?: continue
            add { it.file(FileKind.PICTURE, name, jpeg) }
        }
    }

    private fun settled(state: MessageState) =
        if (state == MessageState.WAITING || state == MessageState.BLOCKED_KEY_CHANGE || state == MessageState.BLOCKED_GROUP_KEY) {
            MessageState.NOT_DELIVERED
        } else state

    /** Liest alles zur Probe, ohne etwas zu ändern. [input] wird geschlossen. */
    fun check(input: InputStream, code: String): BackupInfo = read(input, code) { }

    /**
     * Füllt den leeren Speicher. Danach fehlt nur noch das Konto beim Server. Scheitert etwas, ist der Speicher
     * wieder leer.
     */
    fun restore(input: InputStream, code: String): Restored {
        check(store.username() == null) { "already registered" }
        clear()
        val extras = mutableMapOf<String, ByteArray>()
        val info = try {
            store.transaction {
                lateinit var head: Head
                val info = read(input, code) { record ->
                    when (record) {
                        is Head -> head = record
                        is ContactRow -> store.saveContact(
                            Contact(
                                record.username, record.accountId, record.identityKey, record.verified, record.pending, record.blocked,
                                record.timer, record.listed, record.hasPicture, record.nickname, record.hidden,
                                record.name, record.request, record.knowsName, record.interests, record.knowsInterests,
                                // Sicherungen vor 1.21 wissen das nicht. Diese Kontakte sind jedenfalls nicht neu.
                                record.addedAt ?: 0L.takeIf { record.listed && !record.request },
                            ),
                        )
                        is GroupRow -> {
                            // Was man den anderen schon gesagt hat, fehlt mit Absicht. Sie erfahren es einmal neu.
                            for (name in record.reports.keys + record.dismissed.keys) {
                                store.saveGroupPeer(GroupPeer(record.id, name, record.reports[name], dismissed = record.dismissed[name]))
                            }
                            store.saveGroup(Group(
                                record.id, record.name, record.members, record.admin,
                                // Seit der Sicherung kann es neuere Stände gegeben haben. Eigene Änderungen müssen trotzdem gelten.
                                if (record.admin == head.username) record.revision + REVISION_JUMP else record.revision,
                                record.timer, record.status, record.muted, record.hidden, record.keys,
                            ))
                        }
                        is MessageRow -> store.saveMessage(
                            StoredMessage(
                                record.id, record.chat, record.outgoing, record.content?.let(Content::decode)?.let { if (record.outgoing) raised(it) else it }, record.state, record.time,
                                record.read, sender = record.sender, unsettled = record.unsettled,
                            ),
                        )
                        is DeliveryRow -> store.saveDelivery(
                            Delivery(record.envelope, record.chat, record.message, record.member, record.state),
                        )
                        is Pair<*, *> -> {
                            val file = record.first as FileRow
                            val bytes = record.second as ByteArray
                            when (file.kind) {
                                FileKind.ATTACHMENT -> if (IMAGE_NAME.matches(file.name)) images.write(file.name, bytes)
                                FileKind.PICTURE -> store.savePicture(file.name, bytes)
                                FileKind.EXTRA -> extras[file.name] = bytes
                            }
                        }
                    }
                }
                crypto.restoreAccountKeys(head.username, head.identity, head.nextKeyId, clock.millis())
                store.saveBackupCode(code)
                head.hiddenCode?.let(store::saveSealedHiddenCode)
                head.name?.let(store::saveDisplayName)
                store.saveInterests(head.interests)
                info
            }
        } catch (e: Exception) {
            clear()
            throw e
        }
        return Restored(info, extras)
    }

    /** Seit der Sicherung kann es Änderungen gegeben haben, neue müssen trotzdem gelten. Wer schon geantwortet hat, bleibt dabei. */
    private fun raised(content: Content): Content {
        val meeting = (content as? Content.Text)?.meeting ?: return content
        return content.copy(meeting = meeting.copy(revision = meeting.revision + REVISION_JUMP))
    }

    private fun clear() {
        store.wipe()
        images.clear()
    }

    private fun read(input: InputStream, code: String, onRecord: (Any) -> Unit): BackupInfo = input.use {
        val data = DataInputStream(BackupInput(input, code))
        var head: Head? = null
        try {
            while (true) {
                val type = data.readByte().toInt()
                if (head == null && type != HEAD) throw NotABackupException()
                when (type) {
                    HEAD -> head = data.json(Head.serializer()).also(onRecord)
                    CONTACT -> onRecord(data.json(ContactRow.serializer()))
                    GROUP -> onRecord(data.json(GroupRow.serializer()))
                    MESSAGE -> onRecord(data.json(MessageRow.serializer()))
                    DELIVERY -> onRecord(data.json(DeliveryRow.serializer()))
                    FILE -> onRecord(data.json(FileRow.serializer()) to data.bytes())
                    END -> {
                        // Bis zum Schluss lesen, erst dann ist auch der letzte Block geprüft.
                        if (data.read() >= 0) throw BackupUnreadableException()
                        break
                    }
                    else -> throw NotABackupException()
                }
            }
        } catch (e: EOFException) {
            throw BackupUnreadableException(e)
        } catch (e: SerializationException) {
            throw NotABackupException()
        }
        BackupInfo(head!!.username, head.created)
    }

    private fun <T> DataOutputStream.json(type: Int, serializer: KSerializer<T>, value: T) {
        writeByte(type)
        bytes(json.encodeToString(serializer, value).toByteArray())
    }

    private fun DataOutputStream.file(kind: FileKind, name: String, data: ByteArray) {
        json(FILE, FileRow.serializer(), FileRow(kind, name))
        bytes(data)
    }

    private fun DataOutputStream.bytes(data: ByteArray) {
        writeInt(data.size)
        write(data)
    }

    private fun DataInputStream.bytes(): ByteArray {
        val size = readInt()
        if (size !in 0..MAX_RECORD) throw BackupUnreadableException()
        return ByteArray(size).also(::readFully)
    }

    private fun <T> DataInputStream.json(serializer: KSerializer<T>): T = json.decodeFromString(serializer, bytes().decodeToString())

    private companion object {
        const val END = 0
        const val HEAD = 1
        const val CONTACT = 2
        const val GROUP = 3
        const val MESSAGE = 4
        const val DELIVERY = 5
        const val FILE = 6
        const val MAX_RECORD = 32 * 1024 * 1024
        const val REVISION_JUMP = 1_000
        val IMAGE_NAME = Regex("[0-9a-f]{64}")
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    }
}

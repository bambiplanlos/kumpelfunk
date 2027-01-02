package de.kumpelfunk.app.data

import java.time.ZoneId
import android.database.Cursor
import de.kumpelfunk.core.call.EndReason
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.moments.MomentState
import de.kumpelfunk.core.moments.StoredMoment
import de.kumpelfunk.core.crypto.Ciphertext
import de.kumpelfunk.core.status.StatusKeys
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.Delivery
import de.kumpelfunk.core.store.Group
import de.kumpelfunk.core.store.GroupPeer
import de.kumpelfunk.core.store.GroupStatus
import de.kumpelfunk.core.store.KumpelfunkStore
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import de.kumpelfunk.core.store.StoredMessage
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import net.zetetic.database.sqlcipher.SQLiteDatabase
import de.kumpelfunk.core.store.title

/** [username] ist der Chat, bei Gruppen also deren Kennung. Angezeigt wird [title]. */
data class ChatPreview(
    val username: String, val verified: Boolean, val last: StoredMessage?, val unread: Int, val title: String = username,
    /** Siehe [mayShowStatus]. Bei Gruppen nie. */
    val showsStatus: Boolean = false,
    /** Siehe [RecentChat]. Im geöffneten versteckten Bereich nie. */
    val concealed: Boolean = false,
) {
    val isGroup get() = Group.idOf(username) != null
}

/** Ein Treffer der Suche. Mit [concealed] zeigt er nur, in welcher Gruppe er steht. */
data class Hit(val message: StoredMessage, val concealed: Boolean)

/** Alle Daten der App in einer mit SQLCipher verschlüsselten Datei. */
class SqlKumpelfunkStore(
    file: File, key: ByteArray,
    /** Dieselbe Uhr, nach der auch gelöscht wird. */
    private val now: () -> Long = System::currentTimeMillis,
) : KumpelfunkStore(), AutoCloseable {
    private val db: SQLiteDatabase
    private val changes = MutableStateFlow(0L)

    /** Zählt abgeschlossene Änderungen an den Nachrichten, danach richtet sich die Suche. */
    private val messageChanges = AtomicLong()
    // Je Thread wie die Transaktion selbst, sonst zählte ein fremder Thread sie schon vor ihrem Abschluss.
    private val wroteMessages = ThreadLocal<Boolean>()

    init {
        System.loadLibrary("sqlcipher")
        // Fertiger 256-Bit-Schlüssel in SQLCipher-Schreibweise, daher keine langsame Passwort-Ableitung.
        val raw = "x'" + key.joinToString("") { "%02x".format(it) } + "'"
        db = SQLiteDatabase.openOrCreateDatabase(file, raw.toByteArray(), null, null, null)
        try {
            db.rawQuery("PRAGMA secure_delete = ON").use { it.moveToFirst() }
            transaction { migrate() }
        } catch (e: Exception) {
            db.close()
            throw e
        }
    }

    override fun close() = db.close()

    /** Jede Version baut auf der vorigen auf, auch bei einer neuen Datenbank. */
    private fun migrate() {
        val version = query("PRAGMA user_version") { it.getInt(0) }.single()
        if (version < 1) for (sql in VERSION_1) db.execSQL(sql)
        if (version < 2) for (sql in VERSION_2) db.execSQL(sql)
        if (version < 3) for (sql in VERSION_3) db.execSQL(sql)
        if (version < 4) for (sql in VERSION_4) db.execSQL(sql)
        if (version < 5) for (sql in VERSION_5) db.execSQL(sql)
        if (version < 6) for (sql in VERSION_6) db.execSQL(sql)
        if (version < 7) for (sql in VERSION_7) db.execSQL(sql)
        if (version < 8) for (sql in VERSION_8) db.execSQL(sql)
        if (version < 9) for (sql in VERSION_9) db.execSQL(sql)
        if (version < 10) for (sql in VERSION_10) db.execSQL(sql)
        if (version < 11) for (sql in VERSION_11) db.execSQL(sql)
        if (version < 12) for (sql in VERSION_12) db.execSQL(sql)
        if (version < 13) for (sql in VERSION_13) db.execSQL(sql)
        if (version < 13) db.execSQL("PRAGMA user_version = 13")
    }

    override fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        val result = try {
            block().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
        notifyChanged()
        return result
    }

    private fun notifyChanged() {
        if (db.inTransaction()) return
        if (wroteMessages.get() == true) {
            wroteMessages.remove()
            messageChanges.incrementAndGet()
        }
        changes.update { it + 1 }
    }

    private fun execute(sql: String, vararg args: Any?): Int {
        val count = db.compileStatement(sql).use { statement ->
            args.forEachIndexed { index, value ->
                when (value) {
                    null -> statement.bindNull(index + 1)
                    is ByteArray -> statement.bindBlob(index + 1, value)
                    is Boolean -> statement.bindLong(index + 1, if (value) 1 else 0)
                    is Number -> statement.bindLong(index + 1, value.toLong())
                    else -> statement.bindString(index + 1, value.toString())
                }
            }
            statement.executeUpdateDelete()
        }
        if (count > 0 && WRITES_MESSAGES.containsMatchIn(sql)) wroteMessages.set(true)
        notifyChanged()
        return count
    }

    private fun <T> query(sql: String, vararg args: String, read: (Cursor) -> T): List<T> =
        db.rawQuery(sql, args).use { cursor -> buildList { while (cursor.moveToNext()) add(read(cursor)) } }

    // --- Schlüssel ---

    override fun get(kind: Kind, key: String): ByteArray? =
        query("SELECT value FROM key_values WHERE kind = ? AND name = ?", kind.name, key) { it.getBlob(0) ?: ByteArray(0) }
            .singleOrNull()

    override fun put(kind: Kind, key: String, value: ByteArray) {
        execute("INSERT OR REPLACE INTO key_values (kind, name, value) VALUES (?, ?, ?)", kind.name, key, value)
    }

    override fun remove(kind: Kind, key: String) {
        execute("DELETE FROM key_values WHERE kind = ? AND name = ?", kind.name, key)
    }

    override fun all(kind: Kind): Map<String, ByteArray> =
        query("SELECT name, value FROM key_values WHERE kind = ?", kind.name) {
            it.getString(0) to (it.getBlob(1) ?: ByteArray(0))
        }.toMap()

    // --- Kontakte ---

    override fun contact(username: String): Contact? =
        query("SELECT $CONTACT FROM contacts WHERE username = ?", username, read = ::readContact).singleOrNull()

    override fun saveContact(contact: Contact) {
        execute(
            "INSERT OR REPLACE INTO contacts ($CONTACT) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            contact.username, contact.accountId, contact.identityKey, contact.verified, contact.pendingIdentityKey,
            contact.blocked, contact.timer, contact.listed, contact.hasPicture, contact.nickname, contact.hidden,
            contact.name, contact.request, contact.knowsName, contact.interests.joinToString("\n"), contact.knowsInterests, contact.addedAt,
        )
    }

    private fun readContact(row: Cursor) = Contact(
        row.getString(0), row.getString(1), row.getBlob(2), row.getInt(3) == 1, row.getBlob(4), row.getInt(5) == 1,
        if (row.isNull(6)) null else row.getInt(6), row.getInt(7) == 1, row.getInt(8) == 1, row.getString(9), row.getInt(10) == 1,
        row.getString(11), row.getInt(12) == 1, row.getInt(13) == 1,
        row.getString(14).split('\n').filter { it.isNotEmpty() }, row.getInt(15) == 1, if (row.isNull(16)) null else row.getLong(16),
    )

    // --- Status ---

    override fun statusKeys(username: String): StatusKeys? =
        query("SELECT $STATUS FROM status_keys WHERE username = ?", username, read = ::readStatus).singleOrNull()

    override fun allStatusKeys(): List<StatusKeys> = query("SELECT $STATUS FROM status_keys ORDER BY username", read = ::readStatus)

    override fun statusNames(): List<String> = query("SELECT username FROM status_keys ORDER BY username") { it.getString(0) }

    override fun saveStatusKeys(keys: StatusKeys) {
        execute(
            "INSERT OR REPLACE INTO status_keys ($STATUS) VALUES (?, ?, ?, ?, ?, ?)",
            keys.username, keys.own, keys.ownNumber, keys.theirs, keys.theirNumber, keys.dropAccount,
        )
    }

    override fun deleteStatusKeys(username: String) {
        execute("DELETE FROM status_keys WHERE username = ?", username)
    }

    private fun readStatus(row: Cursor) =
        StatusKeys(row.getString(0), row.getBlob(1), row.getLong(2), row.getBlob(3), row.getLong(4), row.getString(5))

    // --- Nachrichten ---

    override fun saveMessage(message: StoredMessage) = transaction {
        val content = message.content?.encode()
        val changed = execute(
            """UPDATE messages SET content = ?, state = ?, time = ?, read = ?, expires_at = ?, unsettled = ?
                WHERE chat = ? AND outgoing = ? AND id = ?""",
            content, message.state.name, message.timestamp, message.read, message.expiresAt,
            message.unsettled, message.chat, message.outgoing, message.id,
        )
        if (changed == 0) {
            execute(
                "INSERT INTO messages ($MESSAGE, target) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                message.id, message.chat, message.outgoing, content, message.state.name, message.timestamp, message.read,
                message.expiresAt, message.sender, message.unsettled, (message.content as? Content.Reaction)?.target,
            )
        }
    }

    override fun setState(id: String, state: MessageState) {
        execute("UPDATE messages SET state = ? WHERE outgoing = 1 AND id = ?", state.name, id)
    }

    override fun hasIncoming(from: String, id: String): Boolean =
        query("SELECT 1 FROM messages WHERE chat = ? AND outgoing = 0 AND id = ?", from, id) { true }.isNotEmpty()

    override fun hasOutgoing(chat: String): Boolean =
        query("SELECT 1 FROM messages WHERE chat = ? AND outgoing = 1 LIMIT 1", chat) { true }.isNotEmpty()

    override fun hasContacted(chat: String): Boolean =
        query("SELECT 1 FROM messages WHERE chat = ? AND outgoing = 1 AND ($IS_CONTACT) LIMIT 1", chat) { true }.isNotEmpty()

    override fun messages(chat: String): List<StoredMessage> =
        query("SELECT $MESSAGE FROM messages WHERE chat = ? AND target IS NULL ORDER BY seq", chat, read = ::readMessage)

    override fun reactions(chat: String): List<StoredMessage> =
        query("SELECT $MESSAGE FROM messages WHERE chat = ? AND target IS NOT NULL ORDER BY seq", chat, read = ::readMessage)

    override fun outgoing(id: String): StoredMessage? =
        query("SELECT $MESSAGE FROM messages WHERE outgoing = 1 AND id = ?", id, read = ::readMessage).singleOrNull()

    private fun readMessage(row: Cursor) = StoredMessage(
        row.getString(0), row.getString(1), row.getInt(2) == 1, row.getBlob(3)?.let(Content::decode),
        MessageState.valueOf(row.getString(4)), row.getLong(5), row.getInt(6) == 1,
        if (row.isNull(7)) null else row.getLong(7), row.getString(8), row.getInt(9) == 1,
    )

    override fun deleteMessages(chat: String) = transaction {
        execute("DELETE FROM outbox WHERE chat = ? AND message_id NOT IN (SELECT envelope_id FROM deliveries)", chat)
        execute("DELETE FROM outbox WHERE message_id IN (SELECT envelope_id FROM deliveries WHERE chat = ?)", chat)
        execute("DELETE FROM deliveries WHERE chat = ?", chat)
        execute("DELETE FROM messages WHERE chat = ?", chat)
        Unit
    }

    override fun deleteMessage(message: StoredMessage) = transaction {
        strip(message)
        execute(
            "DELETE FROM messages WHERE chat = ? AND outgoing = ? AND id = ?", message.chat, message.outgoing, message.id,
        )
        Unit
    }

    override fun strip(message: StoredMessage) = transaction {
        // Was in einer Gruppe noch an einzelne Mitglieder unterwegs ist, auch von den Reaktionen darauf.
        val own = """SELECT envelope_id FROM deliveries WHERE chat = ? AND message_id IN
            (SELECT id FROM messages WHERE chat = ? AND outgoing = 1 AND (target = ? OR id = ? AND outgoing = ?))"""
        val values = arrayOf<Any?>(message.chat, message.chat, message.id, message.id, message.outgoing)
        execute("DELETE FROM outbox WHERE message_id IN ($own)", *values)
        execute("DELETE FROM deliveries WHERE envelope_id IN ($own)", *values)
        execute(
            "DELETE FROM outbox WHERE message_id IN (SELECT id FROM messages WHERE chat = ? AND outgoing = 1 AND target = ?)",
            message.chat, message.id,
        )
        execute("DELETE FROM messages WHERE chat = ? AND target = ?", message.chat, message.id)
        // Im Einzelchat trägt der Eintrag im Postausgang die Kennung der Nachricht selbst.
        if (message.outgoing) execute("DELETE FROM outbox WHERE message_id = ?", message.id)
        Unit
    }

    override fun forEachMessage(visit: (chat: String, outgoing: Boolean, id: String) -> Unit) {
        query("SELECT chat, outgoing, id FROM messages") { visit(it.getString(0), it.getInt(1) == 1, it.getString(2)) }
    }

    override fun expired(now: Long): List<StoredMessage> =
        query("SELECT $MESSAGE FROM messages WHERE expires_at <= CAST(? AS INTEGER)", now.toString(), read = ::readMessage)

    override fun wipe() = transaction {
        for (table in listOf("outbox", "messages", "contacts", "key_values", "chat_groups", "deliveries", "seen", "pictures", "group_peers", "status_keys", "moments")) execute("DELETE FROM $table")
    }

    // --- Momente ---

    override fun moment(owner: String, id: String): StoredMoment? =
        query("SELECT $MOMENT FROM moments WHERE owner = ? AND id = ?", owner, id, read = ::readMoment).singleOrNull()

    override fun moments(): List<StoredMoment> = query("SELECT $MOMENT FROM moments ORDER BY expires_at, rowid", read = ::readMoment)

    override fun saveMoment(moment: StoredMoment) {
        execute(
            """INSERT INTO moments ($MOMENT) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (owner, id) DO UPDATE SET
                content = excluded.content, received_at = excluded.received_at, expires_at = excluded.expires_at, seen = excluded.seen,
                state = excluded.state, recipients = excluded.recipients, seen_by = excluded.seen_by""",
            moment.owner, moment.id, Content.Reaction("", null, moment = moment.content).encode(), moment.receivedAt, moment.expiresAt,
            moment.seen, moment.state.name, moment.recipients.joinToString(" "), moment.seenBy.joinToString(" "),
        )
    }

    override fun deleteMoment(owner: String, id: String) {
        execute("DELETE FROM moments WHERE owner = ? AND id = ?", owner, id)
    }

    private fun readMoment(row: Cursor) = StoredMoment(
        row.getString(0), row.getString(1), checkNotNull((Content.decode(row.getBlob(2)) as Content.Reaction).moment), row.getLong(3), row.getLong(4),
        row.getInt(5) == 1, MomentState.valueOf(row.getString(6)), names(row.getString(7)), names(row.getString(8)).toSet(),
    )

    private fun names(text: String) = text.split(' ').filter { it.isNotEmpty() }

    // --- Profilbilder ---

    override fun contacts(): List<Contact> = query("SELECT $CONTACT FROM contacts ORDER BY username", read = ::readContact)

    override fun picture(username: String): ByteArray? =
        query("SELECT jpeg FROM pictures WHERE username = ?", username) { it.getBlob(0) }.singleOrNull()

    override fun savePicture(username: String, jpeg: ByteArray?) {
        if (jpeg == null) execute("DELETE FROM pictures WHERE username = ?", username)
        // Die neue Nummer zeigt der Oberfläche, dass es ein anderes Bild ist.
        else transaction {
            val next = query("SELECT COALESCE(MAX(version), 0) + 1 FROM pictures") { it.getLong(0) }.single()
            execute("INSERT OR REPLACE INTO pictures (username, jpeg, version) VALUES (?, ?, ?)", username, jpeg, maxOf(next, System.currentTimeMillis()))
        }
    }

    /** Ohne Bilder von Unbekannten, die noch nicht angenommen sind. */
    fun observePictures(): Flow<Map<String, Long>> = changes
        .map { query("SELECT username, version FROM pictures WHERE username NOT IN (SELECT username FROM contacts WHERE request = 1)") { it.getString(0) to it.getLong(1) }.toMap() }
        .distinctUntilChanged().flowOn(Dispatchers.IO)

    // --- Gruppen ---

    override fun group(id: String): Group? =
        query("SELECT $GROUP FROM chat_groups WHERE id = ?", id, read = ::readGroup).singleOrNull()

    override fun groups(): List<Group> = query("SELECT $GROUP FROM chat_groups ORDER BY name", read = ::readGroup)

    override fun saveGroup(group: Group) {
        execute(
            "INSERT OR REPLACE INTO chat_groups ($GROUP) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            group.id, group.name, group.members.joinToString(","), group.admin, group.revision, group.timer, group.status.name,
            group.muted, group.hidden, marks(group.keys),
        )
    }

    private fun readGroup(row: Cursor) = Group(
        row.getString(0), row.getString(1), row.getString(2).split(",").filter { it.isNotEmpty() }, row.getString(3), row.getInt(4),
        if (row.isNull(5)) null else row.getInt(5), GroupStatus.valueOf(row.getString(6)), row.getInt(7) == 1, row.getInt(8) == 1,
        marks(row.getString(9)),
    )

    private fun marks(keys: Map<String, String>) = Json.encodeToString(MARKS, keys)
    private fun marks(text: String) = if (text.isEmpty()) emptyMap() else Json.decodeFromString(MARKS, text)

    override fun deleteGroup(id: String) = transaction {
        for ((table, column) in listOf("chat_groups" to "id", "group_peers" to "group_id")) execute("DELETE FROM $table WHERE $column = ?", id)
    }

    override fun groupPeer(group: String, member: String): GroupPeer? =
        query("SELECT $PEER FROM group_peers WHERE group_id = ? AND member = ?", group, member, read = ::readPeer).singleOrNull()

    override fun groupPeers(group: String): List<GroupPeer> =
        query("SELECT $PEER FROM group_peers WHERE group_id = ? ORDER BY member", group, read = ::readPeer)

    override fun saveGroupPeer(peer: GroupPeer) {
        execute(
            "INSERT OR REPLACE INTO group_peers ($PEER) VALUES (?, ?, ?, ?, ?, ?)",
            peer.group, peer.member, peer.report?.let(::marks), peer.told, peer.toldAt, peer.dismissed,
        )
    }

    private fun readPeer(row: Cursor) = GroupPeer(
        row.getString(0), row.getString(1), row.getString(2)?.let(::marks), row.getString(3), row.getLong(4), row.getString(5),
    )

    override fun delivery(envelopeId: String): Delivery? =
        query("SELECT $DELIVERY FROM deliveries WHERE envelope_id = ?", envelopeId, read = ::readDelivery).singleOrNull()

    override fun deliveries(chat: String, messageId: String): List<Delivery> =
        query("SELECT $DELIVERY FROM deliveries WHERE chat = ? AND message_id = ?", chat, messageId, read = ::readDelivery)

    override fun saveDelivery(delivery: Delivery) {
        execute(
            "INSERT OR REPLACE INTO deliveries ($DELIVERY) VALUES (?, ?, ?, ?, ?)",
            delivery.envelopeId, delivery.chat, delivery.messageId, delivery.member, delivery.state.name,
        )
    }

    private fun readDelivery(row: Cursor) =
        Delivery(row.getString(0), row.getString(1), row.getString(2), row.getString(3), MessageState.valueOf(row.getString(4)))

    override fun wasSeen(from: String, envelopeId: String): Boolean =
        query("SELECT 1 FROM seen WHERE sender = ? AND id = ?", from, envelopeId) { true }.isNotEmpty()

    override fun markSeen(from: String, envelopeId: String, now: Long) {
        execute("INSERT OR REPLACE INTO seen (sender, id, time) VALUES (?, ?, ?)", from, envelopeId, now)
    }

    override fun forgetSeen(before: Long) { execute("DELETE FROM seen WHERE time < ?", before) }

    // --- Postausgang ---

    override fun outbox(): List<OutboxItem> =
        query("SELECT message_id, chat, type, body FROM outbox ORDER BY seq", read = ::readOutbox)

    override fun outbox(messageId: String): OutboxItem? =
        query("SELECT message_id, chat, type, body FROM outbox WHERE message_id = ?", messageId, read = ::readOutbox).singleOrNull()

    private fun readOutbox(row: Cursor) =
        OutboxItem(row.getString(0), row.getString(1), row.getBlob(3)?.let { Ciphertext(row.getInt(2), it) })

    override fun putOutbox(item: OutboxItem) = transaction {
        val type = item.ciphertext?.type
        val body = item.ciphertext?.body
        if (execute("UPDATE outbox SET type = ?, body = ? WHERE message_id = ?", type, body, item.messageId) == 0) {
            execute("INSERT INTO outbox (message_id, chat, type, body) VALUES (?, ?, ?, ?)", item.messageId, item.chat, type, body)
        }
    }

    override fun removeOutbox(messageId: String) {
        execute("DELETE FROM outbox WHERE message_id = ?", messageId)
    }

    // --- Für die Oberfläche ---

    /** Neueste Unterhaltung zuerst, Kontakte ohne Nachrichten am Ende. Entweder nur sichtbare oder nur versteckte. */
    fun observeChats(hidden: Boolean = false): Flow<List<ChatPreview>> = changes.map { chats(hidden) }.flowOn(Dispatchers.IO)

    /** Für die Startseite. Wer dort erscheinen darf, sagt [homeNow]. */
    fun observeHome(): Flow<HomeNow> = changes.map {
        val people = query("SELECT $CONTACT FROM contacts", read = ::readContact).sortedBy { it.title.lowercase() }
        val exchanged = query("SELECT chat, max(seq) FROM messages WHERE ($IS_CONTACT) AND $NOT_OVER GROUP BY chat", now().toString()) { it.getString(0) to it.getLong(1) }.toMap()
        homeNow(people, chats(hidden = false), exchanged, now())
    }.flowOn(Dispatchers.IO)

    /** Zählt nur neu, wenn sich Nachrichten oder Anfragen geändert haben. Von einer offenen Anfrage ist nichts zu sehen. */
    fun observeContactStats(chat: String): Flow<ContactStats> = searchRuns(changes, { Triple(messageChanges.get(), requestNames(), contact(chat)?.timer) }) {
        val entries = if (contact(chat)?.request == true) emptyList() else query(
            "SELECT substr(content, 1, $EXCHANGE_START), time FROM messages WHERE chat = ? AND target IS NULL AND ($IS_CONTACT) AND $NOT_OVER", chat, now().toString(),
        ) { row -> exchangeOf(row.getBlob(0).decodeToString())?.let { it to row.getLong(1) } }.filterNotNull()
        val vanishing = contact(chat)?.timer != null ||
            query(
                // Die Frist für Ungeöffnetes ist kein Selbstlöschen.
                "SELECT 1 FROM messages WHERE chat = ? AND expires_at IS NOT NULL AND (substr(content, 1, 11) IS NOT CAST('{\"t\":\"once\"' AS BLOB) OR instr(content, CAST('\"expiresAfter\":' AS BLOB)) > 0) LIMIT 1",
                chat,
            ) { true }.isNotEmpty()
        contactStats(entries, now(), ZoneId.systemDefault(), vanishing)
    }.flowOn(Dispatchers.IO)

    /** Alle Treffen mit ihren Antworten. Was davon wo zu sehen ist, sagen [calendarNow] und [newsNow]. */
    fun meetings(): MeetingData {
        fun rows(field: String, more: String) = query(
            "SELECT $MESSAGE FROM messages WHERE $more AND instr(content, CAST('\"$field\":{' AS BLOB)) > 0 AND substr(chat, 1, 1) NOT IN ('?', '!') AND $NOT_OVER ORDER BY seq",
            now().toString(), read = ::readMessage,
        )
        return MeetingData(query("SELECT $CONTACT FROM contacts", read = ::readContact), groups(), rows("meeting", "target IS NULL"), rows("answer", "target IS NOT NULL"))
    }

    fun observeMeetings(): Flow<MeetingData> = searchRuns(changes, {
        // Wer versteckt, blockiert oder umbenannt ist, muss sofort wirken.
        val people = query("SELECT username, listed, request, blocked, hidden, COALESCE(nickname, name) FROM contacts") { row -> List(6) { row.getString(it) } }
        Triple(messageChanges.get(), people, groups().map { listOf(it.id, it.name, it.members, it.status, it.hidden) })
    }) { meetings() }.flowOn(Dispatchers.IO)

    /** Verpasste Anrufe seit [since], neueste zuerst. */
    fun missedCalls(since: Long): List<StoredMessage> = query(
        "SELECT $MESSAGE FROM messages WHERE outgoing = 0 AND target IS NULL AND time > CAST(? AS INTEGER) AND substr(content, 1, 17) = CAST('{\"t\":\"callNotice\"' AS BLOB) AND $NOT_OVER ORDER BY seq DESC",
        since.toString(), now().toString(), read = ::readMessage,
    ).filter { (it.content as? Content.CallNotice)?.reason == EndReason.MISSED }

    fun observeContacts(): Flow<List<Contact>> = changes
        .map { query("SELECT $CONTACT FROM contacts WHERE listed = 1 AND hidden = 0 AND request = 0", read = ::readContact).sortedBy { it.title.lowercase() } }.flowOn(Dispatchers.IO)

    /** Wer sich gemeldet hat und noch auf eine Antwort wartet. */
    fun observeRequests(): Flow<List<Contact>> = changes
        .map { query("SELECT $CONTACT FROM contacts WHERE request = 1 AND blocked = 0 ORDER BY rowid", read = ::readContact) }.flowOn(Dispatchers.IO)

    /** Was statt der Kennung zu zeigen ist, auch für einen selbst. */
    fun observeNames(): Flow<Map<String, String>> = changes
        .map {
            val names = query("SELECT username, COALESCE(nickname, name) FROM contacts WHERE COALESCE(nickname, name) IS NOT NULL") {
                it.getString(0) to it.getString(1)
            }.toMap()
            username()?.let { names + (it to displayName()!!) } ?: names
        }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun observeDisplayName(): Flow<String?> = changes.map { displayName() }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun observeHidden(): Flow<Set<String>> = changes.map { hidden() }.distinctUntilChanged().flowOn(Dispatchers.IO)

    private fun hidden(): Set<String> =
        (query("SELECT username FROM contacts WHERE hidden = 1") { it.getString(0) } + groups().filter { it.hidden }.map { it.chat }).toSet()

    fun observeGroups(): Flow<List<Group>> = changes.map { groups() }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun observeInterests(): Flow<List<String>> = changes.map { interests() }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun observeStatusSharing(): Flow<Boolean> = changes.map { statusSharing() }.distinctUntilChanged().flowOn(Dispatchers.IO)

    /** Nur was gerade zu sehen sein darf, ohne Ausgeblendete. */
    fun observeMoments(): Flow<MomentsNow> = observe { visibleMoments(now()) }

    /** Ebenso für Clips. */
    fun observeClips(): Flow<MomentsNow> = observe { visibleClips(now()) }

    private fun observe(read: () -> List<StoredMoment>): Flow<MomentsNow> = changes.map {
        val me = username()
        val muted = mutedMoments()
        val (own, others) = read().partition { it.owner == me }
        MomentsNow(own, others.filter { it.owner !in muted })
    }.distinctUntilChangedBy { it.key }.flowOn(Dispatchers.IO)

    fun observeMutedMoments(): Flow<Set<String>> = changes.map { mutedMoments() }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun observeMomentReceipts(): Flow<Boolean> = changes.map { momentReceipts() }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun observeBackupCode(): Flow<String?> = changes.map { backupCode() }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun observeGroup(id: String?): Flow<Group?> = changes.map { id?.let(::group) }.flowOn(Dispatchers.IO)

    /** Was das Handy über die anderen Mitglieder weiß, auch über solche, die keine Kontakte sind. */
    fun observeMembers(id: String?): Flow<List<Contact>> =
        changes.map { id?.let(::group)?.members.orEmpty().mapNotNull(::contact) }.flowOn(Dispatchers.IO)

    /** Textnachrichten und Umfragen mit [text], neueste zuerst, ohne Abgelaufenes und versteckte Chats. Sucht nur auf dem Handy und nimmt jedes Zeichen wörtlich. */
    fun search(text: String): List<StoredMessage> =
        if (text.isBlank()) emptyList()
        else (hidden() + requestNames()).let { hidden -> query("SELECT $MESSAGE FROM messages WHERE content IS NOT NULL AND substr(chat, 1, 1) NOT IN ('?', '!') AND $NOT_OVER ORDER BY seq DESC", now().toString(), read = ::readMessage)
            .filter { it.chat !in hidden && (it.content as? Content.Text)?.let(::readable)?.contains(text.trim(), ignoreCase = true) == true }
            .take(SEARCH_LIMIT) }

    /** Bei einer Umfrage nicht das, was nur ältere Versionen lesen. Ein Sticker ist ein Bild, den findet die Suche nicht. */
    private fun readable(content: Content.Text) =
        content.poll?.let { (listOf(it.question) + it.options).joinToString("\n") } ?: if (stickerOf(content) != null) "" else content.text

    /** Die zuletzt gesendeten Sticker. Was versteckt ist oder sich selbst löscht, verrät sich hier nicht. Deshalb gibt es auch keine eigene Liste davon. */
    fun observeRecentStickers(): Flow<List<Sticker>> = searchRuns(changes, { messageChanges.get() to hidden() }) {
        val hidden = hidden()
        query(
            "SELECT chat, content FROM messages WHERE outgoing = 1 AND expires_at IS NULL AND target IS NULL AND content IS NOT NULL " +
                "AND instr(CAST(content AS TEXT), '\"sticker\":\"') > 0 ORDER BY seq DESC LIMIT $STICKER_ROWS",
        ) { it.getString(0) to it.getBlob(1) }.asSequence().filter { it.first !in hidden }
            .mapNotNull { (Content.decode(it.second) as? Content.Text)?.takeIf { text -> text.expiresAfter == null }?.let(::stickerOf) }
            .distinct().take(RECENT_STICKERS).toList()
    }.flowOn(Dispatchers.IO)

    /** Wer in sichtbaren Gruppen nicht auffallen darf. */
    private fun shy(): Set<String> = query("SELECT username FROM contacts WHERE hidden = 1 OR blocked = 1") { it.getString(0) }.toSet()

    private fun requestNames(): Set<String> = query("SELECT username FROM contacts WHERE request = 1") { it.getString(0) }.toSet()

    /**
     * Sucht neu, wenn sich Nachrichten, versteckte Chats oder Anfragen geändert haben, damit Gelöschtes, Abgelaufenes
     * und Verstecktes nicht in den Treffern stehen bleibt. Siehe [searchRuns].
     */
    fun observeHits(text: String): Flow<List<Hit>> =
        searchRuns(changes, { Triple(messageChanges.get(), hidden() to shy(), requestNames()) }) {
            val shy = shy()
            search(text).map { Hit(it, Group.idOf(it.chat) != null && it.concerns { name -> name in shy }) }
        }.flowOn(Dispatchers.IO)

    /** Von einer offenen Anfrage ist nichts zu sehen. */
    fun observeMessages(chat: String): Flow<List<StoredMessage>> =
        changes.map { if (contact(chat)?.request == true) emptyList() else visibleMessages(chat, now()) }.flowOn(Dispatchers.IO)

    fun observeReactions(chat: String): Flow<List<StoredMessage>> =
        changes.map { if (contact(chat)?.request == true) emptyList() else visibleReactions(chat, now()) }.flowOn(Dispatchers.IO)

    /** Ob es diese Nachricht noch gibt und ihre Zeit nicht um ist. */
    fun observePresent(message: StoredMessage): Flow<Boolean> = changes.map {
        query(
            "SELECT 1 FROM messages WHERE chat = ? AND outgoing = CAST(? AS INTEGER) AND id = ? AND $NOT_OVER",
            message.chat, if (message.outgoing) "1" else "0", message.id, now().toString(),
        ) { true }.isNotEmpty()
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun observeContact(username: String): Flow<Contact?> = changes.map { contact(username) }.flowOn(Dispatchers.IO)

    fun observeAccount(): Flow<String?> = changes.map { username() }.flowOn(Dispatchers.IO)

    /** Wann als Nächstes eine Nachricht oder ein Moment zu löschen ist. */
    fun observeNextExpiry(): Flow<Long?> = changes.map { nextExpiry() }.distinctUntilChanged().flowOn(Dispatchers.IO)

    private fun nextExpiry(): Long? =
        query("SELECT min(next) FROM (SELECT min(expires_at) AS next FROM messages UNION ALL SELECT min(expires_at) FROM moments)") { if (it.isNull(0)) null else it.getLong(0) }.single()

    private fun chats(hidden: Boolean): List<ChatPreview> {
        // Das Handy kann über eine Frist geschlafen haben, dann ist noch nichts gelöscht.
        val now = now().toString()
        val last = query(
            "SELECT $MESSAGE FROM messages WHERE seq IN (SELECT max(seq) FROM messages WHERE target IS NULL AND $NOT_OVER GROUP BY chat)",
            now, read = ::readMessage,
        ).associateBy { it.chat }
        val unread = query("SELECT chat, count(*) FROM messages WHERE read = 0 AND target IS NULL AND $NOT_OVER GROUP BY chat", now) {
            it.getString(0) to it.getInt(1)
        }.toMap()
        val people = query("SELECT $CONTACT FROM contacts WHERE listed = 1 AND request = 0 ORDER BY username", read = ::readContact).filter { it.hidden == hidden }
            .map { ChatPreview(it.username, it.verified, last[it.username], unread[it.username] ?: 0, it.title, mayShowStatus(it)) }
        val shy = if (hidden) emptySet() else shy()
        val groups = groups().filter { it.hidden == hidden }.map { group ->
            val newest = last[group.chat]
            ChatPreview(group.chat, false, newest, unread[group.chat] ?: 0, group.name, concealed = newest?.concerns { it in shy } == true)
        }
        return (people + groups)
            .sortedByDescending { it.last?.timestamp ?: Long.MIN_VALUE }
    }

    private companion object {
        const val SEARCH_LIMIT = 100

        /** Weiter zurück sucht „Zuletzt“ nicht. */
        const val STICKER_ROWS = 500

        /** Wie [StoredMessage.isOver], nur umgekehrt. Braucht die Uhrzeit als Wert. */
        const val NOT_OVER = "(expires_at IS NULL OR expires_at > CAST(? AS INTEGER))"
        val WRITES_MESSAGES = Regex("\\b(INTO|UPDATE|FROM) messages\\b")
        const val CONTACT = "username, account_id, identity_key, verified, pending_identity_key, blocked, timer, listed, has_picture, nickname, hidden, name, request, knows_name, interests, knows_interests, added_at"
        /** Liest nur den Anfang, denn ein Video bringt sein Vorschaubild mit. */
        val IS_CONTACT = Content.CONTACT_STARTS.joinToString(" OR ") { "substr(content, 1, ${it.length}) = CAST('$it' AS BLOB)" }
        const val MESSAGE = "id, chat, outgoing, content, state, time, read, expires_at, sender, unsettled"
        const val GROUP = "id, name, members, admin, revision, timer, status, muted, hidden, key_marks"
        const val PEER = "group_id, member, report, told, told_at, dismissed"
        val MARKS = MapSerializer(String.serializer(), String.serializer())
        const val DELIVERY = "envelope_id, chat, message_id, member, state"
        const val STATUS = "username, own, own_number, theirs, their_number, drop_account"
        val VERSION_1 = listOf(
            "CREATE TABLE IF NOT EXISTS key_values (kind TEXT, name TEXT, value BLOB NOT NULL, PRIMARY KEY (kind, name))",
            """CREATE TABLE IF NOT EXISTS contacts (username TEXT PRIMARY KEY, account_id TEXT, identity_key BLOB,
                verified INTEGER NOT NULL, pending_identity_key BLOB, blocked INTEGER NOT NULL)""",
            """CREATE TABLE IF NOT EXISTS messages (seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL,
                chat TEXT NOT NULL, outgoing INTEGER NOT NULL, content BLOB, state TEXT NOT NULL,
                time INTEGER NOT NULL, read INTEGER NOT NULL, UNIQUE (chat, outgoing, id))""",
            "CREATE INDEX IF NOT EXISTS messages_outgoing ON messages (id) WHERE outgoing = 1",
            """CREATE TABLE IF NOT EXISTS outbox (seq INTEGER PRIMARY KEY AUTOINCREMENT, message_id TEXT NOT NULL UNIQUE,
                chat TEXT NOT NULL, type INTEGER, body BLOB)""",
        )
        val VERSION_2 = listOf(
            "ALTER TABLE contacts ADD COLUMN timer INTEGER",
            "ALTER TABLE messages ADD COLUMN expires_at INTEGER",
            "CREATE INDEX messages_expiry ON messages (expires_at) WHERE expires_at IS NOT NULL",
        )
        val VERSION_4 = listOf(
            "ALTER TABLE contacts ADD COLUMN listed INTEGER NOT NULL DEFAULT 1",
            "ALTER TABLE messages ADD COLUMN sender TEXT",
            """CREATE TABLE chat_groups (id TEXT PRIMARY KEY, name TEXT NOT NULL, members TEXT NOT NULL, admin TEXT NOT NULL,
                revision INTEGER NOT NULL, timer INTEGER, status TEXT NOT NULL, muted INTEGER NOT NULL)""",
            """CREATE TABLE deliveries (envelope_id TEXT PRIMARY KEY, chat TEXT NOT NULL, message_id TEXT NOT NULL,
                member TEXT NOT NULL, state TEXT NOT NULL)""",
            "CREATE INDEX deliveries_message ON deliveries (chat, message_id)",
            "CREATE TABLE seen (sender TEXT NOT NULL, id TEXT NOT NULL, time INTEGER NOT NULL, PRIMARY KEY (sender, id))",
        )
        val VERSION_5 = listOf(
            "ALTER TABLE contacts ADD COLUMN has_picture INTEGER NOT NULL DEFAULT 0",
            "CREATE TABLE pictures (username TEXT PRIMARY KEY, jpeg BLOB NOT NULL, version INTEGER NOT NULL)",
        )
        val VERSION_6 = listOf("ALTER TABLE contacts ADD COLUMN nickname TEXT")
        val VERSION_7 = listOf(
            "ALTER TABLE contacts ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE chat_groups ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0",
        )

        val VERSION_8 = listOf(
            "ALTER TABLE contacts ADD COLUMN name TEXT",
            "ALTER TABLE contacts ADD COLUMN request INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE contacts ADD COLUMN knows_name INTEGER NOT NULL DEFAULT 0",
        )

        val VERSION_9 = listOf(
            "ALTER TABLE chat_groups ADD COLUMN key_marks TEXT NOT NULL DEFAULT ''",
            """CREATE TABLE group_peers (group_id TEXT NOT NULL, member TEXT NOT NULL, report TEXT, told TEXT,
                told_at INTEGER NOT NULL, dismissed TEXT, PRIMARY KEY (group_id, member))""",
        )

        const val MOMENT = "owner, id, content, received_at, expires_at, seen, state, recipients, seen_by"
        val VERSION_12 = listOf(
            """CREATE TABLE moments (owner TEXT NOT NULL, id TEXT NOT NULL, content BLOB NOT NULL, received_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL, seen INTEGER NOT NULL, state TEXT NOT NULL, recipients TEXT NOT NULL, seen_by TEXT NOT NULL,
                PRIMARY KEY (owner, id))""",
        )
        /** Wer schon da ist, gilt nicht als neu. */
        val VERSION_13 = listOf(
            "ALTER TABLE contacts ADD COLUMN interests TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE contacts ADD COLUMN knows_interests INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE contacts ADD COLUMN added_at INTEGER",
            "UPDATE contacts SET added_at = 0 WHERE listed = 1 AND request = 0",
        )
        val VERSION_11 = listOf("ALTER TABLE messages ADD COLUMN unsettled INTEGER NOT NULL DEFAULT 0")
        val VERSION_10 = listOf(
            """CREATE TABLE status_keys (username TEXT PRIMARY KEY, own BLOB, own_number INTEGER NOT NULL, theirs BLOB,
                their_number INTEGER NOT NULL, drop_account TEXT)""",
        )

        /** Nur bei Reaktionen gesetzt. Solche Zeilen sind keine eigenen Nachrichten. */
        val VERSION_3 = listOf(
            "ALTER TABLE messages ADD COLUMN target TEXT",
            "CREATE INDEX messages_target ON messages (chat, target) WHERE target IS NOT NULL",
        )
    }
}

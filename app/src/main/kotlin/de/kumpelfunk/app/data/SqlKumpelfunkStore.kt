package de.kumpelfunk.app.data

import android.database.Cursor
import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.crypto.Ciphertext
import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.KumpelfunkStore
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.OutboxItem
import de.kumpelfunk.core.store.StoredMessage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import net.zetetic.database.sqlcipher.SQLiteDatabase

data class ChatPreview(val username: String, val verified: Boolean, val last: StoredMessage?, val unread: Int)

/** Alle Daten der App in einer mit SQLCipher verschlüsselten Datei. */
class SqlKumpelfunkStore(file: File, key: ByteArray) : KumpelfunkStore(), AutoCloseable {
    private val db: SQLiteDatabase
    private val changes = MutableStateFlow(0L)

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
        if (version < 3) db.execSQL("PRAGMA user_version = 3")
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

    private fun notifyChanged() { if (!db.inTransaction()) changes.update { it + 1 } }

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
            "INSERT OR REPLACE INTO contacts ($CONTACT) VALUES (?, ?, ?, ?, ?, ?, ?)",
            contact.username, contact.accountId, contact.identityKey, contact.verified, contact.pendingIdentityKey,
            contact.blocked, contact.timer,
        )
    }

    private fun readContact(row: Cursor) = Contact(
        row.getString(0), row.getString(1), row.getBlob(2), row.getInt(3) == 1, row.getBlob(4), row.getInt(5) == 1,
        if (row.isNull(6)) null else row.getInt(6),
    )

    // --- Nachrichten ---

    override fun saveMessage(message: StoredMessage) = transaction {
        val content = message.content?.encode()
        val changed = execute(
            """UPDATE messages SET content = ?, state = ?, time = ?, read = ?, expires_at = ?
                WHERE chat = ? AND outgoing = ? AND id = ?""",
            content, message.state.name, message.timestamp, message.read, message.expiresAt,
            message.chat, message.outgoing, message.id,
        )
        if (changed == 0) {
            execute(
                "INSERT INTO messages ($MESSAGE, target) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                message.id, message.chat, message.outgoing, content, message.state.name, message.timestamp, message.read,
                message.expiresAt, (message.content as? Content.Reaction)?.target,
            )
        }
    }

    override fun setState(id: String, state: MessageState) {
        execute("UPDATE messages SET state = ? WHERE outgoing = 1 AND id = ?", state.name, id)
    }

    override fun hasIncoming(from: String, id: String): Boolean =
        query("SELECT 1 FROM messages WHERE chat = ? AND outgoing = 0 AND id = ?", from, id) { true }.isNotEmpty()

    override fun messages(chat: String): List<StoredMessage> =
        query("SELECT $MESSAGE FROM messages WHERE chat = ? AND target IS NULL ORDER BY seq", chat, read = ::readMessage)

    override fun reactions(chat: String): List<StoredMessage> =
        query("SELECT $MESSAGE FROM messages WHERE chat = ? AND target IS NOT NULL ORDER BY seq", chat, read = ::readMessage)

    override fun outgoing(id: String): StoredMessage? =
        query("SELECT $MESSAGE FROM messages WHERE outgoing = 1 AND id = ?", id, read = ::readMessage).singleOrNull()

    private fun readMessage(row: Cursor) = StoredMessage(
        row.getString(0), row.getString(1), row.getInt(2) == 1, row.getBlob(3)?.let(Content::decode),
        MessageState.valueOf(row.getString(4)), row.getLong(5), row.getInt(6) == 1,
        if (row.isNull(7)) null else row.getLong(7),
    )

    override fun deleteMessages(chat: String) = transaction {
        execute("DELETE FROM outbox WHERE chat = ?", chat)
        execute("DELETE FROM messages WHERE chat = ?", chat)
        Unit
    }

    override fun deleteMessage(message: StoredMessage) = transaction {
        execute(
            "DELETE FROM outbox WHERE message_id IN (SELECT id FROM messages WHERE chat = ? AND outgoing = 1 AND target = ?)",
            message.chat, message.id,
        )
        execute("DELETE FROM messages WHERE chat = ? AND target = ?", message.chat, message.id)
        execute(
            "DELETE FROM messages WHERE chat = ? AND outgoing = ? AND id = ?", message.chat, message.outgoing, message.id,
        )
        Unit
    }

    override fun expired(now: Long): List<StoredMessage> =
        query("SELECT $MESSAGE FROM messages WHERE expires_at <= CAST(? AS INTEGER)", now.toString(), read = ::readMessage)

    override fun wipe() = transaction {
        for (table in listOf("outbox", "messages", "contacts", "key_values")) execute("DELETE FROM $table")
    }

    // --- Postausgang ---

    override fun outbox(): List<OutboxItem> =
        query("SELECT message_id, chat, type, body FROM outbox ORDER BY seq") { row ->
            OutboxItem(row.getString(0), row.getString(1), row.getBlob(3)?.let { Ciphertext(row.getInt(2), it) })
        }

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

    /** Neueste Unterhaltung zuerst, Kontakte ohne Nachrichten am Ende. */
    fun observeChats(): Flow<List<ChatPreview>> = changes.map { chats() }.flowOn(Dispatchers.IO)

    fun observeContacts(): Flow<List<Contact>> = changes
        .map { query("SELECT $CONTACT FROM contacts ORDER BY username", read = ::readContact) }.flowOn(Dispatchers.IO)

    /** Textnachrichten mit [text], neueste zuerst. Sucht nur auf dem Handy und nimmt jedes Zeichen wörtlich. */
    fun search(text: String): List<StoredMessage> =
        if (text.isBlank()) emptyList()
        else query("SELECT $MESSAGE FROM messages WHERE content IS NOT NULL ORDER BY seq DESC", read = ::readMessage)
            .filter { (it.content as? Content.Text)?.text?.contains(text.trim(), ignoreCase = true) == true }
            .take(SEARCH_LIMIT)

    fun observeMessages(chat: String): Flow<List<StoredMessage>> =
        changes.map { messages(chat) }.flowOn(Dispatchers.IO)

    fun observeReactions(chat: String): Flow<List<StoredMessage>> =
        changes.map { reactions(chat) }.flowOn(Dispatchers.IO)

    fun observeContact(username: String): Flow<Contact?> = changes.map { contact(username) }.flowOn(Dispatchers.IO)

    fun observeAccount(): Flow<String?> = changes.map { username() }.flowOn(Dispatchers.IO)

    /** Wann als Nächstes eine Nachricht zu löschen ist. */
    fun observeNextExpiry(): Flow<Long?> = changes.map { nextExpiry() }.distinctUntilChanged().flowOn(Dispatchers.IO)

    private fun nextExpiry(): Long? =
        query("SELECT min(expires_at) FROM messages") { if (it.isNull(0)) null else it.getLong(0) }.single()

    private fun chats(): List<ChatPreview> {
        val last = query(
            "SELECT $MESSAGE FROM messages WHERE seq IN (SELECT max(seq) FROM messages WHERE target IS NULL GROUP BY chat)", read = ::readMessage,
        ).associateBy { it.chat }
        val unread = query("SELECT chat, count(*) FROM messages WHERE read = 0 AND target IS NULL GROUP BY chat") {
            it.getString(0) to it.getInt(1)
        }.toMap()
        return query("SELECT $CONTACT FROM contacts ORDER BY username", read = ::readContact)
            .map { ChatPreview(it.username, it.verified, last[it.username], unread[it.username] ?: 0) }
            .sortedByDescending { it.last?.timestamp ?: Long.MIN_VALUE }
    }

    private companion object {
        const val SEARCH_LIMIT = 100
        const val CONTACT = "username, account_id, identity_key, verified, pending_identity_key, blocked, timer"
        const val MESSAGE = "id, chat, outgoing, content, state, time, read, expires_at"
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
        /** Nur bei Reaktionen gesetzt. Solche Zeilen sind keine eigenen Nachrichten. */
        val VERSION_3 = listOf(
            "ALTER TABLE messages ADD COLUMN target TEXT",
            "CREATE INDEX messages_target ON messages (chat, target) WHERE target IS NOT NULL",
        )
    }
}

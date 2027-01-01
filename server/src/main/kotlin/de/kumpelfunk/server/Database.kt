package de.kumpelfunk.server

import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet

/** Eine SQLite-Datei, ein Zugriff zur selben Zeit. */
class Database(file: Path) : AutoCloseable {
    private val connection: Connection = DriverManager.getConnection("jdbc:sqlite:$file")

    init {
        connection.createStatement().use { statement ->
            for (pragma in listOf("busy_timeout=5000", "journal_mode=WAL", "secure_delete=ON", "foreign_keys=ON")) {
                statement.execute("PRAGMA $pragma")
            }
            for (sql in SCHEMA) statement.execute(sql)
            // Ältere Datenbanken bekommen neue Spalten nach. Mit Vorgabe, damit auch ein zurückgespielter alter
            // Server weiter einfügen kann.
            for ((table, column) in listOf("envelopes" to "quiet", "envelopes" to "moment", "blobs" to "moment", "envelopes" to "clip", "blobs" to "clip")) {
                val columns = statement.executeQuery("PRAGMA table_info($table)").use { rows ->
                    buildList { while (rows.next()) add(rows.getString("name")) }
                }
                if (column !in columns) statement.execute("ALTER TABLE $table ADD COLUMN $column INTEGER NOT NULL DEFAULT 0")
            }
        }
    }

    @Synchronized
    fun <T> tx(block: Tx.() -> T): T {
        connection.createStatement().use { it.execute("BEGIN IMMEDIATE") }
        var done = false
        try {
            val result = Tx(connection).block()
            done = true
            return result
        } finally {
            connection.createStatement().use {
                try {
                    if (done) it.execute("COMMIT")
                } catch (e: Exception) {
                    // Sonst bliebe die Transaktion offen, und keine andere könnte mehr beginnen.
                    done = false
                    throw e
                } finally {
                    if (!done) it.execute("ROLLBACK")
                }
            }
        }
    }

    @Synchronized
    override fun close() = connection.close()

    class Tx(private val connection: Connection) {
        /** Anzahl geänderter Zeilen. */
        fun update(sql: String, vararg args: Any?): Int =
            connection.prepareStatement(sql).use { it.bind(args); it.executeUpdate() }

        fun <T> query(sql: String, vararg args: Any?, read: (ResultSet) -> T): List<T> =
            connection.prepareStatement(sql).use { statement ->
                statement.bind(args)
                statement.executeQuery().use { rows -> buildList { while (rows.next()) add(read(rows)) } }
            }

        private fun PreparedStatement.bind(args: Array<out Any?>) =
            args.forEachIndexed { index, value -> setObject(index + 1, value) }
    }

    private companion object {
        val SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS invites (hash TEXT PRIMARY KEY, expires_at INTEGER, uses_left INTEGER NOT NULL)",
            """CREATE TABLE IF NOT EXISTS accounts (
                username TEXT PRIMARY KEY, account_id TEXT NOT NULL UNIQUE, auth_key BLOB NOT NULL,
                identity_key BLOB NOT NULL, registration_id INTEGER NOT NULL,
                signed_id INTEGER NOT NULL, signed_key BLOB NOT NULL, signed_signature BLOB NOT NULL,
                kyber_id INTEGER NOT NULL, kyber_key BLOB NOT NULL, kyber_signature BLOB NOT NULL)""",
            """CREATE TABLE IF NOT EXISTS invite_days (
                username TEXT NOT NULL REFERENCES accounts(username) ON DELETE CASCADE, day INTEGER NOT NULL,
                amount INTEGER NOT NULL, PRIMARY KEY (username, day)) WITHOUT ROWID""",
            "CREATE TABLE IF NOT EXISTS free_inviters (username TEXT PRIMARY KEY REFERENCES accounts(username) ON DELETE CASCADE)",
            "CREATE TABLE IF NOT EXISTS settings (name TEXT PRIMARY KEY, value TEXT NOT NULL)",
            """CREATE TABLE IF NOT EXISTS one_time_keys (
                account_id TEXT NOT NULL REFERENCES accounts(account_id) ON DELETE CASCADE,
                id INTEGER NOT NULL, public_key BLOB NOT NULL, PRIMARY KEY (account_id, id))""",
            """CREATE TABLE IF NOT EXISTS envelopes (
                seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL,
                from_account TEXT NOT NULL, from_user TEXT NOT NULL,
                to_account TEXT NOT NULL REFERENCES accounts(account_id) ON DELETE CASCADE,
                type INTEGER NOT NULL, body BLOB NOT NULL, created_at INTEGER NOT NULL,
                quiet INTEGER NOT NULL DEFAULT 0, moment INTEGER NOT NULL DEFAULT 0, clip INTEGER NOT NULL DEFAULT 0,
                UNIQUE (from_account, id))""",
            """CREATE TABLE IF NOT EXISTS blocks (
                account_id TEXT NOT NULL REFERENCES accounts(account_id) ON DELETE CASCADE,
                blocked_account TEXT NOT NULL, PRIMARY KEY (account_id, blocked_account))""",
            """CREATE TABLE IF NOT EXISTS push_tokens (
                account_id TEXT PRIMARY KEY REFERENCES accounts(account_id) ON DELETE CASCADE, token TEXT NOT NULL)""",
            "CREATE TABLE IF NOT EXISTS retired_names (hash TEXT PRIMARY KEY)",
            "CREATE TABLE IF NOT EXISTS blobs (id TEXT PRIMARY KEY, account_id TEXT NOT NULL, size INTEGER NOT NULL, moment INTEGER NOT NULL DEFAULT 0, clip INTEGER NOT NULL DEFAULT 0)",
            "CREATE INDEX IF NOT EXISTS blobs_account ON blobs (account_id)",
            "CREATE INDEX IF NOT EXISTS envelopes_to ON envelopes (to_account, seq)",
            """CREATE TABLE IF NOT EXISTS receipts (
                seq INTEGER PRIMARY KEY AUTOINCREMENT,
                account_id TEXT NOT NULL REFERENCES accounts(account_id) ON DELETE CASCADE,
                id TEXT NOT NULL, kind TEXT NOT NULL, created_at INTEGER NOT NULL, UNIQUE (account_id, id))""",
        )
    }
}

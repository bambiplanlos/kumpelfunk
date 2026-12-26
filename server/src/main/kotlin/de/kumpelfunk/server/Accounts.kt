package de.kumpelfunk.server

import de.kumpelfunk.core.wire.InviteCode
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.OneTimeKey
import de.kumpelfunk.core.wire.RegisterRequest
import de.kumpelfunk.core.wire.RestoreRequest
import de.kumpelfunk.core.wire.SignedKey
import de.kumpelfunk.core.wire.SignedKeysUpload
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.util.Base64
import java.util.UUID

private val random = SecureRandom()

fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)
fun randomId(size: Int): String = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(size))
fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

sealed interface Registration {
    class Ok(val accountId: String) : Registration
    data object BadInvite : Registration
    data object NameTaken : Registration
}

/** [names] bildet Namen gelöschter Konten auf Prüfwerte ab, die ohne den Schlüssel des Servers niemand zuordnen kann. */
class Accounts(
    private val db: Database,
    private val clock: Clock,
    private val names: NameHash,
    /**
     * null in den Befehlen des Betreibers: Sie laufen neben dem Server und kommen an seine Zettel nicht heran.
     * Deshalb prüft er selbst gegen die Datenbank, vor dem Zustellen und mit [forgetGoneSlips].
     */
    private val slips: Slips? = null,
) {

    /** [days] null: läuft nie ab. */
    fun createInvite(uses: Int = 1, days: Int? = 7): String {
        val code = InviteCode.create()
        val expires = days?.let { clock.instant().plus(Duration.ofDays(it.toLong())).toEpochMilli() }
        db.tx { update("INSERT INTO invites VALUES (?, ?, ?)", InviteCode.hash(code), expires, uses) }
        return code
    }

    fun register(request: RegisterRequest): Registration = db.tx {
        // Wiederholung nach verlorener Antwort: gleicher Name und gleicher, sonst nirgends sichtbarer Schlüssel.
        query("SELECT account_id, auth_key FROM accounts WHERE username = ?", request.username) {
            it.getString(1) to it.getBytes(2)
        }.singleOrNull()?.let { (id, key) -> if (key.contentEquals(request.authKey)) return@tx Registration.Ok(id) }

        val hash = InviteCode.hash(request.inviteCode)
        val valid = query(
            "SELECT 1 FROM invites WHERE hash = ? AND (expires_at IS NULL OR expires_at > ?)", hash, clock.millis(),
        ) { true }
        if (valid.isEmpty()) return@tx Registration.BadInvite
        val taken = query("SELECT 1 FROM accounts WHERE username = ?", request.username) { true }
        val retired = query("SELECT 1 FROM retired_names WHERE hash = ?", names.of(request.username)) { true }
        if (taken.isNotEmpty() || retired.isNotEmpty()) return@tx Registration.NameTaken

        update("UPDATE invites SET uses_left = uses_left - 1 WHERE hash = ?", hash)
        update("DELETE FROM invites WHERE hash = ? AND uses_left <= 0", hash)
        val accountId = UUID.randomUUID().toString()
        val keys = request.keys
        update(
            "INSERT INTO accounts VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            request.username, accountId, request.authKey, keys.identityKey, keys.registrationId,
            keys.signedPreKey.id, keys.signedPreKey.publicKey, keys.signedPreKey.signature,
            keys.kyberPreKey.id, keys.kyberPreKey.publicKey, keys.kyberPreKey.signature,
        )
        insertOneTimeKeys(accountId, keys.oneTimeKeys)
        Registration.Ok(accountId)
    }

    /**
     * Zieht ein Konto auf ein neues Handy um. Mit der neuen Kontonummer verlieren alle alten Anmeldungen ihre
     * Gültigkeit, und Absender merken, dass sie eine neue Sitzung brauchen. Was noch auf das alte Handy wartet,
     * kann das neue nicht lesen, also gilt es als nicht zugestellt. null, wenn es [accountId] nicht mehr gibt, etwa
     * weil gleichzeitig ein anderer Umzug lief.
     */
    fun restore(accountId: String, request: RestoreRequest): String? = db.tx {
        if (query("SELECT 1 FROM accounts WHERE account_id = ?", accountId) { true }.isEmpty()) return@tx null
        update("PRAGMA defer_foreign_keys = ON")
        slips?.forget(accountId)
        expireEnvelopes("to_account = ?", accountId, clock.millis())
        update("DELETE FROM one_time_keys WHERE account_id = ?", accountId)
        update("DELETE FROM push_tokens WHERE account_id = ?", accountId)
        val next = UUID.randomUUID().toString()
        val keys = request.keys
        update(
            "UPDATE accounts SET account_id = ?, auth_key = ?, registration_id = ?, signed_id = ?, signed_key = ?, " +
                "signed_signature = ?, kyber_id = ?, kyber_key = ?, kyber_signature = ? WHERE account_id = ?",
            next, request.authKey, keys.registrationId, keys.signedPreKey.id, keys.signedPreKey.publicKey, keys.signedPreKey.signature,
            keys.kyberPreKey.id, keys.kyberPreKey.publicKey, keys.kyberPreKey.signature, accountId,
        )
        for ((table, column) in listOf(
            "blocks" to "account_id", "blocks" to "blocked_account", "receipts" to "account_id", "envelopes" to "from_account",
            "blobs" to "account_id",
        )) update("UPDATE $table SET $column = ? WHERE $column = ?", next, accountId)
        insertOneTimeKeys(next, keys.oneTimeKeys)
        next
    }

    fun replaceSignedKeys(accountId: String, keys: SignedKeysUpload) = db.tx {
        update(
            "UPDATE accounts SET signed_id = ?, signed_key = ?, signed_signature = ?, " +
                "kyber_id = ?, kyber_key = ?, kyber_signature = ? WHERE account_id = ?",
            keys.signedPreKey.id, keys.signedPreKey.publicKey, keys.signedPreKey.signature,
            keys.kyberPreKey.id, keys.kyberPreKey.publicKey, keys.kyberPreKey.signature, accountId,
        )
    }

    fun identityKey(accountId: String): ByteArray = db.tx {
        query("SELECT identity_key FROM accounts WHERE account_id = ?", accountId) { it.getBytes(1) }.single()
    }

    fun addOneTimeKeys(accountId: String, keys: List<OneTimeKey>) = db.tx { insertOneTimeKeys(accountId, keys) }

    private fun Database.Tx.insertOneTimeKeys(accountId: String, keys: List<OneTimeKey>) {
        val room = MAX_STORED_KEYS - countOneTimeKeys(accountId)
        for (key in keys.take(room.coerceAtLeast(0))) {
            update("INSERT OR IGNORE INTO one_time_keys VALUES (?, ?, ?)", accountId, key.id, key.publicKey)
        }
    }

    private fun Database.Tx.countOneTimeKeys(accountId: String): Int =
        query("SELECT count(*) FROM one_time_keys WHERE account_id = ?", accountId) { it.getInt(1) }.single()

    fun oneTimeKeyCount(accountId: String): Int = db.tx { countOneTimeKeys(accountId) }

    /** Verbraucht einen Einmalschlüssel. */
    fun takeBundle(username: String): KeyBundle? = db.tx {
        val base = query("SELECT * FROM accounts WHERE username = ?", username) {
            KeyBundle(
                it.getString("account_id"), it.getBytes("identity_key"), it.getInt("registration_id"),
                SignedKey(it.getInt("signed_id"), it.getBytes("signed_key"), it.getBytes("signed_signature")),
                SignedKey(it.getInt("kyber_id"), it.getBytes("kyber_key"), it.getBytes("kyber_signature")),
            )
        }.singleOrNull() ?: return@tx null
        val key = query(
            "SELECT id, public_key FROM one_time_keys WHERE account_id = ? ORDER BY id LIMIT 1", base.accountId,
        ) { OneTimeKey(it.getInt(1), it.getBytes(2)) }.singleOrNull()
        if (key != null) {
            update("DELETE FROM one_time_keys WHERE account_id = ? AND id = ?", base.accountId, key.id)
        }
        KeyBundle(
            base.accountId, base.identityKey, base.registrationId, base.signedPreKey, base.kyberPreKey, key,
        )
    }

    fun authKey(username: String): Pair<String, ByteArray>? = db.tx {
        query("SELECT account_id, auth_key FROM accounts WHERE username = ?", username) {
            it.getString(1) to it.getBytes(2)
        }.singleOrNull()
    }

    fun exists(accountId: String): Boolean =
        db.tx { query("SELECT 1 FROM accounts WHERE account_id = ?", accountId) { true } }.isNotEmpty()

    /** Sperrt das Konto, der Name wird frei. Was es schon verschickt hat, kommt noch an. */
    fun revoke(username: String): Boolean = db.tx {
        val accountId = accountId(username) ?: return@tx false
        remove(accountId)
        true
    }

    /**
     * Löscht auf eigenen Wunsch alles, auch noch nicht Zugestelltes. Den Namen bekommt niemand
     * mehr, sonst könnte sich ein Fremder für den Vorgänger ausgeben. Liefert die Bilder, deren Dateien weg müssen.
     */
    fun deleteOwn(accountId: String): List<String> = db.tx {
        for (name in query("SELECT username FROM accounts WHERE account_id = ?", accountId) { it.getString(1) }) {
            update("INSERT OR IGNORE INTO retired_names VALUES (?)", names.of(name))
        }
        remove(accountId)
        update("DELETE FROM envelopes WHERE from_account = ?", accountId)
        query("SELECT id FROM blobs WHERE account_id = ?", accountId) { it.getString(1) }
    }

    /** Gibt den Namen eines gelöschten Kontos wieder frei. */
    fun free(username: String): Boolean = db.tx { update("DELETE FROM retired_names WHERE hash = ?", names.of(username)) } > 0

    private fun Database.Tx.remove(accountId: String) {
        slips?.forget(accountId)
        expireEnvelopes("to_account = ?", accountId, clock.millis())
        update("DELETE FROM blocks WHERE blocked_account = ?", accountId)
        update("DELETE FROM accounts WHERE account_id = ?", accountId)
    }

    private fun Database.Tx.accountId(username: String): String? =
        query("SELECT account_id FROM accounts WHERE username = ?", username) { it.getString(1) }.singleOrNull()

    /** Räumt weg, was zu Konten gehört, die es nicht mehr gibt, etwa weil der Betreiber sie gelöscht hat. */
    fun forgetGoneSlips() {
        val slips = slips ?: return
        // Erst die Zettel lesen, dann die Datenbank fragen: In der anderen Reihenfolge gälte ein eben erst
        // angelegtes Konto als verschwunden. Kontonummern kommen nie wieder, was fehlt, bleibt also weg.
        val held = slips.accounts()
        val gone = db.tx {
            held.filter { query("SELECT 1 FROM accounts WHERE account_id = ?", it) { true }.isEmpty() }
        }
        gone.forEach(slips::forget)
    }

    /** false, wenn es den Benutzer nicht gibt. Wartende Nachrichten verschwinden, ohne dass er es erfährt. */
    fun block(accountId: String, username: String): Boolean = db.tx {
        val blocked = accountId(username) ?: return@tx false
        update("INSERT OR IGNORE INTO blocks (account_id, blocked_account) VALUES (?, ?)", accountId, blocked)
        update("DELETE FROM envelopes WHERE to_account = ? AND from_account = ?", accountId, blocked)
        slips?.dropBetween(accountId, blocked)
        true
    }

    fun unblock(accountId: String, username: String) = db.tx {
        val blocked = accountId(username) ?: return@tx
        update("DELETE FROM blocks WHERE account_id = ? AND blocked_account = ?", accountId, blocked)
    }

    private companion object { const val MAX_STORED_KEYS = 200 }
}

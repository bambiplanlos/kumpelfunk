package de.kumpelfunk.server

import java.time.Duration
import java.time.Instant

val RETENTION: Duration = Duration.ofDays(30)

/** Löscht alles, was älter als 30 Tage ist. Absender erfahren, dass ihre Nachricht nicht ankam. */
fun cleanup(db: Database, now: Instant) {
    val limit = now.minus(RETENTION).toEpochMilli()
    db.tx {
        update("DELETE FROM receipts WHERE created_at <= ?", limit)
        expireEnvelopes("created_at <= ?", limit, now.toEpochMilli())
        update("DELETE FROM invites WHERE expires_at <= ?", now.toEpochMilli())
        update("DELETE FROM invite_days WHERE day <= ?", now.minus(INVITE_PERIOD).toEpochMilli())
    }
}

internal fun Database.Tx.expireEnvelopes(condition: String, arg: Any, now: Long) {
    update(
        "INSERT OR IGNORE INTO receipts (account_id, id, kind, created_at) " +
            "SELECT from_account, id, 'EXPIRED', ? FROM envelopes WHERE $condition " +
            "AND from_account IN (SELECT account_id FROM accounts)",
        now, arg,
    )
    update("DELETE FROM envelopes WHERE $condition", arg)
}

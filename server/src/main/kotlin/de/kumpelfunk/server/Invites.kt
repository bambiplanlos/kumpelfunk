package de.kumpelfunk.server

import de.kumpelfunk.core.wire.InviteCode
import java.time.Clock
import java.time.Duration
import java.time.temporal.ChronoUnit

val INVITE_PERIOD: Duration = Duration.ofDays(7)

sealed interface Invited {
    class Ok(val expiresAt: Long) : Invited
    /** Ab [until] geht es wieder. */
    class Limit(val until: Long) : Invited
    data object Off : Invited
}

/**
 * Einladungen, die Nutzer selbst erzeugen. Gemerkt wird je Konto nur, wie viele es an welchem Tag waren. Eine genaue
 * Uhrzeit würde über die Ablaufzeit verraten, welcher Code von wem ist.
 */
class Invites(private val db: Database, private val clock: Clock) {
    /**
     * Den [code] denkt sich die App aus. Kommt er ein zweites Mal, ging nur die Antwort verloren, denn raten lässt
     * er sich nicht. Das zählt nicht doppelt.
     */
    fun create(username: String, code: String): Invited = db.tx {
        val now = clock.millis()
        val hash = InviteCode.hash(code)
        // Codes des Betreibers laufen womöglich nie ab. Auch sie darf niemand durch einen eigenen ersetzen.
        query("SELECT coalesce(expires_at, ?) FROM invites WHERE hash = ? AND (expires_at IS NULL OR expires_at > ?)", now + INVITE_PERIOD.toMillis(), hash, now) {
            it.getLong(1)
        }.singleOrNull()?.let { return@tx Invited.Ok(it) }
        val unlimited = query("SELECT 1 FROM free_inviters WHERE username = ?", username) { true }.isNotEmpty()
        if (!unlimited) {
            if (query("SELECT 1 FROM settings WHERE name = '$INVITING' AND value = '$OPERATOR'") { true }.isNotEmpty()) {
                return@tx Invited.Off
            }
            val days = query(
                "SELECT day, amount FROM invite_days WHERE username = ? AND day > ? ORDER BY day",
                username, now - INVITE_PERIOD.toMillis(),
            ) { it.getLong(1) to it.getInt(2) }
            // Höchstens die Grenze ist erreicht, also macht schon der älteste Tag wieder Platz.
            if (days.sumOf { it.second } >= PER_PERIOD) return@tx Invited.Limit(days.first().first + INVITE_PERIOD.toMillis())
            update(
                "INSERT INTO invite_days VALUES (?, ?, 1) ON CONFLICT DO UPDATE SET amount = amount + 1",
                username, clock.instant().truncatedTo(ChronoUnit.DAYS).toEpochMilli(),
            )
        }
        val expires = now + INVITE_PERIOD.toMillis()
        update("INSERT OR REPLACE INTO invites VALUES (?, ?, 1)", hash, expires)
        Invited.Ok(expires)
    }

    /** Gilt sofort, auch für den laufenden Server. Schon verteilte Codes bleiben gültig. */
    fun setOpen(everyone: Boolean) = db.tx {
        update("INSERT OR REPLACE INTO settings VALUES ('$INVITING', ?)", if (everyone) "all" else OPERATOR)
    }

    /** false, wenn es das Konto nicht gibt. */
    fun setUnlimited(username: String, unlimited: Boolean): Boolean = db.tx {
        if (query("SELECT 1 FROM accounts WHERE username = ?", username) { true }.isEmpty()) return@tx false
        if (unlimited) update("INSERT OR IGNORE INTO free_inviters VALUES (?)", username)
        else update("DELETE FROM free_inviters WHERE username = ?", username)
        true
    }

    companion object {
        const val PER_PERIOD = 5
        private const val INVITING = "inviting"
        private const val OPERATOR = "operator"
    }
}

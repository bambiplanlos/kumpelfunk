package de.kumpelfunk.server

import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.ErrorCodes
import de.kumpelfunk.core.wire.ReceiptKind
import de.kumpelfunk.core.wire.ServerFrame
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap

private const val MAX_BODY = 64 * 1024
private const val MAX_ID = 64
private const val KEYS_LOW = 20
private const val BATCH = 50
private const val RECHECK_MILLIS = 30_000L

/** Nimmt Umschläge an, stellt sie zu und vergisst sie nach der Bestätigung. */
class Delivery(
    private val db: Database,
    private val accounts: Accounts,
    private val clock: Clock,
    private val limiter: RateLimiter,
    private val limits: Limits,
    private val push: Push,
    private val slips: Slips,
) {
    private class Connection(val socket: DefaultWebSocketServerSession) {
        val wake = Channel<Unit>(Channel.CONFLATED)
        @Volatile var wantsSlips = false
    }

    private val connections = ConcurrentHashMap<String, Connection>()

    fun wake(accountId: String) { connections[accountId]?.wake?.trySend(Unit) }
    fun wakeAll() = connections.values.forEach { it.wake.trySend(Unit) }

    suspend fun serve(session: Session, socket: DefaultWebSocketServerSession) {
        val connection = Connection(socket)
        connections.put(session.accountId, connection)?.socket?.let { old ->
            // Eigene Coroutine: Eine tote Verbindung darf die neue nicht aufhalten.
            old.launch { old.close(CloseReason(CloseReason.Codes.NORMAL, "replaced")) }
        }
        val writer = socket.launch { push(session, connection) }
        try {
            socket.incoming.consumeEach { frame ->
                if (!accounts.exists(session.accountId)) return socket.close(revoked)
                val text = (frame as? Frame.Text)?.readText() ?: return socket.close(invalid)
                val message = try {
                    ClientFrame.decode(text)
                } catch (_: IllegalArgumentException) {
                    return socket.close(invalid)
                }
                if (tooMany(session, message)) return socket.close(busy)
                handle(session, connection, message)?.let { socket.send(Frame.Text(it.encode())) }
            }
        } finally {
            writer.cancel()
            connections.remove(session.accountId, connection)
        }
    }

    private suspend fun push(session: Session, connection: Connection) {
        var lastEnvelope = 0L
        var lastReceipt = 0L
        var reportedKeys = Int.MAX_VALUE
        var drainedReported = false
        while (true) {
            if (!accounts.exists(session.accountId)) return connection.socket.close(revoked)
            // Vor dem Lesen der Umschläge gemerkt: Was der Absender vor einem Zettel bis hierher geschickt hat, etwa
            // der Schlüssel dazu, ist dann dabei. Ein neuerer Zettel hat selbst geweckt und kommt im nächsten Durchgang.
            val cutoff = slips.cutoff()
            val envelopes = envelopes(session.accountId, lastEnvelope)
            for ((seq, frame) in envelopes) {
                connection.socket.send(Frame.Text(frame.encode()))
                lastEnvelope = seq
                drainedReported = false
            }
            val receipts = receipts(session.accountId, lastReceipt)
            for ((seq, frame) in receipts) {
                connection.socket.send(Frame.Text(frame.encode()))
                lastReceipt = seq
            }
            // Zettel erst, wenn kein Rückstand mehr da ist. Eine ersetzte Verbindung verbraucht nichts.
            if (envelopes.size < BATCH && connection.wantsSlips && connections[session.accountId] === connection) {
                for (note in slips.take(session.accountId, cutoff)) {
                    if (deliverable(note, session.accountId)) connection.socket.send(Frame.Text(note.encode()))
                }
            }
            val keys = accounts.oneTimeKeyCount(session.accountId)
            if (keys >= KEYS_LOW) {
                reportedKeys = Int.MAX_VALUE
            } else if (reportedKeys == Int.MAX_VALUE) {
                connection.socket.send(Frame.Text(ServerFrame.KeysLow(keys).encode()))
                reportedKeys = keys
            }
            if (envelopes.size < BATCH && !drainedReported) {
                val drained = ServerFrame.Drained(push.isRegistered(session.accountId), slips = true, moments = true, clips = true)
                connection.socket.send(Frame.Text(drained.encode()))
                drainedReported = true
            }
            if (envelopes.size < BATCH && receipts.size < BATCH) withTimeoutOrNull(RECHECK_MILLIS) { connection.wake.receive() }
        }
    }

    /**
     * Dann endet die Verbindung, noch vor dem nächsten Frame: Die App hält eine Rücknahme für angekommen, sobald etwas
     * beantwortet wird, das danach hinausging, und nach Zetteln fragt sie je Verbindung nur einmal.
     */
    private fun tooMany(session: Session, frame: ClientFrame): Boolean = when (frame) {
        is ClientFrame.DropSlip -> !limiter.allow("slipDrop:" + session.accountId, limits.slipDropsPerMinute)
        ClientFrame.WantSlips -> !limiter.allow("slipRequest:" + session.accountId, limits.slipRequestsPerMinute)
        else -> false
    }

    private fun handle(session: Session, connection: Connection, frame: ClientFrame): ServerFrame? = when (frame) {
        is ClientFrame.Send -> accept(session, frame)
        is ClientFrame.Ack -> {
            acknowledge(session, frame)?.let(::wake)
            null
        }
        is ClientFrame.ReceiptAck -> {
            db.tx { update("DELETE FROM receipts WHERE account_id = ? AND id = ?", session.accountId, frame.id) }
            null
        }
        is ClientFrame.Slip -> {
            leaveSlip(session, frame)
            null
        }
        ClientFrame.WantSlips -> {
            connection.wantsSlips = true
            connection.wake.trySend(Unit)
            null
        }
        is ClientFrame.DropSlip -> {
            slips.drop(session.accountId, frame.toAccountId)
            null
        }
    }

    /** Ohne Antwort, was auch geschieht. */
    private fun leaveSlip(session: Session, frame: ClientFrame.Slip) {
        if (!limiter.allow("slip:" + session.accountId, limits.slipsPerMinute)) return
        // Ablegen noch in der Transaktion, damit kein Blockieren, Löschen oder Umzug dazwischen gerät.
        val left = db.tx {
            val allowed = query(
                "SELECT 1 FROM accounts WHERE username = ? AND account_id = ? " +
                    "AND EXISTS (SELECT 1 FROM accounts WHERE account_id = ?) " +
                    "AND NOT EXISTS (SELECT 1 FROM blocks WHERE (account_id = ? AND blocked_account = ?) " +
                    "OR (account_id = ? AND blocked_account = ?))",
                frame.to, frame.toAccountId, session.accountId,
                frame.toAccountId, session.accountId, session.accountId, frame.toAccountId,
            ) { true }.isNotEmpty()
            if (allowed) slips.put(session.accountId, session.username, frame.toAccountId, frame.body)
            allowed
        }
        if (left) wake(frame.toAccountId)
    }

    private fun accept(session: Session, frame: ClientFrame.Send): ServerFrame {
        if (frame.body.size > MAX_BODY || frame.id.length > MAX_ID) {
            return ServerFrame.Rejected(frame.id.take(MAX_ID), ErrorCodes.TOO_LARGE)
        }
        if (!limiter.allow("send:" + session.accountId, limits.messagesPerMinute)) {
            return ServerFrame.Rejected(frame.id, ErrorCodes.BUSY)
        }
        var stored = false
        val error = db.tx {
            val account = query("SELECT account_id FROM accounts WHERE username = ?", frame.to) { it.getString(1) }
                .singleOrNull() ?: return@tx ErrorCodes.UNKNOWN_USER
            if (account != frame.toAccountId) return@tx ErrorCodes.ACCOUNT_CHANGED
            val blocked = query(
                "SELECT 1 FROM blocks WHERE account_id = ? AND blocked_account = ?", account, session.accountId,
            ) { true }
            if (blocked.isNotEmpty()) return@tx null
            val known = query(
                "SELECT 1 FROM receipts WHERE account_id = ? AND id = ? " +
                    "UNION SELECT 1 FROM envelopes WHERE from_account = ? AND id = ?",
                session.accountId, frame.id, session.accountId, frame.id,
            ) { 1 }
            if (known.isEmpty()) {
                val waiting = query("SELECT count(*) FROM envelopes WHERE to_account = ? AND clip = ?", account, frame.clip) { it.getInt(1) }.single()
                val own = query("SELECT count(*) FROM envelopes WHERE to_account = ? AND from_account = ? AND clip = ?", account, session.accountId, frame.clip) {
                    it.getInt(1)
                }.single()
                val full = if (frame.clip) waiting >= limits.waitingClipsPerRecipient || own >= limits.waitingClipsPerSender
                else waiting >= limits.waitingPerRecipient || own >= limits.waitingPerSender
                if (full) return@tx ErrorCodes.BUSY
                stored = true
                update(
                    "INSERT INTO envelopes (id, from_account, from_user, to_account, type, body, created_at, quiet, moment, clip) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    frame.id, session.accountId, session.username, account, frame.type, frame.body, clock.millis(),
                    frame.quiet, frame.moment || frame.clip, frame.clip,
                )
            }
            null
        }
        if (error != null) return ServerFrame.Rejected(frame.id, error)
        wake(frame.toAccountId)
        if (stored && !frame.quiet) push.notify(frame.toAccountId, connections.containsKey(frame.toAccountId))
        return ServerFrame.Accepted(frame.id)
    }

    /** Gibt das Konto des Absenders zurück, der nun eine Quittung bekommt. */
    private fun acknowledge(session: Session, frame: ClientFrame.Ack): String? = db.tx {
        val (seq, sender) = query(
            "SELECT seq, from_account FROM envelopes WHERE to_account = ? AND from_user = ? AND id = ? ORDER BY seq LIMIT 1",
            session.accountId, frame.from, frame.id,
        ) { it.getLong(1) to it.getString(2) }.singleOrNull() ?: return@tx null
        update("DELETE FROM envelopes WHERE seq = ?", seq)
        update(
            "INSERT OR IGNORE INTO receipts (account_id, id, kind, created_at) " +
                "SELECT account_id, ?, 'DELIVERED', ? FROM accounts WHERE account_id = ? " +
                "AND (SELECT count(*) FROM receipts WHERE account_id = ?) < ?",
            frame.id, clock.millis(), sender, sender, limits.receiptsPerAccount,
        )
        sender
    }

    private fun envelopes(accountId: String, after: Long): List<Pair<Long, ServerFrame>> = db.tx {
        query(
            "SELECT seq, id, from_user, from_account, type, body, created_at FROM envelopes " +
                "WHERE to_account = ? AND seq > ? AND (moment = 0 OR created_at > CASE clip WHEN 1 THEN ? ELSE ? END) ORDER BY seq LIMIT $BATCH",
            accountId, after, clock.millis() - CLIP_RETENTION.toMillis(), clock.millis() - MOMENT_RETENTION.toMillis(),
        ) {
            it.getLong(1) to
                ServerFrame.Deliver(
                    it.getString(2), it.getString(3), it.getString(4), it.getInt(5), it.getBytes(6),
                    age = (clock.millis() - it.getLong(7)).coerceAtLeast(0),
                )
        }
    }

    /**
     * Noch einmal direkt vor dem Senden: Der Betreiber löscht in einem eigenen Prozess, und zwischen Abholen und
     * Senden erreicht auch ein Blockieren den Zettel nicht mehr.
     */
    private fun deliverable(note: ServerFrame.Slip, to: String): Boolean = db.tx {
        query(
            "SELECT 1 FROM accounts WHERE account_id = ? AND EXISTS (SELECT 1 FROM accounts WHERE account_id = ?) " +
                "AND NOT EXISTS (SELECT 1 FROM blocks " +
                "WHERE (account_id = ? AND blocked_account = ?) OR (account_id = ? AND blocked_account = ?))",
            note.fromAccountId, to, to, note.fromAccountId, note.fromAccountId, to,
        ) { true }.isNotEmpty()
    }

    private fun receipts(accountId: String, after: Long): List<Pair<Long, ServerFrame>> = db.tx {
        query("SELECT seq, id, kind FROM receipts WHERE account_id = ? AND seq > ? ORDER BY seq LIMIT $BATCH", accountId, after) {
            it.getLong(1) to ServerFrame.Receipt(it.getString(2), ReceiptKind.valueOf(it.getString(3)))
        }
    }

    private companion object {
        val revoked = CloseReason(CloseReason.Codes.VIOLATED_POLICY, "revoked")
        val invalid = CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "invalid")
        val busy = CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "busy")
    }
}

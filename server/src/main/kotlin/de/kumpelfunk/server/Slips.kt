package de.kumpelfunk.server

import de.kumpelfunk.core.wire.ServerFrame
import java.time.Clock
import java.time.Duration

private const val MAX_SLIP = 128
private val SLIP_LIFETIME: Duration = Duration.ofHours(24)

/**
 * Wartende Statuszettel. Sie stehen nur hier im Arbeitsspeicher, nie in Datenbank, Sicherung oder Protokoll,
 * damit kein bleibendes Verzeichnis entsteht, wer mit wem Kontakt hat. Ein Neustart vergisst sie.
 * Kein Aufruf ruft Fremdes auf, deshalb darf er auch innerhalb einer Datenbank-Transaktion stehen.
 */
class Slips(private val clock: Clock, private val limits: Limits) {
    private class Waiting(val fromUser: String, val body: ByteArray, val since: Long, val number: Long)

    /** Je Empfänger von jedem Absender nur der neueste Zettel. */
    private val waiting = HashMap<String, HashMap<String, Waiting>>()
    private var total = 0

    /** Zählt jeden abgelegten Zettel, auch einen Ersatz. */
    private var last = 0L

    /** Zu große und zu viele werden still verworfen. */
    @Synchronized
    fun put(fromAccount: String, fromUser: String, toAccount: String, body: ByteArray) {
        if (body.size > MAX_SLIP) return
        val box = waiting[toAccount]
        if (box == null || fromAccount !in box) {
            if ((box?.size ?: 0) >= limits.waitingSlipsPerRecipient || total >= limits.waitingSlips) return
            total++
        }
        waiting.getOrPut(toAccount) { HashMap() }[fromAccount] = Waiting(fromUser, body, clock.millis(), ++last)
    }

    /** Stand jetzt: Für [take] zählt alles, was bis hierher abgelegt wurde. */
    @Synchronized
    fun cutoff(): Long = last

    /**
     * Gibt die wartenden Zettel bis [upTo] heraus und vergisst sie. Bis dahin liegen sie hier, wo Zurücknehmen,
     * Ersetzen, Blockieren und Verfallen sie noch erreichen, und die Liegezeit zählt bis zu diesem Aufruf.
     */
    @Synchronized
    fun take(toAccount: String, upTo: Long = Long.MAX_VALUE): List<ServerFrame.Slip> {
        val box = waiting[toAccount] ?: return emptyList()
        val due = box.filterValues { it.number <= upTo }
        box.keys.removeAll(due.keys)
        total -= due.size
        if (box.isEmpty()) waiting.remove(toAccount)
        return due.filterValues { !expired(it) }.map { (from, slip) ->
            ServerFrame.Slip(slip.fromUser, from, slip.body, age = (clock.millis() - slip.since).coerceAtLeast(0))
        }
    }

    @Synchronized
    fun drop(fromAccount: String, toAccount: String) {
        val box = waiting[toAccount] ?: return
        if (box.remove(fromAccount) != null) total--
        if (box.isEmpty()) waiting.remove(toAccount)
    }

    @Synchronized
    fun dropBetween(a: String, b: String) {
        drop(a, b)
        drop(b, a)
    }

    /** Alles von diesem und an dieses Konto. */
    @Synchronized
    fun forget(account: String) {
        total -= waiting.remove(account)?.size ?: 0
        for (toAccount in waiting.keys.toList()) drop(account, toAccount)
    }

    /** Alle Konten, von denen oder an die etwas wartet. */
    @Synchronized
    fun accounts(): Set<String> = buildSet {
        for ((toAccount, box) in waiting) {
            add(toAccount)
            addAll(box.keys)
        }
    }

    /** Läuft jede Minute: Was verfallen ist, soll weder liegen bleiben noch Platz belegen. */
    @Synchronized
    fun purge() {
        val boxes = waiting.values.iterator()
        for (box in boxes) {
            val before = box.size
            box.values.removeIf(::expired)
            total -= before - box.size
            if (box.isEmpty()) boxes.remove()
        }
    }

    private fun expired(slip: Waiting) = clock.millis() - slip.since >= SLIP_LIFETIME.toMillis()
}
